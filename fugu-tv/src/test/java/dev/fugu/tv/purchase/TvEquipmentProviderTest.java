package dev.fugu.tv.purchase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.tv.config.TvPluginConfig;
import dev.fugu.tv.config.TvPluginConfig.Feature;
import dev.fugu.tv.core.furniture.TvFurnitureSpec;
import dev.fugu.tv.furniture.TvItems;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class TvEquipmentProviderTest {

    // NOTE: ItemStack cannot be bootstrapped without a Paper server in this unit-test
    // environment (same seam as TvPurchaseServiceTest), so buildUnitItemBytes is exercised
    // on its rejection paths — which all run before any item is touched — plus the pure
    // deterministic placement-token derivation and PDC key identities. The live
    // serialize round-trip (fugu:trader_equipment / fugu_tv:* stamps) is covered by the
    // Gate-3 live scenario, not here.

    private static TvPluginConfig enabledConfig() {
        return TvPluginConfig.builder().feature(Feature.PURCHASE, true).build();
    }

    private static TvEquipmentProvider provider(TvPluginConfig config) {
        return new TvEquipmentProvider(() -> config, () -> false, () -> true);
    }

    private static TraderEquipmentProvider.EligibilityRequest eligibility(
            UUID player, String providerId, String stableKey, String optionArg) {
        return new TraderEquipmentProvider.EligibilityRequest(
                player, providerId, stableKey, optionArg, "tv");
    }

    @Test
    void catalogExposesThreeCanonicalOffersAtCanonicalPrices() {
        TvEquipmentProvider provider = provider(enabledConfig());

        assertEquals("fugu-tv", provider.providerId());
        assertEquals("blocks", provider.traderId());
        assertEquals(TvFurnitureSpec.ASSIGNED_TRADER_ID, TvEquipmentProvider.TRADER_ID);

        List<TraderEquipmentProvider.EquipmentOffer> offers = provider.catalogOffers();
        assertEquals(3, offers.size());
        assertEquals(
                List.of(
                        "EQ:fugu-tv:tv_small_1x1",
                        "EQ:fugu-tv:tv_wide_3x2",
                        "EQ:fugu-tv:tv_theater_4x3"),
                offers.stream().map(TraderEquipmentProvider.EquipmentOffer::stableKey).toList());

        Map<String, TraderEquipmentProvider.EquipmentOffer> byKey = offers.stream()
                .collect(Collectors.toMap(
                        TraderEquipmentProvider.EquipmentOffer::stableKey, offer -> offer));
        assertEquals(500_000L, byKey.get("EQ:fugu-tv:tv_small_1x1").priceMinor());
        assertEquals(1_500_000L, byKey.get("EQ:fugu-tv:tv_wide_3x2").priceMinor());
        assertEquals(3_000_000L, byKey.get("EQ:fugu-tv:tv_theater_4x3").priceMinor());

        for (TvFurnitureSpec spec : TvFurnitureSpec.values()) {
            TraderEquipmentProvider.EquipmentOffer offer =
                    byKey.get(TvEquipmentProvider.stableKeyFor(spec));
            assertEquals(
                    spec.priceMinorForScale(TvFurnitureSpec.DEFAULT_CURRENCY_SCALE),
                    offer.priceMinor(),
                    spec.name());
            assertTrue(offer.priceMinor() >= 1L, spec.name());
            assertTrue(
                    offer.priceMinor() <= TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR,
                    spec.name());
            assertEquals("blocks", TvEquipmentProvider.TRADER_ID);
            assertEquals("blocks", offer.traderId(), spec.name());
            assertEquals("fugu-tv", offer.providerId(), spec.name());
            assertEquals(1, offer.bundleAmount(), spec.name());
            assertEquals(1, offer.maxOrderQty(), spec.name());
            assertFalse(offer.instrumentOptionRequired(), spec.name());
            assertEquals("minecraft:polished_blackstone_slab", offer.materialKey(), spec.name());
            assertEquals(spec.skuId(), offer.itemModelOrNull(), spec.name());
        }

        // The catalog snapshot is immutable.
        assertThrows(
                UnsupportedOperationException.class,
                () -> offers.add(offers.get(0)));
    }

    @Test
    void catalogIsEmptyWhenPurchaseDisabledCurrencyMismatchesOrConfigMissing() {
        // PURCHASE effectively OFF (config false, general JAR).
        assertTrue(
                provider(TvPluginConfig.builder().build()).catalogOffers().isEmpty());
        // Verify JAR: PURCHASE stays OFF even when configured on (B-234b-2 §2.1: L2 contract).
        TvEquipmentProvider verifyJar =
                new TvEquipmentProvider(() -> enabledConfig(), () -> true, () -> true);
        assertTrue(verifyJar.catalogOffers().isEmpty());
        // Currency id / scale diverging from the canonical contract fail closed.
        assertTrue(
                provider(TvPluginConfig.builder()
                                .feature(Feature.PURCHASE, true)
                                .currencyId("other_coin")
                                .build())
                        .catalogOffers()
                        .isEmpty());
        assertTrue(
                provider(TvPluginConfig.builder()
                                .feature(Feature.PURCHASE, true)
                                .currencyScale(3)
                                .build())
                        .catalogOffers()
                        .isEmpty());
        // Config unavailable.
        assertTrue(new TvEquipmentProvider(() -> null, () -> false, () -> true).catalogOffers().isEmpty());
    }

    @Test
    void stableKeyMappingRoundTripsOnlyTheThreeSkus() {
        assertEquals(
                "EQ:fugu-tv:tv_small_1x1",
                TvEquipmentProvider.stableKeyFor(TvFurnitureSpec.SMALL_1X1));
        assertEquals(
                "EQ:fugu-tv:tv_wide_3x2",
                TvEquipmentProvider.stableKeyFor(TvFurnitureSpec.WIDE_3X2));
        assertEquals(
                "EQ:fugu-tv:tv_theater_4x3",
                TvEquipmentProvider.stableKeyFor(TvFurnitureSpec.THEATER_4X3));
        assertEquals("EQ:fugu-tv:", TvEquipmentProvider.STABLE_KEY_PREFIX);

        for (TvFurnitureSpec spec : TvFurnitureSpec.values()) {
            assertEquals(
                    spec,
                    TvEquipmentProvider.specForStableKey(TvEquipmentProvider.stableKeyFor(spec))
                            .orElseThrow(),
                    spec.name());
        }
        assertTrue(TvEquipmentProvider.specForStableKey(null).isEmpty());
        assertTrue(TvEquipmentProvider.specForStableKey("").isEmpty());
        assertTrue(TvEquipmentProvider.specForStableKey("EQ:fugu-tv:tv_huge_9x9").isEmpty());
        assertTrue(TvEquipmentProvider.specForStableKey("EQ:fugu-lounge:billiards").isEmpty());
        // The internal skuId is not a stable key.
        assertTrue(TvEquipmentProvider.specForStableKey("fugu_tv:tv_small_1x1").isEmpty());
    }

    @Test
    void placementTokenForOrderIsDeterministicUuidBoundToOrderId() {
        String first = TvEquipmentProvider.placementTokenForOrder("order-123");
        assertEquals(first, TvEquipmentProvider.placementTokenForOrder("order-123"));
        assertEquals(
                UUID.nameUUIDFromBytes("fugu-tv:order:order-123".getBytes(StandardCharsets.UTF_8))
                        .toString(),
                first);
        assertEquals(first, UUID.fromString(first).toString());
        assertFalse(first.equals(TvEquipmentProvider.placementTokenForOrder("order-456")));
    }

    @Test
    void pdcKeyIdentitiesMatchTheStampedItemContract() {
        assertEquals("fugu", TvEquipmentProvider.TRADER_EQUIPMENT_KEY.getNamespace());
        assertEquals("trader_equipment", TvEquipmentProvider.TRADER_EQUIPMENT_KEY.getKey());
        assertEquals("fugu_tv", TvItems.KEY_EQUIPMENT_TAG.getNamespace());
        assertEquals("equipment_tag", TvItems.KEY_EQUIPMENT_TAG.getKey());
        assertEquals("fugu_tv", TvItems.KEY_PLACE_ITEM.getNamespace());
        assertEquals("place_item", TvItems.KEY_PLACE_ITEM.getKey());
        assertEquals("fugu_tv", TvItems.KEY_PLACEMENT_TOKEN.getNamespace());
        assertEquals("placement_token", TvItems.KEY_PLACEMENT_TOKEN.getKey());
    }

    @Test
    void eligibilityAcceptsKnownSkusWithoutOwnershipLimit() {
        TvEquipmentProvider provider = provider(enabledConfig());
        UUID player = UUID.randomUUID();
        for (TvFurnitureSpec spec : TvFurnitureSpec.values()) {
            var verdict = provider.checkEligibility(
                    eligibility(player, "fugu-tv", TvEquipmentProvider.stableKeyFor(spec), ""));
            assertTrue(verdict.eligible(), spec.name());
            assertEquals(null, verdict.rejectReasonOrNull(), spec.name());
        }
    }

    @Test
    void eligibilityRejectsUnknownProviderAndUnknownStableKey() {
        TvEquipmentProvider provider = provider(enabledConfig());
        UUID player = UUID.randomUUID();

        var wrongProvider = provider.checkEligibility(
                eligibility(player, "fugu-lounge", "EQ:fugu-tv:tv_small_1x1", ""));
        assertFalse(wrongProvider.eligible());
        assertEquals(
                EquipmentRejectReason.CONTRACT_VERSION_MISMATCH,
                wrongProvider.rejectReasonOrNull());

        var unknownSku = provider.checkEligibility(
                eligibility(player, "fugu-tv", "EQ:fugu-tv:tv_huge_9x9", ""));
        assertFalse(unknownSku.eligible());
        assertEquals(
                EquipmentRejectReason.CONTRACT_VERSION_MISMATCH,
                unknownSku.rejectReasonOrNull());
    }

    @Test
    void eligibilityRejectsNonEmptyOptionArg() {
        TvEquipmentProvider provider = provider(enabledConfig());
        var verdict = provider.checkEligibility(
                eligibility(UUID.randomUUID(), "fugu-tv", "EQ:fugu-tv:tv_wide_3x2", "x"));
        assertFalse(verdict.eligible());
        assertEquals(EquipmentRejectReason.OPTION_ARG_MISMATCH, verdict.rejectReasonOrNull());
    }

    @Test
    void eligibilityReportsPurchasesDisabledWhenOffOrCurrencyMismatchesOrConfigMissing() {
        UUID player = UUID.randomUUID();
        String stableKey = "EQ:fugu-tv:tv_small_1x1";

        var disabled = provider(TvPluginConfig.builder().build())
                .checkEligibility(eligibility(player, "fugu-tv", stableKey, ""));
        assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, disabled.rejectReasonOrNull());

        var verifyJar = new TvEquipmentProvider(() -> enabledConfig(), () -> true, () -> true)
                .checkEligibility(eligibility(player, "fugu-tv", stableKey, ""));
        assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, verifyJar.rejectReasonOrNull());

        var currencyId = provider(TvPluginConfig.builder()
                        .feature(Feature.PURCHASE, true)
                        .currencyId("other_coin")
                        .build())
                .checkEligibility(eligibility(player, "fugu-tv", stableKey, ""));
        assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, currencyId.rejectReasonOrNull());

        var currencyScale = provider(TvPluginConfig.builder()
                        .feature(Feature.PURCHASE, true)
                        .currencyScale(0)
                        .build())
                .checkEligibility(eligibility(player, "fugu-tv", stableKey, ""));
        assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, currencyScale.rejectReasonOrNull());

        var configNull = new TvEquipmentProvider(() -> null, () -> false, () -> true)
                .checkEligibility(eligibility(player, "fugu-tv", stableKey, ""));
        assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, configNull.rejectReasonOrNull());
    }

    @Test
    void buildUnitItemBytesRejectsUnknownSkuOptionAndMissingOrderOriginBeforeTouchingItems() {
        TvEquipmentProvider provider = provider(enabledConfig());

        assertThrows(
                IllegalArgumentException.class,
                () -> provider.buildUnitItemBytes(
                        new TraderEquipmentProvider.BuildUnitItemRequest(
                                "EQ:fugu-tv:tv_huge_9x9", "", "order:order-1")));
        assertThrows(
                IllegalArgumentException.class,
                () -> provider.buildUnitItemBytes(
                        new TraderEquipmentProvider.BuildUnitItemRequest(
                                "EQ:fugu-tv:tv_small_1x1", "option", "order:order-1")));
        // Empty origin (default), prefix-only origin, and blank order id are all fail-closed:
        // no substitute token may be generated without an order id (案A).
        assertThrows(
                IllegalArgumentException.class,
                () -> provider.buildUnitItemBytes(
                        new TraderEquipmentProvider.BuildUnitItemRequest(
                                "EQ:fugu-tv:tv_small_1x1", "")));
        assertThrows(
                IllegalArgumentException.class,
                () -> provider.buildUnitItemBytes(
                        new TraderEquipmentProvider.BuildUnitItemRequest(
                                "EQ:fugu-tv:tv_small_1x1", "", "")));
        assertThrows(
                IllegalArgumentException.class,
                () -> provider.buildUnitItemBytes(
                        new TraderEquipmentProvider.BuildUnitItemRequest(
                                "EQ:fugu-tv:tv_small_1x1", "", "order:")));
        assertThrows(
                IllegalArgumentException.class,
                () -> provider.buildUnitItemBytes(
                        new TraderEquipmentProvider.BuildUnitItemRequest(
                                "EQ:fugu-tv:tv_small_1x1", "", "order:   ")));
        assertThrows(
                IllegalArgumentException.class,
                () -> provider.buildUnitItemBytes(
                        new TraderEquipmentProvider.BuildUnitItemRequest(
                                "EQ:fugu-tv:tv_small_1x1", "", "order-1")));
    }

    @Test
    void operationalGateOffFailsClosedOnEveryEntryPoint() {
        // Operational gate false / null supplier / throwing supplier are all non-operational.
        List<TvEquipmentProvider> gated = List.of(
                new TvEquipmentProvider(() -> enabledConfig(), () -> false, () -> false),
                new TvEquipmentProvider(() -> enabledConfig(), () -> false, null),
                new TvEquipmentProvider(
                        () -> enabledConfig(),
                        () -> false,
                        () -> {
                            throw new IllegalStateException("gate down");
                        }));
        UUID player = UUID.randomUUID();
        for (TvEquipmentProvider gatedProvider : gated) {
            assertTrue(gatedProvider.catalogOffers().isEmpty());
            var verdict = gatedProvider.checkEligibility(
                    eligibility(player, "fugu-tv", "EQ:fugu-tv:tv_small_1x1", ""));
            assertFalse(verdict.eligible());
            assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, verdict.rejectReasonOrNull());
            assertThrows(
                    IllegalStateException.class,
                    () -> gatedProvider.buildUnitItemBytes(
                            new TraderEquipmentProvider.BuildUnitItemRequest(
                                    "EQ:fugu-tv:tv_small_1x1", "", "order:order-1")));
        }
    }

    @Test
    void nullOrThrowingVerifyCompiledSupplierIsPurchaseInvalid() {
        // Unknown verify-built state must fail closed as purchase-invalid, never as the
        // general JAR (which would follow the enabled PURCHASE config).
        List<TvEquipmentProvider> unknownVerify = List.of(
                new TvEquipmentProvider(() -> enabledConfig(), null, () -> true),
                new TvEquipmentProvider(
                        () -> enabledConfig(),
                        () -> {
                            throw new IllegalStateException("probe down");
                        },
                        () -> true));
        UUID player = UUID.randomUUID();
        for (TvEquipmentProvider unknown : unknownVerify) {
            assertTrue(unknown.catalogOffers().isEmpty());
            var verdict = unknown.checkEligibility(
                    eligibility(player, "fugu-tv", "EQ:fugu-tv:tv_small_1x1", ""));
            assertFalse(verdict.eligible());
            assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, verdict.rejectReasonOrNull());
        }
    }
}
