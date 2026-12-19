package dev.fugu.life.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LifeMasteryCatalogTest {
    @Test
    void constants() {
        assertEquals(10, LifeMasteryCatalog.MAX_RANK);
        assertEquals(25_000L, LifeMasteryCatalog.XP_PER_RANK);
        assertEquals(250_000L, LifeMasteryCatalog.MAX_XP);
        assertEquals(5_000L, LifeMasteryCatalog.WEEKLY_TRIAL_REWARD_XP);
        assertEquals(2_000, LifeMasteryCatalog.WEEKLY_TRIAL_XP_GOAL);
        assertEquals(2, LifeMasteryCatalog.MAX_WEEKLY_TRIALS);
        assertEquals(5, LifeMasteryCatalog.COLLECTION_SLOTS);
        assertEquals(7, LifeMasteryCatalog.COLLECTION_JOBS);
        assertEquals(35, LifeMasteryCatalog.COLLECTION_TOTAL_SLOTS);
        assertEquals(1_000_000, LifeMasteryCatalog.MAX_PROOF_COUNT);
    }

    @Test
    void rankForXpBoundaries() {
        assertEquals(0, LifeMasteryCatalog.rankForXp(0L));
        assertEquals(0, LifeMasteryCatalog.rankForXp(1L));
        assertEquals(0, LifeMasteryCatalog.rankForXp(24_999L));
        assertEquals(1, LifeMasteryCatalog.rankForXp(25_000L));
        assertEquals(1, LifeMasteryCatalog.rankForXp(49_999L));
        assertEquals(2, LifeMasteryCatalog.rankForXp(50_000L));
        assertEquals(5, LifeMasteryCatalog.rankForXp(125_000L));
        assertEquals(9, LifeMasteryCatalog.rankForXp(249_999L));
        assertEquals(10, LifeMasteryCatalog.rankForXp(250_000L));
        assertEquals(10, LifeMasteryCatalog.rankForXp(250_001L));
        assertEquals(10, LifeMasteryCatalog.rankForXp(Long.MAX_VALUE));
        assertEquals(0, LifeMasteryCatalog.rankForXp(-1L));
        assertEquals(0, LifeMasteryCatalog.rankForXp(Long.MIN_VALUE));
    }

    @Test
    void xpIntoRank() {
        assertEquals(0L, LifeMasteryCatalog.xpIntoRank(0L));
        assertEquals(0L, LifeMasteryCatalog.xpIntoRank(25_000L));
        assertEquals(12_345L, LifeMasteryCatalog.xpIntoRank(37_345L));
        assertEquals(24_999L, LifeMasteryCatalog.xpIntoRank(249_999L));
        assertEquals(250_000L, LifeMasteryCatalog.xpIntoRank(250_000L));
        assertEquals(250_000L, LifeMasteryCatalog.xpIntoRank(999_999L));
        assertEquals(0L, LifeMasteryCatalog.xpIntoRank(-5L));
    }

    @Test
    void xpForRankStartAndToNext() {
        assertEquals(0L, LifeMasteryCatalog.xpForRankStart(0));
        assertEquals(25_000L, LifeMasteryCatalog.xpForRankStart(1));
        assertEquals(125_000L, LifeMasteryCatalog.xpForRankStart(5));
        assertEquals(250_000L, LifeMasteryCatalog.xpForRankStart(10));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryCatalog.xpForRankStart(-1));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryCatalog.xpForRankStart(11));
        assertEquals(25_000L, LifeMasteryCatalog.xpToNextRankTotal(0L));
        assertEquals(25_000L, LifeMasteryCatalog.xpToNextRankTotal(249_999L));
        assertEquals(0L, LifeMasteryCatalog.xpToNextRankTotal(250_000L));
        assertEquals(0L, LifeMasteryCatalog.xpToNextRankTotal(999_999L));
    }

    @Test
    void cooldownReduction() {
        assertEquals(0, LifeMasteryCatalog.cooldownReductionBps(0));
        assertEquals(100, LifeMasteryCatalog.cooldownReductionBps(1));
        assertEquals(1_000, LifeMasteryCatalog.cooldownReductionBps(10));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryCatalog.cooldownReductionBps(-1));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryCatalog.cooldownReductionBps(11));

        assertEquals(10_000L, LifeMasteryCatalog.effectiveCooldownMs(10_000L, 0));
        assertEquals(9_000L, LifeMasteryCatalog.effectiveCooldownMs(10_000L, 10));
        assertEquals(9_500L, LifeMasteryCatalog.effectiveCooldownMs(10_000L, 5));
        assertEquals(0L, LifeMasteryCatalog.effectiveCooldownMs(0L, 10));
        // floor: 999 * 10 * 100 / 10000 = 99 -> 900
        assertEquals(900L, LifeMasteryCatalog.effectiveCooldownMs(999L, 10));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryCatalog.effectiveCooldownMs(-1L, 0));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryCatalog.effectiveCooldownMs(100L, -1));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryCatalog.effectiveCooldownMs(100L, 11));
    }

    @Test
    void collectionKinds() {
        assertEquals("BOSS_POTION", LifeMasteryCatalog.collectionEntryKind(0));
        assertEquals("BOSS_DISH", LifeMasteryCatalog.collectionEntryKind(1));
        assertEquals("BOSS_TOOL", LifeMasteryCatalog.collectionEntryKind(2));
        assertEquals("MASTERY_ITEM", LifeMasteryCatalog.collectionEntryKind(3));
        assertEquals("WEEKLY_DELIVERY", LifeMasteryCatalog.collectionEntryKind(4));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryCatalog.collectionEntryKind(-1));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryCatalog.collectionEntryKind(5));
    }

    @Test
    void slotMaskValidityAndCount() {
        assertTrue(LifeMasteryCatalog.isValidCollectionSlotMask(0));
        assertTrue(LifeMasteryCatalog.isValidCollectionSlotMask(31));
        assertFalse(LifeMasteryCatalog.isValidCollectionSlotMask(32));
        assertFalse(LifeMasteryCatalog.isValidCollectionSlotMask(-1));
        assertFalse(LifeMasteryCatalog.isValidCollectionSlotMask(255));

        assertEquals(0, LifeMasteryCatalog.unlockedSlotCount(0));
        assertEquals(1, LifeMasteryCatalog.unlockedSlotCount(0b00001));
        assertEquals(3, LifeMasteryCatalog.unlockedSlotCount(0b00111));
        assertEquals(5, LifeMasteryCatalog.unlockedSlotCount(31));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryCatalog.unlockedSlotCount(32));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryCatalog.unlockedSlotCount(-1));
    }

    @Test
    void decorationMask() {
        assertEquals(0, LifeMasteryCatalog.decorationMaskForSlotMask(0));
        assertEquals(0, LifeMasteryCatalog.decorationMaskForSlotMask(0b00011)); // 2 slots
        assertEquals(0x01, LifeMasteryCatalog.decorationMaskForSlotMask(0b00111)); // 3 slots: title
        assertEquals(0x03, LifeMasteryCatalog.decorationMaskForSlotMask(0b01111)); // 4 slots: title+badge
        assertEquals(0x07, LifeMasteryCatalog.decorationMaskForSlotMask(31)); // 5 slots: +particles
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryCatalog.decorationMaskForSlotMask(32));
    }

    @Test
    void milestoneUnlocked() {
        assertFalse(LifeMasteryCatalog.milestoneUnlocked(0, 1));
        assertTrue(LifeMasteryCatalog.milestoneUnlocked(1, 1));
        assertFalse(LifeMasteryCatalog.milestoneUnlocked(1, 2));
        assertTrue(LifeMasteryCatalog.milestoneUnlocked(2, 2));
        assertFalse(LifeMasteryCatalog.milestoneUnlocked(4, 5));
        assertTrue(LifeMasteryCatalog.milestoneUnlocked(5, 5));
        assertFalse(LifeMasteryCatalog.milestoneUnlocked(7, 8));
        assertTrue(LifeMasteryCatalog.milestoneUnlocked(8, 8));
        assertFalse(LifeMasteryCatalog.milestoneUnlocked(9, 10));
        assertTrue(LifeMasteryCatalog.milestoneUnlocked(10, 10));
        // Non-milestone M values never unlock.
        assertFalse(LifeMasteryCatalog.milestoneUnlocked(10, 0));
        assertFalse(LifeMasteryCatalog.milestoneUnlocked(10, 3));
        assertFalse(LifeMasteryCatalog.milestoneUnlocked(10, 9));
        assertFalse(LifeMasteryCatalog.milestoneUnlocked(10, 11));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryCatalog.milestoneUnlocked(-1, 1));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryCatalog.milestoneUnlocked(11, 1));
    }
}
