package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentProvider;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class FishingEquipmentProviderTest {

    @Test
    void catalogIsExactlyTwoEquipmentKitsAtCanonicalPrices() {
        FishingEquipmentProvider provider = new FishingEquipmentProvider();
        assertEquals("fugu-fishing", provider.providerId());
        assertEquals("blocks", provider.traderId());

        List<TraderEquipmentProvider.EquipmentOffer> offers = provider.catalogOffers();
        assertEquals(2, offers.size());
        Map<String, TraderEquipmentProvider.EquipmentOffer> byKey =
                offers.stream().collect(Collectors.toMap(o -> o.stableKey(), o -> o));

        TraderEquipmentProvider.EquipmentOffer aquarium = byKey.get("EQ:fugu-fishing:aquarium");
        assertEquals(500_000L, aquarium.priceMinor());
        assertEquals(
                Math.multiplyExact(DisplayKitKind.AQUARIUM.priceCoins(), 100L),
                aquarium.priceMinor());
        assertEquals("minecraft:light_blue_stained_glass", aquarium.materialKey());
        assertEquals(null, aquarium.itemModelOrNull());

        TraderEquipmentProvider.EquipmentOffer gyotaku = byKey.get("EQ:fugu-fishing:gyotaku");
        assertEquals(150_000L, gyotaku.priceMinor());
        assertEquals(
                Math.multiplyExact(DisplayKitKind.GYOTAKU.priceCoins(), 100L), gyotaku.priceMinor());
        assertEquals("minecraft:item_frame", gyotaku.materialKey());
        assertEquals(null, gyotaku.itemModelOrNull());

        for (TraderEquipmentProvider.EquipmentOffer offer : offers) {
            assertEquals("blocks", offer.traderId());
            assertEquals("fugu-fishing", offer.providerId());
            assertEquals(1, offer.bundleAmount());
            assertEquals(1, offer.maxOrderQty());
            assertFalse(offer.instrumentOptionRequired());
        }
    }

    @Test
    void stableKeyAndItemIdMappingCoversOnlyEquipmentKits() {
        assertEquals(
                "EQ:fugu-fishing:aquarium",
                FishingEquipmentProvider.stableKeyFor(DisplayKitKind.AQUARIUM));
        assertEquals(
                "EQ:fugu-fishing:gyotaku",
                FishingEquipmentProvider.stableKeyFor(DisplayKitKind.GYOTAKU));
        assertTrue(FishingEquipmentProvider.isEquipmentItemId("aquarium"));
        assertTrue(FishingEquipmentProvider.isEquipmentItemId("GYOTAKU"));
        assertTrue(FishingEquipmentProvider.isEquipmentItemId("EQ:fugu-fishing:gyotaku"));
        assertTrue(FishingEquipmentProvider.isEquipmentStableKey("EQ:fugu-fishing:aquarium"));
        assertFalse(FishingEquipmentProvider.isEquipmentItemId("worm"));
        assertFalse(FishingEquipmentProvider.isEquipmentItemId("magma_bait"));
        assertFalse(FishingEquipmentProvider.isEquipmentStableKey("EQ:fugu-fishing:worm"));
        assertFalse(FishingEquipmentProvider.isEquipmentItemId(""));
        assertFalse(FishingEquipmentProvider.isEquipmentItemId(null));
        // Wire codec mirrors the same stable-key universe.
        assertTrue(FishingWireCodec.isEquipmentStableKey("EQ:fugu-fishing:aquarium"));
        assertTrue(FishingWireCodec.isEquipmentItemId("gyotaku"));
        assertFalse(FishingWireCodec.isEquipmentItemId("worm"));
    }

    @Test
    void eligibilityAcceptsKnownSkuAndRejectsOptionArgAndUnknownSku() {
        FishingEquipmentProvider provider = new FishingEquipmentProvider();
        UUID player = UUID.randomUUID();

        TraderEquipmentProvider.EligibilityResult ok =
                provider.checkEligibility(
                        new TraderEquipmentProvider.EligibilityRequest(
                                player, "fugu-fishing", "EQ:fugu-fishing:aquarium", "", "fishing"));
        assertTrue(ok.eligible());

        TraderEquipmentProvider.EligibilityResult badOption =
                provider.checkEligibility(
                        new TraderEquipmentProvider.EligibilityRequest(
                                player, "fugu-fishing", "EQ:fugu-fishing:aquarium", "x", "fishing"));
        assertFalse(badOption.eligible());
        assertEquals(EquipmentRejectReason.OPTION_ARG_MISMATCH, badOption.rejectReasonOrNull());

        TraderEquipmentProvider.EligibilityResult unknown =
                provider.checkEligibility(
                        new TraderEquipmentProvider.EligibilityRequest(
                                player, "fugu-fishing", "EQ:fugu-fishing:worm", "", "fishing"));
        assertFalse(unknown.eligible());
        assertEquals(
                EquipmentRejectReason.CONTRACT_VERSION_MISMATCH, unknown.rejectReasonOrNull());
    }

    @Test
    void buildUnitItemRejectsUnknownSkuAndNonEmptyOptionBeforeItemBuild() {
        FishingEquipmentProvider provider = new FishingEquipmentProvider();
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        provider.buildUnitItemBytes(
                                new TraderEquipmentProvider.BuildUnitItemRequest(
                                        "EQ:fugu-fishing:worm", "")));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        provider.buildUnitItemBytes(
                                new TraderEquipmentProvider.BuildUnitItemRequest(
                                        "EQ:fugu-fishing:aquarium", "option")));
    }

    @Test
    void serviceHelpersFailClosedWithoutLiveServices() {
        UUID player = UUID.randomUUID();
        assertFalse(FishingEquipmentProvider.isTraderUnlockedAsync(player).join());

        var quote =
                FishingEquipmentProvider.createQuoteAsync(player, "EQ:fugu-fishing:aquarium", 7L)
                        .join();
        assertFalse(quote.ok());
        assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, quote.rejectReasonOrNull());

        var purchase =
                FishingEquipmentProvider.buyCommonAsync(player, DisplayKitKind.GYOTAKU, 3L).join();
        assertFalse(purchase.ok());
        assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, purchase.rejectReasonOrNull());
    }
}
