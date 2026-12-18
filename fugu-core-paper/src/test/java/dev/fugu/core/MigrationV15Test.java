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

/** V15 migration regression: fresh apply, V14 upgrade, unknown-version rejection, partial detection. */
class MigrationV15Test {
    @TempDir Path tempDir;

    @Test
    void freshDatabaseHasV15TablesHistoryAndColumns() throws Exception {
        Path db = tempDir.resolve("fresh.db");
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, MigrationRunner.MAX_SCHEMA_VERSION);
            assertEquals(16, maxVersion(core));
            assertEquals(
                    MigrationRunner.V15_DESCRIPTION,
                    scalar(core, "SELECT description FROM schema_history WHERE version = 15"));
            assertEquals(
                    List.of(
                            "claim_attempt_id", "entitlement_id", "player_id", "operation_id", "payload_sha256",
                            "before_save_gen", "expected_save_gen", "before_count", "delta_count", "min_after_count",
                            "expected_slot_deltas_json", "expected_slot_deltas_sha256", "restore_checkpoint_id",
                            "dataset_fingerprint_sha256", "intent_phase", "created_at_utc"),
                    columns(core, "claim_attempt_intents"));
            assertEquals(
                    List.of(
                            "encounter_id", "player_id", "trader_id", "npc_entity_uuid", "npc_reg_gen",
                            "connection_epoch", "request_fingerprint_sha256", "outcome", "recorded_at_utc"),
                    columns(core, "trader_npc_encounter_results"));
            assertEquals(
                    List.of("op_id", "entry_index", "entry_fingerprint_sha256", "recorded_at_utc"),
                    columns(core, "item_trade_log_dedup"));
        }
    }

    @Test
    void v14DatabaseUpgradesToV15() throws Exception {
        Path db = tempDir.resolve("upgrade.db");
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, maxVersion(core));
        }
        // Roll the file back to a V14-shaped state: no V15/V16 tables, no V15/V16 history rows.
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement st = c.createStatement()) {
            st.execute("DROP TABLE claim_attempt_intents");
            st.execute("DROP TABLE trader_npc_encounter_results");
            st.execute("DROP TABLE item_trade_log_dedup");
            st.execute("DROP TABLE player_directory");
            st.execute("DELETE FROM schema_history WHERE version = 15");
            st.execute("DELETE FROM schema_history WHERE version = 16");
        }
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, maxVersion(core));
            assertTrue(tableExists(core, "claim_attempt_intents"));
            assertTrue(tableExists(core, "trader_npc_encounter_results"));
            assertTrue(tableExists(core, "item_trade_log_dedup"));
            assertTrue(tableExists(core, "player_directory"));
        }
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

    @Test
    void v15HistoryDescriptionMismatchIsRejected() throws Exception {
        Path db = tempDir.resolve("mismatch.db");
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
    void partiallyAppliedV15IsRejected() throws Exception {
        Path db = tempDir.resolve("partial.db");
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, maxVersion(core));
        }
        // History claims V15 but a table is missing (partial application must never pass as success).
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement st = c.createStatement()) {
            st.execute("DROP TABLE item_trade_log_dedup");
        }
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> FuguCore.open(db));
        assertTrue(ex.getMessage().contains("item_trade_log_dedup"), ex.getMessage());
    }

    @Test
    void missingSchemaHistoryVersionIsRejected() throws Exception {
        Path db = tempDir.resolve("gap.db");
        try (FuguCore core = FuguCore.open(db)) {
            assertEquals(16, maxVersion(core));
        }
        // Delete a middle history row: MAX(version) still reports 16, but the applied set
        // {1..16} \ {7} is no longer contiguous and startup must fail closed.
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement st = c.createStatement()) {
            st.execute("DELETE FROM schema_history WHERE version = 7");
        }
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> FuguCore.open(db));
        assertTrue(ex.getMessage().contains("schema history missing version: 7"), ex.getMessage());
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
}
