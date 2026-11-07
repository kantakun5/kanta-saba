package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class HunterTiersTest {
    @Test
    void markBonusUsesTierOneAndThree() {
        assertEquals(15.0, HunterTiers.markBonusPercent(0));
        assertEquals(20.0, HunterTiers.markBonusPercent(1));
        assertEquals(20.0, HunterTiers.markBonusPercent(2));
        assertEquals(25.0, HunterTiers.markBonusPercent(3));
    }

    @Test
    void ultRangeAndKillRefund() {
        assertEquals(20.0, HunterTiers.ultRange(20.0, 1));
        assertEquals(25.0, HunterTiers.ultRange(20.0, 2));
        assertEquals(0L, HunterTiers.ultCooldownReductionMillis(2, 3));
        assertEquals(10_000L, HunterTiers.ultCooldownReductionMillis(3, 1));
        assertEquals(30_000L, HunterTiers.ultCooldownReductionMillis(3, 5));
        assertEquals(0L, HunterTiers.ultCooldownReductionMillis(3, 0));
    }

    @Test
    void rainTiers() {
        assertEquals(3.0, HunterTiers.rainRadius(3.0, 0));
        assertEquals(4.0, HunterTiers.rainRadius(3.0, 1));
        assertEquals(4_000L, HunterTiers.rainDurationMillis(4_000L, 1));
        assertEquals(6_000L, HunterTiers.rainDurationMillis(4_000L, 2));
        assertFalse(HunterTiers.rainSlows(2));
        assertTrue(HunterTiers.rainSlows(3));
    }

    @Test
    void backstepTiers() {
        assertEquals(1, HunterTiers.backstepCharges(2));
        assertEquals(2, HunterTiers.backstepCharges(3));
        assertEquals(2, HunterTiers.evolvedBackstepCharges(1));
        assertEquals(3, HunterTiers.evolvedBackstepCharges(3));
        assertEquals(20.0, HunterTiers.backstepBonusPercent(0));
        assertEquals(30.0, HunterTiers.backstepBonusPercent(1));
        assertEquals(0L, HunterTiers.backstepCooldownReductionMillis(1));
        assertEquals(2_000L, HunterTiers.backstepCooldownReductionMillis(2));
    }

    @Test
    void netAndBlastTiers() {
        assertEquals(6.0, HunterTiers.netRange(0));
        assertEquals(7.0, HunterTiers.netRange(1));
        assertEquals(20, HunterTiers.netRootTicks(1));
        assertEquals(40, HunterTiers.netRootTicks(2));
        assertEquals(3.0, HunterTiers.blastRadius(0));
        assertEquals(4.0, HunterTiers.blastRadius(1));
        assertFalse(HunterTiers.blastBurns(1));
        assertTrue(HunterTiers.blastBurns(2));
        assertFalse(HunterTiers.blastDouble(2));
        assertTrue(HunterTiers.blastDouble(3));
    }
}
