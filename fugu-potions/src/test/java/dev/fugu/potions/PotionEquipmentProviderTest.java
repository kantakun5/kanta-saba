package dev.fugu.potions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentProvider;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class PotionEquipmentProviderTest {

    private static PotionCatalog catalogWithFurnacePrice(long priceCoins) {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("alchemy.furnace-shop-price", priceCoins);
        PotionItems items = new PotionItems(null, PotionTuning.defaults());
        return PotionCatalog.load(cfg, items);
    }

    private static PotionEquipmentProvider provider(PotionCatalog catalog) {
        return new PotionEquipmentProvider(catalog, new PotionItems(null, PotionTuning.defaults()));
    }

    private static TraderEquipmentProvider.EligibilityRequest eligibility(String stableKey, String optionArg) {
        return new TraderEquipmentProvider.EligibilityRequest(
                UUID.randomUUID(), PotionEquipmentProvider.PROVIDER_ID, stableKey, optionArg, "shop");
    }

    @Test
    void catalogExposesSingleAlchemyFurnaceAtCanonicalPrice() {
        PotionEquipmentProvider provider = provider(catalogWithFurnacePrice(5000L));

        assertEquals("fugu-potions", provider.providerId());
        assertEquals("potion", provider.traderId());

        var offers = provider.catalogOffers();
        assertEquals(1, offers.size());
        var offer = offers.get(0);
        assertEquals("EQ:fugu-potions:alchemy_cauldron", offer.stableKey());
        assertEquals(PotionEquipmentProvider.STABLE_KEY, offer.stableKey());
        assertEquals("potion", offer.traderId());
        assertEquals("fugu-potions", offer.providerId());
        // Canonical: PotionCatalog#price (5000 coins) x100 exactly once.
        assertEquals(500_000L, offer.priceMinor());
        assertEquals(1, offer.bundleAmount());
        assertEquals(1, offer.maxOrderQty());
        assertEquals("minecraft:cauldron", offer.materialKey());
        assertEquals("fugu_potions:alchemy_furnace_item", offer.itemModelOrNull());
        assertFalse(offer.instrumentOptionRequired());
    }

    @Test
    void customConfiguredPriceFlowsThroughTimes100() {
        var offers = provider(catalogWithFurnacePrice(7777L)).catalogOffers();
        assertEquals(1, offers.size());
        assertEquals(777_700L, offers.get(0).priceMinor());
    }

    @Test
    void nonPositivePriceRemovesOfferAndFailsClosed() {
        for (long price : new long[] {0L, -100L}) {
            PotionCatalog catalog = catalogWithFurnacePrice(price);
            PotionEquipmentProvider provider = provider(catalog);
            assertTrue(provider.catalogOffers().isEmpty(), "price=" + price);
            var verdict = provider.checkEligibility(eligibility(PotionEquipmentProvider.STABLE_KEY, ""));
            assertFalse(verdict.eligible(), "price=" + price);
            assertEquals(
                    EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH,
                    verdict.rejectReasonOrNull());
            // And the legacy shelf never mints it either.
            org.junit.jupiter.api.Assertions.assertNull(catalog.create(PotionCatalog.ALCHEMY_FURNACE_ID, 1));
            assertFalse(catalog.shopKinds().contains(PotionCatalog.ALCHEMY_FURNACE_ID));
        }
    }

    @Test
    void eligibilityRejectsUnknownSkuAndOptionArgument() {
        PotionEquipmentProvider provider = provider(catalogWithFurnacePrice(5000L));

        var unknown = provider.checkEligibility(eligibility("EQ:fugu-potions:nope", ""));
        assertFalse(unknown.eligible());
        assertEquals(EquipmentRejectReason.CONTRACT_VERSION_MISMATCH, unknown.rejectReasonOrNull());

        var option = provider.checkEligibility(eligibility(PotionEquipmentProvider.STABLE_KEY, "x"));
        assertFalse(option.eligible());
        assertEquals(EquipmentRejectReason.OPTION_ARG_MISMATCH, option.rejectReasonOrNull());

        assertTrue(provider.checkEligibility(eligibility(PotionEquipmentProvider.STABLE_KEY, "")).eligible());
    }

    @Test
    void buildUnitItemBytesRejectsUnknownSkuAndOptionBeforeTouchingItems() {
        PotionEquipmentProvider provider = provider(catalogWithFurnacePrice(5000L));
        assertThrows(
                IllegalArgumentException.class,
                () -> provider.buildUnitItemBytes(new TraderEquipmentProvider.BuildUnitItemRequest("EQ:fugu-potions:nope", "")));
        assertThrows(
                IllegalArgumentException.class,
                () -> provider.buildUnitItemBytes(new TraderEquipmentProvider.BuildUnitItemRequest(
                        PotionEquipmentProvider.STABLE_KEY, "auto")));
    }

    @Test
    void furnaceIsSeparatedFromLegacyShopShelfDuplicationZero() {
        PotionCatalog catalog = catalogWithFurnacePrice(5000L);
        // Legacy direct-sale shelf is potion-only now...
        assertFalse(catalog.shopKinds().contains(PotionCatalog.ALCHEMY_FURNACE_ID));
        assertFalse(catalog.kinds().contains(PotionCatalog.ALCHEMY_FURNACE_ID));
        // ...the old create() route refuses it at any amount...
        org.junit.jupiter.api.Assertions.assertNull(catalog.create(PotionCatalog.ALCHEMY_FURNACE_ID, 1));
        org.junit.jupiter.api.Assertions.assertNull(catalog.create(PotionCatalog.ALCHEMY_FURNACE_ID, 99));
        // ...while price() remains the one canonical price source for the provider.
        assertEquals(5000L, catalog.price(PotionCatalog.ALCHEMY_FURNACE_ID));
    }
}
