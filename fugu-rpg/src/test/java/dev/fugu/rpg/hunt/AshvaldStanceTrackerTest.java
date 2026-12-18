package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AshvaldStanceTrackerTest {
    private static final double EPS = 1.0e-9d;

    @Test
    void startsAtPhase1FullStanceWithNormalMultiplier() {
        AshvaldStanceTracker tracker = new AshvaldStanceTracker();
        assertEquals(100.0d, tracker.currentStance(), EPS);
        assertEquals(AshvaldStanceTracker.PHASE1_MAX_STANCE, tracker.maxStance(), EPS);
        assertFalse(tracker.isStaggered(0L));
        assertEquals(1.0d, tracker.damageMultiplier(0L), EPS);
    }

    @Test
    void phaseChangeRaisesMaxToPhase2AndClampsCurrent() {
        AshvaldStanceTracker tracker = new AshvaldStanceTracker();
        tracker.applyHitDamage(20.0d, 1_000L); // -12 -> 88
        tracker.onPhaseChange(2);
        assertEquals(AshvaldStanceTracker.PHASE2_MAX_STANCE, tracker.maxStance(), EPS);
        assertEquals(88.0d, tracker.currentStance(), EPS);
        tracker.onPhaseChange(1);
        assertEquals(AshvaldStanceTracker.PHASE1_MAX_STANCE, tracker.maxStance(), EPS);
        assertEquals(88.0d, tracker.currentStance(), EPS);
    }

    @Test
    void hitDamageScalesFromMinToMax() {
        AshvaldStanceTracker light = new AshvaldStanceTracker();
        assertFalse(light.applyHitDamage(0.1d, 0L));
        // Any positive hit starts at the 5.0 minimum band.
        assertTrue(light.currentStance() < 100.0d - 5.0d + 0.1d);
        assertTrue(light.currentStance() >= 100.0d - 6.0d);

        AshvaldStanceTracker mid = new AshvaldStanceTracker();
        assertFalse(mid.applyHitDamage(10.0d, 0L));
        assertEquals(100.0d - 8.5d, mid.currentStance(), EPS);

        AshvaldStanceTracker heavy = new AshvaldStanceTracker();
        assertFalse(heavy.applyHitDamage(20.0d, 0L));
        assertEquals(100.0d - AshvaldStanceTracker.HIT_STANCE_MAX, heavy.currentStance(), EPS);

        AshvaldStanceTracker overkill = new AshvaldStanceTracker();
        assertFalse(overkill.applyHitDamage(1_000.0d, 0L));
        assertEquals(100.0d - AshvaldStanceTracker.HIT_STANCE_MAX, overkill.currentStance(), EPS);
    }

    @Test
    void nonPositiveOrNonFiniteHitsAreIgnored() {
        AshvaldStanceTracker tracker = new AshvaldStanceTracker();
        assertFalse(tracker.applyHitDamage(0.0d, 0L));
        assertFalse(tracker.applyHitDamage(-5.0d, 0L));
        assertFalse(tracker.applyHitDamage(Double.NaN, 0L));
        assertFalse(tracker.applyHitDamage(Double.POSITIVE_INFINITY, 0L));
        assertEquals(100.0d, tracker.currentStance(), EPS);
    }

    @Test
    void justDodgeParryDealsFortyStanceDamage() {
        AshvaldStanceTracker tracker = new AshvaldStanceTracker();
        assertFalse(tracker.applyJustDodgeParry(500L));
        assertEquals(100.0d - AshvaldStanceTracker.JUST_DODGE_STANCE_DAMAGE, tracker.currentStance(), EPS);
    }

    @Test
    void reachingZeroBreaksStanceOnceAndBlocksFurtherDamage() {
        AshvaldStanceTracker tracker = new AshvaldStanceTracker();
        assertFalse(tracker.applyJustDodgeParry(0L)); // 60
        assertFalse(tracker.applyJustDodgeParry(100L)); // 20
        assertFalse(tracker.applyHitDamage(20.0d, 200L)); // 8
        assertTrue(tracker.applyHitDamage(20.0d, 300L)); // 0 -> break
        assertEquals(0.0d, tracker.currentStance(), EPS);
        assertTrue(tracker.isStaggered(300L));
        assertEquals(AshvaldStanceTracker.STAGGER_DAMAGE_MULTIPLIER, tracker.damageMultiplier(300L), EPS);

        // No double-trigger while staggered.
        assertFalse(tracker.applyJustDodgeParry(400L));
        assertFalse(tracker.applyHitDamage(20.0d, 400L));
        assertEquals(0.0d, tracker.currentStance(), EPS);
        assertTrue(tracker.isStaggered(400L));
    }

    @Test
    void staggerEndsAtThreeSecondsAndFullyRestoresStance() {
        AshvaldStanceTracker tracker = new AshvaldStanceTracker();
        tracker.applyJustDodgeParry(1_000L);
        tracker.applyJustDodgeParry(1_100L);
        assertTrue(tracker.applyJustDodgeParry(1_200L)); // break at 1200, until 4200
        tracker.tick(4_199L);
        assertTrue(tracker.isStaggered(4_199L));
        assertEquals(1.5d, tracker.damageMultiplier(4_199L), EPS);

        tracker.tick(4_200L);
        assertFalse(tracker.isStaggered(4_200L));
        assertEquals(1.0d, tracker.damageMultiplier(4_200L), EPS);
        assertEquals(AshvaldStanceTracker.PHASE1_MAX_STANCE, tracker.currentStance(), EPS);
    }

    @Test
    void regenStartsAfterEightIdleSecondsAtEightPerSecond() {
        AshvaldStanceTracker tracker = new AshvaldStanceTracker();
        tracker.applyHitDamage(20.0d, 1_000L); // 88

        tracker.tick(9_000L); // exactly 8s idle: no regen yet
        assertEquals(88.0d, tracker.currentStance(), EPS);

        tracker.tick(10_000L); // +1s of regen
        assertEquals(96.0d, tracker.currentStance(), EPS);

        tracker.tick(11_000L); // capped at max
        assertEquals(100.0d, tracker.currentStance(), EPS);
        assertFalse(tracker.isStaggered(11_000L));
    }

    @Test
    void takingDamageResetsRegenDelay() {
        AshvaldStanceTracker tracker = new AshvaldStanceTracker();
        tracker.applyHitDamage(20.0d, 0L); // 88
        tracker.tick(9_000L); // +8 -> 96
        assertEquals(96.0d, tracker.currentStance(), EPS);
        tracker.applyHitDamage(20.0d, 9_000L); // 84, delay restarts
        tracker.tick(17_000L); // exactly 8s after the new hit: still no regen
        assertEquals(84.0d, tracker.currentStance(), EPS);
        tracker.tick(18_000L);
        assertEquals(92.0d, tracker.currentStance(), EPS);
    }

    @Test
    void phase2BreakUsesPhase2Max() {
        AshvaldStanceTracker tracker = new AshvaldStanceTracker(2);
        assertEquals(120.0d, tracker.currentStance(), EPS);
        tracker.applyJustDodgeParry(0L); // 80
        tracker.applyJustDodgeParry(100L); // 40
        tracker.applyJustDodgeParry(200L); // 0 -> break
        tracker.tick(3_200L);
        assertEquals(120.0d, tracker.currentStance(), EPS);
    }

    @Test
    void trackingTurnIsCappedAtFourteenDegreesAndWraps() {
        assertEquals(14.0f, HuntBossKit.turnTowardYaw(0.0f, 90.0f, 14.0f), 1.0e-6f);
        assertEquals(-14.0f, HuntBossKit.turnTowardYaw(0.0f, -90.0f, 14.0f), 1.0e-6f);
        assertEquals(10.0f, HuntBossKit.turnTowardYaw(0.0f, 10.0f, 14.0f), 1.0e-6f);
        // Wrap across the +/-180 seam takes the short way.
        assertEquals(-176.0f, HuntBossKit.turnTowardYaw(170.0f, -170.0f, 14.0f), 1.0e-6f);
        assertEquals(176.0f, HuntBossKit.turnTowardYaw(-170.0f, 170.0f, 14.0f), 1.0e-6f);
    }
}
