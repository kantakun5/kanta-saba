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
import java.util.List;

public final class MigrationRunner {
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
                    new Migration(
                            15,
                            "V15__player_directory",
                            "/db/migration/V15__player_directory.sql"),
                    new Migration(16, "V16__pay", "/db/migration/V16__pay.sql"));

    private MigrationRunner() {}

    public static void migrate(Connection connection) {
        try {
            ensureHistory(connection);
            int current = currentVersion(connection);
            for (Migration migration : MIGRATIONS) {
                if (current < migration.version()) {
                    apply(connection, migration);
                    current = migration.version();
                }
            }
            if (current > MIGRATIONS.get(MIGRATIONS.size() - 1).version()) {
                throw new IllegalStateException("unknown schema version: " + current);
            }
        } catch (SQLException | IOException ex) {
            throw new IllegalStateException("migration failed", ex);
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
