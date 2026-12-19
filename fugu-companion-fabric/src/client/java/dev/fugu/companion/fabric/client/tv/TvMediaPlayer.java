package dev.fugu.companion.fabric.client.tv;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Real media playback for one TV (B-280 Wave 3): resolves stream URLs with
 * yt-dlp, decodes video to 320x180 RGBA frames and audio to 48 kHz stereo
 * PCM16 with ffmpeg, and exposes the newest frame plus counters.
 *
 * <p>All processes are launched with {@link ProcessBuilder} (no shell, split
 * arguments). {@link #start()} is non-blocking; {@link #stop()} is idempotent
 * and kills the whole process trees, closes every stream and joins the owned
 * threads. Stream URLs are never logged.</p>
 */
public final class TvMediaPlayer {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    public static final int FRAME_WIDTH = 320;
    public static final int FRAME_HEIGHT = 180;
    public static final int FRAME_BYTES = FRAME_WIDTH * FRAME_HEIGHT * 4;

    private static final long YTDLP_TIMEOUT_SECONDS = 60L;
    private static final String VIDEO_FILTER_BASE =
            "fps=12,scale=320:180:force_original_aspect_ratio=decrease,pad=320:180:(ow-iw)/2:(oh-ih)/2:black";
    private static final int AUDIO_READ_CHUNK = 16_384;

    /** Parsed yt-dlp single-JSON result. Either URL may be null when absent. */
    public record StreamUrls(String videoUrl, String audioUrl, String title, long durationSec) {
    }

    private final String tvId;
    private final String canonicalUrl;
    private final long startPositionMs;
    private final double playbackRate;

    private final AtomicBoolean startOnce = new AtomicBoolean();
    private final AtomicBoolean stoppedFlag = new AtomicBoolean();
    private final AtomicBoolean audioStartedFlag = new AtomicBoolean();
    private final TvAudioEngine audioEngine = new TvAudioEngine();

    private final byte[][] frameBuffers = {new byte[FRAME_BYTES], new byte[FRAME_BYTES]};
    private final Object frameLock = new Object();
    private volatile int readIndex = -1;
    private volatile int writeIndex;
    private volatile long framesDecodedVol;
    private volatile long frameSeqVol;

    private volatile boolean finished;
    private volatile String status = "resolving";
    private volatile String lastError;
    private volatile String resolvedTitle = "";
    private volatile long resolvedDurationSec;

    private volatile Process ytDlpProcess;
    private volatile Process videoProcess;
    private volatile Process audioProcess;
    private volatile InputStream ytDlpStdout;
    private volatile InputStream videoStdout;
    private volatile InputStream audioStdout;
    private volatile Thread workerThread;
    private volatile Thread videoReaderThread;
    private volatile Thread audioReaderThread;
    private final List<Thread> allThreads = new CopyOnWriteArrayList<>();
    private final StderrTail ytDlpTail = new StderrTail();
    private final StderrTail videoTail = new StderrTail();
    private final StderrTail audioTail = new StderrTail();

    public TvMediaPlayer(String tvId, String canonicalUrl, long startPositionMs, double playbackRate) {
        this.tvId = tvId == null || tvId.isBlank() ? "unknown" : tvId;
        this.canonicalUrl = canonicalUrl == null ? "" : canonicalUrl;
        this.startPositionMs = Math.max(0L, startPositionMs);
        double rate = playbackRate;
        if (!Double.isFinite(rate) || rate <= 0.0d) {
            rate = 1.0d;
        }
        this.playbackRate = Math.min(10.0d, Math.max(0.05d, rate));
    }

    /** Starts resolution + decoding on a worker thread. Only the first call has an effect. */
    public void start() {
        if (!startOnce.compareAndSet(false, true) || stoppedFlag.get()) {
            return;
        }
        Thread thread = new Thread(this::runWorker, "fugu-tv-player-" + shortId(tvId));
        thread.setDaemon(true);
        workerThread = thread;
        allThreads.add(thread);
        thread.start();
    }

    /** Idempotent: kills process trees, closes streams, stops audio and joins owned threads. */
    public void stop() {
        if (!stoppedFlag.compareAndSet(false, true)) {
            return;
        }
        killTree(ytDlpProcess);
        killTree(videoProcess);
        killTree(audioProcess);
        closeQuietly(ytDlpStdout);
        closeQuietly(videoStdout);
        closeQuietly(audioStdout);
        for (Thread thread : allThreads) {
            if (thread != null && thread != Thread.currentThread() && thread.isAlive()) {
                try {
                    thread.interrupt();
                } catch (Throwable ignored) {
                    // best-effort shutdown
                }
            }
        }
        try {
            audioEngine.stop();
        } catch (Throwable ignored) {
            // best-effort shutdown
        }
        joinQuietly(workerThread, 1_500L);
        joinQuietly(videoReaderThread, 500L);
        joinQuietly(audioReaderThread, 500L);
        finished = true;
    }

    public boolean isActive() {
        return startOnce.get() && !stoppedFlag.get() && !finished;
    }

    /** True once at least one full frame has been decoded and published. */
    public boolean isReady() {
        return framesDecodedVol > 0 && readIndex >= 0;
    }

    public boolean isFinished() {
        return finished;
    }

    public long framesDecoded() {
        return framesDecodedVol;
    }

    /** Monotonic sequence of the newest published frame (equal to frames decoded). */
    public long frameSeq() {
        return frameSeqVol;
    }

    /** Alias for {@link #frameSeq()}. */
    public long latestFrameSeq() {
        return frameSeqVol;
    }

    public int frameWidth() {
        return FRAME_WIDTH;
    }

    public int frameHeight() {
        return FRAME_HEIGHT;
    }

    /** Copy of the newest 320x180 RGBA frame, or null before the first frame arrives. */
    public byte[] latestFrameCopy() {
        synchronized (frameLock) {
            int current = readIndex;
            if (current < 0) {
                return null;
            }
            return frameBuffers[current].clone();
        }
    }

    public boolean audioStarted() {
        return audioStartedFlag.get() || audioEngine.hasStarted() || audioEngine.isStarted();
    }

    /** One of resolving/playing/finished/stopped, or "error: ..." after a failure. */
    public String statusDetail() {
        if (lastError != null) {
            return "error: " + lastError;
        }
        if (finished) {
            return "finished";
        }
        if (stoppedFlag.get()) {
            return "stopped";
        }
        return status;
    }

    /** Short failure reason without URLs, or null when there is no error. */
    public String lastError() {
        return lastError;
    }

    public String tvId() {
        return tvId;
    }

    public String resolvedTitle() {
        return resolvedTitle;
    }

    public long resolvedDurationSec() {
        return resolvedDurationSec;
    }

    // ------------------------------------------------------------------ worker

    private void runWorker() {
        try {
            status = "resolving";
            TvBinaryResolver.Resolution ytDlp = TvBinaryResolver.resolveYtDlp();
            if (ytDlp == null) {
                if (!stoppedFlag.get()) {
                    fail("yt-dlp not found");
                }
                return;
            }
            TvBinaryResolver.Resolution ffmpeg = TvBinaryResolver.resolveFfmpeg();
            if (ffmpeg == null) {
                if (!stoppedFlag.get()) {
                    fail("ffmpeg not found");
                }
                return;
            }
            if (stoppedFlag.get()) {
                return;
            }
            StreamUrls urls = resolveStreamUrls(ytDlp.path());
            if (urls == null || stoppedFlag.get()) {
                return;
            }
            resolvedTitle = urls.title() == null ? "" : urls.title();
            resolvedDurationSec = urls.durationSec();
            LOG.info("[fugu-tv] resolved tv={} titleLen={} durationSec={}",
                    tvId, resolvedTitle.length(), resolvedDurationSec);

            startVideo(ffmpeg.path(), urls);
            if (videoProcess == null || stoppedFlag.get()) {
                return;
            }
            if (urls.audioUrl() != null) {
                startAudio(ffmpeg.path(), urls);
            }
            status = "playing";
            Thread reader = videoReaderThread;
            if (reader != null) {
                try {
                    reader.join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (!stoppedFlag.get()) {
                handleVideoExit();
            }
        } catch (Throwable t) {
            if (!stoppedFlag.get()) {
                LOG.warn("[fugu-tv] player {} failed: {}", tvId, t.getClass().getSimpleName());
                fail("player failed: " + t.getClass().getSimpleName());
            }
        } finally {
            finishPlayback();
        }
    }

    private StreamUrls resolveStreamUrls(Path ytDlp) {
        List<String> args = buildYtDlpArgs(ytDlp, canonicalUrl);
        Process process;
        try {
            process = new ProcessBuilder(args).start();
        } catch (IOException e) {
            if (!stoppedFlag.get()) {
                fail("yt-dlp start failed: " + e.getClass().getSimpleName());
            }
            return null;
        }
        ytDlpProcess = process;
        ytDlpStdout = process.getInputStream();
        closeQuietly(process.getOutputStream());
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        Thread drainStdout = new Thread(() -> drainTo(process.getInputStream(), stdout), "fugu-tv-ytdlp-out");
        drainStdout.setDaemon(true);
        allThreads.add(drainStdout);
        drainStdout.start();
        startStderrDrain(process.getErrorStream(), ytDlpTail, "fugu-tv-ytdlp-err");

        boolean exited;
        try {
            exited = process.waitFor(YTDLP_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            killTree(process);
            return null;
        }
        if (!exited) {
            killTree(process);
            if (!stoppedFlag.get()) {
                fail("yt-dlp timed out");
            }
            return null;
        }
        joinQuietly(drainStdout, 2_000L);
        if (stoppedFlag.get()) {
            return null;
        }
        int exit = process.exitValue();
        if (exit != 0) {
            fail("yt-dlp failed (exit " + exit + "): " + ytDlpTail.shortSnapshot());
            return null;
        }
        StreamUrls parsed = parseYtDlpJson(stdout.toString(StandardCharsets.UTF_8));
        if (parsed == null || parsed.videoUrl() == null) {
            fail("yt-dlp returned no stream url");
            return null;
        }
        return parsed;
    }

    private void startVideo(Path ffmpeg, StreamUrls urls) {
        List<String> args = buildVideoFfmpegArgs(ffmpeg, urls.videoUrl(), startPositionMs, playbackRate);
        Process process;
        try {
            process = new ProcessBuilder(args).start();
        } catch (IOException e) {
            if (!stoppedFlag.get()) {
                fail("ffmpeg video start failed: " + e.getClass().getSimpleName());
            }
            return;
        }
        videoProcess = process;
        videoStdout = process.getInputStream();
        closeQuietly(process.getOutputStream());
        startStderrDrain(process.getErrorStream(), videoTail, "fugu-tv-video-err");
        Thread reader = new Thread(this::runVideoReader, "fugu-tv-video-" + shortId(tvId));
        reader.setDaemon(true);
        videoReaderThread = reader;
        allThreads.add(reader);
        reader.start();
    }

    private void runVideoReader() {
        InputStream in = videoStdout;
        if (in == null) {
            return;
        }
        try {
            while (!stoppedFlag.get()) {
                int wi = writeIndex;
                byte[] target = frameBuffers[wi];
                int filled = 0;
                boolean eof = false;
                while (filled < FRAME_BYTES && !stoppedFlag.get()) {
                    int read = in.read(target, filled, FRAME_BYTES - filled);
                    if (read < 0) {
                        eof = true;
                        break;
                    }
                    filled += read;
                }
                if (stoppedFlag.get() || filled < FRAME_BYTES) {
                    if (eof && filled == 0) {
                        // clean end of stream between frames
                    }
                    break;
                }
                synchronized (frameLock) {
                    readIndex = wi;
                    writeIndex = 1 - wi;
                }
                framesDecodedVol++;
                frameSeqVol = framesDecodedVol;
            }
        } catch (IOException e) {
            if (!stoppedFlag.get()) {
                LOG.warn("[fugu-tv] video reader tv={} ended: {}", tvId, e.getClass().getSimpleName());
            }
        } catch (Throwable t) {
            if (!stoppedFlag.get()) {
                LOG.warn("[fugu-tv] video reader tv={} failed: {}", tvId, t.getClass().getSimpleName());
            }
        }
    }

    private void startAudio(Path ffmpeg, StreamUrls urls) {
        try {
            if (audioEngine.start()) {
                audioStartedFlag.set(true);
            }
        } catch (Throwable ignored) {
            // audio is best-effort; video continues without it
        }
        List<String> args = buildAudioFfmpegArgs(ffmpeg, urls.audioUrl(), startPositionMs, playbackRate);
        Process process;
        try {
            process = new ProcessBuilder(args).start();
        } catch (IOException e) {
            LOG.warn("[fugu-tv] audio ffmpeg start failed tv={}: {}", tvId, e.getClass().getSimpleName());
            return;
        }
        audioProcess = process;
        audioStdout = process.getInputStream();
        closeQuietly(process.getOutputStream());
        startStderrDrain(process.getErrorStream(), audioTail, "fugu-tv-audio-err");
        Thread reader = new Thread(this::runAudioReader, "fugu-tv-audio-" + shortId(tvId));
        reader.setDaemon(true);
        audioReaderThread = reader;
        allThreads.add(reader);
        reader.start();
    }

    private void runAudioReader() {
        InputStream in = audioStdout;
        if (in == null) {
            try {
                audioEngine.endOfStream();
            } catch (Throwable ignored) {
                // best-effort shutdown
            }
            return;
        }
        byte[] buffer = new byte[AUDIO_READ_CHUNK];
        int carry = -1;
        try {
            int n;
            while (!stoppedFlag.get() && (n = in.read(buffer)) >= 0) {
                if (n == 0) {
                    continue;
                }
                byte[] chunk;
                if (carry >= 0) {
                    chunk = new byte[n + 1];
                    chunk[0] = (byte) carry;
                    System.arraycopy(buffer, 0, chunk, 1, n);
                } else {
                    chunk = Arrays.copyOf(buffer, n);
                }
                if ((chunk.length & 1) != 0) {
                    carry = chunk[chunk.length - 1];
                    chunk = Arrays.copyOf(chunk, chunk.length - 1);
                } else {
                    carry = -1;
                }
                if (chunk.length > 0) {
                    if (audioEngine.hasStarted()) {
                        audioStartedFlag.set(true);
                    }
                    audioEngine.acceptPcm(chunk);
                }
            }
        } catch (IOException e) {
            if (!stoppedFlag.get()) {
                LOG.warn("[fugu-tv] audio reader tv={} ended: {}", tvId, e.getClass().getSimpleName());
            }
        } catch (Throwable t) {
            if (!stoppedFlag.get()) {
                LOG.warn("[fugu-tv] audio reader tv={} failed: {}", tvId, t.getClass().getSimpleName());
            }
        } finally {
            try {
                audioEngine.endOfStream();
            } catch (Throwable ignored) {
                // best-effort shutdown
            }
        }
    }

    private void handleVideoExit() {
        Process process = videoProcess;
        if (process == null || lastError != null) {
            return;
        }
        try {
            if (process.isAlive()) {
                boolean exited = process.waitFor(2, TimeUnit.SECONDS);
                if (!exited) {
                    killTree(process);
                    return;
                }
            }
            int exit = process.exitValue();
            if (exit != 0) {
                fail("ffmpeg video exit " + exit + ": " + videoTail.shortSnapshot());
            } else if (framesDecodedVol == 0) {
                // Clean exit without a single frame (e.g. empty/short media): stay "finished".
                status = "finished";
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) {
            // exit state is best-effort diagnostics only
        }
    }

    private void finishPlayback() {
        if (!finished) {
            if (lastError == null && !stoppedFlag.get()) {
                status = "finished";
            }
            finished = true;
        }
        try {
            audioEngine.endOfStream();
        } catch (Throwable ignored) {
            // best-effort shutdown
        }
        killTree(audioProcess);
    }

    private void fail(String message) {
        if (lastError == null) {
            lastError = message;
        }
        status = "error";
        finished = true;
        LOG.warn("[fugu-tv] player {} error: {}", tvId, message);
    }

    // ------------------------------------------------------------ process utils

    private Thread startStderrDrain(InputStream in, StderrTail tail, String name) {
        Thread thread = new Thread(() -> {
            try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                char[] buf = new char[1024];
                int n;
                while ((n = reader.read(buf)) >= 0) {
                    if (n > 0) {
                        tail.append(new String(buf, 0, n));
                    }
                }
            } catch (Throwable ignored) {
                // drain thread ends with the process stream
            }
        }, name);
        thread.setDaemon(true);
        allThreads.add(thread);
        thread.start();
        return thread;
    }

    private static void drainTo(InputStream in, ByteArrayOutputStream out) {
        byte[] buf = new byte[8192];
        try {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) {
                    synchronized (out) {
                        out.write(buf, 0, n);
                    }
                }
            }
        } catch (Throwable ignored) {
            // stdout drain ends with the process
        }
    }

    static void killTree(Process process) {
        if (process == null) {
            return;
        }
        try {
            List<ProcessHandle> descendants = process.toHandle().descendants().toList();
            for (ProcessHandle descendant : descendants) {
                try {
                    descendant.destroyForcibly();
                } catch (Throwable ignored) {
                    // best-effort shutdown
                }
            }
        } catch (Throwable ignored) {
            // fall through to destroying the root process
        }
        try {
            process.destroyForcibly();
        } catch (Throwable ignored) {
            // best-effort shutdown
        }
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Throwable ignored) {
                // best-effort shutdown
            }
        }
    }

    private static void joinQuietly(Thread thread, long timeoutMs) {
        if (thread == null || thread == Thread.currentThread()) {
            return;
        }
        try {
            thread.join(timeoutMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String shortId(String tvId) {
        String id = tvId == null ? "unknown" : tvId;
        StringBuilder sb = new StringBuilder(Math.min(id.length(), 16));
        for (int i = 0; i < id.length() && sb.length() < 16; i++) {
            char c = id.charAt(i);
            sb.append((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') ? c : '_');
        }
        return sb.length() == 0 ? "unknown" : sb.toString();
    }

    /** Bounded tail of a child process stderr; URLs are redacted from snapshots. */
    static final class StderrTail {
        private static final int MAX_CHARS = 4096;
        private final StringBuilder builder = new StringBuilder(MAX_CHARS);

        synchronized void append(String text) {
            if (text == null || text.isEmpty()) {
                return;
            }
            builder.append(text);
            if (builder.length() > MAX_CHARS) {
                builder.delete(0, builder.length() - MAX_CHARS);
            }
        }

        synchronized String snapshot() {
            return builder.toString();
        }

        String shortSnapshot() {
            String text = snapshot().replaceAll("https?://\\S+", "<url>").trim();
            if (text.length() > 240) {
                text = text.substring(text.length() - 240);
            }
            // Keep only the last non-empty line so status text stays short.
            int nl = text.lastIndexOf('\n');
            if (nl >= 0 && nl + 1 < text.length()) {
                text = text.substring(nl + 1).trim();
            }
            return text;
        }
    }

    // ---------------------------------------------------------- argument builders

    static List<String> buildYtDlpArgs(Path ytDlp, String canonicalUrl) {
        List<String> args = new ArrayList<>();
        args.add(ytDlp.toString());
        args.add("--no-playlist");
        args.add("--no-warnings");
        args.add("--no-progress");
        args.add("--dump-single-json");
        args.add("-f");
        args.add("bestvideo[height<=360][ext=mp4][vcodec^=avc1]+bestaudio[ext=m4a]"
                + "/bestvideo[height<=360][ext=mp4]+bestaudio[ext=m4a]"
                + "/bestvideo[height<=360]+bestaudio/best");
        args.add(canonicalUrl);
        return args;
    }

    static List<String> buildVideoFfmpegArgs(Path ffmpeg, String videoUrl, long startPositionMs, double playbackRate) {
        List<String> args = new ArrayList<>();
        args.add(ffmpeg.toString());
        args.add("-hide_banner");
        args.add("-loglevel");
        args.add("error");
        args.add("-nostdin");
        args.add("-re");
        if (startPositionMs >= 500L) {
            args.add("-ss");
            args.add(formatSeconds(startPositionMs));
        }
        args.add("-i");
        args.add(videoUrl);
        args.add("-an");
        args.add("-vf");
        args.add(videoFilter(playbackRate));
        args.add("-f");
        args.add("rawvideo");
        args.add("-pix_fmt");
        args.add("rgba");
        args.add("pipe:1");
        return args;
    }

    static List<String> buildAudioFfmpegArgs(Path ffmpeg, String audioUrl, long startPositionMs, double playbackRate) {
        List<String> args = new ArrayList<>();
        args.add(ffmpeg.toString());
        args.add("-hide_banner");
        args.add("-loglevel");
        args.add("error");
        args.add("-nostdin");
        args.add("-re");
        if (startPositionMs >= 500L) {
            args.add("-ss");
            args.add(formatSeconds(startPositionMs));
        }
        args.add("-i");
        args.add(audioUrl);
        args.add("-vn");
        double rate = clampAtempoRate(playbackRate);
        if (rate != 1.0d) {
            args.add("-af");
            args.add("atempo=" + formatRate(rate));
        }
        args.add("-ac");
        args.add("2");
        args.add("-ar");
        args.add("48000");
        args.add("-f");
        args.add("s16le");
        args.add("pipe:1");
        return args;
    }

    static String videoFilter(double playbackRate) {
        double rate = Double.isFinite(playbackRate) && playbackRate > 0.0d ? playbackRate : 1.0d;
        if (rate == 1.0d) {
            return VIDEO_FILTER_BASE;
        }
        return VIDEO_FILTER_BASE + ",setpts=PTS/" + formatRate(rate);
    }

    static double clampAtempoRate(double playbackRate) {
        if (!Double.isFinite(playbackRate) || playbackRate <= 0.0d) {
            return 1.0d;
        }
        return Math.min(2.0d, Math.max(0.5d, playbackRate));
    }

    static String formatSeconds(long ms) {
        return String.format(Locale.ROOT, "%.3f", Math.max(0L, ms) / 1000.0d);
    }

    static String formatRate(double rate) {
        String formatted = String.format(Locale.ROOT, "%.4f", rate);
        int end = formatted.length();
        while (end > 0 && formatted.charAt(end - 1) == '0') {
            end--;
        }
        if (end > 0 && formatted.charAt(end - 1) == '.') {
            end--;
        }
        return formatted.substring(0, end);
    }

    // ------------------------------------------------------------------- parsing

    /**
     * Pure yt-dlp JSON parser (unit-testable without binaries or network).
     * Picks the first requested format with vcodec/acodec != "none", falling
     * back to the top-level {@code url} for any missing side. Returns null for
     * blank/invalid input or when no usable video URL is present.
     */
    static StreamUrls parseYtDlpJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonElement element = JsonParser.parseString(json);
            if (element == null || !element.isJsonObject()) {
                return null;
            }
            JsonObject root = element.getAsJsonObject();
            String videoUrl = null;
            String audioUrl = null;
            JsonElement requested = root.get("requested_formats");
            if (requested != null && requested.isJsonArray()) {
                for (JsonElement entry : requested.getAsJsonArray()) {
                    if (entry == null || !entry.isJsonObject()) {
                        continue;
                    }
                    JsonObject format = entry.getAsJsonObject();
                    String url = stringField(format, "url");
                    if (!isHttpUrl(url)) {
                        continue;
                    }
                    String vcodec = stringField(format, "vcodec");
                    String acodec = stringField(format, "acodec");
                    if (videoUrl == null && vcodec != null && !"none".equals(vcodec)) {
                        videoUrl = url;
                    }
                    if (audioUrl == null && acodec != null && !"none".equals(acodec)) {
                        audioUrl = url;
                    }
                }
            }
            String topUrl = stringField(root, "url");
            if (isHttpUrl(topUrl)) {
                if (videoUrl == null) {
                    videoUrl = topUrl;
                }
                if (audioUrl == null) {
                    audioUrl = topUrl;
                }
            }
            if (videoUrl == null) {
                return null;
            }
            String title = stringField(root, "title");
            long durationSec = 0L;
            JsonElement duration = root.get("duration");
            if (duration != null && duration.isJsonPrimitive()
                    && duration.getAsJsonPrimitive().isNumber()) {
                try {
                    durationSec = Math.max(0L, Math.round(duration.getAsDouble()));
                } catch (Throwable ignored) {
                    durationSec = 0L;
                }
            }
            return new StreamUrls(videoUrl, audioUrl, title == null ? "" : title, durationSec);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String stringField(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            return null;
        }
        return value.getAsString();
    }

    private static boolean isHttpUrl(String url) {
        if (url == null || url.length() < 8) {
            return false;
        }
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            return false;
        }
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                return false;
            }
        }
        return true;
    }
}
