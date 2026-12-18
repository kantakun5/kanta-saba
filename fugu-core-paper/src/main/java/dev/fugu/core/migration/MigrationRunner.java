package dev.fugu.core.migration;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class MigrationRunner {
    /** Highest schema version this JAR knows; a newer DB (e.g. V16 DB opened by an old V15 JAR) is rejected. */
    public static final int MAX_SCHEMA_VERSION = 16;

    public static final String V15_DESCRIPTION = "V15__b238_claim_intent_and_npc_encounter";

    public static final String V16_DESCRIPTION = "V16__player_directory";

    private static final List<Migration> MIGRATIONS =
            List.of(
                    new Migration(1, "V1__init", "/db/migration/V1__init.sql"),
                    new Migration(2, "V2__trade_holds", "/db/migration/V2__trade_holds.sql"),
                    new Migration(3, "V3__price_oracle", "/db/migration/V3__price_oracle.sql"),
                    new Migration(4, "V4__login_reward_claims", "/db/migration/V4__login_reward_claims.sql"),
                    new Migration(5, "V5__login_reward_milestones", "/db/migration/V5__login_reward_milestones.sql"),
                    new Migration(6, "V6__online_bonus", "/db/migration/V6__online_bonus.sql"),
                    new Migration(7, "V7__daily_challenge", "/db/migration/V7__daily_challenge.sql"),
                    new Migration(8, "V8__server_day", "/db/migration/V8__server_day.sql"),
                    new Migration(9, "V9__item_trade_log", "/db/migration/V9__item_trade_log.sql"),
                    new Migration(10, "V10__item_holdings", "/db/migration/V10__item_holdings.sql"),
                    new Migration(11, "V11__jobs_daily_income", "/db/migration/V11__jobs_daily_income.sql"),
                    new Migration(12, "V12__price_oracle_jev", "/db/migration/V12__price_oracle_jev.sql"),
                    new Migration(13, "V13__trader_player_state", "/db/migration/V13__trader_player_state.sql"),
                    new Migration(
                            14,
                            "V14__trader_unlock_and_stock",
                            "/db/migration/V14__trader_unlock_and_stock.sql"),
                    new Migration(15, V15_DESCRIPTION, "/db/migration/V15__b238_claim_intent_and_npc_encounter.sql"),
                    new Migration(16, V16_DESCRIPTION, "/db/migration/V16__player_directory.sql"));

    private MigrationRunner() {}

    /**
     * Applies every missing migration in order. In production this runs inside the single-writer
     * {@code BEGIN IMMEDIATE} transaction ({@code FuguCore} via {@code SingleWriterSqliteEngine}), so
     * the V15 DDL (three tables) and its {@code schema_history} row commit atomically — a partial
     * application rolls back whole and is never treated as success. A DB whose schema version is
     * newer than this JAR understands (e.g. a V16 DB opened by an old V15 JAR) is structurally
     * rejected before anything is applied, and a V15 history row that does not exactly match the
     * expected description, or a DB missing any of the three V15 tables/columns, fails closed.
     * The same fail-closed rules apply to V16 ({@code player_directory} table/columns/index and its
     * exact history description) without weakening any V15 check.
     */
    public static void migrate(Connection connection) {
        try {
            ensureHistory(connection);
            int current = currentVersion(connection);
            if (current > MAX_SCHEMA_VERSION) {
                throw new IllegalStateException("unknown schema version: " + current);
            }
            verifyHistoryDescriptions(connection, current);
            for (Migration migration : MIGRATIONS) {
                if (current < migration.version()) {
                    apply(connection, migration);
                    current = migration.version();
                }
            }
            if (current > MAX_SCHEMA_VERSION) {
                throw new IllegalStateException("unknown schema version: " + current);
            }
            verifyV15Structure(connection);
            verifyV16Structure(connection);
        } catch (SQLException | IOException ex) {
            throw new IllegalStateException("migration failed", ex);
        }
    }

    /**
     * Exact {@code schema_history} description check for every applied known version (collision
     * guard), plus contiguity: the applied set must be exactly {@code {1..current}}. A gap (e.g.
     * version 14 present but 13 deleted) means the history was tampered with or partially rolled
     * back, so startup fails closed instead of trusting {@code MAX(version)} alone.
     */
    private static void verifyHistoryDescriptions(Connection connection, int current) throws SQLException {
        if (current <= 0) {
            return;
        }
        Set<Integer> seen = new HashSet<>();
        try (PreparedStatement ps =
                connection.prepareStatement("SELECT version, description FROM schema_history WHERE version > 0")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int version = rs.getInt(1);
                    String description = rs.getString(2);
                    if (version > MAX_SCHEMA_VERSION) {
                        throw new IllegalStateException("unknown schema version: " + version);
                    }
                    if (version < 1) {
                        throw new IllegalStateException("invalid schema history version: " + version);
                    }
                    seen.add(version);
                    String expected = MIGRATIONS.get(version - 1).description();
                    if (!expected.equals(description)) {
                        throw new IllegalStateException(
                                "schema history mismatch for version " + version + ": expected " + expected
                                        + " but found " + description);
                    }
                }
            }
        }
        for (int version = 1; version <= current; version++) {
            if (!seen.contains(version)) {
                throw new IllegalStateException(
                        "schema history missing version: " + version
                                + " (expected contiguous 1.." + current + ")");
            }
        }
    }

    /** V15 must be fully present: history (15, exact description) plus all three tables and required columns. */
    private static void verifyV15Structure(Connection connection) throws SQLException {
        int current = currentVersion(connection);
        if (current < 15) {
            return;
        }
        try (PreparedStatement ps =
                connection.prepareStatement("SELECT description FROM schema_history WHERE version = 15")) {
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !V15_DESCRIPTION.equals(rs.getString(1))) {
                    throw new IllegalStateException("schema history mismatch for version 15");
                }
            }
        }
        requireTableColumns(
                connection,
                "claim_attempt_intents",
                List.of(
                        "claim_attempt_id", "entitlement_id", "player_id", "operation_id", "payload_sha256",
                        "before_save_gen", "expected_save_gen", "before_count", "delta_count", "min_after_count",
                        "expected_slot_deltas_json", "expected_slot_deltas_sha256", "restore_checkpoint_id",
                        "dataset_fingerprint_sha256", "intent_phase", "created_at_utc"));
        requireTableColumns(
                connection,
                "trader_npc_encounter_results",
                List.of(
                        "encounter_id", "player_id", "trader_id", "npc_entity_uuid", "npc_reg_gen",
                        "connection_epoch", "request_fingerprint_sha256", "outcome", "recorded_at_utc"));
        requireTableColumns(
                connection,
                "item_trade_log_dedup",
                List.of("op_id", "entry_index", "entry_fingerprint_sha256", "recorded_at_utc"));
    }

    /**
     * V16 must be fully present: history (16, exact description) plus table, columns, the
     * {@code player_uuid} primary key, and the {@code idx_player_directory_name} index targeting
     * {@code name_lower}.
     */
    private static void verifyV16Structure(Connection connection) throws SQLException {
        int current = currentVersion(connection);
        if (current < 16) {
            return;
        }
        try (PreparedStatement ps =
                connection.prepareStatement("SELECT description FROM schema_history WHERE version = 16")) {
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !V16_DESCRIPTION.equals(rs.getString(1))) {
                    throw new IllegalStateException("schema history mismatch for version 16");
                }
            }
        }
        requireTableColumns(
                connection,
                "player_directory",
                List.of(
                        "player_uuid", "current_name", "name_lower", "first_seen_utc", "last_seen_utc",
                        "updated_utc"),
                "V16");
        requireV16PlayerDirectoryPrimaryKey(connection);
        requireV16PlayerDirectoryNameIndex(connection);
    }

    /** The V16 table must be keyed by {@code player_uuid} alone (its PRIMARY KEY). */
    private static void requireV16PlayerDirectoryPrimaryKey(Connection connection) throws SQLException {
        List<String> pkColumns = new java.util.ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(player_directory)")) {
            while (rs.next()) {
                if (rs.getInt("pk") > 0) {
                    pkColumns.add(rs.getString("name"));
                }
            }
        }
        if (!pkColumns.equals(List.of("player_uuid"))) {
            throw new IllegalStateException(
                    "V16 player_directory primary key mismatch: expected [player_uuid] but found "
                            + pkColumns
                            + " (partial migration?)");
        }
    }

    /**
     * {@code idx_player_directory_name} must exist on {@code player_directory} and target exactly
     * the {@code name_lower} column. Existence alone is not enough: an index of the same name over
     * the wrong column would silently break prefix search ordering guarantees.
     */
    private static void requireV16PlayerDirectoryNameIndex(Connection connection) throws SQLException {
        boolean present = false;
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA index_list(player_directory)")) {
            while (rs.next()) {
                if ("idx_player_directory_name".equals(rs.getString("name"))) {
                    present = true;
                    break;
                }
            }
        }
        if (!present) {
            throw new IllegalStateException(
                    "V16 index idx_player_directory_name missing (partial migration?)");
        }
        List<String> indexColumns = new java.util.ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA index_info(idx_player_directory_name)")) {
            while (rs.next()) {
                indexColumns.add(rs.getString("name"));
            }
        }
        if (!indexColumns.equals(List.of("name_lower"))) {
            throw new IllegalStateException(
                    "V16 index idx_player_directory_name does not target player_directory.name_lower: columns="
                            + indexColumns
                            + " (partial migration?)");
        }
    }

    private static void requireTableColumns(Connection connection, String table, List<String> required)
            throws SQLException {
        requireTableColumns(connection, table, required, "V15");
    }

    private static void requireTableColumns(
            Connection connection, String table, List<String> required, String label) throws SQLException {
        java.util.Set<String> present = new java.util.LinkedHashSet<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                present.add(rs.getString("name"));
            }
        }
        if (!present.containsAll(required)) {
            throw new IllegalStateException(
                    label + " table " + table + " missing or incomplete (partial migration?): present=" + present);
        }
    }

    private static void ensureHistory(Connection connection) throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.execute(
                    """
                    CREATE TABLE IF NOT EXISTS schema_history (
                      version INTEGER NOT NULL PRIMARY KEY,
                      description TEXT NOT NULL,
                      applied_at_utc TEXT NOT NULL
                    ) STRICT
                    """);
        }
    }

    private static int currentVersion(Connection connection) throws SQLException {
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT COALESCE(MAX(version), 0) FROM schema_history")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static void apply(Connection connection, Migration migration) throws SQLException, IOException {
        String sql = readResource(migration.resourcePath());
        for (String statement : splitStatements(sql)) {
            String trimmed = statement.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (migration.version() == 1
                    && trimmed.regionMatches(
                            true, 0, "CREATE TABLE schema_history", 0, "CREATE TABLE schema_history".length())) {
                continue;
            }
            try (Statement st = connection.createStatement()) {
                st.execute(trimmed);
            }
        }
        try (PreparedStatement ps =
                connection.prepareStatement(
                        "INSERT INTO schema_history(version, description, applied_at_utc) VALUES (?, ?, ?)")) {
            ps.setInt(1, migration.version());
            ps.setString(2, migration.description());
            ps.setString(3, Instant.now().toString());
            ps.executeUpdate();
        }
    }

    private static String readResource(String path) throws IOException {
        try (InputStream in = MigrationRunner.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IOException("missing migration resource: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String[] splitStatements(String sql) {
        return sql.split(";");
    }

    private record Migration(int version, String description, String resourcePath) {}
}
