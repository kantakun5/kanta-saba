package dev.fugu.lounge.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpKind;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpRecord;
import dev.fugu.lounge.db.LoungeDatabase.WagerLegRecord;
import dev.fugu.lounge.db.LoungeDatabase.WagerLegState;
import dev.fugu.lounge.db.LoungeDatabase.WagerTxRecord;
import dev.fugu.lounge.db.LoungeDatabase.WagerTxState;
import dev.fugu.lounge.economy.LoungeEconomy.HoldLookup;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.OpenHoldInfo;
import dev.fugu.lounge.economy.LoungeEconomy.OpenHoldsQueryResult;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.economy.WagerEscrowCoordinator.LockResult;
import dev.fugu.lounge.economy.WagerEscrowCoordinator.SettleResult;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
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

class WagerEscrowCoordinatorTest {

    /** Opens a DB and completes startup recovery (financial gate open), as plugin startup does. */
    private static LoungeDatabase openDb(Path path) throws IOException {
        LoungeDatabase db = new LoungeDatabase(path);
        db.completeStartupRecovery();
        return db;
    }

    private static LoungeDatabase openDb(Path path, int backupGenerations) throws IOException {
        LoungeDatabase db = new LoungeDatabase(path, backupGenerations);
        db.completeStartupRecovery();
        return db;
    }

    private enum QueryMode { CONFIRMED, UNAVAILABLE, ERROR }

    private static final class FakeLedger implements Ledger {
        record Hold(UUID from, UUID to, long minor, String status) {}

        final Map<UUID, Long> balances = new HashMap<>();
        final Map<String, Hold> holds = new HashMap<>();
        final Map<String, Pay> idempotentCache = new HashMap<>();
        final Set<String> transientUnknownSteps = new HashSet<>();
        final Map<String, CompletableFuture<Void>> stepGates = new HashMap<>();
        final AtomicInteger sourceCalls = new AtomicInteger();
        final AtomicInteger holdCalls = new AtomicInteger();
        final AtomicInteger captureCalls = new AtomicInteger();
        final AtomicInteger releaseCalls = new AtomicInteger();
        final AtomicInteger transferCalls = new AtomicInteger();
        final AtomicInteger seq = new AtomicInteger();
        volatile QueryMode queryMode = QueryMode.CONFIRMED;
        volatile String currency = "fugu_coin";

        @Override
        public String currencyId() {
            return currency;
        }

        void setBalance(UUID player, long minor) {
            balances.put(player, minor);
        }

        long balanceOf(UUID player) {
            return balances.getOrDefault(player, 0L);
        }

        long totalCoins() {
            long sum = 0L;
            for (Long v : balances.values()) {
                sum += v;
            }
            for (Hold h : holds.values()) {
                if ("HELD".equals(h.status())) {
                    sum += h.minor();
                }
            }
            return sum;
        }

        private <T> CompletableFuture<T> gate(String step, java.util.function.Supplier<CompletableFuture<T>> next) {
            CompletableFuture<Void> gate = stepGates.remove(step);
            if (gate == null) {
                return null;
            }
            return gate.thenCompose(ignored -> next.get());
        }

        @Override
        public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
            return CompletableFuture.completedFuture(balances.getOrDefault(playerId, 0L));
        }

        @Override
        public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
            sourceCalls.incrementAndGet();
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
            holdCalls.incrementAndGet();
            CompletableFuture<Pay> gated = gate(step, () -> holdFunds(opId, step, from, to, minor));
            if (gated != null) {
                return gated;
            }
            String key = opId + ":" + step;
            if (transientUnknownSteps.remove(step)) {
                return CompletableFuture.completedFuture(Pay.bad(FuguErrorCode.COMMIT_UNKNOWN));
            }
            if (idempotentCache.containsKey(key)) {
                return CompletableFuture.completedFuture(idempotentCache.get(key));
            }
            long bal = balances.getOrDefault(from, 0L);
            if (bal < minor) {
                return CompletableFuture.completedFuture(Pay.bad(true));
            }
            balances.put(from, bal - minor);
            String holdId = "h-" + seq.incrementAndGet();
            holds.put(holdId, new Hold(from, to, minor, "HELD"));
            Pay res = Pay.good(holdId);
            idempotentCache.put(key, res);
            return CompletableFuture.completedFuture(res);
        }

        @Override
        public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
            captureCalls.incrementAndGet();
            CompletableFuture<Pay> gated = gate(step, () -> captureHold(opId, step, holdOperationId));
            if (gated != null) {
                return gated;
            }
            String key = opId + ":" + step;
            if (transientUnknownSteps.remove(step)) {
                return CompletableFuture.completedFuture(Pay.bad(FuguErrorCode.COMMIT_UNKNOWN));
            }
            if (idempotentCache.containsKey(key)) {
                return CompletableFuture.completedFuture(idempotentCache.get(key));
            }
            Hold h = holds.get(holdOperationId);
            if (h == null || !"HELD".equals(h.status())) {
                return CompletableFuture.completedFuture(Pay.bad(false));
            }
            holds.put(holdOperationId, new Hold(h.from(), h.to(), h.minor(), "COMMITTED"));
            balances.put(h.to(), balances.getOrDefault(h.to(), 0L) + h.minor());
            Pay res = Pay.good(holdOperationId);
            idempotentCache.put(key, res);
            return CompletableFuture.completedFuture(res);
        }

        @Override
        public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
            releaseCalls.incrementAndGet();
            CompletableFuture<Pay> gated = gate(step, () -> releaseHold(opId, step, holdOperationId));
            if (gated != null) {
                return gated;
            }
            String key = opId + ":" + step;
            if (transientUnknownSteps.remove(step)) {
                return CompletableFuture.completedFuture(Pay.bad(FuguErrorCode.COMMIT_UNKNOWN));
            }
            if (idempotentCache.containsKey(key)) {
                return CompletableFuture.completedFuture(idempotentCache.get(key));
            }
            Hold h = holds.get(holdOperationId);
            if (h == null || !"HELD".equals(h.status())) {
                return CompletableFuture.completedFuture(Pay.bad(false));
            }
            holds.put(holdOperationId, new Hold(h.from(), h.to(), h.minor(), "RELEASED"));
            balances.put(h.from(), balances.getOrDefault(h.from(), 0L) + h.minor());
            Pay res = Pay.good(holdOperationId);
            idempotentCache.put(key, res);
            return CompletableFuture.completedFuture(res);
        }

        @Override
        public CompletableFuture<Pay> transfer(UUID opId, String step, UUID from, UUID to, long minor, String reason) {
            transferCalls.incrementAndGet();
            CompletableFuture<Pay> gated = gate(step, () -> transfer(opId, step, from, to, minor, reason));
            if (gated != null) {
                return gated;
            }
            String key = opId + ":" + step;
            if (transientUnknownSteps.remove(step)) {
                return CompletableFuture.completedFuture(Pay.bad(FuguErrorCode.COMMIT_UNKNOWN));
            }
            if (idempotentCache.containsKey(key)) {
                return CompletableFuture.completedFuture(idempotentCache.get(key));
            }
            long bal = balances.getOrDefault(from, 0L);
            if (bal < minor) {
                return CompletableFuture.completedFuture(Pay.bad(true));
            }
            balances.put(from, bal - minor);
            balances.put(to, balances.getOrDefault(to, 0L) + minor);
            Pay res = Pay.good("tx-" + seq.incrementAndGet());
            idempotentCache.put(key, res);
            return CompletableFuture.completedFuture(res);
        }

        @Override
        public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
            Hold h = holds.get(holdOperationId);
            if (h == null) {
                return CompletableFuture.completedFuture(HoldLookup.NOT_FOUND);
            }
            return CompletableFuture.completedFuture(switch (h.status()) {
                case "HELD" -> HoldLookup.HELD;
                case "COMMITTED" -> HoldLookup.COMMITTED;
                case "RELEASED" -> HoldLookup.RELEASED;
                default -> HoldLookup.UNKNOWN;
            });
        }

        @Override
        public CompletableFuture<OpenHoldsQueryResult> queryOpenHolds(UUID playerId, String reason) {
            if (queryMode == QueryMode.UNAVAILABLE) {
                return CompletableFuture.completedFuture(new OpenHoldsQueryResult.Unavailable("fake unavailable"));
            }
            if (queryMode == QueryMode.ERROR) {
                return CompletableFuture.completedFuture(new OpenHoldsQueryResult.Error("fake error"));
            }
            List<OpenHoldInfo> out = new ArrayList<>();
            for (Map.Entry<String, Hold> entry : holds.entrySet()) {
                Hold h = entry.getValue();
                if ("HELD".equals(h.status()) && playerId.equals(h.from())) {
                    out.add(new OpenHoldInfo(entry.getKey(), h.from(), h.to(), h.minor(), "lounge"));
                }
            }
            return CompletableFuture.completedFuture(new OpenHoldsQueryResult.Confirmed(List.copyOf(out)));
        }
    }

    @Test
    void winConservesExactCoinsWithZeroSourceIssuance(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 100_000L);
        ledger.setBalance(p2, 100_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("escrow.db"))) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            LockResult locked = coord.lockBoth(matchId, p1, p2, 50_000L, 1000L).join();
            assertTrue(locked.ok());
            assertEquals(50_000L, ledger.balances.get(p1));
            assertEquals(50_000L, ledger.balances.get(p2));
            assertEquals(200_000L, ledger.totalCoins());

            SettleResult settled = coord.settleWinner(matchId, p2, p1, 2000L).join();
            assertTrue(settled.ok());
            assertFalse(settled.queuedRetry());
            assertEquals(50_000L, ledger.balances.get(p1));
            assertEquals(150_000L, ledger.balances.get(p2));
            assertEquals(200_000L, ledger.totalCoins());
            assertEquals(0, ledger.sourceCalls.get());
            WagerTxRecord settlement = db.findWagerTx(matchId + ":settlement").orElseThrow();
            assertEquals(WagerTxState.SETTLED, settlement.state());
        }
    }

    @Test
    void rollsBackFirstHoldWhenSecondPlayerHasInsufficientFunds(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 100_000L);
        ledger.setBalance(p2, 1_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("nsf.db"))) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            LockResult locked = coord.lockBoth(UUID.randomUUID(), p1, p2, 50_000L, 1000L).join();
            assertFalse(locked.ok());
            assertTrue(locked.nsf());
            assertEquals(p2, locked.failedPlayer());
            assertTrue(locked.rolledBackCleanly());
            assertEquals(100_000L, ledger.balances.get(p1));
            assertEquals(1_000L, ledger.balances.get(p2));
            assertEquals(0, coord.activeCount());
        }
    }

    @Test
    void shutdownCancelsAllActiveEscrowsAndRetriesCommitUnknownIdempotently(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 80_000L);
        ledger.setBalance(p2, 80_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("retry.db"))) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID m1 = UUID.randomUUID();
            assertTrue(coord.lockBoth(m1, p1, p2, 30_000L, 1000L).join().ok());
            coord.cancelAllActive(2000L).join();
            assertEquals(80_000L, ledger.balances.get(p1));
            assertEquals(80_000L, ledger.balances.get(p2));
            assertEquals(0, coord.activeCount());

            // Now test COMMIT_UNKNOWN during settleWinner + retryPendingOps idempotency
            UUID m2 = UUID.randomUUID();
            assertTrue(coord.lockBoth(m2, p1, p2, 20_000L, 3000L).join().ok());
            ledger.transientUnknownSteps.add("cap-loser");
            SettleResult partial = coord.settleWinner(m2, p1, p2, 4000L).join();
            assertFalse(partial.ok());
            assertTrue(partial.queuedRetry());
            assertEquals(1, db.listAllPendingOps().size());

            int resolved = coord.retryPendingOps(10_000L);
            assertEquals(1, resolved);
            assertTrue(db.listAllPendingOps().isEmpty());
            assertEquals(100_000L, ledger.balances.get(p1));
            assertEquals(60_000L, ledger.balances.get(p2));
            assertEquals(0, ledger.sourceCalls.get());
        }
    }

    @Test
    void multiPlayerGroupEscrowSettlesUnevenPokerPayoutsWithZeroSumAndZeroSource(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        UUID p4 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);
        ledger.setBalance(p3, 50_000L);
        ledger.setBalance(p4, 50_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("group.db"))) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            LockResult lock = coord.lockGroup(matchId, List.of(p1, p2, p3, p4), 10_000L, 1000L).join();
            assertTrue(lock.ok());
            assertEquals(1, coord.activeCount());
            assertEquals(200_000L, ledger.totalCoins());
            // Group holds sit in the escrow account, not with the next player.
            for (FakeLedger.Hold hold : ledger.holds.values()) {
                assertEquals(WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT, hold.to());
            }

            // Reject non-zero-sum payouts strictly without releasing
            assertThrows(IllegalArgumentException.class, () -> coord.settleMultiPlayerPayouts(
                    matchId, Map.of(p1, 25_000L, p2, 16_000L, p3, 0L, p4, 0L), 2000L));
            assertEquals(1, coord.activeCount());

            SettleResult settled = coord.settleMultiPlayerPayouts(
                    matchId, Map.of(p1, 22_000L, p2, 15_000L, p3, 3_000L, p4, 0L), 2000L).join();
            assertTrue(settled.ok());
            assertFalse(settled.queuedRetry());
            assertEquals(0, coord.activeCount());
            assertEquals(62_000L, ledger.balances.get(p1));
            assertEquals(55_000L, ledger.balances.get(p2));
            assertEquals(43_000L, ledger.balances.get(p3));
            assertEquals(40_000L, ledger.balances.get(p4));
            assertEquals(200_000L, ledger.totalCoins());
            assertEquals(0, ledger.sourceCalls.get());
            assertEquals(0L, ledger.balanceOf(WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT));
            assertEquals(WagerTxState.SETTLED,
                    db.findWagerTx(matchId + ":settlement").orElseThrow().state());
        }
    }

    @Test
    void multiPlayerGroupEscrowRollsBackAllPriorHoldsOnNsfAndCancelsOnShutdown(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 30_000L);
        ledger.setBalance(p2, 30_000L);
        ledger.setBalance(p3, 5_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("group_nsf.db"))) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            LockResult failed = coord.lockGroup(matchId, List.of(p1, p2, p3), 10_000L, 1000L).join();
            assertFalse(failed.ok());
            assertTrue(failed.nsf());
            assertEquals(p3, failed.failedPlayer());
            assertTrue(failed.rolledBackCleanly());
            assertEquals(30_000L, ledger.balances.get(p1));
            assertEquals(30_000L, ledger.balances.get(p2));
            assertEquals(5_000L, ledger.balances.get(p3));
            assertEquals(0, coord.activeCount());

            ledger.setBalance(p3, 30_000L);
            UUID m2 = UUID.randomUUID();
            assertTrue(coord.lockGroup(m2, List.of(p1, p2, p3), 10_000L, 2000L).join().ok());
            assertEquals(1, coord.activeCount());
            coord.cancelAllActive(3000L).join();
            assertEquals(0, coord.activeCount());
            assertEquals(30_000L, ledger.balances.get(p1));
            assertEquals(30_000L, ledger.balances.get(p2));
            assertEquals(30_000L, ledger.balances.get(p3));
            assertEquals(0, ledger.sourceCalls.get());
        }
    }

    @Test
    void multiPlayerTransientCaptureFailureBlocksTransfersUntilResume(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);
        ledger.setBalance(p3, 50_000L);
        UUID escrow = WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT;

        try (LoungeDatabase db = openDb(tempDir.resolve("group_rel_fail.db"))) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockGroup(matchId, List.of(p1, p2, p3), 10_000L, 1000L).join().ok());

            ledger.transientUnknownSteps.add("grp-cap-l-2");
            SettleResult partial = coord.settleMultiPlayerPayouts(
                    matchId, Map.of(p1, 16_000L, p2, 14_000L, p3, 0L), 2000L).join();
            assertFalse(partial.ok());
            assertTrue(partial.queuedRetry());
            assertFalse(coord.isSettling(p3));

            // Capture unconfirmed: winners released their own holds but got NO slice from p3 yet.
            assertEquals(50_000L, ledger.balanceOf(p1));
            assertEquals(50_000L, ledger.balanceOf(p2));
            assertEquals(40_000L, ledger.balanceOf(p3));
            assertEquals(0L, ledger.balanceOf(escrow));
            List<WagerLegRecord> legs = db.listWagerLegsByTx(matchId + ":settlement");
            assertEquals(2, legs.stream().filter(leg -> leg.state() == WagerLegState.RELEASED).count());
            assertEquals(3, legs.stream().filter(leg -> !leg.state().isTerminal()).count());

            int transfersBefore = ledger.transferCalls.get();
            SettleResult resumed = coord.resumeRecordedSettlement(matchId, 20_000L).join();
            assertTrue(resumed.ok());
            assertTrue(ledger.transferCalls.get() > transfersBefore);
            assertEquals(56_000L, ledger.balances.get(p1));
            assertEquals(54_000L, ledger.balances.get(p2));
            assertEquals(40_000L, ledger.balances.get(p3));
            assertEquals(0L, ledger.balanceOf(escrow));
            assertEquals(150_000L, ledger.totalCoins());
            assertEquals(0, ledger.sourceCalls.get());

            // Second resume is a no-op: no double payout.
            assertTrue(coord.resumeRecordedSettlement(matchId, 30_000L).join().ok());
            assertEquals(56_000L, ledger.balances.get(p1));
            assertEquals(150_000L, ledger.totalCoins());
        }
    }

    @Test
    void multiPlayerTransientTransferFailureKeepsRemainderInEscrowAndResumes(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);
        ledger.setBalance(p3, 50_000L);
        UUID escrow = WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT;

        try (LoungeDatabase db = openDb(tempDir.resolve("group_hold_fail.db"))) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockGroup(matchId, List.of(p1, p2, p3), 10_000L, 1000L).join().ok());

            ledger.transientUnknownSteps.add("grp-winpay-0");
            SettleResult partial = coord.settleMultiPlayerPayouts(
                    matchId, Map.of(p1, 16_000L, p2, 14_000L, p3, 0L), 2000L).join();
            assertFalse(partial.ok());
            assertTrue(partial.queuedRetry());
            assertFalse(coord.isSettling(p3));

            // Capture confirmed (10k in escrow), first slice unknown, second slice paid: 4k <= 10k captured.
            assertEquals(50_000L, ledger.balanceOf(p1));
            assertEquals(54_000L, ledger.balanceOf(p2));
            assertEquals(40_000L, ledger.balanceOf(p3));
            assertEquals(6_000L, ledger.balanceOf(escrow));
            assertEquals(1, db.listOpenWagerLegs().size());

            SettleResult resumed = coord.resumeRecordedSettlement(matchId, 10_000L).join();
            assertTrue(resumed.ok());
            assertEquals(56_000L, ledger.balances.get(p1));
            assertEquals(54_000L, ledger.balances.get(p2));
            assertEquals(40_000L, ledger.balances.get(p3));
            assertEquals(0L, ledger.balanceOf(escrow));
            assertEquals(150_000L, ledger.totalCoins());
            assertEquals(0, ledger.sourceCalls.get());
            assertTrue(db.listOpenWagerLegs().isEmpty());
        }
    }

    @Test
    void settlingPlayersBlocksConcurrentLocksDuringActiveSettlementAndReleasesOnCompletion(@TempDir Path tempDir)
            throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        UUID p4 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 100_000L);
        ledger.setBalance(p2, 100_000L);
        ledger.setBalance(p3, 100_000L);
        ledger.setBalance(p4, 100_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("group_settling_guard.db"))) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockGroup(matchId, List.of(p1, p2, p3), 10_000L, 1000L).join().ok());

            CompletableFuture<Void> gate = new CompletableFuture<>();
            ledger.stepGates.put("grp-cap-l-2", gate);

            CompletableFuture<SettleResult> settleFuture = coord.settleMultiPlayerPayouts(
                    matchId, Map.of(p1, 15_000L, p2, 15_000L, p3, 0L), 2000L);
            assertFalse(settleFuture.isDone());
            assertTrue(coord.isSettling(p3));
            assertTrue(coord.isSettling(p1));

            LockResult blockedBoth = coord.lockBoth(UUID.randomUUID(), p3, p1, 5_000L, 2500L).join();
            assertFalse(blockedBoth.ok());
            assertFalse(blockedBoth.nsf());
            assertEquals(p3, blockedBoth.failedPlayer());
            assertEquals(FuguErrorCode.PREFLIGHT_FAILED, blockedBoth.errorCode());

            LockResult blockedGroup = coord.lockGroup(UUID.randomUUID(), List.of(p4, p3), 5_000L, 2500L).join();
            assertFalse(blockedGroup.ok());
            assertFalse(blockedGroup.nsf());
            assertEquals(p3, blockedGroup.failedPlayer());
            assertEquals(FuguErrorCode.PREFLIGHT_FAILED, blockedGroup.errorCode());

            gate.complete(null);
            SettleResult settled = settleFuture.join();
            assertTrue(settled.ok());
            assertFalse(settled.queuedRetry());
            assertFalse(coord.isSettling(p3));
            assertTrue(db.listOpenWagerLegs().isEmpty());

            UUID nextMatch = UUID.randomUUID();
            assertTrue(coord.lockBoth(nextMatch, p3, p1, 5_000L, 3000L).join().ok());
            assertTrue(coord.settleWinner(nextMatch, p1, p3, 3500L).join().ok());
            assertEquals(400_000L, ledger.totalCoins());
        }
    }

    @Test
    void durableIntentFailureAndClosedGateNeverCallLedger(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 100_000L);
        ledger.setBalance(p2, 100_000L);

        LoungeDatabase db = openDb(tempDir.resolve("closed.db"), 0);
        WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
        UUID matchId = UUID.randomUUID();
        assertTrue(coord.lockBoth(matchId, p1, p2, 10_000L, 1000L).join().ok());
        int capturesBefore = ledger.captureCalls.get();
        int releasesBefore = ledger.releaseCalls.get();
        db.close();

        // Settlement plan cannot be persisted on a closed DB: no capture/release may be issued.
        SettleResult result = coord.settleWinner(matchId, p1, p2, 2000L).join();
        assertFalse(result.ok());
        assertTrue(result.queuedRetry());
        assertEquals(capturesBefore, ledger.captureCalls.get());
        assertEquals(releasesBefore, ledger.releaseCalls.get());

        // Closed DB gate: fresh locks are refused before any hold call.
        int holdsBefore = ledger.holdCalls.get();
        LockResult locked = new WagerEscrowCoordinator(ledger, db)
                .lockBoth(UUID.randomUUID(), p1, p2, 10_000L, 3000L).join();
        assertFalse(locked.ok());
        assertEquals(holdsBefore, ledger.holdCalls.get());
    }

    @Test
    void shutdownLeavesDecidedSettlementForResumeWithoutBlanketRefund(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);
        ledger.setBalance(p3, 50_000L);

        Path dbPath = tempDir.resolve("restart.db");
        UUID matchId = UUID.randomUUID();
        try (LoungeDatabase db = openDb(dbPath, 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            assertTrue(coord.lockGroup(matchId, List.of(p1, p2, p3), 10_000L, 1000L).join().ok());
            ledger.transientUnknownSteps.add("grp-cap-l-2");
            SettleResult partial = coord.settleMultiPlayerPayouts(
                    matchId, Map.of(p1, 20_000L, p2, 10_000L, p3, 0L), 2000L).join();
            assertTrue(partial.queuedRetry());

            long p1Before = ledger.balanceOf(p1);
            long p3Before = ledger.balanceOf(p3);
            coord.shutdown();
            assertTrue(coord.isShutdown());
            assertFalse(db.isAcceptingFinancialOps());
            // Shutdown itself moved no money (no blanket refund of the decided match).
            assertEquals(p1Before, ledger.balanceOf(p1));
            assertEquals(p3Before, ledger.balanceOf(p3));

            // Cancel must refuse a decided match.
            SettleResult cancel = coord.cancelAndReleaseGroup(matchId, 3000L).join();
            assertFalse(cancel.ok());
            assertTrue(cancel.queuedRetry());
            assertEquals(p3Before, ledger.balanceOf(p3));
        }

        // Restart: a fresh coordinator over the same DB resumes the identical decision.
        try (LoungeDatabase db = openDb(dbPath, 0)) {
            WagerEscrowCoordinator restarted = new WagerEscrowCoordinator(ledger, db);
            SettleResult resumed = restarted.resumeRecordedSettlement(matchId, 10_000L).join();
            assertTrue(resumed.ok());
            assertEquals(60_000L, ledger.balanceOf(p1));
            assertEquals(50_000L, ledger.balanceOf(p2));
            assertEquals(40_000L, ledger.balanceOf(p3));
            assertEquals(0L, ledger.balanceOf(WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT));
            assertEquals(150_000L, ledger.totalCoins());
        }
    }

    @Test
    void recoveryWithUnavailableOrErrorQueryDecidesNothing(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("recover-unavail.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            assertTrue(coord.lockBoth(UUID.randomUUID(), p1, p2, 10_000L, 1000L).join().ok());
            assertEquals(40_000L, ledger.balanceOf(p1));

            // Simulate a server restart: a fresh coordinator has no in-memory active escrow,
            // so recorded undecided holds become recoverable (live matches stay protected).
            WagerEscrowCoordinator restarted = new WagerEscrowCoordinator(ledger, db);

            ledger.queryMode = QueryMode.UNAVAILABLE;
            var report = restarted.recoverOpenHolds(p1, 2000L).join();
            assertFalse(report.confirmed());
            assertEquals(0, report.released());
            assertEquals(40_000L, ledger.balanceOf(p1));

            ledger.queryMode = QueryMode.ERROR;
            var errorReport = restarted.recoverOpenHolds(p1, 3000L).join();
            assertFalse(errorReport.confirmed());
            assertEquals(40_000L, ledger.balanceOf(p1));

            ledger.queryMode = QueryMode.CONFIRMED;
            var recovered = restarted.recoverOpenHolds(p1, 4000L).join();
            assertTrue(recovered.confirmed());
            assertEquals(1, recovered.released());
            assertEquals(50_000L, ledger.balanceOf(p1));
        }
    }

    @Test
    void unknownOwnershipHoldIsQuarantinedNotBulkReleased(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID someone = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("quarantine.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            // A ledger hold with no DB ownership record (legacy orphan).
            Pay held = ledger.holdFunds(UUID.randomUUID(), "orphan", p1, someone, 10_000L).join();
            assertTrue(held.ok());
            assertEquals(40_000L, ledger.balanceOf(p1));

            var report = coord.recoverOpenHolds(p1, 2000L).join();
            assertTrue(report.confirmed());
            assertEquals(0, report.released());
            assertEquals(1, report.quarantined());
            assertEquals(40_000L, ledger.balanceOf(p1));
            assertEquals("HELD", ledger.holds.get(held.operationId()).status());

            WagerTxRecord quarantine = db.findWagerTx("quarantine:" + held.operationId()).orElseThrow();
            assertEquals(WagerTxState.QUARANTINED, quarantine.state());
            assertEquals(p1, quarantine.playerUuid());
        }
    }

    @Test
    void recoverAllRecordedStatesReleasesUndecidedResumesDecidedAndOpensGate(@TempDir Path tempDir) throws IOException {
        UUID a1 = UUID.randomUUID();
        UUID a2 = UUID.randomUUID();
        UUID b1 = UUID.randomUUID();
        UUID b2 = UUID.randomUUID();
        UUID b3 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(a1, 50_000L);
        ledger.setBalance(a2, 50_000L);
        ledger.setBalance(b1, 50_000L);
        ledger.setBalance(b2, 50_000L);
        ledger.setBalance(b3, 50_000L);

        Path dbPath = tempDir.resolve("recover-all.db");
        UUID decidedMatch = UUID.randomUUID();
        try (LoungeDatabase db = openDb(dbPath, 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            assertTrue(coord.lockBoth(UUID.randomUUID(), a1, a2, 10_000L, 1000L).join().ok());
            assertTrue(coord.lockGroup(decidedMatch, List.of(b1, b2, b3), 10_000L, 1000L).join().ok());
            ledger.transientUnknownSteps.add("grp-cap-l-2");
            assertTrue(coord.settleMultiPlayerPayouts(
                    decidedMatch, Map.of(b1, 20_000L, b2, 10_000L, b3, 0L), 2000L).join().queuedRetry());
            coord.shutdown();
        }

        // Raw reopen: gate starts closed and recoverAllRecordedStates must open it.
        try (LoungeDatabase db = new LoungeDatabase(dbPath, 0)) {
            assertFalse(db.isAcceptingFinancialOps());
            WagerEscrowCoordinator restarted = new WagerEscrowCoordinator(ledger, db);
            var report = restarted.recoverAllRecordedStates(10_000L);
            assertTrue(report.financialGateOpened());
            assertTrue(db.isAcceptingFinancialOps());
            assertTrue(db.isStartupRecoveryComplete());
            assertEquals(50_000L, ledger.balanceOf(a1));
            assertEquals(50_000L, ledger.balanceOf(a2));
            assertEquals(60_000L, ledger.balanceOf(b1));
            assertEquals(50_000L, ledger.balanceOf(b2));
            assertEquals(40_000L, ledger.balanceOf(b3));
            assertEquals(250_000L, ledger.totalCoins());
            assertEquals(0L, ledger.balanceOf(WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT));
        }
    }

    @Test
    void perMatchFundsAreIndependentOfSharedEscrowBalanceAndMarketDecoy(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        UUID escrow = WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT;
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);
        ledger.setBalance(p3, 50_000L);
        // Market money sitting in the same system account must never fund this match.
        ledger.setBalance(escrow, 999_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("isolation.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockGroup(matchId, List.of(p1, p2, p3), 10_000L, 1000L).join().ok());
            ledger.transientUnknownSteps.add("grp-cap-l-2");
            SettleResult partial = coord.settleMultiPlayerPayouts(
                    matchId, Map.of(p1, 20_000L, p2, 10_000L, p3, 0L), 2000L).join();
            assertTrue(partial.queuedRetry());
            // Winner received nothing from the decoy balance while capture was unconfirmed.
            assertEquals(50_000L, ledger.balanceOf(p1));
            assertEquals(999_000L, ledger.balanceOf(escrow));

            assertTrue(coord.resumeRecordedSettlement(matchId, 5000L).join().ok());
            assertEquals(60_000L, ledger.balanceOf(p1));
            assertEquals(999_000L, ledger.balanceOf(escrow));
        }
    }

    @Test
    void recordDecisionAndSettleWorksForTwoPlayerGroupViaEscrow(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 30_000L);
        ledger.setBalance(p2, 30_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("decision.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockGroup(matchId, List.of(p1, p2), 10_000L, 1000L).join().ok());
            SettleResult settled = coord.recordDecisionAndSettle(
                    matchId, Map.of(p1, 20_000L, p2, 0L), "winner=p1", 2000L).join();
            assertTrue(settled.ok());
            assertEquals(40_000L, ledger.balanceOf(p1));
            assertEquals(20_000L, ledger.balanceOf(p2));
            assertEquals(0L, ledger.balanceOf(WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT));
            assertTrue(db.listAllPendingOps().isEmpty());
        }
    }

    @Test
    void activeMatchHoldIsNeverReleasedByJoinRecovery(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("active-recover.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockBoth(matchId, p1, p2, 10_000L, 1000L).join().ok());
            int releasesBefore = ledger.releaseCalls.get();

            // Mid-match relogin must not free the stake (no risk-free gambling exploit).
            var report = coord.recoverPlayerOnJoin(p1, 2000L).join();
            assertEquals(0, report.released());
            assertEquals(releasesBefore, ledger.releaseCalls.get());
            assertEquals(40_000L, ledger.balanceOf(p1));
            assertEquals(40_000L, ledger.balanceOf(p2));
            for (FakeLedger.Hold hold : ledger.holds.values()) {
                assertEquals("HELD", hold.status());
            }
        }
    }

    @Test
    void lockingMatchHoldIsNeverReleasedByJoinRecovery(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("locking-recover.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            CompletableFuture<Void> gate = new CompletableFuture<>();
            ledger.stepGates.put("hold-b", gate);
            var lockFuture = coord.lockBoth(UUID.randomUUID(), p1, p2, 10_000L, 1000L);
            assertFalse(lockFuture.isDone());
            assertEquals(0, ledger.releaseCalls.get());

            coord.recoverPlayerOnJoin(p1, 2000L).join();
            assertEquals(0, ledger.releaseCalls.get());

            gate.complete(null);
            assertTrue(lockFuture.join().ok());
            assertEquals(40_000L, ledger.balanceOf(p1));
            assertEquals(40_000L, ledger.balanceOf(p2));
        }
    }

    @Test
    void recordDecisionOnOneVersusOneNeverTouchesEscrowAccount(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID escrow = WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT;
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 30_000L);
        ledger.setBalance(p2, 30_000L);
        ledger.setBalance(escrow, 999_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("one-vs-one.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockBoth(matchId, p1, p2, 10_000L, 1000L).join().ok());
            int transfersBefore = ledger.transferCalls.get();

            SettleResult settled = coord.recordDecisionAndSettle(
                    matchId, Map.of(p1, 20_000L, p2, 0L), "winner=p1", 2000L).join();
            assertTrue(settled.ok());
            assertEquals(40_000L, ledger.balanceOf(p1));
            assertEquals(20_000L, ledger.balanceOf(p2));
            assertEquals(999_000L, ledger.balanceOf(escrow));
            assertEquals(transfersBefore, ledger.transferCalls.get());
            assertTrue(db.listWagerLegsByTx(matchId + ":settlement").stream()
                    .noneMatch(leg -> "TRANSFER_OUT".equals(leg.legKind())));
        }
    }

    @Test
    void recordDecisionPartialOneVersusOnePayoutIsRefusedWithoutMovingMoney(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID escrow = WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT;
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);
        ledger.setBalance(escrow, 999_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("one-vs-one-partial.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockBoth(matchId, p1, p2, 10_000L, 1000L).join().ok());
            int capturesBefore = ledger.captureCalls.get();

            SettleResult refused = coord.recordDecisionAndSettle(
                    matchId, Map.of(p1, 15_000L, p2, 5_000L), "partial", 2000L).join();
            assertFalse(refused.ok());
            assertTrue(refused.queuedRetry());
            assertEquals(capturesBefore, ledger.captureCalls.get());
            assertEquals(0, ledger.transferCalls.get());
            assertEquals(40_000L, ledger.balanceOf(p1));
            assertEquals(40_000L, ledger.balanceOf(p2));
            assertEquals(999_000L, ledger.balanceOf(escrow));
        }
    }

    @Test
    void alreadyDecidedMatchCannotBeReDecidedOrDoublePaid(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);
        ledger.setBalance(p3, 50_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("redecide.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockGroup(matchId, List.of(p1, p2, p3), 10_000L, 1000L).join().ok());
            assertTrue(coord.recordDecisionAndSettle(
                    matchId, Map.of(p1, 20_000L, p2, 10_000L, p3, 0L), "first", 2000L).join().ok());
            assertEquals(60_000L, ledger.balanceOf(p1));
            int legsBefore = db.listWagerLegsByTx(matchId + ":settlement").size();
            int transfersBefore = ledger.transferCalls.get();
            // HOLD rows reached terminal states: nothing of this match stays open.
            assertTrue(db.listOpenWagerTx().stream()
                    .noneMatch(tx -> tx.matchId().equals(matchId)));

            SettleResult again = coord.recordDecisionAndSettle(
                    matchId, Map.of(p1, 15_000L, p2, 15_000L, p3, 0L), "second", 3000L).join();
            assertTrue(again.ok());
            assertEquals(60_000L, ledger.balanceOf(p1));
            assertEquals(50_000L, ledger.balanceOf(p2));
            assertEquals(40_000L, ledger.balanceOf(p3));
            assertEquals(transfersBefore, ledger.transferCalls.get());
            assertEquals(legsBefore, db.listWagerLegsByTx(matchId + ":settlement").size());
            assertEquals(0L, ledger.balanceOf(WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT));
        }
    }

    @Test
    void financialGateStartsClosedAndUnconfirmedRecoveryKeepsItClosed(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("gate-closed.db"), 0)) {
            assertFalse(db.isAcceptingFinancialOps());
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            int holdsBefore = ledger.holdCalls.get();
            LockResult refused = coord.lockBoth(UUID.randomUUID(), p1, p2, 10_000L, 1000L).join();
            assertFalse(refused.ok());
            assertEquals(holdsBefore, ledger.holdCalls.get());

            // Seed a recorded open hold directly (as if from a previous process).
            UUID matchId = UUID.randomUUID();
            Pay held = ledger.holdFunds(matchId, "hold-a", p1, p2, 10_000L).join();
            assertTrue(held.ok());
            db.upsertWagerTx(new WagerTxRecord(matchId + ":hold-a", matchId, p1, p2, "HOLD", "fugu_coin",
                    10_000L, held.operationId(), "hold-a", "lng-seed", WagerTxState.HELD, "index=0",
                    0, 1000L, 1000L, 1000L));

            ledger.queryMode = QueryMode.UNAVAILABLE;
            var unconfirmed = coord.recoverAllRecordedStates(2000L);
            assertFalse(unconfirmed.financialGateOpened());
            assertFalse(db.isAcceptingFinancialOps());
            assertEquals(40_000L, ledger.balanceOf(p1));

            ledger.queryMode = QueryMode.CONFIRMED;
            var confirmed = coord.recoverAllRecordedStates(3000L);
            assertTrue(confirmed.financialGateOpened());
            assertTrue(db.isAcceptingFinancialOps());
            assertEquals(50_000L, ledger.balanceOf(p1));
        }
    }

    @Test
    void recordedDecisionCheckFailsClosedWhenDbIsGone(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);
        ledger.setBalance(p3, 50_000L);

        LoungeDatabase db = openDb(tempDir.resolve("failclosed.db"), 0);
        WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
        UUID matchId = UUID.randomUUID();
        assertTrue(coord.lockGroup(matchId, List.of(p1, p2, p3), 10_000L, 1000L).join().ok());
        ledger.transientUnknownSteps.add("grp-cap-l-2");
        assertTrue(coord.settleMultiPlayerPayouts(
                matchId, Map.of(p1, 20_000L, p2, 10_000L, p3, 0L), 2000L).join().queuedRetry());
        db.close();

        int releasesBefore = ledger.releaseCalls.get();
        WagerEscrowCoordinator fresh = new WagerEscrowCoordinator(ledger, db);
        SettleResult cancel = fresh.cancelAndReleaseGroup(matchId, 3000L).join();
        assertFalse(cancel.ok());
        assertTrue(cancel.queuedRetry());
        assertEquals(releasesBefore, ledger.releaseCalls.get());
        assertTrue(db.isDbFailed());
    }

    @Test
    void retryPendingOpsCompletesStuckTransferLegs(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);
        ledger.setBalance(p3, 50_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("retry-legs.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockGroup(matchId, List.of(p1, p2, p3), 10_000L, 1000L).join().ok());
            ledger.transientUnknownSteps.add("grp-winpay-0");
            assertTrue(coord.settleMultiPlayerPayouts(
                    matchId, Map.of(p1, 16_000L, p2, 14_000L, p3, 0L), 2000L).join().queuedRetry());
            assertEquals(6_000L, ledger.balanceOf(WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT));

            int resolved = coord.retryPendingOps(10_000L);
            assertTrue(resolved >= 1);
            assertEquals(56_000L, ledger.balanceOf(p1));
            assertEquals(54_000L, ledger.balanceOf(p2));
            assertEquals(40_000L, ledger.balanceOf(p3));
            assertEquals(0L, ledger.balanceOf(WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT));
            assertEquals(WagerTxState.SETTLED,
                    db.findWagerTx(matchId + ":settlement").orElseThrow().state());
            assertTrue(db.listOpenWagerTx().stream().noneMatch(tx -> tx.matchId().equals(matchId)));
            assertTrue(db.listOpenWagerLegs().isEmpty());
        }
    }

    @Test
    void legacyPendingOpCompletionMarksOneVersusOneLegsSettled(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 80_000L);
        ledger.setBalance(p2, 80_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("legacy-marks.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockBoth(matchId, p1, p2, 20_000L, 1000L).join().ok());
            ledger.transientUnknownSteps.add("cap-loser");
            assertTrue(coord.settleWinner(matchId, p1, p2, 2000L).join().queuedRetry());

            assertEquals(1, coord.retryPendingOps(10_000L));
            assertEquals(100_000L, ledger.balanceOf(p1));
            assertEquals(60_000L, ledger.balanceOf(p2));
            assertEquals(WagerTxState.SETTLED,
                    db.findWagerTx(matchId + ":settlement").orElseThrow().state());
            assertTrue(db.listWagerLegsByTx(matchId + ":settlement").stream()
                    .allMatch(leg -> leg.state().isTerminal()));
            assertTrue(db.listOpenWagerTx().stream().noneMatch(tx -> tx.matchId().equals(matchId)));
        }
    }

    @Test
    void winnerIsSettlingProtectedDuringTransferLeg(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 100_000L);
        ledger.setBalance(p2, 100_000L);
        ledger.setBalance(p3, 100_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("winner-settling.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockGroup(matchId, List.of(p1, p2, p3), 10_000L, 1000L).join().ok());
            CompletableFuture<Void> gate = new CompletableFuture<>();
            ledger.stepGates.put("grp-winpay-0", gate);

            var settleFuture = coord.settleMultiPlayerPayouts(
                    matchId, Map.of(p1, 16_000L, p2, 14_000L, p3, 0L), 2000L);
            assertFalse(settleFuture.isDone());
            assertTrue(coord.isSettling(p1));
            LockResult blocked = coord.lockBoth(UUID.randomUUID(), p1, p3, 5_000L, 2500L).join();
            assertFalse(blocked.ok());
            assertEquals(p1, blocked.failedPlayer());

            gate.complete(null);
            assertTrue(settleFuture.join().ok());
            assertFalse(coord.isSettling(p1));
        }
    }

    @Test
    void secondHoldHeldTransitionFailureRollsBackAndFails(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 100_000L);
        ledger.setBalance(p2, 100_000L);

        LoungeDatabase db = openDb(tempDir.resolve("second-held.db"), 0);
        WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
        CompletableFuture<Void> gate = new CompletableFuture<>();
        ledger.stepGates.put("hold-b", gate);
        var lockFuture = coord.lockBoth(UUID.randomUUID(), p1, p2, 10_000L, 1000L);
        assertFalse(lockFuture.isDone());
        db.close();
        gate.complete(null);
        LockResult result = lockFuture.join();
        assertFalse(result.ok());
        assertEquals(0, coord.activeCount());
    }

    @Test
    void currencyIdComesFromLedgerNotHardcoded(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.currency = "custom_coin";
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("currency.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockBoth(matchId, p1, p2, 10_000L, 1000L).join().ok());
            assertEquals("custom_coin",
                    db.findWagerTx(matchId + ":hold-a").orElseThrow().currencyId());
        }
    }

    @Test
    void overlappingSettlementsKeepProtectionUntilLastCompletes(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        UUID p4 = UUID.randomUUID();
        UUID p5 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        for (UUID p : List.of(p1, p2, p3, p4, p5)) {
            ledger.setBalance(p, 100_000L);
        }

        try (LoungeDatabase db = openDb(tempDir.resolve("overlap.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchA = UUID.randomUUID();
            UUID matchB = UUID.randomUUID();
            assertTrue(coord.lockGroup(matchA, List.of(p1, p2, p3), 10_000L, 1000L).join().ok());
            assertTrue(coord.lockGroup(matchB, List.of(p4, p5, p3), 10_000L, 1000L).join().ok());

            CompletableFuture<Void> gate = new CompletableFuture<>();
            ledger.stepGates.put("grp-cap-l-2", gate);
            var settleA = coord.settleMultiPlayerPayouts(
                    matchA, Map.of(p1, 20_000L, p2, 10_000L, p3, 0L), 2000L);
            assertFalse(settleA.isDone());
            assertTrue(coord.isSettling(p3));

            // Second settlement sharing p3 completes fully; its releases must not clear A's protection.
            assertTrue(coord.settleMultiPlayerPayouts(
                    matchB, Map.of(p4, 20_000L, p5, 10_000L, p3, 0L), 3000L).join().ok());
            assertTrue(coord.isSettling(p3));
            LockResult blocked = coord.lockBoth(UUID.randomUUID(), p3, p4, 5_000L, 3500L).join();
            assertFalse(blocked.ok());
            assertEquals(p3, blocked.failedPlayer());

            gate.complete(null);
            assertTrue(settleA.join().ok());
            assertFalse(coord.isSettling(p3));
            assertEquals(500_000L, ledger.totalCoins());
        }
    }

    @Test
    void legacyGroupTransferRetryDoesNotClearParallelSettlementProtection(@TempDir Path tempDir) throws Exception {
        UUID loser = UUID.randomUUID();
        UUID winner = UUID.randomUUID();
        UUID opponent = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(loser, 100_000L);
        ledger.setBalance(winner, 100_000L);
        ledger.setBalance(opponent, 100_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("legacy-group-transfer.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID liveMatch = UUID.randomUUID();
            assertTrue(coord.lockBoth(liveMatch, loser, opponent, 10_000L, 1000L).join().ok());

            CompletableFuture<Void> capGate = new CompletableFuture<>();
            ledger.stepGates.put("cap-loser", capGate);
            var liveSettle = coord.settleWinner(liveMatch, loser, opponent, 2000L);
            assertFalse(liveSettle.isDone());
            assertTrue(coord.isSettling(loser));

            // Legacy GROUP_TRANSFER pending op for the same loser, retried on its own thread.
            UUID legacyMatch = UUID.randomUUID();
            db.upsertPendingOp(new PendingOpRecord(
                    legacyMatch + ":grp-pay-0", PendingOpKind.GROUP_TRANSFER, loser, winner,
                    5_000L, "", legacyMatch + "|grp-pay-0", 1, 0L, 1000L));
            CompletableFuture<Void> holdGate = new CompletableFuture<>();
            ledger.stepGates.put("grp-pay-0", holdGate);
            int holdCallsBefore = ledger.holdCalls.get();
            Thread retryThread = new Thread(() -> {
                try {
                    coord.retryPendingOps(5000L);
                } catch (Exception ignored) {
                }
            }, "legacy-retry-test");
            retryThread.start();
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
            while (ledger.holdCalls.get() <= holdCallsBefore && System.nanoTime() < deadline) {
                Thread.sleep(5L);
            }
            assertTrue(ledger.holdCalls.get() > holdCallsBefore);

            holdGate.complete(null);
            retryThread.join(3000L);
            assertFalse(retryThread.isAlive());
            assertEquals(105_000L, ledger.balanceOf(winner));
            // Legacy release must not clear the still-running live settlement's protection.
            assertTrue(coord.isSettling(loser));

            capGate.complete(null);
            assertTrue(liveSettle.join().ok());
            assertFalse(coord.isSettling(loser));
        }
    }

    @Test
    void partialOneVersusOneRefusalKeepsLiveMatchForRecoveryAndSettleWinner(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("partial-keep.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockBoth(matchId, p1, p2, 10_000L, 1000L).join().ok());

            SettleResult refused = coord.recordDecisionAndSettle(
                    matchId, Map.of(p1, 15_000L, p2, 5_000L), "partial", 2000L).join();
            assertFalse(refused.ok());
            assertTrue(refused.queuedRetry());
            assertTrue(coord.hasActiveEscrow(matchId));
            assertTrue(db.findWagerTx(matchId + ":settlement").isEmpty());

            var report = coord.recoverPlayerOnJoin(p1, 3000L).join();
            assertEquals(0, report.released());
            assertEquals(40_000L, ledger.balanceOf(p1));
            assertEquals(40_000L, ledger.balanceOf(p2));

            assertTrue(coord.settleWinner(matchId, p1, p2, 4000L).join().ok());
            assertEquals(60_000L, ledger.balanceOf(p1));
            assertEquals(40_000L, ledger.balanceOf(p2));
        }
    }

    @Test
    void zeroStakeOneVersusOneRecordDecisionSucceedsWithoutLegs(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("zero-stake.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockBoth(matchId, p1, p2, 0L, 1000L).join().ok());
            assertTrue(coord.hasActiveEscrow(matchId));

            SettleResult result = coord.recordDecisionAndSettle(
                    matchId, Map.of(p1, 0L, p2, 0L), "zero", 2000L).join();
            assertTrue(result.ok());
            assertFalse(result.queuedRetry());
            assertFalse(coord.hasActiveEscrow(matchId));
            assertTrue(db.findWagerTx(matchId + ":settlement").isEmpty());
            assertTrue(db.listWagerLegsByMatch(matchId).isEmpty());
        }
    }

    @Test
    void duplicateMatchIdLockIsRejectedWithoutCallingHoldFunds(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 100_000L);
        ledger.setBalance(p2, 100_000L);
        ledger.setBalance(p3, 100_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("dup-match.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockBoth(matchId, p1, p2, 10_000L, 1000L).join().ok());
            int holdCallsBefore = ledger.holdCalls.get();
            LockResult duplicate = coord.lockBoth(matchId, p1, p2, 10_000L, 2000L).join();
            assertFalse(duplicate.ok());
            assertEquals(holdCallsBefore, ledger.holdCalls.get());
            assertTrue(coord.hasActiveEscrow(matchId));
            assertTrue(coord.settleWinner(matchId, p1, p2, 3000L).join().ok());

            UUID groupMatch = UUID.randomUUID();
            assertTrue(coord.lockGroup(groupMatch, List.of(p1, p3), 10_000L, 4000L).join().ok());
            int groupHoldCallsBefore = ledger.holdCalls.get();
            LockResult duplicateGroup = coord.lockGroup(groupMatch, List.of(p1, p3), 10_000L, 5000L).join();
            assertFalse(duplicateGroup.ok());
            assertEquals(groupHoldCallsBefore, ledger.holdCalls.get());
            assertTrue(coord.hasActiveEscrow(groupMatch));
        }
    }

    @Test
    void retryPendingOpsConvergesSettlementRowLeftPendingAfterLegsTerminal(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);
        ledger.setBalance(p3, 50_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("settlement-row.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockGroup(matchId, List.of(p1, p2, p3), 10_000L, 1000L).join().ok());
            assertTrue(coord.recordDecisionAndSettle(
                    matchId, Map.of(p1, 20_000L, p2, 10_000L, p3, 0L), "done", 2000L).join().ok());
            assertEquals(WagerTxState.SETTLED,
                    db.findWagerTx(matchId + ":settlement").orElseThrow().state());

            // Simulate the SETTLED transition being lost after all legs completed.
            assertTrue(db.transitionWagerTxState(
                    matchId + ":settlement", WagerTxState.PAYOUT_PENDING, "", 9000L));
            int resolved = coord.retryPendingOps(10_000L);
            assertTrue(resolved >= 1);
            assertEquals(WagerTxState.SETTLED,
                    db.findWagerTx(matchId + ":settlement").orElseThrow().state());
        }
    }
}
