package dev.fugu.lounge.cards;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.cards.CardGameSession.State;
import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.CardGameType;
import dev.fugu.lounge.cards.CardModels.UnoColor;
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
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CardGameManagerTest {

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
            assertEquals(State.PLAYING, session.state());
            assertTrue(session.isWagerLocked());
            assertEquals(80_000L, ledger.balances.get(p1));
            assertEquals(80_000L, ledger.balances.get(p2));
            assertFalse(snapshotEvents.isEmpty());

            // p2 forfeits -> p1 wins 40_000L pot (+20_000L net)
            mgr.leaveOrForfeit(p2, true);
            assertEquals(State.FINISHED, session.state());
            assertEquals(120_000L, ledger.balances.get(p1));
            assertEquals(80_000L, ledger.balances.get(p2));
            assertEquals(0, escrow.activeCount());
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
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(13L));

            assertTrue(mgr.openLobby(pokerTable("pt-forfeit"), p1, "Alice", CardGameType.TEXAS_HOLDEM, 2, 10_000L, false, BotDifficulty.NORMAL));
            assertTrue(mgr.joinLobby("pt-forfeit", p2, "Bob"));
            CardGameSession session = mgr.sessionForInstall("pt-forfeit").orElseThrow();
            assertEquals(State.PLAYING, session.state());

            int turnSeat = session.currentTurnSeat();
            int nonTurnSeat = turnSeat == 0 ? 1 : 0;
            UUID nonTurnPlayer = session.seats().get(nonTurnSeat).id();
            UUID survivor = session.seats().get(turnSeat).id();

            mgr.leaveOrForfeit(nonTurnPlayer, true);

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
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(23L));
            mgr.setSnapshotListener((uid, id) -> snapshotRecipients.add(uid));

            assertTrue(mgr.openLobby(cardTable("ct-3p"), p1, "Alice", CardGameType.SEVENS, 3, 10_000L, false, BotDifficulty.NORMAL));
            assertTrue(mgr.joinLobby("ct-3p", p2, "Bob"));
            assertTrue(mgr.joinLobby("ct-3p", p3, "Charlie"));
            CardGameSession session = mgr.sessionForInstall("ct-3p").orElseThrow();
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
        List<CompletableFuture<Pay>> pendingHolds = new ArrayList<>();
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
        };

        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        delegate.balances.put(p1, 100_000L);
        delegate.balances.put(p2, 100_000L);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("lock-dc.db"))) {
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(asyncLedger, db);
            CardGameManager mgr = new CardGameManager(null, LoungeConfig.defaults(), db, escrow, new Random(31L));

            // Case A: non-host p2 disconnects mid-lock -> p2 removed cleanly, escrow refunded, host remains in lobby
            assertTrue(mgr.openLobby(cardTable("ct-dc1"), p1, "Alice", CardGameType.UNO, 2, 10_000L, false, BotDifficulty.NORMAL));
            assertTrue(mgr.joinLobby("ct-dc1", p2, "Bob"));
            CardGameSession s1 = mgr.sessionForInstall("ct-dc1").orElseThrow();
            assertTrue(s1.isLockingInProgress());

            mgr.handlePlayerQuit(p2);
            while (!pendingHolds.isEmpty()) {
                pendingHolds.remove(0).complete(Pay.good());
            }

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
            while (!pendingHolds.isEmpty()) {
                pendingHolds.remove(0).complete(Pay.good());
            }

            assertFalse(mgr.hasActiveMatch("ct-dc1"));
            assertFalse(mgr.isPlayerInMatch(p1));
            assertFalse(mgr.isPlayerInMatch(p2));
            assertEquals(0, escrow.activeCount());
            assertEquals(100_000L, delegate.balances.get(p1));
            assertEquals(100_000L, delegate.balances.get(p2));
        }
    }
}
