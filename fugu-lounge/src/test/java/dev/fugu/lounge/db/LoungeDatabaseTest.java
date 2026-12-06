package dev.fugu.lounge.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeType;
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
        reopened.close();
        assertFalse(reopened.integrityCheck());
        assertThrows(IOException.class, reopened::listInstallations);
    }
}
