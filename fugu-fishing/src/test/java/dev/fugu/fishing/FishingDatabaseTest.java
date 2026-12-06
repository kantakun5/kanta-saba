package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FishingDatabaseTest {
    @TempDir
    Path tempDir;

    @Test
    void initializesWalAllTablesAndIntegrityCheck() throws Exception {
        Path dbPath = tempDir.resolve("fishing.db");
        try (FishingDatabase db = new FishingDatabase(dbPath)) {
            assertTrue(db.integrityCheck());
            assertEquals("1", db.readSchemaMeta("schema_version"));
        }

        try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement st = raw.createStatement()) {
            try (ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
                assertTrue(rs.next());
                assertEquals("wal", rs.getString(1).toLowerCase());
            }
            int tableCount = 0;
            try (ResultSet rs =
                    st.executeQuery(
                            "SELECT name FROM sqlite_master WHERE type='table' AND name IN ('schema_meta','fish_dex','world_records','fish_displays','tourney_history','player_daily_sell','player_prefs','dex_milestones')")) {
                while (rs.next()) {
                    tableCount++;
                }
            }
            assertEquals(8, tableCount);
        }
    }

    @Test
    void failsClosedOnCorruptOrEmptyDatabaseFile() throws Exception {
        Path empty = tempDir.resolve("empty.db");
        Files.createFile(empty);
        assertThrows(IOException.class, () -> new FishingDatabase(empty));

        Path corrupt = tempDir.resolve("corrupt.db");
        Files.writeString(corrupt, "not-a-sqlite-database");
        assertThrows(IOException.class, () -> new FishingDatabase(corrupt));
    }

    @Test
    void jst0200DayKeyRollsOverStrictlyAtTwoAmTokyo() {
        Instant before =
                ZonedDateTime.of(2026, 12, 6, 1, 59, 59, 0, FishingDatabase.JST).toInstant();
        Instant atTwo =
                ZonedDateTime.of(2026, 12, 6, 2, 0, 0, 0, FishingDatabase.JST).toInstant();
        assertEquals("2026-12-05", FishingDatabase.dayKey(before));
        assertEquals("2026-12-06", FishingDatabase.dayKey(atTwo));
    }

    @Test
    void recordsDexAndWorldRecordsAtomically() throws Exception {
        UUID p1 = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID p2 = UUID.fromString("22222222-2222-2222-2222-222222222222");
        try (FishingDatabase db = new FishingDatabase(tempDir.resolve("fishing.db"))) {
            FishingDatabase.CatchRecordResult r1 =
                    db.recordCatchAndCompareRecord(p1, "Alice", "kuromaguro", 110.0, 30.5, 1000L);
            assertTrue(r1.firstDiscovery());
            assertTrue(r1.personalBest());
            assertTrue(r1.worldRecord());

            FishingDatabase.CatchRecordResult r2 =
                    db.recordCatchAndCompareRecord(p1, "Alice", "kuromaguro", 95.0, 20.0, 2000L);
            assertFalse(r2.firstDiscovery());
            assertFalse(r2.personalBest());
            assertFalse(r2.worldRecord());
            assertEquals(110.0, r2.previousWorldRecordSizeCm());

            FishingDatabase.CatchRecordResult r3 =
                    db.recordCatchAndCompareRecord(p2, "Bob", "kuromaguro", 142.5, 65.0, 3000L);
            assertTrue(r3.firstDiscovery());
            assertTrue(r3.worldRecord());
            assertEquals(110.0, r3.previousWorldRecordSizeCm());

            FishingDatabase.WorldRecord wr = db.getWorldRecord("kuromaguro").orElseThrow();
            assertEquals(p2, wr.holderUuid());
            assertEquals("Bob", wr.holderName());
            assertEquals(142.5, wr.sizeCm());
            assertEquals(1, db.countDiscoveredSpecies(p1));
            assertEquals(2, db.getPlayerDex(p1).get("kuromaguro").caughtCount());
        }
    }

    @Test
    void supportsDisplayCrudMilestonesPrefsAndTourneys() throws Exception {
        UUID player = UUID.fromString("33333333-3333-3333-3333-333333333333");
        StoredFish f1 = new StoredFish("funa", FishRarity.COMMON, 24.5, 0.24, player, "Tester", 10_000L, false);
        try (FishingDatabase db = new FishingDatabase(tempDir.resolve("fishing.db"))) {
            db.insertDisplay(
                    new FishingDatabase.DisplayRecord(
                            "disp-1",
                            player,
                            "Tester",
                            DisplayKitKind.AQUARIUM,
                            "world",
                            10,
                            64,
                            -5,
                            "NORTH",
                            List.of(f1),
                            10_000L));
            assertEquals(1, db.countDisplaysByOwner(player));
            assertEquals(1, db.getDisplaysInWorld("world").size());
            assertEquals("funa", db.getDisplay("disp-1").orElseThrow().fishList().get(0).fishId());

            assertTrue(db.updateDisplayFishList("disp-1", List.of()));
            assertTrue(db.getDisplay("disp-1").orElseThrow().fishList().isEmpty());
            assertTrue(db.deleteDisplay("disp-1"));
            assertEquals(0, db.countDisplaysByOwner(player));

            assertTrue(db.claimMilestone(player, 10, 11_000L));
            assertFalse(db.claimMilestone(player, 10, 12_000L));
            assertEquals(Set.of(10), db.getClaimedMilestones(player));

            db.upsertPlayerPrefs(
                    new FishingDatabase.PlayerPrefs(
                            player, false, true, true, FishingConfig.COMPLETE_TITLE_JA));
            FishingDatabase.PlayerPrefs prefs = db.getPlayerPrefs(player, true);
            assertFalse(prefs.minigameEnabled());
            assertTrue(prefs.classicUi());
            assertTrue(prefs.titleUnlocked());
            assertEquals(FishingConfig.COMPLETE_TITLE_JA, prefs.activeTitle());

            long id = db.insertTourneyHistory(1000L, 601_000L, "MAX_SIZE", null, player, "Tester", 312.4, 4);
            assertTrue(id > 0L);
            assertEquals(1, db.listRecentTourneys(10).size());
        }
    }
}
