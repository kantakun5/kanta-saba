package dev.fugu.jukebox.core.dsp;

import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.EqBand;
import dev.fugu.jukebox.core.model.EqProfile;
import dev.fugu.jukebox.core.policy.EffectiveEq;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ParametricEqProcessorTest {

    @Test
    void impulseAndSineResponsesAreAccurateAndFinite() {
        double fs = 48_000.0;
        // Boost 1000Hz by +6 dB
        EqProfile boosted1k = DefaultEqProfiles.FLAT.asCustomCopy("boost1k", "Boost 1k")
                .withBand(5, new EqBand(1000.0, 6.0, 1.4, EqBand.FilterType.PEAKING));

        ParametricEqProcessor proc = new ParametricEqProcessor(fs);
        proc.setProfile(boosted1k);

        // Impulse response
        float[] impulse = new float[2048 * 2];
        impulse[0] = 0.25f;
        impulse[1] = 0.25f;
        proc.processInterleaved(impulse);
        for (float v : impulse) {
            assertTrue(Float.isFinite(v) && Math.abs(v) <= 1.0f);
        }
        assertTrue(Math.abs(impulse[impulse.length - 1]) < 1e-4f, "Impulse must decay");

        // Sine waves at 32Hz, 125Hz, 1000Hz, 16000Hz
        double[] testFreqs = {32.0, 125.0, 1000.0, 16000.0};
        double[] measuredRatio = new double[testFreqs.length];
        for (int idx = 0; idx < testFreqs.length; idx++) {
            proc.reset();
            int frames = 4800; // 100ms
            float[] buf = new float[frames * 2];
            double freq = testFreqs[idx];
            for (int i = 0; i < frames; i++) {
                float s = (float) (0.2 * Math.sin(2.0 * Math.PI * freq * i / fs));
                buf[i * 2] = s;
                buf[i * 2 + 1] = s;
            }
            proc.processInterleaved(buf);
            double rmsOut = computeRmsSteadyState(buf, frames / 2, frames);
            double rmsIn = 0.2 / Math.sqrt(2.0);
            measuredRatio[idx] = rmsOut / rmsIn;
        }
        // 1000Hz should be boosted by ~2x (+6 dB), while 32Hz and 16000Hz remain near 1x
        assertEquals(Math.pow(10.0, 6.0 / 20.0), measuredRatio[2], 0.12);
        assertEquals(1.0, measuredRatio[0], 0.12);
        assertEquals(1.0, measuredRatio[3], 0.12);
    }

    @Test
    void dcMaxQAndAllTenBandsPlus12DbWithPreampPlus6DbStayFiniteAndPreserveStereoBalance() {
        List<EqBand> extremeBands = new ArrayList<>();
        double[] freqs = DefaultEqProfiles.standardFrequencies();
        for (int i = 0; i < 10; i++) {
            EqBand.FilterType type = i == 0 ? EqBand.FilterType.LOW_SHELF
                    : (i == 9 ? EqBand.FilterType.HIGH_SHELF : EqBand.FilterType.PEAKING);
            extremeBands.add(new EqBand(freqs[i], 12.0, EqBand.MAX_Q, type));
        }
        EqProfile maxBoost = new EqProfile("max", "Max Boost", false, 6.0, extremeBands);

        ParametricEqProcessor proc = new ParametricEqProcessor(48_000.0);
        // Even cascade TWO max-boost stages (listener + emitter) to test worst-case limiter!
        proc.setStages(maxBoost, maxBoost);

        // Test DC + asymmetric stereo (L = 0.6, R = 0.15 => exact 4:1 ratio)
        int frames = 4096;
        float[] stereo = new float[frames * 2];
        for (int i = 0; i < frames; i++) {
            double wave = 0.5 + 0.3 * Math.sin(2.0 * Math.PI * 125.0 * i / 48_000.0)
                    + 0.2 * Math.sin(2.0 * Math.PI * 16_000.0 * i / 48_000.0);
            stereo[i * 2] = (float) (0.8 * wave);
            stereo[i * 2 + 1] = (float) (0.2 * wave);
        }
        proc.processInterleaved(stereo);

        int checkedLimitedFrames = 0;
        for (int i = 0; i < frames; i++) {
            float l = stereo[i * 2];
            float r = stereo[i * 2 + 1];
            assertTrue(Float.isFinite(l) && Float.isFinite(r), "Output must be finite at frame " + i);
            assertTrue(Math.abs(l) <= 1.0f && Math.abs(r) <= 1.0f, "Output must be clamped [-1,1]");
            if (Math.abs(l) > 0.9f && Math.abs(r) > 0.05f) {
                double ratio = l / r;
                assertEquals(4.0, ratio, 1e-4, "Stereo-linked limiter MUST preserve exact L/R ratio!");
                checkedLimitedFrames++;
            }
        }
        assertTrue(checkedLimitedFrames > 100, "Limiter should have engaged on extreme boost signal");
    }

    @Test
    void denormalSilenceStabilityAndNanRecovery() {
        ParametricEqProcessor proc = new ParametricEqProcessor(48_000.0);
        proc.setProfile(DefaultEqProfiles.CLUB_EDM);

        float[] buf = new float[128 * 2];
        buf[0] = Float.NaN;
        buf[1] = Float.POSITIVE_INFINITY;
        buf[2] = 0.5f;
        buf[3] = -0.5f;
        proc.processInterleaved(buf);
        for (float v : buf) {
            assertTrue(Float.isFinite(v));
        }

        // Process 100,000 samples of silence to ensure denormals flush cleanly to exact 0
        float[] silence = new float[1024 * 2];
        for (int block = 0; block < 100; block++) {
            java.util.Arrays.fill(silence, 0.0f);
            proc.processInterleaved(silence);
        }
        for (float v : silence) {
            assertEquals(0.0f, v, "Long silence tail must flush denormals to 0.0f");
        }
    }

    @Test
    void profileSwitchCrossfadesSmoothlyAtBlockBoundary() {
        ParametricEqProcessor proc = new ParametricEqProcessor(48_000.0);
        proc.setProfile(DefaultEqProfiles.FLAT);

        // Warm up 1 block
        float[] warmup = new float[ParametricEqProcessor.BLOCK_SIZE * 2];
        for (int i = 0; i < ParametricEqProcessor.BLOCK_SIZE; i++) {
            warmup[i * 2] = 0.25f;
            warmup[i * 2 + 1] = 0.25f;
        }
        proc.processInterleaved(warmup);

        // Switch to a +6 dB preamp profile
        EqProfile louder = DefaultEqProfiles.FLAT.asCustomCopy("loud", "Loud").withPreamp(6.0);
        proc.setProfile(louder);

        float[] block = new float[ParametricEqProcessor.BLOCK_SIZE * 2];
        for (int i = 0; i < ParametricEqProcessor.BLOCK_SIZE; i++) {
            block[i * 2] = 0.25f;
            block[i * 2 + 1] = 0.25f;
        }
        proc.processInterleaved(block);

        // First sample should still be close to 0.25 (~0.254), last sample close to 0.25 * 2 (~0.5)
        assertTrue(block[0] < 0.28f, "Start of crossfade should stay near old level, got " + block[0]);
        assertTrue(block[(ParametricEqProcessor.BLOCK_SIZE - 1) * 2] > 0.48f,
                "End of crossfade should reach new level");
        // Verify monotonic smooth ramp with no sudden jump > 0.02 per sample
        for (int i = 1; i < ParametricEqProcessor.BLOCK_SIZE; i++) {
            float step = Math.abs(block[i * 2] - block[(i - 1) * 2]);
            assertTrue(step < 0.02f, "Unexpected step discontinuity during crossfade: " + step);
        }
    }

    @Test
    void rapidConsecutiveProfileSwitchesMidCrossfadeAreCoalescedAndClickFree() {
        ParametricEqProcessor proc = new ParametricEqProcessor(48_000.0);
        proc.setProfile(DefaultEqProfiles.FLAT);

        // Warm up 1 full block so processor is in steady state at block boundary
        float[] warmup = new float[ParametricEqProcessor.BLOCK_SIZE * 2];
        for (int i = 0; i < ParametricEqProcessor.BLOCK_SIZE; i++) {
            warmup[i * 2] = 0.25f;
            warmup[i * 2 + 1] = -0.25f;
        }
        proc.processInterleaved(warmup);

        EqProfile louder = DefaultEqProfiles.FLAT.asCustomCopy("loud", "Loud").withPreamp(6.0);
        EqProfile quieter = DefaultEqProfiles.FLAT.asCustomCopy("quiet", "Quiet").withPreamp(-6.0);
        EqProfile bass = DefaultEqProfiles.BASS_BOOST.asCustomCopy("bass", "Bass").withPreamp(3.0);
        EqProfile treble = DefaultEqProfiles.TREBLE_SPARKLE.asCustomCopy("treble", "Treble").withPreamp(-3.0);
        EqProfile vocal = DefaultEqProfiles.VOCAL_CLEAR;
        EqProfile club = DefaultEqProfiles.CLUB_EDM;

        // Trigger crossfade FLAT -> louder, then inject rapid profile updates every 16 samples mid-fade
        List<Float> leftOut = new ArrayList<>();
        List<Float> rightOut = new ArrayList<>();
        leftOut.add(warmup[(ParametricEqProcessor.BLOCK_SIZE - 1) * 2]);
        rightOut.add(warmup[(ParametricEqProcessor.BLOCK_SIZE - 1) * 2 + 1]);

        proc.setProfile(louder);
        processConstantChunkAndRecord(proc, 16, 0.25f, -0.25f, leftOut, rightOut);
        assertEquals(new EffectiveEq(louder, null), proc.activeEqForTest());
        assertEquals(48, proc.crossfadeRemainingForTest());

        // Mid-fade update #1: must queue as pending without clobbering active crossfade
        proc.setProfile(quieter);
        assertEquals(new EffectiveEq(quieter, null), proc.pendingEqForTest());
        assertEquals(new EffectiveEq(louder, null), proc.activeEqForTest());
        assertEquals(48, proc.crossfadeRemainingForTest());
        processConstantChunkAndRecord(proc, 16, 0.25f, -0.25f, leftOut, rightOut);
        assertEquals(32, proc.crossfadeRemainingForTest());

        // Mid-fade update #2: coalesces pending to bass while FLAT -> louder continues smoothly
        proc.setProfile(bass);
        assertEquals(new EffectiveEq(bass, null), proc.pendingEqForTest());
        processConstantChunkAndRecord(proc, 16, 0.25f, -0.25f, leftOut, rightOut);
        assertEquals(16, proc.crossfadeRemainingForTest());

        // Mid-fade update #3: coalesces pending to quieter; finish remaining 16 samples of FLAT -> louder
        proc.setProfile(quieter);
        processConstantChunkAndRecord(proc, 16, 0.25f, -0.25f, leftOut, rightOut);
        assertEquals(0, proc.crossfadeRemainingForTest(), "First 64-sample fade must complete cleanly");
        assertEquals(new EffectiveEq(quieter, null), proc.pendingEqForTest(),
                "Latest mid-fade update must remain pending until the next boundary");

        // Next 16 samples must seamlessly start louder -> quieter crossfade from completed louder chain
        processConstantChunkAndRecord(proc, 16, 0.25f, -0.25f, leftOut, rightOut);
        assertEquals(new EffectiveEq(quieter, null), proc.activeEqForTest());
        assertNull(proc.pendingEqForTest());
        assertEquals(48, proc.crossfadeRemainingForTest());

        // Rapidly switch again every 16 samples including cascaded 2-stage listener+emitter profiles
        proc.setStages(treble, vocal);
        processConstantChunkAndRecord(proc, 16, 0.25f, -0.25f, leftOut, rightOut);
        proc.setStages(club, bass);
        processConstantChunkAndRecord(proc, 16, 0.25f, -0.25f, leftOut, rightOut);
        proc.setProfile(DefaultEqProfiles.FLAT);
        processConstantChunkAndRecord(proc, 16, 0.25f, -0.25f, leftOut, rightOut);

        // Let final queued fade (quieter -> FLAT) complete cleanly
        processConstantChunkAndRecord(proc, ParametricEqProcessor.BLOCK_SIZE, 0.25f, -0.25f, leftOut, rightOut);
        assertEquals(new EffectiveEq(DefaultEqProfiles.FLAT, null), proc.activeEqForTest());
        assertNull(proc.pendingEqForTest());
        assertEquals(0, proc.crossfadeRemainingForTest());

        // Verify every single sample is finite, bounded in [-1, 1], and free of discontinuous jumps
        for (int i = 0; i < leftOut.size(); i++) {
            float l = leftOut.get(i);
            float r = rightOut.get(i);
            assertTrue(Float.isFinite(l) && Math.abs(l) <= 1.0f, "Invalid L sample at " + i + ": " + l);
            assertTrue(Float.isFinite(r) && Math.abs(r) <= 1.0f, "Invalid R sample at " + i + ": " + r);
            if (i > 0) {
                float stepL = Math.abs(l - leftOut.get(i - 1));
                float stepR = Math.abs(r - rightOut.get(i - 1));
                assertTrue(stepL < 0.03f, "Discontinuous L step at sample " + i + ": " + stepL);
                assertTrue(stepR < 0.03f, "Discontinuous R step at sample " + i + ": " + stepR);
            }
        }

        // Also verify rapid every-16-sample switches across a continuous multi-band sine wave
        ParametricEqProcessor sineProc = new ParametricEqProcessor(48_000.0);
        EqProfile[] rapidProfiles = {
                DefaultEqProfiles.FLAT,
                louder,
                bass,
                quieter,
                treble,
                club,
                vocal,
                DefaultEqProfiles.LOFI_WARM,
                DefaultEqProfiles.BASS_BOOST,
                DefaultEqProfiles.TREBLE_SPARKLE,
                DefaultEqProfiles.FLAT
        };
        int chunkFrames = 16;
        int totalChunks = 24;
        float prevL = 0.0f;
        float prevR = 0.0f;
        int globalFrame = 0;
        for (int c = 0; c < totalChunks; c++) {
            EqProfile p = rapidProfiles[c % rapidProfiles.length];
            if (c % 3 == 0) {
                sineProc.setStages(p, rapidProfiles[(c + 1) % rapidProfiles.length]);
            } else {
                sineProc.setProfile(p);
            }
            float[] chunk = new float[chunkFrames * 2];
            for (int f = 0; f < chunkFrames; f++) {
                double phase = 2.0 * Math.PI * 440.0 * (globalFrame + f) / 48_000.0;
                float sL = (float) (0.25 * Math.sin(phase));
                float sR = (float) (0.25 * Math.cos(phase));
                chunk[f * 2] = sL;
                chunk[f * 2 + 1] = sR;
            }
            sineProc.processInterleaved(chunk);
            for (int f = 0; f < chunkFrames; f++) {
                float l = chunk[f * 2];
                float r = chunk[f * 2 + 1];
                assertTrue(Float.isFinite(l) && Math.abs(l) <= 1.0f);
                assertTrue(Float.isFinite(r) && Math.abs(r) <= 1.0f);
                if (globalFrame + f > 0) {
                    float stepL = Math.abs(l - prevL);
                    float stepR = Math.abs(r - prevR);
                    assertTrue(stepL < 0.08f, "Sine L click detected at frame " + (globalFrame + f) + ": " + stepL);
                    assertTrue(stepR < 0.08f, "Sine R click detected at frame " + (globalFrame + f) + ": " + stepR);
                }
                prevL = l;
                prevR = r;
            }
            globalFrame += chunkFrames;
        }
    }

    private static void processConstantChunkAndRecord(
            ParametricEqProcessor proc,
            int frames,
            float valL,
            float valR,
            List<Float> leftOut,
            List<Float> rightOut
    ) {
        float[] buf = new float[frames * 2];
        for (int i = 0; i < frames; i++) {
            buf[i * 2] = valL;
            buf[i * 2 + 1] = valR;
        }
        proc.processInterleaved(buf);
        for (int i = 0; i < frames; i++) {
            leftOut.add(buf[i * 2]);
            rightOut.add(buf[i * 2 + 1]);
        }
    }

    @Test
    void visualResponse16AndStereoSpatializer() {
        float[] flatResp = ParametricEqProcessor.computeVisualResponse16(new EffectiveEq(DefaultEqProfiles.FLAT, null));
        assertEquals(16, flatResp.length);
        for (float m : flatResp) {
            assertEquals(1.0f, m, 1e-5f);
        }

        float[] bassResp = ParametricEqProcessor.computeVisualResponse16(new EffectiveEq(DefaultEqProfiles.BASS_BOOST, null));
        assertTrue(bassResp[0] > bassResp[8], "Bass Boost should boost low visual bands over mid bands");

        // Spatializer tests: facing South (yaw=0), right is West (-X)
        StereoSpatializer.StereoGains center = StereoSpatializer.computeGains(0, 64, 10, 0, 64, 0, 0.0, 48.0);
        assertEquals(center.distanceAtten(), center.lToL(), 1e-5f);
        assertEquals(center.distanceAtten(), center.rToR(), 1e-5f);
        assertEquals(0.0f, center.lToR(), 1e-5f);
        assertEquals(0.0f, center.rToL(), 1e-5f);

        StereoSpatializer.StereoGains rightSide = StereoSpatializer.computeGains(-10, 64, 0, 0, 64, 0, 0.0, 48.0);
        assertTrue(rightSide.rToR() + rightSide.lToR() > rightSide.lToL(), "Right source should bias right ear");
        assertTrue(rightSide.lToR() > 0.0f && rightSide.lToL() > 0.0f, "Stereo width & crossfeed preserved");

        StereoSpatializer.StereoGains farAway = StereoSpatializer.computeGains(50, 64, 0, 0, 64, 0, 0.0, 48.0);
        assertEquals(0.0f, farAway.distanceAtten(), 1e-6f);
        assertEquals(0.0f, farAway.lToL(), 1e-6f);
    }

    private static double computeRmsSteadyState(float[] stereo, int startFrame, int endFrame) {
        double sumSq = 0.0;
        int count = endFrame - startFrame;
        for (int i = startFrame; i < endFrame; i++) {
            double s = stereo[i * 2];
            sumSq += s * s;
        }
        return Math.sqrt(sumSq / count);
    }
}
