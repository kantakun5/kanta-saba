package dev.fugu.companion.client.voice;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class VoiceWaveformTest {

    @Test
    void silenceIsAllZero() {
        byte[] w = VoiceWaveform.fromPcm(new short[4800], 4800, 64);
        assertEquals(64, w.length);
        for (byte b : w) {
            assertEquals(0, b & 0xFF);
        }
    }

    @Test
    void sineIsNonZeroAndScalesWithAmplitude() {
        short[] quiet = sine(4800, 0.1);
        short[] loud = sine(4800, 0.9);
        byte[] wq = VoiceWaveform.fromPcm(quiet, quiet.length, 64);
        byte[] wl = VoiceWaveform.fromPcm(loud, loud.length, 64);
        int maxQ = 0;
        int maxL = 0;
        for (int i = 0; i < 64; i++) {
            maxQ = Math.max(maxQ, wq[i] & 0xFF);
            maxL = Math.max(maxL, wl[i] & 0xFF);
        }
        // RMS of a sine at amplitude A is A/sqrt(2) of full scale.
        assertTrue(maxQ > 0 && maxQ < 40, "quiet sine bin, max=" + maxQ);
        assertTrue(maxL > 120 && maxL <= 255, "loud sine bin, max=" + maxL);
        assertTrue(maxL > maxQ);
    }

    @Test
    void constantFullScaleIs255() {
        short[] pcm = new short[640];
        Arrays.fill(pcm, (short) 32767);
        byte[] w = VoiceWaveform.fromPcm(pcm, pcm.length, 64);
        for (byte b : w) {
            assertEquals(255, b & 0xFF);
        }
        short[] half = new short[640];
        Arrays.fill(half, (short) 16384);
        byte[] wh = VoiceWaveform.fromPcm(half, half.length, 64);
        assertEquals(128, wh[0] & 0xFF);
    }

    @Test
    void respectsCountAndBins() {
        short[] pcm = new short[1000];
        // Only samples [0,100) are in range; the rest sits beyond count.
        Arrays.fill(pcm, 100, 1000, (short) 30000);
        byte[] w = VoiceWaveform.fromPcm(pcm, 100, 10);
        assertEquals(10, w.length);
        for (byte b : w) {
            assertEquals(0, b & 0xFF);
        }
        assertEquals(10, VoiceWaveform.fromPcm(pcm, 1000, 10).length);
        // Fewer samples than bins still fills every bin.
        byte[] few = VoiceWaveform.fromPcm(new short[]{1000, -1000, 2000}, 3, 64);
        assertEquals(64, few.length);
        assertTrue((few[0] & 0xFF) > 0);
    }

    @Test
    void emptyInputIsZeros() {
        byte[] w = VoiceWaveform.fromPcm(new short[0], 0, 64);
        assertEquals(64, w.length);
        for (byte b : w) {
            assertEquals(0, b & 0xFF);
        }
    }

    @Test
    void base64UsesStandardAlphabet() {
        assertEquals("", VoiceWaveform.base64(new byte[0]));
        assertEquals("AQID", VoiceWaveform.base64(new byte[]{1, 2, 3}));
        byte[] data = {0, 1, 2, 3, (byte) 250, (byte) 255, 64, 65};
        assertEquals(Base64.getEncoder().encodeToString(data), VoiceWaveform.base64(data));
        assertArrayEquals(data, Base64.getDecoder().decode(VoiceWaveform.base64(data)));
    }

    @Test
    void rejectsInvalidArguments() {
        assertThrows(IllegalArgumentException.class, () -> VoiceWaveform.fromPcm(new short[4], 5, 64));
        assertThrows(IllegalArgumentException.class, () -> VoiceWaveform.fromPcm(new short[4], -1, 64));
        assertThrows(IllegalArgumentException.class, () -> VoiceWaveform.fromPcm(new short[4], 4, 0));
        assertThrows(IllegalArgumentException.class, () -> VoiceWaveform.fromPcm(new short[4], 4, -3));
        assertThrows(NullPointerException.class, () -> VoiceWaveform.fromPcm(null, 0, 64));
        assertThrows(NullPointerException.class, () -> VoiceWaveform.base64(null));
    }

    private static short[] sine(int samples, double amplitude) {
        short[] pcm = new short[samples];
        for (int i = 0; i < samples; i++) {
            double t = (double) i / 48_000.0;
            pcm[i] = (short) Math.round(amplitude * 32767.0 * Math.sin(2.0 * Math.PI * 440.0 * t));
        }
        return pcm;
    }
}
