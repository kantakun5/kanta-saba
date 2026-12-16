package dev.fugu.life.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LifeXpCurveTest {
    @Test
    void jobOrdinalsAndNames() {
        assertEquals(7, LifeJobId.values().length);
        assertEquals(LifeJobId.MINER, LifeJobId.fromOrdinal(0));
        assertEquals(LifeJobId.HARVESTER_CHEF, LifeJobId.fromOrdinal(1));
        assertEquals(LifeJobId.ANGLER, LifeJobId.fromOrdinal(2));
        assertEquals(LifeJobId.BLACKSMITH, LifeJobId.fromOrdinal(3));
        assertEquals(LifeJobId.ALCHEMIST, LifeJobId.fromOrdinal(4));
        assertEquals(LifeJobId.ARCHITECT, LifeJobId.fromOrdinal(5));
        assertEquals(LifeJobId.EXPLORER, LifeJobId.fromOrdinal(6));
        assertEquals("採掘師", LifeJobId.MINER.japaneseName());
        assertEquals("究極", LifeXpCurve.rankTitle(100));
        assertThrows(IllegalArgumentException.class, () -> LifeJobId.fromOrdinal(7));
        assertThrows(IllegalArgumentException.class, () -> LifeJobId.fromOrdinal(-1));
    }

    @Test
    void xpCurveGoldenValues() {
        assertEquals(120L, LifeXpCurve.xpToNextLevel(1));
        assertEquals(155L, LifeXpCurve.xpToNextLevel(2));
        assertEquals(475L, LifeXpCurve.xpToNextLevel(10));
        assertEquals(2_245L, LifeXpCurve.xpToNextLevel(40));
        assertEquals(3_035L, LifeXpCurve.xpToNextLevel(50));
        assertEquals(8_352L, LifeXpCurve.xpToNextLevel(99));
        assertEquals(0L, LifeXpCurve.xpToNextLevel(100));
        assertEquals(2_440L, LifeXpCurve.cumulativeXpToLevel(10));
        assertEquals(340_915L, LifeXpCurve.cumulativeXpToLevel(100));
        assertEquals(340_915L, LifeXpCurve.TOTAL_XP_LV1_TO_LV100);
        assertThrows(IllegalArgumentException.class, () -> LifeXpCurve.xpToNextLevel(0));
        assertThrows(IllegalArgumentException.class, () -> LifeXpCurve.xpToNextLevel(101));
    }

    @Test
    void rankTiers() {
        assertEquals(1, LifeXpCurve.rankTier(1));
        assertEquals(1, LifeXpCurve.rankTier(9));
        assertEquals(2, LifeXpCurve.rankTier(10));
        assertEquals(2, LifeXpCurve.rankTier(19));
        assertEquals(3, LifeXpCurve.rankTier(20));
        assertEquals(5, LifeXpCurve.rankTier(40));
        assertEquals(8, LifeXpCurve.rankTier(79));
        assertEquals(9, LifeXpCurve.rankTier(80));
        assertEquals(9, LifeXpCurve.rankTier(99));
        assertEquals(10, LifeXpCurve.rankTier(100));
    }

    @Test
    void multiLevelCrossingSpecExample() {
        LifeXpCurve.LevelUpResult result = LifeXpCurve.applyGainedXp(1, 100L, 100L, 200L, 7L);
        assertEquals(3, result.level());
        assertEquals(25L, result.xpInLevel());
        assertEquals(300L, result.totalXp());
        assertEquals(7L, result.xpCarryRem());
    }

    @Test
    void reachingLv100DiscardsProgressAndCarry() {
        // Lv99 needs 8,352; 8,352 + 999 crosses to 100 with surplus discarded.
        LifeXpCurve.LevelUpResult reached = LifeXpCurve.applyGainedXp(99, 0L, 332_563L, 9_351L, 123L);
        assertEquals(100, reached.level());
        assertEquals(0L, reached.xpInLevel());
        assertEquals(0L, reached.xpCarryRem());
        assertEquals(332_563L + 9_351L, reached.totalXp());

        LifeXpCurve.LevelUpResult atMax = LifeXpCurve.applyGainedXp(100, 0L, 340_915L, 500L, 0L);
        assertEquals(100, atMax.level());
        assertEquals(0L, atMax.xpInLevel());
        assertEquals(0L, atMax.xpCarryRem());
        assertEquals(341_415L, atMax.totalXp());
    }

    @Test
    void exactLevelBoundary() {
        LifeXpCurve.LevelUpResult result = LifeXpCurve.applyGainedXp(1, 0L, 0L, 120L, 0L);
        assertEquals(2, result.level());
        assertEquals(0L, result.xpInLevel());
        assertTrue(LifeXpCurve.applyGainedXp(1, 119L, 119L, 0L).level() == 1);
    }
}
