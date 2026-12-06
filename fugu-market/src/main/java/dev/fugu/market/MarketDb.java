package dev.fugu.market;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import java.util.Properties;

/**
 * Single-connection SQLite wrapper for {@code plugins/FuguMarket/market.db}.
 * Enforces WAL, synchronous=FULL, foreign_keys=ON, busy_timeout=5000, and schema versioning.
 */
public final class MarketDb implements AutoCloseable {
    public static final int SCHEMA_VERSION = 4;

    private static final String[] SCHEMA_V1_DDL = {
        "CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)",
        """
        CREATE TABLE instruments(
          id TEXT PRIMARY KEY, idx INTEGER NOT NULL, day_open INTEGER NOT NULL, day_key TEXT NOT NULL,
          generation INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL, quoted_at_ms INTEGER NOT NULL,
          rate_scaled INTEGER NOT NULL, anchor_rate_scaled INTEGER NOT NULL, admin_baseline INTEGER NOT NULL,
          admin INTEGER NOT NULL, halted INTEGER NOT NULL, fx_halted_at_ms INTEGER NOT NULL,
          band_halt_until_ms INTEGER NOT NULL, official_text TEXT NOT NULL, last_real_token TEXT NOT NULL,
          last_real_scaled INTEGER NOT NULL, last_real_quoted_at INTEGER NOT NULL,
          last_real_obs_date TEXT NOT NULL DEFAULT '')
        """,
        """
        CREATE TABLE positions(
          player TEXT NOT NULL, instrument TEXT NOT NULL, units_scaled INTEGER NOT NULL,
          cost_minor INTEGER NOT NULL, first_bought_at_ms INTEGER NOT NULL, PRIMARY KEY(player, instrument))
        """,
        """
        CREATE TABLE orders(
          id TEXT PRIMARY KEY, player TEXT NOT NULL, instrument TEXT NOT NULL, side TEXT NOT NULL,
          amount_minor INTEGER NOT NULL, generation INTEGER NOT NULL, idx INTEGER NOT NULL, status TEXT NOT NULL,
          proceeds_minor INTEGER NOT NULL, fee_minor INTEGER NOT NULL, from_escrow_minor INTEGER NOT NULL,
          issue_minor INTEGER NOT NULL, profit_minor INTEGER NOT NULL, units_scaled INTEGER NOT NULL,
          sweep_minor INTEGER NOT NULL, day_key TEXT NOT NULL, hold_operation_id TEXT NOT NULL,
          attempts INTEGER NOT NULL DEFAULT 0, created_at_ms INTEGER NOT NULL)
        """,
        "CREATE TABLE profit(player TEXT NOT NULL, day_key TEXT NOT NULL, profit_minor INTEGER NOT NULL, PRIMARY KEY(player, day_key))",
        "CREATE TABLE cooldowns(player TEXT NOT NULL, instrument TEXT NOT NULL, until_ms INTEGER NOT NULL, PRIMARY KEY(player, instrument))",
        "CREATE TABLE players(uuid TEXT PRIMARY KEY)",
        """
        CREATE TABLE candles(instrument TEXT NOT NULL, bucket TEXT NOT NULL, bucket_start_ms INTEGER NOT NULL,
          open INTEGER NOT NULL, high INTEGER NOT NULL, low INTEGER NOT NULL, close INTEGER NOT NULL,
          volume INTEGER NOT NULL, PRIMARY KEY(instrument, bucket, bucket_start_ms))
        """,
        """
        CREATE TABLE trades(id INTEGER PRIMARY KEY AUTOINCREMENT, order_id TEXT NOT NULL UNIQUE, player TEXT NOT NULL,
          instrument TEXT NOT NULL, side TEXT NOT NULL, units_scaled INTEGER NOT NULL, amount_minor INTEGER NOT NULL,
          idx INTEGER NOT NULL, fee_minor INTEGER NOT NULL, profit_minor INTEGER NOT NULL, created_at_ms INTEGER NOT NULL)
        """,
        """
        CREATE TABLE fx_observations(instrument TEXT NOT NULL, observation_date TEXT NOT NULL, token TEXT NOT NULL,
          rate_scaled INTEGER NOT NULL, quoted_at_ms INTEGER NOT NULL, fetched_at_ms INTEGER NOT NULL,
          PRIMARY KEY(instrument, observation_date))
        """,
        """
        CREATE TABLE fx_pending(id TEXT PRIMARY KEY, player TEXT NOT NULL, instrument TEXT NOT NULL, side TEXT NOT NULL,
          units_scaled INTEGER NOT NULL, amount_minor INTEGER NOT NULL, fee_minor INTEGER NOT NULL,
          status TEXT NOT NULL, created_at_ms INTEGER NOT NULL, cutoff_at_ms INTEGER NOT NULL,
          hold_operation_id TEXT NOT NULL, created_observation_date TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0)
        """,
        "CREATE INDEX candles_lookup ON candles(instrument, bucket, bucket_start_ms)",
        "CREATE INDEX trades_recent ON trades(created_at_ms)",
        "CREATE INDEX trades_player_recent ON trades(player, created_at_ms DESC)",
        "CREATE INDEX trades_instrument_recent ON trades(instrument, created_at_ms DESC)",
        "CREATE INDEX fx_pending_player ON fx_pending(player, status)"
    };

    private static final String[] SCHEMA_V2_DDL = {
        """
        CREATE TABLE IF NOT EXISTS limit_orders(
          id TEXT PRIMARY KEY, player TEXT NOT NULL, instrument TEXT NOT NULL, order_type TEXT NOT NULL,
          units_scaled INTEGER NOT NULL, amount_minor INTEGER NOT NULL, fee_minor INTEGER NOT NULL,
          target_index INTEGER NOT NULL, status TEXT NOT NULL, created_at_ms INTEGER NOT NULL,
          expires_at_ms INTEGER NOT NULL, hold_operation_id TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0)
        """,
        """
        CREATE TABLE IF NOT EXISTS dividend_payouts(
          day_key TEXT NOT NULL, player TEXT NOT NULL, amount_minor INTEGER NOT NULL,
          from_escrow_minor INTEGER NOT NULL, issue_minor INTEGER NOT NULL,
          instrument_count INTEGER NOT NULL DEFAULT 0, status TEXT NOT NULL,
          created_at_ms INTEGER NOT NULL, attempts INTEGER NOT NULL DEFAULT 0,
          PRIMARY KEY(day_key, player))
        """,
        """
        CREATE TABLE IF NOT EXISTS market_news(
          id INTEGER PRIMARY KEY AUTOINCREMENT, category TEXT NOT NULL, instrument TEXT NOT NULL,
          severity TEXT NOT NULL, headline TEXT NOT NULL, detail TEXT NOT NULL,
          delta_bps INTEGER NOT NULL, created_at_ms INTEGER NOT NULL)
        """,
        """
        CREATE TABLE IF NOT EXISTS player_prefs(
          player TEXT PRIMARY KEY, news_notify INTEGER NOT NULL DEFAULT 0, updated_at_ms INTEGER NOT NULL)
        """,
        "CREATE INDEX IF NOT EXISTS limit_orders_player ON limit_orders(player, status)",
        "CREATE INDEX IF NOT EXISTS limit_orders_active ON limit_orders(instrument, status)",
        "CREATE INDEX IF NOT EXISTS market_news_recent ON market_news(created_at_ms DESC, id DESC)"
    };

    private static final String[] SCHEMA_V3_DDL = {
        """
        CREATE TABLE IF NOT EXISTS market_boards(
          id TEXT PRIMARY KEY,
          owner TEXT NOT NULL,
          world TEXT NOT NULL,
          origin_x INTEGER NOT NULL,
          origin_y INTEGER NOT NULL,
          origin_z INTEGER NOT NULL,
          facing TEXT NOT NULL,
          size TEXT NOT NULL,
          instrument TEXT NOT NULL DEFAULT '',
          timeframe TEXT NOT NULL DEFAULT '10m',
          chart_style TEXT NOT NULL DEFAULT 'candle',
          auto_cycle INTEGER NOT NULL DEFAULT 1,
          map_ids TEXT NOT NULL DEFAULT '',
          created_at_ms INTEGER NOT NULL,
          updated_at_ms INTEGER NOT NULL)
        """,
        "CREATE INDEX IF NOT EXISTS market_boards_owner ON market_boards(owner)",
        "CREATE INDEX IF NOT EXISTS market_boards_world ON market_boards(world)"
    };

    private static final String[] SCHEMA_V4_DDL = {
        """
        CREATE TABLE IF NOT EXISTS market_perk_claims(
          day_key TEXT NOT NULL,
          player TEXT NOT NULL,
          instrument TEXT NOT NULL,
          tier INTEGER NOT NULL,
          claimed_at_ms INTEGER NOT NULL,
          PRIMARY KEY(day_key, player, instrument))
        """,
        """
        CREATE TABLE IF NOT EXISTS market_earnings_history(
          id INTEGER PRIMARY KEY AUTOINCREMENT,
          cycle_id INTEGER NOT NULL,
          instrument TEXT NOT NULL,
          outlook TEXT NOT NULL,
          grade TEXT NOT NULL,
          delta_bps INTEGER NOT NULL,
          special_dividend_bps INTEGER NOT NULL,
          special_dividend_players INTEGER NOT NULL DEFAULT 0,
          special_dividend_minor INTEGER NOT NULL DEFAULT 0,
          headline TEXT NOT NULL,
          detail TEXT NOT NULL,
          announced_at_ms INTEGER NOT NULL)
        """,
        "CREATE INDEX IF NOT EXISTS market_perk_claims_player ON market_perk_claims(player, claimed_at_ms DESC)",
        "CREATE INDEX IF NOT EXISTS market_earnings_recent ON market_earnings_history(announced_at_ms DESC, id DESC)"
    };

    @FunctionalInterface
    interface SqlWork<T> {
        T run(Connection conn) throws SQLException;
    }

    private final Path dbFile;
    private final Connection connection;
    private boolean closed;

    public MarketDb(Path dbFile) throws IOException {
        this.dbFile = Objects.requireNonNull(dbFile, "dbFile").toAbsolutePath();
        boolean existedBefore = Files.exists(this.dbFile);
        if (existedBefore) {
            if (Files.isDirectory(this.dbFile)) {
                throw new IOException("market db path is a directory: " + this.dbFile);
            }
            if (Files.size(this.dbFile) == 0L) {
                throw new IOException("market db file is empty: " + this.dbFile);
            }
        } else {
            Path parent = this.dbFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        }

        Driver sqliteDriver;
        try {
            Class<?> cls = Class.forName("org.sqlite.JDBC");
            sqliteDriver = (Driver) cls.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException | LinkageError ex) {
            throw new IOException("sqlite JDBC driver not found", ex);
        }

        Connection conn;
        try {
            String url = "jdbc:sqlite:" + this.dbFile;
            conn = sqliteDriver.connect(url, new Properties());
            if (conn == null) {
                conn = DriverManager.getConnection(url);
            }
        } catch (SQLException ex) {
            if (!existedBefore) {
                deleteDbFiles(this.dbFile);
            }
            throw new IOException("failed to open market db: " + this.dbFile, ex);
        }

        try {
            configurePragmas(conn);
            int version = readUserVersion(conn);
            if (version == 0) {
                if (existedBefore) {
                    throw new IOException("existing market db has uninitialized schema (user_version=0)");
                }
                createSchemaLatest(conn);
            } else if (version >= 1 && version < SCHEMA_VERSION) {
                if (!integrityCheckConn(conn)) {
                    throw new IOException(
                            "market db integrity check failed before v" + version + "->v" + SCHEMA_VERSION + " migration: " + this.dbFile);
                }
                backupBeforeMigration(conn, this.dbFile, version);
                migrateToLatest(conn, version);
            } else if (version != SCHEMA_VERSION) {
                throw new IOException("unsupported market db schema version: " + version);
            }
            this.connection = conn;
        } catch (IOException ex) {
            closeQuietly(conn);
            if (!existedBefore) {
                deleteDbFiles(this.dbFile);
            }
            throw ex;
        } catch (SQLException | RuntimeException ex) {
            closeQuietly(conn);
            if (!existedBefore) {
                deleteDbFiles(this.dbFile);
            }
            throw new IOException("failed to initialize market db: " + this.dbFile, ex);
        }
    }

    public Path dbFile() {
        return dbFile;
    }

    public synchronized boolean integrityCheck() {
        if (closed) {
            return false;
        }
        return integrityCheckConn(connection);
    }

    public synchronized void backupTo(Path target) throws IOException {
        ensureOpen();
        vacuumInto(connection, target);
    }

    private static void backupBeforeMigration(Connection conn, Path dbFile, int fromVersion) throws IOException {
        Path parent = dbFile.getParent();
        if (parent == null) {
            return;
        }
        Path backup = parent.resolve("backups")
                .resolve("market-pre-v" + SCHEMA_VERSION + "-from-v" + fromVersion + "-" + System.currentTimeMillis() + ".db");
        vacuumInto(conn, backup);
    }

    private static void vacuumInto(Connection conn, Path target) throws IOException {
        Objects.requireNonNull(target, "target");
        Path abs = target.toAbsolutePath();
        Path parent = abs.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.deleteIfExists(abs);
        String escaped = abs.toString().replace("'", "''");
        try (Statement st = conn.createStatement()) {
            st.execute("VACUUM INTO '" + escaped + "'");
        } catch (SQLException ex) {
            throw new IOException("failed to backup market db to " + abs, ex);
        }
    }

    synchronized <T> T inWriteTransaction(SqlWork<T> work) throws IOException {
        ensureOpen();
        boolean committed = false;
        try {
            try (Statement st = connection.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
            }
            T result = work.run(connection);
            try (Statement st = connection.createStatement()) {
                st.execute("COMMIT");
            }
            committed = true;
            return result;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = connection.createStatement()) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            throw new IOException("sqlite write transaction failed", ex);
        }
    }

    synchronized <T> T inRead(SqlWork<T> work) throws IOException {
        ensureOpen();
        try {
            return work.run(connection);
        } catch (SQLException | RuntimeException ex) {
            throw new IOException("sqlite read failed", ex);
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        try {
            connection.close();
        } catch (SQLException ex) {
            throw new IOException("failed to close market db", ex);
        }
    }

    private void ensureOpen() throws IOException {
        if (closed) {
            throw new IOException("market db is closed");
        }
    }

    private static void configurePragmas(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA synchronous=FULL");
            st.execute("PRAGMA foreign_keys=ON");
            st.execute("PRAGMA busy_timeout=5000");
        }
    }

    private static int readUserVersion(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA user_version")) {
            if (!rs.next()) {
                throw new SQLException("missing PRAGMA user_version result");
            }
            return rs.getInt(1);
        }
    }

    private static boolean integrityCheckConn(Connection conn) {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
            int rows = 0;
            boolean ok = false;
            while (rs.next()) {
                rows++;
                String result = rs.getString(1);
                if (rows == 1 && "ok".equalsIgnoreCase(result == null ? "" : result.trim())) {
                    ok = true;
                } else {
                    ok = false;
                }
            }
            return rows == 1 && ok;
        } catch (SQLException ex) {
            return false;
        }
    }

    private static void createSchemaLatest(Connection conn) throws SQLException {
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
                for (String ddl : SCHEMA_V1_DDL) {
                    st.execute(ddl);
                }
                for (String ddl : SCHEMA_V2_DDL) {
                    st.execute(ddl);
                }
                for (String ddl : SCHEMA_V3_DDL) {
                    st.execute(ddl);
                }
                for (String ddl : SCHEMA_V4_DDL) {
                    st.execute(ddl);
                }
                st.execute("PRAGMA user_version = " + SCHEMA_VERSION);
                st.execute("COMMIT");
            }
            committed = true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = conn.createStatement()) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            throw ex;
        }
    }

    private static void migrateToLatest(Connection conn, int fromVersion) throws SQLException {
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
                if (fromVersion < 2) {
                    for (String ddl : SCHEMA_V2_DDL) {
                        st.execute(ddl);
                    }
                }
                if (fromVersion < 3) {
                    for (String ddl : SCHEMA_V3_DDL) {
                        st.execute(ddl);
                    }
                }
                if (fromVersion < 4) {
                    for (String ddl : SCHEMA_V4_DDL) {
                        st.execute(ddl);
                    }
                }
                st.execute("PRAGMA user_version = " + SCHEMA_VERSION);
                st.execute("COMMIT");
            }
            committed = true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = conn.createStatement()) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            throw ex;
        }
    }

    static void deleteDbFiles(Path dbFile) {
        if (dbFile == null) {
            return;
        }
        Path abs = dbFile.toAbsolutePath();
        deleteQuietly(abs);
        deleteQuietly(abs.resolveSibling(abs.getFileName().toString() + "-wal"));
        deleteQuietly(abs.resolveSibling(abs.getFileName().toString() + "-shm"));
        deleteQuietly(abs.resolveSibling(abs.getFileName().toString() + "-journal"));
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
    }

    private static void closeQuietly(Connection conn) {
        if (conn == null) {
            return;
        }
        try {
            conn.close();
        } catch (SQLException ignored) {
        }
    }
}
