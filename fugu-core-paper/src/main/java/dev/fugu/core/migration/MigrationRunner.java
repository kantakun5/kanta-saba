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
                    new Migration(13, "V13__trader_player_state", "/db/migration/V13__trader_player_state.sql"));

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

    /**
     * Splits SQLite DDL/DML scripts on top-level semicolons while preserving string literals,
     * quoted identifiers, line/block comments, and nested {@code BEGIN ... END} / {@code CASE ...
     * END} blocks inside {@code CREATE TRIGGER} bodies (BUG-139).
     */
    public static List<String> splitStatements(String sql) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        if (sql == null || sql.isEmpty()) {
            return out;
        }
        StringBuilder current = new StringBuilder();
        boolean inSingle = false;
        boolean inDouble = false;
        boolean inBacktick = false;
        boolean inBracket = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;
        StringBuilder word = new StringBuilder();
        TriggerTracker trigger = new TriggerTracker();
        int len = sql.length();
        for (int i = 0; i < len; i++) {
            char ch = sql.charAt(i);
            char next = i + 1 < len ? sql.charAt(i + 1) : '\0';
            if (inLineComment) {
                current.append(ch);
                if (ch == '\n') {
                    inLineComment = false;
                }
                continue;
            }
            if (inBlockComment) {
                current.append(ch);
                if (ch == '*' && next == '/') {
                    current.append(next);
                    i++;
                    inBlockComment = false;
                }
                continue;
            }
            if (inSingle) {
                current.append(ch);
                if (ch == '\'') {
                    if (next == '\'') {
                        current.append(next);
                        i++;
                    } else {
                        inSingle = false;
                    }
                }
                continue;
            }
            if (inDouble) {
                current.append(ch);
                if (ch == '"') {
                    if (next == '"') {
                        current.append(next);
                        i++;
                    } else {
                        inDouble = false;
                    }
                }
                continue;
            }
            if (inBacktick) {
                current.append(ch);
                if (ch == '`') {
                    if (next == '`') {
                        current.append(next);
                        i++;
                    } else {
                        inBacktick = false;
                    }
                }
                continue;
            }
            if (inBracket) {
                current.append(ch);
                if (ch == ']') {
                    inBracket = false;
                }
                continue;
            }
            if (ch == '-' && next == '-') {
                trigger.flushWord(word);
                current.append(ch).append(next);
                i++;
                inLineComment = true;
                continue;
            }
            if (ch == '/' && next == '*') {
                trigger.flushWord(word);
                current.append(ch).append(next);
                i++;
                inBlockComment = true;
                continue;
            }
            if (ch == '\'') {
                trigger.flushWord(word);
                inSingle = true;
                current.append(ch);
                continue;
            }
            if (ch == '"') {
                trigger.flushWord(word);
                inDouble = true;
                current.append(ch);
                continue;
            }
            if (ch == '`') {
                trigger.flushWord(word);
                inBacktick = true;
                current.append(ch);
                continue;
            }
            if (ch == '[') {
                trigger.flushWord(word);
                inBracket = true;
                current.append(ch);
                continue;
            }
            if (Character.isLetterOrDigit(ch) || ch == '_') {
                word.append(ch);
            } else {
                trigger.flushWord(word);
            }
            if (ch == ';' && !trigger.inTriggerBody()) {
                String stmt = stripLeadingComments(current.toString()).trim();
                if (!stmt.isEmpty()) {
                    out.add(stmt);
                }
                current.setLength(0);
                trigger.resetStatement();
            } else {
                current.append(ch);
            }
        }
        trigger.flushWord(word);
        String tail = stripLeadingComments(current.toString()).trim();
        if (!tail.isEmpty()) {
            out.add(tail);
        }
        return out;
    }

    private static final class TriggerTracker {
        private boolean sawCreate;
        private boolean sawTrigger;
        private int depth;

        void flushWord(StringBuilder word) {
            if (word.length() == 0) {
                return;
            }
            String token = word.toString().toUpperCase(java.util.Locale.ROOT);
            word.setLength(0);
            if (depth == 0) {
                if ("CREATE".equals(token)) {
                    sawCreate = true;
                    sawTrigger = false;
                } else if (sawCreate && !sawTrigger) {
                    if ("TRIGGER".equals(token)) {
                        sawTrigger = true;
                    } else if (!"TEMP".equals(token) && !"TEMPORARY".equals(token)) {
                        sawCreate = false;
                    }
                } else if (sawTrigger && "BEGIN".equals(token)) {
                    depth = 1;
                }
                return;
            }
            if ("BEGIN".equals(token) || "CASE".equals(token)) {
                depth++;
            } else if ("END".equals(token)) {
                depth--;
            }
        }

        boolean inTriggerBody() {
            return depth > 0;
        }

        void resetStatement() {
            sawCreate = false;
            sawTrigger = false;
            depth = 0;
        }
    }

    private static String stripLeadingComments(String s) {
        int i = 0;
        int len = s.length();
        while (i < len) {
            while (i < len && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
            if (i + 1 < len && s.charAt(i) == '-' && s.charAt(i + 1) == '-') {
                i += 2;
                while (i < len && s.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (i + 1 < len && s.charAt(i) == '/' && s.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < len && !(s.charAt(i) == '*' && s.charAt(i + 1) == '/')) {
                    i++;
                }
                i = Math.min(len, i + 2);
                continue;
            }
            break;
        }
        return s.substring(i);
    }

    private record Migration(int version, String description, String resourcePath) {}
}
