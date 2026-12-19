package dev.fugu.chatai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Synthetic-fixture tests for {@link CookingDataReader}; never touches real data. */
final class CookingDataReaderTest {

    @TempDir Path tempDir;

    private static String sha256(Path file) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
        StringBuilder out = new StringBuilder();
        for (byte b : digest) {
            out.append(String.format("%02x", b));
        }
        return out.toString();
    }

    private Path createDb(UUID player, UUID other, boolean withJournalColumns) throws Exception {
        Path db = tempDir.resolve("cooking.db");
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
                Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE cook_dex(
                      player_uuid TEXT NOT NULL, dish_id TEXT NOT NULL,
                      best_stars INTEGER NOT NULL, cook_count INTEGER NOT NULL,
                      first_cooked_at INTEGER NOT NULL,
                      PRIMARY KEY(player_uuid, dish_id))
                    """);
            if (withJournalColumns) {
                st.execute("""
                        CREATE TABLE cook_profile(
                          player_uuid TEXT PRIMARY KEY, xp INTEGER NOT NULL,
                          rank_level INTEGER NOT NULL, minigame_enabled INTEGER NOT NULL,
                          claimed_milestones TEXT NOT NULL, title TEXT NOT NULL,
                          daily_bonus_day TEXT NOT NULL, updated_at INTEGER NOT NULL,
                          three_star_cooks INTEGER NOT NULL DEFAULT 0,
                          feast_guests_served INTEGER NOT NULL DEFAULT 0,
                          mastered_stations TEXT NOT NULL DEFAULT '')
                        """);
            } else {
                // Pre-B-185-v2 profile schema: no three_star / feast columns.
                st.execute("""
                        CREATE TABLE cook_profile(
                          player_uuid TEXT PRIMARY KEY, xp INTEGER NOT NULL,
                          rank_level INTEGER NOT NULL, minigame_enabled INTEGER NOT NULL,
                          claimed_milestones TEXT NOT NULL, title TEXT NOT NULL,
                          daily_bonus_day TEXT NOT NULL, updated_at INTEGER NOT NULL)
                        """);
            }
            st.execute("INSERT INTO cook_dex VALUES ('" + player + "', 'fugu_sashimi', 3, 5, 1)");
            st.execute("INSERT INTO cook_dex VALUES ('" + player + "', 'kaisendon', 2, 2, 1)");
            // AI-generated dish ids are not part of the 40-dish standard dex.
            st.execute("INSERT INTO cook_dex VALUES ('" + player + "', 'ai_dish_generated_1', 3, 1, 1)");
            st.execute("INSERT INTO cook_dex VALUES ('" + other + "', 'fugu_sashimi', 3, 9, 1)");
        }
        return db;
    }

    @Test
    void readsStandardDexAndProfileForAskingPlayer() throws Exception {
        UUID player = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        Path db = createDb(player, other, true);
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
                Statement st = conn.createStatement()) {
            st.execute("INSERT INTO cook_profile(player_uuid, xp, rank_level, minigame_enabled,"
                    + " claimed_milestones, title, daily_bonus_day, updated_at,"
                    + " three_star_cooks, feast_guests_served)"
                    + " VALUES ('" + player + "', 12345, 7, 1, '', 'free-form-title', '', 1, 3, 42)");
            st.execute("INSERT INTO cook_profile(player_uuid, xp, rank_level, minigame_enabled,"
                    + " claimed_milestones, title, daily_bonus_day, updated_at,"
                    + " three_star_cooks, feast_guests_served)"
                    + " VALUES ('" + other + "', 999999, 9, 1, '', 'other', '', 1, 99, 99)");
        }
        String before = sha256(db);

        Optional<PlayerDataSnapshot.CookingSummary> result = new CookingDataReader(db).read(player);

        assertTrue(result.isPresent());
        PlayerDataSnapshot.CookingSummary summary = result.get();
        assertEquals(2, summary.dexOwned());
        assertEquals(40, summary.dexTotal());
        assertEquals(12345L, summary.profileXp());
        assertEquals(7, summary.chefRankLevel());
        assertEquals(3, summary.threeStarCooks());
        assertEquals(42L, summary.feastGuestsServed());
        assertEquals(before, sha256(db), "read-only open must not modify the source file");
        try (var stream = Files.list(tempDir)) {
            List<String> names = stream.map(p -> p.getFileName().toString()).collect(Collectors.toList());
            assertEquals(List.of("cooking.db"), names, "no sidecar files may be created");
        }
    }

    @Test
    void legacyProfileWithoutJournalColumnsReportsZeroCounters() throws Exception {
        UUID player = UUID.randomUUID();
        Path db = createDb(player, UUID.randomUUID(), false);
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
                Statement st = conn.createStatement()) {
            st.execute("INSERT INTO cook_profile(player_uuid, xp, rank_level, minigame_enabled,"
                    + " claimed_milestones, title, daily_bonus_day, updated_at)"
                    + " VALUES ('" + player + "', 500, 4, 1, '', '', '', 1)");
        }
        Optional<PlayerDataSnapshot.CookingSummary> result = new CookingDataReader(db).read(player);
        assertTrue(result.isPresent());
        assertEquals(500L, result.get().profileXp());
        assertEquals(4, result.get().chefRankLevel());
        assertEquals(0, result.get().threeStarCooks());
        assertEquals(0L, result.get().feastGuestsServed());
    }

    @Test
    void absentProfileUsesCookingStoreDefaultsAndNegativesClamp() throws Exception {
        UUID player = UUID.randomUUID();
        Path db = createDb(player, UUID.randomUUID(), true);
        // No cook_profile row: mirror the store insert defaults (xp 0, rank 1).
        Optional<PlayerDataSnapshot.CookingSummary> result = new CookingDataReader(db).read(player);
        assertTrue(result.isPresent());
        assertEquals(0L, result.get().profileXp());
        assertEquals(1, result.get().chefRankLevel());

        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
                Statement st = conn.createStatement()) {
            st.execute("INSERT INTO cook_profile(player_uuid, xp, rank_level, minigame_enabled,"
                    + " claimed_milestones, title, daily_bonus_day, updated_at,"
                    + " three_star_cooks, feast_guests_served)"
                    + " VALUES ('" + player + "', -50, -2, 1, '', '', '', 1, -1, -9)");
        }
        result = new CookingDataReader(db).read(player);
        assertTrue(result.isPresent());
        assertEquals(0L, result.get().profileXp());
        assertEquals(0, result.get().chefRankLevel());
        assertEquals(0, result.get().threeStarCooks());
        assertEquals(0L, result.get().feastGuestsServed());
    }

    @Test
    void missingCorruptAndNullInputsYieldEmptyWithoutThrowing() throws Exception {
        UUID player = UUID.randomUUID();
        assertTrue(new CookingDataReader(tempDir.resolve("missing.db")).read(player).isEmpty());
        Path corrupt = tempDir.resolve("corrupt.db");
        Files.writeString(corrupt, "not sqlite at all");
        assertTrue(new CookingDataReader(corrupt).read(player).isEmpty());
        Path db = createDb(player, UUID.randomUUID(), true);
        assertTrue(new CookingDataReader(db).read(null).isEmpty());
        assertTrue(new CookingDataReader(null).read(player).isEmpty());
    }
}
