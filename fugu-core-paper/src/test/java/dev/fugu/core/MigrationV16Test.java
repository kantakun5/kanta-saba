package dev.fugu.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.core.migration.MigrationRunner;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * V16 migration regression (B-215R): fresh apply on top of the intact V15 (B-238) contract,
 * V15 upgrade, idempotency, exact-history/structure rejection, and unknown-version rejection.
 */
class MigrationV16Test {
    @TempDir Path tempDir;

    @Test
    void freshDatabaseHasV16TableHistoryIndexAndKeepsV15Contract() throws Exception {
        Path db = tempDir.resolve("fresh.db");
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, MigrationRunner.MAX_SCHEMA_VERSION);
            assertEquals(16, maxVersion(core));
            assertEquals(
                    MigrationRunner.V16_DESCRIPTION,
                    scalar(core, "SELECT description FROM schema_history WHERE version = 16"));
            assertEquals("V16__player_directory", MigrationRunner.V16_DESCRIPTION);
            // The B-238 V15 contract is unchanged underneath V16.
            assertEquals(
                    MigrationRunner.V15_DESCRIPTION,
                    scalar(core, "SELECT description FROM schema_history WHERE version = 15"));
            assertEquals(
                    List.of(
                            "player_uuid", "current_name", "name_lower", "first_seen_utc", "last_seen_utc",
                            "updated_utc"),
                    columns(core, "player_directory"));
            assertTrue(indexExists(core, "idx_player_directory_name"));
            assertEquals(0, core.playerDirectory().indexedCount());
        }
    }

    @Test
    void v15DatabaseUpgradesToV16AndReopenIsIdempotent() throws Exception {
        Path db = tempDir.resolve("upgrade.db");
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, maxVersion(core));
        }
        // Roll the file back to a V15-shaped state: no player_directory, no V16 history row.
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement st = c.createStatement()) {
            st.execute("DROP TABLE player_directory");
            st.execute("DELETE FROM schema_history WHERE version = 16");
        }
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, maxVersion(core));
            assertTrue(tableExists(core, "player_directory"));
            assertTrue(indexExists(core, "idx_player_directory_name"));
            // V15 tables survive the V16 promotion untouched.
            assertTrue(tableExists(core, "claim_attempt_intents"));
            assertTrue(tableExists(core, "trader_npc_encounter_results"));
            assertTrue(tableExists(core, "item_trade_log_dedup"));
            assertEquals(0, core.playerDirectory().indexedCount());
            assertEquals(
                    1L,
                    scalarLong(core, "SELECT COUNT(*) FROM schema_history WHERE version = 16"));
        }
        // Reopening an already-V16 database applies nothing twice.
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, maxVersion(core));
            assertEquals(
                    1L,
                    scalarLong(core, "SELECT COUNT(*) FROM schema_history WHERE version = 16"));
            assertEquals(0, core.playerDirectory().indexedCount());
        }
    }

    @Test
    void v16HistoryDescriptionMismatchIsRejected() throws Exception {
        Path db = tempDir.resolve("mismatch16.db");
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, maxVersion(core));
        }
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement st = c.createStatement()) {
            st.execute("UPDATE schema_history SET description = 'V16__something_else' WHERE version = 16");
        }
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> FuguCore.open(db));
        assertTrue(ex.getMessage().contains("schema history mismatch"), ex.getMessage());
    }

    @Test
    void v15HistoryDescriptionMismatchIsStillRejected() throws Exception {
        Path db = tempDir.resolve("mismatch15.db");
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, maxVersion(core));
        }
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement st = c.createStatement()) {
            st.execute("UPDATE schema_history SET description = 'V15__something_else' WHERE version = 15");
        }
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> FuguCore.open(db));
        assertTrue(ex.getMessage().contains("schema history mismatch"), ex.getMessage());
    }

    @Test
    void partiallyAppliedV16MissingTableIsRejected() throws Exception {
        Path db = tempDir.resolve("partial.db");
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, maxVersion(core));
        }
        // History claims V16 but the table is gone (partial application must never pass as success).
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement st = c.createStatement()) {
            st.execute("DROP TABLE player_directory");
        }
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> FuguCore.open(db));
        assertTrue(ex.getMessage().contains("player_directory"), ex.getMessage());
    }

    @Test
    void v16MissingIndexIsRejected() throws Exception {
        Path db = tempDir.resolve("missing-index.db");
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, maxVersion(core));
        }
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement st = c.createStatement()) {
            st.execute("DROP INDEX idx_player_directory_name");
        }
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> FuguCore.open(db));
        assertTrue(ex.getMessage().contains("idx_player_directory_name"), ex.getMessage());
    }

    @Test
    void v16IndexTargetingWrongColumnIsRejected() throws Exception {
        Path db = tempDir.resolve("wrong-index-target.db");
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, maxVersion(core));
        }
        // Same index name, wrong target column: existence alone must not pass verification.
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement st = c.createStatement()) {
            st.execute("DROP INDEX idx_player_directory_name");
            st.execute("CREATE INDEX idx_player_directory_name ON player_directory(current_name)");
        }
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> FuguCore.open(db));
        assertTrue(ex.getMessage().contains("idx_player_directory_name"), ex.getMessage());
        assertTrue(ex.getMessage().contains("name_lower"), ex.getMessage());
    }

    @Test
    void v16MissingPrimaryKeyIsRejected() throws Exception {
        Path db = tempDir.resolve("missing-pk.db");
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, maxVersion(core));
        }
        // Recreate the table with identical columns/checks/index but no PRIMARY KEY on player_uuid.
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement st = c.createStatement()) {
            st.execute("DROP TABLE player_directory");
            st.execute(
                    """
                    CREATE TABLE player_directory (
                      player_uuid TEXT NOT NULL,
                      current_name TEXT NOT NULL,
                      name_lower TEXT NOT NULL,
                      first_seen_utc INTEGER NOT NULL CHECK (first_seen_utc > 0),
                      last_seen_utc INTEGER NOT NULL CHECK (last_seen_utc > 0),
                      updated_utc INTEGER NOT NULL CHECK (updated_utc > 0)
                    ) STRICT
                    """);
            st.execute("CREATE INDEX idx_player_directory_name ON player_directory(name_lower)");
        }
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> FuguCore.open(db));
        assertTrue(ex.getMessage().contains("player_directory"), ex.getMessage());
        assertTrue(ex.getMessage().contains("primary key"), ex.getMessage());
    }

    @Test
    void newerUnknownSchemaVersionIsRejected() throws Exception {
        Path db = tempDir.resolve("future.db");
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, maxVersion(core));
        }
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement st = c.createStatement()) {
            st.execute("INSERT INTO schema_history(version, description, applied_at_utc) VALUES (17, 'V17__future', '2026-01-01T00:00:00Z')");
        }
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> FuguCore.open(db));
        assertTrue(ex.getMessage().contains("unknown schema version: 17"), ex.getMessage());
    }

    private static int maxVersion(FuguCore core) throws Exception {
        return core.engine().submitAndJoin(() -> {
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs = st.executeQuery("SELECT COALESCE(MAX(version), 0) FROM schema_history")) {
                rs.next();
                return rs.getInt(1);
            }
        });
    }

    private static String scalar(FuguCore core, String sql) throws Exception {
        return core.engine().submitAndJoin(() -> {
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getString(1) : null;
            }
        });
    }

    private static long scalarLong(FuguCore core, String sql) throws Exception {
        return core.engine().submitAndJoin(() -> {
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        });
    }

    private static List<String> columns(FuguCore core, String table) throws Exception {
        return core.engine().submitAndJoin(() -> {
            List<String> out = new ArrayList<>();
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs = st.executeQuery("PRAGMA table_info(" + table + ")")) {
                while (rs.next()) {
                    out.add(rs.getString("name"));
                }
            }
            return out;
        });
    }

    private static boolean tableExists(FuguCore core, String table) throws Exception {
        return core.engine().submitAndJoin(() -> {
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT 1 FROM sqlite_master WHERE type='table' AND name = '" + table + "'")) {
                return rs.next();
            }
        });
    }

    private static boolean indexExists(FuguCore core, String index) throws Exception {
        return core.engine().submitAndJoin(() -> {
            try (Statement st = core.engine().connection().createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT 1 FROM sqlite_master WHERE type='index' AND name = '" + index + "'")) {
                return rs.next();
            }
        });
    }
}
