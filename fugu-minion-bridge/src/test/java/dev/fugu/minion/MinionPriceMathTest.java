package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MinionPriceMathTest {
    private static final MinionPriceMath.ShopRates RATES = MinionPriceMath.rates(2, 12_000, 8_000, 100L, 45, 2000);

    @Test
    void oracleMajor_matchesShopSpread() {
        assertEquals(8_000L, MinionPriceMath.unitSellMinor(RATES, 100.0d, new int[0]));
    }

    @Test
    void missingOracle_isNotSold() {
        assertEquals(0L, MinionPriceMath.unitSellMinor(RATES, null, new int[0]));
        assertEquals(0L, MinionPriceMath.unitSellMinor(RATES, null, new int[] {5}));
    }

    @Test
    void enchantBonus_matchesShopSqrtFormula() {
        assertEquals(12_500L, MinionPriceMath.unitSellMinor(RATES, 100.0d, new int[] {1}));
        assertEquals(4_500L, MinionPriceMath.enchantBonusMinor(new int[] {1}, 45, 2000, 2));
        assertEquals(200_000L, MinionPriceMath.enchantBonusMinor(new int[] {2500}, 45, 2000, 2));
    }

    @Test
    void badScale_refusesRates() {
        assertNull(MinionPriceMath.rates(10, 12_000, 8_000, 100L, 45, 2000));
    }

    @Test
    void capAndFormat_areMajorCoins() {
        assertEquals(500_000L, MinionPriceMath.capMinor(5_000L, 2));
        assertEquals("5000.00", MinionPriceMath.formatMinor(500_000L, 2));
        assertEquals("0.80", MinionPriceMath.formatMinor(80L, 2));
        assertEquals(0L, MinionPriceMath.capMinor(0L, 2));
        assertEquals(Long.MAX_VALUE, MinionPriceMath.roomMinor(0L, 2, 100L, 0L));
        assertEquals(0L, MinionPriceMath.roomMinor(5_000L, 2, 500_000L, 0L));
    }

    @Test
    void roomMinor_preventsUnderflowWhenUsedExceedsCapAndReservedIsMax() {
        assertEquals(0L, MinionPriceMath.roomMinor(5_000L, 2, 500_001L, Long.MAX_VALUE));
        assertEquals(0L, MinionPriceMath.roomMinor(5_000L, 2, 100L, Long.MAX_VALUE));
        assertEquals(0L, MinionPriceMath.roomMinor(5_000L, 2, Long.MAX_VALUE, Long.MAX_VALUE));
        assertEquals(250_000L, MinionPriceMath.roomMinor(5_000L, 2, 100_000L, 150_000L));
    }

    @Test
    void defaultSpread_noRoundTripProfit() {
        long buy = MinionSellSpread.buyMinor(10_000L, 12_000);
        long sell = MinionSellSpread.sellMinor(10_000L, 8_000, buy);
        assertEquals(12_000L, buy);
        assertEquals(8_000L, sell);
        assertTrue(buy > sell);
    }

    @Test
    void tinyOracle_stillHasSpread() {
        long buy = MinionSellSpread.buyMinor(1L, 12_000);
        long sell = MinionSellSpread.sellMinor(1L, 8_000, buy);
        assertEquals(2L, buy);
        assertEquals(1L, sell);
        assertEquals(0L, MinionSellSpread.sellMinor(1L, 8_000, 1L));
    }
}
