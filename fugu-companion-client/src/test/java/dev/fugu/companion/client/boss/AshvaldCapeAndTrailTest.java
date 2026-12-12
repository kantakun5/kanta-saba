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
        assertEquals(normal.pitchRad(3), poses.get(BoneId.CAPE_3).rxRad(), 1e-6f);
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

        var phase2Quads = trail.buildRibbonQuads(1_110L, true);
        assertEquals(AshvaldSlashTrailMath.PHASE2_CORE_ARGB, phase2Quads.get(0).coreArgb());
        assertEquals(AshvaldSlashTrailMath.PHASE2_EDGE_ARGB, phase2Quads.get(0).edgeArgb());

        // After TRAIL_LIFETIME_MS, ribbon clears completely
        assertTrue(trail.buildRibbonQuads(1_500L, true).isEmpty());
    }

    @Test
    void managesGroundFissuresAndBouncingRockDebrisLifecycle() {
        AshvaldSlashTrailMath vfx = new AshvaldSlashTrailMath();

        vfx.spawnGroundFissure(10.0, 64.0, -5.0, 90.0f, 18.0f, 2.2f, 1_000L, 1_500L, true);
        var active = vfx.activeFissures(1_400L);
        assertEquals(1, active.size());
        assertEquals(1.0f, active.get(0).alphaAt(1_400L), 1e-5f);
        assertTrue(vfx.activeFissures(2_600L).isEmpty());

        vfx.spawnDebrisBurst(10.0, 64.0, -5.0, 12, 1.0f, true, 12345L);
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
}
