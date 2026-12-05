package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TraderPotionRulesTest {
    @Test
    void hiddenWhenDisabledOrServiceMissingOrEmpty() {
        assertFalse(TraderPotionRules.showPotions(false, true, 13));
        assertFalse(TraderPotionRules.showPotions(true, false, 13));
        assertFalse(TraderPotionRules.showPotions(true, true, 0));
        assertTrue(TraderPotionRules.showPotions(true, true, 13));
    }

    @Test
    void buyOnlyHasNoSellPriceAndRefusesFuguPotions() {
        assertFalse(TraderPotionRules.allowsSell());
        assertEquals(0L, TraderPotionRules.sellMinor());
        assertTrue(TraderPotionRules.refusesSell(true));
        assertFalse(TraderPotionRules.refusesSell(false));
    }

    @Test
    void coinsConvertWithScaleAndApplyDiscount() {
        assertEquals(60_000L, TraderPotionRules.baseBuyMinor(600L, 2));
        assertEquals(60_000L, TraderPotionRules.discountedBuyMinor(600L, 2, 0));
        assertEquals(55_200L, TraderPotionRules.discountedBuyMinor(600L, 2, 800));
        assertEquals(0L, TraderPotionRules.baseBuyMinor(0L, 2));
        assertEquals(0L, TraderPotionRules.discountedBuyMinor(-5L, 2, 0));
        assertTrue(TraderPotionRules.priceMatches(60_000L, 60_000L));
        assertFalse(TraderPotionRules.priceMatches(60_000L, 55_200L));
        assertEquals("FUGU_POTION:low_gravity", TraderPotionRules.itemKey("LOW_GRAVITY"));
    }
}
