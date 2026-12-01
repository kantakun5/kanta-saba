package dev.fugu.jukebox.core.viz;

import dev.fugu.jukebox.core.protocol.JukeboxProtocol;

import java.util.Arrays;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Client-side time-synced visualizer lookahead buffer with 60fps asymmetric
 * attack/release smoothing and real-time effective EQ response scaling.
 */
public final class VisualizerLookaheadBuffer {
    public static final int BAND_COUNT = VizFile.BAND_COUNT;
    private static final int MAX_BUFFERED_FRAMES = 128;
    private static final long STALE_HOLD_GRACE_MS = 250L;
    private static final float ATTACK_TAU_SEC = 0.025f;
    private static final float RELEASE_TAU_SEC = 0.140f;
    private static final float BEAT_ATTACK_TAU_SEC = 0.015f;
    private static final float BEAT_RELEASE_TAU_SEC = 0.180f;

    private final NavigableMap<Long, byte[]> framesByTimeMs = new TreeMap<>();
    private final NavigableMap<Long, Float> beatEnergyByTimeMs = new TreeMap<>();
    private final float[] smoothedBands = new float[BAND_COUNT];
    private float smoothedBeat = 0.0f;
    private int lastStepMs = VizFile.DEFAULT_FRAME_STEP_MS;

    public synchronized void pushBundle(JukeboxProtocol.VizBundle bundle) {
        Objects.requireNonNull(bundle, "bundle");
        pushBundle(bundle.startFrameMs(), bundle.stepMs(), bundle.frames(), bundle.beatEnergy());
    }

    public synchronized void pushBundle(long startFrameMs, int stepMs, byte[][] frames, int beatEnergy) {
        if (stepMs <= 0) {
            throw new IllegalArgumentException("stepMs must be > 0");
        }
        Objects.requireNonNull(frames, "frames");
        this.lastStepMs = stepMs;
        float normalizedBeat = Math.max(0.0f, Math.min(1.0f, beatEnergy / 255.0f));
        for (int i = 0; i < frames.length; i++) {
            byte[] f = frames[i];
            if (f == null || f.length != BAND_COUNT) {
                throw new IllegalArgumentException("Each frame must have " + BAND_COUNT + " bytes");
            }
            long ts = startFrameMs + (long) i * stepMs;
            framesByTimeMs.put(ts, f.clone());
            beatEnergyByTimeMs.put(ts, i == 0 ? normalizedBeat : normalizedBeat * 0.5f);
        }
        while (framesByTimeMs.size() > MAX_BUFFERED_FRAMES) {
            Long oldest = framesByTimeMs.firstKey();
            framesByTimeMs.remove(oldest);
            beatEnergyByTimeMs.remove(oldest);
        }
    }

    public synchronized void clear() {
        framesByTimeMs.clear();
        beatEnergyByTimeMs.clear();
        Arrays.fill(smoothedBands, 0.0f);
        smoothedBeat = 0.0f;
    }

    public synchronized int bufferedFrameCount() {
        return framesByTimeMs.size();
    }

    /**
     * Samples the buffered visualizer state at {@code audioClockMs}, multiplies by {@code effectiveEqMultipliers16},
     * applies asymmetric attack/release smoothing for {@code dtSec}, writes the 16 normalized bar heights [0..1]
     * into {@code out16}, and returns the smoothed beat energy [0..1].
     */
    public synchronized float sampleAt(
            long audioClockMs,
            double dtSec,
            float[] effectiveEqMultipliers16,
            float[] out16
    ) {
        Objects.requireNonNull(out16, "out16");
        if (out16.length < BAND_COUNT) {
            throw new IllegalArgumentException("out16 must have length >= " + BAND_COUNT);
        }
        float dt = (!Double.isFinite(dtSec) || dtSec <= 0.0) ? (1.0f / 60.0f) : (float) Math.min(dtSec, 0.25);
        float attackAlpha = 1.0f - (float) Math.exp(-dt / ATTACK_TAU_SEC);
        float releaseAlpha = 1.0f - (float) Math.exp(-dt / RELEASE_TAU_SEC);
        float beatAttackAlpha = 1.0f - (float) Math.exp(-dt / BEAT_ATTACK_TAU_SEC);
        float beatReleaseAlpha = 1.0f - (float) Math.exp(-dt / BEAT_RELEASE_TAU_SEC);

        // Evict frames far behind current playback clock
        long evictBefore = audioClockMs - 2000L;
        while (!framesByTimeMs.isEmpty() && framesByTimeMs.firstKey() < evictBefore) {
            Long key = framesByTimeMs.firstKey();
            framesByTimeMs.remove(key);
            beatEnergyByTimeMs.remove(key);
        }

        Map.Entry<Long, byte[]> floor = framesByTimeMs.floorEntry(audioClockMs);
        Map.Entry<Long, byte[]> ceil = framesByTimeMs.ceilingEntry(audioClockMs);

        float targetBeat = 0.0f;
        for (int b = 0; b < BAND_COUNT; b++) {
            float rawTarget = sampleBand(audioClockMs, floor, ceil, b);
            float eqMult = 1.0f;
            if (effectiveEqMultipliers16 != null && b < effectiveEqMultipliers16.length) {
                float m = effectiveEqMultipliers16[b];
                if (Float.isFinite(m) && m >= 0.0f) {
                    eqMult = m;
                }
            }
            float target = Math.max(0.0f, Math.min(1.0f, rawTarget * eqMult));
            float current = smoothedBands[b];
            float alpha = target >= current ? attackAlpha : releaseAlpha;
            float next = current + alpha * (target - current);
            if (!Float.isFinite(next) || next < 1e-5f) {
                next = 0.0f;
            } else if (next > 1.0f) {
                next = 1.0f;
            }
            smoothedBands[b] = next;
            out16[b] = next;
        }

        if (floor != null && (audioClockMs - floor.getKey()) <= STALE_HOLD_GRACE_MS) {
            Float be = beatEnergyByTimeMs.get(floor.getKey());
            if (be != null) {
                targetBeat = be;
            }
        } else if (ceil != null && (ceil.getKey() - audioClockMs) <= lastStepMs) {
            Float be = beatEnergyByTimeMs.get(ceil.getKey());
            if (be != null) {
                targetBeat = be;
            }
        }
        float bAlpha = targetBeat >= smoothedBeat ? beatAttackAlpha : beatReleaseAlpha;
        smoothedBeat = smoothedBeat + bAlpha * (targetBeat - smoothedBeat);
        if (!Float.isFinite(smoothedBeat) || smoothedBeat < 1e-5f) {
            smoothedBeat = 0.0f;
        } else if (smoothedBeat > 1.0f) {
            smoothedBeat = 1.0f;
        }
        return smoothedBeat;
    }

    private float sampleBand(
            long audioClockMs,
            Map.Entry<Long, byte[]> floor,
            Map.Entry<Long, byte[]> ceil,
            int band
    ) {
        if (floor != null && ceil != null) {
            long t0 = floor.getKey();
            long t1 = ceil.getKey();
            if (t0 == t1) {
                return (floor.getValue()[band] & 0xFF) / 255.0f;
            }
            if (t1 - t0 <= (long) lastStepMs * 4L) {
                float v0 = (floor.getValue()[band] & 0xFF) / 255.0f;
                float v1 = (ceil.getValue()[band] & 0xFF) / 255.0f;
                float frac = (float) (audioClockMs - t0) / (float) (t1 - t0);
                return v0 + frac * (v1 - v0);
            }
        }
        if (floor != null && (audioClockMs - floor.getKey()) <= STALE_HOLD_GRACE_MS) {
            return (floor.getValue()[band] & 0xFF) / 255.0f;
        }
        if (ceil != null && (ceil.getKey() - audioClockMs) <= STALE_HOLD_GRACE_MS) {
            return (ceil.getValue()[band] & 0xFF) / 255.0f;
        }
        return 0.0f;
    }
}
