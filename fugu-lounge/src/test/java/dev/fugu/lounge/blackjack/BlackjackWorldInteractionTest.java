package dev.fugu.lounge.blackjack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.lounge.LoungeInstallationManager;
import dev.fugu.lounge.LoungeItems;
import dev.fugu.lounge.blackjack.BlackjackCard.Rank;
import dev.fugu.lounge.blackjack.BlackjackCard.Suit;
import dev.fugu.lounge.blackjack.BlackjackManager.AnimStage;
import dev.fugu.lounge.blackjack.BlackjackManager.TableRuntime;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.ActionResult;
import dev.fugu.lounge.blackjack.BlackjackWorldGeometry.HitZone;
import dev.fugu.lounge.blackjack.BlackjackWorldGeometry.HitZoneType;
import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpKind;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpRecord;
import dev.fugu.lounge.db.LoungeDatabase.StatsRecord;
import dev.fugu.lounge.economy.LoungeEconomy.HoldLookup;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BlackjackWorldInteractionTest {

    private static final class InMemoryLedger implements Ledger {
        final Map<UUID, Long> balances = new HashMap<>();
        final Map<String, Long> holdAmounts = new HashMap<>();
        final Map<String, UUID> holdFrom = new HashMap<>();
        final Map<String, UUID> holdTo = new HashMap<>();
        final Map<String, HoldLookup> holdStates = new HashMap<>();
        final AtomicInteger holdSeq = new AtomicInteger();
        final AtomicInteger sourceRefundCalls = new AtomicInteger();
        final AtomicInteger releaseCalls = new AtomicInteger();
        final AtomicInteger captureCalls = new AtomicInteger();
        final AtomicInteger transferCalls = new AtomicInteger();
        final List<String> transferReasons = new ArrayList<>();
        final List<String> releaseKeys = new ArrayList<>();
        final Set<String> failCaptureWithUnknown = new HashSet<>();
        final Set<String> failCaptureAsMissing = new HashSet<>();
        boolean failAllReleases = false;
        Consumer<String> onHoldCreated;
        CompletableFuture<Void> settleGate;

        @Override
        public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
            return CompletableFuture.completedFuture(balances.getOrDefault(playerId, 0L));
        }

        @Override
        public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID playerId, long minor) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID playerId, long minor) {
            sourceRefundCalls.incrementAndGet();
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
            long bal = balances.getOrDefault(from, 0L);
            if (bal < minor) {
                return CompletableFuture.completedFuture(Pay.bad(true));
            }
            balances.put(from, bal - minor);
            String id = "bj-h-" + holdSeq.incrementAndGet();
            holdAmounts.put(id, minor);
            holdFrom.put(id, from);
            holdTo.put(id, to);
            holdStates.put(id, HoldLookup.HELD);
            if (onHoldCreated != null) {
                onHoldCreated.accept(id);
            }
            return CompletableFuture.completedFuture(Pay.good(id));
        }

        @Override
        public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
            if (settleGate != null && !settleGate.isDone()) {
                return settleGate.thenCompose(v -> captureHold(opId, step, holdOperationId));
            }
            captureCalls.incrementAndGet();
            if (failCaptureWithUnknown.contains(holdOperationId)) {
                return CompletableFuture.completedFuture(Pay.bad(FuguErrorCode.COMMIT_UNKNOWN));
            }
            if (failCaptureAsMissing.contains(holdOperationId)) {
                holdStates.put(holdOperationId, HoldLookup.NOT_FOUND);
                UUID from = holdFrom.get(holdOperationId);
                if (from != null) {
                    long amt = holdAmounts.getOrDefault(holdOperationId, 0L);
                    balances.put(from, balances.getOrDefault(from, 0L) + amt);
                    holdFrom.remove(holdOperationId);
                }
                return CompletableFuture.completedFuture(Pay.bad(FuguErrorCode.VALIDATION_FAILED));
            }
            if (holdStates.get(holdOperationId) != HoldLookup.HELD) {
                return CompletableFuture.completedFuture(Pay.good(holdOperationId));
            }
            holdStates.put(holdOperationId, HoldLookup.COMMITTED);
            UUID to = holdTo.get(holdOperationId);
            long amt = holdAmounts.getOrDefault(holdOperationId, 0L);
            balances.put(to, balances.getOrDefault(to, 0L) + amt);
            return CompletableFuture.completedFuture(Pay.good(holdOperationId));
        }

        @Override
        public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
            if (settleGate != null && !settleGate.isDone()) {
                return settleGate.thenCompose(v -> releaseHold(opId, step, holdOperationId));
            }
            releaseCalls.incrementAndGet();
            releaseKeys.add(opId + ":" + step);
            if (failAllReleases) {
                return CompletableFuture.completedFuture(Pay.bad(FuguErrorCode.COMMIT_UNKNOWN));
            }
            if (holdStates.get(holdOperationId) != HoldLookup.HELD) {
                return CompletableFuture.completedFuture(Pay.good(holdOperationId));
            }
            holdStates.put(holdOperationId, HoldLookup.RELEASED);
            UUID from = holdFrom.get(holdOperationId);
            long amt = holdAmounts.getOrDefault(holdOperationId, 0L);
            balances.put(from, balances.getOrDefault(from, 0L) + amt);
            return CompletableFuture.completedFuture(Pay.good(holdOperationId));
        }

        @Override
        public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
            return CompletableFuture.completedFuture(holdStates.getOrDefault(holdOperationId, HoldLookup.NOT_FOUND));
        }

        @Override
        public CompletableFuture<Pay> transfer(
                UUID opId, String step, UUID from, UUID to, long minor, String reason) {
            if (settleGate != null && !settleGate.isDone()) {
                return settleGate.thenCompose(v -> transfer(opId, step, from, to, minor, reason));
            }
            transferCalls.incrementAndGet();
            transferReasons.add(reason);
            long bal = balances.getOrDefault(from, 0L);
            if (bal < minor) {
                return CompletableFuture.completedFuture(Pay.bad(true));
            }
            balances.put(from, bal - minor);
            balances.put(to, balances.getOrDefault(to, 0L) + minor);
            return CompletableFuture.completedFuture(Pay.good("tx-" + transferCalls.get()));
        }
    }

    private static Player stubPlayer(UUID uuid, String name) {
        return stubPlayer(uuid, name, false, GameMode.SURVIVAL);
    }

    private static Player stubPlayer(UUID uuid, String name, boolean dead, GameMode gameMode) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "getName" -> name;
                    case "isOnline" -> true;
                    case "isDead" -> dead;
                    case "getGameMode" -> gameMode;
                    case "sendActionBar", "sendMessage", "playSound" -> null;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> uuid.hashCode();
                    case "toString" -> "StubPlayer(" + name + ")";
                    default -> null;
                });
    }

    private static InstallationRecord sampleTable(UUID owner) {
        return new InstallationRecord(
                "bj-table-0001",
                LoungeType.BLACKJACK_TABLE,
                owner,
                "world",
                10,
                64,
                20,
                Facing.NORTH,
                FeltTheme.GREEN,
                true,
                1_000L,
                1_000L);
    }

    @Test
    void parsesTypeItemsConfigAndFootprint() {
        assertEquals(LoungeType.BLACKJACK_TABLE, LoungeType.parse("blackjack"));
        assertEquals(LoungeType.BLACKJACK_TABLE, LoungeType.parse("BLACKJACK_TABLE"));
        assertEquals(LoungeType.BLACKJACK_TABLE, LoungeType.parse("bj"));

        assertEquals("blackjack_table", LoungeItems.itemToken(LoungeType.BLACKJACK_TABLE));
        assertEquals("blackjack_table_item", LoungeItems.itemModelId(LoungeType.BLACKJACK_TABLE));
        assertEquals(LoungeType.BLACKJACK_TABLE, LoungeItems.parsePlaceToken("blackjack").orElseThrow());
        assertEquals(LoungeType.BLACKJACK_TABLE, LoungeItems.parsePlaceToken("bj").orElseThrow());

        LoungeConfig defaults = LoungeConfig.defaults();
        assertEquals(20_000L * 100L, defaults.priceMinor(LoungeType.BLACKJACK_TABLE));
        assertEquals(2, defaults.placementLimit(LoungeType.BLACKJACK_TABLE));
        assertEquals(50_000L * 100L, defaults.blackjackMaxRoundWagerMinor());
        assertEquals(500_000L * 100L, defaults.blackjackDailyWagerLimitMinor());
        assertEquals(50_000L, defaults.blackjackPracticeStartingChips());
        assertEquals(LoungeConfig.DEFAULT_BLACKJACK_TREASURY_UUID, defaults.blackjackTreasuryUuid());
        assertEquals(15, defaults.blackjackCountdownSeconds());

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("prices.blackjack-table-coins", 25_000L);
        yaml.set("placement-limits.blackjack-table", 3);
        yaml.set("blackjack.max-round-wager-coins", 30_000L);
        yaml.set("blackjack.daily-wager-limit-coins", 250_000L);
        yaml.set("blackjack.practice-starting-chips", 40_000L);
        yaml.set("blackjack.countdown-seconds", 12);
        LoungeConfig parsed = LoungeConfig.from(yaml);
        assertEquals(25_000L * 100L, parsed.blackjackTablePriceMinor());
        assertEquals(3, parsed.blackjackTableLimit());
        assertEquals(30_000L * 100L, parsed.blackjackMaxRoundWagerMinor());
        assertEquals(250_000L * 100L, parsed.blackjackDailyWagerLimitMinor());
        assertEquals(40_000L, parsed.blackjackPracticeStartingChips());
        assertEquals(12, parsed.blackjackCountdownSeconds());

        assertEquals(18, LoungeInstallationManager.indexedBlockPositions(
                LoungeType.BLACKJACK_TABLE, new BlockPos(0, 64, 0), Facing.NORTH).size());

        assertEquals("bj_chip_100", BlackjackTableVisuals.chipModelForAmount(100L));
        assertEquals("bj_chip_500", BlackjackTableVisuals.chipModelForAmount(500L));
        assertEquals("bj_chip_1000", BlackjackTableVisuals.chipModelForAmount(1_000L));
        assertEquals("bj_chip_5000", BlackjackTableVisuals.chipModelForAmount(5_000L));
        assertEquals("bj_chip_10000", BlackjackTableVisuals.chipModelForAmount(10_000L));
    }

    @Test
    void migratesLegacyV1DatabaseAndTracksBlackjackStatsAndDailyWager(@TempDir Path tempDir) throws Exception {
        Path legacyDb = tempDir.resolve("legacy-bj.db");
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + legacyDb);
                Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE lounge_installations(id TEXT PRIMARY KEY, type TEXT NOT NULL, owner_uuid TEXT NOT NULL, world TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, facing TEXT NOT NULL, felt_theme TEXT NOT NULL, lamp_enabled INTEGER NOT NULL, created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL)");
            st.execute("CREATE TABLE lounge_stats(player_uuid TEXT PRIMARY KEY, player_name TEXT NOT NULL, billiards_games INTEGER NOT NULL DEFAULT 0, billiards_wins INTEGER NOT NULL DEFAULT 0, billiards_8ball_wins INTEGER NOT NULL DEFAULT 0, billiards_9ball_wins INTEGER NOT NULL DEFAULT 0, billiards_runouts INTEGER NOT NULL DEFAULT 0, darts_games INTEGER NOT NULL DEFAULT 0, darts_wins INTEGER NOT NULL DEFAULT 0, darts_best_countup INTEGER NOT NULL DEFAULT 0, darts_180_count INTEGER NOT NULL DEFAULT 0, darts_bulls_count INTEGER NOT NULL DEFAULT 0, wager_net_minor INTEGER NOT NULL DEFAULT 0, updated_at_ms INTEGER NOT NULL)");
            st.execute("CREATE TABLE lounge_pending_ops(op_id TEXT PRIMARY KEY, kind TEXT NOT NULL, player_uuid TEXT NOT NULL, opponent_uuid TEXT NOT NULL, amount_minor INTEGER NOT NULL, hold_op_id TEXT NOT NULL, payload TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0, next_retry_ms INTEGER NOT NULL, created_at_ms INTEGER NOT NULL)");
            st.execute("INSERT INTO lounge_stats(player_uuid, player_name, billiards_games, billiards_wins, updated_at_ms) VALUES ('" + alice + "', 'Alice', 3, 1, 1000)");
            st.execute("PRAGMA user_version = 1");
        }

        try (LoungeDatabase db = new LoungeDatabase(legacyDb, 0)) {
            assertTrue(db.integrityCheck());
            StatsRecord before = db.getStats(alice).orElseThrow();
            assertEquals(0, before.blackjackHands());
            assertEquals(0, before.blackjackWins());
            assertEquals(0, before.blackjackNaturals());
            assertEquals(0L, before.blackjackNetMinor());

            db.recordBlackjackRound(alice, "Alice", 2, 1, 1, 150_000L, 2_000L);
            db.recordBlackjackRound(bob, "Bob", 1, 1, 0, 100_000L, 3_000L);

            StatsRecord aliceAfter = db.getStats(alice).orElseThrow();
            assertEquals(2, aliceAfter.blackjackHands());
            assertEquals(1, aliceAfter.blackjackWins());
            assertEquals(1, aliceAfter.blackjackNaturals());
            assertEquals(150_000L, aliceAfter.blackjackNetMinor());

            List<StatsRecord> top = db.topByBlackjackWins(5);
            assertEquals(2, top.size());
            assertEquals("Bob", top.get(0).playerName());
            assertEquals("Alice", top.get(1).playerName());

            assertEquals(0L, db.getBlackjackDailyWagerMinor(alice, "2026-12-09"));
            db.addBlackjackDailyWagerMinor(alice, "2026-12-09", 100_000L, 4_000L);
            db.addBlackjackDailyWagerMinor(alice, "2026-12-09", 50_000L, 4_500L);
            assertEquals(150_000L, db.getBlackjackDailyWagerMinor(alice, "2026-12-09"));
            db.addBlackjackDailyWagerMinor(alice, "2026-12-09", -500_000L, 5_000L);
            assertEquals(0L, db.getBlackjackDailyWagerMinor(alice, "2026-12-09"));
        }
    }

    @Test
    void practiceWorldInteractFlowCompletesRoundAndAutoResets(@TempDir Path tempDir) throws Exception {
        UUID aliceId = UUID.randomUUID();
        Player alice = stubPlayer(aliceId, "Alice");
        InstallationRecord table = sampleTable(aliceId);
        InMemoryLedger ledger = new InMemoryLedger();

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bj-flow.db"), 0)) {
            BlackjackManager mgr = new BlackjackManager(null, LoungeConfig.defaults(), db, ledger, new Random(42L));

            // Cross-game exclusion check
            mgr.setExternalMatchCheck(id -> id.equals(aliceId));
            ActionResult blocked = mgr.betOnSeat(alice, table, 2, 100L);
            assertFalse(blocked.ok());
            assertEquals("OTHER_MATCH", blocked.eventKind());
            mgr.setExternalMatchCheck(id -> false);

            // Cycle chip from 100 -> 500 via chip tray right-click
            assertEquals(100L, mgr.selectedChipCoins(aliceId));
            mgr.handleHitZoneAction(alice, table, new HitZone(HitZoneType.CHIP_TRAY, -1, 1.05, -0.58, 1.5), true);
            assertEquals(500L, mgr.selectedChipCoins(aliceId));

            // Seat 2 right-click -> auto-seat in practice mode & bet 500
            mgr.handleHitZoneAction(alice, table, new HitZone(HitZoneType.SEAT, 2, 0.0, 0.62, 1.2), true);
            assertTrue(mgr.isPlayerInMatch(aliceId));
            assertEquals(49_500L, mgr.practiceChips(aliceId));

            // Seat 2 left-click -> undo 500 back to 0 (practice chips refunded)
            mgr.handleHitZoneAction(alice, table, new HitZone(HitZoneType.SEAT, 2, 0.0, 0.62, 1.2), false);
            assertEquals(50_000L, mgr.practiceChips(aliceId));

            // Bet 500 again and start deal via shoe right-click
            mgr.handleHitZoneAction(alice, table, new HitZone(HitZoneType.SEAT, 2, 0.0, 0.62, 1.2), true);
            mgr.handleHitZoneAction(alice, table, new HitZone(HitZoneType.SHOE, -1, -1.05, -0.58, 1.4), true);

            TableRuntime rt = mgr.runtimeForInstall(table.id()).orElseThrow();
            assertEquals(AnimStage.DEALING, rt.stage());
            assertFalse(rt.isHoleCardVisuallyRevealed());

            // Advance dealing animation ticks
            for (int i = 0; i < 30 && rt.stage() == AnimStage.DEALING; i++) {
                mgr.tick();
            }
            if (rt.stage() == AnimStage.INSURANCE) {
                mgr.handleHitZoneAction(alice, table, new HitZone(HitZoneType.SEAT, 2, 0.0, 0.62, 1.2), false);
            }
            if (rt.stage() == AnimStage.PLAYER_TURN) {
                // Stand via seat left-click
                mgr.handleHitZoneAction(alice, table, new HitZone(HitZoneType.SEAT, 2, 0.0, 0.62, 1.2), false);
            }

            // Advance dealer reveal, dealer draw, and result auto-reset
            boolean sawResult = false;
            for (int i = 0; i < 200; i++) {
                if (rt.stage() == AnimStage.RESULT) {
                    sawResult = true;
                }
                mgr.tick();
                if (sawResult && rt.stage() == AnimStage.IDLE) {
                    break;
                }
            }
            assertTrue(sawResult, "Expected round to reach RESULT stage");
            assertEquals(AnimStage.IDLE, rt.stage(), "Expected auto-reset to IDLE after 3.5s");
            assertEquals(0, ledger.sourceRefundCalls.get());

            // Refill practice chips via shoe left-click
            mgr.handleHitZoneAction(alice, table, new HitZone(HitZoneType.SHOE, -1, -1.05, -0.58, 1.4), false);
            assertTrue(mgr.practiceChips(aliceId) >= 50_000L);
        }
    }

    @Test
    void realCoinModeEnforcesTreasurySolvencyZeroSourceAndSafeShutdownRefund(@TempDir Path tempDir) throws Exception {
        UUID aliceId = UUID.randomUUID();
        Player alice = stubPlayer(aliceId, "Alice");
        InstallationRecord table = sampleTable(aliceId);
        InMemoryLedger ledger = new InMemoryLedger();
        UUID treasury = LoungeConfig.DEFAULT_BLACKJACK_TREASURY_UUID;
        ledger.balances.put(aliceId, 100_000L); // 1,000 coins
        ledger.balances.put(treasury, 0L); // Empty treasury first

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bj-real.db"), 0)) {
            BlackjackManager mgr = new BlackjackManager(null, LoungeConfig.defaults(), db, ledger, new Random(7L));

            // Seat in practice first, then toggle to real mode
            assertTrue(mgr.betOnSeat(alice, table, 0, 100L).ok());
            assertTrue(mgr.setPracticeMode(alice, table, false).ok());
            assertTrue(mgr.betOnSeat(alice, table, 0, 500L).ok());

            // Deal fails because treasury balance is 0
            mgr.dealOrReady(alice, table.id());
            TableRuntime rt = mgr.runtimeForInstall(table.id()).orElseThrow();
            assertEquals(AnimStage.IDLE, rt.stage());
            assertEquals(100_000L, ledger.balances.get(aliceId));

            // Fund treasury and deal -> holds locked & daily wager recorded
            ledger.balances.put(treasury, 10_000_000L);
            mgr.dealOrReady(alice, table.id());
            assertEquals(AnimStage.DEALING, rt.stage());
            assertEquals(50_000L, ledger.balances.get(aliceId));
            assertEquals(50_000L, db.getBlackjackDailyWagerMinor(aliceId, BlackjackManager.currentJstDayKey()));

            // Shutdown mid-round -> safely releases hold & reverts daily wager with zero SOURCE issuance
            mgr.shutdown();
            assertEquals(100_000L, ledger.balances.get(aliceId));
            assertEquals(0L, db.getBlackjackDailyWagerMinor(aliceId, BlackjackManager.currentJstDayKey()));
            assertEquals(0, ledger.sourceRefundCalls.get());
        }
    }

    @Test
    void p0_1_multiHoldPartialSettleBlocksTreasuryDrainOnCaptureFailureAndRecoversWithBlackjackReason(
            @TempDir Path tempDir) throws Exception {
        UUID aliceId = UUID.randomUUID();
        Player alice = stubPlayer(aliceId, "Alice");
        InstallationRecord table = sampleTable(aliceId);
        InMemoryLedger ledger = new InMemoryLedger();
        UUID treasury = LoungeConfig.DEFAULT_BLACKJACK_TREASURY_UUID;
        ledger.balances.put(aliceId, 2_000_000L); // 20,000C
        ledger.balances.put(treasury, 10_000_000L); // 100,000C

        // Deal order (1 player): P1(10), D1(A), P2(6), D2(7) -> Dealer shows Ace (not BJ) -> INSURANCE -> PLAYER_TURN
        List<BlackjackCard> shoe = List.of(
                new BlackjackCard(Suit.SPADES, Rank.TEN),
                new BlackjackCard(Suit.HEARTS, Rank.ACE),
                new BlackjackCard(Suit.CLUBS, Rank.SIX),
                new BlackjackCard(Suit.DIAMONDS, Rank.SEVEN));

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bj-p0-1-retry.db"), 0)) {
            BlackjackManager mgr = new BlackjackManager(null, LoungeConfig.defaults(), db, ledger, new Random(1L));
            TableRuntime rt = mgr.registerCustomEngineForTest(table, new BlackjackTableEngine(shoe));

            assertTrue(mgr.betOnSeat(alice, table, 0, 1_000L).ok());
            assertTrue(mgr.setPracticeMode(alice, table, false).ok());
            assertTrue(mgr.betOnSeat(alice, table, 0, 10_000L).ok());
            assertTrue(mgr.dealOrReady(alice, table.id()).ok());
            for (int i = 0; i < 30 && rt.stage() == AnimStage.DEALING; i++) {
                mgr.tick();
            }
            assertEquals(AnimStage.INSURANCE, rt.stage());

            // Take insurance (5,000C -> 2nd hold bj-h-2). Total stake = 15,000C (1,500,000 minor).
            assertTrue(mgr.decideInsurance(alice, table.id(), true).ok());
            assertEquals(AnimStage.PLAYER_TURN, rt.stage());

            // Fail capture of 2nd hold with transient COMMIT_UNKNOWN
            ledger.failCaptureWithUnknown.add("bj-h-2");

            // Surrender: payout = 5,000C (500,000 minor), net = -10,000C (0 < payout < totalStake)
            assertTrue(mgr.surrender(alice, table.id()).ok());
            for (int i = 0; i < 60 && rt.stage() != AnimStage.RESULT; i++) {
                mgr.tick();
            }
            assertEquals(AnimStage.RESULT, rt.stage());

            // P0-1 invariant: NO immediate transfer when any hold failed capture!
            assertEquals(0, ledger.transferCalls.get());
            List<PendingOpRecord> pending = db.listAllPendingOps();
            assertEquals(1, pending.size());
            assertEquals(PendingOpKind.BLACKJACK_PARTIAL_SETTLE, pending.get(0).kind());

            // Recover via WagerEscrowCoordinator after transient failure clears
            ledger.failCaptureWithUnknown.clear();
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            int resolved = escrow.retryPendingOps(System.currentTimeMillis() + 10_000L);
            assertEquals(1, resolved);
            assertTrue(db.listAllPendingOps().isEmpty());
            assertEquals(1, ledger.transferCalls.get());
            assertEquals(BlackjackManager.PARTIAL_TRANSFER_REASON, ledger.transferReasons.get(0));
            // Conservation of coins: Alice lost exactly 10,000C (1,000,000 minor), treasury gained 1,000,000 minor
            assertEquals(1_000_000L, ledger.balances.get(aliceId));
            assertEquals(11_000_000L, ledger.balances.get(treasury));
        }

        // Scenario 2: Terminal missing hold -> safePayout = max(0, captured - netLoss), zero treasury drain
        InMemoryLedger ledger2 = new InMemoryLedger();
        ledger2.balances.put(aliceId, 2_000_000L);
        ledger2.balances.put(treasury, 10_000_000L);
        try (LoungeDatabase db2 = new LoungeDatabase(tempDir.resolve("bj-p0-1-missing.db"), 0)) {
            BlackjackManager mgr2 = new BlackjackManager(null, LoungeConfig.defaults(), db2, ledger2, new Random(1L));
            TableRuntime rt2 = mgr2.registerCustomEngineForTest(table, new BlackjackTableEngine(shoe));

            assertTrue(mgr2.betOnSeat(alice, table, 0, 1_000L).ok());
            assertTrue(mgr2.setPracticeMode(alice, table, false).ok());
            assertTrue(mgr2.betOnSeat(alice, table, 0, 10_000L).ok());
            assertTrue(mgr2.dealOrReady(alice, table.id()).ok());
            for (int i = 0; i < 30 && rt2.stage() == AnimStage.DEALING; i++) {
                mgr2.tick();
            }
            assertTrue(mgr2.decideInsurance(alice, table.id(), true).ok());

            // 10,000C hold (bj-h-1) is missing/expired; only 5,000C insurance hold (bj-h-2) captured.
            // Net loss is 10,000C, captured is 5,000C -> safePayout = max(0, 5000 - 10000) = 0 -> NO transfer!
            ledger2.failCaptureAsMissing.add("bj-h-1");
            assertTrue(mgr2.surrender(alice, table.id()).ok());
            for (int i = 0; i < 60 && rt2.stage() != AnimStage.RESULT; i++) {
                mgr2.tick();
            }
            assertEquals(0, ledger2.transferCalls.get());
            assertTrue(ledger2.balances.get(treasury) >= 10_000_000L);
        }
    }

    @Test
    void p0_2_despawnDuringInFlightDealReleasesHoldsRevertsDailyAndCleansReservations(@TempDir Path tempDir)
            throws Exception {
        UUID aliceId = UUID.randomUUID();
        Player alice = stubPlayer(aliceId, "Alice");
        InstallationRecord table = sampleTable(aliceId);
        InMemoryLedger ledger = new InMemoryLedger();
        UUID treasury = LoungeConfig.DEFAULT_BLACKJACK_TREASURY_UUID;
        ledger.balances.put(aliceId, 1_000_000L);
        ledger.balances.put(treasury, 10_000_000L);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bj-p0-2.db"), 0)) {
            BlackjackManager mgr = new BlackjackManager(null, LoungeConfig.defaults(), db, ledger, new Random(2L));
            assertTrue(mgr.betOnSeat(alice, table, 0, 1_000L).ok());
            assertTrue(mgr.setPracticeMode(alice, table, false).ok());
            assertTrue(mgr.betOnSeat(alice, table, 0, 5_000L).ok());

            // Simulate table removal while deal hold acquisition is in flight
            ledger.onHoldCreated = holdId -> mgr.despawnVisuals(table.id());

            mgr.dealOrReady(alice, table.id());

            // Hold must be released, daily wager reverted, and treasury reservation cleaned up
            assertEquals(1_000_000L, ledger.balances.get(aliceId));
            assertEquals(0L, db.getBlackjackDailyWagerMinor(aliceId, BlackjackManager.currentJstDayKey()));
            assertEquals(0, mgr.reservedTreasuryEntryCount());
            assertTrue(mgr.runtimeForInstall(table.id()).isEmpty());
        }
    }

    @Test
    void p0_3_multipleExtraHoldRollbacksUseUniqueIdempotencyKeysAndPersistRealPlayerUuid(@TempDir Path tempDir)
            throws Exception {
        UUID aliceId = UUID.randomUUID();
        Player alice = stubPlayer(aliceId, "Alice");
        InstallationRecord table = sampleTable(aliceId);
        InMemoryLedger ledger = new InMemoryLedger();
        UUID treasury = LoungeConfig.DEFAULT_BLACKJACK_TREASURY_UUID;
        ledger.balances.put(aliceId, 5_000_000L);
        ledger.balances.put(treasury, 10_000_000L);

        // Deal 8, 8 to Alice vs Dealer 6 so Alice can split/double; we'll simulate rollback on onSuccessMain fail
        List<BlackjackCard> shoe = List.of(
                new BlackjackCard(Suit.SPADES, Rank.EIGHT),
                new BlackjackCard(Suit.HEARTS, Rank.SIX),
                new BlackjackCard(Suit.CLUBS, Rank.EIGHT),
                new BlackjackCard(Suit.DIAMONDS, Rank.TEN),
                new BlackjackCard(Suit.SPADES, Rank.TWO),
                new BlackjackCard(Suit.HEARTS, Rank.THREE));

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bj-p0-3.db"), 0)) {
            BlackjackManager mgr = new BlackjackManager(null, LoungeConfig.defaults(), db, ledger, new Random(3L));
            TableRuntime rt = mgr.registerCustomEngineForTest(table, new BlackjackTableEngine(shoe));

            assertTrue(mgr.betOnSeat(alice, table, 0, 1_000L).ok());
            assertTrue(mgr.setPracticeMode(alice, table, false).ok());
            assertTrue(mgr.betOnSeat(alice, table, 0, 1_000L).ok());
            assertTrue(mgr.dealOrReady(alice, table.id()).ok());
            for (int i = 0; i < 30 && rt.stage() == AnimStage.DEALING; i++) {
                mgr.tick();
            }
            assertEquals(AnimStage.PLAYER_TURN, rt.stage());

            // Force releaseHold to fail so pending ops are persisted, and abort round right after hold is created
            ledger.failAllReleases = true;
            // First rollback via despawn on extra hold creation
            ledger.onHoldCreated = holdId -> {
                if ("bj-h-2".equals(holdId)) {
                    // Trigger rollback path inside acquireExtraHoldAndApply
                    mgr.despawnVisuals(table.id());
                }
            };
            mgr.doubleDown(alice, table.id());

            List<PendingOpRecord> ops = db.listAllPendingOps();
            assertEquals(2, ops.size(), "Both initial hold and extra hold rollbacks must have unique opIds");
            Set<String> uniqueOpIds = new HashSet<>();
            for (PendingOpRecord op : ops) {
                assertEquals(PendingOpKind.RELEASE_HOLD, op.kind());
                assertEquals(aliceId, op.playerUuid(), "Persisted pending op must record real player UUID");
                assertTrue(uniqueOpIds.add(op.opId()), "Each rollback must use a unique idempotency key");
            }
            assertEquals(2, new HashSet<>(ledger.releaseKeys).size());
        }
    }

    @Test
    void p1_1_p1_2_p2_2_p2_3_p2_4_validationGuardsAndDisconnectedTurnHandling(@TempDir Path tempDir)
            throws Exception {
        UUID aliceId = UUID.randomUUID();
        Player alice = stubPlayer(aliceId, "Alice");
        Player deadAlice = stubPlayer(aliceId, "Alice", true, GameMode.SURVIVAL);
        Player specAlice = stubPlayer(aliceId, "Alice", false, GameMode.SPECTATOR);
        InstallationRecord table = sampleTable(aliceId);
        InMemoryLedger ledger = new InMemoryLedger();
        UUID treasury = LoungeConfig.DEFAULT_BLACKJACK_TREASURY_UUID;
        ledger.balances.put(aliceId, 2_000_000L);
        ledger.balances.put(treasury, 10_000_000L);

        // Dealer shows Ace, hole 7 (not BJ) -> INSURANCE -> PLAYER_TURN
        List<BlackjackCard> shoe = List.of(
                new BlackjackCard(Suit.SPADES, Rank.NINE),
                new BlackjackCard(Suit.HEARTS, Rank.ACE),
                new BlackjackCard(Suit.CLUBS, Rank.EIGHT),
                new BlackjackCard(Suit.DIAMONDS, Rank.SEVEN));

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bj-guards.db"), 0)) {
            BlackjackManager mgr = new BlackjackManager(null, LoungeConfig.defaults(), db, ledger, new Random(5L));
            TableRuntime rt = mgr.registerCustomEngineForTest(table, new BlackjackTableEngine(shoe));

            // P2-3: Dead / spectator players blocked
            assertFalse(mgr.handleWorldInteract(deadAlice, table, true));
            assertFalse(mgr.handleWorldInteract(specAlice, table, true));
            assertEquals("PLAYER_INELIGIBLE", mgr.betOnSeat(deadAlice, table, 0, 100L).eventKind());
            assertEquals("PLAYER_INELIGIBLE", mgr.betOnSeat(specAlice, table, 0, 100L).eventKind());

            // P1-1 & P2-4: Odd/sub-min bets and overflow rejected safely
            assertEquals("INVALID_BET", mgr.betOnSeat(alice, table, 0, 1L).eventKind());
            assertEquals("INVALID_BET", mgr.betOnSeat(alice, table, 0, 101L).eventKind());
            assertTrue(mgr.betOnSeat(alice, table, 0, 100L).ok());
            assertTrue(mgr.setPracticeMode(alice, table, false).ok());
            assertTrue(mgr.betOnSeat(alice, table, 0, 1_000L).ok());
            assertEquals("INVALID_BET", mgr.betOnSeat(alice, table, 0, Long.MAX_VALUE).eventKind());
            long hugeMultipleOf100 = (Long.MAX_VALUE / 100L) * 100L;
            assertEquals("MAX_WAGER_EXCEEDED", mgr.betOnSeat(alice, table, 0, hugeMultipleOf100).eventKind());

            // Deal to INSURANCE phase
            assertTrue(mgr.dealOrReady(alice, table.id()).ok());
            for (int i = 0; i < 30 && rt.stage() == AnimStage.DEALING; i++) {
                mgr.tick();
            }
            assertEquals(AnimStage.INSURANCE, rt.stage());

            // P1-2: During extraHoldInFlight, hit/stand/surrender are rejected and quit defers auto-stand
            ledger.onHoldCreated = holdId -> {
                if ("bj-h-2".equals(holdId)) {
                    // Simulate player quitting mid extra-hold acquisition (extraHoldInFlight == true)
                    mgr.handlePlayerQuit(aliceId);
                    // Must still be in INSURANCE until extra hold finishes on main
                    assertEquals(AnimStage.INSURANCE, rt.stage());
                }
            };
            assertTrue(mgr.decideInsurance(alice, table.id(), true).ok());

            // P1-2 & P2-2: Once insurance resolves to PLAYER_TURN, pending-leave player is immediately auto-stood
            assertEquals(AnimStage.DEALER_REVEAL, rt.stage());

            // Also verify direct hit/stand/surrender HOLD_IN_FLIGHT guard during PLAYER_TURN extra hold
            UUID bobId = UUID.randomUUID();
            Player bob = stubPlayer(bobId, "Bob");
            InstallationRecord table2 = new InstallationRecord(
                    "bj-table-0002", LoungeType.BLACKJACK_TABLE, bobId, "world", 30, 64, 20,
                    Facing.NORTH, FeltTheme.GREEN, true, 1_000L, 1_000L);
            ledger.balances.put(bobId, 2_000_000L);
            ledger.onHoldCreated = null;
            List<BlackjackCard> shoe2 = List.of(
                    new BlackjackCard(Suit.SPADES, Rank.FIVE),
                    new BlackjackCard(Suit.HEARTS, Rank.SIX),
                    new BlackjackCard(Suit.CLUBS, Rank.SIX),
                    new BlackjackCard(Suit.DIAMONDS, Rank.TEN),
                    new BlackjackCard(Suit.SPADES, Rank.TEN));
            TableRuntime rt2 = mgr.registerCustomEngineForTest(table2, new BlackjackTableEngine(shoe2));
            assertTrue(mgr.betOnSeat(bob, table2, 0, 100L).ok());
            assertTrue(mgr.setPracticeMode(bob, table2, false).ok());
            assertTrue(mgr.betOnSeat(bob, table2, 0, 1_000L).ok());
            assertTrue(mgr.dealOrReady(bob, table2.id()).ok());
            for (int i = 0; i < 30 && rt2.stage() == AnimStage.DEALING; i++) {
                mgr.tick();
            }
            assertEquals(AnimStage.PLAYER_TURN, rt2.stage());
            ledger.onHoldCreated = holdId -> {
                assertEquals("HOLD_IN_FLIGHT", mgr.hit(bob, table2.id()).eventKind());
                assertEquals("HOLD_IN_FLIGHT", mgr.stand(bob, table2.id()).eventKind());
                assertEquals("HOLD_IN_FLIGHT", mgr.surrender(bob, table2.id()).eventKind());
            };
            assertTrue(mgr.doubleDown(bob, table2.id()).ok());
        }
    }

    private static Player stubPlayerAt(UUID uuid, String name, Location location) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "getName" -> name;
                    case "isOnline" -> true;
                    case "isDead" -> false;
                    case "getGameMode" -> GameMode.SURVIVAL;
                    case "getLocation", "getEyeLocation" -> location;
                    case "getWorld" -> location == null ? null : location.getWorld();
                    case "sendActionBar", "sendMessage", "playSound" -> null;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> uuid.hashCode();
                    case "toString" -> "StubPlayerAt(" + name + ")";
                    default -> null;
                });
    }

    private static org.bukkit.World stubWorld(String name) {
        return (org.bukkit.World) Proxy.newProxyInstance(
                org.bukkit.World.class.getClassLoader(),
                new Class<?>[] {org.bukkit.World.class},
                (w, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "equals" -> args != null && args.length == 1 && w == args[0];
                    case "hashCode" -> name.hashCode();
                    case "toString" -> "StubWorld[" + name + "]";
                    default -> null;
                });
    }

    @Test
    void idleAutoUnseatAfter120SecondsAndForceUnseatGuards(@TempDir Path tempDir) throws Exception {
        UUID aliceId = UUID.randomUUID();
        Player alice = stubPlayer(aliceId, "Alice");
        InstallationRecord table = sampleTable(aliceId);
        InMemoryLedger ledger = new InMemoryLedger();

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bj-idle.db"), 0)) {
            BlackjackManager mgr = new BlackjackManager(null, LoungeConfig.defaults(), db, ledger, new Random(7L));
            assertTrue(mgr.betOnSeat(alice, table, 0, 100L).ok());
            assertTrue(mgr.isPlayerInMatch(aliceId));
            // Staged bet blocks administrative unseat.
            assertFalse(mgr.forceUnseatNonLockedPlayers(table.id()));
            assertTrue(mgr.isPlayerInMatch(aliceId));

            assertTrue(mgr.undoOrRebet(alice, table).ok());
            mgr.tick(0L);
            assertTrue(mgr.isPlayerInMatch(aliceId));
            mgr.tick(119_999L);
            assertTrue(mgr.isPlayerInMatch(aliceId));
            mgr.tick(120_000L);
            assertFalse(mgr.isPlayerInMatch(aliceId));

            // Re-seat, unbet, then administrative unseat succeeds.
            assertTrue(mgr.betOnSeat(alice, table, 0, 100L).ok());
            assertTrue(mgr.undoOrRebet(alice, table).ok());
            assertTrue(mgr.forceUnseatNonLockedPlayers(table.id()));
            assertFalse(mgr.isPlayerInMatch(aliceId));

            // Locked round blocks administrative unseat.
            assertTrue(mgr.betOnSeat(alice, table, 0, 100L).ok());
            assertTrue(mgr.dealOrReady(alice, table.id()).ok());
            assertFalse(mgr.forceUnseatNonLockedPlayers(table.id()));
        }
    }

    @Test
    void entryDistanceGateUsesTableRange(@TempDir Path tempDir) throws Exception {
        UUID aliceId = UUID.randomUUID();
        InstallationRecord table = sampleTable(aliceId);
        Player farAlice = stubPlayerAt(aliceId, "Alice",
                new Location(stubWorld("world"), 200.0, 64.0, 200.0));
        UUID nearBobId = UUID.randomUUID();
        Player nearBob = stubPlayerAt(nearBobId, "Bob",
                new Location(stubWorld("world"), 10.5, 64.0, 20.5));
        InMemoryLedger ledger = new InMemoryLedger();

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bj-range.db"), 0)) {
            BlackjackManager mgr = new BlackjackManager(null, LoungeConfig.defaults(), db, ledger, new Random(3L));
            assertEquals("TABLE_RANGE", mgr.betOnSeat(farAlice, table, 0, 100L).eventKind());
            assertTrue(mgr.betOnSeat(nearBob, table, 0, 100L).ok());

            assertTrue(BlackjackManager.canEnterTable(LoungeConfig.defaults(), "world", "world", 12.0));
            assertFalse(BlackjackManager.canEnterTable(LoungeConfig.defaults(), "world", "world", 12.01));
            assertFalse(BlackjackManager.canEnterTable(LoungeConfig.defaults(), "fugu_raid_x", "fugu_raid_x", 1.0));
            assertFalse(BlackjackManager.canEnterTable(LoungeConfig.defaults(), "world", "other", 1.0));
            assertTrue(BlackjackManager.shouldAutoUnseat(false, 0L, false, 0L, 120_000L, true, Double.NaN));
            assertFalse(BlackjackManager.shouldAutoUnseat(false, 0L, false, 0L, 119_999L, true, Double.NaN));
            assertFalse(BlackjackManager.shouldAutoUnseat(true, 0L, false, 0L, 999_999L, true, Double.NaN));
            assertTrue(BlackjackManager.shouldAutoUnseat(false, 0L, false, -1L, 5_000L, false, Double.NaN));
        }
    }

    @Test
    void quitReleasesPracticeAndChipSelectionCaches(@TempDir Path tempDir) throws Exception {
        UUID aliceId = UUID.randomUUID();
        Player alice = stubPlayer(aliceId, "Alice");
        InMemoryLedger ledger = new InMemoryLedger();

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bj-quit.db"), 0)) {
            BlackjackManager mgr = new BlackjackManager(null, LoungeConfig.defaults(), db, ledger, new Random(5L));
            assertEquals(100L, mgr.selectedChipCoins(aliceId));
            mgr.cycleChipDenomination(alice);
            mgr.cycleChipDenomination(alice);
            assertEquals(1_000L, mgr.selectedChipCoins(aliceId));
            mgr.handlePlayerQuit(aliceId);
            assertEquals(100L, mgr.selectedChipCoins(aliceId));
        }
    }

    @Test
    void participationRegistryTracksSeatAndForceUnseat(@TempDir Path tempDir) throws Exception {
        UUID aliceId = UUID.randomUUID();
        Player alice = stubPlayer(aliceId, "Alice");
        InstallationRecord table = sampleTable(aliceId);
        InMemoryLedger ledger = new InMemoryLedger();

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bj-registry.db"), 0)) {
            BlackjackManager mgr = new BlackjackManager(null, LoungeConfig.defaults(), db, ledger, new Random(11L));
            dev.fugu.lounge.LoungeParticipationRegistry registry =
                    new dev.fugu.lounge.LoungeParticipationRegistry();
            mgr.setParticipationRegistry(registry);

            assertTrue(mgr.betOnSeat(alice, table, 0, 100L).ok());
            var reservation = registry.reservationOf(aliceId).orElseThrow();
            assertEquals(dev.fugu.lounge.LoungeParticipationRegistry.GameKind.BLACKJACK, reservation.gameKind());
            assertEquals(dev.fugu.lounge.LoungeParticipationRegistry.State.LOBBY_SEATED, reservation.state());
            assertEquals(table.id(), reservation.installId());

            assertTrue(mgr.undoOrRebet(alice, table).ok());
            assertTrue(mgr.forceUnseatNonLockedPlayers(table.id()));
            assertTrue(registry.reservationOf(aliceId).isEmpty());
        }
    }

    @Test
    void shutdownSettlesDecidedDealerDrawingRoundWithoutBlanketRefund(@TempDir Path tempDir) throws Exception {
        UUID bobId = UUID.randomUUID();
        Player bob = stubPlayer(bobId, "Bob");
        InstallationRecord table2 = new InstallationRecord(
                "bj-table-shutdown", LoungeType.BLACKJACK_TABLE, bobId, "world", 30, 64, 20,
                Facing.NORTH, FeltTheme.GREEN, true, 1_000L, 1_000L);
        InMemoryLedger ledger = new InMemoryLedger();
        ledger.balances.put(bobId, 2_000_000L);
        ledger.balances.put(LoungeConfig.DEFAULT_BLACKJACK_TREASURY_UUID, 100_000_000L);
        List<BlackjackCard> shoe = List.of(
                new BlackjackCard(Suit.HEARTS, Rank.SIX),
                new BlackjackCard(Suit.CLUBS, Rank.SIX),
                new BlackjackCard(Suit.DIAMONDS, Rank.TEN),
                new BlackjackCard(Suit.SPADES, Rank.TEN),
                new BlackjackCard(Suit.HEARTS, Rank.TEN),
                new BlackjackCard(Suit.CLUBS, Rank.TEN));

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bj-shutdown.db"), 0)) {
            BlackjackManager mgr = new BlackjackManager(null, LoungeConfig.defaults(), db, ledger, new Random(31L));
            TableRuntime rt = mgr.registerCustomEngineForTest(table2, new BlackjackTableEngine(shoe));
            assertTrue(mgr.betOnSeat(bob, table2, 0, 100L).ok());
            assertTrue(mgr.setPracticeMode(bob, table2, false).ok());
            assertTrue(mgr.betOnSeat(bob, table2, 0, 1_000L).ok());
            assertTrue(mgr.dealOrReady(bob, table2.id()).ok());
            for (int i = 0; i < 30 && rt.stage() == AnimStage.DEALING; i++) {
                mgr.tick();
            }
            assertEquals(AnimStage.PLAYER_TURN, rt.stage());
            assertTrue(mgr.stand(bob, table2.id()).ok());
            for (int i = 0; i < 200 && rt.stage() == AnimStage.DEALER_REVEAL; i++) {
                mgr.tick();
            }
            assertEquals(AnimStage.DEALER_DRAWING, rt.stage());

            ledger.releaseKeys.clear();
            int capturesBefore = ledger.captureCalls.get();
            int transfersBefore = ledger.transferCalls.get();
            mgr.shutdown();
            assertTrue(ledger.releaseKeys.stream().noneMatch(key -> key.contains("bj-shut")),
                    "decided round must not be blanket-refunded: " + ledger.releaseKeys);
            assertTrue(ledger.captureCalls.get() > capturesBefore
                    || ledger.transferCalls.get() > transfersBefore
                    || ledger.releaseKeys.stream().anyMatch(key -> key.contains("bj-rel")),
                    "decided round settlement should have run");
        }
    }

    @SuppressWarnings("unchecked")
    private static java.util.Map<UUID, Long> practiceChipsMap(BlackjackManager mgr) throws Exception {
        var field = BlackjackManager.class.getDeclaredField("practiceChipsByPlayer");
        field.setAccessible(true);
        return (java.util.Map<UUID, Long>) field.get(mgr);
    }

    @Test
    void quitWithPracticeBetDoesNotReRegisterCaches(@TempDir Path tempDir) throws Exception {
        UUID aliceId = UUID.randomUUID();
        Player alice = stubPlayer(aliceId, "Alice");
        InstallationRecord table = sampleTable(aliceId);
        InMemoryLedger ledger = new InMemoryLedger();

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bj-quit-practice.db"), 0)) {
            BlackjackManager mgr = new BlackjackManager(null, LoungeConfig.defaults(), db, ledger, new Random(13L));
            assertTrue(mgr.betOnSeat(alice, table, 0, 500L).ok());
            assertEquals(49_500L, mgr.practiceChips(aliceId));

            mgr.handlePlayerQuit(aliceId);
            assertFalse(practiceChipsMap(mgr).containsKey(aliceId));
            assertEquals(100L, mgr.selectedChipCoins(aliceId));
        }
    }

    @Test
    void quitWhileNotSeatedAtBlackjackPreservesOtherGameReservation(@TempDir Path tempDir) throws Exception {
        UUID aliceId = UUID.randomUUID();
        InMemoryLedger ledger = new InMemoryLedger();

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bj-quit-other.db"), 0)) {
            BlackjackManager mgr = new BlackjackManager(null, LoungeConfig.defaults(), db, ledger, new Random(17L));
            dev.fugu.lounge.LoungeParticipationRegistry registry =
                    new dev.fugu.lounge.LoungeParticipationRegistry();
            mgr.setParticipationRegistry(registry);
            registry.tryReserve(aliceId, dev.fugu.lounge.LoungeParticipationRegistry.GameKind.ROULETTE,
                    "other-table", UUID.randomUUID(),
                    dev.fugu.lounge.LoungeParticipationRegistry.State.ACTIVE_MATCH, 1000L);

            mgr.handlePlayerQuit(aliceId);
            var reservation = registry.reservationOf(aliceId).orElseThrow();
            assertEquals(dev.fugu.lounge.LoungeParticipationRegistry.GameKind.ROULETTE, reservation.gameKind());
            assertEquals("other-table", reservation.installId());
        }
    }

    @Test
    void gatedRealSettlementKeepsPendingUntilCompletionThenRestoresLobby(@TempDir Path tempDir) throws Exception {
        UUID bobId = UUID.randomUUID();
        Player bob = stubPlayer(bobId, "Bob");
        InstallationRecord table2 = new InstallationRecord(
                "bj-table-gated", LoungeType.BLACKJACK_TABLE, bobId, "world", 30, 64, 20,
                Facing.NORTH, FeltTheme.GREEN, true, 1_000L, 1_000L);
        InMemoryLedger ledger = new InMemoryLedger();
        ledger.balances.put(bobId, 2_000_000L);
        ledger.balances.put(LoungeConfig.DEFAULT_BLACKJACK_TREASURY_UUID, 100_000_000L);
        List<BlackjackCard> shoe = List.of(
                new BlackjackCard(Suit.HEARTS, Rank.SIX),
                new BlackjackCard(Suit.CLUBS, Rank.SIX),
                new BlackjackCard(Suit.DIAMONDS, Rank.TEN),
                new BlackjackCard(Suit.SPADES, Rank.TEN),
                new BlackjackCard(Suit.HEARTS, Rank.TEN),
                new BlackjackCard(Suit.CLUBS, Rank.TEN));

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bj-gated.db"), 0)) {
            db.completeStartupRecovery();
            BlackjackManager mgr = new BlackjackManager(null, LoungeConfig.defaults(), db, ledger, new Random(41L));
            dev.fugu.lounge.LoungeParticipationRegistry registry =
                    new dev.fugu.lounge.LoungeParticipationRegistry();
            mgr.setParticipationRegistry(registry);
            TableRuntime rt = mgr.registerCustomEngineForTest(table2, new BlackjackTableEngine(shoe));

            assertTrue(mgr.betOnSeat(bob, table2, 0, 100L).ok());
            assertTrue(mgr.setPracticeMode(bob, table2, false).ok());
            assertTrue(mgr.betOnSeat(bob, table2, 0, 1_000L).ok());
            assertTrue(mgr.dealOrReady(bob, table2.id()).ok());
            for (int i = 0; i < 30 && rt.stage() == AnimStage.DEALING; i++) {
                mgr.tick();
            }
            assertEquals(AnimStage.PLAYER_TURN, rt.stage());

            ledger.settleGate = new CompletableFuture<>();
            assertTrue(mgr.stand(bob, table2.id()).ok());
            for (int i = 0; i < 300 && rt.stage() != AnimStage.RESULT; i++) {
                mgr.tick();
            }
            assertEquals(AnimStage.RESULT, rt.stage());
            var during = registry.reservationOf(bobId).orElseThrow();
            assertEquals(dev.fugu.lounge.LoungeParticipationRegistry.State.SETTLEMENT_PENDING, during.state());
            assertTrue(mgr.isPlayerSettling(bobId));
            assertEquals("SETTLING", mgr.betOnSeat(bob, table2, 0, 100L).eventKind());

            ledger.settleGate.complete(null);
            var after = registry.reservationOf(bobId).orElseThrow();
            assertEquals(dev.fugu.lounge.LoungeParticipationRegistry.State.LOBBY_SEATED, after.state());
            assertFalse(mgr.isPlayerSettling(bobId));
        }
    }

    @Test
    void engineBetFailureRollsBackFreshReservation(@TempDir Path tempDir) throws Exception {
        UUID aliceId = UUID.randomUUID();
        Player alice = stubPlayer(aliceId, "Alice");
        InstallationRecord table = sampleTable(aliceId);
        InMemoryLedger ledger = new InMemoryLedger();
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("blackjack.max-round-wager-coins", 100L);
        LoungeConfig cfg = LoungeConfig.from(yaml);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bj-rollback.db"), 0)) {
            BlackjackManager mgr = new BlackjackManager(null, cfg, db, ledger, new Random(19L));
            dev.fugu.lounge.LoungeParticipationRegistry registry =
                    new dev.fugu.lounge.LoungeParticipationRegistry();
            mgr.setParticipationRegistry(registry);

            var failed = mgr.betOnSeat(alice, table, 0, 500L);
            assertFalse(failed.ok());
            assertTrue(registry.reservationOf(aliceId).isEmpty(),
                    "fresh reservation must roll back on engine failure, got " + failed.eventKind());

            assertTrue(mgr.betOnSeat(alice, table, 0, 100L).ok());
            assertTrue(registry.reservationOf(aliceId).isPresent());
        }
    }
}
