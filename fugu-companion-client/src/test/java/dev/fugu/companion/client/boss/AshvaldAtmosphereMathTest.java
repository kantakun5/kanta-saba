package dev.fugu.companion.client.boss;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.boss.AshvaldAtmosphereMath.AtmosphereSnapshot;
import org.junit.jupiter.api.Test;

class AshvaldAtmosphereMathTest {
    private static final float DT = 0.05f;

    private static AtmosphereSnapshot step(AshvaldAtmosphereMath math, int steps,
            boolean active, int phase, boolean molten, double distance) {
        AtmosphereSnapshot snap = AtmosphereSnapshot.INACTIVE;
        for (int i = 0; i < steps; i++) {
            snap = math.step(active, phase, molten, distance, DT);
        }
        return snap;
    }

    @Test
    void inactiveByDefaultAndStaysRestored() {
        var math = new AshvaldAtmosphereMath();
        assertEquals(AtmosphereSnapshot.INACTIVE, math.snapshot());
        assertFalse(math.snapshot().active());
        assertEquals(0.0f, math.snapshot().blend(), 1e-6f);

        var snap = step(math, 40, false, 1, false, 10.0);
        assertFalse(snap.active());
        assertEquals(0.0f, snap.blend(), 1e-6f);
    }

    @Test
    void phase1FadesInOverAboutOneSecondToLeadenSky() {
        var math = new AshvaldAtmosphereMath();
        var early = step(math, 10, true, 1, false, 10.0);
        assertTrue(early.active());
        assertEquals(0.5f, early.blend(), 0.02f);
        assertEquals(0.0f, early.phase2Blend(), 1e-6f);

        var full = step(math, 10, true, 1, false, 10.0);
        assertEquals(1.0f, full.blend(), 1e-6f);
        assertEquals(AshvaldAtmosphereMath.PHASE1_SKY_RGB, full.skyRgb());
        assertEquals(AshvaldAtmosphereMath.PHASE1_HORIZON_ARGB, full.horizonArgb());
        assertEquals(AshvaldAtmosphereMath.PHASE1_FOG_R, full.fogR(), 1e-6f);
        assertEquals(AshvaldAtmosphereMath.PHASE1_FOG_G, full.fogG(), 1e-6f);
        assertEquals(AshvaldAtmosphereMath.PHASE1_FOG_B, full.fogB(), 1e-6f);
        assertEquals(22.0f, full.fogStart(), 1e-6f);
        assertEquals(66.0f, full.fogEnd(), 1e-6f);
        assertEquals(44.0f, full.skyEnd(), 1e-6f);
        assertEquals(34.0f, full.cloudEnd(), 1e-6f);
    }

    @Test
    void phase2TransitionsColorsAndFogOverAbout14Seconds() {
        var math = new AshvaldAtmosphereMath();
        step(math, 20, true, 1, false, 10.0);

        var midway = step(math, 14, true, 2, false, 10.0);
        assertEquals(1.0f, midway.blend(), 1e-6f);
        assertEquals(0.5f, midway.phase2Blend(), 0.02f);
        assertEquals(20.0f, midway.fogStart(), 0.1f);
        assertEquals(62.0f, midway.fogEnd(), 0.1f);
        assertEquals(41.0f, midway.skyEnd(), 0.1f);
        assertEquals(32.0f, midway.cloudEnd(), 0.1f);
        assertNotEquals(AshvaldAtmosphereMath.PHASE1_SKY_RGB, midway.skyRgb());
        assertNotEquals(AshvaldAtmosphereMath.PHASE2_SKY_RGB, midway.skyRgb());

        var full = step(math, 14, true, 2, false, 10.0);
        assertEquals(1.0f, full.phase2Blend(), 1e-6f);
        assertEquals(AshvaldAtmosphereMath.PHASE2_SKY_RGB, full.skyRgb());
        assertEquals(AshvaldAtmosphereMath.PHASE2_HORIZON_ARGB, full.horizonArgb());
        assertEquals(AshvaldAtmosphereMath.PHASE2_FOG_R, full.fogR(), 1e-6f);
        assertEquals(AshvaldAtmosphereMath.PHASE2_FOG_G, full.fogG(), 1e-6f);
        assertEquals(AshvaldAtmosphereMath.PHASE2_FOG_B, full.fogB(), 1e-6f);
        assertEquals(18.0f, full.fogStart(), 1e-6f);
        assertEquals(58.0f, full.fogEnd(), 1e-6f);
        assertEquals(38.0f, full.skyEnd(), 1e-6f);
        assertEquals(30.0f, full.cloudEnd(), 1e-6f);
    }

    @Test
    void moltenIgnitedCountsAsPhase2EvenAtPhase1() {
        var math = new AshvaldAtmosphereMath();
        var snap = step(math, 28, true, 1, true, 10.0);
        assertEquals(1.0f, snap.phase2Blend(), 1e-6f);
        assertEquals(AshvaldAtmosphereMath.PHASE2_SKY_RGB, snap.skyRgb());
    }

    @Test
    void distanceAttenuatesSmoothlyAndFullyRestoresBeyond72m() {
        assertEquals(1.0f, AshvaldAtmosphereMath.distanceFactor(0.0), 1e-6f);
        assertEquals(1.0f, AshvaldAtmosphereMath.distanceFactor(48.0), 1e-6f);
        assertEquals(0.5f, AshvaldAtmosphereMath.distanceFactor(60.0), 1e-6f);
        assertEquals(0.0f, AshvaldAtmosphereMath.distanceFactor(72.0), 1e-6f);
        assertEquals(0.0f, AshvaldAtmosphereMath.distanceFactor(80.0), 1e-6f);
        assertEquals(0.0f, AshvaldAtmosphereMath.distanceFactor(Double.NaN), 1e-6f);
        float at64 = AshvaldAtmosphereMath.distanceFactor(64.0);
        assertTrue(at64 > 0.0f && at64 < 0.5f);

        var math = new AshvaldAtmosphereMath();
        step(math, 20, true, 1, false, 10.0);
        var at60 = math.step(true, 1, false, 60.0, DT);
        assertEquals(0.5f, at60.blend(), 0.02f);

        var far = step(math, 30, true, 1, false, 90.0);
        assertFalse(far.active());
        assertEquals(0.0f, far.blend(), 1e-6f);
        // Raw blend decayed while far away, so returning does not snap back.
        var back = math.step(true, 1, false, 10.0, DT);
        assertTrue(back.blend() < 0.2f);
    }

    @Test
    void combatEndFadesOutFullyWithinAbout12Seconds() {
        var math = new AshvaldAtmosphereMath();
        step(math, 20, true, 2, true, 10.0);

        var midway = step(math, 12, false, 1, false, 10.0);
        assertTrue(midway.blend() > 0.0f && midway.blend() < 1.0f);

        var done = step(math, 12, false, 1, false, 10.0);
        assertFalse(done.active());
        assertEquals(0.0f, done.blend(), 1e-6f);
        assertEquals(0.0f, done.phase2Blend(), 0.02f);
    }

    @Test
    void fadeOutStaysVisibleWhenNoSampleRemainsAfterCombatEnds() {
        var math = new AshvaldAtmosphereMath();
        step(math, 20, true, 1, false, 10.0);
        // Boss sample cleared -> caller passes NaN distance; fade must not snap.
        var first = math.step(false, 1, false, Double.NaN, DT);
        assertTrue(first.blend() > 0.9f && first.blend() < 1.0f);
        var done = step(math, 23, false, 1, false, Double.NaN);
        assertEquals(0.0f, done.blend(), 1e-6f);
        assertFalse(done.active());
    }

    @Test
    void resetRestoresImmediately() {
        var math = new AshvaldAtmosphereMath();
        var full = step(math, 28, true, 2, false, 10.0);
        assertEquals(1.0f, full.blend(), 1e-6f);

        math.reset();
        var snap = math.snapshot();
        assertFalse(snap.active());
        assertEquals(0.0f, snap.blend(), 1e-6f);
        assertEquals(0.0f, snap.phase2Blend(), 1e-6f);
    }

    @Test
    void blendColorRgbPreservesBaseAlpha() {
        int base = 0x80112233;
        int target = AshvaldAtmosphereMath.PHASE1_SKY_RGB;
        assertEquals(base, AshvaldAtmosphereMath.blendColorRgb(base, target, 0.0f));
        assertEquals(0x80000000 | target, AshvaldAtmosphereMath.blendColorRgb(base, target, 1.0f));
        assertEquals(base, AshvaldAtmosphereMath.blendColorRgb(base, target, -1.0f));
        assertEquals(0x80000000 | target, AshvaldAtmosphereMath.blendColorRgb(base, target, 2.0f));

        int half = AshvaldAtmosphereMath.blendColorRgb(0xFF000000, 0xFFFFFF, 0.5f);
        assertEquals(0xFF808080, half);
    }

    @Test
    void blendSunriseArgbInterpolatesAlphaSoHorizonCanAppearAtDaytime() {
        int base = 0x00112233;
        int target = AshvaldAtmosphereMath.PHASE2_HORIZON_ARGB;
        assertEquals(base, AshvaldAtmosphereMath.blendSunriseArgb(base, target, 0.0f));
        assertEquals(target, AshvaldAtmosphereMath.blendSunriseArgb(base, target, 1.0f));
        int half = AshvaldAtmosphereMath.blendSunriseArgb(base, target, 0.5f);
        assertEquals((target >>> 24) / 2, half >>> 24);
        assertEquals(base, AshvaldAtmosphereMath.blendSunriseArgb(base, target, Float.NaN));
    }

    @Test
    void blendCappedDistanceNeverExceedsOriginalFog() {
        assertEquals(10.0f, AshvaldAtmosphereMath.blendCappedDistance(10.0f, 66.0f, 1.0f), 1e-6f);
        assertEquals(44.0f, AshvaldAtmosphereMath.blendCappedDistance(66.0f, 22.0f, 0.5f), 1e-6f);
        assertEquals(10.0f, AshvaldAtmosphereMath.blendCappedDistance(10.0f, 22.0f, 0.5f), 1e-6f);
    }

    @Test
    void nonFiniteInputsDoNotPoisonState() {
        var math = new AshvaldAtmosphereMath();
        var snap = math.step(true, 1, false, Double.NaN, Float.NaN);
        assertEquals(0.0f, snap.blend(), 1e-6f);
        var after = step(math, 20, true, 1, false, 10.0);
        assertEquals(1.0f, after.blend(), 1e-6f);
    }
}
