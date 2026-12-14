package dev.fugu.companion.client.boss;

import dev.fugu.companion.client.boss.AshvaldMotionLibrary.MotionSample;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.EvaluatedSkeleton;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.Vec3f;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Pure-Java 3D VFX math for Ashvald:
 * 1. Ring-buffered greatsword slash ribbon quads (Phase 1 soot + ash-white flash, Phase 2 molten orange + incandescent core).
 * 2. Ground fissure decals with fade-in/hold/fade-out lifecycle.
 * 3. Tumbling 3D rock debris particles with gravity and ground bounce.
 * 4. Expanding 3D shockwave rings (slanted ground wall + ground glow band) spawned on impacts.
 */
public final class AshvaldSlashTrailMath {
    public static final int RING_CAPACITY = 64;
    public static final long TRAIL_LIFETIME_MS = 420L;
    public static final float MIN_SAMPLE_MOVEMENT = 0.04f;
    public static final int MAX_FISSURES = 24;
    public static final int MAX_DEBRIS = 96;
    public static final int MAX_SHOCKWAVES = 12;
    /** Extra flare beyond the sword tip (meters) that widens the slash ribbon. */
    public static final float TIP_FLARE_METERS = 0.10f;
    public static final float GRAVITY_MPS2 = -18.0f;

    public static final int PHASE1_CORE_ARGB = 0xFFFFF5E0;
    // Edge vertex tints multiply the (already dark) armor slash texture in the
    // translucent pass, so they must stay near-white or the band collapses to
    // near-black and the arc disappears against dark backgrounds.
    public static final int PHASE1_EDGE_ARGB = 0xFFFFC896;
    public static final int PHASE2_CORE_ARGB = 0xFFFFF3C4;
    public static final int PHASE2_EDGE_ARGB = 0xFFFFD9B0;
    /** Target spacing (ms) when subdividing sparse low-fps ribbon segments. */
    public static final long RIBBON_SUBDIVIDE_STEP_MS = 16L;
    /** Segments spanning a longer silence are broken instead of bridged. */
    public static final long RIBBON_MAX_SEGMENT_GAP_MS = 160L;
    public static final int RIBBON_MAX_SUBDIVISIONS = 8;
    /** Max Catmull-Rom deviation from the linear chord, as a fraction of chord length. */
    public static final float RIBBON_MAX_CATROM_DEVIATION_FRACTION = 0.28f;
    /** Tip travel below this (meters) in one segment is degenerate and never bridged. */
    public static final float RIBBON_MIN_TIP_SEGMENT_METERS = 0.02f;
    /** Adjacent tip segments turning past this normalized dot product form a hairpin. */
    public static final float RIBBON_MAX_REVERSAL_DOT = -0.5f;
    /** Motion-time step for true-pose interpolation between rendered frames. */
    public static final int INTERPOLATION_STEP_MS = 8;
    public static final int INTERPOLATION_MAX_GAP_MS = 320;
    public static final int INTERPOLATION_MAX_SAMPLES = 40;

    private final TrailNode[] ring = new TrailNode[RING_CAPACITY];
    private int head;
    private int count;

    private final List<GroundFissure> fissures = new ArrayList<>();
    private final List<MutableDebris> debris = new ArrayList<>();
    private final List<ShockwaveRing> shockwaves = new ArrayList<>();

    public record TrailNode(Vec3f base, Vec3f tip, long timestampMs, boolean molten) {}

    /**
     * One true sword pose at an intermediate motion time, evaluated from the
     * motion clip itself (not chord-interpolated between rendered frames) so a
     * low-fps client still records the actual swing path and cannot skip the
     * narrow impact window between two rendered frames.
     */
    public record InterpolatedSwordSample(
            int elapsedMs, Vec3f guard, Vec3f tip, boolean slashActive, boolean impactFrame) {}

    public record TrailQuad(
            Vec3f b0,
            Vec3f t0,
            Vec3f t1,
            Vec3f b1,
            float u0,
            float u1,
            float alpha,
            int coreArgb,
            int edgeArgb) {}

    public record GroundFissure(
            double x,
            double y,
            double z,
            float yawDeg,
            float length,
            float width,
            long spawnedAtMs,
            long durationMs,
            boolean molten) {
        public float alphaAt(long nowMs) {
            if (durationMs <= 0L) {
                return 0.0f;
            }
            long age = nowMs - spawnedAtMs;
            if (age < 0L || age >= durationMs) {
                return 0.0f;
            }
            float t = (float) age / (float) durationMs;
            if (t < 0.12f) {
                return t / 0.12f;
            }
            if (t > 0.72f) {
                return Math.clamp((1.0f - t) / 0.28f, 0.0f, 1.0f);
            }
            return 1.0f;
        }
    }

    /**
     * Expanding 3D shockwave ring spawned on sword impacts. Radius grows from
     * {@code startRadius} to {@code maxRadius} with an ease-out curve while alpha
     * fades in fast, holds, then fades out over {@code durationMs}.
     */
    public record ShockwaveRing(
            double x,
            double y,
            double z,
            float startRadius,
            float maxRadius,
            float height,
            long spawnedAtMs,
            long durationMs,
            boolean molten) {
        public float progressAt(long nowMs) {
            if (durationMs <= 0L) {
                return 1.0f;
            }
            float t = (float) (nowMs - spawnedAtMs) / (float) durationMs;
            return Math.clamp(t, 0.0f, 1.0f);
        }

        public float radiusAt(long nowMs) {
            float start = Math.max(0.0f, startRadius);
            float max = Math.max(start, maxRadius);
            float t = progressAt(nowMs);
            float eased = 1.0f - (1.0f - t) * (1.0f - t);
            return start + (max - start) * eased;
        }

        /** Wall height grows from 35% to {@code height} as the ring expands. */
        public float heightAt(long nowMs) {
            return Math.max(0.0f, height) * (0.35f + 0.65f * progressAt(nowMs));
        }

        public float alphaAt(long nowMs) {
            if (durationMs <= 0L) {
                return 0.0f;
            }
            long age = nowMs - spawnedAtMs;
            if (age < 0L || age >= durationMs) {
                return 0.0f;
            }
            float t = (float) age / (float) durationMs;
            if (t < 0.10f) {
                return t / 0.10f;
            }
            if (t > 0.45f) {
                return Math.clamp((1.0f - t) / 0.55f, 0.0f, 1.0f);
            }
            return 1.0f;
        }
    }

    public record RockDebris(
            double x,
            double y,
            double z,
            float rotXRad,
            float rotYRad,
            float rotZRad,
            float scale,
            float alpha,
            boolean moltenEdge) {}

    private static final class MutableDebris {
        double x, y, z;
        double vx, vy, vz;
        double groundY;
        float rotX, rotY, rotZ;
        float vRotX, vRotY, vRotZ;
        float scale;
        float ageSec;
        float lifetimeSec;
        boolean moltenEdge;
    }

    public void clear() {
        clearTrail();
        fissures.clear();
        debris.clear();
        shockwaves.clear();
    }

    /** Drops only the sword ribbon history (e.g. on motion change), keeping other FX. */
    public void clearTrail() {
        for (int i = 0; i < RING_CAPACITY; i++) {
            ring[i] = null;
        }
        head = 0;
        count = 0;
    }

    /**
     * Evaluates true sword poses strictly between two motion times at
     * {@link #INTERPOLATION_STEP_MS} spacing (capped), yaw-lerping between the
     * bracketing render yaws. Returns empty for non-forward or over-long gaps;
     * the caller then relies on ribbon subdivision between the endpoints.
     */
    public static List<InterpolatedSwordSample> interpolateSwordSamples(
            int motionId,
            int fromElapsedMs,
            int toElapsedMs,
            int durationMs,
            int phase,
            float fromRenderYawDeg,
            float toRenderYawDeg) {
        if (durationMs <= 0 || toElapsedMs <= fromElapsedMs) {
            return List.of();
        }
        int gapMs = toElapsedMs - fromElapsedMs;
        if (gapMs > INTERPOLATION_MAX_GAP_MS) {
            return List.of();
        }
        int step =
                Math.max(
                        INTERPOLATION_STEP_MS,
                        (gapMs + INTERPOLATION_MAX_SAMPLES - 1) / INTERPOLATION_MAX_SAMPLES);
        List<InterpolatedSwordSample> out = new ArrayList<>();
        for (int elapsed = fromElapsedMs + step; elapsed < toElapsedMs; elapsed += step) {
            float frac = (float) (elapsed - fromElapsedMs) / (float) gapMs;
            float yawDeg = lerpYawDeg(fromRenderYawDeg, toRenderYawDeg, frac);
            MotionSample motion = AshvaldMotionLibrary.evaluate(motionId, elapsed, durationMs, phase);
            EvaluatedSkeleton skeleton =
                    AshvaldSkeletonMath.evaluate(motion.bonePoses(), -yawDeg);
            out.add(
                    new InterpolatedSwordSample(
                            elapsed,
                            skeleton.swordGuard(),
                            skeleton.swordTip(),
                            motion.slashActive(),
                            motion.impactFrame()));
        }
        return List.copyOf(out);
    }

    private static float lerpYawDeg(float fromDeg, float toDeg, float t) {
        float diff = (toDeg - fromDeg) % 360.0f;
        if (diff >= 180.0f) {
            diff -= 360.0f;
        } else if (diff < -180.0f) {
            diff += 360.0f;
        }
        float result = (fromDeg + diff * t) % 360.0f;
        return result < 0.0f ? result + 360.0f : result;
    }

    public int ribbonSampleCount() {
        return count;
    }

    private static boolean isFinite(Vec3f v) {
        return v != null && Float.isFinite(v.x()) && Float.isFinite(v.y()) && Float.isFinite(v.z());
    }

    public void recordSwordSample(
            Vec3f base, Vec3f tip, long nowMs, boolean slashActive, boolean moltenPhase) {
        pruneExpiredNodes(nowMs);
        if (!slashActive || !isFinite(base) || !isFinite(tip)) {
            return;
        }
        if (count > 0) {
            TrailNode prev = ring[Math.floorMod(head - 1, RING_CAPACITY)];
            if (prev != null && nowMs < prev.timestampMs()) {
                // Clock/motion reset: never bridge a ribbon across the discontinuity.
                clearTrail();
            } else if (prev != null
                    && prev.tip().distanceTo(tip) < MIN_SAMPLE_MOVEMENT
                    && prev.base().distanceTo(base) < MIN_SAMPLE_MOVEMENT) {
                return;
            }
        }
        ring[head] = new TrailNode(base, tip, nowMs, moltenPhase);
        head = (head + 1) % RING_CAPACITY;
        if (count < RING_CAPACITY) {
            count++;
        }
    }

    /**
     * Welds the ribbon head to the newest live sword pose in place: replaces the
     * newest node (position and timestamp) instead of appending, so the glowing
     * leading edge stays glued to the rendered greatsword blade even when the
     * blade moved less than {@link #MIN_SAMPLE_MOVEMENT} since the last recorded
     * sample (where {@link #recordSwordSample} would silently drop the update and
     * leave the ribbon floating beside the blade).
     */
    public void updateLatestSwordSample(
            Vec3f base, Vec3f tip, long nowMs, boolean moltenPhase) {
        if (!isFinite(base) || !isFinite(tip)) {
            return;
        }
        pruneExpiredNodes(nowMs);
        if (count == 0) {
            ring[head] = new TrailNode(base, tip, nowMs, moltenPhase);
            head = (head + 1) % RING_CAPACITY;
            count = 1;
            return;
        }
        int newest = Math.floorMod(head - 1, RING_CAPACITY);
        TrailNode prev = ring[newest];
        if (prev != null && nowMs < prev.timestampMs()) {
            // Clock/motion reset: never bridge a ribbon across the discontinuity.
            clearTrail();
            ring[head] = new TrailNode(base, tip, nowMs, moltenPhase);
            head = (head + 1) % RING_CAPACITY;
            count = 1;
            return;
        }
        ring[newest] = new TrailNode(base, tip, nowMs, moltenPhase);
    }

    public List<TrailQuad> buildRibbonQuads(long nowMs, boolean moltenPhase) {
        return buildRibbonQuads(nowMs, moltenPhase, TRAIL_LIFETIME_MS);
    }

    /**
     * Ribbon with a caller-capped node age: only nodes no older than
     * {@code effectiveLife} (and not from the future) are bridged, and age
     * alpha is normalized against {@code effectiveLife} instead of the full
     * {@link #TRAIL_LIFETIME_MS}, so a short cap (e.g. 210ms) yields a crisp
     * arc that dies with the swing instead of lingering in mid-air. Caps
     * above {@link #TRAIL_LIFETIME_MS} clamp down to it; a non-positive cap
     * falls back to it.
     */
    public List<TrailQuad> buildRibbonQuads(long nowMs, boolean moltenPhase, long maxAgeMs) {
        long effectiveLife =
                maxAgeMs > 0L ? Math.min(maxAgeMs, TRAIL_LIFETIME_MS) : TRAIL_LIFETIME_MS;
        pruneExpiredNodes(nowMs);
        if (count < 2) {
            return List.of();
        }
        List<TrailNode> ordered = new ArrayList<>(count);
        int oldest = Math.floorMod(head - count, RING_CAPACITY);
        for (int i = 0; i < count; i++) {
            TrailNode node = ring[(oldest + i) % RING_CAPACITY];
            if (node != null && nowMs >= node.timestampMs() && (nowMs - node.timestampMs()) <= effectiveLife) {
                ordered.add(node);
            }
        }
        if (ordered.size() < 2) {
            return List.of();
        }

        // Time-aware subdivision: at low fps the recorded samples are sparse in
        // both time and tip travel, so each segment is subdivided (Catmull-Rom
        // through its neighbours, timestamps interpolated linearly in time) and
        // the arc follows the swing curve instead of cutting chords between the
        // few rendered poses. Dense segments stay unsplit with exact endpoints.
        // Segments spanning a long silence are broken rather than bridged.
        int nodeCount = ordered.size();
        int segs = nodeCount - 1;
        List<TrailQuad> quads = new ArrayList<>(nodeCount - 1);
        for (int i = 0; i < segs; i++) {
            TrailNode a = ordered.get(i);
            TrailNode b = ordered.get(i + 1);
            long gapMs = b.timestampMs() - a.timestampMs();
            if (gapMs > RIBBON_MAX_SEGMENT_GAP_MS) {
                continue;
            }
            int steps = subdivisionSteps(a, b, gapMs);
            boolean molten = moltenPhase || a.molten() || b.molten();
            int coreArgb = molten ? PHASE2_CORE_ARGB : PHASE1_CORE_ARGB;
            int edgeArgb = molten ? PHASE2_EDGE_ARGB : PHASE1_EDGE_ARGB;
            TrailNode prev = i > 0 ? ordered.get(i - 1) : a;
            TrailNode next = i + 2 < nodeCount ? ordered.get(i + 2) : b;
            // Disconnected swings must not pull each other's spline tangents.
            if (a.timestampMs() - prev.timestampMs() > RIBBON_MAX_SEGMENT_GAP_MS) prev = a;
            if (next.timestampMs() - b.timestampMs() > RIBBON_MAX_SEGMENT_GAP_MS) next = b;

            // Degenerate / hairpin segments can only pinch into bowtie spikes
            // (a backward 10Hz-snapshot jitter sample lands here): break the
            // ribbon instead of bridging a near-zero or sharply reversing tip step.
            Vec3f segTip = b.tip().sub(a.tip());
            float segTipLen = segTip.length();
            if (segTipLen < RIBBON_MIN_TIP_SEGMENT_METERS) {
                continue;
            }
            if (prev != a) {
                Vec3f prevTipVec = a.tip().sub(prev.tip());
                float prevTipLen = prevTipVec.length();
                if (prevTipLen < RIBBON_MIN_TIP_SEGMENT_METERS) {
                    prev = a;
                } else {
                    float turnDot =
                            (segTip.x() * prevTipVec.x()
                                    + segTip.y() * prevTipVec.y()
                                    + segTip.z() * prevTipVec.z())
                                    / (segTipLen * prevTipLen);
                    if (turnDot < RIBBON_MAX_REVERSAL_DOT) {
                        continue;
                    }
                }
            }
            if (next != b) {
                Vec3f nextTipVec = next.tip().sub(b.tip());
                float nextTipLen = nextTipVec.length();
                if (nextTipLen < RIBBON_MIN_TIP_SEGMENT_METERS) {
                    next = b;
                } else {
                    float nextDot =
                            (segTip.x() * nextTipVec.x()
                                    + segTip.y() * nextTipVec.y()
                                    + segTip.z() * nextTipVec.z())
                                    / (segTipLen * nextTipLen);
                    if (nextDot < RIBBON_MAX_REVERSAL_DOT) {
                        next = b;
                    }
                }
            }

            Vec3f prevBase = a.base();
            Vec3f prevTip = a.tip();
            long prevTs = a.timestampMs();
            float prevU = (float) i / (float) segs;
            for (int s = 1; s <= steps; s++) {
                float t = (float) s / (float) steps;
                Vec3f curBase =
                        s == steps
                                ? b.base()
                                : catmullRomClamped(prev.base(), a.base(), b.base(), next.base(), t);
                Vec3f curTip =
                        s == steps
                                ? b.tip()
                                : catmullRomClamped(prev.tip(), a.tip(), b.tip(), next.tip(), t);
                long curTs =
                        gapMs > 0L
                                ? a.timestampMs() + Math.round(gapMs * t)
                                : b.timestampMs();
                float curU = ((float) i + t) / (float) segs;
                long midAge = Math.max(0L, nowMs - (prevTs + curTs) / 2L);
                float lifeAlpha =
                        Math.clamp(1.0f - (float) midAge / (float) effectiveLife, 0.0f, 1.0f);
                float shapedLife = (float) Math.pow(lifeAlpha, 0.85);
                float taper = (prevU + curU) * 0.5f;
                // The slash texture already decays along its length (vDecay), so a strong
                // vertex taper here double-decays the crescent and starves its belly/tail.
                // Keep only a gentle taper: newest end opaque, fading toward the old tail.
                float alpha = Math.clamp(shapedLife * (0.62f + 0.38f * taper), 0.0f, 1.0f);
                // Wide flare: extend the tip TIP_FLARE_METERS beyond the sword tip
                // along the base->tip blade direction for a broad dramatic band.
                Vec3f tip0 = flareTip(prevBase, prevTip);
                Vec3f tip1 = flareTip(curBase, curTip);
                // Self-intersection (bowtie/pinch) guard: a blade that flips
                // within one quad (normalized base->tip dot < 0.25) or twists
                // past perpendicular (triangle-normal dot <= 0) would fold the
                // ribbon through itself, so the anomalous quad is skipped
                // (the subdivision cursor still advances past it).
                if (!isSelfIntersectingQuad(prevBase, tip0, tip1, curBase)) {
                    quads.add(
                            new TrailQuad(prevBase, tip0, tip1, curBase, prevU, curU, alpha, coreArgb, edgeArgb));
                }
                prevBase = curBase;
                prevTip = curTip;
                prevTs = curTs;
                prevU = curU;
            }
        }
        return quads;
    }

    public void spawnGroundFissure(
            double x,
            double y,
            double z,
            float yawDeg,
            float length,
            float width,
            long nowMs,
            long durationMs,
            boolean molten) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Float.isFinite(yawDeg) || !Float.isFinite(length) || !Float.isFinite(width)
                || durationMs <= 0L || length <= 0.0f || width <= 0.0f) {
            return;
        }
        fissures.removeIf(f -> (nowMs - f.spawnedAtMs()) >= f.durationMs());
        while (fissures.size() >= MAX_FISSURES) {
            fissures.remove(0);
        }
        fissures.add(new GroundFissure(x, y, z, yawDeg, length, width, nowMs, durationMs, molten));
    }

    public List<GroundFissure> activeFissures(long nowMs) {
        fissures.removeIf(f -> (nowMs - f.spawnedAtMs()) >= f.durationMs() || nowMs < f.spawnedAtMs());
        return List.copyOf(fissures);
    }

    public void spawnShockwaveRing(
            double x,
            double y,
            double z,
            float startRadius,
            float maxRadius,
            float height,
            long nowMs,
            long durationMs,
            boolean molten) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Float.isFinite(startRadius) || !Float.isFinite(maxRadius) || !Float.isFinite(height)
                || durationMs <= 0L || maxRadius <= 0.0f || height <= 0.0f) {
            return;
        }
        pruneExpiredShockwaves(nowMs);
        float start = Math.max(0.0f, startRadius);
        float max = Math.max(start, maxRadius);
        float h = Math.clamp(height, 0.05f, 4.0f);
        while (shockwaves.size() >= MAX_SHOCKWAVES) {
            shockwaves.remove(0);
        }
        shockwaves.add(new ShockwaveRing(x, y, z, start, max, h, nowMs, durationMs, molten));
    }

    public List<ShockwaveRing> activeShockwaves(long nowMs) {
        pruneExpiredShockwaves(nowMs);
        return List.copyOf(shockwaves);
    }

    private void pruneExpiredShockwaves(long nowMs) {
        shockwaves.removeIf(
                s -> nowMs < s.spawnedAtMs() || (nowMs - s.spawnedAtMs()) >= s.durationMs());
    }

    private static int subdivisionSteps(TrailNode a, TrailNode b, long gapMs) {
        float tipDist = a.tip().distanceTo(b.tip());
        float baseDist = a.base().distanceTo(b.base());
        if (gapMs <= 24L && tipDist <= 1.0f && baseDist <= 1.0f) {
            return 1;
        }
        int steps = 1;
        if (gapMs > 0L) {
            steps = Math.max(steps, (int) Math.ceil(gapMs / (double) RIBBON_SUBDIVIDE_STEP_MS));
        }
        steps = Math.max(steps, (int) Math.ceil(tipDist / 0.35));
        steps = Math.max(steps, (int) Math.ceil(baseDist / 0.35));
        return Math.clamp(steps, 1, RIBBON_MAX_SUBDIVISIONS);
    }

    private static Vec3f catmullRom(Vec3f p0, Vec3f p1, Vec3f p2, Vec3f p3, float t) {
        float t2 = t * t;
        float t3 = t2 * t;
        return new Vec3f(
                0.5f
                        * (2.0f * p1.x()
                                + (-p0.x() + p2.x()) * t
                                + (2.0f * p0.x() - 5.0f * p1.x() + 4.0f * p2.x() - p3.x()) * t2
                                + (-p0.x() + 3.0f * p1.x() - 3.0f * p2.x() + p3.x()) * t3),
                0.5f
                        * (2.0f * p1.y()
                                + (-p0.y() + p2.y()) * t
                                + (2.0f * p0.y() - 5.0f * p1.y() + 4.0f * p2.y() - p3.y()) * t2
                                + (-p0.y() + 3.0f * p1.y() - 3.0f * p2.y() + p3.y()) * t3),
                0.5f
                        * (2.0f * p1.z()
                                + (-p0.z() + p2.z()) * t
                                + (2.0f * p0.z() - 5.0f * p1.z() + 4.0f * p2.z() - p3.z()) * t2
                                + (-p0.z() + 3.0f * p1.z() - 3.0f * p2.z() + p3.z()) * t3));
    }

    /**
     * Uniform Catmull-Rom with the overshoot clamped back toward the linear chord:
     * the interpolated point may bulge off {@code p1.lerp(p2, t)} by at most
     * {@link #RIBBON_MAX_CATROM_DEVIATION_FRACTION} of the chord length. Smooth
     * swing arcs (bulge ~0.034*R on a 30deg step) pass untouched, while unevenly
     * spaced or jittered samples can no longer shoot vertices outside the arc
     * into needle spikes. A zero-length chord collapses to the chord point.
     */
    private static Vec3f catmullRomClamped(Vec3f p0, Vec3f p1, Vec3f p2, Vec3f p3, float t) {
        Vec3f linear = p1.lerp(p2, t);
        Vec3f raw = catmullRom(p0, p1, p2, p3, t);
        Vec3f deviation = raw.sub(linear);
        float devLen = deviation.length();
        float maxDev = RIBBON_MAX_CATROM_DEVIATION_FRACTION * p1.distanceTo(p2);
        if (devLen <= maxDev || devLen < 1e-6f) {
            return raw;
        }
        return linear.add(deviation.scale(maxDev / devLen));
    }

    /**
     * True when quad {@code (prevBase, tip0, tip1, curBase)} folds through
     * itself: the blade-axis vectors {@code tip0-prevBase} / {@code tip1-curBase}
     * point too far apart (normalized dot {@code < 0.25f}), or opposite
     * perimeter edges genuinely cross mid-edge (a twisted bowtie). A
     * zero-length blade axis (degenerate first sample) has no normalized dot
     * and keeps the legacy emission. The twist is tested by actual edge
     * crossing rather than the raw triangle-normal dot
     * ({@code (tip0-prevBase) x (tip1-tip0)} vs
     * {@code (tip1-curBase) x (curBase-prevBase)}), measured on the motion
     * library: on a guard-pivot swing the base barely travels while the
     * blade rotates, so those normals oppose on every quad of an otherwise
     * simple fan ribbon (a normal-dot test erases the whole low-fps arc and
     * breaks the continuous cleave), and opposite blade edges of pivot fans
     * only meet near the guard endpoints or as skew projection misses
     * (1-7cm apart). A genuine bowtie crosses near both edges' midpoints
     * with the segments actually meeting in 3D.
     */
    private static boolean isSelfIntersectingQuad(Vec3f prevBase, Vec3f tip0, Vec3f tip1, Vec3f curBase) {
        Vec3f e0 = tip0.sub(prevBase);
        Vec3f e1 = tip1.sub(curBase);
        float len0 = e0.length();
        float len1 = e1.length();
        if (len0 <= 1e-6f || len1 <= 1e-6f) {
            return false;
        }
        float axisDot = dot(e0, e1) / (len0 * len1);
        if (axisDot < 0.25f) {
            return true;
        }
        float coplanarityTol =
                0.1f * Math.min(tip1.sub(tip0).length(), curBase.sub(prevBase).length());
        return segmentsGenuinelyCross(prevBase, tip0, tip1, curBase, coplanarityTol)
                || segmentsGenuinelyCross(tip0, tip1, curBase, prevBase, coplanarityTol);
    }

    private static float dot(Vec3f a, Vec3f b) {
        return a.x() * b.x() + a.y() * b.y() + a.z() * b.z();
    }

    private static Vec3f cross(Vec3f a, Vec3f b) {
        return new Vec3f(
                a.y() * b.z() - a.z() * b.y(),
                a.z() * b.x() - a.x() * b.z(),
                a.x() * b.y() - a.y() * b.x());
    }

    /**
     * True when segments {@code a-b} and {@code c-d} cross near the middle of
     * both (parameters within {@code [0.2, 0.8]}) and actually meet in 3D
     * (dropped-axis gap at the projected crossing within {@code tol}),
     * tested on the quad's dominant projection plane (the axis with the
     * largest absolute fan-normal component is dropped). Endpoint-region
     * meetings are guard-pivot fan artifacts, and skew projection misses
     * (gap beyond {@code tol}) are simple quads seen at an angle.
     */
    private static boolean segmentsGenuinelyCross(Vec3f a, Vec3f b, Vec3f c, Vec3f d, float tol) {
        // Fan (Newell) normal of perimeter a-b-c-d from vertex a; stays
        // well-defined on guard-pivot quads where the base edge is a sliver.
        Vec3f n = cross(b.sub(a), c.sub(a)).add(cross(c.sub(a), d.sub(a)));
        if (n.length() <= 1e-9f) {
            return false;
        }
        float nx = Math.abs(n.x());
        float ny = Math.abs(n.y());
        float nz = Math.abs(n.z());
        int drop = (nx >= ny && nx >= nz) ? 0 : (ny >= nz ? 1 : 2);
        float ax = proj(a, drop, 0);
        float ay = proj(a, drop, 1);
        float rx = proj(b, drop, 0) - ax;
        float ry = proj(b, drop, 1) - ay;
        float sx = proj(d, drop, 0) - proj(c, drop, 0);
        float sy = proj(d, drop, 1) - proj(c, drop, 1);
        float den = rx * sy - ry * sx;
        if (Math.abs(den) <= 1e-12f) {
            return false;
        }
        float qx = proj(c, drop, 0) - ax;
        float qy = proj(c, drop, 1) - ay;
        float s = (qx * sy - qy * sx) / den;
        float t = (qx * ry - qy * rx) / den;
        if (s < 0.2f || s > 0.8f || t < 0.2f || t > 0.8f) {
            return false;
        }
        Vec3f pa = a.add(b.sub(a).scale(s));
        Vec3f pc = c.add(d.sub(c).scale(t));
        float gap = drop == 0 ? Math.abs(pa.x() - pc.x()) : drop == 1 ? Math.abs(pa.y() - pc.y()) : Math.abs(pa.z() - pc.z());
        return gap <= tol;
    }

    /** 2D projection coordinate: drops axis {@code drop} (0=x, 1=y, 2=z), {@code which} 0=u / 1=v. */
    private static float proj(Vec3f p, int drop, int which) {
        if (which == 1) {
            return drop == 2 ? p.y() : p.z();
        }
        return drop == 0 ? p.y() : p.x();
    }

    private static Vec3f flareTip(Vec3f base, Vec3f tip) {
        Vec3f dir = tip.sub(base);
        float len = dir.length();
        if (len <= 1e-4f) {
            return tip;
        }
        float s = TIP_FLARE_METERS / len;
        return new Vec3f(
                tip.x() + dir.x() * s, tip.y() + dir.y() * s, tip.z() + dir.z() * s);
    }

    public void spawnDebrisBurst(
            double x,
            double y,
            double z,
            int pieceCount,
            float speedScale,
            boolean moltenEdge,
            long seed) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Float.isFinite(speedScale)) {
            return;
        }
        int clampedCount = Math.clamp(pieceCount, 0, 32);
        if (clampedCount == 0) {
            return;
        }
        SplittableRandom rng = new SplittableRandom(seed);
        float s = Math.clamp(speedScale, 0.2f, 4.0f);
        for (int i = 0; i < clampedCount; i++) {
            while (debris.size() >= MAX_DEBRIS) {
                debris.remove(0);
            }
            MutableDebris d = new MutableDebris();
            double angle = rng.nextDouble(0.0, Math.PI * 2.0);
            double horiz = rng.nextDouble(2.2, 7.5) * s;
            d.x = x + Math.cos(angle) * rng.nextDouble(0.2, 1.1);
            d.y = y + rng.nextDouble(0.1, 0.5);
            d.z = z + Math.sin(angle) * rng.nextDouble(0.2, 1.1);
            d.groundY = y;
            d.vx = Math.cos(angle) * horiz;
            d.vy = rng.nextDouble(4.0, 10.5) * s;
            d.vz = Math.sin(angle) * horiz;
            d.rotX = (float) rng.nextDouble(0.0, Math.PI * 2.0);
            d.rotY = (float) rng.nextDouble(0.0, Math.PI * 2.0);
            d.rotZ = (float) rng.nextDouble(0.0, Math.PI * 2.0);
            d.vRotX = (float) rng.nextDouble(-8.0, 8.0);
            d.vRotY = (float) rng.nextDouble(-8.0, 8.0);
            d.vRotZ = (float) rng.nextDouble(-8.0, 8.0);
            d.scale = (float) rng.nextDouble(0.18, 0.52);
            d.ageSec = 0.0f;
            d.lifetimeSec = (float) rng.nextDouble(0.85, 1.55);
            d.moltenEdge = moltenEdge;
            debris.add(d);
        }
    }

    public void stepDebris(float dtSeconds) {
        if (!Float.isFinite(dtSeconds) || dtSeconds <= 0.0f) {
            return;
        }
        float dt = Math.min(dtSeconds, 0.05f);
        var it = debris.iterator();
        while (it.hasNext()) {
            MutableDebris d = it.next();
            d.ageSec += dt;
            if (d.ageSec >= d.lifetimeSec) {
                it.remove();
                continue;
            }
            d.vy += GRAVITY_MPS2 * dt;
            d.x += d.vx * dt;
            d.y += d.vy * dt;
            d.z += d.vz * dt;
            if (d.y < d.groundY) {
                d.y = d.groundY;
                d.vy = -d.vy * 0.32;
                d.vx *= 0.65;
                d.vz *= 0.65;
            }
            d.rotX += d.vRotX * dt;
            d.rotY += d.vRotY * dt;
            d.rotZ += d.vRotZ * dt;
        }
    }

    public List<RockDebris> activeDebris() {
        if (debris.isEmpty()) {
            return List.of();
        }
        List<RockDebris> out = new ArrayList<>(debris.size());
        for (MutableDebris d : debris) {
            float t = d.ageSec / d.lifetimeSec;
            float alpha = t > 0.72f ? Math.clamp((1.0f - t) / 0.28f, 0.0f, 1.0f) : 1.0f;
            out.add(new RockDebris(d.x, d.y, d.z, d.rotX, d.rotY, d.rotZ, d.scale, alpha, d.moltenEdge));
        }
        return out;
    }

    private void pruneExpiredNodes(long nowMs) {
        while (count > 0) {
            int oldest = Math.floorMod(head - count, RING_CAPACITY);
            TrailNode node = ring[oldest];
            if (node == null || (nowMs - node.timestampMs()) > TRAIL_LIFETIME_MS || nowMs < node.timestampMs()) {
                ring[oldest] = null;
                count--;
            } else {
                break;
            }
        }
    }
}
