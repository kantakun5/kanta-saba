package dev.fugu.servershop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ShopBuybackTest {
    @Test
    void sharpnessFive_paysOneHundredMajor() {
        // Lv5 × 20 ふぐコイン × scale2 = 10_000 minor
        assertEquals(10_000L, ShopBuyback.enchantBonusMinor(5, 20, 2));
    }

    @Test
    void stackedEnchants_sumLevels() {
        // Sharpness 5 + Unbreaking 3 = 8 × 20 = 160.00
        assertEquals(16_000L, ShopBuyback.enchantBonusMinor(8, 20, 2));
    }

    @Test
    void bonusAppliesPerItemInStack() {
        long bonus = ShopBuyback.enchantBonusMinor(1, 20, 2);
        assertEquals(2_000L, bonus);
        assertEquals(4_160L, ShopBuyback.totalSellMinor(80L, 2, bonus));
    }

    @Test
    void noEnchant_isJustOracleSell() {
        assertEquals(0L, ShopBuyback.enchantBonusMinor(0, 20, 2));
        assertEquals(160L, ShopBuyback.totalSellMinor(80L, 2, 0L));
    }

    @Test
    void zeroSellWithoutBonus_isUnsellable() {
        assertEquals(0L, ShopBuyback.totalSellMinor(0L, 1, 0L));
    }

    @Test
    void bonusAlone_canSell() {
        assertEquals(2_000L, ShopBuyback.totalSellMinor(0L, 1, 2_000L));
    }
}
