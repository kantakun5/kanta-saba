package dev.fugu.lounge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class LoungeEquipmentProviderTest {

    private static LoungeEquipmentProvider provider(LoungeConfig config, boolean gateOpen) {
        return new LoungeEquipmentProvider(() -> config, () -> gateOpen);
    }

    private static TraderEquipmentProvider.EligibilityRequest eligibility(
            UUID player, String stableKey, String optionArg) {
        return new TraderEquipmentProvider.EligibilityRequest(
                player, LoungeEquipmentProvider.PROVIDER_ID, stableKey, optionArg, "lounge");
    }

    @Test
    void catalogExposesSevenCanonicalOffersAtDefaultPrices() {
        LoungeEquipmentProvider provider = provider(LoungeConfig.defaults(), true);

        assertEquals("fugu-lounge", provider.providerId());
        assertEquals("blocks", provider.traderId());

        List<TraderEquipmentProvider.EquipmentOffer> offers = provider.catalogOffers();
        assertEquals(7, offers.size());
        assertEquals(
                List.of(
                        "EQ:fugu-lounge:billiards",
                        "EQ:fugu-lounge:darts",
                        "EQ:fugu-lounge:card_table",
                        "EQ:fugu-lounge:poker_table",
                        "EQ:fugu-lounge:roulette_table",
                        "EQ:fugu-lounge:blackjack_table",
                        "EQ:fugu-lounge:life_game_table"),
                offers.stream().map(TraderEquipmentProvider.EquipmentOffer::stableKey).toList());

        var byKey = offers.stream()
                .collect(Collectors.toMap(
                        TraderEquipmentProvider.EquipmentOffer::stableKey, offer -> offer));
        assertEquals(1_500_000L, byKey.get("EQ:fugu-lounge:billiards").priceMinor());
        assertEquals(500_000L, byKey.get("EQ:fugu-lounge:darts").priceMinor());
        assertEquals(800_000L, byKey.get("EQ:fugu-lounge:card_table").priceMinor());
        assertEquals(2_000_000L, byKey.get("EQ:fugu-lounge:poker_table").priceMinor());
        assertEquals(2_000_000L, byKey.get("EQ:fugu-lounge:roulette_table").priceMinor());
        assertEquals(2_000_000L, byKey.get("EQ:fugu-lounge:blackjack_table").priceMinor());
        assertEquals(2_000_000L, byKey.get("EQ:fugu-lounge:life_game_table").priceMinor());

        assertEquals("minecraft:dark_oak_slab", byKey.get("EQ:fugu-lounge:billiards").materialKey());
        assertEquals("fugu_lounge:billiard_item", byKey.get("EQ:fugu-lounge:billiards").itemModelOrNull());
        assertEquals("minecraft:target", byKey.get("EQ:fugu-lounge:darts").materialKey());
        assertEquals("fugu_lounge:dart_item", byKey.get("EQ:fugu-lounge:darts").itemModelOrNull());
        assertEquals("minecraft:spruce_slab", byKey.get("EQ:fugu-lounge:card_table").materialKey());
        assertEquals("minecraft:crimson_slab", byKey.get("EQ:fugu-lounge:poker_table").materialKey());
        assertEquals("fugu_lounge:poker_table_item", byKey.get("EQ:fugu-lounge:poker_table").itemModelOrNull());
        assertEquals("minecraft:mangrove_slab", byKey.get("EQ:fugu-lounge:roulette_table").materialKey());
        assertEquals("minecraft:warped_slab", byKey.get("EQ:fugu-lounge:blackjack_table").materialKey());
        assertEquals("minecraft:polished_blackstone_slab", byKey.get("EQ:fugu-lounge:life_game_table").materialKey());
        assertEquals(
                "fugu_lounge:lifegame_table_item",
                byKey.get("EQ:fugu-lounge:life_game_table").itemModelOrNull());

        for (var offer : offers) {
            assertEquals("blocks", offer.traderId(), offer.stableKey());
            assertEquals("fugu-lounge", offer.providerId(), offer.stableKey());
            assertEquals(1, offer.bundleAmount(), offer.stableKey());
            assertEquals(1, offer.maxOrderQty(), offer.stableKey());
            assertFalse(offer.instrumentOptionRequired(), offer.stableKey());
        }
    }

    @Test
    void lifeGameTableDisappearsWhenPublicPurchaseDisabledButOthersStay() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("lifegame.public-purchase-enabled", false);
        LoungeConfig locked = LoungeConfig.from(yaml);
        assertFalse(locked.lifeGamePublicPurchaseEnabled());

        LoungeEquipmentProvider provider = provider(locked, true);
        var keys = provider.catalogOffers().stream()
                .map(TraderEquipmentProvider.EquipmentOffer::stableKey)
                .toList();
        assertEquals(6, keys.size());
        assertFalse(keys.contains("EQ:fugu-lounge:life_game_table"));
        assertTrue(keys.contains("EQ:fugu-lounge:billiards"));

        var verdict = provider.checkEligibility(
                eligibility(UUID.randomUUID(), "EQ:fugu-lounge:life_game_table", ""));
        assertFalse(verdict.eligible());
        assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, verdict.rejectReasonOrNull());
    }

    @Test
    void defaultsEnableLifeGamePurchaseInCodeAndTemplateDefault() {
        assertTrue(LoungeConfig.DEFAULT_LIFE_GAME_PUBLIC_PURCHASE_ENABLED);
        assertTrue(LoungeConfig.defaults().lifeGamePublicPurchaseEnabled());
        // A config without the key inherits the new default (true); an explicit false is respected.
        assertTrue(LoungeConfig.from(new YamlConfiguration()).lifeGamePublicPurchaseEnabled());
    }

    @Test
    void gateClosedRejectsEveryPurchaseFailClosed() {
        LoungeEquipmentProvider provider = provider(LoungeConfig.defaults(), false);
        // Gate-3 P2 (design §2.1/§8.2): display and purchase judgement must agree — while the
        // legacy gate is closed the catalog itself is empty, not just ineligible.
        assertTrue(provider.catalogOffers().isEmpty());
        assertFalse(provider(LoungeConfig.defaults(), true).catalogOffers().isEmpty());
        for (LoungeType type : LoungeType.values()) {
            var verdict = provider.checkEligibility(
                    eligibility(UUID.randomUUID(), LoungeEquipmentProvider.stableKeyFor(type), ""));
            assertFalse(verdict.eligible(), type.name());
            assertEquals(
                    EquipmentRejectReason.PURCHASES_DISABLED, verdict.rejectReasonOrNull(), type.name());
        }
    }

    @Test
    void eligibilityRejectsUnknownSkuAndNonEmptyOptionAndSettlementBlock() {
        LoungeEquipmentProvider provider = provider(LoungeConfig.defaults(), true);
        UUID player = UUID.randomUUID();

        var unknown = provider.checkEligibility(
                eligibility(player, "EQ:fugu-lounge:nope", ""));
        assertFalse(unknown.eligible());
        assertEquals(EquipmentRejectReason.CONTRACT_VERSION_MISMATCH, unknown.rejectReasonOrNull());

        var option = provider.checkEligibility(
                eligibility(player, "EQ:fugu-lounge:billiards", "something"));
        assertFalse(option.eligible());
        assertEquals(EquipmentRejectReason.OPTION_ARG_MISMATCH, option.rejectReasonOrNull());

        assertTrue(provider.checkEligibility(
                        eligibility(player, "EQ:fugu-lounge:billiards", ""))
                .eligible());

        provider.setPurchaseBlockedCheck(id -> id.equals(player));
        var blocked = provider.checkEligibility(
                eligibility(player, "EQ:fugu-lounge:billiards", ""));
        assertFalse(blocked.eligible());
        assertEquals(EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT, blocked.rejectReasonOrNull());
    }

    @Test
    void buildUnitItemBytesRejectsUnknownSkuAndOptionBeforeTouchingItems() {
        LoungeEquipmentProvider provider = provider(LoungeConfig.defaults(), true);
        assertThrows(
                IllegalArgumentException.class,
                () -> provider.buildUnitItemBytes(
                        new TraderEquipmentProvider.BuildUnitItemRequest("EQ:fugu-lounge:nope", "")));
        assertThrows(
                IllegalArgumentException.class,
                () -> provider.buildUnitItemBytes(new TraderEquipmentProvider.BuildUnitItemRequest(
                        "EQ:fugu-lounge:billiards", "auto")));
    }

    @Test
    void stableKeyMappingRoundTripsEveryType() {
        for (LoungeType type : LoungeType.values()) {
            assertEquals(
                    "EQ:fugu-lounge:" + type.key(), LoungeEquipmentProvider.stableKeyFor(type));
            assertEquals(
                    type,
                    LoungeEquipmentProvider.typeForStableKey(LoungeEquipmentProvider.stableKeyFor(type))
                            .orElseThrow());
        }
        assertTrue(LoungeEquipmentProvider.typeForStableKey("EQ:fugu-potions:alchemy_cauldron").isEmpty());
        assertTrue(LoungeEquipmentProvider.typeForStableKey(null).isEmpty());
    }

    @Test
    void configuredPricesFlowIntoOffersInMinorUnits() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("prices.billiards-coins", 12345L);
        yaml.set("prices.darts-coins", 100L);
        LoungeConfig config = LoungeConfig.from(yaml);
        var offers = provider(config, true).catalogOffers();
        var billiards = offers.stream()
                .filter(o -> o.stableKey().equals("EQ:fugu-lounge:billiards"))
                .findFirst()
                .orElseThrow();
        var darts = offers.stream()
                .filter(o -> o.stableKey().equals("EQ:fugu-lounge:darts"))
                .findFirst()
                .orElseThrow();
        assertEquals(12345L * 100L, billiards.priceMinor());
        assertEquals(100L * 100L, darts.priceMinor());
        assertEquals(12345L * 100L, config.priceMinor(LoungeType.BILLIARDS));
    }

    @Test
    void installManagerBuildCommitRequestCarriesQuoteIdentityUnchanged() {
        UUID player = UUID.randomUUID();
        var pending = new LoungeInstallationManager.PendingQuote(
                "quote-123", player, LoungeType.BILLIARDS, "EQ:fugu-lounge:billiards",
                1_500_000L, 7L, 3L, 999_999L);
        var request = LoungeInstallationManager.buildCommitRequest(
                pending, 42L, new dev.fugu.contracts.control.ControlContext(
                        new dev.fugu.contracts.ids.DeploymentId("dep-1"), 1L));
        assertEquals(player, request.playerId());
        assertEquals("quote-123", request.quoteId());
        // The quote id doubles as the stable client request id (design §6.2).
        assertEquals("quote-123", request.orderOpId());
        assertEquals("", request.optionArg());
        assertEquals("lounge", request.surfaceId());
        assertEquals(1_500_000L, request.expectedPriceMinor());
        assertEquals(7L, request.catalogGeneration());
        assertEquals(3L, request.viewEpoch());
        assertEquals(42L, request.connectionEpoch());
    }

    // Regression: onEnable registers the provider while the gate is still closed, so the
    // villager registry snapshots an empty catalog. The async gate evaluation flipping
    // false -> true must trigger a re-registration (refresh callback) to expose the SKUs.
    @Test
    void legacyGateFalseToTrueTransitionFlipsCatalogZeroToSevenAndInvokesRefreshCallback() throws Exception {
        FuguLoungePlugin plugin = pluginStubWithoutServer();
        AtomicInteger refreshCalls = new AtomicInteger();
        plugin.equipmentProviderRefreshHookForTest = refreshCalls::incrementAndGet;
        LoungeEquipmentProvider provider =
                new LoungeEquipmentProvider(() -> LoungeConfig.defaults(), plugin::legacyPurchaseGateOpen);

        assertFalse(plugin.legacyPurchaseGateOpen());
        assertTrue(provider.catalogOffers().isEmpty());
        assertEquals(0, refreshCalls.get());

        // First determination that the gate is still closed needs no refresh.
        assertFalse(plugin.updateLegacyPurchaseGate(false));
        assertEquals(0, refreshCalls.get());
        assertTrue(provider.catalogOffers().isEmpty());

        assertTrue(plugin.updateLegacyPurchaseGate(true));
        assertEquals(1, refreshCalls.get());
        assertEquals(7, provider.catalogOffers().size());

        // Re-determining the same open value must not re-register again.
        assertFalse(plugin.updateLegacyPurchaseGate(true));
        assertEquals(1, refreshCalls.get());
        assertEquals(7, provider.catalogOffers().size());

        // Closing again refreshes and empties the catalog.
        assertTrue(plugin.updateLegacyPurchaseGate(false));
        assertEquals(2, refreshCalls.get());
        assertTrue(provider.catalogOffers().isEmpty());
    }

    @Test
    void legacyGateFalseToTrueTransitionFlipsCatalogZeroToSixWhenLifeGamePurchaseDisabled() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("lifegame.public-purchase-enabled", false);
        LoungeConfig locked = LoungeConfig.from(yaml);

        FuguLoungePlugin plugin = pluginStubWithoutServer();
        AtomicInteger refreshCalls = new AtomicInteger();
        plugin.equipmentProviderRefreshHookForTest = refreshCalls::incrementAndGet;
        LoungeEquipmentProvider provider =
                new LoungeEquipmentProvider(() -> locked, plugin::legacyPurchaseGateOpen);

        assertTrue(provider.catalogOffers().isEmpty());

        assertTrue(plugin.updateLegacyPurchaseGate(true));
        assertEquals(1, refreshCalls.get());

        var keys = provider.catalogOffers().stream()
                .map(TraderEquipmentProvider.EquipmentOffer::stableKey)
                .toList();
        assertEquals(6, keys.size());
        assertFalse(keys.contains("EQ:fugu-lounge:life_game_table"));
    }

    @Test
    void gateUpdateRefreshDecisionCoversTransitionsAndFirstDetermination() {
        // Value changes always refresh.
        assertTrue(FuguLoungePlugin.shouldRefreshEquipmentProviderOnGateUpdate(false, true, false));
        assertTrue(FuguLoungePlugin.shouldRefreshEquipmentProviderOnGateUpdate(false, true, true));
        assertTrue(FuguLoungePlugin.shouldRefreshEquipmentProviderOnGateUpdate(true, false, true));
        // First-ever determination to open refreshes even if the flag already read true.
        assertTrue(FuguLoungePlugin.shouldRefreshEquipmentProviderOnGateUpdate(true, true, false));
        // Steady states do not refresh.
        assertFalse(FuguLoungePlugin.shouldRefreshEquipmentProviderOnGateUpdate(true, true, true));
        assertFalse(FuguLoungePlugin.shouldRefreshEquipmentProviderOnGateUpdate(false, false, false));
        assertFalse(FuguLoungePlugin.shouldRefreshEquipmentProviderOnGateUpdate(false, false, true));
    }

    private static FuguLoungePlugin pluginStubWithoutServer() throws Exception {
        Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeType.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Method allocate = unsafeType.getMethod("allocateInstance", Class.class);
        // allocateInstance skips constructors/field initializers (JavaPlugin ctor needs a
        // server); updateLegacyPurchaseGate only touches primitive flags + the test hook.
        FuguLoungePlugin plugin =
                (FuguLoungePlugin) allocate.invoke(unsafe, FuguLoungePlugin.class);
        // Set the flag directly: setEnabled(true) would dispatch to FuguLoungePlugin.onEnable().
        Field enabled = org.bukkit.plugin.java.JavaPlugin.class.getDeclaredField("isEnabled");
        enabled.setAccessible(true);
        enabled.setBoolean(plugin, true);
        return plugin;
    }
}
