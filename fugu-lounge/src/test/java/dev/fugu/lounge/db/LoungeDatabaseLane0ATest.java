package dev.fugu.lounge.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase.ClaimRecord;
import dev.fugu.lounge.db.LoungeDatabase.ClaimSourceKind;
import dev.fugu.lounge.db.LoungeDatabase.ClaimState;
import dev.fugu.lounge.db.LoungeDatabase.StatsRecord;
import dev.fugu.lounge.db.LoungeDatabase.WagerLegRecord;
import dev.fugu.lounge.db.LoungeDatabase.WagerLegState;
import dev.fugu.lounge.db.LoungeDatabase.WagerTxRecord;
import dev.fugu.lounge.db.LoungeDatabase.WagerTxState;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoungeDatabaseLane0ATest {

    private static WagerTxRecord tx(String txId, UUID matchId, UUID player, WagerTxState state, long now) {
        return new WagerTxRecord(txId, matchId, player, UUID.randomUUID(), "HOLD", "fugu_coin",
                10_000L, "", "hold-a", "lng-" + txId, state, "index=0", 0, now, now, now);
    }

    @Test
    void keepsWalAndSynchronousFull(@TempDir Path tempDir) throws Exception {
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("pragma.db"), 0)) {
            assertEquals(2, db.synchronousMode());
            assertEquals("wal", db.journalMode().toLowerCase(java.util.Locale.ROOT));
        }
    }

    @Test
    void financialGateStartsClosedAndOpensOnlyViaStartupRecovery(@TempDir Path tempDir) throws Exception {
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("gate.db"), 0)) {
            // Fresh construction: gate closed until startup recovery completes.
            assertFalse(db.isAcceptingFinancialOps());
            assertFalse(db.isStartupRecoveryComplete());
            db.openFinancialGate();
            assertFalse(db.isAcceptingFinancialOps());

            db.completeStartupRecovery();
            assertTrue(db.isStartupRecoveryComplete());
            assertTrue(db.isAcceptingFinancialOps());

            db.closeFinancialGate();
            assertFalse(db.isAcceptingFinancialOps());
            db.openFinancialGate();
            assertTrue(db.isAcceptingFinancialOps());

            db.markDbFailure("test-failure");
            assertFalse(db.isAcceptingFinancialOps());
            db.openFinancialGate();
            assertFalse(db.isAcceptingFinancialOps());
            db.completeStartupRecovery();
            assertFalse(db.isAcceptingFinancialOps());
            assertEquals("test-failure", db.dbFailureReason());
        }
    }

    @Test
    void isDbFailureCoversSqliteErrorCodesAndMessages() {
        assertTrue(LoungeDatabase.isDbFailure(new java.sql.SQLException("database is locked", null, 5)));
        assertTrue(LoungeDatabase.isDbFailure(new java.sql.SQLException("attempt to write a readonly database", null, 8)));
        assertTrue(LoungeDatabase.isDbFailure(new java.sql.SQLException("[SQLITE_IOERR] disk I/O error", null, 10)));
        assertTrue(LoungeDatabase.isDbFailure(new java.sql.SQLException("unable to open database file", null, 14)));
        assertTrue(LoungeDatabase.isDbFailure(new java.sql.SQLException("file is not a database", null, 26)));
        assertTrue(LoungeDatabase.isDbFailure(new java.sql.SQLException("database disk image is malformed")));
        assertFalse(LoungeDatabase.isDbFailure(new java.sql.SQLException("UNIQUE constraint failed: t.id", null, 2067)));
        assertFalse(LoungeDatabase.isDbFailure(null));
    }

    @Test
    void migratesLegacyV1WithoutLossAndExposesAllStats(@TempDir Path tempDir) throws Exception {
        Path legacyDb = tempDir.resolve("legacy-lane0a.db");
        UUID playerId = UUID.randomUUID();
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + legacyDb);
                Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE lounge_installations(id TEXT PRIMARY KEY, type TEXT NOT NULL, owner_uuid TEXT NOT NULL, world TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, facing TEXT NOT NULL, felt_theme TEXT NOT NULL, lamp_enabled INTEGER NOT NULL, created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL)");
            st.execute("CREATE TABLE lounge_stats(player_uuid TEXT PRIMARY KEY, player_name TEXT NOT NULL, billiards_games INTEGER NOT NULL DEFAULT 0, billiards_wins INTEGER NOT NULL DEFAULT 0, billiards_8ball_wins INTEGER NOT NULL DEFAULT 0, billiards_9ball_wins INTEGER NOT NULL DEFAULT 0, billiards_runouts INTEGER NOT NULL DEFAULT 0, darts_games INTEGER NOT NULL DEFAULT 0, darts_wins INTEGER NOT NULL DEFAULT 0, darts_best_countup INTEGER NOT NULL DEFAULT 0, darts_180_count INTEGER NOT NULL DEFAULT 0, darts_bulls_count INTEGER NOT NULL DEFAULT 0, wager_net_minor INTEGER NOT NULL DEFAULT 0, updated_at_ms INTEGER NOT NULL)");
            st.execute("CREATE TABLE lounge_pending_ops(op_id TEXT PRIMARY KEY, kind TEXT NOT NULL, player_uuid TEXT NOT NULL, opponent_uuid TEXT NOT NULL, amount_minor INTEGER NOT NULL, hold_op_id TEXT NOT NULL, payload TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0, next_retry_ms INTEGER NOT NULL, created_at_ms INTEGER NOT NULL)");
            st.execute("INSERT INTO lounge_stats(player_uuid, player_name, billiards_games, billiards_wins, updated_at_ms) VALUES ('"
                    + playerId + "', 'LegacyHero', 7, 4, 1234)");
            st.execute("PRAGMA user_version = 1");
        }

        try (LoungeDatabase db = new LoungeDatabase(legacyDb, 0)) {
            StatsRecord before = db.getStats(playerId).orElseThrow();
            assertEquals(4, before.billiardsWins());
            assertEquals(0, before.cointossGames());
            assertEquals(0, before.chinchiroWins());
            assertEquals(0, before.lifegameGames());
            assertEquals(0L, before.lifegameNetMinor());

            db.recordCoinTossResult(playerId, "LegacyHero", true, 5_000L, 2000L);
            db.recordCoinTossResult(playerId, "LegacyHero", false, -5_000L, 2100L);
            db.recordChinchiroResult(playerId, "LegacyHero", true, 8_000L, 2200L);
            db.recordLifeGameResult(playerId, "LegacyHero", true, 123_456L, 9_000L, 2300L);
            db.recordLifeGameResult(playerId, "LegacyHero", false, 10_000L, -1_000L, 2400L);

            StatsRecord after = db.getStats(playerId).orElseThrow();
            assertEquals(4, after.billiardsWins());
            assertEquals(2, after.cointossGames());
            assertEquals(1, after.cointossWins());
            assertEquals(0L, after.cointossNetMinor());
            assertEquals(1, after.chinchiroGames());
            assertEquals(1, after.chinchiroWins());
            assertEquals(8_000L, after.chinchiroNetMinor());
            assertEquals(2, after.lifegameGames());
            assertEquals(1, after.lifegameWins());
            assertEquals(123_456L, after.lifegameBestAsset());
            assertEquals(8_000L, after.lifegameNetMinor());
            assertEquals(1, db.topByCoinTossWins(5).size());
            assertEquals(1, db.topByChinchiroWins(5).size());
            assertEquals(1, db.topByLifeGameWins(5).size());

            // New durable tables exist and accept rows on the migrated DB.
            UUID matchId = UUID.randomUUID();
            db.upsertWagerTx(tx(matchId + ":hold-a", matchId, playerId, WagerTxState.INTENT, 3000L));
            assertTrue(db.findWagerTx(matchId + ":hold-a").isPresent());
            assertEquals(1, db.listOpenWagerTx().size());
        }

        // Reopening the migrated (now v2) DB is stable.
        try (LoungeDatabase reopened = new LoungeDatabase(legacyDb, 0)) {
            assertEquals(2, reopened.getStats(playerId).orElseThrow().lifegameGames());
            assertEquals(2, reopened.synchronousMode());
        }
    }

    @Test
    void settlementPlanPersistenceIsIdempotentAndNeverRegressesLegs(@TempDir Path tempDir) throws Exception {
        UUID matchId = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("plan.db"), 0)) {
            String txId = matchId + ":settlement";
            WagerTxRecord settlement = new WagerTxRecord(txId, matchId, player, UUID.randomUUID(),
                    "SETTLEMENT", "fugu_coin", 20_000L, "", "", "lng-x", WagerTxState.SETTLEMENT_DECIDED,
                    "payouts=", 0, 1000L, 1000L, 1000L);
            WagerLegRecord leg = new WagerLegRecord(matchId + ":cap", txId, matchId, player,
                    UUID.randomUUID(), "CAPTURE_HOLD", 10_000L, "hold-1", "hold-1", "",
                    "lng-cap", "cap-loser", WagerLegState.INTENT, "", 0, 1000L, 1000L, 1000L);
            assertTrue(db.saveWagerSettlementPlan(settlement, List.of(leg)));
            assertTrue(db.transitionWagerLegState(leg.legId(), WagerLegState.CAPTURED, 2000L));

            // Re-saving the same plan after a crash must not regress the captured leg.
            assertFalse(db.saveWagerSettlementPlan(settlement, List.of(leg)));
            assertEquals(WagerLegState.CAPTURED, db.findWagerLeg(leg.legId()).orElseThrow().state());
            assertTrue(db.listOpenWagerLegs().isEmpty());
            assertEquals(1, db.listWagerLegsByMatch(matchId).size());

            // A different plan for the same settlement tx must not append new legs.
            WagerLegRecord extra = new WagerLegRecord(matchId + ":extra", txId, matchId, player,
                    UUID.randomUUID(), "TRANSFER_OUT", 5_000L, "", "hold-1", leg.legId(),
                    "lng-extra", "grp-winpay-99", WagerLegState.INTENT, "", 0, 3000L, 3000L, 3000L);
            assertFalse(db.saveWagerSettlementPlan(settlement, List.of(extra)));
            assertEquals(1, db.listWagerLegsByTx(txId).size());
            assertTrue(db.findWagerLeg(extra.legId()).isEmpty());
        }
    }

    @Test
    void claimsCrudAndDueListing(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("claims.db"), 0)) {
            ClaimRecord claim = new ClaimRecord("claim-" + opId, opId, player, LoungeType.DARTS,
                    ClaimSourceKind.PURCHASE, ClaimState.INTENT, 500_000L, "darts", 0, 1000L, 1000L, 1000L);
            assertTrue(db.insertClaimIfAbsent(claim));
            assertFalse(db.insertClaimIfAbsent(claim));
            assertEquals(ClaimState.INTENT, db.findClaimByOpId(opId).orElseThrow().state());
            assertEquals(1, db.listDueClaims(1000L).size());
            assertTrue(db.transitionClaimState(opId, ClaimState.ENTITLED, 2000L));
            // CAS: wrong expected-from set performs no transition.
            assertFalse(db.compareAndTransitionClaimState(
                    opId, java.util.Set.of(ClaimState.INTENT), ClaimState.DELIVERING, 2500L));
            assertEquals(ClaimState.ENTITLED, db.findClaimByOpId(opId).orElseThrow().state());
            assertTrue(db.compareAndTransitionClaimState(
                    opId, java.util.Set.of(ClaimState.ENTITLED), ClaimState.DELIVERING, 2600L));
            assertEquals(ClaimState.DELIVERING, db.findClaimByOpId(opId).orElseThrow().state());
            assertEquals(1, db.listDueClaims(3000L).size());
            assertEquals(1, db.listClaimsByState(ClaimState.DELIVERING).size());
            assertEquals(0, db.listClaimsByState(ClaimState.ENTITLED).size());
            assertEquals(1, db.listClaimsByPlayer(player).size());
            assertTrue(db.bumpClaimRetry(opId, 3, 9000L, 3000L));
            assertTrue(db.deleteClaim(opId));
            assertTrue(db.findClaimByOpId(opId).isEmpty());
        }
    }

    @Test
    void asyncLaneDrainsOnShutdownAndRejectsAfterClose(@TempDir Path tempDir) throws Exception {
        Path dbPath = tempDir.resolve("async.db");
        UUID owner = UUID.randomUUID();
        LoungeDatabase db = new LoungeDatabase(dbPath, 0);
        for (int i = 0; i < 20; i++) {
            UUID matchId = UUID.randomUUID();
            db.callAsync(() -> {
                db.upsertWagerTx(tx(matchId + ":hold-a", matchId, owner, WagerTxState.INTENT, 1000L));
                return null;
            });
        }
        db.insertInstallationAsync(new dev.fugu.lounge.db.LoungeDatabase.InstallationRecord(
                "tbl-async", LoungeType.DARTS, owner, "world", 1, 64, 1,
                dev.fugu.lounge.core.LoungeGeometry.Facing.SOUTH,
                dev.fugu.lounge.core.FeltTheme.GREEN, true, 1000L, 1000L)).join();
        db.shutdown();
        assertFalse(db.isAcceptingFinancialOps());

        var rejected = db.callAsync(() -> db.listOpenWagerTx());
        assertThrows(CompletionException.class, rejected::join);

        try (LoungeDatabase reopened = new LoungeDatabase(dbPath, 0)) {
            assertEquals(20, reopened.listWagerTxByPlayer(owner).size());
            assertTrue(reopened.findInstallation("tbl-async").isPresent());
        }
    }

    @Test
    void findStatsByNameIsCaseInsensitiveAndEmptyWhenMissing(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("byname.db"), 0)) {
            db.recordCoinTossResult(player, "MixedHero", true, 1_000L, 2000L);

            StatsRecord found = db.findStatsByName("mixedhero").orElseThrow();
            assertEquals(player, found.playerUuid());
            assertEquals(1, found.cointossWins());
            assertTrue(db.findStatsByName("MIXEDHERO").isPresent());
            assertTrue(db.findStatsByName("  MixedHero  ").isEmpty(),
                    "lookup is by stored name; surrounding spaces simply miss");
            assertTrue(db.findStatsByName("nobody-here").isEmpty());
            assertTrue(db.findStatsByName("").isEmpty());
            assertTrue(db.findStatsByName(null).isEmpty());
        }
    }

    @Test
    void legacyStatsConstructorsStillDefaultNewFieldsToZero() {
        UUID player = UUID.randomUUID();
        StatsRecord sample = new StatsRecord(
                player, "Tester", 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0L, 1000L,
                0, 0, 0, 0, 0, 0, 0, 0, 0L, 12, 5, 360_000L, 120_000L);
        assertEquals(5, sample.rouletteWins());
        assertEquals(0, sample.blackjackHands());
        assertEquals(0, sample.cointossGames());
        assertEquals(0, sample.chinchiroGames());
        assertEquals(0, sample.lifegameGames());
    }
}
