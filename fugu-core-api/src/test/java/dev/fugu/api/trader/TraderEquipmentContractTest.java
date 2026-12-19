package dev.fugu.api.trader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.PlayerId;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Pins the B-238 trader API contract (design §2.1, §3.2, §3.6, §6.1): exact reject-reason set,
 * quote/purchase result consistency, dummy-ledger capacity math, encounter-result rules, and
 * fail-closed defaults on an otherwise minimal {@link TraderStateService} implementation.
 */
class TraderEquipmentContractTest {

    private static final ControlContext CTX = new ControlContext(new DeploymentId("dep-1"), 1L);

    @Test
    void rejectReasonsAreExactlyTheTenWireCodes() {
        assertEquals(10, EquipmentRejectReason.values().length);
        assertEquals(
                EquipmentRejectReason.EXISTING_ORDER_CONFLICT,
                EquipmentRejectReason.valueOf("EXISTING_ORDER_CONFLICT"));
        assertEquals(
                EquipmentRejectReason.CONTRACT_VERSION_MISMATCH,
                EquipmentRejectReason.valueOf("CONTRACT_VERSION_MISMATCH"));
        assertEquals(
                EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED,
                EquipmentRejectReason.valueOf("SERVER_CONTRACT_UNSUPPORTED"));
        assertEquals(
                EquipmentRejectReason.QUOTE_REQUIRED_OR_EXPIRED,
                EquipmentRejectReason.valueOf("QUOTE_REQUIRED_OR_EXPIRED"));
        assertEquals(
                EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH,
                EquipmentRejectReason.valueOf("PRICE_OR_GENERATION_MISMATCH"));
        assertEquals(
                EquipmentRejectReason.OPTION_ARG_MISMATCH,
                EquipmentRejectReason.valueOf("OPTION_ARG_MISMATCH"));
        assertEquals(EquipmentRejectReason.TRADER_LOCKED, EquipmentRejectReason.valueOf("TRADER_LOCKED"));
        assertEquals(
                EquipmentRejectReason.PURCHASES_DISABLED,
                EquipmentRejectReason.valueOf("PURCHASES_DISABLED"));
        assertEquals(
                EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT,
                EquipmentRejectReason.valueOf("INELIGIBLE_OWNERSHIP_LIMIT"));
        assertEquals(
                EquipmentRejectReason.INSUFFICIENT_FUNDS,
                EquipmentRejectReason.valueOf("INSUFFICIENT_FUNDS"));
    }

    @Test
    void quoteAndPurchaseResultsEnforceOkReasonConsistency() {
        TraderEquipmentService.EquipmentQuoteResult ok =
                TraderEquipmentService.EquipmentQuoteResult.ok("q1", 500_000L, 3L, 4L, 5L, "2026-12-13T00:01:00Z");
        assertTrue(ok.ok());
        assertEquals("q1", ok.quoteIdOrNull());
        TraderEquipmentService.EquipmentQuoteResult rejected =
                TraderEquipmentService.EquipmentQuoteResult.rejected(
                        EquipmentRejectReason.TRADER_LOCKED, 0L, 3L, 4L, 5L);
        assertFalse(rejected.ok());
        assertEquals(EquipmentRejectReason.TRADER_LOCKED, rejected.rejectReasonOrNull());
        assertThrows(
                IllegalArgumentException.class,
                () -> new TraderEquipmentService.EquipmentQuoteResult(
                        true, EquipmentRejectReason.TRADER_LOCKED, "q", 1L, 1L, 1L, 1L, "x"));
        assertThrows(
                IllegalArgumentException.class,
                () -> new TraderEquipmentService.EquipmentQuoteResult(
                        false, null, null, 1L, 1L, 1L, 1L, null));

        TraderEquipmentService.EquipmentPurchaseResult purchased =
                TraderEquipmentService.EquipmentPurchaseResult.ok("order-1", "op-1", "ent-1", "COMPLETED");
        assertTrue(purchased.ok());
        assertEquals("ent-1", purchased.entitlementIdOrNull());
        assertThrows(
                IllegalArgumentException.class,
                () -> TraderEquipmentService.EquipmentPurchaseResult.ok("o", "op", "e", " "));
        assertThrows(
                IllegalArgumentException.class,
                () -> new TraderEquipmentService.EquipmentPurchaseResult(
                        false, null, null, null, null, "REJECTED"));
    }

    @Test
    void equipmentOfferEnforcesBundleAndPriceCeiling() {
        TraderEquipmentProvider.EquipmentOffer offer =
                new TraderEquipmentProvider.EquipmentOffer(
                        "EQ:fugu-lounge:billiards", "blocks", "fugu-lounge",
                        TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR, 1, 1,
                        "minecraft:dark_oak_slab", "fugu_lounge:billiard_item", false);
        assertEquals(1_000_000_000L, offer.priceMinor());
        assertThrows(
                IllegalArgumentException.class,
                () -> new TraderEquipmentProvider.EquipmentOffer(
                        "EQ:x", "blocks", "fugu-lounge", 0L, 1, 1, "minecraft:paper", null, false));
        assertThrows(
                IllegalArgumentException.class,
                () -> new TraderEquipmentProvider.EquipmentOffer(
                        "EQ:x", "blocks", "fugu-lounge", 100L, 2, 1, "minecraft:paper", null, false));
        assertThrows(
                IllegalArgumentException.class,
                () -> new TraderEquipmentProvider.EquipmentOffer(
                        "EQ:x", "blocks", "fugu-lounge",
                        TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR + 1L, 1, 1,
                        "minecraft:paper", null, false));
    }

    @Test
    void eligibilityResultEnforcesConsistency() {
        assertTrue(TraderEquipmentProvider.EligibilityResult.ok().eligible());
        TraderEquipmentProvider.EligibilityResult rejected = TraderEquipmentProvider.EligibilityResult.rejected(
                EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT, "at cap");
        assertFalse(rejected.eligible());
        assertThrows(
                IllegalArgumentException.class,
                () -> new TraderEquipmentProvider.EligibilityResult(
                        true, EquipmentRejectReason.TRADER_LOCKED, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new TraderEquipmentProvider.EligibilityResult(false, null, "x"));
    }

    @Test
    void dummyLedgerCapacityMathMatchesDesignUnionRule() {
        TrainingDummyLedgerService.PlacedDummySnapshot one =
                new TrainingDummyLedgerService.PlacedDummySnapshot(true, false, Set.of("order:a"));
        assertTrue(one.hasCapacityForNewDummy(2));
        assertFalse(one.hasCapacityForNewDummy(1));
        // Phase C adds the current order instead of a second +1 (design §2.1).
        assertTrue(one.hasCapacityIncludingOrder("b", 2));
        assertFalse(one.hasCapacityIncludingOrder("b", 1));
        // The same order already in the union needs no extra slot.
        assertTrue(one.hasCapacityIncludingOrder("a", 1));

        TrainingDummyLedgerService.PlacedDummySnapshot pending =
                new TrainingDummyLedgerService.PlacedDummySnapshot(true, true, Set.of());
        assertFalse(pending.hasCapacityForNewDummy(2));
        assertFalse(pending.hasCapacityIncludingOrder("b", 2));
        assertFalse(TrainingDummyLedgerService.PlacedDummySnapshot.unavailable().hasCapacityForNewDummy(2));

        var mutable = new java.util.HashSet<>(Set.of("order:a"));
        TrainingDummyLedgerService.PlacedDummySnapshot snapshot =
                new TrainingDummyLedgerService.PlacedDummySnapshot(true, false, mutable);
        mutable.clear();
        assertEquals(1, snapshot.activeOriginKeys().size());
        assertThrows(
                UnsupportedOperationException.class, () -> snapshot.activeOriginKeys().add("order:b"));
    }

    @Test
    void encounterUnlockResultsSeparateNewAlreadyAndStale() {
        TraderStateService.UnlockTraderResult newly =
                TraderStateService.UnlockTraderResult.ok("enc-1", TraderStateService.EncounterOutcome.NEWLY_UNLOCKED);
        assertTrue(newly.newlyUnlocked());
        TraderStateService.UnlockTraderResult stale = TraderStateService.UnlockTraderResult.ok(
                "enc-2", TraderStateService.EncounterOutcome.REJECTED_STALE_PRECONDITION);
        assertTrue(stale.errorCode().isOk());
        assertFalse(stale.newlyUnlocked());
        TraderStateService.UnlockTraderResult conflict = TraderStateService.UnlockTraderResult.conflict("enc-3");
        assertEquals(FuguErrorCode.IDEMPOTENCY_CONFLICT, conflict.errorCode());
        assertEquals(null, conflict.outcomeOrNull());
        assertThrows(
                IllegalArgumentException.class,
                () -> new TraderStateService.UnlockTraderResult(FuguErrorCode.OK, "enc-4", null));
    }

    @Test
    void shopViewSnapshotHelpersAndImmutability() {
        TraderStateService.ShopViewSnapshot snapshot =
                new TraderStateService.ShopViewSnapshot(
                        new PlayerId("player-1"),
                        "2026-12-13",
                        7L,
                        9L,
                        Set.of("blocks"),
                        Map.of("blocks", new TraderStateService.State(3, null, null, null)),
                        Map.of("blocks|EQ:fugu-lounge:darts", 2),
                        Map.of("blocks|EQ:fugu-lounge:darts", 5));
        assertTrue(snapshot.isUnlocked("blocks"));
        assertFalse(snapshot.isUnlocked("food"));
        assertEquals(3, snapshot.stateOrEmpty("blocks").reputation());
        assertEquals(0, snapshot.stateOrEmpty("food").reputation());
        assertEquals(2, snapshot.purchasedCount("blocks", "EQ:fugu-lounge:darts"));
        assertEquals(5, snapshot.globalUsedCount("blocks", "EQ:fugu-lounge:darts"));
        assertEquals(0, snapshot.purchasedCount("blocks", "EQ:missing"));
    }

    @Test
    void traderEquipmentServiceDefaultsFailClosed() {
        TraderEquipmentService service = new TraderEquipmentService() {};
        assertThrows(UnsupportedOperationException.class, () -> service.invalidateCatalogForProvider("fugu-lounge"));
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.createEquipmentQuoteAsync(
                        new TraderEquipmentService.EquipmentQuoteRequest(
                                UUID.randomUUID(), "fugu-lounge", "EQ:fugu-lounge:darts", "", "shop", 1L, 1L, CTX)));
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.commitEquipmentPurchaseAsync(
                        new TraderEquipmentService.EquipmentPurchaseRequest(
                                UUID.randomUUID(), "q1", "op-1", "", "shop", 500_000L, 1L, 1L, 1L, CTX)));
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.listInFlightDummyOrderOriginKeysAsync(UUID.randomUUID()));
    }

    @Test
    void traderStateAsyncDefaultsThrowOnMinimalImplementation() {
        TraderStateService service = new MinimalTraderState();
        PlayerId player = new PlayerId("player-1");
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.loadShopViewSnapshotAsync(player, "2026-12-13", Set.of(), Map.of(), 1L, 1L));
        assertThrows(UnsupportedOperationException.class, () -> service.isUnlockedAsync(player, "blocks"));
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.unlockTraderAsync(
                        new TraderStateService.UnlockTraderRequest(
                                "enc-1", player, "blocks", "npc-1", 1L, 1L, "f".repeat(64))));
        assertThrows(
                UnsupportedOperationException.class,
                () -> service.findEncounterResultAsync("enc-1", "f".repeat(64)));
    }

    /** Only the pre-B-238 abstract surface; B-238 async additions must stay default-throwing. */
    private static final class MinimalTraderState implements TraderStateService {
        @Override
        public State get(PlayerId playerId, String traderId) {
            return new State(0, null, null, null);
        }

        @Override
        public int addReputation(PlayerId playerId, String traderId, int delta, Instant nowUtc) {
            return 0;
        }

        @Override
        public boolean completeDelivery(
                PlayerId playerId, String traderId, String periodId, String orderKey, Instant nowUtc) {
            return false;
        }

        @Override
        public int purchased(PlayerId playerId, String traderId, String itemKey, String periodId) {
            return 0;
        }

        @Override
        public boolean tryRecordPurchase(
                PlayerId playerId, String traderId, String itemKey, String periodId, int limit, Instant nowUtc) {
            return false;
        }

        @Override
        public void reset(PlayerId playerId, String traderId) {}
    }
}
