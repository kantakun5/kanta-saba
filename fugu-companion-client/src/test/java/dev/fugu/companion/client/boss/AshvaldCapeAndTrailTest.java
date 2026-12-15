package dev.fugu.companion.client.boss;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.boss.AshvaldSkeletonMath.BoneId;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.BonePose;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.Vec3f;
import java.util.EnumMap;
import org.junit.jupiter.api.Test;

class AshvaldCapeAndTrailTest {

    @Test
    void capePhysicsRespondsToWindAndRespectsReduceMotionCap() {
        AshvaldCapePhysics normal = new AshvaldCapePhysics();
        AshvaldCapePhysics reduced = new AshvaldCapePhysics();

        float dt = 1.0f / 144.0f;
        for (int i = 0; i < 180; i++) {
            normal.step(dt, 6.0f, 120.0f, 0.0f, 1.0f, false);
            reduced.step(dt, 6.0f, 120.0f, 0.0f, 1.0f, true);
        }

        // Outer cape tail should billow backward more under normal motion than reduced motion
        assertTrue(normal.pitchRad(3) > 0.35f);
        assertTrue(reduced.pitchRad(3) > 0.0f);
        assertTrue(reduced.pitchRad(3) <= normal.pitchRad(3) * 0.48f);

        EnumMap<BoneId, BonePose> poses = new EnumMap<>(BoneId.class);
        normal.applyTo(poses);
        assertTrue(poses.containsKey(BoneId.CAPE_0));
        assertTrue(poses.containsKey(BoneId.CAPE_3));
        double accumulated = poses.values().stream().mapToDouble(BonePose::rxRad).sum();
        assertEquals(normal.pitchRad(3), accumulated, 1e-6);
        assertTrue(accumulated < Math.PI / 2, "billowing cloth must not fold back toward the head");
    }

    @Test
    void slashTrailBuildsPhaseColoredRibbonQuadsAndExpiresOldSamples() {
        AshvaldSlashTrailMath trail = new AshvaldSlashTrailMath();

        for (int i = 0; i < 6; i++) {
            long t = 1_000L + i * 20L;
            trail.recordSwordSample(
                    new Vec3f(i * 0.2f, 1.5f, 0.0f),
                    new Vec3f(i * 0.8f, 1.5f, 5.0f),
                    t,
                    true,
                    false);
        }

        var phase1Quads = trail.buildRibbonQuads(1_110L, false);
        assertEquals(5, phase1Quads.size());
        assertEquals(AshvaldSlashTrailMath.PHASE1_CORE_ARGB, phase1Quads.get(0).coreArgb());
        assertEquals(AshvaldSlashTrailMath.PHASE1_EDGE_ARGB, phase1Quads.get(0).edgeArgb());
        assertEquals(0.0f, phase1Quads.get(0).u0(), 1e-5f);
        assertEquals(1.0f, phase1Quads.get(4).u1(), 1e-5f);
        // Leading (newest) segment stays clearly opaque; trailing tail fades.
        assertTrue(phase1Quads.get(4).alpha() > 0.8f);
        assertTrue(phase1Quads.get(4).alpha() > phase1Quads.get(0).alpha());
        assertTrue(phase1Quads.get(0).alpha() > 0.0f);

        var phase2Quads = trail.buildRibbonQuads(1_110L, true);
        assertEquals(AshvaldSlashTrailMath.PHASE2_CORE_ARGB, phase2Quads.get(0).coreArgb());
        assertEquals(AshvaldSlashTrailMath.PHASE2_EDGE_ARGB, phase2Quads.get(0).edgeArgb());

        // Wide flare: tip extends TIP_FLARE_METERS beyond the sword tip
        // (first sample base->tip length was exactly 5.0m).
        var first = phase1Quads.get(0);
        assertEquals(
                5.0f + AshvaldSlashTrailMath.TIP_FLARE_METERS,
                first.t0().distanceTo(first.b0()),
                0.02f);

        // Lifetime extended to 420ms: newest sample (t=1100) still alive at t=1400
        assertEquals(420L, AshvaldSlashTrailMath.TRAIL_LIFETIME_MS);
        assertEquals(64, AshvaldSlashTrailMath.RING_CAPACITY);
        assertEquals(5, trail.buildRibbonQuads(1_400L, true).size());

        // After TRAIL_LIFETIME_MS past the newest sample, ribbon clears completely
        assertTrue(trail.buildRibbonQuads(1_600L, true).isEmpty());
    }

    @Test
    void slashRibbonAlphaKeepsMidAndTailFromDoubleDecay() {
        // B-209 regression: the vertex taper used to multiply shapedLife by as little
        // as 0.35 on top of the texture-side vDecay, starving the crescent's belly
        // and tail. The taper floor is now 0.62 (newest end still the most opaque).
        AshvaldSlashTrailMath trail = new AshvaldSlashTrailMath();
        for (int i = 0; i < 6; i++) {
            trail.recordSwordSample(
                    new Vec3f(i * 0.2f, 1.5f, 0.0f),
                    new Vec3f(i * 0.8f, 1.5f, 5.0f),
                    1_000L + i * 20L,
                    true,
                    false);
        }
        var quads = trail.buildRibbonQuads(1_110L, false);
        assertEquals(5, quads.size());
        for (var quad : quads) {
            assertTrue(quad.alpha() >= 0.40f,
                    "Ribbon quad alpha starved by double decay: alpha=" + quad.alpha());
            assertTrue(quad.alpha() >= 0.0f && quad.alpha() <= 1.0f);
        }
        // Newest (leading) end stays clearly opaque and ahead of the tail.
        assertTrue(quads.get(quads.size() - 1).alpha() > 0.85f,
                "Leading ribbon quad faded: alpha=" + quads.get(quads.size() - 1).alpha());
        assertTrue(quads.get(quads.size() - 1).alpha() > quads.get(0).alpha());
    }

    @Test
    void lowFpsSparseSamplesAreSubdividedAlongCurvedArc() {
        AshvaldSlashTrailMath trail = new AshvaldSlashTrailMath();
        // 10fps-equivalent samples (100ms apart) sweeping a 90-degree tip arc.
        for (int i = 0; i < 4; i++) {
            double rad = Math.toRadians(i * 30.0);
            trail.recordSwordSample(
                    new Vec3f(i * 0.1f, 1.5f, 0.0f),
                    new Vec3f((float) (Math.cos(rad) * 5.0), 1.5f, (float) (Math.sin(rad) * 5.0)),
                    1_000L + i * 100L,
                    true,
                    false);
        }

        var quads = trail.buildRibbonQuads(1_310L, false);
        // Each sparse segment subdivides to the 8-step cap (tip travel ~2.6m).
        assertEquals(24, quads.size());
        assertEquals(0.0f, quads.get(0).u0(), 1e-5f);
        assertEquals(1.0f, quads.get(quads.size() - 1).u1(), 1e-5f);
        for (int i = 1; i < quads.size(); i++) {
            assertEquals(quads.get(i - 1).u1(), quads.get(i).u0(), 1e-5f);
            assertTrue(quads.get(i).u1() > quads.get(i).u0());
            assertTrue(quads.get(i).alpha() >= 0.0f && quads.get(i).alpha() <= 1.0f);
        }
        // Newest (leading) end is the most opaque, the trailing start the least.
        assertTrue(quads.get(quads.size() - 1).alpha() > quads.get(0).alpha());

        // Interior subdivision follows the arc, not the chord: the shared vertex
        // at the midpoint of segment 1 (30deg..60deg) bulges off the chord line
        // toward the true 5m-radius arc (flare length 0.55m is backed out).
        var mid = quads.get(11);
        Vec3f rawTip = rawFlaredTip(mid.t1(), mid.b1());
        Vec3f segStart = new Vec3f(0.1f, 1.5f, 0.0f);
        Vec3f segEnd = new Vec3f(0.2f, 1.5f, 0.0f);
        Vec3f aTip =
                new Vec3f((float) (Math.cos(Math.toRadians(30.0)) * 5.0), 1.5f,
                        (float) (Math.sin(Math.toRadians(30.0)) * 5.0));
        Vec3f bTip =
                new Vec3f((float) (Math.cos(Math.toRadians(60.0)) * 5.0), 1.5f,
                        (float) (Math.sin(Math.toRadians(60.0)) * 5.0));
        Vec3f chordMid = aTip.lerp(bTip, 0.5f);
        assertTrue(rawTip.distanceTo(chordMid) > 0.08f);
        assertTrue(rawTip.distanceTo(segStart) > 0.0f && rawTip.distanceTo(segEnd) > 0.0f);
    }

    private static Vec3f rawFlaredTip(Vec3f flaredTip, Vec3f base) {
        Vec3f dir = flaredTip.sub(base);
        float len = dir.length();
        if (len <= 1e-6f) {
            return flaredTip;
        }
        float rawLen = Math.max(0.0f, len - AshvaldSlashTrailMath.TIP_FLARE_METERS);
        return base.add(dir.scale(rawLen / len));
    }

    @Test
    void slashTrailDoesNotBridgeLongGapsAndClearTrailKeepsOtherFx() {
        AshvaldSlashTrailMath trail = new AshvaldSlashTrailMath();
        trail.recordSwordSample(new Vec3f(0.0f, 1.5f, 0.0f), new Vec3f(0.0f, 1.5f, 5.0f), 1_000L, true, false);
        trail.recordSwordSample(new Vec3f(0.3f, 1.5f, 0.0f), new Vec3f(0.3f, 1.5f, 5.0f), 1_020L, true, false);
        // 200ms silence (> RIBBON_MAX_SEGMENT_GAP_MS): ribbon must break here.
        trail.recordSwordSample(new Vec3f(2.0f, 1.5f, 0.0f), new Vec3f(2.0f, 1.5f, 5.0f), 1_220L, true, false);
        trail.recordSwordSample(new Vec3f(2.3f, 1.5f, 0.0f), new Vec3f(2.3f, 1.5f, 5.0f), 1_240L, true, false);

        var quads = trail.buildRibbonQuads(1_240L, false);
        assertEquals(2, quads.size());

        trail.spawnGroundFissure(0.0, 64.0, 0.0, 0.0f, 4.0f, 1.0f, 1_240L, 2_000L, false);
        trail.spawnShockwaveRing(0.0, 64.0, 0.0, 0.5f, 5.0f, 1.0f, 1_240L, 2_000L, false);
        trail.clearTrail();
        assertEquals(0, trail.ribbonSampleCount());
        assertTrue(trail.buildRibbonQuads(1_240L, false).isEmpty());
        // Fissures/shockwaves survive a trail-only clear (motion-change path).
        assertEquals(1, trail.activeFissures(1_240L).size());
        assertEquals(1, trail.activeShockwaves(1_240L).size());
    }

    @Test
    void firstCleaveLeavesAContinuousArcDuringTheSecondWarningEvenAtLowFrameRates() {
        int move = BossRenderSnapshot.MOTION_DELAYED_CLEAVE;
        for (int fps : new int[] {12, 24, 60, 144}) {
            AshvaldSlashTrailMath trail = new AshvaldSlashTrailMath();
            int prev = 0;
            for (int frame = 1; ; frame++) {
                int elapsed = Math.round(frame * 1000f / fps);
                for (var sub : AshvaldSlashTrailMath.interpolateSwordSamples(
                        move, prev, elapsed, 2900, 1, 0, 0)) {
                    trail.recordSwordSample(sub.guard(), sub.tip(), sub.elapsedMs(), sub.slashActive(), false);
                }
                var motion = AshvaldMotionLibrary.evaluate(move, elapsed, 2900, 1);
                var pose = AshvaldSkeletonMath.evaluate(motion.bonePoses());
                trail.recordSwordSample(pose.swordGuard(), pose.swordTip(), elapsed, motion.slashActive(), false);
                if (elapsed >= 1250) {
                    var ribbon = trail.buildRibbonQuads(elapsed, false);
                    assertFalse(ribbon.isEmpty(), "missing first swing at " + fps + " Hz");
                    assertTrue(ribbon.getFirst().t0().distanceTo(ribbon.getLast().t1()) > 3,
                            "trail is only a stub at " + fps + " Hz");
                    for (int i = 1; i < ribbon.size(); i++) {
                        assertEquals(ribbon.get(i - 1).t1(), ribbon.get(i).t0());
                    }
                    break;
                }
                prev = elapsed;
            }
        }
    }

    @Test
    void interpolatedSwordSamplesUseTrueMotionPosesAndCatchImpactBetweenFrames() {
        int durationMs = 58 * 50;
        int motionId = BossRenderSnapshot.MOTION_DELAYED_CLEAVE;
        // Bracket the first server cone impact (tick 23): both rendered frames
        // are outside the impact window, so a per-frame rising-edge check at
        // low fps would miss the shockwave entirely.
        int start = 22 * 50;
        int end = 26 * 50;
        var from = AshvaldMotionLibrary.evaluate(motionId, start, durationMs, 1);
        var to = AshvaldMotionLibrary.evaluate(motionId, end, durationMs, 1);
        assertTrue(from.slashActive() && !from.impactFrame());
        assertFalse(to.slashActive() || to.impactFrame());

        var subs =
                AshvaldSlashTrailMath.interpolateSwordSamples(
                        motionId, start, end, durationMs, 1, 0.0f, 0.0f);
        assertFalse(subs.isEmpty());
        assertTrue(subs.stream().allMatch(s -> s.elapsedMs() > start && s.elapsedMs() < end));
        assertTrue(subs.stream().anyMatch(s -> s.slashActive()));
        int firstImpact = subs.stream().filter(s -> s.impactFrame()).findFirst().orElseThrow().elapsedMs();
        assertTrue(firstImpact >= 1150 && firstImpact < 1150 + AshvaldSlashTrailMath.INTERPOLATION_STEP_MS);

        // Every interpolated sample is the true motion pose at its own time.
        for (var sub : subs) {
            var motion = AshvaldMotionLibrary.evaluate(motionId, sub.elapsedMs(), durationMs, 1);
            var skeleton = AshvaldSkeletonMath.evaluate(motion.bonePoses(), 0.0f);
            assertEquals(motion.slashActive(), sub.slashActive());
            assertEquals(motion.impactFrame(), sub.impactFrame());
            assertEquals(skeleton.swordGuard().x(), sub.guard().x(), 1e-4f);
            assertEquals(skeleton.swordGuard().y(), sub.guard().y(), 1e-4f);
            assertEquals(skeleton.swordGuard().z(), sub.guard().z(), 1e-4f);
            assertEquals(skeleton.swordTip().x(), sub.tip().x(), 1e-4f);
            assertEquals(skeleton.swordTip().y(), sub.tip().y(), 1e-4f);
            assertEquals(skeleton.swordTip().z(), sub.tip().z(), 1e-4f);
        }

        // Over-long or reversed gaps yield no samples (renderer falls back to
        // ribbon subdivision between the recorded endpoints).
        assertTrue(
                AshvaldSlashTrailMath.interpolateSwordSamples(
                                motionId, 0, 1_000, durationMs, 1, 0.0f, 0.0f)
                        .isEmpty());
        assertTrue(
                AshvaldSlashTrailMath.interpolateSwordSamples(
                                motionId, end, start, durationMs, 1, 0.0f, 0.0f)
                        .isEmpty());
    }

    @Test
    void shockwaveRingExpandsFadesCapsAndClears() {
        assertEquals(12, AshvaldSlashTrailMath.MAX_SHOCKWAVES);
        AshvaldSlashTrailMath trail = new AshvaldSlashTrailMath();

        // Invalid spawns are ignored
        trail.spawnShockwaveRing(0.0, 64.0, 0.0, 0.5f, 5.0f, 1.0f, 1_000L, 0L, true);
        assertTrue(trail.activeShockwaves(1_000L).isEmpty());

        trail.spawnShockwaveRing(10.0, 64.0, -5.0, 0.8f, 7.0f, 1.1f, 1_000L, 800L, true);
        var active = trail.activeShockwaves(1_000L);
        assertEquals(1, active.size());
        var ring = active.get(0);
        assertEquals(10.0, ring.x(), 1e-9);
        assertTrue(ring.molten());
        assertEquals(0.0f, ring.progressAt(1_000L), 1e-5f);
        assertEquals(0.8f, ring.radiusAt(1_000L), 1e-4f);
        assertEquals(0.0f, ring.alphaAt(999L), 1e-5f);

        // Monotonic expansion toward maxRadius, reaching it at the end
        assertTrue(ring.radiusAt(1_400L) > ring.radiusAt(1_200L));
        assertTrue(ring.radiusAt(1_400L) < 7.0f);
        assertEquals(7.0f, ring.radiusAt(1_800L), 1e-4f);

        // Fade: full early, partial mid-life, zero at/after expiry
        assertTrue(ring.alphaAt(1_200L) > 0.9f);
        float midAlpha = ring.alphaAt(1_400L);
        assertTrue(midAlpha > 0.0f && midAlpha < 1.0f);
        assertEquals(0.0f, ring.alphaAt(1_800L), 1e-5f);
        assertTrue(trail.activeShockwaves(1_800L).isEmpty());

        // Directly constructed record: before spawn alpha is 0, progress clamps to 0
        var direct = new AshvaldSlashTrailMath.ShockwaveRing(
                0.0, 64.0, 0.0, 0.5f, 3.0f, 0.7f, 2_000L, 600L, false);
        assertEquals(0.0f, direct.progressAt(1_500L), 1e-5f);
        assertEquals(0.5f, direct.radiusAt(1_500L), 1e-4f);
        assertEquals(0.0f, direct.alphaAt(1_500L), 1e-5f);

        // Cap: spawning beyond MAX_SHOCKWAVES evicts the oldest rings first
        for (int i = 0; i < 21; i++) {
            trail.spawnShockwaveRing(0.0, 64.0, 0.0, 0.5f, 5.0f, 1.0f, 2_000L + i * 10L, 5_000L, false);
        }
        var capped = trail.activeShockwaves(2_200L);
        assertEquals(AshvaldSlashTrailMath.MAX_SHOCKWAVES, capped.size());
        assertEquals(2_090L, capped.get(0).spawnedAtMs());

        trail.clear();
        assertTrue(trail.activeShockwaves(2_200L).isEmpty());
    }

    @Test
    void capePhysicsSwaysGentlyAtRestFromAshWind() {
        AshvaldCapePhysics normal = new AshvaldCapePhysics();
        AshvaldCapePhysics reduced = new AshvaldCapePhysics();
        float dt = 1.0f / 144.0f;
        float maxNormal = 0.0f;
        float maxReduced = 0.0f;
        for (int i = 0; i < 288; i++) {
            normal.step(dt, 0.0f, 0.0f, 0.0f, 0.0f, false);
            reduced.step(dt, 0.0f, 0.0f, 0.0f, 0.0f, true);
            maxNormal = Math.max(maxNormal, Math.abs(normal.pitchRad(3)));
            maxReduced = Math.max(maxReduced, Math.abs(reduced.pitchRad(3)));
        }
        // Resting hem still sways in the ash wind, but stays gentle...
        assertTrue(maxNormal > 0.02f);
        assertTrue(maxNormal < 0.45f);
        // ...and reduceMotion caps that sway well below the normal amplitude
        assertTrue(maxReduced > 0.0f);
        assertTrue(maxReduced <= maxNormal * 0.65f);
    }

    @Test
    void managesGroundFissuresAndBouncingRockDebrisLifecycle() {
        AshvaldSlashTrailMath vfx = new AshvaldSlashTrailMath();

        // V3.16 patrol P2: non-finite fissure coordinates / yaw / dimensions
        // must be rejected instead of spawning invisible NaN geometry.
        vfx.spawnGroundFissure(Double.NaN, 64.0, -5.0, 90.0f, 18.0f, 2.2f, 1_000L, 1_500L, true);
        vfx.spawnGroundFissure(10.0, 64.0, -5.0, Float.NaN, 18.0f, 2.2f, 1_000L, 1_500L, true);
        vfx.spawnGroundFissure(10.0, 64.0, -5.0, 90.0f, Float.POSITIVE_INFINITY, 2.2f, 1_000L, 1_500L, true);
        vfx.spawnGroundFissure(10.0, 64.0, -5.0, 90.0f, 18.0f, Float.NaN, 1_000L, 1_500L, true);
        assertTrue(vfx.activeFissures(1_000L).isEmpty());

        vfx.spawnGroundFissure(10.0, 64.0, -5.0, 90.0f, 18.0f, 2.2f, 1_000L, 1_500L, true);
        var active = vfx.activeFissures(1_400L);
        assertEquals(1, active.size());
        assertEquals(1.0f, active.get(0).alphaAt(1_400L), 1e-5f);
        assertTrue(vfx.activeFissures(2_600L).isEmpty());

        vfx.spawnDebrisBurst(10.0, 64.0, -5.0, 12, 1.0f, true, 12345L);
        assertEquals(12, vfx.activeDebris().size());

        // Non-finite debris origin / speedScale must not add NaN debris.
        vfx.spawnDebrisBurst(Double.NaN, 64.0, -5.0, 4, 1.0f, true, 999L);
        vfx.spawnDebrisBurst(10.0, Double.POSITIVE_INFINITY, -5.0, 4, 1.0f, true, 999L);
        vfx.spawnDebrisBurst(10.0, 64.0, -5.0, 4, Float.NaN, true, 999L);
        vfx.spawnDebrisBurst(10.0, 64.0, -5.0, 4, Float.POSITIVE_INFINITY, true, 999L);
        assertEquals(12, vfx.activeDebris().size());

        for (int i = 0; i < 30; i++) {
            vfx.stepDebris(1.0f / 60.0f);
        }
        for (var piece : vfx.activeDebris()) {
            assertTrue(piece.y() >= 64.0 - 1e-6);
            assertTrue(piece.moltenEdge());
        }

        // Advance past max lifetime (1.55s)
        for (int i = 0; i < 120; i++) {
            vfx.stepDebris(1.0f / 60.0f);
        }
        assertTrue(vfx.activeDebris().isEmpty());
    }

    @Test
    void catmullRomOvershootIsClampedOnUnevenSampleSpacing() {
        // B-209 forensic regression: uniform Catmull-Rom through unevenly spaced
        // samples shot subdivision points far outside the swing arc (the needle
        // spikes under the ribbon). The tiny P1->P2 chord sits between a 1m step
        // and a 4.9m step, so the raw spline bulges ~0.31m off a 0.14m chord;
        // the clamp must pin deviation to <= 0.28 * chord while subdivision runs.
        AshvaldSlashTrailMath trail = new AshvaldSlashTrailMath();
        Vec3f p0 = new Vec3f(0.0f, 1.5f, 0.0f);
        Vec3f p1 = new Vec3f(1.0f, 1.5f, 0.0f);
        Vec3f p2 = new Vec3f(1.1f, 1.5f, 0.1f);
        Vec3f p3 = new Vec3f(1.1f, 1.5f, 5.0f);
        Vec3f[] tips = {p0, p1, p2, p3};
        for (int i = 0; i < tips.length; i++) {
            Vec3f tip = tips[i];
            trail.recordSwordSample(
                    new Vec3f(tip.x() * 0.2f, 1.5f, tip.z() * 0.2f),
                    tip,
                    1_000L + i * 100L,
                    true,
                    false);
        }

        var quads = trail.buildRibbonQuads(1_310L, false);
        assertEquals(22, quads.size());
        float chordLen = p1.distanceTo(p2);
        float maxDev = AshvaldSlashTrailMath.RIBBON_MAX_CATROM_DEVIATION_FRACTION * chordLen;
        boolean sawSegment1 = false;
        for (var quad : quads) {
            if (quad.u0() < 1.0f / 3.0f - 1e-4f || quad.u1() > 2.0f / 3.0f + 1e-4f) {
                continue;
            }
            sawSegment1 = true;
            float t = quad.u1() * 3.0f - 1.0f;
            Vec3f rawTip = rawFlaredTip(quad.t1(), quad.b1());
            assertTrue(
                    rawTip.distanceTo(p1.lerp(p2, Math.clamp(t, 0.0f, 1.0f))) <= maxDev + 1e-3f,
                    "Catmull-Rom overshoot escaped the chord: rawTip=" + rawTip + " t=" + t);
            // Unclamped spline dives to z~-0.26 here; clamped points stay on the arc.
            assertTrue(rawTip.z() >= -0.05f, "spike vertex below the chord: " + rawTip);
        }
        assertTrue(sawSegment1);
    }

    @Test
    void reversingAndDegenerateSegmentsNeverFormSpikes() {
        // Hairpin jitter (tip advances, jumps backward, advances again) must be
        // broken, not bridged: only the two clean forward segments emit quads.
        AshvaldSlashTrailMath trail = new AshvaldSlashTrailMath();
        float[] xs = {0.0f, 1.0f, 2.0f, 1.0f, 2.0f};
        for (int i = 0; i < xs.length; i++) {
            trail.recordSwordSample(
                    new Vec3f(xs[i] * 0.1f, 1.5f, 0.0f),
                    new Vec3f(xs[i], 1.5f, 5.0f),
                    1_000L + i * 100L,
                    true,
                    false);
        }
        var quads = trail.buildRibbonQuads(1_410L, false);
        assertEquals(14, quads.size());
        for (var quad : quads) {
            assertTrue(rawFlaredTip(quad.t0(), quad.b0()).x() <= 2.0001f);
            assertTrue(rawFlaredTip(quad.t1(), quad.b1()).x() <= 2.0001f);
        }
        assertEquals(2.0f, rawFlaredTip(quads.getLast().t1(), quads.getLast().b1()).x(), 1e-3f);

        // Degenerate segment: tip parked (base still creeps) must not emit a quad.
        AshvaldSlashTrailMath parked = new AshvaldSlashTrailMath();
        parked.recordSwordSample(new Vec3f(0.0f, 1.5f, 0.0f), new Vec3f(0.0f, 1.5f, 5.0f), 1_000L, true, false);
        parked.recordSwordSample(new Vec3f(0.1f, 1.5f, 0.0f), new Vec3f(0.0f, 1.5f, 5.0f), 1_100L, true, false);
        parked.recordSwordSample(new Vec3f(0.2f, 1.5f, 0.0f), new Vec3f(1.0f, 1.5f, 5.0f), 1_200L, true, false);
        var parkedQuads = parked.buildRibbonQuads(1_210L, false);
        assertEquals(7, parkedQuads.size());
        assertEquals(0.1f, parkedQuads.get(0).b0().x(), 1e-5f);
    }

    @Test
    void updateLatestSwordSampleWeldsLeadingEdgeToLiveBlade() {
        // A live blade pose inside MIN_SAMPLE_MOVEMENT is dropped by
        // recordSwordSample; updateLatest must still weld the ribbon head to it
        // (in place, no extra node) so the glowing edge never detaches.
        AshvaldSlashTrailMath trail = new AshvaldSlashTrailMath();
        for (int i = 0; i < 3; i++) {
            trail.recordSwordSample(
                    new Vec3f(i * 0.2f, 1.5f, 0.0f),
                    new Vec3f(i * 0.8f, 1.5f, 5.0f),
                    1_000L + i * 20L,
                    true,
                    false);
        }
        Vec3f liveBase = new Vec3f(0.405f, 1.5f, 0.0f);
        Vec3f liveTip = new Vec3f(1.605f, 1.5f, 5.0f);
        trail.recordSwordSample(liveBase, liveTip, 1_040L, true, false);
        assertEquals(3, trail.ribbonSampleCount());
        trail.updateLatestSwordSample(liveBase, liveTip, 1_040L, false);
        assertEquals(3, trail.ribbonSampleCount());

        var quads = trail.buildRibbonQuads(1_040L, false);
        assertEquals(2, quads.size());
        var last = quads.getLast();
        assertEquals(liveBase.x(), last.b1().x(), 1e-5f);
        assertEquals(liveBase.y(), last.b1().y(), 1e-5f);
        assertEquals(liveBase.z(), last.b1().z(), 1e-5f);
        Vec3f rawTip = rawFlaredTip(last.t1(), last.b1());
        assertEquals(liveTip.x(), rawTip.x(), 1e-3f);
        assertEquals(liveTip.z(), rawTip.z(), 1e-3f);
        // Only the head moved; the tail anchors stay put.
        assertEquals(0.0f, quads.get(0).b0().x(), 1e-5f);

        // Empty trail: the weld seeds the head node.
        AshvaldSlashTrailMath empty = new AshvaldSlashTrailMath();
        empty.updateLatestSwordSample(liveBase, liveTip, 2_000L, true);
        assertEquals(1, empty.ribbonSampleCount());
    }

    @Test
    void cappedLifespanFiltersOldNodesAndNormalizesAgeAgainstCap() {
        // Tight 0.10m tip flare (V3.16): the ribbon edge hugs the blade in a
        // sharp crescent instead of bulging past the tip.
        assertEquals(0.10f, AshvaldSlashTrailMath.TIP_FLARE_METERS, 1e-9f);

        AshvaldSlashTrailMath trail = new AshvaldSlashTrailMath();
        for (int i = 0; i < 6; i++) {
            trail.recordSwordSample(
                    new Vec3f(i * 0.2f, 1.5f, 0.0f),
                    new Vec3f(i * 0.8f, 1.5f, 5.0f),
                    1_000L + i * 20L,
                    true,
                    false);
        }

        // 210ms cap at t=1250: only timestamps >= 1040 survive -> 4 nodes ->
        // 3 quads, vs 5 quads at the 420ms cap.
        var capped = trail.buildRibbonQuads(1_250L, false, 210L);
        assertEquals(3, capped.size());
        var full = trail.buildRibbonQuads(1_250L, false);
        assertEquals(5, full.size());
        // Age alpha is normalized against the 210ms cap, so even the newest
        // capped quad has faded well past the full-lifespan equivalent.
        assertTrue(capped.getLast().alpha() < full.getLast().alpha(),
                "capped alpha=" + capped.getLast().alpha() + " full=" + full.getLast().alpha());

        // Non-positive caps fall back to TRAIL_LIFETIME_MS and over-long caps
        // clamp to it: both reproduce the two-argument ribbon exactly.
        for (long cap : new long[] {0L, -1L, 9_999L, AshvaldSlashTrailMath.TRAIL_LIFETIME_MS}) {
            var viaCap = trail.buildRibbonQuads(1_250L, false, cap);
            assertEquals(full.size(), viaCap.size(), "cap " + cap);
            for (int i = 0; i < full.size(); i++) {
                assertEquals(full.get(i).alpha(), viaCap.get(i).alpha(), 1e-6f, "cap " + cap);
            }
        }

        // The 210ms cap expires the whole ribbon while the 420ms default lives.
        assertTrue(trail.buildRibbonQuads(1_310L, false, 210L).isEmpty());
        assertEquals(5, trail.buildRibbonQuads(1_310L, false).size());
    }

    @Test
    void bowtieQuadsFromBladeFlipOrBaseCrossingAreSuppressed() {
        // Blade flips ~180deg within a single segment (tip keeps travelling
        // +x while base->tip reverses): normalized axis dot ~= -1 < 0.25.
        AshvaldSlashTrailMath flipped = new AshvaldSlashTrailMath();
        flipped.recordSwordSample(new Vec3f(0.0f, 1.5f, 0.0f), new Vec3f(0.0f, 1.5f, 0.5f), 1_000L, true, false);
        flipped.recordSwordSample(new Vec3f(0.2f, 1.5f, 0.0f), new Vec3f(0.2f, 1.5f, 0.5f), 1_020L, true, false);
        flipped.recordSwordSample(new Vec3f(0.4f, 1.5f, 0.5f), new Vec3f(0.4f, 1.5f, 0.0f), 1_040L, true, false);
        var flippedQuads = flipped.buildRibbonQuads(1_040L, false);
        assertEquals(1, flippedQuads.size());
        assertEquals(0.0f, flippedQuads.get(0).b0().x(), 1e-5f);
        assertEquals(0.2f, flippedQuads.get(0).b1().x(), 1e-5f);

        // Blade axes stay aligned, but the base steps backward under a
        // forward-moving tip so the two triangle normals oppose each other
        // (twisted bowtie): cross-normal dot <= 0.
        AshvaldSlashTrailMath crossed = new AshvaldSlashTrailMath();
        crossed.recordSwordSample(new Vec3f(0.0f, 1.5f, 0.0f), new Vec3f(0.0f, 1.5f, 5.0f), 1_000L, true, false);
        crossed.recordSwordSample(new Vec3f(0.3f, 1.5f, 0.0f), new Vec3f(0.3f, 1.5f, 5.0f), 1_020L, true, false);
        crossed.recordSwordSample(new Vec3f(0.1f, 1.5f, 0.0f), new Vec3f(0.6f, 1.5f, 5.0f), 1_040L, true, false);
        var crossedQuads = crossed.buildRibbonQuads(1_040L, false);
        assertEquals(1, crossedQuads.size());
        assertEquals(0.3f, crossedQuads.get(0).b1().x(), 1e-5f);
    }
}
