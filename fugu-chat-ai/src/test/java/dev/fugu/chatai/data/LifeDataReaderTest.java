package dev.fugu.chatai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LifeDataReaderTest {

    private static final UUID PLAYER = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final UUID OTHER = UUID.fromString("123e4567-e89b-12d3-a456-426614174001");
    private static final String DAY = "2026-12-19";

    @Test
    void readJobsMapsXpCurveAndMaxLevel(@TempDir Path dir) throws Exception {
        Path db = createDb(dir.resolve("life.db"));
        try (Connection conn = connect(db)) {
            insertJob(conn, PLAYER, 0, 10, 100L);
            insertJob(conn, PLAYER, 2, 100, 0L);
            insertJob(conn, PLAYER, 5, 1, 0L);
            insertJob(conn, OTHER, 1, 3, 50L);
        }
        LifeDataReader reader = new LifeDataReader(db);
        List<PlayerDataSnapshot.JobLevel> jobs = reader.readJobs(PLAYER);
        assertEquals(3, jobs.size());
        assertEquals("採掘師", jobs.get(0).catalogName());
        assertEquals(10L, jobs.get(0).level());
        assertEquals(375L, jobs.get(0).xpToNext());
        assertEquals("漁師", jobs.get(1).catalogName());
        assertEquals(null, jobs.get(1).xpToNext(), "max level remaining must stay unconfirmed");
        assertEquals(120L, jobs.get(2).xpToNext());
    }

    @Test
    void readDailyQuestsMapsStatusesAndAcceptances(@TempDir Path dir) throws Exception {
        Path db = createDb(dir.resolve("life.db"));
        try (Connection conn = connect(db)) {
            insertSet(conn, PLAYER, DAY, 0);
            insertQuest(conn, PLAYER, DAY, 0, 0, 0, "b_miner_coal", 10L, 3L, 100_000L, 250L, 0);
            insertQuest(conn, PLAYER, DAY, 1, 1, 3, "i_smith_repair", 5L, 5L, 250_000L, 600L, 1);
            insertQuest(conn, PLAYER, DAY, 2, 2, 4, "e_alch_brew", 3L, 3L, 400_000L, 1_200L, 3);
            insertAcceptance(conn, PLAYER, DAY, 2);
        }
        LifeDataReader reader = new LifeDataReader(db);
        Optional<PlayerDataSnapshot.LifeQuestSet> result = reader.readDailyQuests(PLAYER, DAY);
        assertTrue(result.isPresent());
        PlayerDataSnapshot.LifeQuestSet set = result.get();
        assertFalse(set.wholeSetQuarantined());
        assertEquals(3, set.slots().size());
        assertEquals(PlayerDataSnapshot.LifeQuestStatus.ACTIVE, set.slots().get(0).status());
        assertEquals("石炭の採掘", set.slots().get(0).templateCatalogName());
        assertEquals("採掘師", set.slots().get(0).jobCatalogName());
        assertEquals(PlayerDataSnapshot.LifeQuestStatus.COMPLETED, set.slots().get(1).status());
        assertEquals(PlayerDataSnapshot.LifeQuestStatus.CLAIMED, set.slots().get(2).status());
    }

    @Test
    void missingSetIsEmptySlotsNotFabricatedToday(@TempDir Path dir) throws Exception {
        Path db = createDb(dir.resolve("life.db"));
        try (Connection conn = connect(db)) {
            insertSet(conn, PLAYER, "2026-12-18", 0);
            insertQuest(conn, PLAYER, "2026-12-18", 0, 0, 0, "b_miner_coal", 10L, 10L, 100_000L, 250L, 1);
        }
        LifeDataReader reader = new LifeDataReader(db);
        Optional<PlayerDataSnapshot.LifeQuestSet> result = reader.readDailyQuests(PLAYER, DAY);
        assertTrue(result.isPresent());
        assertTrue(result.get().slots().isEmpty(), "yesterday's set must never be re-dated to today");
    }

    @Test
    void quarantinedSetAndInconsistentSlotsAreInfoOnly(@TempDir Path dir) throws Exception {
        Path db = createDb(dir.resolve("life.db"));
        try (Connection conn = connect(db)) {
            insertSet(conn, PLAYER, DAY, 1);
            insertQuest(conn, PLAYER, DAY, 0, 0, 0, "b_miner_coal", 10L, 3L, 100_000L, 250L, 0);
            // CLAIMING without an acceptance row is inconsistent.
            insertQuest(conn, PLAYER, DAY, 1, 1, 3, "i_smith_repair", 5L, 5L, 250_000L, 600L, 2);
        }
        LifeDataReader reader = new LifeDataReader(db);
        PlayerDataSnapshot.LifeQuestSet set = reader.readDailyQuests(PLAYER, DAY).orElseThrow();
        assertTrue(set.wholeSetQuarantined());
        // Only two slots: the set is not the regular three, so nothing may invite a claim.
        assertEquals(PlayerDataSnapshot.LifeQuestStatus.UNCONFIRMED, set.slots().get(0).status());
        assertEquals(PlayerDataSnapshot.LifeQuestStatus.UNCONFIRMED, set.slots().get(1).status());
    }

    @Test
    void tupleMismatchDowngradesSlotToUnconfirmed(@TempDir Path dir) throws Exception {
        Path db = createDb(dir.resolve("life.db"));
        try (Connection conn = connect(db)) {
            insertSet(conn, PLAYER, DAY, 0);
            // Goal 99 contradicts the production tuple (10) for b_miner_coal.
            insertQuest(conn, PLAYER, DAY, 0, 0, 0, "b_miner_coal", 99L, 3L, 100_000L, 250L, 0);
            insertQuest(conn, PLAYER, DAY, 1, 1, 3, "i_smith_repair", 5L, 0L, 250_000L, 600L, 0);
            insertQuest(conn, PLAYER, DAY, 2, 2, 4, "e_alch_brew", 3L, 0L, 400_000L, 1_200L, 0);
        }
        LifeDataReader reader = new LifeDataReader(db);
        PlayerDataSnapshot.LifeQuestSet set = reader.readDailyQuests(PLAYER, DAY).orElseThrow();
        assertEquals(PlayerDataSnapshot.LifeQuestStatus.UNCONFIRMED, set.slots().get(0).status());
        assertEquals(PlayerDataSnapshot.LifeQuestStatus.ACTIVE, set.slots().get(1).status());
    }

    @Test
    void readRecentHistoryOnlyCompletedOrClaimedWithinSevenDays(@TempDir Path dir) throws Exception {
        Path db = createDb(dir.resolve("life.db"));
        try (Connection conn = connect(db)) {
            insertSet(conn, PLAYER, DAY, 0);
            insertQuest(conn, PLAYER, DAY, 0, 0, 0, "b_miner_coal", 10L, 10L, 100_000L, 250L, 1);
            insertQuest(conn, PLAYER, "2026-12-18", 0, 0, 0, "b_miner_stone", 10L, 10L, 100_000L, 250L, 3);
            insertQuest(conn, PLAYER, "2026-12-13", 1, 1, 3, "i_smith_iron", 5L, 5L, 250_000L, 600L, 1);
            // 8 days before today: outside the window.
            insertQuest(conn, PLAYER, "2026-12-11", 2, 2, 4, "e_alch_brew", 3L, 3L, 400_000L, 1_200L, 1);
            // ACTIVE yesterday is not history.
            insertQuest(conn, PLAYER, "2026-12-18", 1, 1, 3, "i_smith_repair", 5L, 1L, 250_000L, 600L, 0);
        }
        LifeDataReader reader = new LifeDataReader(db);
        List<PlayerDataSnapshot.LifeQuestSlot> history = reader.readRecentHistory(PLAYER, DAY);
        assertEquals(2, history.size());
        assertEquals(PlayerDataSnapshot.LifeQuestStatus.CLAIMED, history.get(0).status());
        assertEquals("石の採掘", history.get(0).templateCatalogName());
        assertEquals(PlayerDataSnapshot.LifeQuestStatus.COMPLETED, history.get(1).status());
    }

    @Test
    void missingDbAndInvalidDayYieldEmptyResults(@TempDir Path dir) {
        LifeDataReader missing = new LifeDataReader(dir.resolve("nope.db"));
        assertTrue(missing.readJobs(PLAYER).isEmpty());
        assertTrue(missing.readDailyQuests(PLAYER, DAY).isEmpty());
        assertTrue(missing.readRecentHistory(PLAYER, DAY).isEmpty());

        LifeDataReader reader = new LifeDataReader(dir.resolve("nope.db"));
        assertTrue(reader.readDailyQuests(PLAYER, "2026-02-30").isEmpty());
        assertTrue(reader.readDailyQuests(PLAYER, "not-a-date").isEmpty());
        assertTrue(reader.readJobs(null).isEmpty());
    }

    @Test
    void readRecentHistoryEntriesCarryDateJobTemplateAndStatus(@TempDir Path dir) throws Exception {
        Path db = createDb(dir.resolve("life.db"));
        try (Connection conn = connect(db)) {
            insertQuest(conn, PLAYER, "2026-12-18", 0, 0, 0, "b_miner_stone", 10L, 10L, 100_000L, 250L, 3);
            insertQuest(conn, PLAYER, "2026-12-13", 1, 1, 3, "i_smith_iron", 5L, 5L, 250_000L, 600L, 1);
            // Today and 8-days-ago rows and ACTIVE rows are outside the entry contract.
            insertQuest(conn, PLAYER, DAY, 0, 0, 0, "b_miner_coal", 10L, 10L, 100_000L, 250L, 1);
            insertQuest(conn, PLAYER, "2026-12-11", 2, 2, 4, "e_alch_brew", 3L, 3L, 400_000L, 1_200L, 1);
            insertQuest(conn, PLAYER, "2026-12-18", 1, 1, 3, "i_smith_repair", 5L, 1L, 250_000L, 600L, 0);
        }
        LifeDataReader reader = new LifeDataReader(db);
        List<PlayerDataSnapshot.LifeHistoryEntry> entries =
                reader.readRecentHistoryEntries(PLAYER, DAY).orElseThrow();
        assertEquals(2, entries.size());
        assertEquals("2026-12-18", entries.get(0).dayKey());
        assertEquals("採掘師", entries.get(0).jobCatalogName());
        assertEquals("石の採掘", entries.get(0).templateCatalogName());
        assertEquals(PlayerDataSnapshot.LifeQuestStatus.CLAIMED, entries.get(0).status());
        assertEquals("2026-12-13", entries.get(1).dayKey());
        assertEquals("鉄の加工", entries.get(1).templateCatalogName());
        assertEquals(PlayerDataSnapshot.LifeQuestStatus.COMPLETED, entries.get(1).status());

        LifeDataReader missing = new LifeDataReader(dir.resolve("nope.db"));
        assertTrue(missing.readRecentHistoryEntries(PLAYER, DAY).isEmpty());
        assertTrue(reader.readRecentHistoryEntries(PLAYER, "2026-02-30").isEmpty());
        assertTrue(reader.readRecentHistoryEntries(null, DAY).isEmpty());
    }

    @Test
    void walDatabaseReadsWithoutModifyingMainFileOrCreatingSidecars(@TempDir Path dir)
            throws Exception {
        Path db = dir.resolve("life.db");
        Connection writer = connect(db);
        try {
            try (Statement st = writer.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
            }
            createSchema(writer);
            insertJob(writer, PLAYER, 0, 10, 100L);
            insertQuest(writer, PLAYER, "2026-12-18", 0, 0, 0, "b_miner_stone", 10L, 10L, 100_000L, 250L, 3);
            String hashBefore = sha256Hex(db);
            java.util.Set<String> filesBefore = fileNames(dir);

            // Production-like condition: the Life writer still holds the database open.
            LifeDataReader reader = new LifeDataReader(db);
            assertEquals(1, reader.readJobs(PLAYER).size());
            assertEquals(
                    1,
                    reader.readRecentHistoryEntries(PLAYER, DAY).orElseThrow().size());

            assertEquals(hashBefore, sha256Hex(db), "read-only open must not change the main file");
            assertEquals(filesBefore, fileNames(dir), "read-only open must not create sidecar files");
        } finally {
            writer.close();
        }
    }

    @Test
    void readsDoNotModifyTheDatabaseFile(@TempDir Path dir) throws Exception {
        Path db = createDb(dir.resolve("life.db"));
        try (Connection conn = connect(db)) {
            insertSet(conn, PLAYER, DAY, 0);
            insertQuest(conn, PLAYER, DAY, 0, 0, 0, "b_miner_coal", 10L, 3L, 100_000L, 250L, 0);
            insertJob(conn, PLAYER, 0, 10, 100L);
        }
        String before = sha256Hex(db);
        LifeDataReader reader = new LifeDataReader(db);
        reader.readJobs(PLAYER);
        reader.readDailyQuests(PLAYER, DAY);
        reader.readRecentHistory(PLAYER, DAY);
        assertEquals(before, sha256Hex(db));
    }

    private static Path createDb(Path db) throws Exception {
        Files.createDirectories(db.getParent());
        try (Connection conn = connect(db)) {
            createSchema(conn);
        }
        return db;
    }

    private static void createSchema(Connection conn) throws Exception {
        try (Statement st = conn.createStatement()) {
            st.execute(
                    "CREATE TABLE life_job_progress(player_uuid TEXT, job_id INTEGER, "
                            + "level INTEGER, xp_in_level INTEGER, total_xp INTEGER)");
            st.execute(
                    "CREATE TABLE life_daily_quest_sets(player_uuid TEXT, day_key TEXT, "
                            + "quarantined INTEGER)");
            st.execute(
                    "CREATE TABLE life_daily_quests(player_uuid TEXT, day_key TEXT, "
                            + "slot INTEGER, tier INTEGER, job_id INTEGER, "
                            + "initial_template_id TEXT, template_id TEXT, goal INTEGER, "
                            + "progress INTEGER, reward_minor INTEGER, reward_xp INTEGER, "
                            + "status INTEGER, quest_slot_version INTEGER)");
            st.execute(
                    "CREATE TABLE life_quest_claim_acceptances(player_uuid TEXT, day_key TEXT, "
                            + "slot INTEGER)");
        }
    }

    private static java.util.Set<String> fileNames(Path dir) throws Exception {
        java.util.Set<String> names = new java.util.HashSet<>();
        try (var stream = Files.list(dir)) {
            stream.forEach(path -> names.add(path.getFileName().toString()));
        }
        return names;
    }

    private static Connection connect(Path db) throws Exception {
        Class.forName("org.sqlite.JDBC");
        return DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
    }

    private static void insertJob(Connection conn, UUID player, int jobId, long level, long xp)
            throws Exception {
        try (var ps = conn.prepareStatement(
                "INSERT INTO life_job_progress VALUES(?,?,?,?,?)")) {
            ps.setString(1, player.toString());
            ps.setInt(2, jobId);
            ps.setLong(3, level);
            ps.setLong(4, xp);
            ps.setLong(5, xp);
            ps.executeUpdate();
        }
    }

    private static void insertSet(Connection conn, UUID player, String day, int quarantined)
            throws Exception {
        try (var ps = conn.prepareStatement(
                "INSERT INTO life_daily_quest_sets VALUES(?,?,?)")) {
            ps.setString(1, player.toString());
            ps.setString(2, day);
            ps.setInt(3, quarantined);
            ps.executeUpdate();
        }
    }

    private static void insertQuest(
            Connection conn,
            UUID player,
            String day,
            int slot,
            int tier,
            int jobId,
            String templateId,
            long goal,
            long progress,
            long rewardMinor,
            long rewardXp,
            int status)
            throws Exception {
        try (var ps = conn.prepareStatement(
                "INSERT INTO life_daily_quests VALUES(?,?,?,?,?,?,?,?,?,?,?,?,0)")) {
            ps.setString(1, player.toString());
            ps.setString(2, day);
            ps.setInt(3, slot);
            ps.setInt(4, tier);
            ps.setInt(5, jobId);
            ps.setString(6, templateId);
            ps.setString(7, templateId);
            ps.setLong(8, goal);
            ps.setLong(9, progress);
            ps.setLong(10, rewardMinor);
            ps.setLong(11, rewardXp);
            ps.setInt(12, status);
            ps.executeUpdate();
        }
    }

    private static void insertAcceptance(Connection conn, UUID player, String day, int slot)
            throws Exception {
        try (var ps = conn.prepareStatement(
                "INSERT INTO life_quest_claim_acceptances VALUES(?,?,?)")) {
            ps.setString(1, player.toString());
            ps.setString(2, day);
            ps.setInt(3, slot);
            ps.executeUpdate();
        }
    }

    private static String sha256Hex(Path file) throws Exception {
        byte[] digest =
                MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
        return HexFormat.of().formatHex(digest);
    }
}
