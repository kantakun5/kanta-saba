package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.villager.ShopWireCodec.BuyEntry;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * B-238 quote pre-issuance convergence (Wave C1a follow-up): equipment entries render with an
 * empty quote id until the durable quote resolves, then converge to purchasable entries.
 */
class ShopEquipmentQuotePreissueTest {

    private static TraderDefinition foodDef() {
        return new TraderDefinition(
                "food",
                "マロン",
                "食料品",
                "FARMER",
                "PLAINS",
                "food",
                1.0,
                false,
                false,
                true,
                List.of(),
                List.of(),
                List.of());
    }

    private static BuyEntry baseEntry() {
        return new BuyEntry(
                0,
                "fugu_cooking:stone_oven",
                "れんが石窯オーブン",
                "PAPER",
                1,
                80_000L,
                80_000L,
                "定価固定",
                9,
                9,
                0,
                3,
                true,
                0,
                false,
                true,
                List.of(),
                "food",
                "食料品 マロン",
                true);
    }

    @Test
    void targetsCoverFiveUtensilsOnlyWhenCookingShelfAvailable() {
        var targets = ShopCompanionBridge.equipmentQuoteTargetsFor(foodDef(), true);
        assertEquals(5, targets.size());
        assertTrue(
                targets.stream()
                        .allMatch(
                                t ->
                                        "fugu-cooking".equals(t.providerId())
                                                && "food".equals(t.traderId())
                                                && "".equals(t.optionArg())));
        assertTrue(
                targets.stream()
                        .anyMatch(t -> "EQ:fugu-cooking:stone_oven".equals(t.stableKey())));
        assertTrue(
                targets.stream()
                        .anyMatch(t -> "EQ:fugu-cooking:iron_skillet".equals(t.stableKey())));

        assertTrue(ShopCompanionBridge.equipmentQuoteTargetsFor(foodDef(), false).isEmpty());
        assertTrue(ShopCompanionBridge.equipmentQuoteTargetsFor(null, true).isEmpty());

        TraderDefinition noCooking =
                new TraderDefinition(
                        "general",
                        "ポッケ",
                        "旅商人",
                        "LEATHERWORKER",
                        "PLAINS",
                        "general",
                        1.2,
                        false,
                        false,
                        false,
                        List.of(),
                        List.of(),
                        List.of());
        assertTrue(ShopCompanionBridge.equipmentQuoteTargetsFor(noCooking, true).isEmpty());
    }

    @Test
    void quoteKeyBindsStableKeyOptionAndViewEpoch() {
        String key = ShopCompanionBridge.equipmentQuoteKey("EQ:fugu-cooking:stone_oven", "", 9L);
        assertEquals(key, ShopCompanionBridge.equipmentQuoteKey("EQ:fugu-cooking:stone_oven", "", 9L));
        assertFalse(
                key.equals(ShopCompanionBridge.equipmentQuoteKey("EQ:fugu-cooking:stone_oven", "", 10L)));
        assertFalse(
                key.equals(ShopCompanionBridge.equipmentQuoteKey("EQ:fugu-cooking:stone_oven", "x", 9L)));
    }

    @Test
    void dedupGateIssuesOnlyWhenUnlockedUncachedAndNotPending() {
        assertTrue(ShopCompanionBridge.shouldIssueEquipmentQuote(true, false, false));
        assertFalse(ShopCompanionBridge.shouldIssueEquipmentQuote(false, false, false));
        assertFalse(ShopCompanionBridge.shouldIssueEquipmentQuote(true, true, false));
        assertFalse(ShopCompanionBridge.shouldIssueEquipmentQuote(true, false, true));
        assertFalse(ShopCompanionBridge.shouldIssueEquipmentQuote(true, true, true));
    }

    @Test
    void appliedQuoteConvergesEntryToPurchasable() {
        var quote =
                TraderEquipmentService.EquipmentQuoteResult.ok(
                        "quote-1", 80_000L, 4L, 2L, 9L, "2026-12-15T00:01:00Z");
        BuyEntry applied =
                ShopCompanionBridge.applyEquipmentQuote(
                        baseEntry(), "EQ:fugu-cooking:stone_oven", "", 80_000L, 9L, true, quote);
        assertTrue(applied.equipment());
        assertEquals("EQ:fugu-cooking:stone_oven", applied.itemKey());
        assertEquals("quote-1", applied.quoteId());
        assertEquals(80_000L, applied.expectedPriceMinor());
        assertEquals(4L, applied.catalogGeneration());
        assertEquals(2L, applied.providerRegEpoch());
        assertEquals(9L, applied.viewEpoch());
        assertEquals("", applied.lockedReason());
    }

    @Test
    void unresolvedAndRejectedQuotesStayNonPurchasable() {
        BuyEntry pending =
                ShopCompanionBridge.applyEquipmentQuote(
                        baseEntry(), "EQ:fugu-cooking:stone_oven", "", 80_000L, 9L, true, null);
        assertEquals("", pending.quoteId());
        assertEquals("SERVER_CONTRACT_UNSUPPORTED", pending.lockedReason());

        var rejected =
                TraderEquipmentService.EquipmentQuoteResult.rejected(
                        EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT, 80_000L, 4L, 2L, 9L);
        BuyEntry appliedRejected =
                ShopCompanionBridge.applyEquipmentQuote(
                        baseEntry(), "EQ:fugu-cooking:stone_oven", "", 80_000L, 9L, true, rejected);
        assertEquals("", appliedRejected.quoteId());
        assertEquals("INELIGIBLE_OWNERSHIP_LIMIT", appliedRejected.lockedReason());
        assertEquals(80_000L, appliedRejected.expectedPriceMinor());
    }

    @Test
    void lockedTraderNeverExposesQuote() {
        var quote =
                TraderEquipmentService.EquipmentQuoteResult.ok(
                        "quote-1", 80_000L, 4L, 2L, 9L, "2026-12-15T00:01:00Z");
        BuyEntry applied =
                ShopCompanionBridge.applyEquipmentQuote(
                        baseEntry(), "EQ:fugu-cooking:stone_oven", "", 80_000L, 9L, false, quote);
        assertEquals("", applied.quoteId());
        assertEquals("TRADER_LOCKED", applied.lockedReason());
    }

    @Test
    void epochBoundCacheConvergesThenMissesAfterNavigation() {
        // Simulates ensureEquipmentState's cache: issue once per epoch, dedup while pending,
        // converge on completion, miss again after the view epoch bumps.
        Map<String, TraderEquipmentService.EquipmentQuoteResult> cache = new HashMap<>();
        Set<String> pending = new HashSet<>();
        String stableKey = "EQ:fugu-cooking:stone_oven";

        String key9 = ShopCompanionBridge.equipmentQuoteKey(stableKey, "", 9L);
        assertTrue(
                ShopCompanionBridge.shouldIssueEquipmentQuote(
                        true, cache.containsKey(key9), pending.contains(key9)));
        pending.add(key9);
        assertFalse(
                ShopCompanionBridge.shouldIssueEquipmentQuote(
                        true, cache.containsKey(key9), pending.contains(key9)));

        pending.remove(key9);
        cache.put(
                key9,
                TraderEquipmentService.EquipmentQuoteResult.ok(
                        "quote-9", 80_000L, 4L, 2L, 9L, "2026-12-15T00:01:00Z"));
        BuyEntry converged =
                ShopCompanionBridge.applyEquipmentQuote(
                        baseEntry(),
                        stableKey,
                        "",
                        80_000L,
                        9L,
                        true,
                        cache.get(ShopCompanionBridge.equipmentQuoteKey(stableKey, "", 9L)));
        assertEquals("quote-9", converged.quoteId());

        // After navigation (epoch 10) the epoch-9 quote no longer applies.
        BuyEntry stale =
                ShopCompanionBridge.applyEquipmentQuote(
                        baseEntry(),
                        stableKey,
                        "",
                        80_000L,
                        10L,
                        true,
                        cache.get(ShopCompanionBridge.equipmentQuoteKey(stableKey, "", 10L)));
        assertEquals("", stale.quoteId());
        assertEquals("SERVER_CONTRACT_UNSUPPORTED", stale.lockedReason());
        assertTrue(
                ShopCompanionBridge.shouldIssueEquipmentQuote(
                        true,
                        cache.containsKey(ShopCompanionBridge.equipmentQuoteKey(stableKey, "", 10L)),
                        pending.contains(ShopCompanionBridge.equipmentQuoteKey(stableKey, "", 10L))));
    }
}
