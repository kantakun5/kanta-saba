package dev.fugu.jukebox.service;

import dev.fugu.jukebox.core.viz.VizFile;
import dev.fugu.jukebox.service.MobHeadbangBeatAnalysis.BeatView;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MobHeadbangBeatAnalysisTest {

    // ---------- helpers ----------

    private static byte[] energies(int frameCount, int uniformValue) {
        byte[] bands = new byte[frameCount * VizFile.BAND_COUNT];
        if (uniformValue != 0) {
            java.util.Arrays.fill(bands, (byte) uniformValue);
        }
        return bands;
    }

    private static void setFrameUniform(byte[] bands, int frame, int value) {
        for (int b = 0; b < VizFile.BAND_COUNT; b++) {
            bands[frame * VizFile.BAND_COUNT + b] = (byte) value;
        }
    }

    /** Sets a frame's 16 band values so their unsigned sum equals {@code sum} (0..4080). */
    private static void setFrameSum(byte[] bands, int frame, int sum) {
        int remaining = sum;
        for (int b = 0; b < VizFile.BAND_COUNT; b++) {
            int v = Math.min(255, remaining);
            bands[frame * VizFile.BAND_COUNT + b] = (byte) v;
            remaining -= v;
        }
        assertEquals(0, remaining);
    }

    private static VizFile viz(float bpm, int stepMs, int frameCount, int[] beats, byte[] bands) {
        return new VizFile(bpm, stepMs, VizFile.BAND_COUNT, frameCount, beats, bands);
    }

    private static void assertSameView(BeatView a, BeatView b) {
        assertEquals(a.vizPresent(), b.vizPresent());
        assertEquals(a.onBeat(), b.onBeat());
        assertEquals(a.bassEnergy01(), b.bassEnergy01());
        assertEquals(a.overallEnergy01(), b.overallEnergy01());
        assertEquals(a.hype(), b.hype());
        assertEquals(a.posMs(), b.posMs());
        assertEquals(a.bpm(), b.bpm());
        assertArrayEquals(a.beatTimesMs(), b.beatTimesMs());
    }

    // ---------- constants / BeatView record ----------

    @Test
    void constantsMatchPlan() {
        assertEquals(110, MobHeadbangBeatAnalysis.BEAT_WINDOW_MS);
        assertEquals(2000, MobHeadbangBeatAnalysis.HYPE_WINDOW_MS);
        assertEquals(40, MobHeadbangBeatAnalysis.MAX_HYPE_SAMPLES);
        assertEquals(1000, MobHeadbangBeatAnalysis.MIN_HYPE_COVERAGE_MS);
        assertEquals(0.62, MobHeadbangBeatAnalysis.DEFAULT_HYPE_THRESHOLD, 0.0);
    }

    @Test
    void beatViewNormalizesNullBeatsToEmptyAndKeepsReferenceOtherwise() {
        BeatView nullBeats = new BeatView(true, false, 0f, 0f, false, 0L, 120f, null);
        assertNotNull(nullBeats.beatTimesMs());
        assertEquals(0, nullBeats.beatTimesMs().length);

        int[] beats = {100, 200};
        BeatView held = new BeatView(true, false, 0f, 0f, false, 0L, 120f, beats);
        assertSame(beats, held.beatTimesMs(), "beatTimesMs must be held by reference, not cloned");
    }

    // ---------- prepareBeatTimes ----------

    @Test
    void prepareBeatTimesSortsUnsortedAndHandlesEmptyAndNull() {
        VizFile unsorted = viz(120f, 50, 4, new int[]{300, 100, 200}, energies(4, 0));
        assertArrayEquals(new int[]{100, 200, 300}, MobHeadbangBeatAnalysis.prepareBeatTimes(unsorted));

        VizFile sorted = viz(120f, 50, 4, new int[]{100, 200, 300}, energies(4, 0));
        assertArrayEquals(new int[]{100, 200, 300}, MobHeadbangBeatAnalysis.prepareBeatTimes(sorted));

        VizFile empty = viz(120f, 50, 4, new int[0], energies(4, 0));
        assertEquals(0, MobHeadbangBeatAnalysis.prepareBeatTimes(empty).length);
        assertEquals(0, MobHeadbangBeatAnalysis.prepareBeatTimes(null).length);
    }

    // ---------- isBeatNear (manual binary search, long comparison) ----------

    @Test
    void isBeatNearBoundariesAndEmptyInputs() {
        int[] beats = {100, 500, 1000, 2000};
        assertTrue(MobHeadbangBeatAnalysis.isBeatNear(beats, 610, 110), "exactly 110 from 500");
        assertFalse(MobHeadbangBeatAnalysis.isBeatNear(beats, 611, 110));
        assertTrue(MobHeadbangBeatAnalysis.isBeatNear(beats, 390, 110), "exactly 110 below 500");
        assertTrue(MobHeadbangBeatAnalysis.isBeatNear(beats, 500, 0));
        assertFalse(MobHeadbangBeatAnalysis.isBeatNear(beats, 501, 0));
        assertFalse(MobHeadbangBeatAnalysis.isBeatNear(beats, 500, -1), "negative window never matches");
        assertFalse(MobHeadbangBeatAnalysis.isBeatNear(null, 500, 110));
        assertFalse(MobHeadbangBeatAnalysis.isBeatNear(new int[0], 500, 110));
        assertFalse(MobHeadbangBeatAnalysis.isBeatNear(beats, 0, 99));
        assertTrue(MobHeadbangBeatAnalysis.isBeatNear(beats, 0, 100));
    }

    @Test
    void isBeatNearUsesLongComparisonBeyondIntRange() {
        int[] beats = {Integer.MAX_VALUE - 10, Integer.MAX_VALUE};
        long pos = (long) Integer.MAX_VALUE + 100L;
        assertTrue(MobHeadbangBeatAnalysis.isBeatNear(beats, pos, 100),
                "pos beyond int range must not be cast down to int");
        assertFalse(MobHeadbangBeatAnalysis.isBeatNear(beats, pos, 99));
        assertTrue(MobHeadbangBeatAnalysis.isBeatNear(beats, 5_000_000_000L, 110) == false);
    }

    // ---------- fallback ----------

    @Test
    void fallbackExactValues() {
        BeatView atZero = MobHeadbangBeatAnalysis.fallback(-5);
        assertFalse(atZero.vizPresent());
        assertEquals(0L, atZero.posMs(), "BeatView.posMs holds safePos");
        assertTrue(atZero.onBeat());
        assertEquals(0.65f, atZero.bassEnergy01(), 0.0f);
        assertEquals(0.5f, atZero.overallEnergy01(), 0.0f);
        assertFalse(atZero.hype());
        assertEquals(120.0f, atZero.bpm(), 0.0f);
        assertEquals(0, atZero.beatTimesMs().length);

        assertTrue(MobHeadbangBeatAnalysis.fallback(109).onBeat());
        assertFalse(MobHeadbangBeatAnalysis.fallback(110).onBeat(), "110 is not < 110");
        assertEquals(0.35f, MobHeadbangBeatAnalysis.fallback(110).bassEnergy01(), 0.0f);
        assertTrue(MobHeadbangBeatAnalysis.fallback(609).onBeat());
        assertFalse(MobHeadbangBeatAnalysis.fallback(610).onBeat());
        assertEquals(610L, MobHeadbangBeatAnalysis.fallback(610).posMs());
    }

    // ---------- fromViz invalid inputs -> fallback ----------

    @Test
    void fromVizInvalidInputsFallBack() {
        BeatView nullViz = MobHeadbangBeatAnalysis.fromViz(null, 610, 110, 0.62);
        assertSameView(MobHeadbangBeatAnalysis.fallback(610), nullViz);

        VizFile zeroFrames = viz(120f, 50, 0, new int[]{0}, new byte[0]);
        assertSameView(MobHeadbangBeatAnalysis.fallback(610),
                MobHeadbangBeatAnalysis.fromViz(zeroFrames, 610, 110, 0.62));

        VizFile ok = viz(120f, 50, 41, new int[]{1000}, energies(41, 200));
        BeatView negativePos = MobHeadbangBeatAnalysis.fromViz(ok, -100, 110, 0.62);
        assertSameView(MobHeadbangBeatAnalysis.fallback(-100), negativePos);
        assertEquals(0L, negativePos.posMs());
    }

    // ---------- bpm strict bounds ----------

    @Test
    void bpmStrictBounds() {
        assertEquals(120.0f, MobHeadbangBeatAnalysis.fromViz(
                viz(40.0f, 50, 41, new int[0], energies(41, 0)), 1000, 110, 0.62).bpm(), 0.0f);
        assertEquals(120.0f, MobHeadbangBeatAnalysis.fromViz(
                viz(240.0f, 50, 41, new int[0], energies(41, 0)), 1000, 110, 0.62).bpm(), 0.0f);
        assertEquals(120.0f, MobHeadbangBeatAnalysis.fromViz(
                viz(0.0f, 50, 41, new int[0], energies(41, 0)), 1000, 110, 0.62).bpm(), 0.0f);
        assertEquals(40.5f, MobHeadbangBeatAnalysis.fromViz(
                viz(40.5f, 50, 41, new int[0], energies(41, 0)), 1000, 110, 0.62).bpm(), 0.0f);
        assertEquals(239.5f, MobHeadbangBeatAnalysis.fromViz(
                viz(239.5f, 50, 41, new int[0], energies(41, 0)), 1000, 110, 0.62).bpm(), 0.0f);
    }

    // ---------- current frame / energies / onBeat ----------

    @Test
    void currentFrameEnergyAndOnBeat() {
        byte[] bands = energies(41, 0);
        // Frame 22 is the current frame at pos=1110ms (1110/50=22):
        // bands 0..3 = 255, all bands = 128.
        setFrameUniform(bands, 22, 128);
        for (int b = 0; b < 4; b++) {
            bands[22 * VizFile.BAND_COUNT + b] = (byte) 255;
        }
        VizFile v = viz(128f, 50, 41, new int[]{1000, 3000}, bands);

        BeatView atBeat = MobHeadbangBeatAnalysis.fromViz(v, 1110, 110, 0.62);
        assertTrue(atBeat.vizPresent());
        assertTrue(atBeat.onBeat(), "1110 is exactly 110 from beat 1000");
        assertEquals(1.0f, atBeat.bassEnergy01(), 1e-6f);
        assertEquals((4 * 255 + 12 * 128) / (16.0f * 255.0f), atBeat.overallEnergy01(), 1e-6f);
        assertEquals(128.0f, atBeat.bpm(), 0.0f);
        assertEquals(1110L, atBeat.posMs());

        BeatView offBeat = MobHeadbangBeatAnalysis.fromViz(v, 1111, 110, 0.62);
        assertFalse(offBeat.onBeat());

        // Negative window clamps to 0 in fromViz.
        assertTrue(MobHeadbangBeatAnalysis.fromViz(v, 1000, -5, 0.62).onBeat());
        assertFalse(MobHeadbangBeatAnalysis.fromViz(v, 1001, -5, 0.62).onBeat());
    }

    @Test
    void mainApiHoldsSortedArrayByReferenceAndSimpleOverloadSorts() {
        int[] sorted = {1000, 3000};
        VizFile v = viz(120f, 50, 41, new int[]{3000, 1000}, energies(41, 0));

        BeatView main = MobHeadbangBeatAnalysis.fromViz(v, sorted, 1000, 110, 0.62);
        assertSame(sorted, main.beatTimesMs());
        assertTrue(main.onBeat());

        BeatView simple = MobHeadbangBeatAnalysis.fromViz(v, 1000, 110, 0.62);
        assertArrayEquals(new int[]{1000, 3000}, simple.beatTimesMs());
        assertTrue(simple.onBeat(), "simple overload must sort unsorted beats");

        BeatView nullSorted = MobHeadbangBeatAnalysis.fromViz(v, null, 1000, 110, 0.62);
        assertNotNull(nullSorted.beatTimesMs());
        assertEquals(0, nullSorted.beatTimesMs().length);
        assertFalse(nullSorted.onBeat());
    }

    // ---------- hype ----------

    @Test
    void hypeThresholdStraddlesDefault062() {
        // Uniform 158/255 = 0.6196.. < 0.62 -> no hype; 159/255 = 0.6235.. >= 0.62 -> hype.
        VizFile below = viz(120f, 50, 41, new int[0], energies(41, 158));
        VizFile above = viz(120f, 50, 41, new int[0], energies(41, 159));
        assertFalse(MobHeadbangBeatAnalysis.fromViz(below, 2000, 110, 0.62).hype());
        assertTrue(MobHeadbangBeatAnalysis.fromViz(above, 2000, 110, 0.62).hype());
        // Default threshold is used for non-finite inputs.
        assertTrue(MobHeadbangBeatAnalysis.fromViz(above, 2000, 110, Double.NaN).hype());
        assertFalse(MobHeadbangBeatAnalysis.fromViz(below, 2000, 110, Double.POSITIVE_INFINITY).hype());
        assertFalse(MobHeadbangBeatAnalysis.fromViz(below, 2000, 110, Double.NEGATIVE_INFINITY).hype(),
                "non-finite threshold falls back to 0.62, not clamp-to-0");
        // Finite out-of-range thresholds clamp to [0,1].
        assertFalse(MobHeadbangBeatAnalysis.fromViz(above, 2000, 110, 2.0).hype());
        assertTrue(MobHeadbangBeatAnalysis.fromViz(below, 2000, 110, -1.0).hype());
    }

    @Test
    void hypeExactThresholdEqualityCountsAsHype() {
        // step=1000, N=1 (coverage exactly 1000ms), single sample frame 0 with overall exactly 0.5.
        byte[] bands = energies(2, 0);
        setFrameSum(bands, 0, 2040); // 2040 / 4080 = 0.5 exactly
        VizFile v = viz(120f, 1000, 2, new int[0], bands);
        assertEquals(0.5f, MobHeadbangBeatAnalysis.fromViz(v, 0, 110, 0.62).overallEnergy01(), 0.0f);
        assertTrue(MobHeadbangBeatAnalysis.fromViz(v, 0, 110, 0.5).hype(), "avg == threshold must be hype (>=)");
        assertFalse(MobHeadbangBeatAnalysis.fromViz(v, 0, 110, 0.5000001).hype());
    }

    @Test
    void hypeInsufficientCoverageIsFalseButOtherValuesComputed() {
        VizFile v = viz(120f, 50, 41, new int[]{500}, energies(41, 255));
        BeatView view = MobHeadbangBeatAnalysis.fromViz(v, 500, 110, 0.62);
        assertTrue(view.vizPresent());
        assertTrue(view.onBeat());
        assertEquals(1.0f, view.bassEnergy01(), 0.0f);
        assertFalse(view.hype(), "coverage 11*50=550ms < 1000ms");

        BeatView atZero = MobHeadbangBeatAnalysis.fromViz(v, 0, 110, 0.62);
        assertFalse(atZero.hype(), "pos=0 has only one frame of coverage");
        assertEquals(1.0f, atZero.overallEnergy01(), 0.0f);
    }

    @Test
    void hypeExcludesFutureAndOutOfWindowPastFrames() {
        // pos=2000, step=50: window frames 0..40. Future frames >40 are zero, window is max.
        byte[] bands = energies(81, 0);
        for (int f = 0; f <= 40; f++) {
            setFrameUniform(bands, f, 255);
        }
        VizFile v = viz(120f, 50, 81, new int[0], bands);
        assertTrue(MobHeadbangBeatAnalysis.fromViz(v, 2000, 110, 0.62).hype(),
                "future zero frames must not be sampled");

        // pos=4000, step=50: window frames 40..80. Older frames <40 are zero, window is max.
        byte[] bands2 = energies(81, 0);
        for (int f = 40; f <= 80; f++) {
            setFrameUniform(bands2, f, 255);
        }
        VizFile v2 = viz(120f, 50, 81, new int[0], bands2);
        assertTrue(MobHeadbangBeatAnalysis.fromViz(v2, 4000, 110, 0.62).hype(),
                "frames older than the 2s window must not be sampled");

        // Inverse: only out-of-window frames are loud -> no hype.
        byte[] bands3 = energies(81, 0);
        for (int f = 0; f < 40; f++) {
            setFrameUniform(bands3, f, 255);
        }
        VizFile v3 = viz(120f, 50, 81, new int[0], bands3);
        assertFalse(MobHeadbangBeatAnalysis.fromViz(v3, 4000, 110, 0.62).hype());
    }

    @Test
    void hypeUniformSamplingStep10() {
        // step=10, pos=2000: first=0, last=200, N=201, sampleCount=40,
        // sampleIdx(k) = floor(k*200/39).
        int frameCount = 201;
        Set<Integer> sampled = new HashSet<>();
        for (int k = 0; k < 40; k++) {
            sampled.add((int) ((k * 200L) / 39));
        }
        byte[] onlySampledLoud = energies(frameCount, 0);
        for (int idx : sampled) {
            setFrameUniform(onlySampledLoud, idx, 255);
        }
        VizFile v = viz(120f, 10, frameCount, new int[0], onlySampledLoud);
        assertTrue(MobHeadbangBeatAnalysis.fromViz(v, 2000, 110, 0.62).hype(),
                "only the 40 uniformly sampled frames are loud");

        byte[] onlyUnsampledLoud = energies(frameCount, 0);
        for (int f = 0; f < frameCount; f++) {
            if (!sampled.contains(f)) {
                setFrameUniform(onlyUnsampledLoud, f, 255);
            }
        }
        VizFile v2 = viz(120f, 10, frameCount, new int[0], onlyUnsampledLoud);
        assertFalse(MobHeadbangBeatAnalysis.fromViz(v2, 2000, 110, 0.62).hype(),
                "loud frames outside the sampled indices must not count");
    }

    @Test
    void hypeStep100AndEndClampAndRewindDeterminism() {
        // step=100, pos=2000: first=0, last=20, N=21 -> all frames sampled.
        VizFile v = viz(120f, 100, 41, new int[0], energies(41, 255));
        assertTrue(MobHeadbangBeatAnalysis.fromViz(v, 2000, 110, 0.62).hype());

        // pos beyond the end: current frame clamps to the last frame; window is empty -> no hype.
        byte[] bands = energies(41, 0);
        setFrameUniform(bands, 40, 200);
        VizFile tail = viz(120f, 50, 41, new int[0], bands);
        BeatView beyond = MobHeadbangBeatAnalysis.fromViz(tail, 100_000, 110, 0.62);
        assertEquals(200 / 255.0f, beyond.overallEnergy01(), 1e-6f);
        assertEquals(200 / 255.0f, beyond.bassEnergy01(), 1e-6f);
        assertFalse(beyond.hype());

        // pos beyond end but still inside the 2s window of the last frames:
        // frames=61 step=50 (t up to 3000), pos=2500 -> idx=50 is the current frame.
        byte[] bands2 = energies(61, 255);
        setFrameUniform(bands2, 50, 0);
        VizFile v2 = viz(120f, 50, 61, new int[0], bands2);
        BeatView mid = MobHeadbangBeatAnalysis.fromViz(v2, 2500, 110, 0.62);
        assertEquals(0.0f, mid.overallEnergy01(), 0.0f);
        assertFalse(mid.onBeat());

        // Rewind: recomputation at an earlier pos is stateless and repeatable.
        BeatView first = MobHeadbangBeatAnalysis.fromViz(v, 2000, 110, 0.62);
        BeatView rewound = MobHeadbangBeatAnalysis.fromViz(v, 500, 110, 0.62);
        assertFalse(rewound.hype(), "rewound pos has <1s coverage; no carry-over from pos=2000");
        BeatView again = MobHeadbangBeatAnalysis.fromViz(v, 2000, 110, 0.62);
        assertSameView(first, again);
    }
}
