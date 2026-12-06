package dev.fugu.lounge.roulette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.lounge.LoungeInstallationManager;
import dev.fugu.lounge.LoungeItems;
import dev.fugu.lounge.LoungeMenuGui;
import dev.fugu.lounge.LoungeTexts;
import dev.fugu.lounge.companion.LoungeCompanionBridge;
import dev.fugu.lounge.companion.LoungeWireSnapshot.StatRow;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpKind;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpRecord;
import dev.fugu.lounge.db.LoungeDatabase.StatsRecord;
import dev.fugu.lounge.economy.LoungeEconomy.HoldLookup;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RouletteDatabaseAndConfigTest {

    @Test
    void migratesLegacyV1DatabaseAndTracksRouletteStatsAndDailyWagers(@TempDir Path tempDir) throws Exception {
        Path legacyDb = tempDir.resolve("legacy-roulette.db");
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + legacyDb);
                Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE lounge_installations(id TEXT PRIMARY KEY, type TEXT NOT NULL, owner_uuid TEXT NOT NULL, world TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, facing TEXT NOT NULL, felt_theme TEXT NOT NULL, lamp_enabled INTEGER NOT NULL, created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL)");
            st.execute("CREATE TABLE lounge_stats(player_uuid TEXT PRIMARY KEY, player_name TEXT NOT NULL, billiards_games INTEGER NOT NULL DEFAULT 0, billiards_wins INTEGER NOT NULL DEFAULT 0, billiards_8ball_wins INTEGER NOT NULL DEFAULT 0, billiards_9ball_wins INTEGER NOT NULL DEFAULT 0, billiards_runouts INTEGER NOT NULL DEFAULT 0, darts_games INTEGER NOT NULL DEFAULT 0, darts_wins INTEGER NOT NULL DEFAULT 0, darts_best_countup INTEGER NOT NULL DEFAULT 0, darts_180_count INTEGER NOT NULL DEFAULT 0, darts_bulls_count INTEGER NOT NULL DEFAULT 0, wager_net_minor INTEGER NOT NULL DEFAULT 0, updated_at_ms INTEGER NOT NULL)");
            st.execute("CREATE TABLE lounge_pending_ops(op_id TEXT PRIMARY KEY, kind TEXT NOT NULL, player_uuid TEXT NOT NULL, opponent_uuid TEXT NOT NULL, amount_minor INTEGER NOT NULL, hold_op_id TEXT NOT NULL, payload TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0, next_retry_ms INTEGER NOT NULL, created_at_ms INTEGER NOT NULL)");
            st.execute("INSERT INTO lounge_stats(player_uuid, player_name, billiards_games, billiards_wins, updated_at_ms) VALUES ('" + alice + "', 'Alice', 4, 2, 1000)");
            st.execute("PRAGMA user_version = 1");
        }

        try (LoungeDatabase db = new LoungeDatabase(legacyDb, 0)) {
            assertTrue(db.integrityCheck());
            StatsRecord before = db.getStats(alice).orElseThrow();
            assertEquals(2, before.billiardsWins());
            assertEquals(0, before.rouletteSpins());
            assertEquals(0, before.rouletteWins());
            assertEquals(0L, before.rouletteBestPayoutMinor());
            assertEquals(0L, before.rouletteNetMinor());

            db.recordRouletteSpin(alice, "Alice", true, 360_000L, 350_000L, 2_000L);
            db.recordRouletteSpin(alice, "Alice", false, 0L, -50_000L, 3_000L);
            db.recordRouletteSpin(bob, "Bob", true, 200_000L, 100_000L, 3_500L);

            StatsRecord aliceAfter = db.getStats(alice).orElseThrow();
            assertEquals(2, aliceAfter.billiardsWins());
            assertEquals(2, aliceAfter.rouletteSpins());
            assertEquals(1, aliceAfter.rouletteWins());
            assertEquals(360_000L, aliceAfter.rouletteBestPayoutMinor());
            assertEquals(300_000L, aliceAfter.rouletteNetMinor());
            assertEquals(300_000L, aliceAfter.wagerNetMinor());

            List<StatsRecord> top = db.topByRouletteWins(5);
            assertEquals(2, top.size());
            assertEquals("Bob", top.get(0).playerName()); // 1 win / 1 spin beats 1 win / 2 spins
            assertEquals("Alice", top.get(1).playerName());

            // Daily wager tracking & clamped refund
            assertEquals(0L, db.getRouletteDailyWagerMinor(alice, "2026-12-06"));
            db.addRouletteDailyWagerMinor(alice, "2026-12-06", 150_000L, 4_000L);
            db.addRouletteDailyWagerMinor(alice, "2026-12-06", 50_000L, 4_500L);
            assertEquals(200_000L, db.getRouletteDailyWagerMinor(alice, "2026-12-06"));
            db.addRouletteDailyWagerMinor(alice, "2026-12-06", -500_000L, 5_000L);
            assertEquals(0L, db.getRouletteDailyWagerMinor(alice, "2026-12-06"));
        }
    }

    @Test
    void retriesTreasuryPayoutAndPartialSettlePendingOpsSafely(@TempDir Path tempDir) throws Exception {
        UUID treasury = LoungeConfig.DEFAULT_ROULETTE_TREASURY_UUID;
        UUID player = UUID.randomUUID();
        Map<UUID, Long> balances = new HashMap<>();
        balances.put(treasury, 1_000_000L);
        balances.put(player, 100_000L);
        Map<String, HoldLookup> holdStates = new HashMap<>();
        holdStates.put("hold-held", HoldLookup.HELD);
        holdStates.put("hold-committed", HoldLookup.COMMITTED);
        holdStates.put("hold-released", HoldLookup.RELEASED);
        AtomicInteger transferCalls = new AtomicInteger();
        AtomicInteger captureCalls = new AtomicInteger();

        Ledger fakeLedger = new Ledger() {
            @Override
            public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
                return CompletableFuture.completedFuture(balances.getOrDefault(playerId, 0L));
            }

            @Override
            public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID p, long minor) {
                return CompletableFuture.completedFuture(Pay.good());
            }

            @Override
            public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID p, long minor) {
                return CompletableFuture.completedFuture(Pay.good());
            }

            @Override
            public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
                return CompletableFuture.completedFuture(Pay.good("h"));
            }

            @Override
            public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
                captureCalls.incrementAndGet();
                holdStates.put(holdOperationId, HoldLookup.COMMITTED);
                return CompletableFuture.completedFuture(Pay.good(holdOperationId));
            }

            @Override
            public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
                return CompletableFuture.completedFuture(Pay.good(holdOperationId));
            }

            @Override
            public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
                return CompletableFuture.completedFuture(holdStates.getOrDefault(holdOperationId, HoldLookup.NOT_FOUND));
            }

            @Override
            public CompletableFuture<Pay> transfer(UUID opId, String step, UUID from, UUID to, long minor, String reason) {
                transferCalls.incrementAndGet();
                long bal = balances.getOrDefault(from, 0L);
                if (bal < minor) {
                    return CompletableFuture.completedFuture(Pay.bad(FuguErrorCode.VALIDATION_FAILED));
                }
                balances.put(from, bal - minor);
                balances.put(to, balances.getOrDefault(to, 0L) + minor);
                return CompletableFuture.completedFuture(Pay.good("tx-" + transferCalls.get()));
            }
        };

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("retry.db"), 0)) {
            WagerEscrowCoordinator coord = new WagerEscrowCoordinator(fakeLedger, db);
            UUID op1 = UUID.randomUUID();
            UUID op2 = UUID.randomUUID();
            UUID op3 = UUID.randomUUID();
            UUID op4 = UUID.randomUUID();

            db.upsertPendingOp(new PendingOpRecord(
                    op1 + ":rl-win", PendingOpKind.TREASURY_PAYOUT, player, treasury, 50_000L, "", op1 + "|rl-win", 1, 100L, 100L));
            db.upsertPendingOp(new PendingOpRecord(
                    op2 + ":rl-pcap", PendingOpKind.ROULETTE_PARTIAL_SETTLE, player, treasury, 100_000L, "hold-held", op2 + "|rl-pcap|payout=40000", 1, 100L, 100L));
            db.upsertPendingOp(new PendingOpRecord(
                    op3 + ":rl-pcap", PendingOpKind.ROULETTE_PARTIAL_SETTLE, player, treasury, 100_000L, "hold-committed", op3 + "|rl-pcap|payout=25000", 1, 100L, 100L));
            db.upsertPendingOp(new PendingOpRecord(
                    op4 + ":rl-pcap", PendingOpKind.ROULETTE_PARTIAL_SETTLE, player, treasury, 100_000L, "hold-released", op4 + "|rl-pcap|payout=30000", 1, 100L, 100L));

            int resolved = coord.retryPendingOps(500L);
            assertEquals(4, resolved);
            assertTrue(db.listAllPendingOps().isEmpty());
            assertEquals(1, captureCalls.get());
            assertEquals(3, transferCalls.get());
            assertEquals(100_000L + 50_000L + 40_000L + 25_000L, balances.get(player));
        }
    }

    @Test
    void parsesConfigTypesItemsAndRouletteGeometry() {
        assertEquals(LoungeType.ROULETTE_TABLE, LoungeType.parse("roulette"));
        assertEquals(LoungeType.ROULETTE_TABLE, LoungeType.parse("ROULETTE_TABLE"));
        assertEquals(LoungeType.ROULETTE_TABLE, LoungeType.parse("rl"));
        assertEquals(LoungeType.ROULETTE_TABLE, LoungeType.parse("wheel"));

        assertEquals("roulette_table", LoungeItems.itemToken(LoungeType.ROULETTE_TABLE));
        assertEquals("roulette_table_item", LoungeItems.itemModelId(LoungeType.ROULETTE_TABLE));
        assertEquals(LoungeType.ROULETTE_TABLE, LoungeItems.parsePlaceToken("roulette").orElseThrow());
        assertEquals(LoungeType.ROULETTE_TABLE, LoungeItems.parsePlaceToken("rl").orElseThrow());

        LoungeConfig defaults = LoungeConfig.defaults();
        assertEquals(20_000L * 100L, defaults.priceMinor(LoungeType.ROULETTE_TABLE));
        assertEquals(2, defaults.placementLimit(LoungeType.ROULETTE_TABLE));
        assertEquals(50_000L * 100L, defaults.rouletteMaxSpinWagerMinor());
        assertEquals(500_000L * 100L, defaults.rouletteDailyWagerLimitMinor());
        assertEquals(50_000L, defaults.roulettePracticeStartingChips());
        assertEquals(15, defaults.rouletteCountdownSeconds());
        assertEquals(70, defaults.rouletteSpinDurationTicks());
        assertTrue(defaults.resourcePack().prompt().contains("ルーレット"));

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("prices.roulette-table-coins", 25_000L);
        yaml.set("placement-limits.roulette-table", 4);
        yaml.set("roulette.max-spin-wager-coins", 80_000L);
        yaml.set("roulette.daily-wager-limit-coins", 900_000L);
        yaml.set("roulette.practice-starting-chips", 75_000L);
        yaml.set("roulette.countdown-seconds", 20);
        yaml.set("roulette.spin-duration-ticks", 80);
        LoungeConfig parsed = LoungeConfig.from(yaml);
        assertEquals(25_000L * 100L, parsed.rouletteTablePriceMinor());
        assertEquals(4, parsed.rouletteTableLimit());
        assertEquals(80_000L * 100L, parsed.rouletteMaxSpinWagerMinor());
        assertEquals(900_000L * 100L, parsed.rouletteDailyWagerLimitMinor());
        assertEquals(75_000L, parsed.roulettePracticeStartingChips());
        assertEquals(20, parsed.rouletteCountdownSeconds());
        assertEquals(80, parsed.rouletteSpinDurationTicks());

        BlockPos origin = new BlockPos(10, 64, 20);
        assertEquals(LoungeGeometry.billiardFootprint(origin, Facing.SOUTH), LoungeGeometry.rouletteFootprint(origin, Facing.SOUTH));
        assertEquals(LoungeGeometry.billiardSupportFloor(origin, Facing.EAST), LoungeGeometry.rouletteSupportFloor(origin, Facing.EAST));
        assertEquals(LoungeGeometry.billiardBodyAir(origin, Facing.WEST), LoungeGeometry.rouletteBodyAir(origin, Facing.WEST));
        assertEquals(LoungeGeometry.billiardClearanceBlocks(origin, Facing.NORTH), LoungeGeometry.rouletteClearanceBlocks(origin, Facing.NORTH));
        Vec3 worldPos = LoungeGeometry.rouletteLocalToWorld(origin, Facing.SOUTH, -0.90, 0.03, 0.0);
        Vec3 backLocal = LoungeGeometry.rouletteWorldToLocal(origin, Facing.SOUTH, worldPos);
        assertEquals(-0.90, backLocal.x(), 1e-6);
        assertEquals(0.03, backLocal.y(), 1e-6);
        assertEquals(0.0, backLocal.z(), 1e-6);
        assertFalse(LoungeGeometry.rouletteFootprint(origin, Facing.SOUTH).isEmpty());

        assertEquals(LoungeTexts.GUI_TITLE_COLOR, LoungeMenuGui.rouletteMenuTitle().color());
        assertEquals(
                LoungeInstallationManager.indexedBlockPositions(LoungeType.BILLIARDS, origin, Facing.SOUTH),
                LoungeInstallationManager.indexedBlockPositions(LoungeType.ROULETTE_TABLE, origin, Facing.SOUTH));
        assertEquals(
                LoungeGeometry.rouletteTableCenter(origin, Facing.EAST),
                LoungeInstallationManager.centerFor(LoungeType.ROULETTE_TABLE, origin, Facing.EAST));

        StatsRecord sampleStats = new StatsRecord(
                UUID.randomUUID(), "Tester", 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0L, 1000L,
                0, 0, 0, 0, 0, 0, 0, 0, 0L, 12, 5, 360_000L, 120_000L);
        List<StatRow> rows = LoungeCompanionBridge.buildStatRows(sampleStats);
        assertTrue(rows.stream().anyMatch(r -> r.label().contains("ルーレット") && r.value().contains("5勝 / 12回")));
    }
}
