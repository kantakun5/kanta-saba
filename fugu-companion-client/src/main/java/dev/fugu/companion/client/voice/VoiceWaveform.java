package dev.fugu.companion.client.voice;

import java.util.Base64;
import java.util.Objects;

/**
 * PCM waveform extraction for voice messages.
 * Produces a fixed number of RMS bins normalized to 0..255 against
 * int16 full scale (32768), plus standard Base64 encoding.
 */
public final class VoiceWaveform {

    private VoiceWaveform() {
    }

    /**
     * Computes {@code bins} RMS amplitude bins from {@code pcm[0..count)}.
     * Silence yields all zeros. Bins beyond the sample count (count &lt; bins)
     * fall back to the nearest single sample.
     */
    public static byte[] fromPcm(short[] pcm, int count, int bins) {
        Objects.requireNonNull(pcm, "pcm");
        if (count < 0 || count > pcm.length) {
            throw new IllegalArgumentException("count out of range: " + count);
        }
        if (bins <= 0) {
            throw new IllegalArgumentException("bins must be positive: " + bins);
        }
        byte[] out = new byte[bins];
        if (count == 0) {
            return out;
        }
        for (int b = 0; b < bins; b++) {
            int start = (int) ((long) b * count / bins);
            int end = (int) ((long) (b + 1) * count / bins);
            double sumSq = 0.0;
            int n;
            if (end > start) {
                for (int i = start; i < end; i++) {
                    double v = pcm[i];
                    sumSq += v * v;
                }
                n = end - start;
            } else {
                double v = pcm[Math.min(start, count - 1)];
                sumSq = v * v;
                n = 1;
            }
            double rms = Math.sqrt(sumSq / n) / 32768.0;
            int value = (int) Math.round(rms * 255.0);
            out[b] = (byte) Math.max(0, Math.min(255, value));
        }
        return out;
    }

    /** Standard Base64 (with padding) of the given bytes. */
    public static String base64(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        return Base64.getEncoder().encodeToString(bytes);
    }
}
