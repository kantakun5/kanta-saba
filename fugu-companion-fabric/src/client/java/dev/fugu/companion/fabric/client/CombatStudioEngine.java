package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatMotionCodec.MotionCommand;
import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.SoundEvent;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.CameraSample;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.MotionTimelineLibrary;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Pure-Java state machine for studio playback, JSON hot-reload, and keyframe capture. */
public final class CombatStudioEngine {
    private static final DateTimeFormatter CAPTURE_TS_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final int HOT_RELOAD_POLL_TICKS = 10;
    private static final int MAX_TAG_LENGTH = 32;
    private static final Pattern SAFE_TAG_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{0,32}$");

    public interface Host {
        void tell(String message);

        void playSound(String soundId, float volume, float pitch);

        boolean canCaptureScreenshot();

        void requestScreenshot(Path outFile, Runnable onSaved, Consumer<Throwable> onError);
    }

    public static final Host NOOP_HOST =
            new Host() {
                @Override
                public void tell(String message) {}

                @Override
                public void playSound(String soundId, float volume, float pitch) {}

                @Override
                public boolean canCaptureScreenshot() {
                    return false;
                }

                @Override
                public void requestScreenshot(
                        Path outFile, Runnable onSaved, Consumer<Throwable> onError) {}
            };

    private final MotionTimelineLibrary library = new MotionTimelineLibrary();
    private Path configuredGameDir;
    private String configuredMotionDir = "";

    private boolean studioMode;
    private boolean playing;
    private boolean paused;
    private MotionTimeline activeClip;
    private EvaluatedFrame evaluatedFrame;
    private double currentFrame;
    private double prevSoundFrame = -1.0;
    private float speed = 1.0f;
    private long lastStepNanos;
    private long reloadCount;
    private int pollTickCounter;

    private boolean capturing;
    private long captureGeneration;
    private MotionTimeline captureClip;
    private Path captureStudioRoot;
    private Path captureDir;
    private List<Integer> captureFrames = List.of();
    private int captureIndex;
    private int captureWaitFrames;
    private boolean captureInFlight;
    private final List<Path> activeCaptureFiles = new ArrayList<>();
    private Path lastCaptureDir;
    private int lastCaptureCount;
    private List<Path> lastCapturedFiles = List.of();

    public synchronized MotionTimelineLibrary library() {
        return library;
    }

    public synchronized void configureForGameDir(Path gameDir, String customMotionDir) {
        if (gameDir == null) {
            return;
        }
        Path norm = gameDir.toAbsolutePath().normalize();
        String custom = customMotionDir == null ? "" : customMotionDir;
        if (!norm.equals(configuredGameDir) || !custom.equals(configuredMotionDir)) {
            configuredGameDir = norm;
            configuredMotionDir = custom;
            library.configureForGameDir(norm, custom);
        }
    }

    public synchronized void handleCommand(
            Path gameDir, String customMotionDir, MotionCommand cmd, Host host) {
        if (cmd == null) {
            return;
        }
        Host safeHost = host == null ? NOOP_HOST : host;
        if (gameDir != null) {
            configureForGameDir(gameDir, customMotionDir);
        }
        switch (cmd.op()) {
            case STUDIO_ON -> {
                studioMode = true;
                safeHost.tell("Studioモード: ON (clips=" + library.listIds().size() + ")");
            }
            case STUDIO_OFF -> {
                clearStudioState();
                safeHost.tell("Studioモード: OFF");
            }
            case PLAY -> startClip(cmd.motionId(), cmd.speed(), safeHost);
            case STOP -> {
                playing = false;
                paused = false;
                cancelCaptureState();
                currentFrame = 0.0;
                prevSoundFrame = -1.0;
                if (!studioMode) {
                    activeClip = null;
                    evaluatedFrame = null;
                } else if (activeClip != null) {
                    evaluatedFrame = MotionTimelineEvaluator.evaluate(activeClip, 0.0);
                }
            }
            case PAUSE -> {
                paused = true;
                playing = false;
            }
            case FRAME -> seekFrame(cmd.frame(), safeHost);
            case SPEED -> {
                speed = cmd.speed();
                lastStepNanos = System.nanoTime();
            }
            case RELOAD -> {
                boolean changed = library.reload();
                reloadCount++;
                refreshActiveClipFromLibrary();
                Map<Path, String> errors = library.lastErrors();
                if (errors.isEmpty()) {
                    safeHost.tell(
                            String.format(
                                    Locale.ROOT,
                                    "モーション再読込: %d件 (%s, reloads=%d)",
                                    library.listIds().size(),
                                    changed ? "更新あり" : "変更なし",
                                    reloadCount));
                } else {
                    Map.Entry<Path, String> first = errors.entrySet().iterator().next();
                    safeHost.tell(
                            "モーション再読込エラー: "
                                    + first.getKey().getFileName()
                                    + " -> "
                                    + first.getValue());
                }
            }
            case CAPTURE -> startCapture(gameDir, cmd.motionId(), cmd.tag(), safeHost);
        }
    }

    public synchronized void tick(Path gameDir, String customMotionDir, Host host) {
        Host safeHost = host == null ? NOOP_HOST : host;
        if (gameDir != null) {
            configureForGameDir(gameDir, customMotionDir);
        }
        pollTickCounter++;
        if (pollTickCounter >= HOT_RELOAD_POLL_TICKS) {
            pollTickCounter = 0;
            if (library.reloadIfChanged()) {
                reloadCount++;
                refreshActiveClipFromLibrary();
            }
        }
        if (capturing) {
            tickCapture(safeHost);
            return;
        }
        if (!playing || paused || activeClip == null) {
            return;
        }
        long nowNanos = System.nanoTime();
        double dtSeconds =
                lastStepNanos == 0L
                        ? 0.05
                        : Math.max(0.0, Math.min(0.25, (nowNanos - lastStepNanos) / 1_000_000_000.0));
        lastStepNanos = nowNanos;

        float timeScale = evaluatedFrame != null ? evaluatedFrame.timeScale() : 1.0f;
        int fps = activeClip.fps() > 0 ? activeClip.fps() : MotionTimeline.DEFAULT_FPS;
        double nextFrame = currentFrame + dtSeconds * fps * speed * timeScale;
        double maxFrame = activeClip.totalFrames();
        boolean finished = nextFrame >= maxFrame;
        if (finished) {
            nextFrame = maxFrame;
        }

        triggerSounds(activeClip, prevSoundFrame, nextFrame, safeHost);
        prevSoundFrame = nextFrame;
        currentFrame = nextFrame;
        evaluatedFrame = MotionTimelineEvaluator.evaluate(activeClip, currentFrame);

        if (finished) {
            playing = false;
            if (!studioMode) {
                activeClip = null;
                evaluatedFrame = null;
            } else {
                paused = true;
            }
        }
    }

    public synchronized void reset() {
        clearStudioState();
        configuredGameDir = null;
        configuredMotionDir = "";
        pollTickCounter = 0;
        lastCaptureDir = null;
        lastCaptureCount = 0;
        lastCapturedFiles = List.of();
    }

    public synchronized boolean isStudioMode() {
        return studioMode;
    }

    public synchronized boolean isPlaying() {
        return playing && !paused && activeClip != null;
    }

    public synchronized boolean isPaused() {
        return paused;
    }

    public synchronized boolean isActive() {
        return studioMode || activeClip != null || capturing;
    }

    public synchronized MotionTimeline activeClip() {
        return activeClip;
    }

    public synchronized EvaluatedFrame evaluatedFrame() {
        return evaluatedFrame;
    }

    public synchronized double currentFrame() {
        return currentFrame;
    }

    public synchronized float playbackSpeed() {
        return speed;
    }

    public synchronized long reloadCount() {
        return reloadCount;
    }

    public synchronized CameraSample activeCameraSample() {
        if (!isActive() || evaluatedFrame == null) {
            return CameraSample.ZERO;
        }
        return evaluatedFrame.camera();
    }

    public synchronized float activeFovDelta(boolean reduceMotion) {
        if (reduceMotion || !isActive() || evaluatedFrame == null) {
            return 0f;
        }
        return evaluatedFrame.camera().fovDelta();
    }

    public synchronized CutinEvent activeCutin() {
        if (!isActive() || evaluatedFrame == null) {
            return null;
        }
        return evaluatedFrame.primaryCutin().orElse(null);
    }

    public synchronized Path lastCaptureDir() {
        return lastCaptureDir;
    }

    public synchronized int lastCaptureCount() {
        return lastCaptureCount;
    }

    public synchronized List<Path> lastCapturedFiles() {
        return lastCapturedFiles;
    }

    private void startClip(String motionId, float clipSpeed, Host host) {
        MotionTimeline clip = library.get(motionId).orElse(null);
        if (clip == null) {
            host.tell("不明なモーションID: " + motionId);
            return;
        }
        cancelCaptureState();
        activeClip = clip;
        currentFrame = 0.0;
        prevSoundFrame = -1.0;
        speed = clipSpeed;
        playing = true;
        paused = false;
        lastStepNanos = System.nanoTime();
        evaluatedFrame = MotionTimelineEvaluator.evaluate(clip, 0.0);
        triggerSounds(clip, -1.0, 0.0, host);
        prevSoundFrame = 0.0;
    }

    private void seekFrame(int frame, Host host) {
        if (activeClip == null) {
            activeClip = library.get("hunter_ult").orElse(null);
            if (activeClip == null && !library.listIds().isEmpty()) {
                activeClip = library.get(library.listIds().get(0)).orElse(null);
            }
        }
        if (activeClip == null) {
            host.tell("再生中のモーションがありません");
            return;
        }
        double clamped = Math.max(0.0, Math.min(activeClip.totalFrames(), frame));
        currentFrame = clamped;
        prevSoundFrame = clamped;
        playing = false;
        paused = true;
        evaluatedFrame = MotionTimelineEvaluator.evaluate(activeClip, clamped);
    }

    public static String sanitizeTag(String rawTag) {
        if (rawTag == null || rawTag.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(MAX_TAG_LENGTH, rawTag.length()));
        for (int i = 0; i < rawTag.length() && sb.length() < MAX_TAG_LENGTH; i++) {
            char c = rawTag.charAt(i);
            if ((c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '_'
                    || c == '-') {
                sb.append(c);
            }
        }
        String sanitized = sb.toString();
        return SAFE_TAG_PATTERN.matcher(sanitized).matches() ? sanitized : "";
    }

    public static Path studioRoot(Path gameDir) {
        Path baseDir = gameDir != null ? gameDir : Path.of(".");
        return baseDir.resolve("screenshots").resolve("fugu-studio").toAbsolutePath().normalize();
    }

    public static boolean isWithinStudioRoot(Path studioRoot, Path candidate) {
        if (studioRoot == null || candidate == null) {
            return false;
        }
        Path normalizedRoot = studioRoot.toAbsolutePath().normalize();
        Path normalizedOut = candidate.toAbsolutePath().normalize();
        return normalizedOut.startsWith(normalizedRoot) && !normalizedOut.equals(normalizedRoot);
    }

    private void startCapture(Path gameDir, String motionId, String rawTag, Host host) {
        MotionTimeline clip = library.get(motionId).orElse(null);
        if (clip == null) {
            host.tell("撮影対象のモーションが見つかりません: " + motionId);
            return;
        }
        Path studioRoot = studioRoot(gameDir);
        String safeTag = sanitizeTag(rawTag);
        String stamp = CAPTURE_TS_FORMAT.format(LocalDateTime.now());
        String folderName =
                safeTag.isEmpty()
                        ? (stamp + "-" + clip.id())
                        : (stamp + "-" + clip.id() + "-" + safeTag);
        Path outDir = studioRoot.resolve(folderName).toAbsolutePath().normalize();
        if (!isWithinStudioRoot(studioRoot, outDir)) {
            host.tell("Studio自動撮影拒否: 無効な出力先です");
            return;
        }
        List<Integer> frames =
                clip.keyFrames().isEmpty()
                        ? List.of(0, clip.totalFrames() / 2, clip.totalFrames())
                        : clip.keyFrames();

        studioMode = true;
        playing = false;
        paused = true;
        activeClip = clip;
        capturing = true;
        captureGeneration++;
        captureClip = clip;
        captureStudioRoot = studioRoot;
        captureDir = outDir;
        captureFrames = frames;
        captureIndex = 0;
        captureWaitFrames = 2;
        captureInFlight = false;
        activeCaptureFiles.clear();
        lastCaptureCount = 0;
        lastCapturedFiles = List.of();

        currentFrame = frames.get(0);
        prevSoundFrame = currentFrame;
        evaluatedFrame = MotionTimelineEvaluator.evaluate(clip, currentFrame);
        host.tell("Studio自動撮影開始: " + clip.id() + " (" + frames.size() + "枚)");
    }

    private void tickCapture(Host host) {
        if (captureInFlight || captureClip == null) {
            return;
        }
        if (captureIndex >= captureFrames.size()) {
            capturing = false;
            lastCaptureDir = captureDir;
            lastCapturedFiles = List.copyOf(activeCaptureFiles);
            lastCaptureCount = lastCapturedFiles.size();
            host.tell(
                    "Studio撮影完了: "
                            + lastCaptureCount
                            + "枚 -> "
                            + (captureDir == null ? "" : captureDir));
            return;
        }

        int targetFrame = captureFrames.get(captureIndex);
        currentFrame = targetFrame;
        prevSoundFrame = targetFrame;
        evaluatedFrame = MotionTimelineEvaluator.evaluate(captureClip, targetFrame);

        if (captureWaitFrames > 0) {
            captureWaitFrames--;
            return;
        }
        if (!host.canCaptureScreenshot()) {
            return;
        }
        String fileName = String.format(Locale.ROOT, "f%02d.png", targetFrame);
        Path outFile = captureDir.resolve(fileName).toAbsolutePath().normalize();
        if (!isWithinStudioRoot(captureStudioRoot, outFile)) {
            cancelCaptureState();
            host.tell("Studio自動撮影拒否: 出力先がスタジオルート外です");
            return;
        }
        final long expectedGeneration = captureGeneration;
        captureInFlight = true;
        host.requestScreenshot(
                outFile,
                () -> onCaptureSaved(expectedGeneration, outFile),
                err -> onCaptureError(expectedGeneration));
    }

    private synchronized void onCaptureSaved(long generation, Path outFile) {
        if (generation != captureGeneration || !capturing || !captureInFlight) {
            return;
        }
        activeCaptureFiles.add(outFile);
        advanceCaptureSlot();
    }

    private synchronized void onCaptureError(long generation) {
        if (generation != captureGeneration || !capturing || !captureInFlight) {
            return;
        }
        advanceCaptureSlot();
    }

    private void advanceCaptureSlot() {
        captureInFlight = false;
        captureIndex++;
        if (captureClip != null && captureIndex < captureFrames.size()) {
            captureWaitFrames = 2;
            int nextFrame = captureFrames.get(captureIndex);
            currentFrame = nextFrame;
            prevSoundFrame = nextFrame;
            evaluatedFrame = MotionTimelineEvaluator.evaluate(captureClip, nextFrame);
        }
    }

    private void refreshActiveClipFromLibrary() {
        if (activeClip == null) {
            return;
        }
        MotionTimeline refreshed = library.get(activeClip.id()).orElse(activeClip);
        activeClip = refreshed;
        evaluatedFrame = MotionTimelineEvaluator.evaluate(refreshed, currentFrame);
    }

    private void clearStudioState() {
        studioMode = false;
        playing = false;
        paused = false;
        activeClip = null;
        evaluatedFrame = null;
        currentFrame = 0.0;
        prevSoundFrame = -1.0;
        speed = 1.0f;
        lastStepNanos = 0L;
        cancelCaptureState();
    }

    private void cancelCaptureState() {
        captureGeneration++;
        capturing = false;
        captureClip = null;
        captureStudioRoot = null;
        captureDir = null;
        captureFrames = List.of();
        captureIndex = 0;
        captureWaitFrames = 0;
        captureInFlight = false;
        activeCaptureFiles.clear();
    }

    private static void triggerSounds(
            MotionTimeline clip, double prevFrame, double curFrame, Host host) {
        List<SoundEvent> cues = MotionTimelineEvaluator.soundsBetween(clip, prevFrame, curFrame);
        for (SoundEvent cue : cues) {
            host.playSound(cue.sound(), cue.volume(), cue.pitch());
        }
    }
}
