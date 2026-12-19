package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.TraderEquipmentProvider;
import java.util.List;
import org.junit.jupiter.api.Test;

class TraderEquipmentRegistryTest {

    private static TraderEquipmentProvider fakeProvider(
            String providerId, String traderId, List<TraderEquipmentProvider.EquipmentOffer> offers) {
        return new TraderEquipmentProvider() {
            @Override
            public String providerId() {
                return providerId;
            }

            @Override
            public String traderId() {
                return traderId;
            }

            @Override
            public List<TraderEquipmentProvider.EquipmentOffer> catalogOffers() {
                return offers;
            }

            @Override
            public byte[] buildUnitItemBytes(TraderEquipmentProvider.BuildUnitItemRequest request) {
                return new byte[] {1};
            }
        };
    }

    private static TraderEquipmentProvider.EquipmentOffer offer(
            String stableKey, String traderId, String providerId, long priceMinor) {
        return new TraderEquipmentProvider.EquipmentOffer(
                stableKey, traderId, providerId, priceMinor, 1, 1, "minecraft:paper", null, false);
    }

    @Test
    void allowlistExcludesUnknownProvidersAndEpochMirrorsCoreRules() {
        TraderEquipmentRegistry registry = new TraderEquipmentRegistry();
        registry.refreshSnapshot(
                List.of(
                        fakeProvider(
                                "fugu-lounge",
                                "blocks",
                                List.of(offer("EQ:fugu-lounge:billiards", "blocks", "fugu-lounge", 150_000L))),
                        fakeProvider(
                                "fugu-unknown",
                                "blocks",
                                List.of(offer("EQ:fugu-unknown:x", "blocks", "fugu-unknown", 100L)))));
        assertTrue(registry.isProviderActive("fugu-lounge"));
        assertEquals(1L, registry.providerEpoch("fugu-lounge"));
        assertFalse(registry.isProviderActive("fugu-unknown"));
        assertTrue(registry.findOffer("fugu-lounge", "EQ:fugu-lounge:billiards").isPresent());

        registry.invalidateLocal("fugu-lounge");
        assertFalse(registry.isProviderActive("fugu-lounge"));
        assertEquals(2L, registry.providerEpoch("fugu-lounge"));

        registry.refreshSnapshot(
                List.of(
                        fakeProvider(
                                "fugu-lounge",
                                "blocks",
                                List.of(offer("EQ:fugu-lounge:billiards", "blocks", "fugu-lounge", 150_000L)))));
        assertTrue(registry.isProviderActive("fugu-lounge"));
        assertEquals(3L, registry.providerEpoch("fugu-lounge"));
    }

    private static TraderEquipmentProvider tvProvider() {
        return fakeProvider(
                "fugu-tv",
                "blocks",
                List.of(
                        offer("EQ:fugu-tv:tv_small_1x1", "blocks", "fugu-tv", 500_000L),
                        offer("EQ:fugu-tv:tv_wide_3x2", "blocks", "fugu-tv", 1_500_000L),
                        offer("EQ:fugu-tv:tv_theater_4x3", "blocks", "fugu-tv", 3_000_000L)));
    }

    @Test
    void tvProviderIsAllowlistedWithValidSnapshotShelfAndDisplayNames() {
        assertEquals(7, TraderEquipmentRegistry.PROVIDER_TRADER_ALLOWLIST.size());
        assertEquals("blocks", TraderEquipmentRegistry.PROVIDER_TRADER_ALLOWLIST.get("fugu-tv"));

        TraderEquipmentRegistry registry = new TraderEquipmentRegistry();
        registry.refreshSnapshot(List.of(tvProvider()));

        assertTrue(registry.isProviderActive("fugu-tv"));
        assertTrue(registry.snapshot("fugu-tv").isPresent());
        assertEquals(3, registry.snapshot("fugu-tv").orElseThrow().offersByStableKey().size());
        assertEquals(3, registry.offersForTrader("blocks").size());
        for (String stableKey :
                List.of(
                        "EQ:fugu-tv:tv_small_1x1",
                        "EQ:fugu-tv:tv_wide_3x2",
                        "EQ:fugu-tv:tv_theater_4x3")) {
            assertTrue(registry.findOffer("fugu-tv", stableKey).isPresent(), stableKey);
            assertEquals("blocks", registry.findOffer("fugu-tv", stableKey).orElseThrow().traderId());
        }
        assertEquals("Fugu TV 1x1", TraderEquipmentRegistry.equipmentDisplayName("EQ:fugu-tv:tv_small_1x1"));
        assertEquals("Fugu TV 3x2", TraderEquipmentRegistry.equipmentDisplayName("EQ:fugu-tv:tv_wide_3x2"));
        assertEquals("Fugu TV 4x3", TraderEquipmentRegistry.equipmentDisplayName("EQ:fugu-tv:tv_theater_4x3"));
    }

    @Test
    void tvTraderMismatchAndDuplicateStableKeyInvalidateProvider() {
        TraderEquipmentRegistry mismatch = new TraderEquipmentRegistry();
        mismatch.refreshSnapshot(
                List.of(
                        fakeProvider(
                                "fugu-tv",
                                "blocks",
                                List.of(offer("EQ:fugu-tv:tv_small_1x1", "potion", "fugu-tv", 500_000L)))));
        assertFalse(mismatch.isProviderActive("fugu-tv"));

        TraderEquipmentRegistry duplicate = new TraderEquipmentRegistry();
        duplicate.refreshSnapshot(
                List.of(
                        tvProvider(),
                        fakeProvider(
                                "fugu-lounge",
                                "blocks",
                                List.of(offer("EQ:fugu-tv:tv_small_1x1", "blocks", "fugu-lounge", 100L)))));
        assertFalse(duplicate.isProviderActive("fugu-tv"));
        assertFalse(duplicate.isProviderActive("fugu-lounge"));
        assertTrue(duplicate.findOffer("fugu-tv", "EQ:fugu-tv:tv_small_1x1").isEmpty());
    }

    @Test
    void duplicateStableKeyInvalidatesAllOwners() {
        TraderEquipmentRegistry registry = new TraderEquipmentRegistry();
        registry.refreshSnapshot(
                List.of(
                        fakeProvider(
                                "fugu-lounge",
                                "blocks",
                                List.of(offer("EQ:shared:dup", "blocks", "fugu-lounge", 100L))),
                        fakeProvider(
                                "fugu-fishing",
                                "blocks",
                                List.of(offer("EQ:shared:dup", "blocks", "fugu-fishing", 100L)))));
        assertFalse(registry.isProviderActive("fugu-lounge"));
        assertFalse(registry.isProviderActive("fugu-fishing"));
    }

    @Test
    void traderMismatchOfferInvalidatesProvider() {
        TraderEquipmentRegistry registry = new TraderEquipmentRegistry();
        registry.refreshSnapshot(
                List.of(
                        fakeProvider(
                                "fugu-cooking",
                                "food",
                                List.of(offer("EQ:fugu-cooking:stone_oven", "blocks", "fugu-cooking", 80_000L)))));
        assertFalse(registry.isProviderActive("fugu-cooking"));
    }
}
