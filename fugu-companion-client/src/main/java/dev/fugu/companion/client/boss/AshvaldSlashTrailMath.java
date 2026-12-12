package dev.fugu.companion.client.boss;

import dev.fugu.companion.client.boss.AshvaldSkeletonMath.Vec3f;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Pure-Java 3D VFX math for Ashvald:
 * 1. Ring-buffered greatsword slash ribbon quads (Phase 1 soot + ash-white flash, Phase 2 molten orange + incandescent core).
 * 2. Ground fissure decals with fade-in/hold/fade-out lifecycle.
 * 3. Tumbling 3D rock debris particles with gravity and ground bounce.
 */
public final class AshvaldSlashTrailMath {
    public static final int RING_CAPACITY = 48;
    public static final long TRAIL_LIFETIME_MS = 260L;
    public static final float MIN_SAMPLE_MOVEMENT = 0.04f;
    public static final int MAX_FISSURES = 24;
    public static final int MAX_DEBRIS = 96;
    public static final float GRAVITY_MPS2 = -18.0f;

    public static final int PHASE1_CORE_ARGB = 0xFFF2ECE6;
    public static final int PHASE1_EDGE_ARGB = 0xFF4A4448;
    public static final int PHASE2_CORE_ARGB = 0xFFFFF3C4;
    public static final int PHASE2_EDGE_ARGB = 0xFFFF5510;

    private final TrailNode[] ring = new TrailNode[RING_CAPACITY];
    private int head;
    private int count;

    private final List<GroundFissure> fissures = new ArrayList<>();
    private final List<MutableDebris> debris = new ArrayList<>();

    public record TrailNode(Vec3f base, Vec3f tip, long timestampMs, boolean molten) {}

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
        for (int i = 0; i < RING_CAPACITY; i++) {
            ring[i] = null;
        }
        head = 0;
        count = 0;
        fissures.clear();
        debris.clear();
    }

    public int ribbonSampleCount() {
        return count;
    }

    public void recordSwordSample(
            Vec3f base, Vec3f tip, long nowMs, boolean slashActive, boolean moltenPhase) {
        pruneExpiredNodes(nowMs);
        if (!slashActive || base == null || tip == null) {
            return;
        }
        if (count > 0) {
            TrailNode prev = ring[Math.floorMod(head - 1, RING_CAPACITY)];
            if (prev != null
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

    public List<TrailQuad> buildRibbonQuads(long nowMs, boolean moltenPhase) {
        pruneExpiredNodes(nowMs);
        if (count < 2) {
            return List.of();
        }
        List<TrailNode> ordered = new ArrayList<>(count);
        int oldest = Math.floorMod(head - count, RING_CAPACITY);
        for (int i = 0; i < count; i++) {
            TrailNode node = ring[(oldest + i) % RING_CAPACITY];
            if (node != null) {
                ordered.add(node);
            }
        }
        if (ordered.size() < 2) {
            return List.of();
        }

        List<TrailQuad> quads = new ArrayList<>(ordered.size() - 1);
        int segs = ordered.size() - 1;
        for (int i = 0; i < segs; i++) {
            TrailNode a = ordered.get(i);
            TrailNode b = ordered.get(i + 1);
            float u0 = (float) i / (float) segs;
            float u1 = (float) (i + 1) / (float) segs;
            long midAge = Math.max(0L, nowMs - ((a.timestampMs() + b.timestampMs()) / 2L));
            float lifeAlpha = Math.clamp(1.0f - (float) midAge / (float) TRAIL_LIFETIME_MS, 0.0f, 1.0f);
            float taper = (u0 + u1) * 0.5f;
            float alpha = Math.clamp(lifeAlpha * (0.25f + 0.75f * taper), 0.0f, 1.0f);
            boolean molten = moltenPhase || a.molten() || b.molten();
            int coreArgb = molten ? PHASE2_CORE_ARGB : PHASE1_CORE_ARGB;
            int edgeArgb = molten ? PHASE2_EDGE_ARGB : PHASE1_EDGE_ARGB;
            quads.add(new TrailQuad(a.base(), a.tip(), b.tip(), b.base(), u0, u1, alpha, coreArgb, edgeArgb));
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
        if (durationMs <= 0L || length <= 0.0f || width <= 0.0f) {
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

    public void spawnDebrisBurst(
            double x,
            double y,
            double z,
            int pieceCount,
            float speedScale,
            boolean moltenEdge,
            long seed) {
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
