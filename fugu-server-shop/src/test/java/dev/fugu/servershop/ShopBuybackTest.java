package dev.fugu.servershop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ShopBuybackTest {
    @Test
    void levelOne_isTheBase() {
        assertEquals(4_500L, ShopBuyback.enchantBonusMinor(new int[] {1}, 45, 2000, 2));
    }

    @Test
    void eachEnchant_usesSqrt_thenCaps() {
        // round(45 * sqrt(5)) = 101, round(45 * sqrt(3)) = 78
        assertEquals(10_100L, ShopBuyback.enchantBonusMinor(new int[] {5}, 45, 2000, 2));
        assertEquals(17_900L, ShopBuyback.enchantBonusMinor(new int[] {5, 3}, 45, 2000, 2));
        assertEquals(200_000L, ShopBuyback.enchantBonusMinor(new int[] {2500, 2500}, 45, 2000, 2));
    }

    @Test
    void bonusAppliesPerItemInStack() {
        long bonus = ShopBuyback.enchantBonusMinor(new int[] {1}, 45, 2000, 2);
        assertEquals(4_500L, bonus);
        assertEquals(9_160L, ShopBuyback.totalSellMinor(80L, 2, bonus));
    }

    @Test
    void noEnchant_isJustOracleSell() {
        assertEquals(0L, ShopBuyback.enchantBonusMinor(new int[0], 45, 2000, 2));
        assertEquals(160L, ShopBuyback.totalSellMinor(80L, 2, 0L));
    }

    @Test
    void zeroSellWithoutBonus_isUnsellable() {
        assertEquals(0L, ShopBuyback.totalSellMinor(0L, 1, 0L));
    }

    @Test
    void bonusAlone_canSell() {
        assertEquals(4_500L, ShopBuyback.totalSellMinor(0L, 1, 4_500L));
    }
}
