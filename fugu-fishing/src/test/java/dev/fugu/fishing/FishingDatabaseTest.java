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
            assertEquals(2, FishingDatabase.SCHEMA_VERSION);
            assertEquals("2", db.readSchemaMeta("schema_version"));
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
                            "SELECT name FROM sqlite_master WHERE type='table' AND name IN ('schema_meta','fish_dex','world_records','fish_displays','tourney_history','player_daily_sell','player_prefs','dex_milestones','fish_sell_audit')")) {
                while (rs.next()) {
                    tableCount++;
                }
            }
            assertEquals(9, tableCount);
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

    @Test
    void encodeSellAuditItemsEscapesNullsAndCountsItems() {
        UUID catcher = UUID.fromString("66666666-6666-6666-6666-666666666666");
        String trickyName = "大\"マグロ\"\\特大\n行\t尾";
        List<FishingDatabase.SellAuditItem> items =
                List.of(
                        new FishingDatabase.SellAuditItem(
                                "kuromaguro", trickyName, catcher, 2, 110.5, true, 1000L, 124L, 1124L, true),
                        new FishingDatabase.SellAuditItem(
                                null, null, null, 0, 24.25, false, 0L, 0L, 0L, false),
                        new FishingDatabase.SellAuditItem(
                                "funa", "フナ", catcher, 1, Double.NaN, false, 50L, 0L, 50L, false));

        String json = FishingDatabase.encodeSellAuditItems(items);

        assertTrue(json.startsWith("["));
        assertTrue(json.endsWith("]"));
        assertEquals(3, json.split("\"fishId\":", -1).length - 1);
        assertTrue(json.contains("\"fishId\":\"kuromaguro\""));
        assertTrue(json.contains("\"jaName\":\"大\\\"マグロ\\\"\\\\特大\\n行\\t尾\""));
        assertTrue(json.contains("\"catcherUuid\":\"" + catcher + "\""));
        assertTrue(json.contains("\"catcherUuid\":null"));
        assertTrue(json.contains("\"fishId\":null"));
        assertTrue(json.contains("\"jaName\":null"));
        assertTrue(json.contains("\"amount\":2"));
        assertTrue(json.contains("\"sizeCm\":110.5"));
        assertTrue(json.contains("\"sizeCm\":0.0"));
        assertFalse(json.contains("NaN"));
        assertFalse(json.contains("Infinity"));
        assertTrue(json.contains("\"minigameBonus\":true"));
        assertTrue(json.contains("\"minigameBonus\":false"));
        assertTrue(json.contains("\"baseUnitCoins\":1000"));
        assertTrue(json.contains("\"bonusUnitCoins\":124"));
        assertTrue(json.contains("\"unitSellCoins\":1124"));
        assertTrue(json.contains("\"selfCaught\":true"));
        assertTrue(json.contains("\"selfCaught\":false"));
        assertEquals("[]", FishingDatabase.encodeSellAuditItems(List.of()));
        assertEquals("[]", FishingDatabase.encodeSellAuditItems(null));
    }

    @Test
    void sellAuditInsertGetAndUpdateOutcomeRoundTrip() throws Exception {
        String saleId = "77777777-7777-7777-7777-777777777777";
        FishingDatabase.SellAuditRecord record = sampleSellAuditRecord(saleId, "PREPARED", 1000L, 1000L);
        try (FishingDatabase db = new FishingDatabase(tempDir.resolve("fishing.db"))) {
            assertTrue(db.getSellAudit(saleId).isEmpty());

            db.insertSellAudit(record);
            FishingDatabase.SellAuditRecord loaded = db.getSellAudit(saleId).orElseThrow();
            assertEquals(record, loaded);
            assertEquals("PREPARED", loaded.status());
            assertEquals(null, loaded.operationId());
            assertEquals(null, loaded.errorCode());
            assertEquals(1000L, loaded.createdAtMs());
            assertEquals(1000L, loaded.updatedAtMs());

            db.updateSellAuditOutcome(saleId, "SOLD", "op-123", null, 2000L);
            FishingDatabase.SellAuditRecord sold = db.getSellAudit(saleId).orElseThrow();
            assertEquals("SOLD", sold.status());
            assertEquals("op-123", sold.operationId());
            assertEquals(null, sold.errorCode());
            assertEquals(2000L, sold.updatedAtMs());
            assertEquals(record.saleId(), sold.saleId());
            assertEquals(record.playerUuid(), sold.playerUuid());
            assertEquals(record.playerName(), sold.playerName());
            assertEquals(record.dayKey(), sold.dayKey());
            assertEquals(record.mode(), sold.mode());
            assertEquals(record.totalBaseCoins(), sold.totalBaseCoins());
            assertEquals(record.bonusBps(), sold.bonusBps());
            assertEquals(record.totalBonusCoins(), sold.totalBonusCoins());
            assertEquals(record.totalCoins(), sold.totalCoins());
            assertEquals(record.reservedMinor(), sold.reservedMinor());
            assertEquals(record.itemsJson(), sold.itemsJson());
            assertEquals(record.createdAtMs(), sold.createdAtMs());

            db.updateSellAuditOutcome(saleId, "COMMIT_UNKNOWN", "op-123", "ERR_COMMIT", 3000L);
            FishingDatabase.SellAuditRecord unknown = db.getSellAudit(saleId).orElseThrow();
            assertEquals("COMMIT_UNKNOWN", unknown.status());
            assertEquals("op-123", unknown.operationId());
            assertEquals("ERR_COMMIT", unknown.errorCode());
            assertEquals(3000L, unknown.updatedAtMs());

            db.updateSellAuditOutcome("missing-sale", "SOLD", "op-x", null, 4000L);
            assertTrue(db.getSellAudit("missing-sale").isEmpty());
        }
    }

    @Test
    void migratesV1DatabaseToV2CreatingSellAuditTable() throws Exception {
        Path dbPath = tempDir.resolve("v1-fishing.db");
        try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement st = raw.createStatement()) {
            st.execute("CREATE TABLE schema_meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)");
            st.execute("INSERT INTO schema_meta(key, value) VALUES ('schema_version', '1')");
            st.execute("PRAGMA user_version = 1");
        }

        String saleId = "88888888-8888-8888-8888-888888888888";
        FishingDatabase.SellAuditRecord record = sampleSellAuditRecord(saleId, "PREPARED", 1000L, 1000L);
        try (FishingDatabase db = new FishingDatabase(dbPath)) {
            assertTrue(db.integrityCheck());
            assertEquals("2", db.readSchemaMeta("schema_version"));
            db.insertSellAudit(record);
            assertEquals(record, db.getSellAudit(saleId).orElseThrow());
        }

        try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement st = raw.createStatement()) {
            try (ResultSet rs = st.executeQuery("PRAGMA user_version")) {
                assertTrue(rs.next());
                assertEquals(2, rs.getInt(1));
            }
            try (ResultSet rs =
                    st.executeQuery(
                            "SELECT name FROM sqlite_master WHERE type='table' AND name='fish_sell_audit'")) {
                assertTrue(rs.next());
                assertEquals("fish_sell_audit", rs.getString(1));
            }
        }

        try (FishingDatabase db = new FishingDatabase(dbPath)) {
            assertEquals("2", db.readSchemaMeta("schema_version"));
            assertEquals(record, db.getSellAudit(saleId).orElseThrow());
        }
    }

    private static FishingDatabase.SellAuditRecord sampleSellAuditRecord(
            String saleId, String status, long createdAtMs, long updatedAtMs) {
        UUID player = UUID.fromString("44444444-4444-4444-4444-444444444444");
        String itemsJson =
                FishingDatabase.encodeSellAuditItems(
                        List.of(
                                new FishingDatabase.SellAuditItem(
                                        "kuromaguro", "クロマグロ", player, 2, 110.5, true, 1000L, 125L, 1125L,
                                        true)));
        return new FishingDatabase.SellAuditRecord(
                saleId,
                player,
                "Tester",
                "2026-12-19",
                "BULK",
                status,
                2000L,
                500,
                250L,
                2250L,
                225_000L,
                null,
                null,
                itemsJson,
                createdAtMs,
                updatedAtMs);
    }
}
