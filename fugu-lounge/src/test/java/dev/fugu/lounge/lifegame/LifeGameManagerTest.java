package dev.fugu.lounge.lifegame;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.LoungeParticipationRegistry.GameKind;
import dev.fugu.lounge.LoungeParticipationRegistry.State;
import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.economy.LoungeEconomy.HoldLookup;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.OpenHoldInfo;
import dev.fugu.lounge.economy.LoungeEconomy.OpenHoldsQueryResult;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import dev.fugu.lounge.lifegame.LifeGameManager.ActionResult;
import dev.fugu.lounge.lifegame.LifeGameManager.RuntimeState;
import dev.fugu.lounge.lifegame.LifeGameManager.TableRuntime;
import dev.fugu.lounge.lifegame.engine.LifeGameEngine;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.BotPersonality;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.Phase;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.RateTier;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.SeatState;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LifeGameManagerTest {

    private static LoungeDatabase openDb(Path path) throws IOException {
        LoungeDatabase db = new LoungeDatabase(path, 0);
        db.completeStartupRecovery();
        return db;
    }

    private static InstallationRecord tableRecord(String id, UUID owner) {
        return new InstallationRecord(
                id, LoungeType.LIFE_GAME_TABLE, owner, "world", 10, 64, 20,
                Facing.SOUTH, FeltTheme.GREEN, true, 1_000L, 1_000L);
    }

    private static final class InMemoryLedger implements Ledger {
        record Hold(UUID from, UUID to, long minor, String status) {}

        final Map<UUID, Long> balances = new ConcurrentHashMap<>();
        final Map<String, Hold> holds = new ConcurrentHashMap<>();
        final Map<String, Pay> idempotentCache = new ConcurrentHashMap<>();
        final AtomicInteger holdCalls = new AtomicInteger();
        final AtomicInteger captureCalls = new AtomicInteger();
        final AtomicInteger releaseCalls = new AtomicInteger();
        final AtomicInteger transferCalls = new AtomicInteger();
        final AtomicInteger seq = new AtomicInteger();

        synchronized void setBalance(UUID player, long minor) {
            balances.put(player, minor);
        }

        synchronized long balanceOf(UUID player) {
            return balances.getOrDefault(player, 0L);
        }

        synchronized long totalCoins() {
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
            return CompletableFuture.completedFuture(balanceOf(playerId));
        }

        @Override
        public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public synchronized CompletableFuture<Pay> holdFunds(
                UUID opId, String step, UUID from, UUID to, long minor) {
            holdCalls.incrementAndGet();
            String key = opId + ":" + step;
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
        public synchronized CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
            captureCalls.incrementAndGet();
            String key = opId + ":" + step;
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
        public synchronized CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
            releaseCalls.incrementAndGet();
            String key = opId + ":" + step;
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
        public synchronized CompletableFuture<Pay> transfer(
                UUID opId, String step, UUID from, UUID to, long minor, String reason) {
            transferCalls.incrementAndGet();
            String key = opId + ":" + step;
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
        public synchronized CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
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
        public synchronized CompletableFuture<OpenHoldsQueryResult> queryOpenHolds(UUID playerId, String reason) {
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

    private record StatEntry(UUID playerUuid, String name, boolean won, long netWorth, long deltaMinor) {}

    private static LifeGameManager newManager(
            LoungeDatabase db,
            InMemoryLedger ledger,
            LoungeParticipationRegistry reg,
            List<StatEntry> recordedStats,
            long seed) {
        WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
        return new LifeGameManager(
                null,
                LoungeConfig.defaults(),
                escrow,
                reg,
                (uuid, name, won, netWorth, delta) ->
                        recordedStats.add(new StatEntry(uuid, name, won, netWorth, delta)),
                new Random(seed),
                () -> LifeGameEngine.seededRandom(seed));
    }

    private static void driveToSettlement(LifeGameManager mgr, TableRuntime rt, UUID[] humans, long baseNowMs) {
        long now = baseNowMs;
        for (int iter = 0; iter < 5000 && rt.engine().getPhase() != Phase.SETTLEMENT; iter++) {
            Phase p = rt.engine().getPhase();
            int cur = rt.engine().getCurrentSeatIndex();
            if (cur < 0) {
                break;
            }
            SeatState seat = rt.engine().getSeat(cur);
            if (seat != null && seat.human() && p != Phase.SPINNING && p != Phase.MOVING) {
                UUID actor = humans[cur];
                switch (p) {
                    case TURN_READY -> mgr.spinWheel(actor, rt.record().id(), rt.matchGeneration(), -1L, -1L, now);
                    case BRANCH_CHOICE -> mgr.chooseBranch(actor, rt.record().id(), rt.matchGeneration(), -1L, -1L, 0, "", now);
                    case CAREER_CHOICE, OPTION_CHOICE, PARTY_MINIGAME ->
                            mgr.chooseOption(actor, rt.record().id(), rt.matchGeneration(), -1L, -1L, 0, now);
                    default -> {}
                }
            }
            now += 50L;
            mgr.tickAt(now);
        }
    }

    @Test
    void paidTwoHumanMatchCompletesWithZeroSumSettlementAndStats(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        InMemoryLedger ledger = new InMemoryLedger();
        ledger.setBalance(p1, 1_000_000L);
        ledger.setBalance(p2, 1_000_000L);
        long initialTotal = ledger.totalCoins();

        try (LoungeDatabase db = openDb(tempDir.resolve("paid2.db"))) {
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            List<StatEntry> stats = new CopyOnWriteArrayList<>();
            LifeGameManager mgr = newManager(db, ledger, reg, stats, 11L);
            InstallationRecord rec = tableRecord("lg-1", p1);

            assertTrue(LifeGameManager.isLifeGameTable(rec));
            assertTrue(mgr.joinSeat(p1, "Alice", rec, 0, 1_000L).ok());
            assertTrue(mgr.joinSeat(p2, "Bob", rec, 1, 1_000L).ok());
            assertTrue(mgr.setRateTier(p1, "lg-1", RateTier.STANDARD.ordinal(), 1_000L).ok());
            assertTrue(mgr.toggleReady(p1, "lg-1", 1_000L).ok());
            assertTrue(mgr.toggleReady(p2, "lg-1", 1_000L).ok());

            ActionResult startRes = mgr.startMatch(p1, "lg-1", -1L, 2_000L);
            assertTrue(startRes.ok());
            TableRuntime rt = mgr.runtimeForInstall("lg-1").orElseThrow();
            assertTrue(rt.lastLockFuture().join().ok());
            assertEquals(Phase.TURN_READY, rt.engine().getPhase());
            assertEquals(State.ACTIVE_MATCH, reg.reservationOf(p1).orElseThrow().state());
            assertEquals(State.ACTIVE_MATCH, reg.reservationOf(p2).orElseThrow().state());

            driveToSettlement(mgr, rt, new UUID[] {p1, p2}, 3_000L);
            assertEquals(Phase.SETTLEMENT, rt.engine().getPhase());
            assertTrue(rt.lastSettleFuture().join().ok());
            assertEquals(RuntimeState.SETTLED, rt.state());
            assertEquals(initialTotal, ledger.totalCoins());

            long delta1 = ledger.balanceOf(p1) - 1_000_000L;
            long delta2 = ledger.balanceOf(p2) - 1_000_000L;
            assertEquals(0L, delta1 + delta2);
            assertTrue(Math.abs(delta1) <= RateTier.STANDARD.capMinor());
            assertTrue(Math.abs(delta2) <= RateTier.STANDARD.capMinor());
            assertEquals(0L, ledger.balanceOf(WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT));

            assertEquals(2, stats.size());
            assertFalse(reg.isParticipating(p1));
            assertFalse(reg.isParticipating(p2));
        }
    }

    @Test
    void soloPlusAiBotIsForcedFreeAndNeverCallsEscrow(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        InMemoryLedger ledger = new InMemoryLedger();
        ledger.setBalance(p1, 100_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("solo-bot.db"))) {
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            List<StatEntry> stats = new CopyOnWriteArrayList<>();
            LifeGameManager mgr = newManager(db, ledger, reg, stats, 22L);
            InstallationRecord rec = tableRecord("lg-bot", p1);

            assertTrue(mgr.joinSeat(p1, "Solo", rec, 0, 1_000L).ok());
            assertTrue(mgr.addBot(p1, "lg-bot", BotPersonality.GAMBLER.ordinal(), 1_000L).ok());
            // Even if WHALE rate is picked, 1 human + bots => forced FREE (0C)
            assertTrue(mgr.setRateTier(p1, "lg-bot", RateTier.WHALE.ordinal(), 1_000L).ok());
            assertTrue(mgr.toggleReady(p1, "lg-bot", 1_000L).ok());
            assertTrue(mgr.toggleFastBotMode(p1, "lg-bot").ok());

            TableRuntime rt = mgr.runtimeForInstall("lg-bot").orElseThrow();
            assertEquals(0L, rt.engine().getEffectiveCapMinor());
            assertTrue(rt.engine().isEffectiveFree());

            assertTrue(mgr.startMatch(p1, "lg-bot", -1L, 2_000L).ok());
            assertEquals(0, ledger.holdCalls.get());

            driveToSettlement(mgr, rt, new UUID[] {p1, null}, 3_000L);
            assertEquals(Phase.SETTLEMENT, rt.engine().getPhase());
            assertEquals(RuntimeState.SETTLED, rt.state());
            assertEquals(0, ledger.holdCalls.get());
            assertEquals(0, ledger.captureCalls.get());
            assertEquals(0, ledger.transferCalls.get());
            assertEquals(100_000L, ledger.balanceOf(p1));
            assertEquals(1, stats.size());
            assertEquals(0L, stats.get(0).deltaMinor());
        }
    }

    @Test
    void reconnectWithin60sRestoresActiveMatchWithoutForfeitOrRefund(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        InMemoryLedger ledger = new InMemoryLedger();
        ledger.setBalance(p1, 1_000_000L);
        ledger.setBalance(p2, 1_000_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("reconnect.db"))) {
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            LifeGameManager mgr = newManager(db, ledger, reg, new ArrayList<>(), 33L);
            InstallationRecord rec = tableRecord("lg-rc", p1);

            mgr.joinSeat(p1, "Alice", rec, 0, 1_000L);
            mgr.joinSeat(p2, "Bob", rec, 1, 1_000L);
            mgr.setRateTier(p1, "lg-rc", RateTier.LIGHT.ordinal(), 1_000L);
            mgr.toggleReady(p1, "lg-rc", 1_000L);
            mgr.toggleReady(p2, "lg-rc", 1_000L);
            mgr.startMatch(p1, "lg-rc", -1L, 2_000L);
            TableRuntime rt = mgr.runtimeForInstall("lg-rc").orElseThrow();
            assertTrue(rt.lastLockFuture().join().ok());

            mgr.handlePlayerQuit(p2, 10_000L);
            assertEquals(State.RECONNECT_GRACE, reg.reservationOf(p2).orElseThrow().state());
            assertEquals(0, ledger.releaseCalls.get());

            // Tick at +30s: still within 60s grace
            mgr.tickAt(40_000L);
            assertFalse(rt.engine().getSeat(1).forfeited());
            assertEquals(Phase.TURN_READY, rt.engine().getPhase());

            // Reconnect at +45s: restored to ACTIVE_MATCH
            mgr.handlePlayerJoin(p2, "Bob", 55_000L);
            assertEquals(State.ACTIVE_MATCH, reg.reservationOf(p2).orElseThrow().state());
            assertTrue(rt.reconnectDeadlines().isEmpty());
            assertFalse(rt.engine().getSeat(1).forfeited());
        }
    }

    @Test
    void simultaneousGraceExpiryLeaves1Or0HumansAndSettlesZeroSum(@TempDir Path tempDir) throws IOException {
        // Case A: 3 humans, 2 simultaneously expire -> 1 remaining human -> early zero-sum settlement
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        InMemoryLedger ledger = new InMemoryLedger();
        ledger.setBalance(p1, 1_000_000L);
        ledger.setBalance(p2, 1_000_000L);
        ledger.setBalance(p3, 1_000_000L);
        long initialTotal = ledger.totalCoins();

        try (LoungeDatabase db = openDb(tempDir.resolve("sim1.db"))) {
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            LifeGameManager mgr = newManager(db, ledger, reg, new CopyOnWriteArrayList<>(), 44L);
            InstallationRecord rec = tableRecord("lg-s1", p1);
            mgr.joinSeat(p1, "A", rec, 0, 1_000L);
            mgr.joinSeat(p2, "B", rec, 1, 1_000L);
            mgr.joinSeat(p3, "C", rec, 2, 1_000L);
            mgr.setRateTier(p1, "lg-s1", RateTier.STANDARD.ordinal(), 1_000L);
            mgr.toggleReady(p1, "lg-s1", 1_000L);
            mgr.toggleReady(p2, "lg-s1", 1_000L);
            mgr.toggleReady(p3, "lg-s1", 1_000L);
            mgr.startMatch(p1, "lg-s1", -1L, 2_000L);
            TableRuntime rt = mgr.runtimeForInstall("lg-s1").orElseThrow();
            assertTrue(rt.lastLockFuture().join().ok());

            mgr.handlePlayerQuit(p2, 10_000L);
            mgr.handlePlayerQuit(p3, 10_000L);
            mgr.tickAt(10_000L + LifeGameManager.RECONNECT_GRACE_MS);

            assertEquals(Phase.SETTLEMENT, rt.engine().getPhase());
            assertFalse(rt.engine().getSeat(0).forfeited());
            assertTrue(rt.engine().getSeat(1).forfeited());
            assertTrue(rt.engine().getSeat(2).forfeited());
            assertTrue(rt.lastSettleFuture().join().ok());
            assertEquals(initialTotal, ledger.totalCoins());
            assertTrue(ledger.balanceOf(p1) > 1_000_000L);
        }

        // Case B: 2 humans, both simultaneously expire -> 0 remaining -> zero-sum settlement
        UUID q1 = UUID.randomUUID();
        UUID q2 = UUID.randomUUID();
        InMemoryLedger ledger2 = new InMemoryLedger();
        ledger2.setBalance(q1, 1_000_000L);
        ledger2.setBalance(q2, 1_000_000L);
        long initialTotal2 = ledger2.totalCoins();

        try (LoungeDatabase db2 = openDb(tempDir.resolve("sim0.db"))) {
            LoungeParticipationRegistry reg2 = new LoungeParticipationRegistry();
            LifeGameManager mgr2 = newManager(db2, ledger2, reg2, new CopyOnWriteArrayList<>(), 55L);
            InstallationRecord rec2 = tableRecord("lg-s0", q1);
            mgr2.joinSeat(q1, "Q1", rec2, 0, 1_000L);
            mgr2.joinSeat(q2, "Q2", rec2, 1, 1_000L);
            mgr2.setRateTier(q1, "lg-s0", RateTier.STANDARD.ordinal(), 1_000L);
            mgr2.toggleReady(q1, "lg-s0", 1_000L);
            mgr2.toggleReady(q2, "lg-s0", 1_000L);
            mgr2.startMatch(q1, "lg-s0", -1L, 2_000L);
            TableRuntime rt2 = mgr2.runtimeForInstall("lg-s0").orElseThrow();
            assertTrue(rt2.lastLockFuture().join().ok());

            mgr2.handlePlayerQuit(q1, 20_000L);
            mgr2.handlePlayerQuit(q2, 20_000L);
            mgr2.tickAt(20_000L + LifeGameManager.RECONNECT_GRACE_MS);

            assertEquals(Phase.SETTLEMENT, rt2.engine().getPhase());
            assertTrue(rt2.engine().getSeat(0).forfeited());
            assertTrue(rt2.engine().getSeat(1).forfeited());
            assertTrue(rt2.lastSettleFuture().join().ok());
            assertEquals(initialTotal2, ledger2.totalCoins());
            assertEquals(1_000_000L, ledger2.balanceOf(q1));
            assertEquals(1_000_000L, ledger2.balanceOf(q2));
        }
    }

    @Test
    void rejectsMultiTableAndCrossGameParticipation(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        InMemoryLedger ledger = new InMemoryLedger();

        try (LoungeDatabase db = openDb(tempDir.resolve("multi-table.db"))) {
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            LifeGameManager mgr = newManager(db, ledger, reg, new ArrayList<>(), 66L);
            InstallationRecord t1 = tableRecord("lg-t1", p1);
            InstallationRecord t2 = tableRecord("lg-t2", p1);

            assertTrue(mgr.joinSeat(p1, "Alice", t1, 0, 1_000L).ok());
            // Same player cannot take another seat on the same table or join another table
            assertFalse(mgr.joinSeat(p1, "Alice", t1, 1, 1_000L).ok());
            assertFalse(mgr.joinSeat(p1, "Alice", t2, 0, 1_000L).ok());

            // Player reserved in another game (POKER) cannot join Life Game
            assertTrue(reg.tryReserveLobbySeat(p2, GameKind.POKER, "pk-1", 1_000L).isPresent());
            assertFalse(mgr.joinSeat(p2, "Bob", t1, 1, 1_000L).ok());
        }
    }

    @Test
    void shutdownAfterSettlementOrDuringActiveMatchNeverBlanketRefunds(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        InMemoryLedger ledger = new InMemoryLedger();
        ledger.setBalance(p1, 1_000_000L);
        ledger.setBalance(p2, 1_000_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("shutdown-decided.db"))) {
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            LifeGameManager mgr = newManager(db, ledger, reg, new CopyOnWriteArrayList<>(), 77L);
            InstallationRecord rec = tableRecord("lg-sd", p1);
            mgr.joinSeat(p1, "A", rec, 0, 1_000L);
            mgr.joinSeat(p2, "B", rec, 1, 1_000L);
            mgr.setRateTier(p1, "lg-sd", RateTier.LIGHT.ordinal(), 1_000L);
            mgr.toggleReady(p1, "lg-sd", 1_000L);
            mgr.toggleReady(p2, "lg-sd", 1_000L);
            mgr.startMatch(p1, "lg-sd", -1L, 2_000L);
            TableRuntime rt = mgr.runtimeForInstall("lg-sd").orElseThrow();
            assertTrue(rt.lastLockFuture().join().ok());

            mgr.forfeitMatch(p2, "lg-sd", 3_000L);
            assertEquals(Phase.SETTLEMENT, rt.engine().getPhase());
            assertTrue(rt.lastSettleFuture().join().ok());

            int releasesBeforeShutdown = ledger.releaseCalls.get();
            long bal1Before = ledger.balanceOf(p1);
            long bal2Before = ledger.balanceOf(p2);
            mgr.shutdown();
            assertEquals(releasesBeforeShutdown, ledger.releaseCalls.get());
            assertEquals(bal1Before, ledger.balanceOf(p1));
            assertEquals(bal2Before, ledger.balanceOf(p2));
        }

        // Active pre-settlement match also preserves recovery state on shutdown (no blanket release)
        try (LoungeDatabase db2 = openDb(tempDir.resolve("shutdown-active.db"))) {
            InMemoryLedger ledger2 = new InMemoryLedger();
            ledger2.setBalance(p1, 1_000_000L);
            ledger2.setBalance(p2, 1_000_000L);
            LoungeParticipationRegistry reg2 = new LoungeParticipationRegistry();
            LifeGameManager mgr2 = newManager(db2, ledger2, reg2, new ArrayList<>(), 88L);
            InstallationRecord rec2 = tableRecord("lg-act", p1);
            mgr2.joinSeat(p1, "A", rec2, 0, 1_000L);
            mgr2.joinSeat(p2, "B", rec2, 1, 1_000L);
            mgr2.setRateTier(p1, "lg-act", RateTier.LIGHT.ordinal(), 1_000L);
            mgr2.toggleReady(p1, "lg-act", 1_000L);
            mgr2.toggleReady(p2, "lg-act", 1_000L);
            mgr2.startMatch(p1, "lg-act", -1L, 2_000L);
            assertTrue(mgr2.runtimeForInstall("lg-act").orElseThrow().lastLockFuture().join().ok());

            mgr2.shutdown();
            assertEquals(0, ledger2.releaseCalls.get());
            assertEquals(900_000L, ledger2.balanceOf(p1));
            assertEquals(900_000L, ledger2.balanceOf(p2));
        }
    }

    @Test
    void turnTimeout25sAutoAdvancesAndLobbyChangesResetReady(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        InMemoryLedger ledger = new InMemoryLedger();

        try (LoungeDatabase db = openDb(tempDir.resolve("timeout-ready.db"))) {
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            LifeGameManager mgr = newManager(db, ledger, reg, new ArrayList<>(), 99L);
            InstallationRecord rec = tableRecord("lg-to", p1);

            mgr.joinSeat(p1, "A", rec, 0, 1_000L);
            mgr.toggleReady(p1, "lg-to", 1_000L);
            TableRuntime rt = mgr.runtimeForInstall("lg-to").orElseThrow();
            assertTrue(rt.engine().getSeat(0).ready());

            // Joining second seat resets ready
            mgr.joinSeat(p2, "B", rec, 1, 1_000L);
            assertFalse(rt.engine().getSeat(0).ready());

            // Both ready, then rate change resets ready and blocks startMatch
            mgr.toggleReady(p1, "lg-to", 1_000L);
            mgr.toggleReady(p2, "lg-to", 1_000L);
            mgr.setRateTier(p1, "lg-to", RateTier.FREE.ordinal(), 1_000L);
            assertFalse(rt.engine().getSeat(0).ready());
            assertFalse(rt.engine().getSeat(1).ready());
            assertFalse(mgr.startMatch(p1, "lg-to", -1L, 1_500L).ok());

            mgr.toggleReady(p1, "lg-to", 1_500L);
            mgr.toggleReady(p2, "lg-to", 1_500L);
            assertTrue(mgr.startMatch(p1, "lg-to", -1L, 2_000L).ok());
            assertEquals(0, rt.engine().getCurrentSeatIndex());
            assertEquals(1L, rt.engine().getTurnSeq());

            // Before 25s: turn does not auto-advance
            mgr.tickAt(2_000L + LifeGameManager.TURN_TIMEOUT_MS - 1L);
            assertEquals(0, rt.engine().getCurrentSeatIndex());

            // At 25s: SAFE auto-play completes seat 0's turn and hands turn to seat 1
            mgr.tickAt(2_000L + LifeGameManager.TURN_TIMEOUT_MS);
            assertEquals(1, rt.engine().getCurrentSeatIndex());
            assertEquals(2L, rt.engine().getTurnSeq());
        }
    }

    @Test
    void rejectsPostDictionGoalPredictionAfterSpinRevealed(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        InMemoryLedger ledger = new InMemoryLedger();

        try (LoungeDatabase db = openDb(tempDir.resolve("predict.db"))) {
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            LifeGameManager mgr = newManager(db, ledger, reg, new ArrayList<>(), 123L);
            InstallationRecord rec = tableRecord("lg-pr", p1);

            mgr.joinSeat(p1, "Finisher", rec, 0, 1_000L);
            mgr.joinSeat(p2, "Runner", rec, 1, 1_000L);
            mgr.toggleReady(p1, "lg-pr", 1_000L);
            mgr.toggleReady(p2, "lg-pr", 1_000L);
            mgr.startMatch(p1, "lg-pr", -1L, 2_000L);
            TableRuntime rt = mgr.runtimeForInstall("lg-pr").orElseThrow();

            // Advance until seat 0 finishes first while seat 1 is still active
            long now = 3_000L;
            for (int i = 0; i < 3000 && !rt.engine().getSeat(0).finished(); i++) {
                Phase ph = rt.engine().getPhase();
                int cur = rt.engine().getCurrentSeatIndex();
                UUID actor = cur == 0 ? p1 : p2;
                if (ph == Phase.TURN_READY) {
                    mgr.spinWheel(actor, "lg-pr", rt.matchGeneration(), -1L, -1L, now);
                } else if (ph == Phase.BRANCH_CHOICE) {
                    mgr.chooseBranch(actor, "lg-pr", rt.matchGeneration(), -1L, -1L, 0, "", now);
                } else if (ph == Phase.CAREER_CHOICE || ph == Phase.OPTION_CHOICE || ph == Phase.PARTY_MINIGAME) {
                    mgr.chooseOption(actor, "lg-pr", rt.matchGeneration(), -1L, -1L, 0, now);
                }
                now += 50L;
                mgr.tickAt(now);
            }
            assertTrue(rt.engine().getSeat(0).finished());
            assertEquals(1, rt.engine().getCurrentSeatIndex());
            // Ensure seat 1 is at TURN_READY
            for (int i = 0; i < 200 && rt.engine().getPhase() != Phase.TURN_READY; i++) {
                Phase ph = rt.engine().getPhase();
                if (ph == Phase.BRANCH_CHOICE) {
                    mgr.chooseBranch(p2, "lg-pr", rt.matchGeneration(), -1L, -1L, 0, "", now);
                } else if (ph == Phase.CAREER_CHOICE || ph == Phase.OPTION_CHOICE || ph == Phase.PARTY_MINIGAME) {
                    mgr.chooseOption(p2, "lg-pr", rt.matchGeneration(), -1L, -1L, 0, now);
                }
                now += 50L;
                mgr.tickAt(now);
            }
            assertEquals(Phase.TURN_READY, rt.engine().getPhase());
            long revealedTurnSeq = rt.engine().getTurnSeq();

            // Seat 1 spins and finishes spin animation -> roll is now revealed for revealedTurnSeq
            assertTrue(mgr.spinWheel(p2, "lg-pr", rt.matchGeneration(), -1L, -1L, now).ok());
            for (int i = 0; i < LifeGameManager.SPIN_TICKS_NORMAL; i++) {
                now += 50L;
                mgr.tickAt(now);
            }
            assertEquals(Phase.MOVING, rt.engine().getPhase());
            assertTrue(rt.engine().isSpinRevealed());

            // Post-diction targeting revealedTurnSeq MUST be rejected!
            ActionResult stalePredict = mgr.predictGoalHighLow(
                    p1, "lg-pr", rt.matchGeneration(), -1L, revealedTurnSeq, true, now);
            assertFalse(stalePredict.ok());

            // Prediction targeting the NEXT unspun turn (revealedTurnSeq + 1) succeeds!
            ActionResult validPredict = mgr.predictGoalHighLow(
                    p1, "lg-pr", rt.matchGeneration(), -1L, revealedTurnSeq + 1L, true, now);
            assertTrue(validPredict.ok());
        }
    }

    @Test
    void paidThreePlayerForfeitKeepsReservationUntilFinalSettlement(@TempDir Path tempDir) throws IOException {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        InMemoryLedger ledger = new InMemoryLedger();
        ledger.setBalance(p1, 1_000_000L);
        ledger.setBalance(p2, 1_000_000L);
        ledger.setBalance(p3, 1_000_000L);
        long initialTotal = ledger.totalCoins();
        List<StatEntry> stats = new CopyOnWriteArrayList<>();

        try (LoungeDatabase db = openDb(tempDir.resolve("three-forfeit.db"))) {
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            LifeGameManager mgr = newManager(db, ledger, reg, stats, 202L);
            InstallationRecord t1 = tableRecord("lg-3p-1", p1);
            InstallationRecord t2 = tableRecord("lg-3p-2", p3);

            assertTrue(mgr.joinSeat(p1, "P1", t1, 0, 1_000L).ok());
            assertTrue(mgr.joinSeat(p2, "P2", t1, 1, 1_000L).ok());
            assertTrue(mgr.joinSeat(p3, "P3", t1, 2, 1_000L).ok());
            assertTrue(mgr.setRateTier(p1, "lg-3p-1", RateTier.LIGHT.ordinal(), 1_000L).ok());
            assertTrue(mgr.toggleReady(p1, "lg-3p-1", 1_000L).ok());
            assertTrue(mgr.toggleReady(p2, "lg-3p-1", 1_000L).ok());
            assertTrue(mgr.toggleReady(p3, "lg-3p-1", 1_000L).ok());
            assertTrue(mgr.startMatch(p1, "lg-3p-1", -1L, 2_000L).ok());
            TableRuntime rt = mgr.runtimeForInstall("lg-3p-1").orElseThrow();
            assertTrue(rt.lastLockFuture().join().ok());

            // P3 forfeits mid-game while P1 and P2 keep playing
            assertTrue(mgr.forfeitMatch(p3, "lg-3p-1", 3_000L).ok());
            assertEquals(RuntimeState.PLAYING, rt.state());
            assertTrue(mgr.isPlayerInMatch(p3));
            assertTrue(reg.isParticipating(p3));
            assertFalse(mgr.joinSeat(p3, "P3", t2, 0, 3_500L).ok());
            assertTrue(reg.tryReserveLobbySeat(p3, GameKind.POKER, "pk-other", 3_500L).isEmpty());

            // Remaining players finish and settle
            driveToSettlement(mgr, rt, new UUID[] {p1, p2, p3}, 4_000L);
            assertEquals(Phase.SETTLEMENT, rt.engine().getPhase());
            assertTrue(rt.lastSettleFuture().join().ok());
            assertEquals(RuntimeState.SETTLED, rt.state());
            assertTrue(rt.settlementCompleted());

            // Only after final settlement are P1, P2, and P3 released
            assertFalse(mgr.isPlayerInMatch(p1));
            assertFalse(mgr.isPlayerInMatch(p2));
            assertFalse(mgr.isPlayerInMatch(p3));
            assertFalse(reg.isParticipating(p1));
            assertFalse(reg.isParticipating(p2));
            assertFalse(reg.isParticipating(p3));
            assertTrue(mgr.joinSeat(p3, "P3", t2, 0, 50_000L).ok());
            assertEquals(initialTotal, ledger.totalCoins());
            assertEquals(3, stats.size());
        }
    }

    @Test
    void maintainsSettlementPendingUntilEscrowRetrySucceeds(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        InMemoryLedger base = new InMemoryLedger();
        base.setBalance(p1, 1_000_000L);
        base.setBalance(p2, 1_000_000L);
        long initialTotal = base.totalCoins();
        AtomicInteger failTransfersLeft = new AtomicInteger(1);
        Ledger flakyLedger = new Ledger() {
            @Override
            public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
                return base.getBalanceMinor(playerId);
            }

            @Override
            public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
                return base.sinkCharge(opId, step, player, minor);
            }

            @Override
            public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
                return base.sourceRefund(opId, step, player, minor);
            }

            @Override
            public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
                return base.holdFunds(opId, step, from, to, minor);
            }

            @Override
            public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
                return base.captureHold(opId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
                return base.releaseHold(opId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<Pay> transfer(
                    UUID opId, String step, UUID from, UUID to, long minor, String reason) {
                if (failTransfersLeft.getAndDecrement() > 0) {
                    return CompletableFuture.completedFuture(Pay.unknownRetryable(FuguErrorCode.COMMIT_UNKNOWN));
                }
                return base.transfer(opId, step, from, to, minor, reason);
            }

            @Override
            public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
                return base.holdStatus(holdOperationId);
            }

            @Override
            public CompletableFuture<OpenHoldsQueryResult> queryOpenHolds(UUID playerId, String reason) {
                return base.queryOpenHolds(playerId, reason);
            }
        };
        List<StatEntry> stats = new CopyOnWriteArrayList<>();

        try (LoungeDatabase db = openDb(tempDir.resolve("settle-retry.db"))) {
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(flakyLedger, db);
            LifeGameManager mgr = new LifeGameManager(
                    null, LoungeConfig.defaults(), escrow, reg,
                    (u, n, w, a, d) -> stats.add(new StatEntry(u, n, w, a, d)),
                    new Random(303L), () -> LifeGameEngine.seededRandom(303L));
            InstallationRecord rec = tableRecord("lg-sr", p1);
            InstallationRecord other = tableRecord("lg-sr-other", p2);

            mgr.joinSeat(p1, "A", rec, 0, 1_000L);
            mgr.joinSeat(p2, "B", rec, 1, 1_000L);
            mgr.setRateTier(p1, "lg-sr", RateTier.LIGHT.ordinal(), 1_000L);
            mgr.toggleReady(p1, "lg-sr", 1_000L);
            mgr.toggleReady(p2, "lg-sr", 1_000L);
            mgr.startMatch(p1, "lg-sr", -1L, 2_000L);
            TableRuntime rt = mgr.runtimeForInstall("lg-sr").orElseThrow();
            assertTrue(rt.lastLockFuture().join().ok());

            // P2 forfeits so P1 wins the full pot -> triggers CAPTURE_HOLD + TRANSFER_OUT (transfer fails once)
            mgr.forfeitMatch(p2, "lg-sr", 3_000L);
            var firstSettle = rt.lastSettleFuture().join();
            assertFalse(firstSettle.ok());
            assertTrue(firstSettle.queuedRetry());
            assertEquals(RuntimeState.SETTLEMENT_PENDING, rt.state());
            assertFalse(rt.settlementCompleted());
            assertTrue(mgr.hasActiveMatch("lg-sr"));
            assertTrue(escrow.isMatchPendingRetry(rt.matchId()));
            assertTrue(reg.isSettlementPending(p1));
            assertTrue(reg.isSettlementPending(p2));
            assertTrue(mgr.isPlayerInMatch(p1));
            assertFalse(mgr.joinSeat(p2, "B", other, 0, 3_500L).ok());
            assertEquals(0, stats.size());

            // Run escrow retry after backoff -> completes settlement and triggers listener
            escrow.retryPendingOps(20_000L);
            assertEquals(RuntimeState.SETTLED, rt.state());
            assertTrue(rt.settlementCompleted());
            assertFalse(escrow.isMatchPendingRetry(rt.matchId()));
            assertFalse(reg.isParticipating(p1));
            assertFalse(reg.isParticipating(p2));
            assertFalse(mgr.isPlayerInMatch(p1));
            assertFalse(mgr.isPlayerInMatch(p2));
            assertEquals(2, stats.size());
            assertEquals(initialTotal, base.totalCoins());
            var settlementPlan = rt.engine().getSettlementPlan().orElseThrow();
            long expectedNetP1 = settlementPlan.resultFor(0).netMinor();
            assertTrue(expectedNetP1 > 0L);
            assertEquals(1_000_000L + expectedNetP1, base.balanceOf(p1));
            assertEquals(1_000_000L - expectedNetP1, base.balanceOf(p2));
        }
    }

    @Test
    void blocksInFlightLockActionsAndRollbackPendingPreventsDoubleHold(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        InMemoryLedger base = new InMemoryLedger();
        base.setBalance(p1, 1_000_000L);
        base.setBalance(p2, 1_000_000L);
        long initialTotal = base.totalCoins();
        CompletableFuture<Pay> deferredP2Hold = new CompletableFuture<>();
        AtomicInteger failReleaseLeft = new AtomicInteger(1);
        Ledger controlledLedger = new Ledger() {
            @Override
            public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
                return base.getBalanceMinor(playerId);
            }

            @Override
            public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
                return base.sinkCharge(opId, step, player, minor);
            }

            @Override
            public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
                return base.sourceRefund(opId, step, player, minor);
            }

            @Override
            public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
                if (p2.equals(from)) {
                    return deferredP2Hold;
                }
                return base.holdFunds(opId, step, from, to, minor);
            }

            @Override
            public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
                return base.captureHold(opId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
                if (failReleaseLeft.getAndDecrement() > 0) {
                    return CompletableFuture.completedFuture(Pay.unknownRetryable(FuguErrorCode.COMMIT_UNKNOWN));
                }
                return base.releaseHold(opId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
                return base.holdStatus(holdOperationId);
            }

            @Override
            public CompletableFuture<OpenHoldsQueryResult> queryOpenHolds(UUID playerId, String reason) {
                return base.queryOpenHolds(playerId, reason);
            }
        };

        try (LoungeDatabase db = openDb(tempDir.resolve("lock-rollback.db"))) {
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(controlledLedger, db);
            LifeGameManager mgr = new LifeGameManager(
                    null, LoungeConfig.defaults(), escrow, reg, null,
                    new Random(404L), () -> LifeGameEngine.seededRandom(404L));
            InstallationRecord rec = tableRecord("lg-rb", p1);

            mgr.joinSeat(p1, "A", rec, 0, 1_000L);
            mgr.joinSeat(p2, "B", rec, 1, 1_000L);
            mgr.setRateTier(p1, "lg-rb", RateTier.LIGHT.ordinal(), 1_000L);
            mgr.toggleReady(p1, "lg-rb", 1_000L);
            mgr.toggleReady(p2, "lg-rb", 1_000L);

            // Start match: P1 hold succeeds, P2 hold is in-flight
            assertTrue(mgr.startMatch(p1, "lg-rb", -1L, 2_000L).ok());
            TableRuntime rt = mgr.runtimeForInstall("lg-rb").orElseThrow();
            assertTrue(rt.pendingEscrowLock());
            assertEquals(RuntimeState.LOCKING, rt.state());
            assertFalse(mgr.startMatch(p1, "lg-rb", -1L, 2_100L).ok());
            assertFalse(mgr.joinSeat(p3, "C", rec, 2, 2_100L).ok());
            assertFalse(mgr.leaveSeat(p1, "lg-rb", 2_100L).ok());
            assertFalse(mgr.forceUnseatNonLockedPlayers("lg-rb"));

            // Fail P2's hold with REJECTED_DEFINITE while P1's rollback release fails once -> !rolledBackCleanly()
            deferredP2Hold.complete(Pay.bad(true));
            assertFalse(rt.lastLockFuture().join().ok());
            assertEquals(RuntimeState.ROLLBACK_PENDING, rt.state());
            assertTrue(mgr.hasActiveMatch("lg-rb"));
            assertTrue(reg.isSettlementPending(p1));
            assertTrue(reg.isSettlementPending(p2));
            // Double-hold / re-start / seat mutation must all be blocked while ROLLBACK_PENDING
            assertFalse(mgr.startMatch(p1, "lg-rb", -1L, 3_000L).ok());
            assertFalse(mgr.joinSeat(p3, "C", rec, 2, 3_000L).ok());
            assertFalse(mgr.leaveSeat(p1, "lg-rb", 3_000L).ok());
            assertFalse(mgr.forceUnseatNonLockedPlayers("lg-rb"));

            // Retry pending ops completes P1's rollback release -> safely returns to LOBBY with ready reset
            escrow.retryPendingOps(20_000L);
            assertEquals(RuntimeState.LOBBY, rt.state());
            assertFalse(rt.engine().getSeat(0).ready());
            assertFalse(rt.engine().getSeat(1).ready());
            assertEquals(State.LOBBY_SEATED, reg.reservationOf(p1).orElseThrow().state());
            assertEquals(State.LOBBY_SEATED, reg.reservationOf(p2).orElseThrow().state());
            assertEquals(initialTotal, base.totalCoins());
            assertEquals(1_000_000L, base.balanceOf(p1));
            assertEquals(1_000_000L, base.balanceOf(p2));
        }
    }

    @Test
    void earlyEscrowResolvedBeforeFinishGroupLockPreventsRollbackDeadlock(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        InMemoryLedger base = new InMemoryLedger();
        base.setBalance(p1, 1_000_000L);
        base.setBalance(p2, 1_000_000L);
        long initialTotal = base.totalCoins();
        CompletableFuture<Pay> deferredP2Hold = new CompletableFuture<>();
        AtomicInteger failReleaseLeft = new AtomicInteger(1);
        Ledger controlledLedger = new Ledger() {
            @Override
            public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
                return base.getBalanceMinor(playerId);
            }

            @Override
            public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
                return base.sinkCharge(opId, step, player, minor);
            }

            @Override
            public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
                return base.sourceRefund(opId, step, player, minor);
            }

            @Override
            public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
                if (p2.equals(from)) {
                    return deferredP2Hold;
                }
                return base.holdFunds(opId, step, from, to, minor);
            }

            @Override
            public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
                return base.captureHold(opId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
                if (failReleaseLeft.getAndDecrement() > 0) {
                    return CompletableFuture.completedFuture(Pay.unknownRetryable(FuguErrorCode.COMMIT_UNKNOWN));
                }
                return base.releaseHold(opId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
                return base.holdStatus(holdOperationId);
            }

            @Override
            public CompletableFuture<OpenHoldsQueryResult> queryOpenHolds(UUID playerId, String reason) {
                return base.queryOpenHolds(playerId, reason);
            }
        };

        try (LoungeDatabase db = openDb(tempDir.resolve("early-resolved.db"))) {
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(controlledLedger, db);
            LifeGameManager mgr = new LifeGameManager(
                    null, LoungeConfig.defaults(), escrow, reg, null,
                    new Random(505L), () -> LifeGameEngine.seededRandom(505L));
            BlockingQueue<Runnable> mainQueue = new LinkedBlockingQueue<>();
            mgr.setMainExecutorForTest(mainQueue::add);
            InstallationRecord rec = tableRecord("lg-early", p1);

            mgr.joinSeat(p1, "A", rec, 0, 1_000L);
            mgr.joinSeat(p2, "B", rec, 1, 1_000L);
            mgr.setRateTier(p1, "lg-early", RateTier.LIGHT.ordinal(), 1_000L);
            mgr.toggleReady(p1, "lg-early", 1_000L);
            mgr.toggleReady(p2, "lg-early", 1_000L);
            assertTrue(mgr.startMatch(p1, "lg-early", -1L, 2_000L).ok());
            TableRuntime rt = mgr.runtimeForInstall("lg-early").orElseThrow();
            UUID failedMatchId = rt.matchId();

            // Fail P2 while P1's rollback release fails once; finishGroupLock is queued on mainQueue (not run yet)
            deferredP2Hold.complete(Pay.bad(true));
            Runnable finishLockTask = mainQueue.poll(2, TimeUnit.SECONDS);
            assertNotNull(finishLockTask);
            assertEquals(RuntimeState.LOCKING, rt.state());

            // Retry runs before finishGroupLock reaches the main thread and delivers match-resolved first
            escrow.retryPendingOps(20_000L);
            Runnable resolvedTask = mainQueue.poll(2, TimeUnit.SECONDS);
            assertNotNull(resolvedTask);
            resolvedTask.run(); // handleEscrowMatchResolvedOnMain arrives while still LOCKING
            finishLockTask.run(); // finishGroupLock arrives afterwards

            assertFalse(rt.lastLockFuture().join().ok());
            assertEquals(RuntimeState.LOBBY, rt.state());
            assertFalse(escrow.isMatchPendingRetry(failedMatchId));
            assertEquals(State.LOBBY_SEATED, reg.reservationOf(p1).orElseThrow().state());
            assertEquals(State.LOBBY_SEATED, reg.reservationOf(p2).orElseThrow().state());
            assertEquals(initialTotal, base.totalCoins());
            assertEquals(1_000_000L, base.balanceOf(p1));
            assertEquals(1_000_000L, base.balanceOf(p2));
        }
    }

    @Test
    void retryPendingOpsRecoversCommitUnknownIntentAndReleaseHoldRollback(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        InMemoryLedger base = new InMemoryLedger();
        base.setBalance(p1, 1_000_000L);
        base.setBalance(p2, 1_000_000L);
        long initialTotal = base.totalCoins();
        AtomicInteger failP1ReleaseLeft = new AtomicInteger(1);
        Ledger commitUnknownLedger = new Ledger() {
            @Override
            public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
                return base.getBalanceMinor(playerId);
            }

            @Override
            public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
                return base.sinkCharge(opId, step, player, minor);
            }

            @Override
            public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
                return base.sourceRefund(opId, step, player, minor);
            }

            @Override
            public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
                if (p2.equals(from)) {
                    // Simulate COMMIT_UNKNOWN where the ledger actually committed the hold
                    base.holdFunds(opId, step, from, to, minor).join();
                    return CompletableFuture.completedFuture(Pay.unknownRetryable(FuguErrorCode.COMMIT_UNKNOWN));
                }
                return base.holdFunds(opId, step, from, to, minor);
            }

            @Override
            public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
                return base.captureHold(opId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
                if (failP1ReleaseLeft.getAndDecrement() > 0) {
                    return CompletableFuture.completedFuture(Pay.unknownRetryable(FuguErrorCode.COMMIT_UNKNOWN));
                }
                return base.releaseHold(opId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
                return base.holdStatus(holdOperationId);
            }

            @Override
            public CompletableFuture<OpenHoldsQueryResult> queryOpenHolds(UUID playerId, String reason) {
                return base.queryOpenHolds(playerId, reason);
            }
        };

        try (LoungeDatabase db = openDb(tempDir.resolve("intent-recover.db"))) {
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(commitUnknownLedger, db);
            LifeGameManager mgr = new LifeGameManager(
                    null, LoungeConfig.defaults(), escrow, reg, null,
                    new Random(606L), () -> LifeGameEngine.seededRandom(606L));
            InstallationRecord rec = tableRecord("lg-intent", p1);

            mgr.joinSeat(p1, "A", rec, 0, 1_000L);
            mgr.joinSeat(p2, "B", rec, 1, 1_000L);
            mgr.setRateTier(p1, "lg-intent", RateTier.LIGHT.ordinal(), 1_000L);
            mgr.toggleReady(p1, "lg-intent", 1_000L);
            mgr.toggleReady(p2, "lg-intent", 1_000L);
            assertTrue(mgr.startMatch(p1, "lg-intent", -1L, 2_000L).ok());
            TableRuntime rt = mgr.runtimeForInstall("lg-intent").orElseThrow();

            assertFalse(rt.lastLockFuture().join().ok());
            assertEquals(RuntimeState.ROLLBACK_PENDING, rt.state());
            UUID failedMatchId = rt.matchId();
            assertTrue(escrow.isMatchPendingRetry(failedMatchId));
            assertTrue(reg.isSettlementPending(p1));
            assertTrue(reg.isSettlementPending(p2));
            // P2 has an INTENT hold with blank holdOpId and P1 has RELEASE_PENDING with a RELEASE_HOLD pending op
            assertTrue(db.listWagerTxByMatch(failedMatchId).stream()
                    .anyMatch(tx -> tx.playerUuid().equals(p2) && tx.state() == LoungeDatabase.WagerTxState.INTENT));

            escrow.retryPendingOps(20_000L);
            assertEquals(RuntimeState.LOBBY, rt.state());
            assertFalse(escrow.isMatchPendingRetry(failedMatchId));
            assertTrue(db.listWagerTxByMatch(failedMatchId).stream()
                    .allMatch(tx -> tx.state() == LoungeDatabase.WagerTxState.RELEASED));
            assertEquals(State.LOBBY_SEATED, reg.reservationOf(p1).orElseThrow().state());
            assertEquals(State.LOBBY_SEATED, reg.reservationOf(p2).orElseThrow().state());
            assertEquals(initialTotal, base.totalCoins());
            assertEquals(1_000_000L, base.balanceOf(p1));
            assertEquals(1_000_000L, base.balanceOf(p2));
        }
    }

    @Test
    void tickRetriesPlanSaveFailureWithoutLeakingPendingRetryMatches(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        InMemoryLedger ledger = new InMemoryLedger();
        ledger.setBalance(p1, 1_000_000L);
        ledger.setBalance(p2, 1_000_000L);
        long initialTotal = ledger.totalCoins();
        List<StatEntry> stats = new CopyOnWriteArrayList<>();
        Path dbPath = tempDir.resolve("plan-save-retry.db");

        try (LoungeDatabase db = openDb(dbPath)) {
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            LifeGameManager mgr = new LifeGameManager(
                    null, LoungeConfig.defaults(), escrow, reg,
                    (u, n, w, a, d) -> stats.add(new StatEntry(u, n, w, a, d)),
                    new Random(707L), () -> LifeGameEngine.seededRandom(707L));
            InstallationRecord rec = tableRecord("lg-plan", p1);

            mgr.joinSeat(p1, "A", rec, 0, 1_000L);
            mgr.joinSeat(p2, "B", rec, 1, 1_000L);
            mgr.setRateTier(p1, "lg-plan", RateTier.LIGHT.ordinal(), 1_000L);
            mgr.toggleReady(p1, "lg-plan", 1_000L);
            mgr.toggleReady(p2, "lg-plan", 1_000L);
            assertTrue(mgr.startMatch(p1, "lg-plan", -1L, 2_000L).ok());
            TableRuntime rt = mgr.runtimeForInstall("lg-plan").orElseThrow();
            assertTrue(rt.lastLockFuture().join().ok());
            UUID matchId = rt.matchId();

            // Inject a transient SQLite failure on settlement-plan persistence
            try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                    Statement st = raw.createStatement()) {
                st.execute("CREATE TRIGGER fail_settlement_plan BEFORE INSERT ON lounge_wager_tx "
                        + "WHEN NEW.kind = 'SETTLEMENT' BEGIN SELECT RAISE(ABORT, 'transient_plan_fail'); END;");
            }

            mgr.forfeitMatch(p2, "lg-plan", 3_000L);
            var firstSettle = rt.lastSettleFuture().join();
            assertFalse(firstSettle.ok());
            assertTrue(firstSettle.queuedRetry());
            assertEquals(RuntimeState.SETTLEMENT_PENDING, rt.state());
            assertFalse(rt.settlementCompleted());
            assertTrue(escrow.hasActiveEscrow(matchId));
            assertFalse(escrow.isMatchPendingRetry(matchId));
            assertTrue(mgr.hasActiveMatch("lg-plan"));
            assertTrue(reg.isSettlementPending(p1));
            assertTrue(reg.isSettlementPending(p2));
            assertEquals(0, stats.size());

            // Clear transient DB failure and tick before backoff -> still waiting; tick after 2s backoff -> settles
            try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                    Statement st = raw.createStatement()) {
                st.execute("DROP TRIGGER fail_settlement_plan;");
            }
            mgr.tickAt(4_000L);
            assertEquals(RuntimeState.SETTLEMENT_PENDING, rt.state());

            mgr.tickAt(6_000L);
            assertTrue(rt.lastSettleFuture().join().ok());
            assertEquals(RuntimeState.SETTLED, rt.state());
            assertTrue(rt.settlementCompleted());
            assertFalse(escrow.hasActiveEscrow(matchId));
            assertFalse(escrow.isMatchPendingRetry(matchId));
            assertFalse(reg.isParticipating(p1));
            assertFalse(reg.isParticipating(p2));
            assertEquals(2, stats.size());
            assertEquals(initialTotal, ledger.totalCoins());
            var plan = rt.engine().getSettlementPlan().orElseThrow();
            long expectedNetP1 = plan.resultFor(0).netMinor();
            assertTrue(expectedNetP1 > 0L);
            assertEquals(1_000_000L + expectedNetP1, ledger.balanceOf(p1));
            assertEquals(1_000_000L - expectedNetP1, ledger.balanceOf(p2));
        }
    }

    @Test
    void recoverSingleIntentHoldTxDefersWhenMultipleUnclaimedHoldsMatch(@TempDir Path tempDir) throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        InMemoryLedger base = new InMemoryLedger();
        base.setBalance(p1, 1_000_000L);
        base.setBalance(p2, 1_000_000L);
        AtomicInteger failP1ReleaseLeft = new AtomicInteger(1);
        Ledger commitUnknownLedger = new Ledger() {
            @Override
            public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
                return base.getBalanceMinor(playerId);
            }

            @Override
            public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
                return base.sinkCharge(opId, step, player, minor);
            }

            @Override
            public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
                return base.sourceRefund(opId, step, player, minor);
            }

            @Override
            public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
                if (p2.equals(from)) {
                    base.holdFunds(opId, step, from, to, minor).join();
                    return CompletableFuture.completedFuture(Pay.unknownRetryable(FuguErrorCode.COMMIT_UNKNOWN));
                }
                return base.holdFunds(opId, step, from, to, minor);
            }

            @Override
            public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
                return base.captureHold(opId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
                if (failP1ReleaseLeft.getAndDecrement() > 0) {
                    return CompletableFuture.completedFuture(Pay.unknownRetryable(FuguErrorCode.COMMIT_UNKNOWN));
                }
                return base.releaseHold(opId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
                return base.holdStatus(holdOperationId);
            }

            @Override
            public CompletableFuture<OpenHoldsQueryResult> queryOpenHolds(UUID playerId, String reason) {
                return base.queryOpenHolds(playerId, reason);
            }
        };

        try (LoungeDatabase db = openDb(tempDir.resolve("ambiguous-intent.db"))) {
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(commitUnknownLedger, db);
            LifeGameManager mgr = new LifeGameManager(
                    null, LoungeConfig.defaults(), escrow, reg, null,
                    new Random(808L), () -> LifeGameEngine.seededRandom(808L));
            InstallationRecord rec = tableRecord("lg-ambig", p1);

            mgr.joinSeat(p1, "A", rec, 0, 1_000L);
            mgr.joinSeat(p2, "B", rec, 1, 1_000L);
            mgr.setRateTier(p1, "lg-ambig", RateTier.LIGHT.ordinal(), 1_000L);
            mgr.toggleReady(p1, "lg-ambig", 1_000L);
            mgr.toggleReady(p2, "lg-ambig", 1_000L);
            assertTrue(mgr.startMatch(p1, "lg-ambig", -1L, 2_000L).ok());
            TableRuntime rt = mgr.runtimeForInstall("lg-ambig").orElseThrow();
            assertFalse(rt.lastLockFuture().join().ok());
            UUID failedMatchId = rt.matchId();

            // Add a second unclaimed open hold for p2 with the exact same (buyer, seller, amount)
            long heldAmount = base.holds.values().stream()
                    .filter(h -> p2.equals(h.from()) && "HELD".equals(h.status()))
                    .findFirst()
                    .orElseThrow()
                    .minor();
            String extraHoldId = base.holdFunds(
                    UUID.randomUUID(), "unrelated", p2,
                    WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT, heldAmount)
                    .join().operationId();
            int releaseCallsBefore = base.releaseCalls.get();

            // Ambiguous match (>1 unclaimed holds): p1's hold releases, but p2's INTENT hold is deferred untouched
            escrow.retryPendingOps(20_000L);
            assertEquals(releaseCallsBefore + 1, base.releaseCalls.get());
            assertEquals("HELD", base.holds.get(extraHoldId).status());
            assertTrue(db.listWagerTxByMatch(failedMatchId).stream()
                    .anyMatch(tx -> tx.playerUuid().equals(p2) && tx.state() == LoungeDatabase.WagerTxState.INTENT));
            assertTrue(escrow.isMatchPendingRetry(failedMatchId));
            assertEquals(RuntimeState.ROLLBACK_PENDING, rt.state());

            // Once the unrelated hold is resolved and only 1 unclaimed match remains, retry resolves cleanly
            assertTrue(base.releaseHold(UUID.randomUUID(), "unrelated-done", extraHoldId).join().ok());
            escrow.retryPendingOps(60_000L);
            assertEquals(RuntimeState.LOBBY, rt.state());
            assertFalse(escrow.isMatchPendingRetry(failedMatchId));
            assertEquals(1_000_000L, base.balanceOf(p1));
            assertEquals(1_000_000L, base.balanceOf(p2));
        }
    }
}
