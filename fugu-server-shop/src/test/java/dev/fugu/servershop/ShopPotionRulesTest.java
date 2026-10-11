package dev.fugu.servershop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ShopPotionRulesTest {
    @Test
    void categoryHiddenWhenServiceMissing() {
        assertFalse(ShopPotionRules.showCategory(false, 13));
        assertFalse(ShopPotionRules.showCategory(false, 1));
        assertFalse(ShopPotionRules.showCategory(false, 0));
    }

    @Test
    void categoryHiddenWhenNothingIsForSale() {
        assertFalse(ShopPotionRules.showCategory(true, 0));
    }

    @Test
    void categoryShownWhenServiceHasKinds() {
        assertTrue(ShopPotionRules.showCategory(true, 13));
        assertTrue(ShopPotionRules.showCategory(true, 1));
        assertEquals("potions", ShopPotionRules.CATEGORY_ID);
    }

    @Test
    void buyOnlyHasNoSellPrice() {
        assertFalse(ShopPotionRules.allowsSell());
        assertEquals(0L, ShopPotionRules.sellMinor());
        long buy = ShopPotionRules.buyMinor(300L, 2);
        assertEquals(30_000L, buy);
        assertTrue(ShopPotionRules.sellMinor() < buy);
    }

    @Test
    void refusesSellOnlyForFuguPotions() {
        assertTrue(ShopPotionRules.refusesSell(true));
        assertFalse(ShopPotionRules.refusesSell(false));
    }

    @Test
    void coinsConvertWithShopScale() {
        assertEquals(30_000L, ShopPotionRules.buyMinor(300L, 2));
        assertEquals(25_000L, ShopPotionRules.buyMinor(250L, 2));
        assertEquals(5_000L, ShopPotionRules.buyMinor(50L, 2));
        assertEquals(300L, ShopPotionRules.buyMinor(300L, 0));
        assertEquals(0L, ShopPotionRules.buyMinor(0L, 2));
        assertEquals(0L, ShopPotionRules.buyMinor(-1L, 2));
        assertTrue(ShopPotionRules.priceMatches(30_000L, 30_000L));
        assertFalse(ShopPotionRules.priceMatches(30_000L, 25_000L));
        assertFalse(ShopPotionRules.priceMatches(0L, 0L));
    }
}
