package dev.fugu.companion.client.boss;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class AshvaldTerrainDebrisMathTest {

    @Test
    void craterBurstSpawnsRadialUpwardFragmentsInRange() {
        AshvaldTerrainDebrisMath math = new AshvaldTerrainDebrisMath();
        int added = math.spawnCraterBurst(10.0, 64.0, -5.0, 3.0f, true, 42L);
        assertTrue(added >= 18 && added <= 32, "count " + added);
        List<AshvaldTerrainDebrisMath.BlockFragment> fragments = math.fragments();
        assertEquals(added, fragments.size());
        for (var f : fragments) {
            assertTrue(f.vy() > 0.0, "fragments peel upward: vy=" + f.vy());
            double horiz = Math.hypot(f.vx(), f.vz());
            assertTrue(horiz >= 1.6 && horiz <= 4.8, "radial ejection horiz=" + horiz);
            assertEquals(0.0f, f.ageSec(), 1e-6f);
            assertTrue(f.lifetimeSec() >= 0.26f && f.lifetimeSec() <= 0.52f,
                    "lifetime=" + f.lifetimeSec());
            assertTrue(f.vy() >= 1.6 && f.vy() <= 4.0, "vy=" + f.vy());
            assertTrue(f.halfSize() >= 0.026f && f.halfSize() <= 0.068f,
                    "halfSize=" + f.halfSize());
            assertTrue(f.emissiveCore() >= 0.20f && f.emissiveCore() <= 0.50f,
                    "molten emissiveCore=" + f.emissiveCore());
        }

        // Non-molten crater chunks carry at most a faint 0.00..0.10 emissive core.
        AshvaldTerrainDebrisMath cold = new AshvaldTerrainDebrisMath();
        cold.spawnCraterBurst(0.0, 64.0, 0.0, 3.0f, false, 43L);
        for (var f : cold.fragments()) {
            assertTrue(f.emissiveCore() >= 0.0f && f.emissiveCore() <= 0.10f,
                    "cold emissiveCore=" + f.emissiveCore());
        }
    }

    @Test
    void craterBurstCountClampsToSpecRangeAndCapsAt96() {
        AshvaldTerrainDebrisMath math = new AshvaldTerrainDebrisMath();
        assertEquals(32, math.spawnCraterBurst(0.0, 64.0, 0.0, 100, 3.0f, false, 1L));
        math.spawnCraterBurst(0.0, 64.0, 0.0, 100, 3.0f, false, 2L);
        math.spawnCraterBurst(0.0, 64.0, 0.0, 100, 3.0f, false, 3L);
        math.spawnCraterBurst(0.0, 64.0, 0.0, 100, 3.0f, false, 4L);
        assertEquals(AshvaldTerrainDebrisMath.MAX_BLOCK_FRAGMENTS, math.fragmentCount());
    }

    @Test
    void stepAppliesGravityBounceAndExpiry() {
        AshvaldTerrainDebrisMath math = new AshvaldTerrainDebrisMath();
        math.spawnCraterBurst(0.0, 0.0, 0.0, 3.0f, false, 7L);
        var first = math.fragments().get(0);

        math.step(0.05f, 0.0);
        var after = math.fragments().get(0);
        assertEquals(first.vy() - 18.0 * 0.05, after.vy(), 1e-6);
        assertEquals(0.05f, after.ageSec(), 1e-6f);
        assertTrue(after.rx() != first.rx() || after.vrx() == 0.0f, "rotation advances");

        // Long simulation: fragments land (never below the ground plane + half size) ...
        for (int i = 0; i < 200 && !math.fragments().isEmpty(); i++) {
            math.step(0.016f, 0.0);
            for (var f : math.fragments()) {
                assertTrue(f.y() >= f.halfSize() - 1e-9, "below ground: y=" + f.y());
            }
        }
        // ... and every fragment expires by lifetime.
        math.step(2.0f, 0.0);
        assertTrue(math.fragments().isEmpty());

        // Invalid steps are no-ops.
        math.spawnCraterBurst(0.0, 0.0, 0.0, 3.0f, false, 8L);
        int before = math.fragmentCount();
        math.step(Float.NaN, 0.0);
        math.step(0.0f, 0.0);
        math.step(-1.0f, 0.0);
        assertEquals(before, math.fragmentCount());
    }

    @Test
    void dragChipsEjectAgainstDragDirection() {
        AshvaldTerrainDebrisMath math = new AshvaldTerrainDebrisMath();
        int added = math.spawnDragChips(0.0, 0.0, 0.0, 10.0, 0.0, 0.0, 6, 11L);
        assertEquals(6, added);
        for (var f : math.fragments()) {
            assertTrue(f.vx() < 0.0, "chips fly backward: vx=" + f.vx());
            assertTrue(f.halfSize() >= 0.02f && f.halfSize() <= 0.055f + 1e-9f);
            assertTrue(f.lifetimeSec() >= 0.18f && f.lifetimeSec() <= 0.38f + 1e-9f);
            assertTrue(f.vy() > 0.0 && f.vy() <= 1.45 * 2.0 + 1e-9, "low arc: vy=" + f.vy());
        }
    }

    @Test
    void dragSparksStreamBackwardWithMoltenColors() {
        AshvaldTerrainDebrisMath math = new AshvaldTerrainDebrisMath();
        int added = math.spawnDragSparks(0.0, 1.0, 0.0, 8.0, 0.0, 0.0, 10, 13L);
        assertEquals(10, added);
        for (var s : math.sparks()) {
            assertTrue(s.vx() < 0.0, "sparks trail backward: vx=" + s.vx());
            assertEquals(0xFFFFFCE0, s.argbCore());
            assertEquals(0xFFFF6E14, s.argbTail());
            assertEquals(AshvaldTerrainDebrisMath.MOLTEN_CORE_ARGB, s.argbCore());
            assertEquals(AshvaldTerrainDebrisMath.MOLTEN_TAIL_ARGB, s.argbTail());
            // Tail sits behind the head along -velocity.
            assertTrue(s.tailX() > s.x());
            assertTrue(s.length() >= 0.22f && s.length() <= 0.48f, "length=" + s.length());
            assertTrue(s.width() >= 0.006f && s.width() <= 0.011f, "width=" + s.width());
            assertTrue(s.lifetimeSec() >= 0.16f && s.lifetimeSec() <= 0.32f,
                    "lifetime=" + s.lifetimeSec());
        }
        math.step(1.0f, 0.0);
        assertTrue(math.sparks().isEmpty(), "short-lived sparks expire");
    }

    @Test
    void impactSparksFountainUpwardWithSaturatedMoltenColors() {
        AshvaldTerrainDebrisMath molten = new AshvaldTerrainDebrisMath();
        assertEquals(12, molten.spawnImpactSparks(1.0, 2.0, 3.0, 12, true, 42L));
        assertEquals(12, molten.sparkCount());
        for (var s : molten.sparks()) {
            // V3.18: origins are scattered over a 0.35..1.55m ring (no single
            // point fountain), y stays on the impact plane.
            assertEquals(2.0, s.y(), 1e-9);
            double scatterR = Math.hypot(s.x() - 1.0, s.z() - 3.0);
            assertTrue(scatterR >= 0.35 - 1e-9 && scatterR <= 1.55 + 1e-9,
                    "scatter radius=" + scatterR);
            double horiz = Math.hypot(s.vx(), s.vz());
            assertTrue(horiz >= 3.2 && horiz <= 9.2, "horiz=" + horiz);
            assertTrue(s.vy() >= 2.2 && s.vy() <= 8.2, "vy=" + s.vy());
            assertTrue(s.length() >= 0.28f && s.length() <= 0.64f, "length=" + s.length());
            assertTrue(s.width() >= 0.007f && s.width() <= 0.012f, "width=" + s.width());
            assertTrue(s.lifetimeSec() >= 0.22f && s.lifetimeSec() <= 0.42f,
                    "lifetime=" + s.lifetimeSec());
            assertEquals(0xFFFFFCE4, s.argbCore());
            assertEquals(0xFFFF5E10, s.argbTail());
            assertEquals(AshvaldTerrainDebrisMath.IMPACT_MOLTEN_CORE_ARGB, s.argbCore());
            assertEquals(AshvaldTerrainDebrisMath.IMPACT_MOLTEN_TAIL_ARGB, s.argbTail());
        }

        // Phase-1 impacts share the same white-hot needle ramp.
        AshvaldTerrainDebrisMath phase1 = new AshvaldTerrainDebrisMath();
        assertEquals(6, phase1.spawnImpactSparks(0.0, 0.0, 0.0, 6, false, 7L));
        for (var s : phase1.sparks()) {
            assertEquals(0xFFFFFCE4, s.argbCore());
            assertEquals(0xFFFF5E10, s.argbTail());
            assertTrue(s.vy() >= 2.2 && s.vy() <= 8.2, "phase1 vy=" + s.vy());
            double phase1ScatterR = Math.hypot(s.x(), s.z());
            assertTrue(phase1ScatterR >= 0.35 - 1e-9 && phase1ScatterR <= 1.55 + 1e-9,
                    "phase1 scatter radius=" + phase1ScatterR);
        }

        // Count clamps into [0, MAX_SPARK_STREAKS]; non-finite origins are rejected.
        AshvaldTerrainDebrisMath clamped = new AshvaldTerrainDebrisMath();
        assertEquals(0, clamped.spawnImpactSparks(0.0, 0.0, 0.0, 0, true, 1L));
        assertEquals(0, clamped.spawnImpactSparks(0.0, 0.0, 0.0, -3, true, 1L));
        assertEquals(0, clamped.spawnImpactSparks(Double.NaN, 0.0, 0.0, 4, true, 1L));
        assertEquals(
                AshvaldTerrainDebrisMath.MAX_SPARK_STREAKS,
                clamped.spawnImpactSparks(0.0, 0.0, 0.0, 999, true, 1L));
        assertEquals(AshvaldTerrainDebrisMath.MAX_SPARK_STREAKS, clamped.sparkCount());
    }

    @Test
    void parryBurstSpawns36NeedleSparksPlusCrossFlash() {
        AshvaldTerrainDebrisMath math = new AshvaldTerrainDebrisMath();
        int added = math.spawnParryBurst(1.0, 2.0, 3.0, 99L);
        assertEquals(36, added);
        assertEquals(36, math.sparkCount());
        assertEquals(AshvaldTerrainDebrisMath.PARRY_SPARK_COUNT, math.sparkCount());

        for (var s : math.sparks()) {
            assertEquals(0xFFFFFFFF, s.argbCore());
            assertEquals(0xFFFFC840, s.argbTail());
            assertEquals(AshvaldTerrainDebrisMath.PARRY_CORE_ARGB, s.argbCore());
            assertEquals(AshvaldTerrainDebrisMath.PARRY_TAIL_ARGB, s.argbTail());
            // Legacy platinum/gold aliases now resolve to the same unified ramp.
            assertEquals(AshvaldTerrainDebrisMath.PARRY_CORE_ARGB,
                    AshvaldTerrainDebrisMath.PARRY_PLATINUM_ARGB);
            assertEquals(AshvaldTerrainDebrisMath.PARRY_CORE_ARGB,
                    AshvaldTerrainDebrisMath.PARRY_GOLD_CORE_ARGB);
            assertEquals(AshvaldTerrainDebrisMath.PARRY_TAIL_ARGB,
                    AshvaldTerrainDebrisMath.PARRY_GOLD_ARGB);
            assertTrue(s.length() >= 0.45f && s.length() <= 1.05f, "parry spark length=" + s.length());
            assertTrue(s.width() >= 0.008f && s.width() <= 0.014f, "parry spark width=" + s.width());
            assertTrue(s.lifetimeSec() >= 0.36f && s.lifetimeSec() <= 0.60f,
                    "parry spark lifetime=" + s.lifetimeSec());
            // V3.18: parry origins scatter over a 0.15..0.45m ring.
            double parryScatterR = Math.hypot(s.x() - 1.0, s.z() - 3.0);
            assertTrue(parryScatterR >= 0.15 - 1e-9 && parryScatterR <= 0.45 + 1e-9,
                    "parry scatter radius=" + parryScatterR);
            assertEquals(2.0, s.y(), 1e-9);
        }

        var flash = math.latestParryCrossFlash();
        assertNotNull(flash);
        assertEquals(2.65f, flash.size(), 1e-6f);
        assertEquals(0.65f, AshvaldTerrainDebrisMath.PARRY_CROSS_LIFETIME_SEC, 1e-6f);
        assertEquals(1.0f, flash.alpha(), 1e-6f);
        assertEquals(1.0f, math.parryCrossAlpha(), 1e-6f);

        float halfStep = AshvaldTerrainDebrisMath.PARRY_CROSS_LIFETIME_SEC * 0.5f;
        math.step(halfStep, 0.0);
        assertEquals(0.5f, math.parryCrossAlpha(), 1e-6f);
        math.step(halfStep, 0.0);
        assertNull(math.latestParryCrossFlash());
        assertEquals(0.0f, math.parryCrossAlpha(), 1e-6f);
    }

    @Test
    void craterDecalsCapAt16AndExpireByWallAndStepAge() {
        AshvaldTerrainDebrisMath math = new AshvaldTerrainDebrisMath();
        for (int i = 0; i < 20; i++) {
            assertTrue(math.spawnCraterDecal(i, 64.0, 0.0, 2.0f, 1_000L, 4_000L, i % 2 == 0, 100L + i));
        }
        assertEquals(16, math.decalCount());
        assertEquals(16, math.activeDecals(1_000L).size());
        assertEquals(0, math.activeDecals(5_000L).size());

        AshvaldTerrainDebrisMath stepped = new AshvaldTerrainDebrisMath();
        stepped.spawnCraterDecal(0.0, 64.0, 0.0, 3.0f, 0L, 1_000L, true, 5L);
        stepped.step(0.5f, 64.0);
        assertEquals(1, stepped.decalCount());
        stepped.step(0.5f, 64.0);
        assertEquals(0, stepped.decalCount());
    }

    @Test
    void clearResetsEverythingAndInvalidSpawnsAreRejected() {
        AshvaldTerrainDebrisMath math = new AshvaldTerrainDebrisMath();
        math.spawnCraterBurst(0.0, 0.0, 0.0, 3.0f, true, 1L);
        math.spawnDragSparks(0.0, 0.0, 0.0, 4, 2L);
        math.spawnParryBurst(0.0, 0.0, 0.0, 3L);
        math.spawnCraterDecal(0.0, 0.0, 0.0, 2.0f, 0L, true);
        assertTrue(math.fragmentCount() > 0 && math.sparkCount() > 0 && math.decalCount() > 0);

        math.clear();
        assertEquals(0, math.fragmentCount());
        assertEquals(0, math.sparkCount());
        assertEquals(0, math.decalCount());
        assertNull(math.latestParryCrossFlash());

        assertEquals(0, math.spawnCraterBurst(Double.NaN, 0.0, 0.0, 3.0f, false, 1L));
        assertEquals(0, math.spawnDragSparks(0.0, Double.NaN, 0.0, 8.0, 0.0, 0.0, 4, 1L));
        assertFalse(math.spawnCraterDecal(0.0, 0.0, 0.0, -1.0f, 0L, true));
        assertEquals(0, math.fragmentCount());
    }

    @Test
    void sparkCapEvictsOldestBeyond160() {
        AshvaldTerrainDebrisMath math = new AshvaldTerrainDebrisMath();
        for (int i = 0; i < 5; i++) {
            math.spawnDragSparks(0.0, 0.0, 0.0, 8.0, 0.0, 0.0, 40, 100L + i);
        }
        assertEquals(AshvaldTerrainDebrisMath.MAX_SPARK_STREAKS, math.sparkCount());
    }
}
