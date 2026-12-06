package dev.fugu.jukebox.core.viz;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class VizAnalyzerAndCodecTest {

    @Test
    void fftPeakLandsInCorrectLogBandAndDetects120BpmBeats() throws IOException {
        int sampleRate = ServerFftAnalyzer.DEFAULT_SAMPLE_RATE_HZ; // 22050
        int durationSec = 4;
        int totalSamples = sampleRate * durationSec;
        byte[] pcm = new byte[totalSamples * 2];

        // Steady 440Hz tone + 100Hz kick pulses every 500ms (120 BPM) lasting 80ms
        for (int i = 0; i < totalSamples; i++) {
            double t = (double) i / sampleRate;
            double tone440 = 0.45 * Math.sin(2.0 * Math.PI * 440.0 * t);
            double beatPhase = t % 0.5; // 500ms period => 120 BPM
            double kick100 = (beatPhase < 0.08)
                    ? 0.50 * Math.exp(-beatPhase * 25.0) * Math.sin(2.0 * Math.PI * 100.0 * t)
                    : 0.0;
            int sample = (int) Math.round((tone440 + kick100) * 32767.0);
            sample = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, sample));
            pcm[i * 2] = (byte) (sample & 0xFF);
            pcm[i * 2 + 1] = (byte) ((sample >>> 8) & 0xFF);
        }

        VizFile viz = ServerFftAnalyzer.analyzePcm22050Mono16LE(new ByteArrayInputStream(pcm));
        assertTrue(viz.frameCount() >= 70 && viz.frameCount() <= 85, "Unexpected frameCount: " + viz.frameCount());
        assertEquals(16, viz.bandCount());
        assertEquals(50, viz.frameStepMs());

        // Check average energy per band: 440Hz band MUST be dominant
        int expectedBand440 = ServerFftAnalyzer.bandIndexForFrequency(440.0);
        double[] avgBand = new double[16];
        for (int f = 5; f < viz.frameCount() - 5; f++) {
            for (int b = 0; b < 16; b++) {
                avgBand[b] += viz.bandEnergyUnsigned(f, b);
            }
        }
        int maxBand = 0;
        for (int b = 1; b < 16; b++) {
            if (avgBand[b] > avgBand[maxBand]) {
                maxBand = b;
            }
        }
        assertEquals(expectedBand440, maxBand, "Peak FFT energy should land in the 440Hz log band");
        assertTrue(avgBand[expectedBand440] / (viz.frameCount() - 10) > 150.0,
                "440Hz band should have strong energy");

        // Beats should be detected around 120 BPM
        assertTrue(viz.beatCount() >= 5, "Expected multiple beats detected, got " + viz.beatCount());
        assertTrue(viz.bpm() >= 105.0f && viz.bpm() <= 135.0f,
                "Expected estimated BPM near 120, got " + viz.bpm());
    }

    @Test
    void vizFileRoundTripAndCrcTamperRejection() throws IOException {
        byte[] energies = new byte[4 * 16];
        for (int i = 0; i < energies.length; i++) {
            energies[i] = (byte) ((i * 17) & 0xFF);
        }
        VizFile original = new VizFile(128.5f, 50, 16, 4, new int[]{500, 1000, 1500}, energies);
        byte[] encoded = original.toBytes();

        VizFile decoded = VizFile.fromBytes(encoded);
        assertEquals(original, decoded);
        assertEquals(original, VizFile.readFrom(new ByteArrayInputStream(encoded)));

        // Tamper 1 bit in payload -> CRC32 must reject
        byte[] tamperedPayload = encoded.clone();
        tamperedPayload[tamperedPayload.length - 8] ^= 0x01;
        assertThrows(IllegalArgumentException.class, () -> VizFile.fromBytes(tamperedPayload));

        // Tamper 1 bit in CRC -> must reject
        byte[] tamperedCrc = encoded.clone();
        tamperedCrc[tamperedCrc.length - 1] ^= 0x80;
        assertThrows(IllegalArgumentException.class, () -> VizFile.fromBytes(tamperedCrc));

        // Tamper magic -> must reject
        byte[] badMagic = encoded.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> VizFile.fromBytes(badMagic));
    }

    @Test
    void lookaheadBufferTimeSyncEqScalingAndAsymmetricSmoothing() {
        VisualizerLookaheadBuffer buffer = new VisualizerLookaheadBuffer();
        byte[] f0 = new byte[16];
        byte[] f1 = new byte[16];
        f0[0] = (byte) 100;
        f1[0] = (byte) 200;
        f0[5] = (byte) 128;
        f1[5] = (byte) 128;
        buffer.pushBundle(1000L, 50, new byte[][]{f0, f1}, 200);

        float[] eqMult = new float[16];
        java.util.Arrays.fill(eqMult, 1.0f);
        eqMult[5] = 1.8f;

        float[] out1 = new float[16];
        float beat = buffer.sampleAt(1025L, 1.0 / 60.0, eqMult, out1);
        assertTrue(beat > 0.2f, "Beat should rise quickly");
        assertTrue(out1[0] > 0.2f, "Band 0 should rise via fast attack");
        assertTrue(out1[5] > out1[0], "EQ multiplier > 1 should boost visual band 5");

        // After settling high, drop to 0 and verify release is slower than attack
        for (int i = 0; i < 15; i++) {
            buffer.sampleAt(1050L, 1.0 / 60.0, eqMult, out1);
        }
        float peakBand0 = out1[0];
        assertTrue(peakBand0 > 0.7f);

        // Sample far past lookahead window (target = 0)
        float[] outRelease = new float[16];
        buffer.sampleAt(5000L, 1.0 / 60.0, eqMult, outRelease);
        float dropInOneFrame = peakBand0 - outRelease[0];
        assertTrue(outRelease[0] > 0.0f && dropInOneFrame < peakBand0 * 0.35f,
                "Release smoothing should decay gradually, not drop instantly");
    }
}
