package dev.fugu.companion.fabric.media;

/**
 * Deterministic test tone used instead of the microphone only when the
 * {@code fugu.voice.testSource} system property is explicitly set (B-261
 * real-client verification). Normal launches never enable it. The sample at
 * a given absolute index is a pure function of that index, so recordings are
 * reproducible regardless of chunk timing.
 */
public final class VoiceTestTone {
    public static final String PROPERTY = "fugu.voice.testSource";
    public static final int SAMPLE_RATE = 48_000;
    public static final int FREQUENCY_HZ = 440;
    public static final int AMPLITUDE = 12_000;

    private VoiceTestTone() {}

    public static boolean isEnabled() {
        return isEnabled(System.getProperty(PROPERTY));
    }

    static boolean isEnabled(String raw) {
        if (raw == null) {
            return false;
        }
        String v = raw.trim();
        return !v.isEmpty() && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off") && !v.equals("0");
    }

    /** 440Hz sine sample (mono PCM16) at absolute sample {@code index}. */
    public static short sampleAt(long index) {
        double phase = 2.0 * Math.PI * FREQUENCY_HZ * (double) index / SAMPLE_RATE;
        int v = (int) Math.round(Math.sin(phase) * AMPLITUDE);
        if (v > Short.MAX_VALUE) {
            v = Short.MAX_VALUE;
        }
        if (v < Short.MIN_VALUE) {
            v = Short.MIN_VALUE;
        }
        return (short) v;
    }

    /** Fills {@code dst[dstOffset..dstOffset+count)} with samples starting at absolute index. */
    public static void fill(short[] dst, int dstOffset, int count, long startIndex) {
        for (int i = 0; i < count; i++) {
            dst[dstOffset + i] = sampleAt(startIndex + i);
        }
    }
}
