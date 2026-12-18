package dev.fugu.lounge.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.ClaimState;
import dev.fugu.lounge.economy.LoungeEconomy.HoldLookup;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.economy.LoungeEconomy.PayOutcome;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoungeClaimServiceTest {

    /** Opens a DB and completes startup recovery (financial gate open), as plugin startup does. */
    private static LoungeDatabase openDb(Path path, int backupGenerations) throws IOException {
        LoungeDatabase db = new LoungeDatabase(path, backupGenerations);
        db.completeStartupRecovery();
        return db;
    }

    private static LoungeDatabase openDb(Path path) throws IOException {
        LoungeDatabase db = new LoungeDatabase(path);
        db.completeStartupRecovery();
        return db;
    }

    private static final class FakeClaimLedger implements Ledger {
        final Map<UUID, Long> balances = new HashMap<>();
        final Map<String, Pay> cache = new HashMap<>();
        final Map<String, Integer> unknownRemainingByStep = new HashMap<>();
        final Set<String> definiteRejectSteps = new HashSet<>();
        final AtomicInteger sinkCalls = new AtomicInteger();
        final AtomicInteger refundCalls = new AtomicInteger();

        @Override
        public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
            return CompletableFuture.completedFuture(balances.getOrDefault(playerId, 0L));
        }

        @Override
        public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
            sinkCalls.incrementAndGet();
            String key = opId + ":" + step;
            if (cache.containsKey(key)) {
                return CompletableFuture.completedFuture(cache.get(key));
            }
            if (consumeUnknown(step)) {
                return CompletableFuture.completedFuture(Pay.bad(FuguErrorCode.COMMIT_UNKNOWN));
            }
            if (definiteRejectSteps.contains(step)) {
                return CompletableFuture.completedFuture(Pay.bad(true));
            }
            long bal = balances.getOrDefault(player, 0L);
            if (bal < minor) {
                return CompletableFuture.completedFuture(Pay.bad(true));
            }
            balances.put(player, bal - minor);
            Pay ok = Pay.good("charge-" + opId);
            cache.put(key, ok);
            return CompletableFuture.completedFuture(ok);
        }

        @Override
        public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
            refundCalls.incrementAndGet();
            String key = opId + ":" + step;
            if (cache.containsKey(key)) {
                return CompletableFuture.completedFuture(cache.get(key));
            }
            if (consumeUnknown(step)) {
                return CompletableFuture.completedFuture(Pay.bad(FuguErrorCode.COMMIT_UNKNOWN));
            }
            balances.put(player, balances.getOrDefault(player, 0L) + minor);
            Pay ok = Pay.good("refund-" + opId);
            cache.put(key, ok);
            return CompletableFuture.completedFuture(ok);
        }

        private boolean consumeUnknown(String step) {
            Integer remaining = unknownRemainingByStep.get(step);
            if (remaining == null || remaining <= 0) {
                return false;
            }
            unknownRemainingByStep.put(step, remaining - 1);
            return true;
        }

        @Override
        public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
            return CompletableFuture.completedFuture(HoldLookup.NOT_FOUND);
        }
    }

    private static final class FakeDeliverer implements LoungeClaimService.ItemDeliverer {
        volatile boolean space = true;
        final Set<UUID> givenOps = new HashSet<>();
        final AtomicInteger giveCount = new AtomicInteger();
        final AtomicInteger deliverCalls = new AtomicInteger();

        @Override
        public boolean hasSpace(UUID playerUuid) {
            return space;
        }

        @Override
        public DeliveryOutcome deliver(UUID playerUuid, LoungeType loungeType, UUID opId, String payload) {
            deliverCalls.incrementAndGet();
            if (givenOps.contains(opId)) {
                return DeliveryOutcome.ALREADY_GIVEN;
            }
            if (!space) {
                return DeliveryOutcome.NO_SPACE;
            }
            givenOps.add(opId);
            giveCount.incrementAndGet();
            return DeliveryOutcome.GIVEN;
        }
    }

    private static LoungeClaimService service(LoungeDatabase db, FakeClaimLedger ledger) {
        return new LoungeClaimService(db, ledger);
    }

    /** Seeds an ENTITLED PICKUP claim through the production pickup path (B-238 delivery path). */
    private static void seedEntitledPickup(
            LoungeDatabase db, LoungeClaimService claims, UUID opId, UUID player, LoungeType type, long now)
            throws Exception {
        var intent = claims.registerPickupIntent(opId, player, type, "install=seed", now).join();
        assertEquals(ClaimState.INTENT, intent.state());
        var entitled = claims.confirmPickupEntitled(opId, now).join();
        assertEquals(ClaimState.ENTITLED, entitled.state());
        assertTrue(db.findClaimByOpId(opId).isPresent());
    }

    /** Inserts a legacy PURCHASE row directly in the given state (gate-scan fixture). */
    private static void seedPurchaseRow(
            LoungeDatabase db, UUID opId, UUID player, LoungeType type, ClaimState state, long amountMinor,
            long now) throws Exception {
        var rec = new dev.fugu.lounge.db.LoungeDatabase.ClaimRecord(
                LoungeClaimService.claimIdFor(opId), opId, player, type,
                dev.fugu.lounge.db.LoungeDatabase.ClaimSourceKind.PURCHASE, state, amountMinor,
                type == null ? "" : type.name(), 0, now, now, now);
        assertTrue(db.insertClaimIfAbsent(rec));
    }

    @Test
    void legacyPurchaseIsDisabledAndNeverChargesOrInserts(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();
        ledger.balances.put(player, 1_000_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("claim1.db"), 0)) {
            LoungeClaimService claims = service(db, ledger);
            var bought = claims.purchase(opId, player, LoungeType.BILLIARDS, 500_000L, 1000L).join();
            assertEquals(PayOutcome.REJECTED_DEFINITE, bought.outcome());
            assertEquals("legacy-purchase-disabled", bought.detail());
            assertEquals(1_000_000L, ledger.balances.get(player));
            assertEquals(0, ledger.sinkCalls.get());
            assertTrue(db.findClaimByOpId(opId).isEmpty());
        }
    }

    @Test
    void pickupEntitledDeliversOnce(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();
        FakeDeliverer deliverer = new FakeDeliverer();

        try (LoungeDatabase db = openDb(tempDir.resolve("claim1b.db"), 0)) {
            LoungeClaimService claims = service(db, ledger);
            seedEntitledPickup(db, claims, opId, player, LoungeType.BILLIARDS, 1000L);
            assertTrue(claims.claimBelongsTo(opId, player));
            assertFalse(claims.claimBelongsTo(opId, UUID.randomUUID()));

            var delivered = claims.deliverPending(opId, deliverer, 3000L).join();
            assertEquals(ClaimState.DELIVERED, delivered.state());
            assertEquals(1, deliverer.giveCount.get());

            var redelivered = claims.deliverPending(opId, deliverer, 4000L).join();
            assertEquals(ClaimState.DELIVERED, redelivered.state());
            assertEquals(1, deliverer.giveCount.get());
        }
    }

    @Test
    void inventoryFullKeepsEntitlementAndNeverDrops(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();
        ledger.balances.put(player, 1_000_000L);
        FakeDeliverer deliverer = new FakeDeliverer();
        deliverer.space = false;

        try (LoungeDatabase db = openDb(tempDir.resolve("claim2.db"), 0)) {
            LoungeClaimService claims = service(db, ledger);
            seedEntitledPickup(db, claims, opId, player, LoungeType.DARTS, 1000L);
            assertEquals(ClaimState.ENTITLED, db.findClaimByOpId(opId).orElseThrow().state());
            var blocked = claims.deliverPending(opId, deliverer, 2000L).join();
            assertEquals(ClaimState.ENTITLED, blocked.state());
            assertEquals(0, deliverer.deliverCalls.get());
            assertEquals(ClaimState.ENTITLED, db.findClaimByOpId(opId).orElseThrow().state());

            deliverer.space = true;
            assertEquals(ClaimState.DELIVERED, claims.deliverPending(opId, deliverer, 3000L).join().state());
            assertEquals(1, deliverer.giveCount.get());
        }
    }

    @Test
    void crashDuringDeliveringResumesWithoutDoubleGive(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();
        ledger.balances.put(player, 1_000_000L);
        FakeDeliverer deliverer = new FakeDeliverer();

        try (LoungeDatabase db = openDb(tempDir.resolve("claim3.db"), 0)) {
            LoungeClaimService claims = service(db, ledger);
            seedEntitledPickup(db, claims, opId, player, LoungeType.CARD_TABLE, 1000L);
            assertEquals(ClaimState.ENTITLED, db.findClaimByOpId(opId).orElseThrow().state());
            // Simulate: crash after DELIVERING was persisted and the item was actually granted,
            // but before DELIVERED could be recorded. The deliverer remembers the grant by opId.
            deliverer.givenOps.add(opId);
            delibererMarkGiven(deliverer);
            assertTrue(db.transitionClaimState(opId, ClaimState.DELIVERING, 2000L));

            var resumed = claims.deliverPending(opId, deliverer, 3000L).join();
            assertEquals(ClaimState.DELIVERED, resumed.state());
            assertEquals(1, deliverer.giveCount.get());
        }
    }

    private static void delibererMarkGiven(FakeDeliverer deliverer) {
        deliverer.giveCount.incrementAndGet();
    }

    @Test
    void legacyPurchaseIntentIsNeverAutoRetriedChargedOrDelivered(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();
        ledger.balances.put(player, 1_000_000L);
        FakeDeliverer deliverer = new FakeDeliverer();

        try (LoungeDatabase db = openDb(tempDir.resolve("claim4.db"), 0)) {
            LoungeClaimService claims = service(db, ledger);
            seedPurchaseRow(db, opId, player, LoungeType.POKER_TABLE, ClaimState.INTENT, 500_000L, 1000L);

            // Repeated retries must leave the legacy row completely untouched (gate owns it).
            for (int round = 0; round < 3; round++) {
                claims.retryDueClaims(1000L + round * 1000L, deliverer).join();
                assertEquals(ClaimState.INTENT, db.findClaimByOpId(opId).orElseThrow().state());
            }
            var refused = claims.deliverPending(opId, deliverer, 9000L).join();
            assertEquals(PayOutcome.REJECTED_DEFINITE, refused.outcome());
            assertEquals(1_000_000L, ledger.balances.get(player));
            assertEquals(0, ledger.sinkCalls.get());
            assertEquals(0, deliverer.giveCount.get());
            assertTrue(LoungeClaimService.backoffMs(100) <= 60_000L);
        }
    }

    @Test
    void insufficientBalancePurchaseAttemptDebitsNothingAndInsertsNothing(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();
        ledger.balances.put(player, 10_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("claim5.db"), 0)) {
            LoungeClaimService claims = service(db, ledger);
            var rejected = claims.purchase(opId, player, LoungeType.BILLIARDS, 1_500_000L, 1000L).join();
            assertEquals(PayOutcome.REJECTED_DEFINITE, rejected.outcome());
            assertEquals(10_000L, ledger.balances.get(player));
            assertEquals(0, ledger.sinkCalls.get());
            assertTrue(db.findClaimByOpId(opId).isEmpty());
        }
    }

    @Test
    void legacyRefundIssuanceIsDisabledAndRefundPendingRowsAreNeverAutoRetried(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();
        ledger.balances.put(player, 1_000_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("claim6.db"), 0)) {
            LoungeClaimService claims = service(db, ledger);
            seedPurchaseRow(db, opId, player, LoungeType.ROULETTE_TABLE, ClaimState.ENTITLED, 400_000L, 1000L);
            var pending = claims.beginRefund(opId, 2000L).join();
            assertEquals(PayOutcome.REJECTED_DEFINITE, pending.outcome());
            assertEquals("legacy-refund-disabled", pending.detail());
            assertEquals(1_000_000L, ledger.balances.get(player));
            assertEquals(0, ledger.refundCalls.get());
            assertEquals(ClaimState.ENTITLED, db.findClaimByOpId(opId).orElseThrow().state());

            // A pre-existing REFUND_PENDING row is gate-owned: retry must not issue its refund.
            seedPurchaseRow(db, UUID.randomUUID(), player, LoungeType.DARTS, ClaimState.REFUND_PENDING, 100_000L, 1000L);
            claims.retryDueClaims(5000L, null).join();
            assertEquals(0, ledger.refundCalls.get());
            assertEquals(1_000_000L, ledger.balances.get(player));
        }
    }

    @Test
    void pickupIntentThenEntitledThenDelivered(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();
        FakeDeliverer deliverer = new FakeDeliverer();

        try (LoungeDatabase db = openDb(tempDir.resolve("claim7.db"), 0)) {
            LoungeClaimService claims = service(db, ledger);
            var intent = claims.registerPickupIntent(opId, player, LoungeType.DARTS, "install=tbl-1", 1000L).join();
            assertEquals(ClaimState.INTENT, intent.state());
            var entitled = claims.confirmPickupEntitled(opId, 2000L).join();
            assertEquals(ClaimState.ENTITLED, entitled.state());
            assertTrue(claims.claimBelongsTo(opId, player));
            assertEquals(ClaimState.DELIVERED, claims.deliverPending(opId, deliverer, 3000L).join().state());
            assertEquals(0, ledger.sinkCalls.get());
            assertEquals(0, ledger.refundCalls.get());
        }
    }

    @Test
    void financialGateClosedRejectsPickupUntilRecoveryAndPurchaseAlwaysDisabled(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();
        ledger.balances.put(player, 1_000_000L);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("claim-gate.db"), 0)) {
            LoungeClaimService claims = service(db, ledger);
            var refusedPickup = claims.registerPickupIntent(opId, player, LoungeType.BILLIARDS, "install=t", 1000L).join();
            assertEquals(PayOutcome.SERVICE_UNAVAILABLE, refusedPickup.outcome());
            assertTrue(db.findClaimByOpId(opId).isEmpty());

            db.completeStartupRecovery();
            // Legacy purchase stays disabled even with the financial gate open.
            var refusedPurchase = claims.purchase(opId, player, LoungeType.BILLIARDS, 500_000L, 2000L).join();
            assertEquals(PayOutcome.REJECTED_DEFINITE, refusedPurchase.outcome());
            assertEquals(0, ledger.sinkCalls.get());
            assertTrue(db.findClaimByOpId(opId).isEmpty());

            seedEntitledPickup(db, claims, opId, player, LoungeType.BILLIARDS, 2000L);
            db.markDbFailure("disk-full");
            var refundRefused = claims.beginRefund(opId, 3000L).join();
            assertEquals(PayOutcome.REJECTED_DEFINITE, refundRefused.outcome());
            assertEquals(0, ledger.refundCalls.get());
            assertEquals(ClaimState.ENTITLED, db.findClaimByOpId(opId).orElseThrow().state());
            assertEquals(java.util.List.of(), claims.retryDueClaims(4000L, null).join());
        }
    }

    @Test
    void beginRefundRejectsDeliveredIntentAndPickupClaims(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();
        ledger.balances.put(player, 2_000_000L);
        FakeDeliverer deliverer = new FakeDeliverer();

        try (LoungeDatabase db = openDb(tempDir.resolve("claim-refund-guards.db"), 0)) {
            LoungeClaimService claims = service(db, ledger);

            // DELIVERED: furniture already in hand, must not also refund.
            UUID deliveredOp = UUID.randomUUID();
            seedEntitledPickup(db, claims, deliveredOp, player, LoungeType.DARTS, 1000L);
            claims.deliverPending(deliveredOp, deliverer, 1100L).join();
            long balanceAfterDeliver = ledger.balances.get(player);
            var deliveredRefund = claims.beginRefund(deliveredOp, 1200L).join();
            assertEquals(PayOutcome.REJECTED_DEFINITE, deliveredRefund.outcome());
            assertEquals(ClaimState.DELIVERED, db.findClaimByOpId(deliveredOp).orElseThrow().state());
            assertEquals(balanceAfterDeliver, ledger.balances.get(player));

            // INTENT (never charged): no refund issuance.
            UUID intentOp = UUID.randomUUID();
            db.insertClaimIfAbsent(new dev.fugu.lounge.db.LoungeDatabase.ClaimRecord(
                    LoungeClaimService.claimIdFor(intentOp), intentOp, player, LoungeType.DARTS,
                    dev.fugu.lounge.db.LoungeDatabase.ClaimSourceKind.PURCHASE, ClaimState.INTENT,
                    100_000L, "", 0, 1000L, 1000L, 1000L));
            var intentRefund = claims.beginRefund(intentOp, 1300L).join();
            assertEquals(PayOutcome.REJECTED_DEFINITE, intentRefund.outcome());

            // PICKUP entitlement: free pickup is never refundable.
            UUID pickupOp = UUID.randomUUID();
            claims.registerPickupIntent(pickupOp, player, LoungeType.DARTS, "install=t1", 1400L).join();
            claims.confirmPickupEntitled(pickupOp, 1500L).join();
            var pickupRefund = claims.beginRefund(pickupOp, 1600L).join();
            assertEquals(PayOutcome.REJECTED_DEFINITE, pickupRefund.outcome());

            assertEquals(0, ledger.refundCalls.get());
            assertEquals(balanceAfterDeliver, ledger.balances.get(player));
        }
    }

    @Test
    void concurrentDeliverPendingGrantsOnlyOnce(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();
        ledger.balances.put(player, 1_000_000L);
        java.util.concurrent.CountDownLatch deliverEntered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch releaseDeliver = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger deliverCalls = new java.util.concurrent.atomic.AtomicInteger();
        LoungeClaimService.ItemDeliverer blocking = new LoungeClaimService.ItemDeliverer() {
            @Override
            public boolean hasSpace(UUID playerUuid) {
                return true;
            }

            @Override
            public DeliveryOutcome deliver(UUID playerUuid, LoungeType loungeType, UUID id, String payload) {
                deliverCalls.incrementAndGet();
                deliverEntered.countDown();
                try {
                    releaseDeliver.await(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                return DeliveryOutcome.GIVEN;
            }
        };
        java.util.concurrent.ExecutorService deliveryExecutor =
                java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "claim-delivery-test");
                    thread.setDaemon(true);
                    return thread;
                });

        try (LoungeDatabase db = openDb(tempDir.resolve("claim-concurrent.db"), 0)) {
            LoungeClaimService claims = new LoungeClaimService(db, ledger, deliveryExecutor);
            seedEntitledPickup(db, claims, opId, player, LoungeType.BILLIARDS, 1000L);
            assertEquals(ClaimState.ENTITLED, db.findClaimByOpId(opId).orElseThrow().state());

            var first = claims.deliverPending(opId, blocking, 2000L);
            assertTrue(deliverEntered.await(10, java.util.concurrent.TimeUnit.SECONDS));
            var second = claims.deliverPending(opId, blocking, 2100L).join();
            assertEquals(PayOutcome.UNKNOWN_RETRYABLE, second.outcome());
            assertEquals(1, deliverCalls.get());

            releaseDeliver.countDown();
            assertEquals(ClaimState.DELIVERED, first.join().state());
            assertEquals(1, deliverCalls.get());
        } finally {
            deliveryExecutor.shutdownNow();
        }
    }

    @Test
    void retryDueClaimsResumesStuckDeliveringWithoutDoubleGive(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();
        ledger.balances.put(player, 1_000_000L);
        FakeDeliverer deliverer = new FakeDeliverer();

        try (LoungeDatabase db = openDb(tempDir.resolve("claim-delivering-retry.db"), 0)) {
            LoungeClaimService claims = service(db, ledger);
            seedEntitledPickup(db, claims, opId, player, LoungeType.CARD_TABLE, 1000L);
            // Crash after grant + DELIVERING persisted, before DELIVERED was recorded.
            deliverer.givenOps.add(opId);
            delibererMarkGiven(deliverer);
            assertTrue(db.transitionClaimState(opId, ClaimState.DELIVERING, 2000L));

            var outcomes = claims.retryDueClaims(3000L, deliverer).join();
            assertTrue(outcomes.stream().anyMatch(o -> o.state() == ClaimState.DELIVERED));
            assertEquals(ClaimState.DELIVERED, db.findClaimByOpId(opId).orElseThrow().state());
            assertEquals(1, deliverer.giveCount.get());
        }
    }

    @Test
    void delivererRunsOnDeliveryExecutorNeverDbThread(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();
        ledger.balances.put(player, 1_000_000L);
        java.util.concurrent.ConcurrentLinkedQueue<String> threadNames =
                new java.util.concurrent.ConcurrentLinkedQueue<>();
        LoungeClaimService.ItemDeliverer recording = new LoungeClaimService.ItemDeliverer() {
            @Override
            public boolean hasSpace(UUID playerUuid) {
                threadNames.add("space:" + Thread.currentThread().getName());
                return true;
            }

            @Override
            public DeliveryOutcome deliver(UUID playerUuid, LoungeType loungeType, UUID id, String payload) {
                threadNames.add("deliver:" + Thread.currentThread().getName());
                return DeliveryOutcome.GIVEN;
            }
        };
        java.util.concurrent.ExecutorService deliveryExecutor =
                java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "claim-delivery-test");
                    thread.setDaemon(true);
                    return thread;
                });

        try (LoungeDatabase db = openDb(tempDir.resolve("claim-thread.db"), 0)) {
            LoungeClaimService claims = new LoungeClaimService(db, ledger, deliveryExecutor);
            seedEntitledPickup(db, claims, opId, player, LoungeType.DARTS, 1000L);
            assertEquals(ClaimState.DELIVERED, claims.deliverPending(opId, recording, 2000L).join().state());
            assertEquals(java.util.Set.of("space:claim-delivery-test", "deliver:claim-delivery-test"),
                    new java.util.HashSet<>(threadNames));
            assertFalse(threadNames.stream().anyMatch(name -> name.contains("fugu-lounge-db")));
        } finally {
            deliveryExecutor.shutdownNow();
        }
    }

    @Test
    void confirmPickupEntitledTwiceReportsTransitionFailure(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();

        try (LoungeDatabase db = openDb(tempDir.resolve("claim-pickup-twice.db"), 0)) {
            LoungeClaimService claims = service(db, ledger);
            claims.registerPickupIntent(opId, player, LoungeType.DARTS, "install=t1", 1000L).join();
            assertEquals(ClaimState.ENTITLED, claims.confirmPickupEntitled(opId, 2000L).join().state());
            var second = claims.confirmPickupEntitled(opId, 3000L).join();
            assertFalse(second.isEntitled() && second.outcome() == PayOutcome.OK);
            assertEquals(PayOutcome.REJECTED_DEFINITE, second.outcome());
        }
    }

    @Test
    void deliverAllEntitledIsSequentialInClaimOrder(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();
        ledger.balances.put(player, 2_000_000L);
        java.util.List<UUID> order = new java.util.concurrent.CopyOnWriteArrayList<>();
        LoungeClaimService.ItemDeliverer recording = new LoungeClaimService.ItemDeliverer() {
            @Override
            public boolean hasSpace(UUID playerUuid) {
                return true;
            }

            @Override
            public DeliveryOutcome deliver(UUID playerUuid, LoungeType loungeType, UUID id, String payload) {
                order.add(id);
                return DeliveryOutcome.GIVEN;
            }
        };

        try (LoungeDatabase db = openDb(tempDir.resolve("claim-order.db"), 0)) {
            LoungeClaimService claims = service(db, ledger);
            UUID op1 = UUID.randomUUID();
            UUID legacyOp = UUID.randomUUID();
            UUID op2 = UUID.randomUUID();
            seedEntitledPickup(db, claims, op1, player, LoungeType.DARTS, 1000L);
            // Legacy PURCHASE rows are skipped by deliverAllEntitled even when ENTITLED.
            seedPurchaseRow(db, legacyOp, player, LoungeType.BILLIARDS, ClaimState.ENTITLED, 100_000L, 1500L);
            seedEntitledPickup(db, claims, op2, player, LoungeType.BILLIARDS, 2000L);
            var outcomes = claims.deliverAllEntitled(player, recording, 3000L).join();
            assertEquals(2, outcomes.size());
            assertEquals(java.util.List.of(op1, op2), order);
            assertEquals(ClaimState.ENTITLED, db.findClaimByOpId(legacyOp).orElseThrow().state());
        }
    }

    @Test
    void deliveringRecoveryConvergesEvenWhenInventoryNowFull(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakeClaimLedger ledger = new FakeClaimLedger();
        ledger.balances.put(player, 1_000_000L);
        FakeDeliverer deliverer = new FakeDeliverer();

        try (LoungeDatabase db = openDb(tempDir.resolve("claim-delivering-full.db"), 0)) {
            LoungeClaimService claims = service(db, ledger);
            seedEntitledPickup(db, claims, opId, player, LoungeType.BILLIARDS, 1000L);
            // Granted into the final slot, then crashed before DELIVERED persisted; inventory
            // is now full, so hasSpace would say false and must not block convergence.
            deliverer.givenOps.add(opId);
            delibererMarkGiven(deliverer);
            assertTrue(db.transitionClaimState(opId, ClaimState.DELIVERING, 2000L));
            deliverer.space = false;

            var outcome = claims.deliverPending(opId, deliverer, 3000L).join();
            assertEquals(ClaimState.DELIVERED, outcome.state());
            assertEquals(ClaimState.DELIVERED, db.findClaimByOpId(opId).orElseThrow().state());
            assertEquals(1, deliverer.giveCount.get());
        }
    }
}
