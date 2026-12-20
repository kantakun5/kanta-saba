package dev.fugu.qol.feature.dragon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DragonSettlementTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    private static final UUID DRAGON = UUID.fromString("00000000-0000-0000-0000-0000000000dd");
    private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID B = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private static DragonSettlement settlement() {
        return new DragonSettlement("enc-1", DRAGON, WORLD, 1L, 200.0, 200.0, 1_000L);
    }

    private static void damageTo(DragonSettlement settlement, UUID actor, double raw, double before, double after, long tick) {
        Object ref = new Object();
        settlement.bufferDamage(actor, raw, before, after, 0.0, tick, ref, "ENTITY_ATTACK");
    }

    private static void settleDamage(DragonSettlement settlement, UUID actor, double raw, double before, double after, long tick) {
        damageTo(settlement, actor, raw, before, after, tick);
        settlement.settleTickEnd(after, 0.0);
    }

    @Test
    void tickEndSettlesPendingOnceAndBooksOnlyResidualHealing() {
        DragonSettlement settlement = settlement();
        damageTo(settlement, A, 10.0, 200.0, 190.0, 1L);
        assertTrue(settlement.pendingHitPresent());
        assertEquals(200.0, settlement.settledAccountingHp(), 1e-9, "pending must not settle at buffer time");

        DragonSettlement.TickEndResult first = settlement.settleTickEnd(190.0, 0.0);
        assertFalse(first.suppressedByDying());
        assertEquals(1L, first.settledHit().hitSeq());
        assertEquals(10.0, first.settledHit().effectiveHpDrop(), 1e-9);
        assertEquals(0.0, first.residualHealingApplied(), 1e-9);
        assertEquals(190.0, settlement.settledAccountingHp(), 1e-9);

        DragonSettlement.TickEndResult second = settlement.settleTickEnd(195.0, 0.0);
        assertEquals(5.0, second.residualHealingApplied(), 1e-9);
        assertEquals(5.0, settlement.totalHealing(), 1e-9);
        assertEquals(195.0, settlement.settledAccountingHp(), 1e-9);
        assertTrue(settlement.identityHolds());
    }

    @Test
    void regainEventSettlesPendingFirstAndTickEndNeverDoubleCounts() {
        DragonSettlement settlement = settlement();
        damageTo(settlement, A, 10.0, 200.0, 190.0, 1L);
        double applied = settlement.onRegainHealth(5.0, 195.0, 0.0);
        assertEquals(5.0, applied, 1e-9);
        assertEquals(5.0, settlement.totalHealing(), 1e-9);
        assertEquals(195.0, settlement.settledAccountingHp(), 1e-9);
        assertEquals(10.0, settlement.attributedPlayerDamageTotal(), 1e-9);

        DragonSettlement.TickEndResult tickEnd = settlement.settleTickEnd(195.0, 0.0);
        assertEquals(0.0, tickEnd.residualHealingApplied(), 1e-9);
        assertEquals(5.0, settlement.totalHealing(), 1e-9, "same heal must not be counted twice");
        assertEquals(1, settlement.hits().size());
        assertTrue(settlement.identityHolds());
    }

    @Test
    void regainAtFullHpAppliesZero() {
        DragonSettlement settlement = settlement();
        assertEquals(0.0, settlement.onRegainHealth(50.0, 200.0, 0.0), 1e-9);
        assertEquals(0.0, settlement.totalHealing(), 1e-9);
        assertTrue(settlement.identityHolds());
    }

    @Test
    void unknownDamageAndUnexplainedResidualDrop() {
        DragonSettlement settlement = settlement();
        settleDamage(settlement, null, 50.0, 200.0, 150.0, 1L);
        assertEquals(50.0, settlement.unknownNonPlayerDamageTotal(), 1e-9);
        assertEquals(0.0, settlement.attributedPlayerDamageTotal(), 1e-9);

        DragonSettlement.TickEndResult residual = settlement.settleTickEnd(100.0, 0.0);
        assertEquals(50.0, residual.residualUnexplainedApplied(), 1e-9);
        assertEquals(50.0, settlement.unexplainedHpDrop(), 1e-9);
        assertEquals(100.0, settlement.grossHpDrop(), 1e-9);
        assertTrue(settlement.identityHolds());
    }

    @Test
    void crystalFeedbackSameTickIsAttributedToDestroyerOnly() {
        DragonSettlement settlement = settlement();
        UUID crystal = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
        assertTrue(settlement.recordCrystalBreak(crystal, A, 5L));
        assertFalse(settlement.recordCrystalBreak(crystal, B, 5L), "duplicate crystal uuid ignored");

        settleDamage(settlement, null, 10.0, 200.0, 190.0, 5L);
        assertEquals(10.0, settlement.playerDamageTotals().get(A), 1e-9);
        assertEquals(0.0, settlement.unknownNonPlayerDamageTotal(), 1e-9);
        assertEquals(1, settlement.playerCrystalCounts().get(A));
        assertEquals(1, settlement.attributedCrystalCount());

        // Next tick without a crystal break: unattributed damage stays UNKNOWN.
        settleDamage(settlement, null, 10.0, 190.0, 180.0, 6L);
        assertEquals(10.0, settlement.unknownNonPlayerDamageTotal(), 1e-9);
        assertEquals(10.0, settlement.playerDamageTotals().get(A), 1e-9);
    }

    @Test
    void dyingFourConditionsSuppressTickEndAndSeparateSettledFromClamped() {
        DragonSettlement settlement = settlement();
        settleDamage(settlement, A, 190.0, 200.0, 10.0, 1L);

        Object lethalRef = new Object();
        settlement.bufferDamage(A, 10.0, 10.0, 1.0, 0.0, 2L, lethalRef, "ENTITY_ATTACK");
        assertTrue(settlement.enterDying(2L, 1.0, lethalRef));
        assertTrue(settlement.dyingPendingConfirm());
        assertTrue(settlement.pendingHitPresent(), "general settlement must not consume the lethal pending hit");
        assertEquals(10.0, settlement.settledAccountingHp(), 1e-9);

        DragonSettlement.TickEndResult suppressed = settlement.settleTickEnd(1.0, 0.0);
        assertTrue(suppressed.suppressedByDying(), "tick-end residual accounting fully suppressed while pending confirm");
        assertEquals(0.0, settlement.totalHealing(), 1e-9);
        assertEquals(10.0, settlement.settledAccountingHp(), 1e-9);
        assertTrue(settlement.pendingHitPresent());

        assertTrue(settlement.confirmDying(true));
        assertFalse(settlement.dyingPendingConfirm());
        assertTrue(settlement.dyingPhaseEntered());
        assertFalse(settlement.pendingHitPresent());
        assertEquals(0.0, settlement.settledAccountingHp(), 1e-9, "accounting hp is 0 after confirmation");
        assertEquals(1.0, settlement.clampedLiveHp(), 1e-9, "clamped live hp stays 1.0, separated");
        assertEquals(200.0, settlement.attributedPlayerDamageTotal(), 1e-9, "final 1.0 attributed exactly once");
        assertEquals(2L, settlement.settledHitSeq());

        DragonSettlement.TickEndResult duringDying = settlement.settleTickEnd(1.0, 0.0);
        assertTrue(duringDying.suppressedByDying(), "still suppressed while dyingPhaseEntered");
        assertEquals(0.0, settlement.totalHealing(), 1e-9);

        settlement.onDeath(202L, 0.0);
        assertEquals(200.0, settlement.attributedPlayerDamageTotal(), 1e-9, "1.0 -> 0.0 must not be double counted");
        assertEquals(0.0, settlement.unexplainedHpDrop(), 1e-9);
        assertEquals(0.0, settlement.finalHp(), 1e-9);
        assertTrue(settlement.identityHolds());
    }

    @Test
    void dyingConditionFailuresDiscardToUnexplained() {
        // ① wrong tick
        assertFailedDyingDiscard(2L, 10.0, 1.0, true);
        // ② raw damage below beforeTotal - eps
        assertFailedDyingDiscard(3L, 5.0, 1.0, true);
        // ③ live hp above 1.0 + eps
        assertFailedDyingDiscard(3L, 10.0, 5.0, true);
        // ④ last damage cause is a different reference (no loosening fallback)
        assertFailedDyingDiscard(3L, 10.0, 1.0, false);
    }

    private static void assertFailedDyingDiscard(long dyingTick, double raw, double liveHp, boolean sameRef) {
        DragonSettlement settlement = settlement();
        settleDamage(settlement, A, 190.0, 200.0, 10.0, 1L);
        Object lethalRef = new Object();
        settlement.bufferDamage(A, raw, 10.0, 1.0, 0.0, 3L, lethalRef, "ENTITY_ATTACK");
        Object lastCause = sameRef ? lethalRef : new Object();
        assertFalse(settlement.enterDying(dyingTick, liveHp, lastCause));
        assertFalse(settlement.dyingPendingConfirm());
        assertFalse(settlement.pendingHitPresent(), "failed DYING entry discards the pending hit");
        assertEquals(9.0, settlement.unexplainedHpDrop(), 1e-9, "drop down to 1.0 is unexplained");
        assertEquals(1.0, settlement.settledAccountingHp(), 1e-9);
        assertEquals(1.0, settlement.clampedLiveHp(), 1e-9);
        assertEquals(190.0, settlement.attributedPlayerDamageTotal(), 1e-9);

        settlement.onDeath(203L, 0.0);
        assertEquals(10.0, settlement.unexplainedHpDrop(), 1e-9, "remaining 1.0 booked at death");
        assertEquals(200.0, settlement.grossHpDrop(), 1e-9);
        assertTrue(settlement.identityHolds());
    }

    @Test
    void sittingDeathRuleSameTickLethalSettlesToZeroOtherwiseUnexplainedRest() {
        DragonSettlement settle = settlement();
        settleDamage(settle, A, 190.0, 200.0, 10.0, 1L);
        damageTo(settle, A, 10.0, 10.0, 0.0, 2L);
        settle.onDeath(2L, 0.0);
        assertFalse(settle.dyingPhaseEntered());
        assertEquals(200.0, settle.attributedPlayerDamageTotal(), 1e-9);
        assertEquals(0.0, settle.unexplainedHpDrop(), 1e-9);
        assertTrue(settle.identityHolds());

        DragonSettlement stale = settlement();
        settleDamage(stale, A, 190.0, 200.0, 10.0, 1L);
        damageTo(stale, A, 10.0, 10.0, 1.0, 2L);
        stale.onDeath(3L, 0.0);
        assertEquals(199.0, stale.attributedPlayerDamageTotal(), 1e-9, "captured after-total settles 9.0 only");
        assertEquals(1.0, stale.unexplainedHpDrop(), 1e-9, "remaining 1.0 is unexplained");
        assertTrue(stale.identityHolds());
    }

    @Test
    void hitSeqIsGaplessAcrossMixedAttributionAndHeal() {
        DragonSettlement settlement = settlement();
        settleDamage(settlement, A, 20.0, 200.0, 180.0, 1L);
        settlement.onRegainHealth(10.0, 190.0, 0.0);
        settleDamage(settlement, null, 30.0, 190.0, 160.0, 2L);
        settlement.addUnexplainedDrop(10.0); // unloaded gap: 160 -> 150
        settleDamage(settlement, B, 50.0, 150.0, 100.0, 3L);
        settlement.settleTickEnd(90.0, 0.0); // residual unexplained 10
        settlement.onDeath(4L, 0.0);

        assertEquals(List.of(1L, 2L, 3L), settlement.hits().stream().map(DragonSettlement.HitRecord::hitSeq).toList());
        assertEquals(20.0, settlement.playerDamageTotals().get(A), 1e-9);
        assertEquals(50.0, settlement.playerDamageTotals().get(B), 1e-9);
        assertEquals(30.0, settlement.unknownNonPlayerDamageTotal(), 1e-9);
        assertEquals(10.0, settlement.totalHealing(), 1e-9);
        // unexplained: tick-end residual 10 + post-gap... plus the final 90.0 settled HP booked at death.
        assertEquals(110.0, settlement.unexplainedHpDrop(), 1e-9);
        assertEquals(210.0, settlement.grossHpDrop(), 1e-9);
        assertTrue(settlement.identityHolds());
        assertEquals(200.0, settlement.initialHp() - settlement.finalHp(), 1e-9);
    }
}
