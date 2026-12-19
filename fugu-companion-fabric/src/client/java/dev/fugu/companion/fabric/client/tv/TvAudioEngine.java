package dev.fugu.companion.fabric.client.tv;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.lwjgl.openal.AL;
import org.lwjgl.openal.ALC;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Streaming OpenAL player for Fugu TV audio (B-280): 48 kHz interleaved stereo
 * PCM16 fed chunk-by-chunk from the ffmpeg audio pipe.
 *
 * <p>Follows the {@code VoiceAudioEngine} pattern: one owned daemon thread with
 * its own device/context, capabilities created on that thread. Playback is 2D
 * (relative source, fixed gain); distance attenuation is intentionally omitted
 * for Wave 3. All failures are contained: {@link #start()} returns false and
 * {@link #acceptPcm(byte[])} drops audio instead of throwing, so video playback
 * is never blocked by audio problems.</p>
 */
public final class TvAudioEngine {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    public static final int SAMPLE_RATE = 48_000;
    public static final int CHANNELS = 2;

    private static final int BUFFER_COUNT = 6;
    private static final int MAX_BUFFER_BYTES = 65_536;
    private static final int QUEUE_CAPACITY = 128;

    private final BlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final Object lifecycleLock = new Object();

    private volatile Thread audioThread;
    private volatile CountDownLatch initLatch = new CountDownLatch(0);
    private volatile boolean initOk;
    private volatile boolean everStarted;
    private volatile boolean finished;
    private volatile boolean stopped;
    private volatile boolean endOfStream;
    private volatile long bytesAccepted;

    /** Starts the audio thread (or waits for an in-flight start). True only when OpenAL initialized. */
    public boolean start() {
        CountDownLatch latch;
        synchronized (lifecycleLock) {
            Thread existing = audioThread;
            if (existing != null && existing.isAlive()) {
                latch = initLatch;
            } else {
                queue.clear();
                stopped = false;
                endOfStream = false;
                finished = false;
                initOk = false;
                everStarted = false;
                initLatch = new CountDownLatch(1);
                latch = initLatch;
                Thread thread = new Thread(this::runLoop, "fugu-tv-audio");
                thread.setDaemon(true);
                audioThread = thread;
                thread.start();
            }
        }
        try {
            latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return isStarted();
    }

    /** True while the audio thread is alive, initialized and not stopped. */
    public boolean isStarted() {
        Thread thread = audioThread;
        return !stopped && initOk && thread != null && thread.isAlive();
    }

    /** True once the source has actually entered the playing state at least once. */
    public boolean hasStarted() {
        return everStarted;
    }

    /** True after end-of-stream was signalled and the queued buffers drained. */
    public boolean isFinished() {
        return finished;
    }

    public long bytesAccepted() {
        return bytesAccepted;
    }

    /**
     * Queues one PCM16 chunk for playback. Non-blocking: when the queue is full
     * the oldest queued chunk is dropped (latency stays bounded). Returns false
     * when audio is unavailable, stopped, or past end-of-stream.
     */
    public boolean acceptPcm(byte[] chunk) {
        if (chunk == null || chunk.length < 4 || stopped || endOfStream) {
            return false;
        }
        Thread thread = audioThread;
        if (thread == null || !thread.isAlive()) {
            return false;
        }
        int aligned = chunk.length & ~1;
        byte[] copy = aligned == chunk.length ? chunk : java.util.Arrays.copyOf(chunk, aligned);
        if (!queue.offer(copy)) {
            queue.poll();
            if (!queue.offer(copy)) {
                return false;
            }
        }
        bytesAccepted += aligned;
        return true;
    }

    /** Signals that no more PCM will arrive; queued buffers play out, then finished is set. */
    public void endOfStream() {
        endOfStream = true;
    }

    /** Idempotent: stops playback, closes source/buffers/context/device and ends the thread. */
    public void stop() {
        Thread thread;
        synchronized (lifecycleLock) {
            stopped = true;
            endOfStream = true;
            thread = audioThread;
        }
        queue.clear();
        if (thread != null && thread != Thread.currentThread()) {
            thread.interrupt();
            try {
                thread.join(1_500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void runLoop() {
        CountDownLatch latch = initLatch;
        long device = 0L;
        long context = 0L;
        int source = 0;
        int[] buffers = new int[BUFFER_COUNT];
        ByteBuffer[] nativeBuffers = new ByteBuffer[BUFFER_COUNT];
        boolean alAvailable = false;
        try {
            try {
                device = ALC10.alcOpenDevice((String) null);
                if (device != 0L) {
                    context = ALC10.alcCreateContext(device, (java.nio.IntBuffer) null);
                    if (context != 0L && ALC10.alcMakeContextCurrent(context)) {
                        AL.createCapabilities(ALC.createCapabilities(device));
                        alAvailable = true;
                    }
                }
            } catch (Throwable t) {
                LOG.warn("tv audio OpenAL unavailable: {}", t.getClass().getSimpleName());
                alAvailable = false;
            }
            initOk = alAvailable;
            latch.countDown();
            if (!alAvailable) {
                return;
            }
            source = AL10.alGenSources();
            for (int i = 0; i < BUFFER_COUNT; i++) {
                buffers[i] = AL10.alGenBuffers();
                nativeBuffers[i] = MemoryUtil.memAlloc(MAX_BUFFER_BYTES);
            }
            if (source == 0 || buffers[0] == 0) {
                throw new IllegalStateException("OpenAL source/buffer allocation failed");
            }
            AL10.alSourcei(source, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
            AL10.alSource3f(source, AL10.AL_POSITION, 0.0f, 0.0f, 0.0f);
            AL10.alSourcef(source, AL10.AL_GAIN, 1.0f);

            ArrayDeque<Integer> freeSlots = new ArrayDeque<>();
            for (int i = BUFFER_COUNT - 1; i >= 0; i--) {
                freeSlots.addLast(i);
            }
            byte[] pending = null;
            int pendingOffset = 0;
            boolean loggedError = false;

            while (!stopped) {
                try {
                    // Reclaim processed buffers back into the free pool.
                    int processed = AL10.alGetSourcei(source, AL10.AL_BUFFERS_PROCESSED);
                    for (int i = 0; i < processed; i++) {
                        int done = AL10.alSourceUnqueueBuffers(source);
                        for (int slot = 0; slot < BUFFER_COUNT; slot++) {
                            if (buffers[slot] == done) {
                                freeSlots.addLast(slot);
                                break;
                            }
                        }
                    }
                    if (pending == null && !endOfStream) {
                        pending = queue.poll(20, TimeUnit.MILLISECONDS);
                        pendingOffset = 0;
                    } else if (pending == null) {
                        pending = queue.poll(20, TimeUnit.MILLISECONDS);
                        pendingOffset = 0;
                    }
                    if (pending != null && !freeSlots.isEmpty()) {
                        int remaining = pending.length - pendingOffset;
                        int n = Math.min(MAX_BUFFER_BYTES, remaining) & ~3;
                        if (n <= 0) {
                            pending = null;
                            pendingOffset = 0;
                        } else {
                            int slot = freeSlots.pollFirst();
                            ByteBuffer nativePcm = nativeBuffers[slot];
                            nativePcm.clear();
                            nativePcm.put(pending, pendingOffset, n);
                            nativePcm.flip();
                            AL10.alBufferData(buffers[slot], AL10.AL_FORMAT_STEREO16, nativePcm, SAMPLE_RATE);
                            AL10.alSourceQueueBuffers(source, buffers[slot]);
                            pendingOffset += n;
                            if (pendingOffset >= pending.length) {
                                pending = null;
                                pendingOffset = 0;
                            }
                        }
                    }
                    int queuedCount = AL10.alGetSourcei(source, AL10.AL_BUFFERS_QUEUED);
                    int state = AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE);
                    if (state == AL10.AL_PLAYING) {
                        everStarted = true;
                    }
                    boolean drained = endOfStream && pending == null && queue.isEmpty();
                    if (queuedCount > 0 && state != AL10.AL_PLAYING && (queuedCount >= 2 || drained)) {
                        AL10.alSourcePlay(source);
                        everStarted = true;
                        state = AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE);
                        if (state == AL10.AL_PLAYING) {
                            everStarted = true;
                        }
                    }
                    if (drained && queuedCount == 0) {
                        finished = true;
                    }
                    if (pending != null && freeSlots.isEmpty()) {
                        // All buffers queued: briefly back off instead of spinning.
                        Thread.sleep(5L);
                    }
                } catch (InterruptedException e) {
                    break;
                } catch (Throwable t) {
                    if (!loggedError) {
                        loggedError = true;
                        LOG.warn("tv audio loop error: {}", t.getClass().getSimpleName());
                    }
                    initOk = false;
                    break;
                }
            }
        } catch (Throwable t) {
            LOG.warn("tv audio thread ended: {}", t.getClass().getSimpleName());
        } finally {
            latch.countDown();
            if (source != 0) {
                try {
                    AL10.alSourceStop(source);
                    int queued = AL10.alGetSourcei(source, AL10.AL_BUFFERS_QUEUED);
                    for (int i = 0; i < queued; i++) {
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
            for (int i = 0; i < BUFFER_COUNT; i++) {
                if (buffers[i] != 0) {
                    try {
                        AL10.alDeleteBuffers(buffers[i]);
                    } catch (Throwable ignored) {
                        // best-effort cleanup
                    }
                }
                if (nativeBuffers[i] != null) {
                    try {
                        MemoryUtil.memFree(nativeBuffers[i]);
                    } catch (Throwable ignored) {
                        // best-effort cleanup
                    }
                }
            }
            cleanupDevice(context, device);
            synchronized (lifecycleLock) {
                if (audioThread == Thread.currentThread()) {
                    audioThread = null;
                }
            }
            initOk = false;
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
}
