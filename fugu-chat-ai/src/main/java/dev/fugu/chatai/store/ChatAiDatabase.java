package dev.fugu.chatai.store;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.channels.FileChannel;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

/**
 * Single-connection, serial async SQLite owner for {@code chat-ai.db} (WAL,
 * {@code synchronous=FULL}; design section 4.4, additional-design section 3.1). The main
 * thread never waits on this class. Table details and transactions are implemented by the
 * other {@code store} classes (L2) on the serial executor exposed here.
 *
 * <p>All SQL runs on one daemon serial thread that owns the only connection. Work submitted
 * before {@link #initialize()} or after {@link #close()} completes exceptionally (fail-closed).
 * Transactions are explicit: a definite rollback rethrows the original error, while a failed
 * COMMIT is reported as {@link CommitOutcomeUnknownException} so callers never claim success
 * for an outcome they did not observe committed.
 *
 * <p>Deletion/revocation generations are also anchored in a sibling sidecar file
 * ({@code chat-ai.db.generations}) that must be kept outside database-backup rotation. On
 * startup the durable generation is the maximum of the database row and the sidecar; if the
 * sidecar is ahead (old database restored), the resurrected local history rows are purged and
 * revoked consents are re-revoked before the database becomes ready. If the sidecar is
 * missing, blank, foreign, malformed, or unreadable while the database already contains any
 * durable traces, startup fails closed (ready stays false); only a trace-free virgin database
 * may start without an anchor (and gets one written).
 */
public final class ChatAiDatabase {

    /** Mirrors one {@code chat_consents} row. */
    public record ConsentRow(
            UUID playerId,
            String consentId,
            String policyHash,
            String provider,
            String scope,
            String approvedCategories,
            String destination,
            String model,
            String policyVersion,
            String consentText,
            long grantedAtMs,
            long expiresAtMs,
            Long revokedAtMs) {}

    /** Work run on the serial thread inside one explicit transaction. */
    interface TxWork<T> {
        T run(Connection connection) throws Exception;
    }

    /** COMMIT itself failed: the transaction may or may not have been committed. Never claim success. */
    static final class CommitOutcomeUnknownException extends RuntimeException {
        CommitOutcomeUnknownException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static final String ANCHOR_HEADER = "v1";
    private static final String[] SCHEMA = {
        "CREATE TABLE IF NOT EXISTS chat_messages ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "player_uuid TEXT NOT NULL,"
                + "request_id TEXT NOT NULL,"
                + "role TEXT NOT NULL CHECK(role IN ('user','assistant')),"
                + "content TEXT NOT NULL,"
                + "day_key TEXT NOT NULL,"
                + "created_at_ms INTEGER NOT NULL)",
        "CREATE UNIQUE INDEX IF NOT EXISTS chat_messages_request_role"
                + " ON chat_messages(player_uuid, request_id, role)",
        "CREATE INDEX IF NOT EXISTS chat_messages_player_id ON chat_messages(player_uuid, id)",
        "CREATE INDEX IF NOT EXISTS chat_messages_player_created"
                + " ON chat_messages(player_uuid, created_at_ms, id)",
        "CREATE TABLE IF NOT EXISTS chat_personas ("
                + "player_uuid TEXT PRIMARY KEY,"
                + "persona_text TEXT NOT NULL,"
                + "updated_at_ms INTEGER NOT NULL)",
        "CREATE TABLE IF NOT EXISTS chat_usage ("
                + "player_uuid TEXT NOT NULL,"
                + "day_key TEXT NOT NULL,"
                + "count INTEGER NOT NULL,"
                + "PRIMARY KEY(player_uuid, day_key))",
        "CREATE TABLE IF NOT EXISTS chat_meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
        "CREATE TABLE IF NOT EXISTS chat_requests ("
                + "request_id TEXT PRIMARY KEY,"
                + "player_uuid TEXT NOT NULL,"
                + "day_key TEXT NOT NULL,"
                + "login_generation INTEGER NOT NULL,"
                + "history_generation INTEGER NOT NULL,"
                + "config_generation TEXT NOT NULL,"
                + "provider TEXT NOT NULL,"
                + "consent_id TEXT NOT NULL,"
                + "policy_hash TEXT NOT NULL,"
                + "status TEXT NOT NULL CHECK(status IN"
                + " ('ACCEPTED','SENT','COMMITTED','FAILED','CANCELLED','UNKNOWN')),"
                + "created_at_ms INTEGER NOT NULL,"
                + "updated_at_ms INTEGER NOT NULL)",
        "CREATE INDEX IF NOT EXISTS chat_requests_player"
                + " ON chat_requests(player_uuid, created_at_ms)",
        "CREATE TABLE IF NOT EXISTS chat_history_state ("
                + "player_uuid TEXT PRIMARY KEY,"
                + "generation INTEGER NOT NULL,"
                + "updated_at_ms INTEGER NOT NULL)",
        "CREATE TABLE IF NOT EXISTS chat_consents ("
                + "player_uuid TEXT NOT NULL,"
                + "consent_id TEXT NOT NULL,"
                + "policy_hash TEXT NOT NULL,"
                + "provider TEXT NOT NULL,"
                + "scope TEXT NOT NULL,"
                + "approved_categories TEXT NOT NULL,"
                + "destination TEXT NOT NULL,"
                + "model TEXT NOT NULL,"
                + "policy_version TEXT NOT NULL,"
                + "consent_text TEXT NOT NULL,"
                + "granted_at_ms INTEGER NOT NULL,"
                + "expires_at_ms INTEGER NOT NULL,"
                + "revoked_at_ms INTEGER,"
                + "PRIMARY KEY(player_uuid, consent_id))",
        "CREATE INDEX IF NOT EXISTS chat_consents_player"
                + " ON chat_consents(player_uuid, granted_at_ms)",
        "CREATE TABLE IF NOT EXISTS chat_budget_ledger ("
                + "day_key TEXT NOT NULL,"
                + "budget_scope TEXT NOT NULL,"
                + "request_count INTEGER NOT NULL,"
                + "input_tokens INTEGER NOT NULL,"
                + "output_tokens INTEGER NOT NULL,"
                + "cost_micros INTEGER NOT NULL,"
                + "PRIMARY KEY(day_key, budget_scope))",
        "CREATE TABLE IF NOT EXISTS chat_budget_reservations ("
                + "request_id TEXT PRIMARY KEY,"
                + "day_key TEXT NOT NULL,"
                + "provider TEXT NOT NULL,"
                + "budget_scope TEXT NOT NULL,"
                + "rate_revision_id TEXT NOT NULL,"
                + "currency_code TEXT NOT NULL,"
                + "cost_unit TEXT NOT NULL,"
                + "rate_input_micros_per_mtok INTEGER NOT NULL,"
                + "rate_output_micros_per_mtok INTEGER NOT NULL,"
                + "reserved_requests INTEGER NOT NULL,"
                + "reserved_input_tokens INTEGER NOT NULL,"
                + "reserved_output_tokens INTEGER NOT NULL,"
                + "reserved_cost_micros INTEGER NOT NULL,"
                + "actual_input_tokens INTEGER,"
                + "actual_output_tokens INTEGER,"
                + "actual_cost_micros INTEGER,"
                + "status TEXT NOT NULL CHECK(status IN"
                + " ('RESERVED','CONFIRMED','RELEASED','UNKNOWN_PENDING')),"
                + "created_at_ms INTEGER NOT NULL,"
                + "updated_at_ms INTEGER NOT NULL)",
        "CREATE INDEX IF NOT EXISTS chat_budget_reservations_day_scope"
                + " ON chat_budget_reservations(day_key, budget_scope, status)"
    };

    private final Path databaseFile;
    private final Logger logger;
    private final ExecutorService executor;
    private final AtomicReference<Thread> serialThread = new AtomicReference<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Object initLock = new Object();

    private volatile boolean ready;
    private volatile Connection connection;

    // Serial-thread-confined anchor state (only touched on the serial thread after initialize).
    private final Map<UUID, Long> historyAnchors = new HashMap<>();
    private final Map<String, Long> revokedConsentAnchors = new HashMap<>();

    public ChatAiDatabase(Path databaseFile, Logger logger) {
        this.databaseFile = Objects.requireNonNull(databaseFile, "databaseFile");
        this.logger = logger == null ? Logger.getLogger(ChatAiDatabase.class.getName()) : logger;
        this.executor =
                Executors.newSingleThreadExecutor(
                        runnable -> {
                            Thread thread = new Thread(runnable, "fugu-chatai-db");
                            thread.setDaemon(true);
                            serialThread.set(thread);
                            return thread;
                        });
    }

    public ChatAiDatabase(Path databaseFile) {
        this(databaseFile, Logger.getLogger(ChatAiDatabase.class.getName()));
    }

    /** Creates/opens the database and applies the schema. L2 implements; call off-main-thread. */
    public void initialize() {
        synchronized (initLock) {
            if (ready) {
                return;
            }
            if (closed.get()) {
                throw new IllegalStateException("database is closed");
            }
            try {
                if (Thread.currentThread() == serialThread.get()) {
                    openAndReconcile();
                } else {
                    Future<?> opened =
                            executor.submit(
                                    () -> {
                                        openAndReconcile();
                                        return null;
                                    });
                    try {
                        opened.get(30, TimeUnit.SECONDS);
                    } catch (TimeoutException timeout) {
                        throw new IllegalStateException("database initialize timed out", timeout);
                    } catch (ExecutionException execution) {
                        Throwable cause = execution.getCause();
                        if (cause instanceof RuntimeException runtime) {
                            throw runtime;
                        }
                        if (cause instanceof Error error) {
                            throw error;
                        }
                        throw new IllegalStateException("database initialize failed", cause);
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("database initialize interrupted", interrupted);
            }
        }
    }

    public void close() {
        closed.set(true);
        ready = false;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
                executor.awaitTermination(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException interrupted) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        synchronized (initLock) {
            Connection conn = connection;
            connection = null;
            if (conn != null) {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                    // Closing is best-effort; the executor is already stopped.
                }
            }
        }
    }

    public boolean isReady() {
        return ready && !closed.get();
    }

    /** Runs work on the single serial DB thread, in submission order. */
    public <T> CompletableFuture<T> callSerial(Callable<T> task) {
        Objects.requireNonNull(task, "task");
        if (!isReady()) {
            return failedFuture(new IllegalStateException("database not ready"));
        }
        try {
            return CompletableFuture.supplyAsync(
                    () -> {
                        try {
                            return task.call();
                        } catch (RuntimeException | Error failure) {
                            throw failure;
                        } catch (Exception failure) {
                            throw new CompletionWrapper(failure);
                        }
                    },
                    executor);
        } catch (RejectedExecutionException rejected) {
            return failedFuture(rejected);
        }
    }

    public CompletableFuture<Void> runSerial(Runnable task) {
        Objects.requireNonNull(task, "task");
        return callSerial(
                () -> {
                    task.run();
                    return null;
                });
    }

    public CompletableFuture<Optional<ConsentRow>> findConsentAsync(UUID playerId, String policyHash) {
        Objects.requireNonNull(playerId, "playerId");
        return callSerial(
                () -> {
                    long nowMs = System.currentTimeMillis();
                    String sql =
                            "SELECT player_uuid, consent_id, policy_hash, provider, scope,"
                                    + " approved_categories, destination, model, policy_version,"
                                    + " consent_text, granted_at_ms, expires_at_ms, revoked_at_ms"
                                    + " FROM chat_consents WHERE player_uuid=? AND policy_hash=?"
                                    + " AND revoked_at_ms IS NULL AND expires_at_ms>?"
                                    + " ORDER BY granted_at_ms DESC LIMIT 1";
                    try (PreparedStatement ps = connection().prepareStatement(sql)) {
                        ps.setString(1, playerId.toString());
                        ps.setString(2, policyHash == null ? "" : policyHash);
                        ps.setLong(3, nowMs);
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() ? Optional.of(mapConsent(rs)) : Optional.empty();
                        }
                    }
                });
    }

    public CompletableFuture<Void> saveConsentAsync(ConsentRow row) {
        Objects.requireNonNull(row, "row");
        return callSerial(
                () -> {
                    runInTransaction(
                            conn -> {
                                String sql =
                                        "INSERT INTO chat_consents(player_uuid, consent_id, policy_hash,"
                                                + " provider, scope, approved_categories, destination, model,"
                                                + " policy_version, consent_text, granted_at_ms, expires_at_ms,"
                                                + " revoked_at_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)"
                                                + " ON CONFLICT(player_uuid, consent_id) DO UPDATE SET"
                                                + " policy_hash=excluded.policy_hash, provider=excluded.provider,"
                                                + " scope=excluded.scope,"
                                                + " approved_categories=excluded.approved_categories,"
                                                + " destination=excluded.destination, model=excluded.model,"
                                                + " policy_version=excluded.policy_version,"
                                                + " consent_text=excluded.consent_text,"
                                                + " granted_at_ms=excluded.granted_at_ms,"
                                                + " expires_at_ms=excluded.expires_at_ms,"
                                                // A stored revocation is permanent: re-saving the same
                                                // consent_id without a revocation must never clear it.
                                                + " revoked_at_ms=COALESCE(chat_consents.revoked_at_ms,"
                                                + " excluded.revoked_at_ms)";
                                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                                    bindConsent(ps, row);
                                    ps.executeUpdate();
                                }
                                return null;
                            });
                    // Anchor sync only after the transaction definitely committed, based on the
                    // durable row (a prior revocation may have been preserved by COALESCE).
                    // Tombstone anchors are never removed by a plain re-save.
                    Long storedRevokedAtMs = readStoredRevokedAtMs(row);
                    if (storedRevokedAtMs != null) {
                        revokedConsentAnchors.put(
                                anchorKey(row.playerId(), row.consentId()), storedRevokedAtMs);
                        writeGenerationAnchors();
                    }
                    return null;
                });
    }

    public CompletableFuture<Void> revokeConsentsAsync(UUID playerId, long revokedAtMs) {
        Objects.requireNonNull(playerId, "playerId");
        return callSerial(
                () -> {
                    Map<String, Long> revokedNow =
                            runInTransaction(
                                    conn -> {
                                        List<String> consentIds = new ArrayList<>();
                                        String select =
                                                "SELECT consent_id FROM chat_consents"
                                                        + " WHERE player_uuid=? AND revoked_at_ms IS NULL";
                                        try (PreparedStatement ps = conn.prepareStatement(select)) {
                                            ps.setString(1, playerId.toString());
                                            try (ResultSet rs = ps.executeQuery()) {
                                                while (rs.next()) {
                                                    consentIds.add(rs.getString(1));
                                                }
                                            }
                                        }
                                        String update =
                                                "UPDATE chat_consents SET revoked_at_ms=?"
                                                        + " WHERE player_uuid=? AND revoked_at_ms IS NULL";
                                        try (PreparedStatement ps = conn.prepareStatement(update)) {
                                            ps.setLong(1, revokedAtMs);
                                            ps.setString(2, playerId.toString());
                                            ps.executeUpdate();
                                        }
                                        Map<String, Long> anchors = new HashMap<>();
                                        for (String consentId : consentIds) {
                                            anchors.put(anchorKey(playerId, consentId), revokedAtMs);
                                        }
                                        return anchors;
                                    });
                    revokedConsentAnchors.putAll(revokedNow);
                    // Durable anchor after the DB commit; failure keeps the future exceptional
                    // (fail-closed) while the committed DB revocation remains authoritative.
                    if (!revokedNow.isEmpty()) {
                        writeGenerationAnchors();
                    }
                    return null;
                });
    }

    /** Durable revocation timestamp for one consent row after commit (null when unrevoked/absent). */
    private Long readStoredRevokedAtMs(ConsentRow row) throws SQLException {
        String sql =
                "SELECT revoked_at_ms FROM chat_consents WHERE player_uuid=? AND consent_id=?";
        try (PreparedStatement ps = connection().prepareStatement(sql)) {
            ps.setString(1, row.playerId().toString());
            ps.setString(2, row.consentId() == null ? "" : row.consentId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                long revokedAtMs = rs.getLong(1);
                return rs.wasNull() ? null : revokedAtMs;
            }
        }
    }

    public CompletableFuture<Optional<String>> personaAsync(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return callSerial(
                () -> {
                    String sql = "SELECT persona_text FROM chat_personas WHERE player_uuid=?";
                    try (PreparedStatement ps = connection().prepareStatement(sql)) {
                        ps.setString(1, playerId.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
                        }
                    }
                });
    }

    public CompletableFuture<Void> savePersonaAsync(UUID playerId, String personaText, long updatedAtMs) {
        Objects.requireNonNull(playerId, "playerId");
        return callSerial(
                () -> {
                    String sql =
                            "INSERT INTO chat_personas(player_uuid, persona_text, updated_at_ms)"
                                    + " VALUES(?,?,?) ON CONFLICT(player_uuid) DO UPDATE SET"
                                    + " persona_text=excluded.persona_text,"
                                    + " updated_at_ms=excluded.updated_at_ms";
                    try (PreparedStatement ps = connection().prepareStatement(sql)) {
                        ps.setString(1, playerId.toString());
                        ps.setString(2, personaText == null ? "" : personaText);
                        ps.setLong(3, updatedAtMs);
                        ps.executeUpdate();
                    }
                    return null;
                });
    }

    /** Resets the player's persona row (the default persona is applied by the caller). */
    public CompletableFuture<Void> resetPersonaAsync(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return callSerial(
                () -> {
                    String sql = "DELETE FROM chat_personas WHERE player_uuid=?";
                    try (PreparedStatement ps = connection().prepareStatement(sql)) {
                        ps.setString(1, playerId.toString());
                        ps.executeUpdate();
                    }
                    return null;
                });
    }

    public Path databaseFile() {
        return databaseFile;
    }

    // ------------------------------------------------------------------
    // Package-private serial-thread plumbing shared by the store classes.
    // ------------------------------------------------------------------

    /** The single connection; only callable on the serial thread while ready. */
    Connection connection() {
        if (!ready) {
            throw new IllegalStateException("database not ready");
        }
        Thread owner = serialThread.get();
        if (owner != null && Thread.currentThread() != owner) {
            throw new IllegalStateException("database connection is confined to the serial thread");
        }
        Connection conn = connection;
        if (conn == null) {
            throw new IllegalStateException("database connection is not open");
        }
        return conn;
    }

    /**
     * Runs {@code work} in one explicit transaction on the serial thread. A failure before
     * COMMIT rolls back definitely and rethrows; a failed COMMIT throws
     * {@link CommitOutcomeUnknownException} after a best-effort rollback attempt.
     */
    <T> T runInTransaction(TxWork<T> work) throws Exception {
        Objects.requireNonNull(work, "work");
        Connection conn = connection();
        if (!conn.getAutoCommit()) {
            throw new IllegalStateException("nested transaction");
        }
        conn.setAutoCommit(false);
        boolean commitAttempted = false;
        try {
            T result = work.run(conn);
            commitAttempted = true;
            conn.commit();
            return result;
        } catch (Throwable failure) {
            if (commitAttempted) {
                try {
                    conn.rollback();
                } catch (Throwable rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw new CommitOutcomeUnknownException("transaction commit outcome unknown", failure);
            }
            try {
                conn.rollback();
            } catch (Throwable rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
            if (failure instanceof Exception exception) {
                throw exception;
            }
            if (failure instanceof Error error) {
                throw error;
            }
            throw new RuntimeException(failure);
        } finally {
            try {
                conn.setAutoCommit(true);
            } catch (Throwable ignored) {
                // The connection state is re-checked by the next transaction/read.
            }
        }
    }

    /** Deletes oldest complete turns beyond {@code maxTurns} plus any incomplete request groups. */
    static void pruneCompleteTurns(Connection conn, UUID playerId, int maxTurns) throws SQLException {
        int keep = Math.max(1, maxTurns);
        // Complete turns beyond the newest `keep` (deterministic: created_at, then request_id).
        String beyondSql =
                "SELECT request_id FROM ("
                        + "SELECT request_id FROM chat_messages WHERE player_uuid=?"
                        + " GROUP BY request_id"
                        + " HAVING SUM(CASE WHEN role='user' THEN 1 ELSE 0 END)>=1"
                        + " AND SUM(CASE WHEN role='assistant' THEN 1 ELSE 0 END)>=1"
                        + " ORDER BY MIN(created_at_ms) DESC, request_id DESC"
                        + " LIMIT -1 OFFSET ?)";
        List<String> beyond = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(beyondSql)) {
            ps.setString(1, playerId.toString());
            ps.setInt(2, keep);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    beyond.add(rs.getString(1));
                }
            }
        }
        deleteRequests(conn, playerId, beyond);
        // Incomplete groups (only one role present) are never valid turns: sweep them whole.
        String incompleteSql =
                "SELECT request_id FROM chat_messages WHERE player_uuid=?"
                        + " GROUP BY request_id"
                        + " HAVING SUM(CASE WHEN role='user' THEN 1 ELSE 0 END)=0"
                        + " OR SUM(CASE WHEN role='assistant' THEN 1 ELSE 0 END)=0";
        List<String> incomplete = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(incompleteSql)) {
            ps.setString(1, playerId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    incomplete.add(rs.getString(1));
                }
            }
        }
        deleteRequests(conn, playerId, incomplete);
    }

    private static void deleteRequests(Connection conn, UUID playerId, List<String> requestIds)
            throws SQLException {
        if (requestIds.isEmpty()) {
            return;
        }
        String sql = "DELETE FROM chat_messages WHERE player_uuid=? AND request_id=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (String requestId : requestIds) {
                ps.setString(1, playerId.toString());
                ps.setString(2, requestId);
                ps.executeUpdate();
            }
        }
    }

    /** Durable history generation for a player (0 when no state row exists yet). */
    static long readHistoryGeneration(Connection conn, UUID playerId) throws SQLException {
        String sql = "SELECT generation FROM chat_history_state WHERE player_uuid=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    static void upsertHistoryGeneration(Connection conn, UUID playerId, long generation, long updatedAtMs)
            throws SQLException {
        String sql =
                "INSERT INTO chat_history_state(player_uuid, generation, updated_at_ms) VALUES(?,?,?)"
                        + " ON CONFLICT(player_uuid) DO UPDATE SET generation=excluded.generation,"
                        + " updated_at_ms=excluded.updated_at_ms";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerId.toString());
            ps.setLong(2, generation);
            ps.setLong(3, updatedAtMs);
            ps.executeUpdate();
        }
    }

    static StoredMessage mapMessage(ResultSet rs) throws SQLException {
        return new StoredMessage(
                rs.getLong("id"),
                UUID.fromString(rs.getString("player_uuid")),
                rs.getString("request_id"),
                StoredMessage.Role.fromDbValue(rs.getString("role")),
                rs.getString("content"),
                rs.getString("day_key"),
                rs.getLong("created_at_ms"));
    }

    static ConsentRow mapConsent(ResultSet rs) throws SQLException {
        UUID playerId = UUID.fromString(rs.getString("player_uuid"));
        String consentId = rs.getString("consent_id");
        String policyHash = rs.getString("policy_hash");
        String provider = rs.getString("provider");
        String scope = rs.getString("scope");
        String approvedCategories = rs.getString("approved_categories");
        String destination = rs.getString("destination");
        String model = rs.getString("model");
        String policyVersion = rs.getString("policy_version");
        String consentText = rs.getString("consent_text");
        long grantedAtMs = rs.getLong("granted_at_ms");
        long expiresAtMs = rs.getLong("expires_at_ms");
        long revoked = rs.getLong("revoked_at_ms");
        Long revokedAtMs = rs.wasNull() ? null : revoked;
        return new ConsentRow(
                playerId,
                consentId,
                policyHash,
                provider,
                scope,
                approvedCategories,
                destination,
                model,
                policyVersion,
                consentText,
                grantedAtMs,
                expiresAtMs,
                revokedAtMs);
    }

    /** Records a committed clear generation in the sidecar anchor (serial thread only). */
    void recordClearAnchor(UUID playerId, long generation, long updatedAtMs) throws IOException {
        historyAnchors.put(playerId, Math.max(generation, historyAnchors.getOrDefault(playerId, 0L)));
        writeGenerationAnchors();
    }

    // ------------------------------------------------------------------
    // Open / schema / anchor reconciliation (serial thread, during initialize).
    // ------------------------------------------------------------------

    private void openAndReconcile() {
        Connection conn = null;
        boolean previousAutoCommit = true;
        try {
            Path parent = databaseFile.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Class.forName("org.sqlite.JDBC");
            conn = DriverManager.getConnection("jdbc:sqlite:" + databaseFile.toAbsolutePath());
            previousAutoCommit = conn.getAutoCommit();
            configurePragmas(conn);
            integrityCheck(conn);
            conn.setAutoCommit(false);
            boolean committed = false;
            try (Statement statement = conn.createStatement()) {
                for (String ddl : SCHEMA) {
                    statement.execute(ddl);
                }
                statement.execute("PRAGMA user_version = 1");
                conn.commit();
                committed = true;
            } finally {
                if (!committed) {
                    try {
                        conn.rollback();
                    } catch (SQLException ignored) {
                        // Surfaced by the outer handler when the schema transaction failed.
                    }
                }
            }
            conn.setAutoCommit(previousAutoCommit);
            this.connection = conn;
            reconcileAnchors(conn);
            this.ready = true;
        } catch (Throwable failure) {
            this.ready = false;
            this.connection = null;
            if (conn != null) {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                    // Startup already failed closed.
                }
            }
            if (failure instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (failure instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("failed to open chat-ai database", failure);
        }
    }

    private void reconcileAnchors(Connection conn) throws Exception {
        boolean anchorVerifiable = loadGenerationAnchors();
        if (!anchorVerifiable && hasAnyDatabaseTraces(conn)) {
            // The sidecar anchor certifies clear/revoke generations against restores of an old
            // database backup. Without a verifiable anchor, existing traces cannot be trusted:
            // fail closed (startup fails, ready stays false) instead of adopting the database
            // as authority. A trace-free virgin database is the only permitted first start.
            throw new IllegalStateException(
                    "generation anchor missing or unverifiable while database traces exist");
        }
        long nowMs = System.currentTimeMillis();
        conn.setAutoCommit(false);
        boolean committed = false;
        try {
            // History generations: sidecar ahead => restored old DB, purge resurrected rows.
            Map<UUID, Long> dbGenerations = new HashMap<>();
            String selectState = "SELECT player_uuid, generation FROM chat_history_state";
            try (Statement statement = conn.createStatement();
                    ResultSet rs = statement.executeQuery(selectState)) {
                while (rs.next()) {
                    dbGenerations.put(UUID.fromString(rs.getString(1)), rs.getLong(2));
                }
            }
            for (Map.Entry<UUID, Long> anchor : historyAnchors.entrySet()) {
                long dbGeneration = dbGenerations.getOrDefault(anchor.getKey(), 0L);
                if (anchor.getValue() > dbGeneration) {
                    try (PreparedStatement ps =
                            conn.prepareStatement("DELETE FROM chat_messages WHERE player_uuid=?")) {
                        ps.setString(1, anchor.getKey().toString());
                        ps.executeUpdate();
                    }
                    upsertHistoryGeneration(conn, anchor.getKey(), anchor.getValue(), nowMs);
                    dbGenerations.put(anchor.getKey(), anchor.getValue());
                }
            }
            for (Map.Entry<UUID, Long> dbGeneration : dbGenerations.entrySet()) {
                historyAnchors.merge(
                        dbGeneration.getKey(), dbGeneration.getValue(), (a, b) -> Math.max(a, b));
            }
            // Consent revocations: re-apply sidecar tombstones; learn tombstones from the DB.
            String selectRevoked =
                    "SELECT player_uuid, consent_id, revoked_at_ms FROM chat_consents"
                            + " WHERE revoked_at_ms IS NOT NULL";
            List<String[]> revokedRows = new ArrayList<>();
            try (Statement statement = conn.createStatement();
                    ResultSet rs = statement.executeQuery(selectRevoked)) {
                while (rs.next()) {
                    revokedRows.add(
                            new String[] {
                                rs.getString(1), rs.getString(2), Long.toString(rs.getLong(3))
                            });
                }
            }
            for (String[] row : revokedRows) {
                revokedConsentAnchors.putIfAbsent(
                        row[0] + "|" + row[1], Long.parseLong(row[2]));
            }
            String reapply =
                    "UPDATE chat_consents SET revoked_at_ms=? WHERE player_uuid=? AND consent_id=?"
                            + " AND revoked_at_ms IS NULL";
            for (Map.Entry<String, Long> tombstone : revokedConsentAnchors.entrySet()) {
                String[] parts = tombstone.getKey().split("\\|", 2);
                if (parts.length != 2) {
                    continue;
                }
                try (PreparedStatement ps = conn.prepareStatement(reapply)) {
                    ps.setLong(1, tombstone.getValue());
                    ps.setString(2, parts[0]);
                    ps.setString(3, parts[1]);
                    ps.executeUpdate();
                }
            }
            conn.commit();
            committed = true;
        } finally {
            if (!committed) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                    // Surfaced by the outer handler.
                }
            }
            conn.setAutoCommit(true);
        }
        writeGenerationAnchors();
    }

    private Path generationAnchorFile() {
        Path fileName = databaseFile.getFileName();
        String name = (fileName == null ? "chat-ai.db" : fileName.toString()) + ".generations";
        return databaseFile.resolveSibling(name);
    }

    private static String anchorKey(UUID playerId, String consentId) {
        return playerId + "|" + consentId;
    }

    /**
     * Loads the sidecar anchors.
     *
     * @return {@code true} only when the file exists, is non-blank, carries our {@code v1}
     *     header and parses strictly. A {@code false} result means "unverifiable" (missing,
     *     blank, or foreign content); callers must fail closed when the database already has
     *     traces. Malformed numbered lines always throw {@link IOException} (fail closed).
     *     Unreadable files propagate {@link IOException} as well.
     */
    private boolean loadGenerationAnchors() throws IOException {
        historyAnchors.clear();
        revokedConsentAnchors.clear();
        Path anchor = generationAnchorFile();
        if (!Files.exists(anchor)) {
            return false;
        }
        List<String> lines = Files.readAllLines(anchor, StandardCharsets.UTF_8);
        boolean nonBlank = lines.stream().anyMatch(line -> !line.isBlank());
        if (!nonBlank || !ANCHOR_HEADER.equals(lines.get(0).trim())) {
            return false;
        }
        int index = 1;
        for (; index < lines.size(); index++) {
            String line = lines.get(index).trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\\s+");
            try {
                if (parts.length == 4 && "H".equals(parts[0])) {
                    UUID playerId = UUID.fromString(parts[1]);
                    long generation = Long.parseLong(parts[2]);
                    Long.parseLong(parts[3]);
                    historyAnchors.merge(playerId, generation, (a, b) -> Math.max(a, b));
                } else if (parts.length == 4 && "R".equals(parts[0])) {
                    UUID.fromString(parts[1]);
                    long revokedAtMs = Long.parseLong(parts[3]);
                    revokedConsentAnchors.put(parts[1] + "|" + parts[2], revokedAtMs);
                } else {
                    throw new IllegalArgumentException("malformed anchor line");
                }
            } catch (IllegalArgumentException malformed) {
                throw new IOException("malformed generation anchor file", malformed);
            }
        }
        return true;
    }

    /** Any durable trace in the mandated tables (used only for the virgin-database check). */
    private static boolean hasAnyDatabaseTraces(Connection conn) throws SQLException {
        String[] tables = {
            "chat_history_state",
            "chat_messages",
            "chat_consents",
            "chat_requests",
            "chat_usage",
            "chat_personas",
            "chat_budget_reservations",
            "chat_budget_ledger",
            "chat_meta"
        };
        try (Statement statement = conn.createStatement()) {
            for (String table : tables) {
                try (ResultSet rs =
                        statement.executeQuery("SELECT EXISTS(SELECT 1 FROM " + table + " LIMIT 1)")) {
                    if (rs.next() && rs.getInt(1) != 0) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private void writeGenerationAnchors() throws IOException {
        Map<String, String> lines = new TreeMap<>();
        for (Map.Entry<UUID, Long> entry : historyAnchors.entrySet()) {
            lines.put(
                    "H " + entry.getKey(),
                    "H " + entry.getKey() + " " + entry.getValue() + " " + System.currentTimeMillis());
        }
        for (Map.Entry<String, Long> entry : revokedConsentAnchors.entrySet()) {
            String key = entry.getKey();
            int separator = key.indexOf('|');
            if (separator <= 0 || separator == key.length() - 1) {
                continue;
            }
            String playerId = key.substring(0, separator);
            String consentId = key.substring(separator + 1);
            if (!isAnchorToken(playerId) || !isAnchorToken(consentId)) {
                continue;
            }
            lines.put(
                    "R " + playerId + " " + consentId,
                    "R " + playerId + " " + consentId + " " + entry.getValue());
        }
        StringBuilder content = new StringBuilder(ANCHOR_HEADER).append('\n');
        for (String line : lines.values()) {
            content.append(line).append('\n');
        }
        Path anchor = generationAnchorFile();
        Path parent = anchor.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = anchor.resolveSibling(anchor.getFileName().toString() + ".tmp");
        byte[] bytes = content.toString().getBytes(StandardCharsets.UTF_8);
        try (FileChannel channel =
                FileChannel.open(
                        temp,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE)) {
            channel.write(java.nio.ByteBuffer.wrap(bytes));
            channel.force(true);
        }
        try {
            Files.move(temp, anchor, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(temp, anchor, StandardCopyOption.REPLACE_EXISTING);
        }
        // Best-effort parent-directory fsync so the rename itself survives a power loss
        // (unsupported on some platforms, notably Windows directories; ignored there).
        Path anchorParent = anchor.toAbsolutePath().getParent();
        if (anchorParent != null) {
            try (FileChannel directory = FileChannel.open(anchorParent, StandardOpenOption.READ)) {
                directory.force(true);
            } catch (Exception ignored) {
                // Directory fsync is best-effort; the file contents were already forced.
            }
        }
    }

    private static boolean isAnchorToken(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c) || c == '|' || Character.isISOControl(c)) {
                return false;
            }
        }
        return true;
    }

    private static void bindConsent(PreparedStatement ps, ConsentRow row) throws SQLException {
        ps.setString(1, row.playerId().toString());
        ps.setString(2, row.consentId() == null ? "" : row.consentId());
        ps.setString(3, row.policyHash() == null ? "" : row.policyHash());
        ps.setString(4, row.provider() == null ? "" : row.provider());
        ps.setString(5, row.scope() == null ? "" : row.scope());
        ps.setString(6, row.approvedCategories() == null ? "" : row.approvedCategories());
        ps.setString(7, row.destination() == null ? "" : row.destination());
        ps.setString(8, row.model() == null ? "" : row.model());
        ps.setString(9, row.policyVersion() == null ? "" : row.policyVersion());
        ps.setString(10, row.consentText() == null ? "" : row.consentText());
        ps.setLong(11, row.grantedAtMs());
        ps.setLong(12, row.expiresAtMs());
        if (row.revokedAtMs() == null) {
            ps.setNull(13, java.sql.Types.INTEGER);
        } else {
            ps.setLong(13, row.revokedAtMs());
        }
    }

    private static void configurePragmas(Connection conn) throws SQLException {
        try (Statement statement = conn.createStatement()) {
            try (ResultSet rs = statement.executeQuery("PRAGMA journal_mode=WAL")) {
                if (!rs.next() || !"wal".equalsIgnoreCase(rs.getString(1))) {
                    throw new SQLException("journal_mode=WAL was not applied");
                }
            }
            statement.execute("PRAGMA synchronous=FULL");
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("PRAGMA busy_timeout=5000");
        }
        try (Statement statement = conn.createStatement();
                ResultSet rs = statement.executeQuery("PRAGMA synchronous")) {
            if (!rs.next() || rs.getInt(1) != 2) {
                throw new SQLException("synchronous=FULL was not applied");
            }
        }
    }

    private static void integrityCheck(Connection conn) throws SQLException {
        try (Statement statement = conn.createStatement();
                ResultSet rs = statement.executeQuery("PRAGMA integrity_check")) {
            int rows = 0;
            boolean ok = false;
            while (rs.next()) {
                rows++;
                ok = "ok".equalsIgnoreCase(rs.getString(1) == null ? "" : rs.getString(1).trim());
            }
            if (rows != 1 || !ok) {
                throw new SQLException("integrity_check failed");
            }
        }
    }

    private static <T> CompletableFuture<T> failedFuture(Throwable failure) {
        CompletableFuture<T> future = new CompletableFuture<>();
        future.completeExceptionally(failure);
        return future;
    }

    /** Carries checked failures from serial tasks through the unchecked supplyAsync boundary. */
    private static final class CompletionWrapper extends RuntimeException {
        CompletionWrapper(Throwable cause) {
            super(cause);
        }
    }
}
