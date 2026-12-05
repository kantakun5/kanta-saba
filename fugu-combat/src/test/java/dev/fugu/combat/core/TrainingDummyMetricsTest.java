package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.TrainingDummyMetrics.DummyProfile;
import org.junit.jupiter.api.Test;

final class TrainingDummyMetricsTest {
    @Test
    void tracksFiveSecondRollingDpsTotalMaxHitAndIdleReset() {
        TrainingDummyMetrics metrics = new TrainingDummyMetrics();
        metrics.recordHit(50.0, 1_000L);
        metrics.recordHit(100.0, 2_000L);
        assertEquals(2, metrics.hits());
        assertEquals(150.0, metrics.total(), 0.0001);
        assertEquals(100.0, metrics.maxHit(), 0.0001);
        assertEquals(30.0, metrics.dps5s(3_000L), 0.0001);
        assertTrue(metrics.active(3_000L));

        // 1_000L drops out of the 5s window at t=6_500L, leaving only 100.0.
        assertEquals(20.0, metrics.dps5s(6_500L), 0.0001);
        assertEquals(150.0, metrics.total(), 0.0001);

        // After 10s of inactivity (t=13_000L), metrics reset automatically.
        assertFalse(metrics.active(13_000L));
        assertEquals(0, metrics.hits());
        assertEquals(0.0, metrics.total(), 0.0001);
        assertEquals(0.0, metrics.maxHit(), 0.0001);
    }

    @Test
    void cyclesDummyProfiles() {
        assertEquals(DummyProfile.ELITE, DummyProfile.NORMAL.next());
        assertEquals(DummyProfile.BOSS, DummyProfile.ELITE.next());
        assertEquals(DummyProfile.NORMAL, DummyProfile.BOSS.next());
        assertEquals(0.70, DummyProfile.BOSS.damageMultiplier(), 0.0001);
    }

    @Test
    void tracksAndResetsReactionCounter() {
        TrainingDummyMetrics metrics = new TrainingDummyMetrics();
        metrics.recordHit(40.0, 1_000L);
        metrics.recordReaction();
        metrics.recordReaction(1_500L);
        assertEquals(2, metrics.reactions());

        assertTrue(metrics.refresh(12_000L));
        assertEquals(0, metrics.reactions());
    }
}
