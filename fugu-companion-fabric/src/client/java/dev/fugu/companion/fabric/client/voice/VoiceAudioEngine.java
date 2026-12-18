package dev.fugu.companion.fabric.client.voice;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dedicated OpenAL playback engine for voice messages (B-261).
 *
 * <p>All OpenAL calls happen on one owned daemon thread with its own
 * device/context, so voice playback never interferes with Minecraft's sound
 * engine or the Jukebox engine. One clip plays at a time; a new play or a
 * stop replaces it. If no OpenAL device is available the engine falls back
 * to silent wall-clock timing so UI state (playing/finished) stays honest.
 * The finish callback fires on the audio thread; callers marshal to the
 * client thread themselves.</p>
 */
public final class VoiceAudioEngine {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    public interface FinishCallback {
        void onFinished(long generation);
    }

    private record PlayCmd(long generation, short[] stereoPcm, int sampleRate, float gain, FinishCallback callback)
            implements Task {}

    private record StopCmd() implements Task {}

    private interface Task {}

    private final BlockingQueue<Task> queue = new LinkedBlockingQueue<>();
    private volatile boolean playing;
    private volatile long currentGeneration = -1L;
    private boolean started;

    /** Starts (once) the owned audio thread and queues playback of 48kHz interleaved stereo PCM16. */
    public void play(short[] stereoPcm, int sampleRate, float gain, long generation, FinishCallback callback) {
        if (stereoPcm == null || stereoPcm.length < 2 || sampleRate <= 0) {
            return;
        }
        ensureStarted();
        currentGeneration = generation;
        playing = true;
        queue.removeIf(task -> task instanceof PlayCmd);
        queue.offer(new PlayCmd(generation, stereoPcm, sampleRate, gain, callback));
    }

    /** Stops any queued/playing clip. The pending finish callback is dropped, never fired. */
    public void stopCurrent() {
        currentGeneration = -1L;
        playing = false;
        if (started) {
            queue.offer(new StopCmd());
        }
    }

    public boolean isPlaying() {
        return playing;
    }

    public long currentGeneration() {
        return currentGeneration;
    }

    private synchronized void ensureStarted() {
        if (started) {
            return;
        }
        started = true;
        Thread thread = new Thread(this::runLoop, "fugu-voice-audio");
        thread.setDaemon(true);
        thread.start();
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
        try {
            try {
                device = ALC10.alcOpenDevice((String) null);
                if (device != 0L) {
                    context = ALC10.alcCreateContext(device, (java.nio.IntBuffer) null);
                    if (context != 0L) {
                        ALC10.alcMakeContextCurrent(context);
                        alAvailable = true;
                    }
                }
            } catch (Throwable t) {
                LOG.warn("voice audio OpenAL unavailable: {}", t.getClass().getSimpleName());
                alAvailable = false;
            }
            while (true) {
                Task task = queue.poll(20, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (task instanceof PlayCmd play) {
                    if (alAvailable) {
                        source = cleanupSource(source, buffer);
                        buffer = 0;
                        try {
                            source = AL10.alGenSources();
                            buffer = AL10.alGenBuffers();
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
                        } catch (Throwable t) {
                            LOG.warn("voice audio play failed: {}", t.getClass().getSimpleName());
                            source = cleanupSource(source, buffer);
                            buffer = 0;
                        }
                    }
                    int frames = play.stereoPcm().length / 2;
                    long durationMs = (long) frames * 1000L / Math.max(1, play.sampleRate());
                    deadlineMs = System.currentTimeMillis() + Math.max(1L, durationMs);
                    pendingGeneration = play.generation();
                    pendingCallback = play.callback();
                } else if (task instanceof StopCmd) {
                    pendingCallback = null;
                    pendingGeneration = -1L;
                    if (alAvailable) {
                        source = cleanupSource(source, buffer);
                        buffer = 0;
                    }
                }
                if (pendingCallback != null) {
                    long now = System.currentTimeMillis();
                    boolean alDone = false;
                    if (alAvailable && source != 0) {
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
                        if (alAvailable) {
                            source = cleanupSource(source, buffer);
                            buffer = 0;
                        }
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
            if (alAvailable) {
                cleanupSource(source, buffer);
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
