package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class ExperienceMathTest {
    @Test
    void knownTotalsMatchVanillaCurve() {
        assertEquals(0L, ExperienceMath.totalToReachLevel(0));
        assertEquals(7L, ExperienceMath.totalToReachLevel(1));
        assertEquals(352L, ExperienceMath.totalToReachLevel(16));
        assertEquals(394L, ExperienceMath.totalToReachLevel(17));
        assertEquals(1507L, ExperienceMath.totalToReachLevel(31));
        assertEquals(1628L, ExperienceMath.totalToReachLevel(32));
        assertEquals(30970L, ExperienceMath.totalToReachLevel(100));
        assertEquals(0L, ExperienceMath.totalToReachLevel(-5));
    }

    @Test
    void perLevelStepsAreExactDifferences() {
        assertEquals(7L, ExperienceMath.xpToNextLevel(0));
        assertEquals(42L, ExperienceMath.xpToNextLevel(16));
        assertEquals(47L, ExperienceMath.xpToNextLevel(17));
        assertEquals(121L, ExperienceMath.xpToNextLevel(31));
        assertEquals(742L, ExperienceMath.xpToNextLevel(100));
        for (int level = 0; level <= 5000; level++) {
            assertEquals(
                    ExperienceMath.xpToNextLevel(level),
                    ExperienceMath.totalToReachLevel(level + 1) - ExperienceMath.totalToReachLevel(level),
                    "step mismatch at level " + level);
        }
    }

    @Test
    void levelAndProgressRoundTripWithoutError() {
        long[] totals = {0L, 1L, 6L, 7L, 351L, 352L, 393L, 394L, 1507L, 1628L, 30970L, 1_000_000L, 123_456_789L};
        for (long total : totals) {
            ExperienceMath.LevelProgress decomposed = ExperienceMath.toLevelAndProgress(total);
            assertEquals(total, ExperienceMath.totalToReachLevel(decomposed.level()) + decomposed.remainderXp());
            assertEquals(
                    total,
                    ExperienceMath.fromLevelAndProgress(decomposed.level(), decomposed.progress()),
                    "round trip failed for total " + total);
            assertEquals(decomposed.level(), ExperienceMath.levelOf(total));
        }
    }

    @Test
    void fromLevelAndProgressUsesVanillaRounding() {
        assertEquals(352L, ExperienceMath.fromLevelAndProgress(16, 0.0));
        assertEquals(352L + 21L, ExperienceMath.fromLevelAndProgress(16, 0.5f));
        assertEquals(393L, ExperienceMath.fromLevelAndProgress(16, 41.0 / 42.0));
        // Progress clamps to [0,1]; negative levels clamp to 0.
        assertEquals(0L, ExperienceMath.fromLevelAndProgress(-3, -1.0));
        assertEquals(42L, ExperienceMath.fromLevelAndProgress(16, 1.0) - 352L);
    }

    @Test
    void afterSpendNeverNegative() {
        assertEquals(0L, ExperienceMath.afterSpend(100L, 250L));
        assertEquals(80L, ExperienceMath.afterSpend(100L, 20L));
        assertEquals(100L, ExperienceMath.afterSpend(100L, 0L));
        assertTrue(ExperienceMath.toLevelAndProgress(-10L).progress() == 0.0);
    }
}
