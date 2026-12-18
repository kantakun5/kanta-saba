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
                                "fugu-tv",
                                "blocks",
                                List.of(offer("EQ:fugu-tv:x", "blocks", "fugu-tv", 100L)))));
        assertTrue(registry.isProviderActive("fugu-lounge"));
        assertEquals(1L, registry.providerEpoch("fugu-lounge"));
        assertFalse(registry.isProviderActive("fugu-tv"));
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
