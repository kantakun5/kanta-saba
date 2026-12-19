package dev.fugu.companion.fabric.client.voice;

import dev.fugu.companion.client.voice.VoiceOggEncoder;
import dev.fugu.companion.fabric.media.VoiceTestTone;
import java.util.Arrays;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Microphone (or deterministic test-tone) capture on a daemon thread
 * (B-261). Collects 48kHz/16bit/mono PCM; the test tone is used only when
 * {@code fugu.voice.testSource} is explicitly set. {@link #stopCapture()}
 * closes the line, interrupts and briefly joins the capture thread.
 */
public final class VoiceRecorder {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    /** Growable, thread-safe PCM16 mono buffer capped at the 30 second limit. */
    private static final class PcmBuffer {
        private short[] data = new short[8192];
        private int count;

        synchronized void append(short[] src, int offset, int length) {
            int room = VoiceOggEncoder.MAX_SAMPLES - count;
            if (room <= 0) {
                return;
            }
            int n = Math.min(length, room);
            ensure(count + n);
            System.arraycopy(src, offset, data, count, n);
            count += n;
        }

        synchronized short[] snapshot() {
            return Arrays.copyOf(data, count);
        }

        synchronized void clear() {
            count = 0;
        }

        private void ensure(int needed) {
            if (needed <= data.length) {
                return;
            }
            int cap = data.length;
            while (cap < needed) {
                cap = Math.min(VoiceOggEncoder.MAX_SAMPLES, cap * 2);
            }
            data = Arrays.copyOf(data, cap);
        }
    }

    private final PcmBuffer buffer = new PcmBuffer();
    private volatile boolean running;
    private Thread thread;
    private TargetDataLine line;

    public boolean isRunning() {
        return running;
    }

    /** Starts capture. Throws when no microphone line supports 48kHz mono PCM16. */
    public void start() throws Exception {
        if (running) {
            return;
        }
        buffer.clear();
        if (VoiceTestTone.isEnabled()) {
            running = true;
            thread = new Thread(this::toneLoop, "fugu-voice-tone");
            thread.setDaemon(true);
            thread.start();
            return;
        }
        TargetDataLine opened = openMicrophone();
        line = opened;
        running = true;
        thread = new Thread(this::readLoop, "fugu-voice-mic");
        thread.setDaemon(true);
        thread.start();
    }

    /** Stops capture and returns the collected PCM (at most 30 seconds). */
    public short[] stopAndSnapshot() {
        stopCapture();
        return buffer.snapshot();
    }

    /** Stops capture and drops all collected audio. */
    public void discard() {
        stopCapture();
        buffer.clear();
    }

    private void stopCapture() {
        running = false;
        TargetDataLine toClose = line;
        line = null;
        if (toClose != null) {
            try {
                toClose.stop();
            } catch (Throwable ignored) {
                // best-effort close below
            }
            try {
                toClose.close();
            } catch (Throwable ignored) {
                // best-effort close
            }
        }
        Thread toJoin = thread;
        thread = null;
        if (toJoin != null) {
            toJoin.interrupt();
            if (toJoin != Thread.currentThread()) {
                try {
                    toJoin.join(600L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private void readLoop() {
        TargetDataLine active = line;
        if (active == null) {
            clearLoopState();
            return;
        }
        byte[] raw = new byte[4096];
        short[] chunk = new short[raw.length / 2];
        try {
            readLoopBody(active, raw, chunk);
        } finally {
            clearLoopState(active);
        }
    }

    private void readLoopBody(TargetDataLine active, byte[] raw, short[] chunk) {
        while (running && !Thread.currentThread().isInterrupted()) {
            int read;
            try {
                read = active.read(raw, 0, raw.length);
            } catch (Throwable t) {
                break;
            }
            if (read <= 0) {
                if (!active.isOpen()) {
                    break;
                }
                continue;
            }
            int samples = read / 2;
            for (int i = 0; i < samples; i++) {
                int lo = raw[i * 2] & 0xFF;
                int hi = raw[i * 2 + 1];
                chunk[i] = (short) (lo | (hi << 8));
            }
            buffer.append(chunk, 0, samples);
        }
    }

    private void toneLoop() {
        try {
            short[] chunk = new short[960]; // 20ms @ 48kHz
            long index = 0L;
            while (running && !Thread.currentThread().isInterrupted()) {
                VoiceTestTone.fill(chunk, 0, chunk.length, index);
                index += chunk.length;
                buffer.append(chunk, 0, chunk.length);
                try {
                    Thread.sleep(20L);
                } catch (InterruptedException e) {
                    break;
                }
            }
        } finally {
            clearLoopState();
        }
    }

    private void clearLoopState() {
        clearLoopState(null);
    }

    /**
     * Loop-exit bookkeeping: a loop that ends on its own (line closed, read
     * error) must clear {@code running} and the thread reference so the next
     * recording is not silently a no-op. Identity checks keep a dying loop
     * from clearing a newer recording's state.
     */
    private void clearLoopState(TargetDataLine active) {
        if (active != null && line == active) {
            line = null;
        }
        if (thread == Thread.currentThread()) {
            // Still the current recording: clear state so the next start()
            // is not a no-op. (After stopCapture() the field is already null
            // and running already false; a stale loop must not clobber a
            // newer recording's state, hence the identity check.)
            thread = null;
            running = false;
        }
    }

    private static TargetDataLine openMicrophone() throws Exception {
        AudioFormat format = VoiceInputDevices.FORMAT;
        Exception last = null;
        // B-281: prefer the user-selected microphone; any failure falls back
        // to the existing system-default acquisition below (never blocks recording).
        String selected = VoiceInputSettings.selectedDevice();
        if (!selected.isEmpty()) {
            try {
                javax.sound.sampled.Line.Info selectedInfo =
                        new TargetDataLine.Info(TargetDataLine.class, format);
                for (Mixer.Info info : AudioSystem.getMixerInfo()) {
                    try {
                        if (!VoiceInputDevices.mixerKey(info.getName(), info.getDescription())
                                .equals(selected)) {
                            continue;
                        }
                        Mixer mixer = AudioSystem.getMixer(info);
                        if (!mixer.isLineSupported(selectedInfo)) {
                            continue;
                        }
                        TargetDataLine candidate = (TargetDataLine) mixer.getLine(selectedInfo);
                        candidate.open(format);
                        candidate.start();
                        return candidate;
                    } catch (Exception e) {
                        last = e;
                    }
                }
            } catch (Exception e) {
                last = e;
            }
            LOG.warn(
                    "selected microphone unavailable, falling back to system default: {}",
                    VoiceInputDevices.deviceNameFromKey(selected));
        }
        try {
            TargetDataLine candidate = AudioSystem.getTargetDataLine(format);
            candidate.open(format);
            candidate.start();
            return candidate;
        } catch (Exception e) {
            last = e;
        }
        javax.sound.sampled.Line.Info lineInfo =
                new TargetDataLine.Info(TargetDataLine.class, format);
        for (Mixer.Info info : AudioSystem.getMixerInfo()) {
            Mixer mixer;
            try {
                mixer = AudioSystem.getMixer(info);
                if (!mixer.isLineSupported(lineInfo)) {
                    continue;
                }
                TargetDataLine candidate = (TargetDataLine) mixer.getLine(lineInfo);
                candidate.open(format);
                candidate.start();
                return candidate;
            } catch (Exception e) {
                last = e;
            }
        }
        LineUnavailableException unavailable =
                new LineUnavailableException("no microphone line supports 48kHz mono PCM16");
        if (last != null) {
            unavailable.initCause(last);
        }
        throw unavailable;
    }
}
