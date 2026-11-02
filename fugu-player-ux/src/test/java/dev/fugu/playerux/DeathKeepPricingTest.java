package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class DeathKeepPricingTest {
    @Test
    void keepFeeIsEightyPercentWithFallbackUnit() {
        DeathKeepPricing pricing = new DeathKeepPricing(2, 100L, 0.8d);
        assertEquals(160L, pricing.keepFee(200L));
        assertEquals(80, pricing.keepRatePercent());
        assertEquals("80", pricing.keepRatePercentLabel());
        assertEquals("1.60", pricing.formatMinor(160L));
    }

    @Test
    void keepFeeHonoursFractionalRateAndCurrencyScale() {
        DeathKeepPricing pricing = new DeathKeepPricing(3, 100L, 0.855d);
        assertEquals(171L, pricing.keepFee(200L));
        assertEquals("85.5", pricing.keepRatePercentLabel());
        assertEquals("0.171", pricing.formatMinor(171L));
    }

    @Test
    void deathCoordLineFormat() {
        String line = DeathCoordMessages.formatLine("Overworld", 10.5, 64.0, -20.25);
        assertEquals("Overworld 10.5 64.0 -20.3", line);
    }

    @Test
    void relativeAgoFormats() {
        assertEquals("たった今", DeathCoordMessages.relativeAgo(500));
        assertEquals("3分前", DeathCoordMessages.relativeAgo(3L * 60_000L));
        assertEquals("2時間前", DeathCoordMessages.relativeAgo(2L * 3_600_000L));
    }

    @Test
    void decodeItemsPrefersBytesKeyPresence() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("items-bytes", java.util.List.of(""));
        java.util.List<org.bukkit.inventory.ItemStack> items =
                DeathEscrowStore.decodeItems(yaml);
        org.junit.jupiter.api.Assertions.assertEquals(1, items.size());
        org.junit.jupiter.api.Assertions.assertNull(items.get(0));
    }

    @Test
    void trySettleOnlyOnce() {
        DeathEscrow escrow =
                new DeathEscrow(
                        java.util.UUID.randomUUID(),
                        java.util.UUID.randomUUID(),
                        "world",
                        0,
                        64,
                        0,
                        System.currentTimeMillis(),
                        System.currentTimeMillis() + 60_000L,
                        java.util.List.of(),
                        DeathEscrow.Status.OPEN);
        org.junit.jupiter.api.Assertions.assertTrue(escrow.trySettle());
        org.junit.jupiter.api.Assertions.assertFalse(escrow.trySettle());
    }
}
