package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R4-P0-02 crash boundaries and R4-P1-01 corrupt retention for the reconciliation engine:
 * priorClaimed short-circuiting, flush-before-queue-advance, NO_SPACE retention without ground
 * drops, CORRUPT_PAYLOAD retention, and a real YAML restart cycle.
 */
final class RaidRecoveryReconcilerTest {
    private static final Logger LOGGER = Logger.getLogger("RaidRecoveryReconcilerTest");
    private static final UUID PLAYER =
            UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final String KEY = "raid:p4:run-1:" + PLAYER + ":extract:slot41";
    private static final RaidRecoveryReconciler.CountAdjuster ADJUST =
            (b64, newCount) -> b64 + "|" + newCount;

    static {
        LOGGER.setLevel(Level.OFF);
    }

    private static RaidRecoveryStore.StoredPendingItem item(
            String key, String b64, int count, boolean outcomeUnknown, int remSeq) {
        return new RaidRecoveryStore.StoredPendingItem(
                key, b64, count, outcomeUnknown, false, remSeq);
    }

    private static RaidRecoveryStore.StoredPendingItem item(
            String key, int count, boolean outcomeUnknown) {
        return item(key, "payload:" + key, count, outcomeUnknown, 0);
    }

    private static final class Ledger implements RaidRecoveryReconciler.ClaimLedger {
        private final Map<String, Integer> claimed = new LinkedHashMap<>();
        private final List<String> lookups = new ArrayList<>();

        @Override
        public int claimedAmount(String idempotencyKey) {
            lookups.add(idempotencyKey);
            return claimed.getOrDefault(idempotencyKey, 0);
        }

        @Override
        public void recordClaimed(String idempotencyKey, int addedAmount) {
            // Matches RaidLootTag.recordClaimedRecoveryAmount: replace, never accumulate.
            if (addedAmount > 0) {
                claimed.put(idempotencyKey, addedAmount);
            }
        }
    }

    private static final class Replay implements RaidRecoveryReconciler.MailReplayGateway {
        private final RaidMailboxFallback.DeliveryOutcome outcome;
        private final Map<String, Integer> granted = new LinkedHashMap<>();
        private final List<String> keys = new ArrayList<>();

        private Replay(RaidMailboxFallback.DeliveryOutcome outcome) {
            this.outcome = outcome;
        }

        @Override
        public RaidMailboxFallback.DeliveryOutcome send(
                String idempotencyKey, String itemB64, int count) {
            keys.add(idempotencyKey);
            if (outcome == RaidMailboxFallback.DeliveryOutcome.DELIVERED) {
                granted.putIfAbsent(idempotencyKey, count);
            }
            return outcome;
        }

        private int deliveredUnits() {
            return granted.values().stream().mapToInt(Integer::intValue).sum();
        }
    }

    private static final class Put implements RaidRecoveryReconciler.InventoryPutHandler {
        private final List<RaidRecoveryStore.StoredPendingItem> calls = new ArrayList<>();
        private final List<RaidRecoveryReconciler.PutResult> results = new ArrayList<>();
        private int index;

        private Put() {}

        private Put(List<RaidRecoveryReconciler.PutResult> results) {
            this.results.addAll(results);
        }

        @Override
        public RaidRecoveryReconciler.PutResult tryPut(
                RaidRecoveryStore.StoredPendingItem item) {
            calls.add(item);
            if (index < results.size()) {
                return results.get(index++);
            }
            return RaidRecoveryReconciler.PutResult.addedAll(item.count());
        }
    }

    private static final class Flush implements RaidRecoveryReconciler.StateFlusher {
        private final boolean result;
        private int calls;

        private Flush(boolean result) {
            this.result = result;
        }

        @Override
        public boolean flush() {
            calls++;
            return result;
        }
    }

    @Test
    void deliveredUnknownReplayRemovesWithoutInventoryPutOrFlush() {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 3, true);
        Replay replay =
                new Replay(RaidMailboxFallback.DeliveryOutcome.DELIVERED);
        Put put = new Put();
        Ledger ledger = new Ledger();
        Flush flush = new Flush(true);

        RaidRecoveryReconciler.ReconcileResult result =
                RaidRecoveryReconciler.reconcile(
                        List.of(original), replay, put, ledger, flush, ADJUST);

        assertTrue(result.remainingItems().isEmpty());
        assertEquals(1, result.deliveredByMailCount());
        assertEquals(0, result.addedToInventoryCount());
        assertEquals(0, put.calls.size());
        assertEquals(0, flush.calls);
        assertTrue(ledger.claimed.isEmpty());
    }

    @Test
    void coreUnavailableKeepsUnknownItemWithSameKeyAndPayload() {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 3, true);
        Replay replay =
                new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE);
        Put put = new Put();
        Ledger ledger = new Ledger();
        Flush flush = new Flush(true);

        RaidRecoveryReconciler.ReconcileResult result =
                RaidRecoveryReconciler.reconcile(
                        List.of(original), replay, put, ledger, flush, ADJUST);

        assertEquals(List.of(original), result.remainingItems());
        assertEquals(1, result.retainedUnknownCount());
        assertEquals(0, put.calls.size());
        assertEquals(0, flush.calls);
        assertEquals(KEY, result.remainingItems().get(0).idempotencyKey());
        assertEquals(original.itemB64(), result.remainingItems().get(0).itemB64());
        assertEquals(3, result.remainingItems().get(0).count());
        assertTrue(result.remainingItems().get(0).outcomeUnknown());
    }

    @Test
    void unresolvedUnknownOutcomeStaysUnknownWithoutInventory() {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 3, true);
        Replay replay =
                new Replay(RaidMailboxFallback.DeliveryOutcome.OUTCOME_UNKNOWN);
        Put put = new Put();
        Ledger ledger = new Ledger();
        Flush flush = new Flush(true);

        RaidRecoveryReconciler.ReconcileResult result =
                RaidRecoveryReconciler.reconcile(
                        List.of(original), replay, put, ledger, flush, ADJUST);

        assertEquals(List.of(original), result.remainingItems());
        assertEquals(1, result.retainedUnknownCount());
        assertEquals(0, put.calls.size());
        assertEquals(0, flush.calls);
    }

    @Test
    void unknownOutcomeResolutionBySameKeyReplayExplicitRejectionAndRetainedUnknowns() {
        // B-230 §3.3: a previously unknown entry is resolved by the same-key replay.
        // EXPLICIT_REJECTED on the same key excludes a delayed success (confirmed non-payment)
        // and proceeds to inventory with the SAME key (never a freshly minted id), while
        // CORE_UNAVAILABLE / OUTCOME_UNKNOWN / null retain the unknown entry unchanged.
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 3, true);

        // Explicit rejection -> inventory return, unknown flag cleared, same key/payload.
        {
            Replay replay = new Replay(RaidMailboxFallback.DeliveryOutcome.EXPLICIT_REJECTED);
            Put put = new Put();
            Ledger ledger = new Ledger();
            Flush flush = new Flush(true);
            RaidRecoveryReconciler.ReconcileResult result =
                    RaidRecoveryReconciler.reconcile(
                            List.of(original), replay, put, ledger, flush, ADJUST);
            assertTrue(result.remainingItems().isEmpty(), "explicit rejection resolves to inventory");
            assertEquals(1, result.addedToInventoryCount());
            assertEquals(0, result.retainedUnknownCount());
            assertEquals(1, put.calls.size());
            assertEquals(KEY, put.calls.get(0).idempotencyKey(), "same key, never reissued");
            assertEquals(original.itemB64(), put.calls.get(0).itemB64());
            assertFalse(put.calls.get(0).outcomeUnknown());
            assertEquals(3, ledger.claimed.get(KEY));
            assertEquals(1, flush.calls);
        }

        // Still-indeterminate outcomes retain the unknown entry verbatim.
        for (RaidMailboxFallback.DeliveryOutcome outcome : new RaidMailboxFallback.DeliveryOutcome[] {
            RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE,
            RaidMailboxFallback.DeliveryOutcome.OUTCOME_UNKNOWN,
            null
        }) {
            Replay replay = new Replay(outcome);
            Put put = new Put();
            Ledger ledger = new Ledger();
            Flush flush = new Flush(true);

            RaidRecoveryReconciler.ReconcileResult result =
                    RaidRecoveryReconciler.reconcile(
                            List.of(original), replay, put, ledger, flush, ADJUST);

            assertEquals(List.of(original), result.remainingItems(), "outcome=" + outcome);
            assertEquals(1, result.retainedUnknownCount(), "outcome=" + outcome);
            assertTrue(result.hasRetainedUnknown());
            assertTrue(result.requiresPlayerNotification());
            assertEquals(0, result.addedToInventoryCount());
            assertEquals(0, result.deliveredByMailCount());
            assertTrue(put.calls.isEmpty(), "indeterminate outcome must never touch inventory");
            assertEquals(0, flush.calls);
            assertTrue(ledger.claimed.isEmpty());
            assertEquals(KEY, result.remainingItems().get(0).idempotencyKey());
            assertEquals(original.itemB64(), result.remainingItems().get(0).itemB64());
            assertEquals(3, result.remainingItems().get(0).count());
            assertTrue(result.remainingItems().get(0).outcomeUnknown());
        }

        // Only when Core finally confirms DELIVERED on replay is the item cleared (exactly 1x grant).
        Replay confirmed = new Replay(RaidMailboxFallback.DeliveryOutcome.DELIVERED);
        Put putAfter = new Put();
        Flush flushAfter = new Flush(true);
        RaidRecoveryReconciler.ReconcileResult cleared =
                RaidRecoveryReconciler.reconcile(
                        List.of(original), confirmed, putAfter, new Ledger(), flushAfter, ADJUST);

        assertTrue(cleared.remainingItems().isEmpty());
        assertEquals(1, cleared.deliveredByMailCount());
        assertEquals(0, cleared.addedToInventoryCount());
        assertTrue(putAfter.calls.isEmpty());
        assertEquals(0, flushAfter.calls);
        assertEquals(3, confirmed.deliveredUnits());
    }

    @Test
    void authoritativeInquiryOverridesReplayClassificationForUnknownEntries() {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 3, true);

        // Delayed success: replay says EXPLICIT_REJECTED but the authoritative inquiry says
        // COMMITTED -> drop as delivered, never inventory-return (no double grant).
        {
            Put put = new Put();
            RaidRecoveryReconciler.ReconcileResult result =
                    RaidRecoveryReconciler.reconcile(
                            List.of(original),
                            new Replay(RaidMailboxFallback.DeliveryOutcome.EXPLICIT_REJECTED),
                            put,
                            new Ledger(),
                            new Flush(true),
                            ADJUST,
                            (key, b64, count) -> RaidRecoveryReconciler.InquiryOutcome.COMMITTED);
            assertTrue(result.remainingItems().isEmpty());
            assertEquals(1, result.deliveredByMailCount());
            assertEquals(0, result.addedToInventoryCount());
            assertTrue(put.calls.isEmpty());
        }

        // Confirmed non-payment: replay is still OUTCOME_UNKNOWN but the inquiry confirms
        // NOT_COMMITTED -> inventory return is allowed (same key).
        {
            Put put = new Put();
            RaidRecoveryReconciler.ReconcileResult result =
                    RaidRecoveryReconciler.reconcile(
                            List.of(original),
                            new Replay(RaidMailboxFallback.DeliveryOutcome.OUTCOME_UNKNOWN),
                            put,
                            new Ledger(),
                            new Flush(true),
                            ADJUST,
                            (key, b64, count) ->
                                    RaidRecoveryReconciler.InquiryOutcome.NOT_COMMITTED_CONFIRMED);
            assertTrue(result.remainingItems().isEmpty());
            assertEquals(1, result.addedToInventoryCount());
            assertEquals(0, result.retainedUnknownCount());
            assertEquals(1, put.calls.size());
            assertEquals(KEY, put.calls.get(0).idempotencyKey());
            assertFalse(put.calls.get(0).outcomeUnknown());
        }

        // Inquiry failure (UNKNOWN) retains even when the replay explicitly rejected.
        for (RaidRecoveryReconciler.OutcomeInquirer inquirer :
                List.<RaidRecoveryReconciler.OutcomeInquirer>of(
                        (key, b64, count) -> RaidRecoveryReconciler.InquiryOutcome.UNKNOWN,
                        (key, b64, count) -> {
                            throw new IllegalStateException("inquiry down");
                        })) {
            Put put = new Put();
            RaidRecoveryReconciler.ReconcileResult result =
                    RaidRecoveryReconciler.reconcile(
                            List.of(original),
                            new Replay(RaidMailboxFallback.DeliveryOutcome.EXPLICIT_REJECTED),
                            put,
                            new Ledger(),
                            new Flush(true),
                            ADJUST,
                            inquirer);
            assertEquals(List.of(original), result.remainingItems());
            assertEquals(1, result.retainedUnknownCount());
            assertTrue(put.calls.isEmpty());
        }
    }

    @Test
    void timeoutRetentionPlanIsDeterministicFloorAndIncludesBossTomes() {
        List<RaidRecoveryReconciler.RetentionUnit> units =
                List.of(
                        new RaidRecoveryReconciler.RetentionUnit("loot-a", 3, true),
                        new RaidRecoveryReconciler.RetentionUnit("loot-b", 3, true),
                        // Temporarily held boss tome: eligible for the same 50% draw.
                        new RaidRecoveryReconciler.RetentionUnit("bosstome-0", 1, true),
                        new RaidRecoveryReconciler.RetentionUnit("bosstome-1", 1, true),
                        // Self-owned gear: always kept in full, never drawn.
                        new RaidRecoveryReconciler.RetentionUnit("self-sword", 1, false));

        RaidRecoveryReconciler.TimeoutRetentionPlan first =
                RaidRecoveryReconciler.planTimeoutRetention(
                        "run-1", PLAYER, "timeout", units, 0.5, new java.util.Random(42L));
        RaidRecoveryReconciler.TimeoutRetentionPlan second =
                RaidRecoveryReconciler.planTimeoutRetention(
                        "run-1", PLAYER, "timeout", units, 0.5, new java.util.Random(42L));

        assertEquals(first, second, "same seed must draw the same plan");
        assertEquals(8, first.totalEligibleUnits(), "loot 6 + boss tomes 2 are eligible");
        assertEquals(4, first.keptEligibleUnits(), "floor(8 * 0.5) == 4");
        assertEquals(4, first.lostEligibleUnits());
        assertEquals(1, first.keptFor("self-sword"), "self-owned gear is never lost to the draw");
        int keptEligible =
                first.keptFor("loot-a")
                        + first.keptFor("loot-b")
                        + first.keptFor("bosstome-0")
                        + first.keptFor("bosstome-1");
        assertEquals(4, keptEligible);
        assertEquals(
                RaidRecoveryReconciler.buildTimeoutSettlementId("run-1", PLAYER, "timeout"),
                first.settlementId());
    }

    @Test
    void timeoutRetentionPlanOnceNeverRedrawsAndFailsClosedWhenUnpersistable() {
        List<RaidRecoveryReconciler.RetentionUnit> units =
                List.of(new RaidRecoveryReconciler.RetentionUnit("loot-a", 4, true));
        String settlementId =
                RaidRecoveryReconciler.buildTimeoutSettlementId("run-1", PLAYER, "timeout");
        RaidRecoveryReconciler.InMemoryRetentionDecisionStore store =
                new RaidRecoveryReconciler.InMemoryRetentionDecisionStore();

        RaidRecoveryReconciler.TimeoutRetentionPlan first =
                RaidRecoveryReconciler.planTimeoutRetentionOnce(
                        settlementId, units, 0.5, new java.util.Random(1L), store);
        // A later call (re-login/restart path) with a different seed must reuse the stored plan.
        RaidRecoveryReconciler.TimeoutRetentionPlan again =
                RaidRecoveryReconciler.planTimeoutRetentionOnce(
                        settlementId, units, 0.5, new java.util.Random(999L), store);
        assertEquals(first, again, "stored plan must be reused verbatim, never re-drawn");

        RaidRecoveryReconciler.RetentionDecisionStore failing =
                new RaidRecoveryReconciler.RetentionDecisionStore() {
                    @Override
                    public java.util.Optional<RaidRecoveryReconciler.TimeoutRetentionPlan> find(
                            String id) {
                        return java.util.Optional.empty();
                    }

                    @Override
                    public boolean saveIfAbsent(RaidRecoveryReconciler.TimeoutRetentionPlan plan) {
                        return false;
                    }
                };
        try {
            RaidRecoveryReconciler.planTimeoutRetentionOnce(
                    settlementId, units, 0.5, new java.util.Random(1L), failing);
            throw new AssertionError("unpersistable draw must fail closed");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("abort"));
        }
    }

    @Test
    void explicitRejectionWithKnownUncommittedFallsBackToInventoryAndFlushes() {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 3, false);
        Replay replay = new Replay(RaidMailboxFallback.DeliveryOutcome.EXPLICIT_REJECTED);
        Put put = new Put();
        Ledger ledger = new Ledger();
        Flush flush = new Flush(true);

        RaidRecoveryReconciler.ReconcileResult result =
                RaidRecoveryReconciler.reconcile(
                        List.of(original), replay, put, ledger, flush, ADJUST);

        assertTrue(result.remainingItems().isEmpty());
        assertEquals(1, result.addedToInventoryCount());
        assertEquals(1, flush.calls);
        assertEquals(1, put.calls.size());
        assertFalse(put.calls.get(0).outcomeUnknown());
        assertEquals(KEY, put.calls.get(0).idempotencyKey());
        assertEquals(3, ledger.claimed.get(KEY));
    }

    @Test
    void partialAddsRem1ThenRem2WithoutReusingTheOldKey() {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 10, false);
        RaidRecoveryStore.StoredPendingItem remainder1 =
                item(KEY, "UkVNMQ==", 4, false, 0);
        RaidRecoveryStore.StoredPendingItem remainder2 =
                item(KEY, "UkVNMg==", 2, false, 0);
        Replay replay =
                new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE);
        Put put =
                new Put(
                        List.of(
                                RaidRecoveryReconciler.PutResult.partial(6, remainder1),
                                RaidRecoveryReconciler.PutResult.partial(2, remainder2)));
        Ledger ledger = new Ledger();
        Flush flush = new Flush(true);

        RaidRecoveryReconciler.ReconcileResult first =
                RaidRecoveryReconciler.reconcile(
                        List.of(original), replay, put, ledger, flush, ADJUST);
        assertEquals(1, first.remainingItems().size());
        RaidRecoveryStore.StoredPendingItem firstRemainder = first.remainingItems().get(0);
        assertEquals(KEY + ":rem1", firstRemainder.idempotencyKey());
        assertEquals("UkVNMQ==", firstRemainder.itemB64());
        assertEquals(4, firstRemainder.count());
        assertEquals(1, firstRemainder.remSeq());
        assertFalse(firstRemainder.outcomeUnknown());
        assertEquals(6, ledger.claimed.get(KEY));
        assertEquals(1, flush.calls);
        assertNotEquals(original.idempotencyKey(), firstRemainder.idempotencyKey());

        RaidRecoveryReconciler.ReconcileResult second =
                RaidRecoveryReconciler.reconcile(
                        first.remainingItems(), replay, put, ledger, flush, ADJUST);
        assertEquals(1, second.remainingItems().size());
        RaidRecoveryStore.StoredPendingItem secondRemainder = second.remainingItems().get(0);
        assertEquals(KEY + ":rem2", secondRemainder.idempotencyKey());
        assertEquals("UkVNMg==", secondRemainder.itemB64());
        assertEquals(2, secondRemainder.count());
        assertEquals(2, secondRemainder.remSeq());
        assertEquals(2, ledger.claimed.get(KEY + ":rem1"));
    }

    private static int pendingUnits(List<RaidRecoveryStore.StoredPendingItem> items) {
        return items.stream().mapToInt(RaidRecoveryStore.StoredPendingItem::count).sum();
    }

    private static RaidRecoveryStore.StoredRecoveryEntry recoveryEntry(
            List<RaidRecoveryStore.StoredPendingItem> items) {
        return new RaidRecoveryStore.StoredRecoveryEntry(
                PLAYER, "world", 0.0, 64.0, 0.0, 0.0f, 0.0f, "run-1", items);
    }

    @Test
    void crashPoint1FlushFailureRetainsQueueAndRecoversExactlyOnce(@TempDir Path tempDir) {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 5, false);
        AtomicInteger transientInventory = new AtomicInteger();
        AtomicInteger puts = new AtomicInteger();
        Ledger crashedLedger = new Ledger();
        Flush failedFlush = new Flush(false);
        RaidRecoveryReconciler.InventoryPutHandler firstPut =
                item -> {
                    puts.incrementAndGet();
                    transientInventory.addAndGet(item.count());
                    return RaidRecoveryReconciler.PutResult.addedAll(item.count());
                };

        RaidRecoveryReconciler.ReconcileResult crashed =
                RaidRecoveryReconciler.reconcile(
                        List.of(original),
                        new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        firstPut,
                        crashedLedger,
                        failedFlush,
                        ADJUST);

        assertEquals(List.of(original), crashed.remainingItems());
        assertEquals(0, crashed.addedToInventoryCount());
        assertEquals(1, puts.get());
        assertEquals(1, failedFlush.calls);
        assertEquals(5, transientInventory.get(), "the in-memory add happened before the crash");
        assertEquals(5, crashedLedger.claimed.get(KEY));

        // Crash before saveData: both the in-memory inventory and the PDC ledger are lost.
        transientInventory.set(0);
        Path file = tempDir.resolve("pending-recoveries.yml");
        assertTrue(
                new RaidRecoveryStore(file, LOGGER)
                        .save(Map.of(PLAYER, recoveryEntry(crashed.remainingItems()))));
        List<RaidRecoveryStore.StoredPendingItem> restartedItems =
                new RaidRecoveryStore(file, LOGGER).load().get(PLAYER).items();
        assertEquals(List.of(original), restartedItems, "the queued item survives the restart");
        Ledger restartedLedger = new Ledger();
        Flush flush = new Flush(true);
        AtomicInteger recoveredInventory = new AtomicInteger();
        AtomicInteger recoveredPuts = new AtomicInteger();
        RaidRecoveryReconciler.InventoryPutHandler restartedPut =
                item -> {
                    recoveredPuts.incrementAndGet();
                    recoveredInventory.addAndGet(item.count());
                    return RaidRecoveryReconciler.PutResult.addedAll(item.count());
                };

        RaidRecoveryReconciler.ReconcileResult recovered =
                RaidRecoveryReconciler.reconcile(
                        restartedItems,
                        new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        restartedPut,
                        restartedLedger,
                        flush,
                        ADJUST);

        assertTrue(recovered.remainingItems().isEmpty());
        assertEquals(1, recovered.addedToInventoryCount());
        assertEquals(1, recoveredPuts.get());
        assertEquals(5, recoveredInventory.get(), "exactly 1x, no loss and no duplicate");
    }

    @Test
    void crashPoint2PriorClaimedShortCircuitsBothOfflineAndOnlineCore() {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 5, false);
        Ledger ledger = new Ledger();
        ledger.recordClaimed(KEY, 5); // persistent playerdata after saveData
        AtomicInteger persistentInventory = new AtomicInteger(5);

        for (RaidMailboxFallback.DeliveryOutcome outcome :
                new RaidMailboxFallback.DeliveryOutcome[] {
                    RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE,
                    RaidMailboxFallback.DeliveryOutcome.DELIVERED
                }) {
            Replay replay = new Replay(outcome);
            Put put = new Put();
            Flush flush = new Flush(true);

            RaidRecoveryReconciler.ReconcileResult result =
                    RaidRecoveryReconciler.reconcile(
                            List.of(original), replay, put, ledger, flush, ADJUST);

            assertTrue(result.remainingItems().isEmpty());
            assertEquals(1, result.addedToInventoryCount());
            assertEquals(0, result.deliveredByMailCount());
            assertTrue(replay.keys.isEmpty(), "priorClaimed must skip replay");
            assertTrue(put.calls.isEmpty(), "priorClaimed must skip inventory put");
            assertEquals(1, flush.calls, "R5-P0-01 must re-confirm the playerdata flush");
            assertEquals(5, persistentInventory.get(), "inventory must not be written twice");
            assertEquals(
                    5,
                    persistentInventory.get() + replay.deliveredUnits(),
                    "inventory + mailbox + pendingYAML(0) == totalBefore");
        }
        assertEquals(5, persistentInventory.get());
        assertEquals(5, ledger.claimed.get(KEY));
    }

    @Test
    void crashPoint3PriorClaimedPartialMintsRem1ThenRecoversTheRemainder() {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 10, false);
        Ledger ledger = new Ledger();
        ledger.recordClaimed(KEY, 6); // saveData persisted 6/10
        AtomicInteger persistentInventory = new AtomicInteger(6);
        Replay replay =
                new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE);
        Put firstPut = new Put();
        Flush flush = new Flush(true);

        RaidRecoveryReconciler.ReconcileResult first =
                RaidRecoveryReconciler.reconcile(
                        List.of(original), replay, firstPut, ledger, flush, ADJUST);

        assertEquals(1, first.remainingItems().size());
        assertTrue(replay.keys.isEmpty(), "priorClaimed must skip replay");
        assertTrue(firstPut.calls.isEmpty(), "priorClaimed must skip inventory put");
        RaidRecoveryStore.StoredPendingItem remainder = first.remainingItems().get(0);
        assertEquals(KEY + ":rem1", remainder.idempotencyKey());
        assertEquals(original.itemB64() + "|4", remainder.itemB64());
        assertEquals(4, remainder.count());
        assertEquals(1, remainder.remSeq());
        assertFalse(remainder.outcomeUnknown());
        assertEquals(0, first.corruptCount());

        AtomicInteger secondPuts = new AtomicInteger();
        RaidRecoveryReconciler.InventoryPutHandler secondPut =
                item -> {
                    secondPuts.incrementAndGet();
                    persistentInventory.addAndGet(item.count());
                    return RaidRecoveryReconciler.PutResult.addedAll(item.count());
                };
        RaidRecoveryReconciler.ReconcileResult second =
                RaidRecoveryReconciler.reconcile(
                        first.remainingItems(),
                        new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        secondPut,
                        ledger,
                        new Flush(true),
                        ADJUST);

        assertTrue(second.remainingItems().isEmpty());
        assertEquals(1, secondPuts.get());
        assertEquals(10, persistentInventory.get(), "6 persisted + 4 recovered = 10");
        assertEquals(Set.of(KEY, KEY + ":rem1"), ledger.claimed.keySet(), "no key collision");
        assertEquals(4, ledger.claimed.get(KEY + ":rem1"));
    }

    @Test
    void fullClaimFlushFailureRetriesFlushOnSamePdcThenRecoversOnceAfterCrash(
            @TempDir Path tempDir) {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 5, false);
        Ledger ledger = new Ledger();
        AtomicInteger transientInventory = new AtomicInteger();
        AtomicInteger firstPuts = new AtomicInteger();
        RaidRecoveryReconciler.InventoryPutHandler firstPut =
                item -> {
                    firstPuts.incrementAndGet();
                    transientInventory.addAndGet(item.count());
                    return RaidRecoveryReconciler.PutResult.addedAll(item.count());
                };
        Flush firstFlush = new Flush(false);

        RaidRecoveryReconciler.ReconcileResult first =
                RaidRecoveryReconciler.reconcile(
                        List.of(original),
                        new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        firstPut,
                        ledger,
                        firstFlush,
                        ADJUST);

        assertEquals(List.of(original), first.remainingItems());
        assertEquals(0, first.addedToInventoryCount());
        assertEquals(1, firstPuts.get());
        assertEquals(1, firstFlush.calls);
        assertEquals(5, ledger.claimed.get(KEY));

        // Same player / same in-memory PDC: priorClaimed short-circuits replay and put, but the
        // flush must be retried and on failure the original entry must stay in the queue.
        for (RaidMailboxFallback.DeliveryOutcome outcome :
                new RaidMailboxFallback.DeliveryOutcome[] {
                    RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE,
                    RaidMailboxFallback.DeliveryOutcome.DELIVERED
                }) {
            Replay replay = new Replay(outcome);
            Put put = new Put();
            Flush flush = new Flush(false);

            RaidRecoveryReconciler.ReconcileResult second =
                    RaidRecoveryReconciler.reconcile(
                            first.remainingItems(), replay, put, ledger, flush, ADJUST);

            assertEquals(List.of(original), second.remainingItems());
            assertEquals(0, second.addedToInventoryCount());
            assertTrue(put.calls.isEmpty());
            assertTrue(replay.keys.isEmpty());
            assertEquals(1, flush.calls, "flush must be retried on the priorClaimed path");
            assertEquals(5, ledger.claimed.get(KEY));
        }

        // Crash restart discards the unsaved ledger/inventory; the YAML keeps the original entry.
        Path file = tempDir.resolve("pending-recoveries.yml");
        assertTrue(
                new RaidRecoveryStore(file, LOGGER)
                        .save(Map.of(PLAYER, recoveryEntry(first.remainingItems()))));
        List<RaidRecoveryStore.StoredPendingItem> restartedItems =
                new RaidRecoveryStore(file, LOGGER).load().get(PLAYER).items();
        assertEquals(List.of(original), restartedItems);

        Ledger restartedLedger = new Ledger();
        AtomicInteger restartedInventory = new AtomicInteger();
        AtomicInteger restartedPuts = new AtomicInteger();
        RaidRecoveryReconciler.InventoryPutHandler restartedPut =
                item -> {
                    restartedPuts.incrementAndGet();
                    restartedInventory.addAndGet(item.count());
                    return RaidRecoveryReconciler.PutResult.addedAll(item.count());
                };
        RaidRecoveryReconciler.ReconcileResult recovered =
                RaidRecoveryReconciler.reconcile(
                        restartedItems,
                        new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        restartedPut,
                        restartedLedger,
                        new Flush(true),
                        ADJUST);

        assertTrue(recovered.remainingItems().isEmpty());
        assertEquals(1, restartedPuts.get());
        assertEquals(5, restartedInventory.get(), "exactly 1x after the crash");
        assertEquals(
                5,
                restartedInventory.get() + 0 + pendingUnits(recovered.remainingItems()),
                "inventory + mailbox + pendingYAML == totalBefore");
    }

    @Test
    void fullClaimFlushSuccessOnSecondReconcileRemovesQueueWithoutReplayOrPut() {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 5, false);
        Ledger ledger = new Ledger();
        RaidRecoveryReconciler.InventoryPutHandler firstPut =
                item -> RaidRecoveryReconciler.PutResult.addedAll(item.count());
        RaidRecoveryReconciler.ReconcileResult first =
                RaidRecoveryReconciler.reconcile(
                        List.of(original),
                        new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        firstPut,
                        ledger,
                        new Flush(false),
                        ADJUST);
        assertEquals(List.of(original), first.remainingItems());
        assertEquals(5, ledger.claimed.get(KEY));

        Replay replay =
                new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE);
        Put put = new Put();
        Flush flush = new Flush(true);

        RaidRecoveryReconciler.ReconcileResult second =
                RaidRecoveryReconciler.reconcile(
                        first.remainingItems(), replay, put, ledger, flush, ADJUST);

        assertTrue(second.remainingItems().isEmpty());
        assertEquals(1, second.addedToInventoryCount());
        assertEquals(1, flush.calls);
        assertTrue(put.calls.isEmpty(), "priorClaimed must not run inventoryPut again");
        assertTrue(replay.keys.isEmpty(), "priorClaimed must not replay mail");
        assertEquals(5, ledger.claimed.get(KEY));
        int persistentInventory = 5;
        int pendingYaml = pendingUnits(second.remainingItems());
        assertEquals(
                5,
                persistentInventory + 0 + pendingYaml,
                "inventory + mailbox + pendingYAML == totalBefore");
    }

    @Test
    void partialClaimFlushFailureKeepsOriginalTenThenRecoversAllAfterCrash(
            @TempDir Path tempDir) {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 10, false);
        Ledger ledger = new Ledger();
        RaidRecoveryStore.StoredPendingItem partialRemainder =
                item(KEY, "UkVNMQ==", 4, false, 0);
        Put firstPut =
                new Put(
                        List.of(
                                RaidRecoveryReconciler.PutResult.partial(
                                        6, partialRemainder)));
        RaidRecoveryReconciler.ReconcileResult first =
                RaidRecoveryReconciler.reconcile(
                        List.of(original),
                        new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        firstPut,
                        ledger,
                        new Flush(false),
                        ADJUST);
        assertEquals(List.of(original), first.remainingItems());
        assertEquals(6, ledger.claimed.get(KEY));

        // Same player / same PDC: priorClaimed=6 is retried through flush, but the failed flush
        // must keep the original 10-item entry instead of shortening it to :rem1.
        Replay replay =
                new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE);
        Put put = new Put();
        Flush flush = new Flush(false);
        RaidRecoveryReconciler.ReconcileResult second =
                RaidRecoveryReconciler.reconcile(
                        first.remainingItems(), replay, put, ledger, flush, ADJUST);

        assertEquals(1, second.remainingItems().size());
        RaidRecoveryStore.StoredPendingItem retained = second.remainingItems().get(0);
        assertEquals(KEY, retained.idempotencyKey());
        assertEquals(10, retained.count(), "failed flush must keep the full 10, not :rem1");
        assertEquals(0, retained.remSeq());
        assertEquals(0, second.addedToInventoryCount());
        assertTrue(put.calls.isEmpty());
        assertTrue(replay.keys.isEmpty());
        assertEquals(1, flush.calls);
        assertEquals(6, ledger.claimed.get(KEY));

        // Crash restart discards the unsaved ledger; the YAML still holds all 10 items.
        Path file = tempDir.resolve("pending-recoveries.yml");
        assertTrue(
                new RaidRecoveryStore(file, LOGGER)
                        .save(Map.of(PLAYER, recoveryEntry(second.remainingItems()))));
        List<RaidRecoveryStore.StoredPendingItem> restartedItems =
                new RaidRecoveryStore(file, LOGGER).load().get(PLAYER).items();
        assertEquals(List.of(original), restartedItems);

        Ledger restartedLedger = new Ledger();
        AtomicInteger inventory = new AtomicInteger();
        AtomicInteger puts = new AtomicInteger();
        RaidRecoveryReconciler.InventoryPutHandler restartedPut =
                item -> {
                    puts.incrementAndGet();
                    inventory.addAndGet(item.count());
                    return RaidRecoveryReconciler.PutResult.addedAll(item.count());
                };
        RaidRecoveryReconciler.ReconcileResult recovered =
                RaidRecoveryReconciler.reconcile(
                        restartedItems,
                        new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        restartedPut,
                        restartedLedger,
                        new Flush(true),
                        ADJUST);

        assertTrue(recovered.remainingItems().isEmpty());
        assertEquals(1, puts.get());
        assertEquals(10, inventory.get(), "all 10 recovered exactly once after the crash");
        assertEquals(
                10,
                inventory.get() + 0 + pendingUnits(recovered.remainingItems()),
                "inventory + mailbox + pendingYAML == totalBefore");
    }

    @Test
    void partialClaimFlushSuccessMintsRem1ThenRecoversRemainingFour() {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 10, false);
        Ledger ledger = new Ledger();
        RaidRecoveryStore.StoredPendingItem partialRemainder =
                item(KEY, "UkVNMQ==", 4, false, 0);
        Put firstPut =
                new Put(
                        List.of(
                                RaidRecoveryReconciler.PutResult.partial(
                                        6, partialRemainder)));
        RaidRecoveryReconciler.ReconcileResult first =
                RaidRecoveryReconciler.reconcile(
                        List.of(original),
                        new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        firstPut,
                        ledger,
                        new Flush(false),
                        ADJUST);
        assertEquals(List.of(original), first.remainingItems());
        assertEquals(6, ledger.claimed.get(KEY));

        Replay replay =
                new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE);
        Put put = new Put();
        Flush flush = new Flush(true);
        RaidRecoveryReconciler.ReconcileResult second =
                RaidRecoveryReconciler.reconcile(
                        first.remainingItems(), replay, put, ledger, flush, ADJUST);

        assertEquals(1, second.remainingItems().size());
        RaidRecoveryStore.StoredPendingItem rem1 = second.remainingItems().get(0);
        assertEquals(KEY + ":rem1", rem1.idempotencyKey());
        assertEquals(original.itemB64() + "|4", rem1.itemB64());
        assertEquals(4, rem1.count());
        assertEquals(1, rem1.remSeq());
        assertFalse(rem1.outcomeUnknown());
        assertEquals(
                0,
                second.addedToInventoryCount(),
                "the 6 already-claimed units are not counted as a new add");
        assertTrue(put.calls.isEmpty());
        assertTrue(replay.keys.isEmpty());
        assertEquals(1, flush.calls);
        assertEquals(6, ledger.claimed.get(KEY));

        AtomicInteger inventory = new AtomicInteger(6); // 6 persisted after the successful flush
        AtomicInteger puts = new AtomicInteger();
        RaidRecoveryReconciler.InventoryPutHandler remainderPut =
                item -> {
                    puts.incrementAndGet();
                    inventory.addAndGet(item.count());
                    return RaidRecoveryReconciler.PutResult.addedAll(item.count());
                };
        RaidRecoveryReconciler.ReconcileResult third =
                RaidRecoveryReconciler.reconcile(
                        second.remainingItems(),
                        new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        remainderPut,
                        ledger,
                        new Flush(true),
                        ADJUST);

        assertTrue(third.remainingItems().isEmpty());
        assertEquals(1, puts.get());
        assertEquals(10, inventory.get(), "6 persisted + 4 recovered = 10");
        assertEquals(
                10,
                inventory.get() + 0 + pendingUnits(third.remainingItems()),
                "inventory + mailbox + pendingYAML == totalBefore");
        assertEquals(Set.of(KEY, KEY + ":rem1"), ledger.claimed.keySet(), "no key collision");
        assertEquals(4, ledger.claimed.get(KEY + ":rem1"));
    }

    @Test
    void crashPoint4NoSpaceIsRetainedWithoutGroundDropAndRecoversOnce(@TempDir Path tempDir) {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 5, false);
        Ledger ledger = new Ledger();
        Replay replay =
                new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE);
        Put noSpace =
                new Put(List.of(RaidRecoveryReconciler.PutResult.noSpace()));
        Flush flush = new Flush(true);

        RaidRecoveryReconciler.ReconcileResult full =
                RaidRecoveryReconciler.reconcile(
                        List.of(original), replay, noSpace, ledger, flush, ADJUST);

        assertEquals(1, full.remainingItems().size());
        assertEquals(KEY, full.remainingItems().get(0).idempotencyKey());
        assertEquals(5, full.remainingItems().get(0).count());
        assertFalse(full.remainingItems().get(0).outcomeUnknown());
        assertEquals(0, full.addedToInventoryCount());
        assertEquals(0, flush.calls);
        assertEquals(1, noSpace.calls.size());

        // The no-space item survives a real store restart before space is freed.
        Path file = tempDir.resolve("pending-recoveries.yml");
        assertTrue(
                new RaidRecoveryStore(file, LOGGER)
                        .save(Map.of(PLAYER, recoveryEntry(full.remainingItems()))));
        List<RaidRecoveryStore.StoredPendingItem> restartedItems =
                new RaidRecoveryStore(file, LOGGER).load().get(PLAYER).items();
        assertEquals(1, restartedItems.size());
        assertEquals(KEY, restartedItems.get(0).idempotencyKey());

        AtomicInteger inventory = new AtomicInteger();
        AtomicInteger puts = new AtomicInteger();
        RaidRecoveryReconciler.InventoryPutHandler afterSpace =
                item -> {
                    puts.incrementAndGet();
                    inventory.addAndGet(item.count());
                    return RaidRecoveryReconciler.PutResult.addedAll(item.count());
                };
        RaidRecoveryReconciler.ReconcileResult recovered =
                RaidRecoveryReconciler.reconcile(
                        restartedItems,
                        new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        afterSpace,
                        ledger,
                        new Flush(true),
                        ADJUST);

        assertTrue(recovered.remainingItems().isEmpty());
        assertEquals(1, puts.get());
        assertEquals(5, inventory.get(), "exactly one recovery after space is freed");
    }

    @Test
    void corruptPayloadIsRetainedAndCounted() {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 5, false);
        Put corrupt =
                new Put(List.of(RaidRecoveryReconciler.PutResult.corrupt()));
        Flush flush = new Flush(true);

        RaidRecoveryReconciler.ReconcileResult result =
                RaidRecoveryReconciler.reconcile(
                        List.of(original),
                        new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        corrupt,
                        new Ledger(),
                        flush,
                        ADJUST);

        assertEquals(1, result.corruptCount());
        assertEquals(1, result.remainingItems().size());
        assertEquals(KEY, result.remainingItems().get(0).idempotencyKey());
        assertEquals(5, result.remainingItems().get(0).count());
        assertEquals(0, result.addedToInventoryCount());
        assertEquals(0, flush.calls);
    }

    @Test
    void nullCountAdjusterAfterPartialClaimRetainsTheEntryAsCorrupt() {
        RaidRecoveryStore.StoredPendingItem original = item(KEY, 5, false);
        Ledger ledger = new Ledger();
        ledger.recordClaimed(KEY, 2); // partial claim already persisted
        Put put = new Put();
        Replay replay =
                new Replay(RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE);
        Flush flush = new Flush(true);

        RaidRecoveryReconciler.ReconcileResult result =
                RaidRecoveryReconciler.reconcile(
                        List.of(original),
                        replay,
                        put,
                        ledger,
                        flush,
                        (b64, newCount) -> null);

        assertEquals(1, result.corruptCount());
        assertEquals(1, result.remainingItems().size());
        assertEquals(original, result.remainingItems().get(0));
        assertEquals(0, result.addedToInventoryCount());
        assertTrue(put.calls.isEmpty());
        assertTrue(replay.keys.isEmpty());
        assertEquals(0, flush.calls);
    }

    @Test
    void restartCycleWithFailedYamlSaveConservesInventoryMailboxAndPending(
            @TempDir Path tempDir) {
        Path file = tempDir.resolve("pending-recoveries.yml");
        String selfKey = "raid:p4:run-9:" + PLAYER + ":extract:slot41";
        String timeoutKey = "raid:p4:run-9:" + PLAYER + ":timeout:craft1";
        RaidRecoveryStore.StoredPendingItem self = item(selfKey, 5, false);
        RaidRecoveryStore.StoredPendingItem timeout = item(timeoutKey, 6, true);
        RaidRecoveryStore.StoredRecoveryEntry initialEntry =
                new RaidRecoveryStore.StoredRecoveryEntry(
                        PLAYER,
                        "world",
                        1.0,
                        2.0,
                        3.0,
                        4.0f,
                        5.0f,
                        "run-9",
                        List.of(self, timeout));

        assertTrue(new RaidRecoveryStore(file, LOGGER).save(Map.of(PLAYER, initialEntry)));
        assertTrue(Files.exists(file));

        Ledger ledger = new Ledger();
        AtomicInteger inventory = new AtomicInteger();
        Map<String, Integer> mailbox = new LinkedHashMap<>();
        RaidRecoveryReconciler.MailReplayGateway firstReplay =
                (key, b64, count) -> {
                    if (timeoutKey.equals(key)) {
                        mailbox.putIfAbsent(key, count);
                        return RaidMailboxFallback.DeliveryOutcome.DELIVERED;
                    }
                    return RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE;
                };
        RaidRecoveryReconciler.InventoryPutHandler firstPut =
                item -> {
                    inventory.addAndGet(item.count());
                    return RaidRecoveryReconciler.PutResult.addedAll(item.count());
                };
        Flush firstFlush = new Flush(true);

        RaidRecoveryReconciler.ReconcileResult first =
                RaidRecoveryReconciler.reconcile(
                        List.of(self, timeout), firstReplay, firstPut, ledger, firstFlush, ADJUST);
        assertTrue(first.remainingItems().isEmpty());
        assertEquals(5, inventory.get());
        assertEquals(6, mailbox.get(timeoutKey));
        assertEquals(1, firstFlush.calls);
        assertEquals(5, ledger.claimed.get(selfKey));

        // YAML save fails after playerdata was already committed.
        RecoveryFileOps failDelete = RecoveryFileOps.normal();
        failDelete.failDelete = true;
        RaidRecoveryStore failingStore = new RaidRecoveryStore(file, LOGGER, failDelete);
        assertFalse(failingStore.save(Map.of()));
        assertTrue(Files.exists(file), "failed YAML save must leave the pending file intact");

        // Restart: the YAML still contains both original keys, playerdata keeps inventory+ledger.
        RaidRecoveryStore.StoredRecoveryEntry reloaded =
                new RaidRecoveryStore(file, LOGGER).load().get(PLAYER);
        assertNotNull(reloaded);
        assertEquals(2, reloaded.items().size());

        Map<String, Integer> mailboxAfterRestart = new LinkedHashMap<>(mailbox);
        RaidRecoveryReconciler.MailReplayGateway secondReplay =
                (key, b64, count) -> {
                    if (timeoutKey.equals(key)) {
                        mailboxAfterRestart.putIfAbsent(key, count);
                        return RaidMailboxFallback.DeliveryOutcome.DELIVERED;
                    }
                    return RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE;
                };
        RaidRecoveryReconciler.InventoryPutHandler noPut =
                item -> {
                    throw new AssertionError("priorClaimed must prevent a second inventory put");
                };
        Flush secondFlush = new Flush(true);

        RaidRecoveryReconciler.ReconcileResult second =
                RaidRecoveryReconciler.reconcile(
                        reloaded.items(), secondReplay, noPut, ledger, secondFlush, ADJUST);
        assertTrue(second.remainingItems().isEmpty());
        assertEquals(1, second.addedToInventoryCount(), "self item was already in playerdata");
        assertEquals(1, second.deliveredByMailCount(), "timeout item is replayed idempotently");
        assertEquals(1, secondFlush.calls, "R5-P0-01 re-confirms the prior self claim flush");
        assertEquals(5, inventory.get());
        assertEquals(6, mailboxAfterRestart.get(timeoutKey));
        assertEquals(1, mailboxAfterRestart.size());

        // Final save succeeds and removes the now-empty recovery file.
        assertTrue(new RaidRecoveryStore(file, LOGGER).save(Map.of()));
        assertFalse(Files.exists(file));
        assertEquals(
                5 + 6,
                inventory.get()
                        + mailboxAfterRestart.values().stream().mapToInt(Integer::intValue).sum(),
                "inventory + mailbox + pendingYAML(0) == totalBefore");
        assertTrue(new RaidRecoveryStore(file, LOGGER).load().isEmpty());
    }
}
