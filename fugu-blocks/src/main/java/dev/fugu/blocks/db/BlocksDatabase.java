package dev.fugu.blocks.db;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import java.util.Properties;
import org.sqlite.SQLiteConfig;

/**
 * Single-writer JDBC factory for the Blocks SQLite database (design 2.1).
 * Every read-write connection runs {@code journal_mode=WAL,
 * synchronous=FULL, foreign_keys=ON, busy_timeout=5000}; each pragma is
 * read back on the same connection and any mismatch fails closed.
 *
 * <p>Startup classification connections must NOT come from here -- they are
 * read-only (see {@link SqliteReadOnlyOpener}) until NORMAL_START promotion.
 */
public final class BlocksDatabase implements AutoCloseable {
    public static final int DEFAULT_BUSY_TIMEOUT_MS = 5000;

    /** Work run inside one {@code BEGIN IMMEDIATE} transaction on the writer connection. */
    @FunctionalInterface
    public interface TxWork<T> {
        T run(Connection connection) throws Exception;
    }

    /** Void variant of {@link TxWork}. */
    @FunctionalInterface
    public interface TxVoidWork {
        void run(Connection connection) throws Exception;
    }

    private final Path dbPath;
    private final Connection connection;
    private final int busyTimeoutMs;

    private BlocksDatabase(Path dbPath, Connection connection, int busyTimeoutMs) {
        this.dbPath = dbPath;
        this.connection = connection;
        this.busyTimeoutMs = busyTimeoutMs;
    }

    /** Opens (creating parent directories and the file if needed) a WAL read-write blocks DB. */
    public static BlocksDatabase open(Path dbPath) throws SQLException {
        return open(dbPath, DEFAULT_BUSY_TIMEOUT_MS);
    }

    public static BlocksDatabase open(Path dbPath, int busyTimeoutMs) throws SQLException {
        Objects.requireNonNull(dbPath, "dbPath");
        if (busyTimeoutMs < 0) {
            throw new IllegalArgumentException("busyTimeoutMs must be >= 0");
        }
        Path parent = dbPath.toAbsolutePath().getParent();
        if (parent != null) {
            try {
                Files.createDirectories(parent);
            } catch (java.io.IOException ex) {
                throw new SQLException("cannot create blocks DB directory: " + parent, ex);
            }
        }
        SQLiteConfig config = new SQLiteConfig();
        config.setJournalMode(SQLiteConfig.JournalMode.WAL);
        config.setSynchronous(SQLiteConfig.SynchronousMode.FULL);
        config.setBusyTimeout(busyTimeoutMs);
        config.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE);
        config.setSharedCache(false);
        Properties props = config.toProperties();
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath(), props);
        try {
            applyAndVerifyPragmas(connection, busyTimeoutMs);
        } catch (SQLException | RuntimeException ex) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // preserve primary failure
            }
            throw ex;
        }
        return new BlocksDatabase(dbPath.toAbsolutePath(), connection, busyTimeoutMs);
    }

    /**
     * Sets the frozen pragmas and reads every value back on the same connection.
     * Throws {@link SQLException} on any mismatch (fail closed, never fall back).
     */
    public static void applyAndVerifyPragmas(Connection connection, int busyTimeoutMs) throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.execute("PRAGMA journal_mode = WAL");
            st.execute("PRAGMA synchronous = FULL");
            st.execute("PRAGMA foreign_keys = ON");
            st.execute("PRAGMA busy_timeout = " + busyTimeoutMs);
        }
        String mode = queryString(connection, "PRAGMA journal_mode");
        if (!"wal".equalsIgnoreCase(mode)) {
            throw new SQLException("journal_mode read-back mismatch: " + mode + " (expected wal)");
        }
        long sync = queryLong(connection, "PRAGMA synchronous");
        if (sync != 2L) {
            throw new SQLException("synchronous read-back mismatch: " + sync + " (expected 2/FULL)");
        }
        long fk = queryLong(connection, "PRAGMA foreign_keys");
        if (fk != 1L) {
            throw new SQLException("foreign_keys read-back mismatch: " + fk + " (expected 1)");
        }
        long busy = queryLong(connection, "PRAGMA busy_timeout");
        if (busy != busyTimeoutMs) {
            throw new SQLException("busy_timeout read-back mismatch: " + busy + " expected " + busyTimeoutMs);
        }
    }

    private static String queryString(Connection connection, String pragma) throws SQLException {
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery(pragma)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static long queryLong(Connection connection, String pragma) throws SQLException {
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery(pragma)) {
            return rs.next() ? rs.getLong(1) : Long.MIN_VALUE;
        }
    }

    public Path dbPath() {
        return dbPath;
    }

    public Connection connection() {
        return connection;
    }

    public int busyTimeoutMs() {
        return busyTimeoutMs;
    }

    /**
     * Runs {@code work} in a single {@code BEGIN IMMEDIATE} transaction on the
     * writer connection: COMMIT on success, ROLLBACK (and rethrow) on any failure.
     * Serialised on this instance -- the single-writer lane must not nest calls.
     */
    public synchronized <T> T inImmediateTransaction(TxWork<T> work) throws SQLException {
        Objects.requireNonNull(work, "work");
        Connection c = connection;
        if (!c.getAutoCommit()) {
            throw new IllegalStateException("inImmediateTransaction requires autoCommit connection (no nesting)");
        }
        // TransactionMode.IMMEDIATE (set at open) makes setAutoCommit(false) issue
        // BEGIN IMMEDIATE; an explicit BEGIN statement would nest and fail.
        c.setAutoCommit(false);
        boolean committed = false;
        try {
            T result = work.run(c);
            c.commit();
            committed = true;
            return result;
        } catch (SQLException ex) {
            rollbackQuietly(c, committed);
            throw ex;
        } catch (RuntimeException ex) {
            rollbackQuietly(c, committed);
            throw ex;
        } catch (Exception ex) {
            rollbackQuietly(c, committed);
            throw new SQLException("transaction work failed", ex);
        } catch (Error ex) {
            rollbackQuietly(c, committed);
            throw ex;
        } finally {
            try {
                c.setAutoCommit(true);
            } catch (SQLException ignored) {
                // connection state will surface on next use / close
            }
        }
    }

    public synchronized void inImmediateTransactionVoid(TxVoidWork work) throws SQLException {
        Objects.requireNonNull(work, "work");
        inImmediateTransaction(c -> {
            work.run(c);
            return null;
        });
    }

    private static void rollbackQuietly(Connection c, boolean committed) {
        if (committed) {
            return;
        }
        try {
            c.rollback();
        } catch (SQLException ignored) {
            // rollback failure leaves outcome unknown to caller via original exception
        }
    }

    /**
     * One-off INIT_EMPTY fresh-schema initialization (B-233b BASELINE-INIT-EMPTY):
     * refuses fail-closed unless the database has zero user tables, then applies the
     * frozen schema and the single {@code schema_meta} row inside one
     * {@code BEGIN IMMEDIATE} transaction and verifies the result afterwards.
     * Never touches a non-empty database (no DDL is issued before the emptiness check
     * passes inside the same transaction).
     */
    public synchronized BlocksSchemaDdl.SchemaInfo initializeFreshSchema(long nowEpochMs) throws SQLException {
        inImmediateTransactionVoid(conn -> {
            long userTables;
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
                userTables = rs.next() ? rs.getLong(1) : -1L;
            }
            if (userTables != 0L) {
                throw new SQLException("initializeFreshSchema refused: database is not empty"
                        + " (user table count=" + userTables + ")");
            }
            BlocksSchemaDdl.applySchema(conn);
            try (var ps = conn.prepareStatement(
                    "INSERT INTO schema_meta(id, version, schema_sha256, applied_at) VALUES (1, 1, ?, ?)")) {
                ps.setString(1, BlocksSchemaDdl.EXPECTED_SCHEMA_SHA256);
                ps.setLong(2, nowEpochMs);
                ps.executeUpdate();
            }
        });
        return verifySchema();
    }

    /** Verifies the frozen 24/32/2 schema inventory (and pragmas) on this connection. */
    public BlocksSchemaDdl.SchemaInfo verifySchema() throws SQLException {
        return BlocksSchemaDdl.verifySchema(connection, true);
    }

    @Override
    public void close() throws SQLException {
        connection.close();
    }
}
