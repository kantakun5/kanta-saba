package dev.fugu.lounge.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpKind;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpRecord;
import dev.fugu.lounge.economy.LoungeEconomy.HoldLookup;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.economy.WagerEscrowCoordinator.LockResult;
import dev.fugu.lounge.economy.WagerEscrowCoordinator.SettleResult;
import java.io.IOException;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.assertThrows;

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

    private static final class FakeLedger implements Ledger {
        record Hold(UUID from, UUID to, long minor, String status) {}

        final Map<UUID, Long> balances = new HashMap<>();
        final Map<String, Hold> holds = new HashMap<>();
        final Map<String, Pay> idempotentCache = new HashMap<>();
        final Set<String> transientUnknownSteps = new HashSet<>();
        final Map<String, CompletableFuture<Void>> releaseGates = new HashMap<>();
        final AtomicInteger sourceCalls = new AtomicInteger();
        final AtomicInteger seq = new AtomicInteger();

        void setBalance(UUID player, long minor) {
            balances.put(player, minor);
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
            CompletableFuture<Void> gate = releaseGates.remove(step);
            if (gate != null) {
                return gate.thenCompose(ignored -> releaseHold(opId, step, holdOperationId));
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
    }

    @Test
    void winConservesExactCoinsWithZeroSourceIssuance(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 100_000L);
        ledger.setBalance(p2, 100_000L);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("escrow.db"))) {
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
        }
    }

    @Test
    void rollsBackFirstHoldWhenSecondPlayerHasInsufficientFunds(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 100_000L);
        ledger.setBalance(p2, 1_000L);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("nsf.db"))) {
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

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("retry.db"))) {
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

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("group.db"))) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            LockResult lock = coord.lockGroup(matchId, List.of(p1, p2, p3, p4), 10_000L, 1000L).join();
            assertTrue(lock.ok());
            assertEquals(1, coord.activeCount());
            assertEquals(200_000L, ledger.totalCoins());

            // Reject non-zero-sum payouts strictly without releasing
            assertThrows(IllegalArgumentException.class, () -> coord.settleMultiPlayerPayouts(
                    matchId, Map.of(p1, 25_000L, p2, 16_000L, p3, 0L, p4, 0L), 2000L));
            assertEquals(1, coord.activeCount());

            // Uneven poker cashout: p1 +15k, p2 +5k, p3 -7k (gets 3k back), p4 -10k (0 back)? Wait: sum = 22k+15k+3k+0 = 40k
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

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("group_nsf.db"))) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            LockResult failed = coord.lockGroup(UUID.randomUUID(), List.of(p1, p2, p3), 10_000L, 1000L).join();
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
    void multiPlayerTransientReleaseFailureRecoversAllWinnerPayoutsAndConservesZeroSum(@TempDir Path tempDir)
            throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);
        ledger.setBalance(p3, 50_000L);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("group_rel_fail.db"))) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockGroup(matchId, List.of(p1, p2, p3), 10_000L, 1000L).join().ok());

            ledger.transientUnknownSteps.add("grp-rel-l-2");
            SettleResult partial = coord.settleMultiPlayerPayouts(
                    matchId, Map.of(p1, 16_000L, p2, 14_000L, p3, 0L), 2000L).join();
            assertFalse(partial.ok());
            assertTrue(partial.queuedRetry());
            assertFalse(coord.isSettling(p3));

            List<PendingOpRecord> pending = db.listAllPendingOps();
            assertEquals(3, pending.size());
            assertEquals(1, pending.stream().filter(op -> op.kind() == PendingOpKind.RELEASE_HOLD).count());
            assertEquals(2, pending.stream().filter(op -> op.kind() == PendingOpKind.GROUP_TRANSFER).count());

            // While RELEASE_HOLD still fails, GROUP_TRANSFER must wait and not execute prematurely
            ledger.transientUnknownSteps.add("grp-rel-l-2");
            assertEquals(0, coord.retryPendingOps(5_000L));
            assertEquals(3, db.listAllPendingOps().size());

            // Once RELEASE_HOLD succeeds, GROUP_TRANSFER runs in order and pays all winners
            int resolved = coord.retryPendingOps(20_000L);
            assertEquals(3, resolved);
            assertTrue(db.listAllPendingOps().isEmpty());
            assertEquals(56_000L, ledger.balances.get(p1));
            assertEquals(54_000L, ledger.balances.get(p2));
            assertEquals(40_000L, ledger.balances.get(p3));
            assertEquals(150_000L, ledger.totalCoins());
            assertEquals(0, ledger.sourceCalls.get());
        }
    }

    @Test
    void multiPlayerTransientHoldFundsFailureKeepsDurableGroupTransferAndRecovers(@TempDir Path tempDir)
            throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 50_000L);
        ledger.setBalance(p2, 50_000L);
        ledger.setBalance(p3, 50_000L);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("group_hold_fail.db"))) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockGroup(matchId, List.of(p1, p2, p3), 10_000L, 1000L).join().ok());

            ledger.transientUnknownSteps.add("grp-pay-0");
            ledger.transientUnknownSteps.add("grp-cap-1");
            SettleResult partial = coord.settleMultiPlayerPayouts(
                    matchId, Map.of(p1, 16_000L, p2, 14_000L, p3, 0L), 2000L).join();
            assertFalse(partial.ok());
            assertTrue(partial.queuedRetry());
            assertFalse(coord.isSettling(p3));

            List<PendingOpRecord> pending = db.listAllPendingOps();
            assertEquals(2, pending.size());
            assertEquals(1, pending.stream().filter(op -> op.kind() == PendingOpKind.GROUP_TRANSFER).count());
            assertEquals(1, pending.stream().filter(op -> op.kind() == PendingOpKind.CAPTURE_HOLD).count());

            int resolved = coord.retryPendingOps(10_000L);
            assertEquals(2, resolved);
            assertTrue(db.listAllPendingOps().isEmpty());
            assertEquals(56_000L, ledger.balances.get(p1));
            assertEquals(54_000L, ledger.balances.get(p2));
            assertEquals(40_000L, ledger.balances.get(p3));
            assertEquals(150_000L, ledger.totalCoins());
            assertEquals(0, ledger.sourceCalls.get());
        }
    }

    @Test
    void settlingPlayersBlocksConcurrentLocksDuringActiveSettlementAndReleasesOnCompletion(@TempDir Path tempDir)
            throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.setBalance(p1, 100_000L);
        ledger.setBalance(p2, 100_000L);
        ledger.setBalance(p3, 100_000L);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("group_settling_guard.db"))) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            assertTrue(coord.lockGroup(matchId, List.of(p1, p2, p3), 10_000L, 1000L).join().ok());

            CompletableFuture<Void> gate = new CompletableFuture<>();
            ledger.releaseGates.put("grp-rel-l-2", gate);

            CompletableFuture<SettleResult> settleFuture = coord.settleMultiPlayerPayouts(
                    matchId, Map.of(p1, 15_000L, p2, 15_000L, p3, 0L), 2000L);
            assertFalse(settleFuture.isDone());
            assertTrue(coord.isSettling(p3));

            LockResult blockedBoth = coord.lockBoth(UUID.randomUUID(), p3, p1, 5_000L, 2500L).join();
            assertFalse(blockedBoth.ok());
            assertFalse(blockedBoth.nsf());
            assertEquals(p3, blockedBoth.failedPlayer());
            assertEquals(FuguErrorCode.PREFLIGHT_FAILED, blockedBoth.errorCode());

            LockResult blockedGroup = coord.lockGroup(UUID.randomUUID(), List.of(p1, p3), 5_000L, 2500L).join();
            assertFalse(blockedGroup.ok());
            assertFalse(blockedGroup.nsf());
            assertEquals(p3, blockedGroup.failedPlayer());
            assertEquals(FuguErrorCode.PREFLIGHT_FAILED, blockedGroup.errorCode());

            gate.complete(null);
            SettleResult settled = settleFuture.join();
            assertTrue(settled.ok());
            assertFalse(settled.queuedRetry());
            assertFalse(coord.isSettling(p3));
            assertTrue(db.listAllPendingOps().isEmpty());

            UUID nextMatch = UUID.randomUUID();
            assertTrue(coord.lockBoth(nextMatch, p3, p1, 5_000L, 3000L).join().ok());
            assertTrue(coord.settleWinner(nextMatch, p1, p3, 3500L).join().ok());
            assertEquals(300_000L, ledger.totalCoins());
        }
    }
}
