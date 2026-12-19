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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Synthetic-fixture tests for {@link FishingDataReader}; never touches real data. */
final class FishingDataReaderTest {

    @TempDir Path tempDir;

    private static String sha256(Path file) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
        StringBuilder out = new StringBuilder();
        for (byte b : digest) {
            out.append(String.format("%02x", b));
        }
        return out.toString();
    }

    private Path createDb(UUID player, UUID other) throws Exception {
        Path db = tempDir.resolve("fishing.db");
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
                Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE fish_dex (
                      player_uuid TEXT NOT NULL, fish_id TEXT NOT NULL,
                      caught_count INTEGER NOT NULL, best_size_cm REAL NOT NULL,
                      best_weight_kg REAL NOT NULL, first_caught_at INTEGER NOT NULL,
                      last_caught_at INTEGER NOT NULL,
                      PRIMARY KEY (player_uuid, fish_id))
                    """);
            st.execute("""
                    CREATE TABLE tourney_history (
                      id INTEGER PRIMARY KEY AUTOINCREMENT, started_at INTEGER NOT NULL,
                      ended_at INTEGER NOT NULL, mode TEXT NOT NULL, target_fish_id TEXT,
                      winner_uuid TEXT, winner_name TEXT, winner_score REAL NOT NULL,
                      participants_count INTEGER NOT NULL)
                    """);
            st.execute("INSERT INTO fish_dex VALUES ('" + player + "', 'funa', 3, 10.5, 0.4, 1, 2)");
            st.execute("INSERT INTO fish_dex VALUES ('" + player + "', 'kuromaguro', 1, 120.25, 45.5, 1, 2)");
            // Unknown (non-catalog) id: counts as owned/best but must land in the fixed bucket.
            st.execute("INSERT INTO fish_dex VALUES ('" + player + "', 'mystery_fish_x', 9, 999.0, 888.0, 1, 2)");
            st.execute("INSERT INTO fish_dex VALUES ('" + other + "', 'funa', 100, 5000.0, 5000.0, 1, 2)");
            st.execute("INSERT INTO tourney_history(started_at, ended_at, mode, target_fish_id,"
                    + " winner_uuid, winner_name, winner_score, participants_count)"
                    + " VALUES (1, 2, 'size', 'funa', '" + player + "', 'winner', 1.0, 3)");
            st.execute("INSERT INTO tourney_history(started_at, ended_at, mode, target_fish_id,"
                    + " winner_uuid, winner_name, winner_score, participants_count)"
                    + " VALUES (1, 2, 'size', 'funa', '" + player + "', 'winner', 1.0, 3)");
            st.execute("INSERT INTO tourney_history(started_at, ended_at, mode, target_fish_id,"
                    + " winner_uuid, winner_name, winner_score, participants_count)"
                    + " VALUES (1, 2, 'size', 'funa', '" + other + "', 'someoneelse', 1.0, 3)");
        }
        return db;
    }

    @Test
    void readsDexRaritiesRecordsAndTournamentWinsOnlyForAskingPlayer() throws Exception {
        UUID player = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        Path db = createDb(player, other);
        String before = sha256(db);

        Optional<PlayerDataSnapshot.FishingSummary> result =
                new FishingDataReader(db).read(player);

        assertTrue(result.isPresent());
        PlayerDataSnapshot.FishingSummary summary = result.get();
        assertEquals(3, summary.dexOwned());
        assertEquals(67, summary.dexTotal());
        assertEquals(Map.of("コモン", 1, "レア", 1, "不明", 1), summary.rarityCatalogCounts());
        assertEquals(999.0, summary.bestSizeCm(), 0.0001d);
        assertEquals(888.0, summary.bestWeightKg(), 0.0001d);
        assertEquals(2, summary.tournamentWins());
        assertEquals(before, sha256(db), "read-only open must not modify the source file");
        try (var stream = Files.list(tempDir)) {
            List<String> names = stream.map(p -> p.getFileName().toString()).collect(Collectors.toList());
            assertEquals(List.of("fishing.db"), names, "no -wal/-shm/-journal sidecars may be created");
        }
    }

    @Test
    void emptyDexYieldsPresentZeroSummary() throws Exception {
        UUID player = UUID.randomUUID();
        Path db = tempDir.resolve("fishing.db");
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
                Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE fish_dex (player_uuid TEXT, fish_id TEXT, caught_count INTEGER,"
                    + " best_size_cm REAL, best_weight_kg REAL, first_caught_at INTEGER, last_caught_at INTEGER)");
            st.execute("CREATE TABLE tourney_history (id INTEGER PRIMARY KEY, winner_uuid TEXT)");
        }
        Optional<PlayerDataSnapshot.FishingSummary> result = new FishingDataReader(db).read(player);
        assertTrue(result.isPresent());
        assertEquals(0, result.get().dexOwned());
        assertEquals(67, result.get().dexTotal());
        assertTrue(result.get().rarityCatalogCounts().isEmpty());
        assertEquals(0.0d, result.get().bestSizeCm(), 0.0d);
        assertEquals(0, result.get().tournamentWins());
    }

    @Test
    void missingCorruptAndNullInputsYieldEmptyWithoutThrowing() throws Exception {
        UUID player = UUID.randomUUID();
        assertTrue(new FishingDataReader(tempDir.resolve("missing.db")).read(player).isEmpty());

        Path corrupt = tempDir.resolve("corrupt.db");
        Files.writeString(corrupt, "this is not a sqlite database");
        assertTrue(new FishingDataReader(corrupt).read(player).isEmpty());

        Path db = createDb(player, UUID.randomUUID());
        assertTrue(new FishingDataReader(db).read(null).isEmpty());
        assertTrue(new FishingDataReader(null).read(player).isEmpty());
    }
}
