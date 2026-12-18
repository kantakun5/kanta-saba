package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Opt-in continuous frame recorder for real-client evidence runs (B-245c supplement).
 *
 * <p>Enabled only when the {@code FUGU_BOT_FRAMES_DIR} environment variable is set; otherwise
 * completely inactive. {@code FUGU_BOT_FRAMES_FPS} optionally overrides the capture rate
 * (default 20, clamped to 5..30). Frames are written as {@code frame_%05d.png} under
 * {@code <FUGU_BOT_FRAMES_DIR>/<botUser>/} so they can later be encoded into Animated WebP.
 * Runs alongside the existing scenarios without altering their behaviour.
 */
public final class FrameCaptureRecorder {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final String FRAMES_DIR_ENV = "FUGU_BOT_FRAMES_DIR";
    private static final String FRAMES_FPS_ENV = "FUGU_BOT_FRAMES_FPS";
    private static final int DEFAULT_FPS = 20;
    private static final int MIN_FPS = 5;
    private static final int MAX_FPS = 30;

    private static boolean registered;

    private final Path outDir;
    private final int fps;
    private final long intervalNanos;
    private final AtomicBoolean inFlight = new AtomicBoolean(false);
    private final AtomicInteger nextIndex = new AtomicInteger(0);
    private final AtomicInteger framesWritten = new AtomicInteger(0);
    private final AtomicInteger errorCount = new AtomicInteger(0);
    private final AtomicReference<Throwable> lastError = new AtomicReference<>();
    private volatile long nextCaptureNanos;

    private FrameCaptureRecorder(Path outDir, int fps) {
        this.outDir = outDir;
        this.fps = fps;
        this.intervalNanos = 1_000_000_000L / fps;
    }

    /** Registers the recorder only when {@code FUGU_BOT_FRAMES_DIR} is set. Safe to call repeatedly. */
    public static synchronized void registerIfRequested() {
        if (registered) {
            return;
        }
        String framesDirRaw = System.getenv(FRAMES_DIR_ENV);
        if (framesDirRaw == null || framesDirRaw.isBlank()) {
            return;
        }
        try {
            int fps = parseFps(System.getenv(FRAMES_FPS_ENV));
            String safeUser = sanitizeUser(System.getProperty("fugu.bot.user", "fugubot1"));
            Path outDir = Path.of(framesDirRaw.trim()).resolve(safeUser);
            FrameCaptureRecorder recorder = new FrameCaptureRecorder(outDir, fps);
            ClientTickEvents.END_CLIENT_TICK.register(recorder::onEndTick);
            registered = true;
            try {
                Runtime.getRuntime()
                        .addShutdownHook(
                                new Thread(
                                        recorder::writeSummaryQuietly,
                                        "fugu-frame-capture-summary"));
            } catch (Throwable t) {
                LOG.warn("FrameCaptureRecorder shutdown hook registration failed", t);
            }
            LOG.info("FrameCaptureRecorder enabled dir={} fps={}", outDir, fps);
        } catch (Throwable t) {
            LOG.warn(
                    "FrameCaptureRecorder registration failed; continuing without frame capture",
                    t);
        }
    }

    private void onEndTick(Minecraft client) {
        boolean claimed = false;
        boolean callbackQueued = false;
        try {
            // Skip title screen / disconnect: only capture while in-world. Screens (e.g. the
            // life UI) are captured on purpose, so client.gui.screen() is not consulted here.
            if (client == null
                    || client.gameRenderer == null
                    || client.level == null
                    || client.player == null) {
                return;
            }
            long nowNanos = System.nanoTime();
            if (nowNanos < nextCaptureNanos) {
                return;
            }
            if (!inFlight.compareAndSet(false, true)) {
                return;
            }
            claimed = true;
            nextCaptureNanos = nowNanos + intervalNanos;
            int index = nextIndex.getAndIncrement();
            appendTiming(index);
            Path outPath =
                    outDir.resolve(String.format(Locale.ROOT, "frame_%05d.png", index));
            Screenshot.takeScreenshot(
                    client.gameRenderer.mainRenderTarget(),
                    img -> {
                        try (NativeImage nativeImage = img) {
                            Files.createDirectories(outDir);
                            nativeImage.writeToFile(outPath);
                            framesWritten.incrementAndGet();
                        } catch (Throwable t) {
                            recordError(t);
                        } finally {
                            inFlight.set(false);
                        }
                    });
            callbackQueued = true;
        } catch (Throwable t) {
            recordError(t);
            if (claimed && !callbackQueued) {
                inFlight.set(false);
            }
        }
    }

    private void appendTiming(int index) {
        try {
            Files.createDirectories(outDir);
            String line = index + "\t" + System.currentTimeMillis() + "\n";
            Files.writeString(
                    outDir.resolve("timing.tsv"),
                    line,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            LOG.warn("Failed to append frame timing index={}", index, e);
        }
    }

    private void recordError(Throwable t) {
        int count = errorCount.incrementAndGet();
        lastError.compareAndSet(null, t);
        if (count <= 3) {
            LOG.warn("Frame capture failed (error #{})", count, t);
        } else {
            LOG.debug("Frame capture failed (error #{})", count, t);
        }
    }

    private void writeSummaryQuietly() {
        try {
            writeSummary();
        } catch (Throwable ignored) {
            // Best effort at JVM shutdown: never fail shutdown because of the summary.
        }
    }

    private void writeSummary() throws IOException {
        Files.createDirectories(outDir);
        String line =
                "frames="
                        + framesWritten.get()
                        + " errors="
                        + errorCount.get()
                        + " fps="
                        + fps
                        + " dir="
                        + outDir
                        + "\n";
        Files.writeString(
                outDir.resolve("capture-summary.txt"),
                line,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
    }

    private static int parseFps(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_FPS;
        }
        try {
            return Math.max(MIN_FPS, Math.min(MAX_FPS, Integer.parseInt(raw.trim())));
        } catch (NumberFormatException e) {
            return DEFAULT_FPS;
        }
    }

    private static String sanitizeUser(String rawUser) {
        String trimmed = rawUser == null ? "" : rawUser.trim();
        if (trimmed.isEmpty()) {
            trimmed = "fugubot1";
        }
        StringBuilder sb = new StringBuilder(trimmed.length());
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            boolean allowed =
                    (c >= 'A' && c <= 'Z')
                            || (c >= 'a' && c <= 'z')
                            || (c >= '0' && c <= '9')
                            || c == '_'
                            || c == '-';
            sb.append(allowed ? c : '_');
        }
        String safe = sb.toString();
        return safe.isEmpty() ? "fugubot1" : safe;
    }
}
