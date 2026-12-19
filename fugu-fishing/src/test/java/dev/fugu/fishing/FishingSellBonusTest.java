package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class FishingSellBonusTest {

    @Test
    void levelBoundariesClampToRange() {
        assertEquals(500, FishingSellBonus.MIN_BONUS_BPS);
        assertEquals(2000, FishingSellBonus.MAX_BONUS_BPS);
        assertEquals(500, FishingSellBonus.sellBonusBps(-100));
        assertEquals(500, FishingSellBonus.sellBonusBps(0));
        assertEquals(500, FishingSellBonus.sellBonusBps(1));
        assertEquals(2000, FishingSellBonus.sellBonusBps(100));
        assertEquals(2000, FishingSellBonus.sellBonusBps(101));
        assertEquals(2000, FishingSellBonus.sellBonusBps(10_000));
    }

    @Test
    void knownLevelValues() {
        assertEquals(500, FishingSellBonus.sellBonusBps(1));
        // 500 + (1500 * 49) / 99 = 500 + 742 = 1242 (integer truncation)
        assertEquals(1242, FishingSellBonus.sellBonusBps(50));
        assertEquals(2000, FishingSellBonus.sellBonusBps(100));
    }

    @Test
    void bonusCoinsTruncatesAndGuardsNonPositive() {
        assertEquals(50L, FishingSellBonus.bonusCoins(1000L, 500));
        assertEquals(36L, FishingSellBonus.bonusCoins(720L, 500));
        assertEquals(144L, FishingSellBonus.bonusCoins(720L, 2000));
        // floor(99 * 500 / 10000) = floor(4.95) = 4
        assertEquals(4L, FishingSellBonus.bonusCoins(99L, 500));
        assertEquals(0L, FishingSellBonus.bonusCoins(0L, 500));
        assertEquals(0L, FishingSellBonus.bonusCoins(-100L, 500));
        assertEquals(0L, FishingSellBonus.bonusCoins(1000L, 0));
        assertEquals(0L, FishingSellBonus.bonusCoins(1000L, -500));
    }

    @Test
    void bonusCoinsOverflowIsExplicit() {
        assertThrows(
                ArithmeticException.class,
                () -> FishingSellBonus.bonusCoins(Long.MAX_VALUE, 2000));
    }

    @Test
    void unitSellCoinsAppliesOnlyToSelfCaught() {
        assertEquals(1050L, FishingSellBonus.unitSellCoins(1000L, true, 500));
        assertEquals(1000L, FishingSellBonus.unitSellCoins(1000L, false, 500));
        assertEquals(1200L, FishingSellBonus.unitSellCoins(1000L, true, 2000));
        assertEquals(1000L, FishingSellBonus.unitSellCoins(1000L, true, 0));
        assertEquals(0L, FishingSellBonus.unitSellCoins(-5L, true, 500));
        assertEquals(0L, FishingSellBonus.unitSellCoins(-5L, false, 2000));
        // floor(99 * 500 / 10000) = 4
        assertEquals(103L, FishingSellBonus.unitSellCoins(99L, true, 500));
    }
}
