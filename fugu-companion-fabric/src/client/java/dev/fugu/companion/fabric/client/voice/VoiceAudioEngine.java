package dev.fugu.companion.fabric.client.voice;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.lwjgl.openal.AL;
import org.lwjgl.openal.ALC;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dedicated OpenAL playback engine for voice messages (B-261).
 *
 * <p>All OpenAL calls happen on one owned daemon thread with its own
 * device/context. The thread opens the Minecraft-selected sound device when
 * one is named (default device otherwise), makes its own context current and
 * then creates capabilities on that thread via
 * {@code AL.createCapabilities(ALC.createCapabilities(device))} (LWJGL
 * contract), so voice playback never depends on Minecraft's/Jukebox's
 * initialization. One clip plays at a time; a new play or a stop replaces it.</p>
 *
 * <p>Honest failure handling: {@link #play} returns false when the device or
 * context cannot be initialized, and a playback failure on the audio thread
 * reports {@link FinishCallback#onFailed}. There is no silent wall-clock
 * "success" fallback. {@link #close} stops the source, destroys the context,
 * closes the device and ends the thread; the next {@link #play} reopens a
 * fresh device/context. The finish/failure callbacks fire on the audio
 * thread; callers marshal to the client thread themselves.</p>
 */
public final class VoiceAudioEngine {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    public interface FinishCallback {
        void onFinished(long generation);

        /** Playback failed after {@code play()} returned true (device/source error). */
        default void onFailed(long generation, String reason) {}
    }

    private record PlayCmd(long generation, short[] stereoPcm, int sampleRate, float gain, FinishCallback callback)
            implements Task {}

    private record StopCmd() implements Task {}

    private record ShutdownCmd() implements Task {}

    private interface Task {}

    private final BlockingQueue<Task> queue = new LinkedBlockingQueue<>();
    private final Object lifecycleLock = new Object();
    private volatile boolean playing;
    private volatile long currentGeneration = -1L;
    private volatile String preferredDeviceName;
    private volatile boolean initOk;
    private boolean started;
    private boolean shutdownRequested;
    private Thread audioThread;
    private CountDownLatch initLatch = new CountDownLatch(0);

    /**
     * Names the Minecraft-selected sound device for the next fresh
     * initialization (null/blank = system default device). Has no effect on
     * an already-running thread; callers set it before each {@link #play}.
     */
    public void setPreferredDeviceName(String name) {
        preferredDeviceName = name == null || name.isBlank() ? null : name.trim();
    }

    /**
     * Starts (once, or again after {@link #close}) the owned audio thread and
     * queues playback of 48kHz interleaved stereo PCM16.
     *
     * @return true only when OpenAL initialized on this thread and the clip
     *     was queued; false on invalid input, initialization failure, or a
     *     concurrent close. Callers must not show a "playing" state on false.
     */
    public boolean play(short[] stereoPcm, int sampleRate, float gain, long generation, FinishCallback callback) {
        if (stereoPcm == null || stereoPcm.length < 2 || sampleRate <= 0) {
            return false;
        }
        CountDownLatch latch = awaitReadyThread();
        if (latch == null) {
            return false;
        }
        boolean ready;
        try {
            ready = latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (!ready || !initOk) {
            return false;
        }
        synchronized (lifecycleLock) {
            if (shutdownRequested || !started) {
                return false;
            }
        }
        currentGeneration = generation;
        playing = true;
        queue.removeIf(task -> task instanceof PlayCmd);
        queue.offer(new PlayCmd(generation, stereoPcm, sampleRate, gain, callback));
        return true;
    }

    /** Stops any queued/playing clip. The pending finish callback is dropped, never fired. */
    public void stopCurrent() {
        currentGeneration = -1L;
        playing = false;
        synchronized (lifecycleLock) {
            if (!started) {
                return;
            }
        }
        queue.offer(new StopCmd());
    }

    /**
     * Stops playback and releases the audio thread: the queued shutdown makes
     * the thread clean up its source/buffer, destroy the context and close
     * the device. Non-blocking; a following {@link #play} waits for the old
     * thread to finish tearing down and then reopens fresh.
     */
    public void close() {
        boolean shouldQueue = false;
        synchronized (lifecycleLock) {
            if (started && !shutdownRequested) {
                shutdownRequested = true;
                shouldQueue = true;
            }
        }
        currentGeneration = -1L;
        playing = false;
        if (shouldQueue) {
            queue.offer(new ShutdownCmd());
        }
    }

    public boolean isPlaying() {
        return playing;
    }

    public long currentGeneration() {
        return currentGeneration;
    }

    /**
     * Ensures an audio thread exists (restarting it after a close or an
     * abnormal exit) and returns the latch that thread counts down once
     * initialization has succeeded or failed. Returns null only when a stale
     * thread could not be retired within the wait budget.
     */
    private CountDownLatch awaitReadyThread() {
        for (int attempt = 0; attempt < 3; attempt++) {
            Thread stale = null;
            CountDownLatch latch;
            synchronized (lifecycleLock) {
                if (audioThread != null && !audioThread.isAlive()) {
                    // Dead thread whose exit cleanup has not run yet, or an
                    // abnormal exit: allow a fresh start below.
                    started = false;
                    shutdownRequested = false;
                    audioThread = null;
                }
                if (started && shutdownRequested && audioThread != null && audioThread.isAlive()) {
                    stale = audioThread;
                    latch = null;
                } else {
                    if (!started) {
                        started = true;
                        shutdownRequested = false;
                        initOk = false;
                        // Drop any stale shutdown queued for a previous thread
                        // lifecycle, or the fresh thread would exit immediately.
                        queue.removeIf(task -> task instanceof ShutdownCmd);
                        initLatch = new CountDownLatch(1);
                        Thread thread = new Thread(this::runLoop, "fugu-voice-audio");
                        thread.setDaemon(true);
                        audioThread = thread;
                        thread.start();
                    }
                    latch = initLatch;
                }
            }
            if (stale == null) {
                return latch;
            }
            try {
                stale.join(2_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    private void runLoop() {
        long device = 0L;
        long context = 0L;
        boolean alAvailable = false;
        int source = 0;
        int buffer = 0;
        FinishCallback pendingCallback = null;
        long pendingGeneration = -1L;
        long deadlineMs = 0L;
        CountDownLatch latch;
        synchronized (lifecycleLock) {
            latch = initLatch;
        }
        try {
            try {
                String preferred = preferredDeviceName;
                if (preferred != null && !preferred.isBlank()) {
                    try {
                        device = ALC10.alcOpenDevice(preferred);
                    } catch (Throwable ignored) {
                        device = 0L;
                    }
                }
                if (device == 0L) {
                    device = ALC10.alcOpenDevice((String) null);
                }
                if (device != 0L) {
                    context = ALC10.alcCreateContext(device, (java.nio.IntBuffer) null);
                    if (context != 0L && ALC10.alcMakeContextCurrent(context)) {
                        // LWJGL contract: capabilities must be created for this
                        // device/context on the thread that made it current.
                        AL.createCapabilities(ALC.createCapabilities(device));
                        alAvailable = true;
                    }
                }
            } catch (Throwable t) {
                LOG.warn("voice audio OpenAL unavailable: {}", t.getClass().getSimpleName());
                alAvailable = false;
            }
            initOk = alAvailable;
            if (latch != null) {
                latch.countDown();
            }
            if (!alAvailable) {
                // No silent fallback: release partial resources and end the
                // thread so play() callers see a clean initialization failure.
                cleanupDevice(context, device);
                context = 0L;
                device = 0L;
                return;
            }
            while (true) {
                Task task = queue.poll(20, TimeUnit.MILLISECONDS);
                if (task instanceof ShutdownCmd) {
                    break;
                } else if (task instanceof PlayCmd play) {
                    boolean playStarted = false;
                    source = cleanupSource(source, buffer);
                    buffer = 0;
                    try {
                        source = AL10.alGenSources();
                        buffer = AL10.alGenBuffers();
                        if (source == 0 || buffer == 0) {
                            throw new IllegalStateException("OpenAL source/buffer allocation failed");
                        }
                        var nativePcm = MemoryUtil.memAllocShort(play.stereoPcm().length);
                        try {
                            nativePcm.put(play.stereoPcm());
                            nativePcm.flip();
                            AL10.alBufferData(buffer, AL10.AL_FORMAT_STEREO16, nativePcm, play.sampleRate());
                        } finally {
                            MemoryUtil.memFree(nativePcm);
                        }
                        AL10.alSourcei(source, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
                        AL10.alSource3f(source, AL10.AL_POSITION, 0.0f, 0.0f, 0.0f);
                        AL10.alSourcef(source, AL10.AL_GAIN, Math.max(0.0f, Math.min(1.0f, play.gain())));
                        AL10.alSourceQueueBuffers(source, buffer);
                        AL10.alSourcePlay(source);
                        if (AL10.alGetError() != AL10.AL_NO_ERROR) {
                            throw new IllegalStateException("OpenAL playback failed");
                        }
                        playStarted = AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE) == AL10.AL_PLAYING
                                || AL10.alGetSourcei(source, AL10.AL_BUFFERS_QUEUED) > 0;
                    } catch (Throwable t) {
                        LOG.warn("voice audio play failed: {}", t.getClass().getSimpleName());
                        playStarted = false;
                    }
                    if (!playStarted) {
                        source = cleanupSource(source, buffer);
                        buffer = 0;
                        pendingCallback = null;
                        pendingGeneration = -1L;
                        if (play.generation() == currentGeneration) {
                            playing = false;
                        }
                        if (play.callback() != null && play.generation() == currentGeneration) {
                            try {
                                play.callback().onFailed(play.generation(), "PLAY_FAILED");
                            } catch (Throwable t) {
                                LOG.warn("voice audio fail callback failed: {}", t.getClass().getSimpleName());
                            }
                        }
                        continue;
                    }
                    int frames = play.stereoPcm().length / 2;
                    long durationMs = (long) frames * 1000L / Math.max(1, play.sampleRate());
                    deadlineMs = System.currentTimeMillis() + Math.max(1L, durationMs);
                    pendingGeneration = play.generation();
                    pendingCallback = play.callback();
                } else if (task instanceof StopCmd) {
                    pendingCallback = null;
                    pendingGeneration = -1L;
                    source = cleanupSource(source, buffer);
                    buffer = 0;
                }
                if (pendingCallback != null) {
                    long now = System.currentTimeMillis();
                    boolean alDone = false;
                    if (source != 0) {
                        try {
                            int processed = AL10.alGetSourcei(source, AL10.AL_BUFFERS_PROCESSED);
                            int state = AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE);
                            alDone = processed >= 1 && state != AL10.AL_PLAYING;
                        } catch (Throwable ignored) {
                            alDone = false;
                        }
                    }
                    if (now >= deadlineMs || (alDone && now >= deadlineMs - 250L)) {
                        FinishCallback callback = pendingCallback;
                        long generation = pendingGeneration;
                        pendingCallback = null;
                        pendingGeneration = -1L;
                        source = cleanupSource(source, buffer);
                        buffer = 0;
                        if (generation == currentGeneration) {
                            playing = false;
                            try {
                                callback.onFinished(generation);
                            } catch (Throwable t) {
                                LOG.warn("voice audio finish callback failed: {}", t.getClass().getSimpleName());
                            }
                        }
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            LOG.warn("voice audio thread ended: {}", t.getClass().getSimpleName());
        } finally {
            if (latch != null) {
                latch.countDown();
            }
            if (source != 0 || buffer != 0) {
                cleanupSource(source, buffer);
            }
            if (context != 0L || device != 0L) {
                cleanupDevice(context, device);
            }
            // Always leave lifecycle state honest, even on abnormal exit.
            synchronized (lifecycleLock) {
                if (audioThread == Thread.currentThread()) {
                    audioThread = null;
                    started = false;
                    shutdownRequested = false;
                }
            }
            initOk = false;
            playing = false;
            currentGeneration = -1L;
        }
    }

    private static void cleanupDevice(long context, long device) {
        if (context != 0L) {
            try {
                ALC10.alcMakeContextCurrent(0L);
            } catch (Throwable ignored) {
                // best-effort cleanup
            }
            try {
                ALC10.alcDestroyContext(context);
            } catch (Throwable ignored) {
                // best-effort cleanup
            }
        }
        if (device != 0L) {
            try {
                ALC10.alcCloseDevice(device);
            } catch (Throwable ignored) {
                // best-effort cleanup
            }
        }
    }

    private static int cleanupSource(int source, int buffer) {
        if (source != 0) {
            try {
                AL10.alSourceStop(source);
                int queued = AL10.alGetSourcei(source, AL10.AL_BUFFERS_QUEUED);
                while (queued-- > 0) {
                    AL10.alSourceUnqueueBuffers(source);
                }
            } catch (Throwable ignored) {
                // best-effort cleanup
            }
            try {
                AL10.alDeleteSources(source);
            } catch (Throwable ignored) {
                // best-effort cleanup
            }
        }
        if (buffer != 0) {
            try {
                AL10.alDeleteBuffers(buffer);
            } catch (Throwable ignored) {
                // best-effort cleanup
            }
        }
        return 0;
    }
}
