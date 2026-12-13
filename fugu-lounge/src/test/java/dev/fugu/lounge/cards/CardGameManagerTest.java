package dev.fugu.lounge.cards;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.cards.CardGameSession.State;
import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.CardGameType;
import dev.fugu.lounge.cards.CardModels.SeatPlayer;
import dev.fugu.lounge.cards.CardModels.UnoCard;
import dev.fugu.lounge.cards.CardModels.UnoColor;
import dev.fugu.lounge.cards.UnoEngine.UnoRulesConfig;
import dev.fugu.lounge.cards.DaifugoEngine.DaifugoRulesConfig;
import dev.fugu.lounge.cards.TexasHoldemEngine.HoldemConfig;
import dev.fugu.lounge.cards.UnoEngine.UnoRulesConfig;
import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CardGameManagerTest {

    /** Polls until the condition holds (escrow/DB work now completes on the DB lane). */
    private static void awaitUntil(BooleanSupplier condition, long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(10L);
        }
        assertTrue(condition.getAsBoolean(), "condition not met within " + timeoutMs + "ms");
    }

    private static final class SimpleLedger implements Ledger {
        final Map<UUID, Long> balances = new HashMap<>();
        final Map<String, Long> holdAmounts = new HashMap<>();
        final Map<String, UUID> holdFrom = new HashMap<>();
        final Map<String, UUID> holdTo = new HashMap<>();
        final AtomicInteger seq = new AtomicInteger();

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
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
            long bal = balances.getOrDefault(from, 0L);
            if (bal < minor) {
                return CompletableFuture.completedFuture(Pay.bad(true));
            }
            balances.put(from, bal - minor);
            String id = "h-" + seq.incrementAndGet();
            holdAmounts.put(id, minor);
            holdFrom.put(id, from);
            holdTo.put(id, to);
            return CompletableFuture.completedFuture(Pay.good(id));
        }

        @Override
        public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
            Long amt = holdAmounts.remove(holdOperationId);
            if (amt == null) {
                return CompletableFuture.completedFuture(Pay.bad(false));
            }
            UUID to = holdTo.remove(holdOperationId);
            holdFrom.remove(holdOperationId);
            balances.put(to, balances.getOrDefault(to, 0L) + amt);
            return CompletableFuture.completedFuture(Pay.good(holdOperationId));
        }

        @Override
        public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
            Long amt = holdAmounts.remove(holdOperationId);
            if (amt == null) {
                return CompletableFuture.completedFuture(Pay.bad(false));
            }
            UUID from = holdFrom.remove(holdOperationId);
            holdTo.remove(holdOperationId);
            balances.put(from, balances.getOrDefault(from, 0L) + amt);
            return CompletableFuture.completedFuture(Pay.good(holdOperationId));
        }

        @Override
        public CompletableFuture<Pay> transfer(UUID opId, String step, UUID from, UUID to, long minor, String reason) {
            long bal = balances.getOrDefault(from, 0L);
            if (bal < minor) {
                return CompletableFuture.completedFuture(Pay.bad(true));
            }
            balances.put(from, bal - minor);
            balances.put(to, balances.getOrDefault(to, 0L) + minor);
            return CompletableFuture.completedFuture(Pay.good("tx-" + seq.incrementAndGet()));
        }
    }

    private static InstallationRecord cardTable(String id) {
        return new InstallationRecord(
                id, LoungeType.CARD_TABLE, UUID.randomUUID(), "world", 0, 64, 0, Facing.SOUTH, FeltTheme.GREEN, true, 1000L, 1000L);
    }

    private static InstallationRecord pokerTable(String id) {
        return new InstallationRecord(
                id, LoungeType.POKER_TABLE, UUID.randomUUID(), "world", 10, 64, 10, Facing.EAST, FeltTheme.NAVY, true, 1000L, 1000L);
    }

    @Test
    void botGamesForceZeroStakeAndNeverTouchEscrow(@TempDir Path tempDir) throws Exception {
        SimpleLedger ledger = new SimpleLedger();
        UUID p1 = UUID.randomUUID();
        ledger.balances.put(p1, 100_000L);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bot.db"))) {
            db.completeStartupRecovery();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(42L));

            // Attempt lobby with fillWithBots=true and a non-zero stake -> forced to 0L
            assertTrue(mgr.openLobby(cardTable("ct-1"), p1, "Alice", CardGameType.UNO, 4, 50_000L, true, BotDifficulty.NORMAL));
            CardGameSession lobby = mgr.sessionForInstall("ct-1").orElseThrow();
            assertEquals(0L, lobby.stakeMinor());
            assertTrue(mgr.startLobbyNow("ct-1", p1));
            assertEquals(State.PLAYING, lobby.state());
            assertEquals(0L, lobby.stakeMinor());
            assertEquals(0, escrow.activeCount());
            assertEquals(100_000L, ledger.balances.get(p1));
            mgr.leaveOrForfeit(p1, false);
            assertFalse(mgr.hasActiveMatch("ct-1"));

            // Solo with bots on Poker table -> forced to 0L
            assertTrue(mgr.startSoloWithBots(pokerTable("pt-1"), p1, "Alice", CardGameType.TEXAS_HOLDEM, 3, BotDifficulty.HARD));
            CardGameSession poker = mgr.sessionForInstall("pt-1").orElseThrow();
            assertEquals(0L, poker.stakeMinor());
            assertEquals(4, poker.seatCount());
            assertEquals(0, escrow.activeCount());
        }
    }

    @Test
    void crossGameMatchCheckIsolationAndSnapshotListenerAndLifecycle(@TempDir Path tempDir) throws Exception {
        SimpleLedger ledger = new SimpleLedger();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID externalPlayer = UUID.randomUUID();
        ledger.balances.put(p1, 100_000L);
        ledger.balances.put(p2, 100_000L);

        List<String> snapshotEvents = new ArrayList<>();
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("life.db"))) {
            db.completeStartupRecovery();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(7L));
            mgr.setExternalMatchCheck(id -> id.equals(externalPlayer));
            mgr.setSnapshotListener((uid, installId) -> snapshotEvents.add(uid + "@" + installId));

            // isPlayerInMatch must ONLY check CardGameManager's own state (not externalMatchCheck)
            assertFalse(mgr.isPlayerInMatch(externalPlayer));
            // But joining/opening must reject external players
            assertFalse(mgr.openLobby(cardTable("ct-1"), externalPlayer, "BilliardGuy", CardGameType.UNO, 2, 0L, false, BotDifficulty.NORMAL));

            // Incompatible table rejected (Poker on Card Table, UNO on Poker Table)
            assertFalse(mgr.openLobby(cardTable("ct-1"), p1, "Alice", CardGameType.TEXAS_HOLDEM, 2, 0L, false, BotDifficulty.NORMAL));
            assertFalse(mgr.openLobby(pokerTable("pt-1"), p1, "Alice", CardGameType.UNO, 2, 0L, false, BotDifficulty.NORMAL));

            // 2-player wagered Sevens match -> forfeit -> exact zero-sum escrow settlement + DB stats
            assertTrue(mgr.openLobby(cardTable("ct-2"), p1, "Alice", CardGameType.SEVENS, 2, 20_000L, false, BotDifficulty.NORMAL));
            assertTrue(mgr.isPlayerInMatch(p1));
            assertTrue(mgr.joinLobby("ct-2", p2, "Bob"));
            CardGameSession session = mgr.sessionForInstall("ct-2").orElseThrow();
            awaitUntil(() -> !session.isLockingInProgress() && session.state() == State.PLAYING, 3000L);
            assertEquals(State.PLAYING, session.state());
            assertTrue(session.isWagerLocked());
            assertEquals(80_000L, ledger.balances.get(p1));
            assertEquals(80_000L, ledger.balances.get(p2));
            assertFalse(snapshotEvents.isEmpty());

            // p2 forfeits -> p1 wins 40_000L pot (+20_000L net)
            mgr.leaveOrForfeit(p2, true);
            awaitUntil(() -> session.state() == State.FINISHED && escrow.activeCount() == 0
                    && ledger.balances.getOrDefault(p1, 0L) == 120_000L, 3000L);
            assertEquals(State.FINISHED, session.state());
            assertEquals(120_000L, ledger.balances.get(p1));
            assertEquals(80_000L, ledger.balances.get(p2));
            assertEquals(0, escrow.activeCount());
            awaitUntil(() -> {
                try {
                    return db.getStats(p1).map(stats -> stats.sevensWins() == 1).orElse(false);
                } catch (Exception ex) {
                    return false;
                }
            }, 3000L);
            assertEquals(1, db.getStats(p1).orElseThrow().sevensWins());
            assertEquals(20_000L, db.getStats(p1).orElseThrow().cardWagerNetMinor());
            assertEquals(-20_000L, db.getStats(p2).orElseThrow().cardWagerNetMinor());

            // Tick FINISH_RESET_TICKS -> session clears back to idle
            for (int i = 0; i <= CardGameSession.FINISH_RESET_TICKS; i++) {
                mgr.tick(10_000L + i * 50L);
            }
            assertFalse(mgr.hasActiveMatch("ct-2"));
        }
    }

    @Test
    void turnTimeoutAutoActsAndVisualHelpersAreBounded(@TempDir Path tempDir) throws Exception {
        SimpleLedger ledger = new SimpleLedger();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("timeout.db"))) {
            db.completeStartupRecovery();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(19L));
            assertTrue(mgr.openLobby(pokerTable("pt-2"), p1, "Alice", CardGameType.TEXAS_HOLDEM, 2, 0L, false, BotDifficulty.NORMAL));
            assertTrue(mgr.joinLobby("pt-2", p2, "Bob"));
            CardGameSession session = mgr.sessionForInstall("pt-2").orElseThrow();
            long startMs = session.turnStartedMs();
            int firstActor = session.currentTurnSeat();
            mgr.tick(startMs + CardGameSession.TURN_TIMEOUT_MS + 100L);
            // Turn clock reset and hand progressed (either other player's turn or hand settled by fold)
            assertTrue(session.turnStartedMs() > startMs || session.holdemEngine().isHandOver());
            assertTrue(firstActor >= 0);
        }

        assertEquals("card_discard_uno_red", CardTableVisuals.unoDiscardModelId(UnoColor.RED));
        assertEquals("card_discard_uno_wild", CardTableVisuals.unoDiscardModelId(null));
        assertEquals("poker_chip_pot_low", PokerTableVisuals.potModelForSize(100L, 2000L));
        assertEquals("poker_chip_pot_mid", PokerTableVisuals.potModelForSize(500L, 2000L));
        assertEquals("poker_chip_pot_high", PokerTableVisuals.potModelForSize(1200L, 2000L));
        Vec3 d0 = PokerTableVisuals.dealerButtonLocalPos(0, 6);
        assertEquals(0.0, d0.y(), 1e-6);
    }

    @Test
    void pokerNonTurnDepartureGivesPotAndPayoutToSurvivor(@TempDir Path tempDir) throws Exception {
        SimpleLedger ledger = new SimpleLedger();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        ledger.balances.put(p1, 100_000L);
        ledger.balances.put(p2, 100_000L);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("poker-forfeit.db"))) {
            db.completeStartupRecovery();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(13L));

            assertTrue(mgr.openLobby(pokerTable("pt-forfeit"), p1, "Alice", CardGameType.TEXAS_HOLDEM, 2, 10_000L, false, BotDifficulty.NORMAL));
            assertTrue(mgr.joinLobby("pt-forfeit", p2, "Bob"));
            CardGameSession session = mgr.sessionForInstall("pt-forfeit").orElseThrow();
            awaitUntil(() -> !session.isLockingInProgress() && session.state() == State.PLAYING, 3000L);
            assertEquals(State.PLAYING, session.state());

            int turnSeat = session.currentTurnSeat();
            int nonTurnSeat = turnSeat == 0 ? 1 : 0;
            UUID nonTurnPlayer = session.seats().get(nonTurnSeat).id();
            UUID survivor = session.seats().get(turnSeat).id();

            mgr.leaveOrForfeit(nonTurnPlayer, true);
            awaitUntil(() -> session.state() == State.FINISHED && escrow.activeCount() == 0
                    && ledger.balances.getOrDefault(survivor, 0L) == 110_000L, 3000L);

            assertEquals(State.FINISHED, session.state());
            assertEquals(110_000L, ledger.balances.get(survivor));
            assertEquals(90_000L, ledger.balances.get(nonTurnPlayer));
            assertEquals(0, escrow.activeCount());
            assertTrue(session.finalSummaryLine().contains(session.seats().get(turnSeat).name()));
        }
    }

    @Test
    void customUnoDaifugoAndPokerRulesAreAppliedToSessionEngines(@TempDir Path tempDir) throws Exception {
        SimpleLedger ledger = new SimpleLedger();
        UUID p1 = UUID.randomUUID();
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("rules.db"))) {
            db.completeStartupRecovery();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(5L));

            UnoRulesConfig unoCfg = new UnoRulesConfig(false, false, true);
            assertTrue(mgr.startSoloWithBots(
                    cardTable("ct-uno-rules"), p1, "Alice", CardGameType.UNO, 2, BotDifficulty.NORMAL,
                    unoCfg, null, null));
            assertEquals(unoCfg, mgr.sessionForInstall("ct-uno-rules").orElseThrow().unoEngine().rules());
            mgr.leaveOrForfeit(p1, false);

            DaifugoRulesConfig dfCfg = new DaifugoRulesConfig(false, false, true, false, true, true);
            assertTrue(mgr.startSoloWithBots(
                    cardTable("ct-df-rules"), p1, "Alice", CardGameType.DAIFUGO, 2, BotDifficulty.NORMAL,
                    null, dfCfg, null));
            assertEquals(dfCfg, mgr.sessionForInstall("ct-df-rules").orElseThrow().daifugoEngine().rules());
            mgr.leaveOrForfeit(p1, false);

            HoldemConfig holdemCfg = new HoldemConfig(250L, 500L, 5_000L);
            assertTrue(mgr.startSoloWithBots(
                    pokerTable("pt-rules"), p1, "Alice", CardGameType.TEXAS_HOLDEM, 1, BotDifficulty.HARD,
                    null, null, holdemCfg));
            CardGameSession poker = mgr.sessionForInstall("pt-rules").orElseThrow();
            assertEquals(holdemCfg, poker.holdemEngine().config());
            assertEquals(5_000L, poker.holdemEngine().chips(0) + poker.holdemEngine().handCommitted(0));
            assertEquals(10_000L, poker.holdemEngine().initialTotalChips());
        }
    }

    @Test
    void forfeitedPlayerReceivesZeroSubsequentSnapshotsAndExcludedFromPayouts(@TempDir Path tempDir) throws Exception {
        SimpleLedger ledger = new SimpleLedger();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        ledger.balances.put(p1, 100_000L);
        ledger.balances.put(p2, 100_000L);
        ledger.balances.put(p3, 100_000L);

        List<UUID> snapshotRecipients = new ArrayList<>();
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("forfeit3p.db"))) {
            db.completeStartupRecovery();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(23L));
            mgr.setSnapshotListener((uid, id) -> snapshotRecipients.add(uid));

            assertTrue(mgr.openLobby(cardTable("ct-3p"), p1, "Alice", CardGameType.SEVENS, 3, 10_000L, false, BotDifficulty.NORMAL));
            assertTrue(mgr.joinLobby("ct-3p", p2, "Bob"));
            assertTrue(mgr.joinLobby("ct-3p", p3, "Charlie"));
            CardGameSession session = mgr.sessionForInstall("ct-3p").orElseThrow();
            awaitUntil(() -> !session.isLockingInProgress() && session.state() == State.PLAYING, 3000L);
            assertEquals(State.PLAYING, session.state());

            // p2 forfeits -> receives departure close snapshot, then MUST receive zero snapshots afterwards
            mgr.leaveOrForfeit(p2, true);
            snapshotRecipients.clear();

            // Also verify payout exclusion directly on a 3P poker session with forfeited seat holding chips
            CardGameSession poker3 = new CardGameSession(
                    UUID.randomUUID(), pokerTable("pt-3p-forfeit"), CardGameType.TEXAS_HOLDEM,
                    State.LOBBY, p1, "Alice", 3, 10_000L, false, BotDifficulty.NORMAL);
            assertTrue(poker3.addHumanSeat(p2, "Bob"));
            assertTrue(poker3.addHumanSeat(p3, "Charlie"));
            poker3.startEngines(new Random(7L), 1_000L);
            poker3.markForfeited(0); // Alice forfeits even though she has starting chips
            Map<UUID, Long> payouts = poker3.computeFinalPayoutsMinor(-1);
            assertEquals(0L, payouts.get(p1));
            assertEquals(30_000L, payouts.get(p1) + payouts.get(p2) + payouts.get(p3));
            assertTrue(poker3.determineWinnerSeat() != 0);

            // Advance the 3P Sevens match via turn timeouts until finished; p2 must get zero snapshots & zero payout
            long clock = session.turnStartedMs();
            int guard = 0;
            while (session.state() == State.PLAYING && guard++ < 250) {
                clock += CardGameSession.TURN_TIMEOUT_MS + 10L;
                mgr.tick(clock);
            }
            awaitUntil(() -> session.state() == State.FINISHED && escrow.activeCount() == 0
                    && !escrow.isSettling(p1) && !escrow.isSettling(p2) && !escrow.isSettling(p3)
                    && ledger.balances.getOrDefault(p1, 0L)
                    + ledger.balances.getOrDefault(p2, 0L)
                    + ledger.balances.getOrDefault(p3, 0L) == 300_000L
                    && ledger.balances.getOrDefault(p2, 0L) == 90_000L, 3000L);
            assertEquals(State.FINISHED, session.state());
            assertFalse(snapshotRecipients.contains(p2), "Forfeited player must never receive subsequent snapshots");
            assertEquals(90_000L, ledger.balances.get(p2), "Forfeited player must receive 0 payout");
            assertEquals(300_000L, ledger.balances.get(p1) + ledger.balances.get(p2) + ledger.balances.get(p3));
            assertFalse(session.finalSummaryLine().isBlank());
        }
    }

    @Test
    void disconnectDuringAsyncLockGroupClearsGhostPlayerAndRefundsEscrow(@TempDir Path tempDir) throws Exception {
        SimpleLedger delegate = new SimpleLedger();
        ConcurrentLinkedQueue<CompletableFuture<Pay>> pendingHolds = new ConcurrentLinkedQueue<>();
        Ledger asyncLedger = new Ledger() {
            @Override
            public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
                return delegate.getBalanceMinor(playerId);
            }

            @Override
            public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
                return delegate.sinkCharge(opId, step, player, minor);
            }

            @Override
            public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
                return delegate.sourceRefund(opId, step, player, minor);
            }

            @Override
            public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
                CompletableFuture<Pay> gate = new CompletableFuture<>();
                pendingHolds.add(gate);
                return gate.thenCompose(ignored -> delegate.holdFunds(opId, step, from, to, minor));
            }

            @Override
            public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
                return delegate.captureHold(opId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
                return delegate.releaseHold(opId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<Pay> transfer(UUID opId, String step, UUID from, UUID to, long minor, String reason) {
                return delegate.transfer(opId, step, from, to, minor, reason);
            }
        };

        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        delegate.balances.put(p1, 100_000L);
        delegate.balances.put(p2, 100_000L);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("lock-dc.db"))) {
            db.completeStartupRecovery();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(asyncLedger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(31L));

            // Case A: non-host p2 disconnects mid-lock -> p2 removed cleanly, escrow refunded, host remains in lobby
            assertTrue(mgr.openLobby(cardTable("ct-dc1"), p1, "Alice", CardGameType.UNO, 2, 10_000L, false, BotDifficulty.NORMAL));
            assertTrue(mgr.joinLobby("ct-dc1", p2, "Bob"));
            CardGameSession s1 = mgr.sessionForInstall("ct-dc1").orElseThrow();
            assertTrue(s1.isLockingInProgress());

            mgr.handlePlayerQuit(p2);
            awaitUntil(() -> {
                CompletableFuture<Pay> gate;
                while ((gate = pendingHolds.poll()) != null) {
                    gate.complete(Pay.good());
                }
                return !s1.isLockingInProgress() && s1.state() == State.LOBBY && escrow.activeCount() == 0;
            }, 3000L);

            assertFalse(s1.isLockingInProgress());
            assertEquals(State.LOBBY, s1.state());
            assertFalse(s1.involvesHuman(p2));
            assertFalse(mgr.isPlayerInMatch(p2));
            assertTrue(mgr.isPlayerInMatch(p1));
            assertEquals(0, escrow.activeCount());
            assertEquals(100_000L, delegate.balances.get(p1));
            assertEquals(100_000L, delegate.balances.get(p2));

            // Case B: host p1 disconnects mid-lock -> entire lobby reset to idle and no ghost players remain
            assertTrue(mgr.joinLobby("ct-dc1", p2, "Bob"));
            assertTrue(s1.isLockingInProgress());
            mgr.handlePlayerQuit(p1);
            awaitUntil(() -> {
                CompletableFuture<Pay> gate;
                while ((gate = pendingHolds.poll()) != null) {
                    gate.complete(Pay.good());
                }
                return !mgr.hasActiveMatch("ct-dc1") && escrow.activeCount() == 0;
            }, 3000L);

            assertFalse(mgr.hasActiveMatch("ct-dc1"));
            assertFalse(mgr.isPlayerInMatch(p1));
            assertFalse(mgr.isPlayerInMatch(p2));
            assertEquals(0, escrow.activeCount());
            assertEquals(100_000L, delegate.balances.get(p1));
            assertEquals(100_000L, delegate.balances.get(p2));
        }
    }

    @Test
    void pokerPersonalCashOutConservesPoolExactly() {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        CardGameSession session = new CardGameSession(
                UUID.randomUUID(), pokerTable("pt-cashout"), CardGameType.TEXAS_HOLDEM,
                State.LOBBY, p1, "Alice", 3, 10_000L, false, BotDifficulty.NORMAL);
        assertTrue(session.addHumanSeat(p2, "Bob"));
        assertTrue(session.addHumanSeat(p3, "Charlie"));
        Random rng = new Random(7L);
        session.startEngines(rng, 1_000L);
        TexasHoldemEngine eng = session.holdemEngine();
        long pool = 30_000L;
        assertEquals(pool, session.pokerRemainingPoolMinor());

        // Cash-out mid-hand is rejected
        assertThrows(IllegalStateException.class, () -> session.cashOutPokerSeat(1));

        int guard = 0;
        while (eng.phase() == TexasHoldemEngine.Phase.BETTING && guard++ < 1000) {
            int seat = eng.currentSeat();
            if (eng.canCheck(seat)) {
                eng.check(seat);
            } else {
                eng.call(seat);
            }
        }
        assertEquals(TexasHoldemEngine.Phase.HAND_OVER, eng.phase());

        int leaver = eng.chips(0) >= eng.chips(1) && eng.chips(0) >= eng.chips(2) ? 0 : (eng.chips(1) >= eng.chips(2) ? 1 : 2);
        long expectedShare = TexasHoldemEngine.proportionalShareMinor(
                pool, eng.chips(leaver), eng.remainingChipTotal());
        long share = session.cashOutPokerSeat(leaver);
        assertEquals(expectedShare, share);
        assertEquals(share, session.pokerCashOutPayoutMinor(leaver));
        assertEquals(pool - share, session.pokerRemainingPoolMinor());
        assertTrue(session.isForfeited(leaver));

        // Recorded amount is immutable even after further events
        Map<UUID, Long> midPayouts = session.computeFinalPayoutsMinor(-1);
        assertEquals(share, midPayouts.get(session.seats().get(leaver).id()));
        assertEquals(pool, midPayouts.values().stream().mapToLong(Long::longValue).sum());

        // Next hand: cashed-out seat is out of dealing/blinds entirely
        eng.startNextHand(rng);
        assertEquals(TexasHoldemEngine.Phase.BETTING, eng.phase());
        assertTrue(eng.holeCards(leaver).isEmpty());
        assertTrue(eng.smallBlindSeat() != leaver && eng.bigBlindSeat() != leaver);

        guard = 0;
        while (eng.phase() == TexasHoldemEngine.Phase.BETTING && guard++ < 1000) {
            int seat = eng.currentSeat();
            if (eng.canCheck(seat)) {
                eng.check(seat);
            } else {
                eng.call(seat);
            }
        }
        assertEquals(TexasHoldemEngine.Phase.HAND_OVER, eng.phase());
        int survivor = -1;
        int secondLeaver = -1;
        for (int i = 0; i < 3; i++) {
            if (i != leaver && eng.chips(i) > 0 && !eng.isEliminated(i)) {
                if (survivor < 0) {
                    survivor = i;
                } else {
                    secondLeaver = i;
                }
            }
        }
        assertTrue(secondLeaver >= 0, "a second active seat must remain after hand 2");
        long share2 = session.cashOutPokerSeat(secondLeaver);
        assertEquals(TexasHoldemEngine.Phase.MATCH_OVER, eng.phase());
        assertEquals(survivor, eng.matchWinnerSeat());

        Map<UUID, Long> payouts = session.computeFinalPayoutsMinor(-1);
        assertEquals(pool, payouts.values().stream().mapToLong(Long::longValue).sum(),
                "cash-outs + survivor remainder must equal the initial pool to the minor");
        assertEquals(share, payouts.get(session.seats().get(leaver).id()));
        assertEquals(share2, payouts.get(session.seats().get(secondLeaver).id()));
        assertEquals(pool - share - share2, payouts.get(session.seats().get(survivor).id()));
    }

    @Test
    void otherTableReservationSurvivesOldTableFinish(@TempDir Path tempDir) throws Exception {
        SimpleLedger ledger = new SimpleLedger();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("reg-other.db"))) {
            db.completeStartupRecovery();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(23L));
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            mgr.setParticipationRegistry(reg);

            assertTrue(mgr.openLobby(cardTable("ct-A"), p1, "Alice", CardGameType.UNO, 3, 0L, false, BotDifficulty.NORMAL));
            assertTrue(mgr.joinLobby("ct-A", p2, "Bob"));
            assertTrue(mgr.joinLobby("ct-A", p3, "Charlie"));
            CardGameSession tableA = mgr.sessionForInstall("ct-A").orElseThrow();
            assertEquals(State.PLAYING, tableA.state());
            assertEquals("ct-A", reg.reservationOf(p2).orElseThrow().installId());

            // Bob forfeits table A mid-match -> his A reservation is released (matching only).
            mgr.leaveOrForfeit(p2, true);
            assertTrue(reg.reservationOf(p2).isEmpty());

            // Bob immediately seats at a different table B and holds a fresh reservation.
            assertTrue(mgr.openLobby(cardTable("ct-B"), p2, "Bob", CardGameType.UNO, 2, 0L, false, BotDifficulty.NORMAL));
            var bobAtB = reg.reservationOf(p2).orElseThrow();
            assertEquals("ct-B", bobAtB.installId());
            assertEquals(LoungeParticipationRegistry.State.LOBBY_SEATED, bobAtB.state());

            // Table A finishes (Charlie leaves -> Alice wins by elimination).
            mgr.leaveOrForfeit(p3, true);
            assertEquals(State.FINISHED, tableA.state());
            // Bob's table-B reservation must be untouched by A's settlement marking.
            var bobAfterFinish = reg.reservationOf(p2).orElseThrow();
            assertEquals("ct-B", bobAfterFinish.installId());
            assertEquals(LoungeParticipationRegistry.State.LOBBY_SEATED, bobAfterFinish.state());

            // A's finish-countdown cleanup must also not delete Bob's B reservation.
            for (int i = 0; i < 120; i++) {
                mgr.tick(2_000_000L + i);
            }
            assertFalse(mgr.hasActiveMatch("ct-A"));
            assertTrue(mgr.hasActiveMatch("ct-B"));
            var bobAfterCleanup = reg.reservationOf(p2).orElseThrow();
            assertEquals("ct-B", bobAfterCleanup.installId());
            assertEquals(LoungeParticipationRegistry.State.LOBBY_SEATED, bobAfterCleanup.state());
        }
    }

    @Test
    void registryRejoinRestoresActiveMatchState(@TempDir Path tempDir) throws Exception {
        SimpleLedger ledger = new SimpleLedger();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("reg-rejoin.db"))) {
            db.completeStartupRecovery();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(29L));
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            mgr.setParticipationRegistry(reg);

            assertTrue(mgr.openLobby(cardTable("ct-rejoin"), p1, "Alice", CardGameType.UNO, 3, 0L, false, BotDifficulty.NORMAL));
            assertTrue(mgr.joinLobby("ct-rejoin", p2, "Bob"));
            assertTrue(mgr.joinLobby("ct-rejoin", p3, "Charlie"));
            CardGameSession session = mgr.sessionForInstall("ct-rejoin").orElseThrow();
            assertEquals(State.PLAYING, session.state());

            mgr.handlePlayerQuit(p2);
            assertTrue(session.isDisconnected(p2));
            // Simulate the registry-side grace state, then rejoin within grace.
            reg.markReconnectGrace(p2, System.currentTimeMillis());
            assertEquals(LoungeParticipationRegistry.State.RECONNECT_GRACE, reg.reservationOf(p2).orElseThrow().state());

            mgr.handlePlayerJoin(p2);
            assertFalse(session.isDisconnected(p2));
            var res = reg.reservationOf(p2).orElseThrow();
            assertEquals(LoungeParticipationRegistry.State.ACTIVE_MATCH, res.state());
            assertEquals(session.matchId(), res.matchId());
            assertEquals("ct-rejoin", res.installId());
        }
    }

    @Test
    void lockFailureRestoresLobbySeatedReservations(@TempDir Path tempDir) throws Exception {
        SimpleLedger ledger = new SimpleLedger();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        ledger.balances.put(p1, 100_000L);
        ledger.balances.put(p2, 0L); // insufficient for the wager -> lockGroup NSF failure
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("reg-lockfail.db"))) {
            db.completeStartupRecovery();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(31L));
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            mgr.setParticipationRegistry(reg);

            assertTrue(mgr.openLobby(cardTable("ct-lockfail"), p1, "Alice", CardGameType.UNO, 2, 10_000L, false, BotDifficulty.NORMAL));
            assertTrue(mgr.joinLobby("ct-lockfail", p2, "Bob"));
            CardGameSession session = mgr.sessionForInstall("ct-lockfail").orElseThrow();
            awaitUntil(() -> !session.isLockingInProgress() && session.state() == State.LOBBY, 3000L);

            assertEquals(State.LOBBY, session.state());
            assertEquals(LoungeParticipationRegistry.State.LOBBY_SEATED,
                    reg.reservationOf(p1).orElseThrow().state(), "host returns to LOBBY_SEATED after lock failure");
            assertEquals(LoungeParticipationRegistry.State.LOBBY_SEATED,
                    reg.reservationOf(p2).orElseThrow().state(), "failed player returns to LOBBY_SEATED");
            assertFalse(mgr.isPlayerInMatch(p2) == false, "both players remain lobby members");
        }
    }

    @Test
    void pokerCashOutThenAllDisconnectPreservesFixedPayout(@TempDir Path tempDir) throws Exception {
        SimpleLedger ledger = new SimpleLedger();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        ledger.balances.put(p1, 100_000L);
        ledger.balances.put(p2, 100_000L);
        ledger.balances.put(p3, 100_000L);
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("poker-cashout-dc.db"))) {
            db.completeStartupRecovery();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(13L));

            assertTrue(mgr.openLobby(pokerTable("pt-cashout-dc"), p1, "Alice", CardGameType.TEXAS_HOLDEM, 3, 10_000L, false, BotDifficulty.NORMAL));
            assertTrue(mgr.joinLobby("pt-cashout-dc", p2, "Bob"));
            assertTrue(mgr.joinLobby("pt-cashout-dc", p3, "Charlie"));
            CardGameSession session = mgr.sessionForInstall("pt-cashout-dc").orElseThrow();
            awaitUntil(() -> !session.isLockingInProgress() && session.state() == State.PLAYING, 3000L);

            TexasHoldemEngine eng = session.holdemEngine();
            int guard = 0;
            while (eng.phase() == TexasHoldemEngine.Phase.BETTING && guard++ < 1000) {
                int seat = eng.currentSeat();
                if (eng.canCheck(seat)) {
                    eng.check(seat);
                } else {
                    eng.call(seat);
                }
            }
            assertEquals(TexasHoldemEngine.Phase.HAND_OVER, eng.phase());
            int leaverSeat = eng.chips(0) >= eng.chips(1) && eng.chips(0) >= eng.chips(2) ? 0
                    : (eng.chips(1) >= eng.chips(2) ? 1 : 2);
            UUID leaverId = session.seats().get(leaverSeat).id();
            assertTrue(mgr.cashOutPokerSeat(leaverId));
            long fixedShare = session.pokerCashOutPayoutMinor(leaverSeat);
            assertTrue(fixedShare > 0L, "cashed-out seat must hold a fixed positive share");
            long remainingPool = session.pokerRemainingPoolMinor();
            List<UUID> others = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                if (i != leaverSeat) {
                    others.add(session.seats().get(i).id());
                }
            }
            long splitBase = remainingPool / others.size();
            long splitRem = remainingPool % others.size();

            mgr.handlePlayerQuit(others.get(0));
            mgr.handlePlayerQuit(others.get(1));

            awaitUntil(() -> session.state() == State.FINISHED && escrow.activeCount() == 0
                    && ledger.balances.getOrDefault(leaverId, 0L) == 90_000L + fixedShare, 3000L);
            assertEquals(State.FINISHED, session.state());
            assertEquals(90_000L + fixedShare, ledger.balances.get(leaverId),
                    "fixed cash-out must survive everyone else disconnecting");
            long total = ledger.balances.getOrDefault(p1, 0L) + ledger.balances.getOrDefault(p2, 0L)
                    + ledger.balances.getOrDefault(p3, 0L);
            assertEquals(300_000L, total, "total balances preserved exactly");
            for (int i = 0; i < others.size(); i++) {
                long expected = 90_000L + splitBase + (i < splitRem ? 1L : 0L);
                assertEquals(expected, ledger.balances.get(others.get(i)),
                        "remaining pool split evenly among the other seats");
            }
            assertEquals(0, escrow.activeCount());
        }
    }

    @Test
    void shutdownDoesNotRefundActiveWager(@TempDir Path tempDir) throws Exception {
        SimpleLedger ledger = new SimpleLedger();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        ledger.balances.put(p1, 100_000L);
        ledger.balances.put(p2, 100_000L);
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("shutdown.db"))) {
            db.completeStartupRecovery();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(41L));
            assertTrue(mgr.openLobby(cardTable("ct-shutdown"), p1, "Alice", CardGameType.UNO, 2, 10_000L, false, BotDifficulty.NORMAL));
            assertTrue(mgr.joinLobby("ct-shutdown", p2, "Bob"));
            CardGameSession session = mgr.sessionForInstall("ct-shutdown").orElseThrow();
            awaitUntil(() -> !session.isLockingInProgress() && session.state() == State.PLAYING, 3000L);
            assertEquals(90_000L, ledger.balances.get(p1));
            int activeBefore = escrow.activeCount();
            assertTrue(activeBefore > 0);

            mgr.shutdown();

            assertEquals(activeBefore, escrow.activeCount(), "shutdown must not cancel/refund active escrow");
            assertEquals(90_000L, ledger.balances.get(p1));
            assertEquals(90_000L, ledger.balances.get(p2));
        }
    }

    @Test
    void timeoutSwapTargetSkipsForfeitedSeats() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("P0", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1", BotDifficulty.NORMAL),
                SeatPlayer.bot("P2", BotDifficulty.NORMAL));
        UnoEngine engine = new UnoEngine(seats, UnoRulesConfig.DEFAULT, List.of(
                List.of(UnoCard.parse("U:R7"), UnoCard.parse("U:R2")),
                List.of(UnoCard.parse("U:B1")),
                List.of(UnoCard.parse("U:Y1"))),
                List.of(UnoCard.parse("U:Y9")), UnoCard.parse("U:R5"), UnoColor.RED, new Random(1L));
        assertEquals(1, CardGameManager.pickTimeoutSwapTarget(engine, 0));
        assertTrue(engine.eliminateOrForfeitSeat(1));
        assertEquals(2, CardGameManager.pickTimeoutSwapTarget(engine, 0),
                "timeout swap target must skip the forfeited seat");
        assertTrue(engine.eliminateOrForfeitSeat(2));
        assertEquals(-1, CardGameManager.pickTimeoutSwapTarget(engine, 0));
    }

    @Test
    void soloBotPokerCashOutFinishesAndReturnsTableToIdle(@TempDir Path tempDir) throws Exception {
        SimpleLedger ledger = new SimpleLedger();
        UUID p1 = UUID.randomUUID();
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("solo-cashout.db"))) {
            db.completeStartupRecovery();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(53L));

            assertTrue(mgr.startSoloWithBots(
                    pokerTable("pt-solo-cashout"), p1, "Alice", CardGameType.TEXAS_HOLDEM, 2, BotDifficulty.NORMAL));
            CardGameSession session = mgr.sessionForInstall("pt-solo-cashout").orElseThrow();
            assertEquals(State.PLAYING, session.state());
            assertTrue(session.isBotGame());
            assertEquals(0L, session.stakeMinor());
            TexasHoldemEngine eng = session.holdemEngine();

            int guard = 0;
            while (eng.phase() == TexasHoldemEngine.Phase.BETTING && guard++ < 1000) {
                int seat = eng.currentSeat();
                if (eng.canCheck(seat)) {
                    eng.check(seat);
                } else {
                    eng.call(seat);
                }
            }
            assertEquals(TexasHoldemEngine.Phase.HAND_OVER, eng.phase());
            assertFalse(eng.isMatchFinished(), "bots remain, so the engine match is not over");

            assertTrue(mgr.cashOutPokerSeat(p1), "solo human cash-out must succeed");
            assertEquals(State.FINISHED, session.state(),
                    "last human cashing out vs bots must finish the session (no PLAYING soft-lock)");
            assertEquals(0L, session.computeFinalPayoutsMinor(-1).getOrDefault(p1, -1L),
                    "bot game pays zero minor to the human");

            for (int i = 0; i < 120; i++) {
                mgr.tick(3_000_000L + i);
            }
            assertFalse(mgr.hasActiveMatch("pt-solo-cashout"),
                    "table must return to IDLE after the finish countdown (removable again)");
        }
    }
}
