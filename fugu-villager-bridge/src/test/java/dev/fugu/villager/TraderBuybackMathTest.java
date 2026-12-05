package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TraderBuybackMathTest {
    @Test
    void levelOne_isTheBase() {
        assertEquals(4_500L, TraderBuybackMath.enchantBonusMinor(new int[] {1}, 45, 2000, 2));
    }

    @Test
    void eachEnchant_usesSqrt_thenCaps() {
        assertEquals(10_100L, TraderBuybackMath.enchantBonusMinor(new int[] {5}, 45, 2000, 2));
        assertEquals(17_900L, TraderBuybackMath.enchantBonusMinor(new int[] {5, 3}, 45, 2000, 2));
        assertEquals(
                200_000L,
                TraderBuybackMath.enchantBonusMinor(new int[] {2500, 2500}, 45, 2000, 2));
    }

    @Test
    void bonusAppliesPerItemInStack() {
        long bonus = TraderBuybackMath.enchantBonusMinor(new int[] {1}, 45, 2000, 2);
        assertEquals(4_500L, bonus);
        assertEquals(9_160L, TraderBuybackMath.totalSellMinor(80L, 2, bonus));
    }

    @Test
    void noEnchant_isJustOracleSell() {
        assertEquals(0L, TraderBuybackMath.enchantBonusMinor(new int[0], 45, 2000, 2));
        assertEquals(160L, TraderBuybackMath.totalSellMinor(80L, 2, 0L));
    }

    @Test
    void zeroSellWithoutBonus_isUnsellable() {
        assertEquals(0L, TraderBuybackMath.totalSellMinor(0L, 1, 0L));
    }

    @Test
    void emptyBackpackSellIsEightyPercentAndStrictlyLessThanBuy() {
        long commonBuy = 2_500_000L;
        long commonSell = TraderBuybackMath.listedSellMinor(commonBuy, 8_000);
        assertEquals(2_000_000L, commonSell);
        assertTrue(commonSell < commonBuy);

        long legendBuy = 250_000_000L;
        long legendSell = TraderBuybackMath.listedSellMinor(legendBuy, 8_000);
        assertEquals(200_000_000L, legendSell);
        assertTrue(legendSell < legendBuy);
    }
}
