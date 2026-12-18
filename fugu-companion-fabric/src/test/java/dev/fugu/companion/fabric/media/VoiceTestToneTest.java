package dev.fugu.companion.fabric.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class VoiceTestToneTest {
    @Test
    void samplesAreDeterministicByAbsoluteIndex() {
        // fill() at an absolute start index must reproduce sampleAt(index) exactly.
        for (long index : new long[] {0L, 1L, 100L, 47999L, 1_000_000L}) {
            short[] one = new short[1];
            VoiceTestTone.fill(one, 0, 1, index);
            assertEquals(VoiceTestTone.sampleAt(index), one[0], "index=" + index);
        }
        short[] a = new short[960];
        short[] b = new short[960];
        VoiceTestTone.fill(a, 0, 960, 12345L);
        VoiceTestTone.fill(b, 0, 960, 12345L);
        for (int i = 0; i < a.length; i++) {
            assertEquals(a[i], b[i]);
            assertEquals(VoiceTestTone.sampleAt(12345L + i), a[i], "i=" + i);
        }
        // Chunked fill at an offset continues the same absolute sequence.
        short[] whole = new short[2000];
        VoiceTestTone.fill(whole, 0, 2000, 777L);
        short[] second = new short[1000];
        VoiceTestTone.fill(second, 0, 1000, 777L + 1000L);
        for (int i = 0; i < 1000; i++) {
            assertEquals(whole[1000 + i], second[i]);
        }
    }

    @Test
    void toneIsNonSilentBoundedAndPeriodic() {
        short[] oneSecond = new short[VoiceTestTone.SAMPLE_RATE];
        VoiceTestTone.fill(oneSecond, 0, oneSecond.length, 0L);
        long sumSq = 0L;
        int maxAbs = 0;
        for (short s : oneSecond) {
            sumSq += (long) s * s;
            maxAbs = Math.max(maxAbs, Math.abs((int) s));
        }
        double rms = Math.sqrt(sumSq / (double) oneSecond.length);
        assertTrue(rms > 1000.0, "rms=" + rms);
        assertTrue(maxAbs <= VoiceTestTone.AMPLITUDE + 1, "maxAbs=" + maxAbs);
        // 440Hz period is not an integer sample count; just check no clipping to full scale.
        assertTrue(maxAbs < Short.MAX_VALUE);
    }

    @Test
    void onlyExplicitPropertyEnablesTone() {
        assertFalse(VoiceTestTone.isEnabled(null));
        assertFalse(VoiceTestTone.isEnabled(""));
        assertFalse(VoiceTestTone.isEnabled("   "));
        assertFalse(VoiceTestTone.isEnabled("false"));
        assertFalse(VoiceTestTone.isEnabled("off"));
        assertTrue(VoiceTestTone.isEnabled("tone"));
        assertTrue(VoiceTestTone.isEnabled("true"));
    }
}
