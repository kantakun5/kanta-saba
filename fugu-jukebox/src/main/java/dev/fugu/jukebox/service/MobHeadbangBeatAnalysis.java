package dev.fugu.jukebox.service;

import dev.fugu.jukebox.core.viz.VizFile;

import java.util.Arrays;

/**
 * Pure beat / hype analysis from a {@link VizFile} (B-260 L1).
 *
 * <p>{@link BeatView} is recomputed statelessly every tick from the current
 * position; it never carries over data from a previous song or a rewound
 * position. The {@code beatTimesMs} array is the sorted array prepared once
 * at mirror-insert time: it is held by reference (never cloned) and must not
 * be mutated by callers.</p>
 */
public final class MobHeadbangBeatAnalysis {

    public static final int BEAT_WINDOW_MS = 110;
    public static final int HYPE_WINDOW_MS = 2000;
    public static final int MAX_HYPE_SAMPLES = 40;
    public static final int MIN_HYPE_COVERAGE_MS = 1000;
    public static final double DEFAULT_HYPE_THRESHOLD = 0.62;

    /**
     * Immutable snapshot of beat analysis for one tick.
     *
     * <p>{@code beatTimesMs} holds the caller's sorted array by reference
     * (null is normalized to an empty array); callers must not mutate it.
     * Because the record holds an array component, {@code equals}/{@code hashCode}
     * are intentionally not overridden (default record semantics).</p>
     */
    public record BeatView(
            boolean vizPresent,
            boolean onBeat,
            float bassEnergy01,
            float overallEnergy01,
            boolean hype,
            long posMs,
            float bpm,
            int[] beatTimesMs
    ) {
        public BeatView {
            if (beatTimesMs == null) {
                beatTimesMs = new int[0];
            }
        }
    }

    private MobHeadbangBeatAnalysis() {
    }

    /**
     * Returns the sorted beat times of {@code viz} as a fresh array.
     * Null viz or an empty beat list yields an empty array.
     * The sort is skipped when the array is already sorted.
     */
    public static int[] prepareBeatTimes(VizFile viz) {
        if (viz == null) {
            return new int[0];
        }
        int[] beats = viz.beatMs();
        if (beats == null || beats.length == 0) {
            return beats == null ? new int[0] : beats;
        }
        boolean sorted = true;
        for (int i = 1; i < beats.length; i++) {
            if (beats[i - 1] > beats[i]) {
                sorted = false;
                break;
            }
        }
        if (!sorted) {
            Arrays.sort(beats);
        }
        return beats;
    }

    /**
     * Main API: analyzes {@code viz} at {@code posMs}, holding the supplied
     * already-sorted {@code sortedBeatTimes} array by reference.
     */
    public static BeatView fromViz(
            VizFile viz, int[] sortedBeatTimes, long posMs, int windowMs, double hypeThreshold
    ) {
        if (viz == null || viz.frameCount() == 0 || posMs < 0 || viz.frameStepMs() <= 0) {
            return fallback(posMs);
        }
        int frameStepMs = viz.frameStepMs();
        float bpm = (viz.bpm() > 40.0f && viz.bpm() < 240.0f) ? viz.bpm() : 120.0f;
        int[] beats = sortedBeatTimes == null ? new int[0] : sortedBeatTimes;
        boolean onBeat = isBeatNear(beats, posMs, Math.max(0, windowMs));

        int idx = (int) Math.min(
                (long) viz.frameCount() - 1,
                Math.max(0L, posMs / frameStepMs));
        float bass = bassEnergy01(viz, idx);
        float overall = overallEnergy01(viz, idx);

        boolean hype = computeHype(viz, posMs, hypeThreshold);

        return new BeatView(true, onBeat, bass, overall, hype, posMs, bpm, beats);
    }

    /**
     * Convenience overload (test use): prepares the sorted beat times via
     * {@link #prepareBeatTimes(VizFile)} and delegates to the main API.
     */
    public static BeatView fromViz(VizFile viz, long posMs, int windowMs, double hypeThreshold) {
        return fromViz(viz, prepareBeatTimes(viz), posMs, windowMs, hypeThreshold);
    }

    /** Fallback view used when no usable viz data is available. */
    public static BeatView fallback(long posMs) {
        long safePos = Math.max(0L, posMs);
        boolean onBeat = (safePos % 500L) < 110L;
        float bass = onBeat ? 0.65f : 0.35f;
        return new BeatView(false, onBeat, bass, 0.5f, false, safePos, 120.0f, new int[0]);
    }

    /**
     * Manual binary search over a sorted int array using long comparison
     * (no casting of {@code posMs} down to int): true iff some beat {@code b}
     * satisfies {@code |b - posMs| <= windowMs}. Null/empty arrays are false.
     */
    public static boolean isBeatNear(int[] sortedBeats, long posMs, int windowMs) {
        if (sortedBeats == null || sortedBeats.length == 0 || windowMs < 0) {
            return false;
        }
        long window = windowMs;
        // Lower bound: first index whose beat >= posMs.
        int lo = 0;
        int hi = sortedBeats.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if ((long) sortedBeats[mid] < posMs) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        if (lo < sortedBeats.length) {
            long diff = (long) sortedBeats[lo] - posMs;
            if (diff >= 0 && diff <= window) {
                return true;
            }
        }
        if (lo > 0) {
            long diff = posMs - (long) sortedBeats[lo - 1];
            if (diff >= 0 && diff <= window) {
                return true;
            }
        }
        return false;
    }

    private static float bassEnergy01(VizFile viz, int frameIndex) {
        int sum = 0;
        for (int band = 0; band < 4; band++) {
            sum += viz.bandEnergyUnsigned(frameIndex, band);
        }
        return sum / (4.0f * 255.0f);
    }

    private static float overallEnergy01(VizFile viz, int frameIndex) {
        return (float) overallEnergy01Double(viz, frameIndex);
    }

    private static double overallEnergy01Double(VizFile viz, int frameIndex) {
        int sum = 0;
        for (int band = 0; band < VizFile.BAND_COUNT; band++) {
            sum += viz.bandEnergyUnsigned(frameIndex, band);
        }
        return sum / (16.0 * 255.0);
    }

    private static boolean computeHype(VizFile viz, long posMs, double hypeThreshold) {
        int frameStepMs = viz.frameStepMs();
        long first = Math.max(0L, ceilDiv(posMs - HYPE_WINDOW_MS, frameStepMs));
        long last = Math.min((long) viz.frameCount() - 1, posMs / frameStepMs);
        long n = last - first + 1;
        if (n <= 0 || n * (long) frameStepMs < MIN_HYPE_COVERAGE_MS) {
            return false;
        }
        long sampleCount = Math.min(n, (long) MAX_HYPE_SAMPLES);
        double sum = 0.0;
        for (long k = 0; k < sampleCount; k++) {
            long sampleIdx;
            if (sampleCount == 1) {
                sampleIdx = first;
            } else {
                sampleIdx = first + (k * (n - 1)) / (sampleCount - 1);
            }
            sum += overallEnergy01Double(viz, (int) sampleIdx);
        }
        double avg = sum / (double) sampleCount;
        return avg >= clampedThreshold(hypeThreshold);
    }

    private static double clampedThreshold(double hypeThreshold) {
        if (!Double.isFinite(hypeThreshold)) {
            return DEFAULT_HYPE_THRESHOLD;
        }
        return Math.max(0.0, Math.min(1.0, hypeThreshold));
    }

    /** Ceiling division for a positive divisor (handles negative dividends). */
    private static long ceilDiv(long dividend, long divisor) {
        if (dividend >= 0) {
            return (dividend + divisor - 1) / divisor;
        }
        return dividend / divisor;
    }
}
