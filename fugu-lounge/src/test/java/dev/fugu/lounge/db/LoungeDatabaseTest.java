package dev.fugu.lounge.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.cards.CardModels.CardGameType;
import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeType;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpKind;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpRecord;
import dev.fugu.lounge.db.LoungeDatabase.StatsRecord;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoungeDatabaseTest {

    @Test
    void supportsInstallationCrudStatsRankingsPendingOpsBackupRotationAndCloseGuard(@TempDir Path tempDir)
            throws IOException {
        Path dbPath = tempDir.resolve("lounge.db");
        UUID owner1 = UUID.randomUUID();
        UUID owner2 = UUID.randomUUID();

        try (LoungeDatabase db = new LoungeDatabase(dbPath)) {
            assertTrue(db.integrityCheck());

            InstallationRecord rec = new InstallationRecord(
                    "tbl-1", LoungeType.BILLIARDS, owner1, "world", 10, 64, 20, Facing.SOUTH, FeltTheme.GREEN, true, 1000L, 1000L);
            db.insertInstallation(rec);
            assertEquals(1, db.countInstallationsByOwnerAndType(owner1, LoungeType.BILLIARDS));
            assertEquals(1, db.listInstallationsByWorld("world").size());
            assertTrue(db.updateInstallationThemeAndLamp("tbl-1", FeltTheme.NAVY, false, 2000L));
            InstallationRecord updated = db.findInstallation("tbl-1").orElseThrow();
            assertEquals(FeltTheme.NAVY, updated.feltTheme());
            assertFalse(updated.lampEnabled());
            assertTrue(db.deleteInstallation("tbl-1"));
            assertTrue(db.findInstallation("tbl-1").isEmpty());

            db.recordBilliardsGame(owner1, "Alice", true, true, false, false, 50_000L, 3000L);
            db.recordBilliardsGame(owner1, "Alice", true, false, true, true, 50_000L, 4000L);
            db.recordBilliardsGame(owner2, "Bob", false, false, false, false, -50_000L, 4000L);
            List<StatsRecord> bilTop = db.topByBilliardsWins(10);
            assertEquals(2, bilTop.size());
            assertEquals("Alice", bilTop.get(0).playerName());
            assertEquals(2, bilTop.get(0).billiardsWins());
            assertEquals(1, bilTop.get(0).billiardsRunouts());

            db.recordDartsGame(owner1, "Alice", true, 420, 1, 3, 0L, 5000L);
            db.recordDartsGame(owner1, "Alice", false, 380, 0, 1, 0L, 6000L);
            db.recordDartsGame(owner2, "Bob", true, 510, 2, 4, 0L, 7000L);
            List<StatsRecord> cuTop = db.topByDartsBestCountUp(10);
            assertEquals("Bob", cuTop.get(0).playerName());
            assertEquals(510, cuTop.get(0).dartsBestCountup());
            assertEquals(420, db.getStats(owner1).orElseThrow().dartsBestCountup());

            PendingOpRecord op = new PendingOpRecord(
                    "op-1", PendingOpKind.RELEASE_HOLD, owner1, owner2, 10_000L, "hold-99", "match|step", 1, 1000L, 900L);
            db.upsertPendingOp(op);
            assertEquals(1, db.listDuePendingOps(1500L).size());
            assertTrue(db.bumpPendingOpRetry("op-1", 2, 5000L));
            assertTrue(db.listDuePendingOps(2000L).isEmpty());
            assertTrue(db.deletePendingOp("op-1"));

            PendingOpRecord grpOp = new PendingOpRecord(
                    "op-grp-1", PendingOpKind.GROUP_TRANSFER, owner2, owner1, 5_000L, "", "match|grp-pay-0", 1, 1000L, 950L);
            db.upsertPendingOp(grpOp);
            List<PendingOpRecord> loadedOps = db.listAllPendingOps();
            assertEquals(1, loadedOps.size());
            assertEquals(PendingOpKind.GROUP_TRANSFER, loadedOps.get(0).kind());
            assertTrue(db.deletePendingOp("op-grp-1"));

            // Rotate 12 backups -> pruned to 10
            for (int i = 0; i < 12; i++) {
                db.rotateStartupBackup(10);
            }
            try (Stream<Path> s = Files.list(db.backupsDir())) {
                long count = s.filter(p -> p.getFileName().toString().endsWith(".db")).count();
                assertEquals(10L, count);
            }
        }

        // Reopen triggers startup backup + integrity check
        LoungeDatabase reopened = new LoungeDatabase(dbPath);
        assertTrue(reopened.integrityCheck());
        reopened.recordCardGame(owner1, "Alice", CardGameType.UNO, true, 10_000L, 8000L);
        reopened.recordCardGame(owner1, "Alice", CardGameType.TEXAS_HOLDEM, true, 4, 25_000L, 9000L);
        reopened.recordCardGame(owner2, "Bob", CardGameType.DAIFUGO, true, -10_000L, 9000L);
        StatsRecord alice = reopened.getStats(owner1).orElseThrow();
        assertEquals(1, alice.unoWins());
        assertEquals(1, alice.pokerWins());
        assertEquals(4, alice.pokerHandsWon());
        assertEquals(2, alice.cardGamesPlayed());
        assertEquals(35_000L, alice.cardWagerNetMinor());
        assertEquals(1, reopened.topByPokerWins(5).size());
        assertEquals("Alice", reopened.topByPokerWins(5).get(0).playerName());
        assertEquals(1, reopened.topByCardWins(CardGameType.DAIFUGO, 5).size());
        assertEquals("Bob", reopened.topByCardWins(CardGameType.DAIFUGO, 5).get(0).playerName());
        assertTrue(reopened.topByCardWins(CardGameType.SEVENS, 5).isEmpty());
        reopened.close();
        assertFalse(reopened.integrityCheck());
        assertThrows(IOException.class, reopened::listInstallations);
    }

    @Test
    void autoUpgradesLegacyV1StatsSchemaWithoutDroppingExistingRows(@TempDir Path tempDir) throws Exception {
        Path legacyDb = tempDir.resolve("legacy.db");
        UUID playerId = UUID.randomUUID();
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + legacyDb);
                Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE lounge_installations(id TEXT PRIMARY KEY, type TEXT NOT NULL, owner_uuid TEXT NOT NULL, world TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, facing TEXT NOT NULL, felt_theme TEXT NOT NULL, lamp_enabled INTEGER NOT NULL, created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL)");
            st.execute("CREATE TABLE lounge_stats(player_uuid TEXT PRIMARY KEY, player_name TEXT NOT NULL, billiards_games INTEGER NOT NULL DEFAULT 0, billiards_wins INTEGER NOT NULL DEFAULT 0, billiards_8ball_wins INTEGER NOT NULL DEFAULT 0, billiards_9ball_wins INTEGER NOT NULL DEFAULT 0, billiards_runouts INTEGER NOT NULL DEFAULT 0, darts_games INTEGER NOT NULL DEFAULT 0, darts_wins INTEGER NOT NULL DEFAULT 0, darts_best_countup INTEGER NOT NULL DEFAULT 0, darts_180_count INTEGER NOT NULL DEFAULT 0, darts_bulls_count INTEGER NOT NULL DEFAULT 0, wager_net_minor INTEGER NOT NULL DEFAULT 0, updated_at_ms INTEGER NOT NULL)");
            st.execute("CREATE TABLE lounge_pending_ops(op_id TEXT PRIMARY KEY, kind TEXT NOT NULL, player_uuid TEXT NOT NULL, opponent_uuid TEXT NOT NULL, amount_minor INTEGER NOT NULL, hold_op_id TEXT NOT NULL, payload TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0, next_retry_ms INTEGER NOT NULL, created_at_ms INTEGER NOT NULL)");
            st.execute("INSERT INTO lounge_stats(player_uuid, player_name, billiards_games, billiards_wins, updated_at_ms) VALUES ('" + playerId + "', 'LegacyHero', 5, 3, 1234)");
            st.execute("PRAGMA user_version = 1");
        }

        try (LoungeDatabase upgraded = new LoungeDatabase(legacyDb, 0)) {
            assertTrue(upgraded.integrityCheck());
            StatsRecord before = upgraded.getStats(playerId).orElseThrow();
            assertEquals(3, before.billiardsWins());
            assertEquals(0, before.unoWins());
            assertEquals(0, before.pokerWins());
            assertEquals(0, before.cardGamesPlayed());

            upgraded.recordCardGame(playerId, "LegacyHero", CardGameType.SEVENS, true, 5_000L, 2000L);
            StatsRecord after = upgraded.getStats(playerId).orElseThrow();
            assertEquals(3, after.billiardsWins());
            assertEquals(1, after.sevensWins());
            assertEquals(1, after.cardGamesPlayed());
            assertEquals(5_000L, after.cardWagerNetMinor());
        }
    }
}
