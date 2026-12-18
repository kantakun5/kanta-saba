package dev.fugu.cooking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.cooking.api.CookingShopCatalogServiceImpl;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.CookingConfig;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class CookingEquipmentProviderTest {

    @Test
    void catalogIsExactlyFiveUtensilsAtCanonicalPrices() {
        CookingEquipmentProvider provider = new CookingEquipmentProvider(CookingConfig.defaults());
        assertEquals("fugu-cooking", provider.providerId());
        assertEquals("food", provider.traderId());

        List<TraderEquipmentProvider.EquipmentOffer> offers = provider.catalogOffers();
        assertEquals(5, offers.size());
        Map<String, TraderEquipmentProvider.EquipmentOffer> byKey =
                offers.stream().collect(Collectors.toMap(o -> o.stableKey(), o -> o));

        assertOffer(byKey, "iron_skillet", 50_000L);
        assertOffer(byKey, "cutting_board", 50_000L);
        assertOffer(byKey, "stone_oven", 80_000L);
        assertOffer(byKey, "cafe_counter", 40_000L);
        assertOffer(byKey, "smoker_hearth", 60_000L);

        for (TraderEquipmentProvider.EquipmentOffer offer : offers) {
            assertEquals("food", offer.traderId());
            assertEquals("fugu-cooking", offer.providerId());
            assertEquals(1, offer.bundleAmount());
            assertEquals(1, offer.maxOrderQty());
            assertFalse(offer.instrumentOptionRequired());
            assertEquals("minecraft:paper", offer.materialKey());
        }
    }

    private static void assertOffer(
            Map<String, TraderEquipmentProvider.EquipmentOffer> byKey, String id, long priceMinor) {
        TraderEquipmentProvider.EquipmentOffer offer = byKey.get("EQ:fugu-cooking:" + id);
        assertEquals(priceMinor, offer.priceMinor(), id);
        assertEquals("fugu_cooking:" + id, offer.itemModelOrNull());
    }

    @Test
    void priceMinorIsConfigCoinsTimes100Once() {
        CookingEquipmentProvider provider = new CookingEquipmentProvider(CookingConfig.defaults());
        assertEquals(50_000L, provider.priceMinorFor(UtensilType.IRON_SKILLET));
        assertEquals(80_000L, provider.priceMinorFor(UtensilType.STONE_OVEN));
        assertEquals(40_000L, provider.priceMinorFor(UtensilType.CAFE_COUNTER));
        assertEquals(60_000L, provider.priceMinorFor(UtensilType.SMOKER_HEARTH));
    }

    @Test
    void stableKeyMappingCoversOnlyTheFiveUtensils() {
        assertEquals(
                "EQ:fugu-cooking:iron_skillet",
                CookingEquipmentProvider.stableKeyFor(UtensilType.IRON_SKILLET));
        assertTrue(CookingEquipmentProvider.isEquipmentStableKey("EQ:fugu-cooking:smoker_hearth"));
        assertFalse(CookingEquipmentProvider.isEquipmentStableKey("EQ:fugu-cooking:secret_dashi"));
        assertEquals(
                UtensilType.CAFE_COUNTER,
                CookingEquipmentProvider.utensilFromItemId("EQ:fugu-cooking:cafe_counter").orElseThrow());
        assertEquals(
                UtensilType.IRON_SKILLET,
                CookingEquipmentProvider.utensilFromItemId("iron_skillet").orElseThrow());
        assertTrue(CookingEquipmentProvider.utensilFromItemId("secret_dashi").isEmpty());
        assertTrue(CookingEquipmentProvider.utensilFromItemId(null).isEmpty());
    }

    @Test
    void eligibilityAndBuildRejectUnknownSkuAndOptionArg() {
        CookingEquipmentProvider provider = new CookingEquipmentProvider(CookingConfig.defaults());
        UUID player = UUID.randomUUID();

        assertTrue(
                provider
                        .checkEligibility(
                                new TraderEquipmentProvider.EligibilityRequest(
                                        player, "fugu-cooking", "EQ:fugu-cooking:stone_oven", "", "cooking"))
                        .eligible());

        TraderEquipmentProvider.EligibilityResult badOption =
                provider.checkEligibility(
                        new TraderEquipmentProvider.EligibilityRequest(
                                player, "fugu-cooking", "EQ:fugu-cooking:stone_oven", "x", "cooking"));
        assertFalse(badOption.eligible());
        assertEquals(EquipmentRejectReason.OPTION_ARG_MISMATCH, badOption.rejectReasonOrNull());

        TraderEquipmentProvider.EligibilityResult unknown =
                provider.checkEligibility(
                        new TraderEquipmentProvider.EligibilityRequest(
                                player, "fugu-cooking", "EQ:fugu-cooking:secret_dashi", "", "cooking"));
        assertEquals(
                EquipmentRejectReason.CONTRACT_VERSION_MISMATCH, unknown.rejectReasonOrNull());

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        provider.buildUnitItemBytes(
                                new TraderEquipmentProvider.BuildUnitItemRequest(
                                        "EQ:fugu-cooking:secret_dashi", "")));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        provider.buildUnitItemBytes(
                                new TraderEquipmentProvider.BuildUnitItemRequest(
                                        "EQ:fugu-cooking:iron_skillet", "option")));
    }

    @Test
    void shopCatalogImplDelegatesToCanonicalProviderSource() {
        CookingShopCatalogServiceImpl impl =
                new CookingShopCatalogServiceImpl(CookingConfig.defaults());
        assertEquals(
                List.of("iron_skillet", "cutting_board", "stone_oven", "cafe_counter", "smoker_hearth"),
                impl.utensilIds());
        assertEquals(500L, impl.priceCoins("iron_skillet"));
        assertEquals(800L, impl.priceCoins("stone_oven"));
        assertEquals(400L, impl.priceCoins("cafe_counter"));
        assertEquals(0L, impl.priceCoins("secret_dashi"));
        assertEquals("鉄フライパン", impl.displayName("iron_skillet"));
    }

    @Test
    void serviceHelpersFailClosedWithoutLiveServices() {
        UUID player = UUID.randomUUID();
        assertFalse(CookingEquipmentProvider.isFoodTraderUnlockedAsync(player).join());

        var quote =
                CookingEquipmentProvider.createQuoteAsync(
                                player, "EQ:fugu-cooking:iron_skillet", "cooking", 7L)
                        .join();
        assertFalse(quote.ok());
        assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, quote.rejectReasonOrNull());

        var purchase =
                CookingEquipmentProvider.buyCommonAsync(
                                player, UtensilType.IRON_SKILLET, "cooking-gui", 3L)
                        .join();
        assertFalse(purchase.ok());
        assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, purchase.rejectReasonOrNull());
    }
}
