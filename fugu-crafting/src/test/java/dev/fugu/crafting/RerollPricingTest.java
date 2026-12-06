package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RerollPricingTest {
    @Test
    void fullModeScalesByStepAndCapsSafelyOnLargeCounts() {
        RerollConfig config = RerollConfig.defaults();

        assertEquals(500L, RerollPricing.costCoins(RerollMode.FULL, Rarity.COMMON, -5, config));
        assertEquals(500L, RerollPricing.costCoins(RerollMode.FULL, Rarity.COMMON, 0, config));
        assertEquals(750L, RerollPricing.costCoins(RerollMode.FULL, Rarity.COMMON, 1, config));
        assertEquals(1125L, RerollPricing.costCoins(RerollMode.FULL, Rarity.COMMON, 2, config));
        assertEquals(1688L, RerollPricing.costCoins(RerollMode.FULL, Rarity.COMMON, 3, config));
        assertEquals(3797L, RerollPricing.costCoins(RerollMode.FULL, Rarity.COMMON, 5, config));
        assertEquals(5000L, RerollPricing.costCoins(RerollMode.FULL, Rarity.COMMON, 20, config));
        assertEquals(5000L, RerollPricing.costCoins(RerollMode.FULL, Rarity.COMMON, 1000, config));
        assertEquals(5000L, RerollPricing.costCoins(RerollMode.FULL, Rarity.LEGENDARY, 1000, config));
    }

    @Test
    void keepRarityModeScalesAndCapsForAllFiveRarities() {
        RerollConfig config = RerollConfig.defaults();

        // COMMON: base 500, cap 2500
        assertEquals(500L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.COMMON, 0, config));
        assertEquals(750L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.COMMON, 1, config));
        assertEquals(1125L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.COMMON, 2, config));
        assertEquals(1688L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.COMMON, 3, config));
        assertEquals(2500L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.COMMON, 5, config));
        assertEquals(2500L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.COMMON, 20, config));
        assertEquals(2500L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.COMMON, 1000, config));

        // UNCOMMON: base 800, cap 4000
        assertEquals(800L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.UNCOMMON, 0, config));
        assertEquals(1200L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.UNCOMMON, 1, config));
        assertEquals(1800L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.UNCOMMON, 2, config));
        assertEquals(2700L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.UNCOMMON, 3, config));
        assertEquals(4000L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.UNCOMMON, 5, config));
        assertEquals(4000L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.UNCOMMON, 20, config));
        assertEquals(4000L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.UNCOMMON, 1000, config));

        // RARE: base 1500, cap 7500
        assertEquals(1500L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.RARE, 0, config));
        assertEquals(2250L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.RARE, 1, config));
        assertEquals(3375L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.RARE, 2, config));
        assertEquals(5063L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.RARE, 3, config));
        assertEquals(7500L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.RARE, 5, config));
        assertEquals(7500L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.RARE, 20, config));
        assertEquals(7500L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.RARE, 1000, config));

        // EPIC: base 3000, cap 15000
        assertEquals(3000L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.EPIC, 0, config));
        assertEquals(4500L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.EPIC, 1, config));
        assertEquals(6750L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.EPIC, 2, config));
        assertEquals(10125L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.EPIC, 3, config));
        assertEquals(15000L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.EPIC, 5, config));
        assertEquals(15000L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.EPIC, 20, config));
        assertEquals(15000L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.EPIC, 1000, config));

        // LEGENDARY: base 6000, cap 30000
        assertEquals(6000L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.LEGENDARY, 0, config));
        assertEquals(9000L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.LEGENDARY, 1, config));
        assertEquals(13500L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.LEGENDARY, 2, config));
        assertEquals(20250L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.LEGENDARY, 3, config));
        assertEquals(30000L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.LEGENDARY, 5, config));
        assertEquals(30000L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.LEGENDARY, 20, config));
        assertEquals(30000L, RerollPricing.costCoins(RerollMode.KEEP_RARITY, Rarity.LEGENDARY, 1000, config));
    }

    @Test
    void minorConversionHandlesScaleAndOverflowSaturation() {
        RerollConfig scale2 = RerollConfig.defaults();
        assertEquals(50_000L, RerollPricing.costMinor(RerollMode.FULL, Rarity.COMMON, 0, scale2));
        assertEquals(600_000L, RerollPricing.costMinor(RerollMode.KEEP_RARITY, Rarity.LEGENDARY, 0, scale2));
        assertEquals(3_000_000L, RerollPricing.costMinor(RerollMode.KEEP_RARITY, Rarity.LEGENDARY, 10, scale2));

        RerollConfig scale0 = RerollConfig.of(true, "fugu_coin", 0, 500L, 5000L, 1.5, 5.0, Map.of(), 10);
        assertEquals(500L, RerollPricing.costMinor(RerollMode.FULL, Rarity.COMMON, 0, scale0));

        RerollConfig huge = RerollConfig.of(true, "fugu_coin", 2, Long.MAX_VALUE / 10L, Long.MAX_VALUE, 1.5, 5.0, Map.of(), 10);
        assertEquals(Long.MAX_VALUE, RerollPricing.costMinor(RerollMode.FULL, Rarity.COMMON, 0, huge));
    }

    @Test
    void formattingAndHighRarityConfirmationMatchSpec() {
        assertEquals("0 コイン", RerollPricing.formatCoins(0L));
        assertEquals("500 コイン", RerollPricing.formatCoins(500L));
        assertEquals("1,500 コイン", RerollPricing.formatCoins(1500L));

        assertEquals("0 コイン", RerollPricing.formatMinor(0L, 2));
        assertEquals("500 コイン", RerollPricing.formatMinor(50_000L, 2));
        assertEquals("1,500 コイン", RerollPricing.formatMinor(150_000L, 2));
        assertEquals("0.5 コイン", RerollPricing.formatMinor(50L, 2));
        assertEquals("1,500.5 コイン", RerollPricing.formatMinor(150_050L, 2));
        assertEquals("1,500.25 コイン", RerollPricing.formatMinor(150_025L, 2));
        assertEquals("500 コイン", RerollPricing.formatMinor(500L, 0));

        assertFalse(RerollPricing.requiresHighRarityConfirm(RerollMode.FULL, Rarity.COMMON));
        assertFalse(RerollPricing.requiresHighRarityConfirm(RerollMode.FULL, Rarity.UNCOMMON));
        assertFalse(RerollPricing.requiresHighRarityConfirm(RerollMode.FULL, Rarity.RARE));
        assertTrue(RerollPricing.requiresHighRarityConfirm(RerollMode.FULL, Rarity.EPIC));
        assertTrue(RerollPricing.requiresHighRarityConfirm(RerollMode.FULL, Rarity.LEGENDARY));
        for (Rarity rarity : Rarity.values()) {
            assertFalse(RerollPricing.requiresHighRarityConfirm(RerollMode.KEEP_RARITY, rarity));
        }
    }

    @Test
    void invalidRerollConfigValuesFallBackAndClamp() {
        Map<Rarity, Long> partialInvalid = new EnumMap<>(Rarity.class);
        partialInvalid.put(Rarity.COMMON, 0L);
        partialInvalid.put(Rarity.UNCOMMON, -100L);
        partialInvalid.put(Rarity.RARE, 2000L);

        RerollConfig config =
                RerollConfig.of(
                        false,
                        "   ",
                        99,
                        0L,
                        -10L,
                        0.5,
                        Double.NaN,
                        partialInvalid,
                        120);

        assertFalse(config.enabled());
        assertEquals("fugu_coin", config.currencyId());
        assertEquals(4, config.currencyScale());
        assertEquals(500L, config.fullBaseCoins());
        assertEquals(5000L, config.fullMaxCoins());
        assertEquals(1.5, config.stepMultiplier());
        assertEquals(5.0, config.keepRarityMaxMultiplier());
        assertEquals(500L, config.keepRarityBaseCoins(Rarity.COMMON));
        assertEquals(800L, config.keepRarityBaseCoins(Rarity.UNCOMMON));
        assertEquals(2000L, config.keepRarityBaseCoins(Rarity.RARE));
        assertEquals(3000L, config.keepRarityBaseCoins(Rarity.EPIC));
        assertEquals(6000L, config.keepRarityBaseCoins(Rarity.LEGENDARY));
        assertEquals(60, config.confirmHighRaritySeconds());

        RerollConfig lowClamped =
                RerollConfig.of(true, "  custom_coin  ", -3, 2000L, 1000L, Double.POSITIVE_INFINITY, 0.9, null, 0);
        assertEquals("custom_coin", lowClamped.currencyId());
        assertEquals(0, lowClamped.currencyScale());
        assertEquals(2000L, lowClamped.fullBaseCoins());
        assertEquals(2000L, lowClamped.fullMaxCoins());
        assertEquals(1.5, lowClamped.stepMultiplier());
        assertEquals(5.0, lowClamped.keepRarityMaxMultiplier());
        assertEquals(1, lowClamped.confirmHighRaritySeconds());
    }
}
