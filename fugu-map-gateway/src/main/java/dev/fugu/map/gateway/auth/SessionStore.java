package dev.fugu.map.gateway.auth;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistent SQLite WAL session ledger ({@code map-gateway/sessions.db}).
 *
 * <p>All SQLite operations synchronize on {@code dbLock}. Revoked rows stay marked
 * {@code revoked = 1} across restarts so logged-out or revoked cookies never resurrect.
 */
public final class SessionStore implements AutoCloseable {
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int SESSION_ID_BYTES = 32;

    public record WebSession(
            String sessionId,
            String discordUserId,
            UUID mcUuid,
            String mcName,
            String discordName,
            long createdAtMs,
            long expiresAtMs,
            long lastVerifiedMs,
            boolean revoked) {
        public WebSession {
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(discordUserId, "discordUserId");
            Objects.requireNonNull(mcUuid, "mcUuid");
            Objects.requireNonNull(mcName, "mcName");
            Objects.requireNonNull(discordName, "discordName");
        }
    }

    private final Path dbPath;
    private final Object dbLock = new Object();
    private final Connection connection;
    private volatile boolean closed;

    public SessionStore(Path dbPath) {
        this.dbPath = Objects.requireNonNull(dbPath, "dbPath");
        try {
            Path parent = dbPath.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException ex) {
            throw new RuntimeException("failed to create session db directory for " + dbPath, ex);
        }
        Connection conn;
        try {
            Class.forName("org.sqlite.JDBC");
            conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
        } catch (ClassNotFoundException | SQLException ex) {
            throw new RuntimeException("failed to open session database at " + dbPath, ex);
        }
        try {
            initializeSchema(conn);
        } catch (SQLException ex) {
            closeQuietly(conn);
            throw new RuntimeException("failed to initialize session database at " + dbPath, ex);
        }
        this.connection = conn;
    }

    private static void initializeSchema(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            // PRAGMA busy_timeout=5000 MUST execute before journal_mode=WAL.
            st.execute("PRAGMA busy_timeout = 5000");
            st.execute("PRAGMA journal_mode = WAL");
            st.execute("PRAGMA synchronous = NORMAL");
            st.execute("PRAGMA foreign_keys = ON");
        }
        try (Statement st = conn.createStatement()) {
            st.execute(
                    "CREATE TABLE IF NOT EXISTS web_sessions ("
                            + "session_id TEXT PRIMARY KEY, "
                            + "discord_user_id TEXT NOT NULL, "
                            + "mc_uuid TEXT NOT NULL, "
                            + "mc_name TEXT NOT NULL, "
                            + "discord_name TEXT NOT NULL, "
                            + "created_at_ms INTEGER NOT NULL, "
                            + "expires_at_ms INTEGER NOT NULL, "
                            + "last_verified_ms INTEGER NOT NULL, "
                            + "revoked INTEGER NOT NULL DEFAULT 0)");
            st.execute(
                    "CREATE INDEX IF NOT EXISTS idx_web_sessions_discord_user "
                            + "ON web_sessions(discord_user_id)");
            st.execute(
                    "CREATE INDEX IF NOT EXISTS idx_web_sessions_mc_uuid "
                            + "ON web_sessions(mc_uuid)");
            st.execute(
                    "CREATE INDEX IF NOT EXISTS idx_web_sessions_expires_at "
                            + "ON web_sessions(expires_at_ms)");
        }
    }

    public WebSession createSession(
            String discordUserId,
            UUID mcUuid,
            String mcName,
            String discordName,
            long nowMs,
            long ttlMs) {
        Objects.requireNonNull(discordUserId, "discordUserId");
        Objects.requireNonNull(mcUuid, "mcUuid");
        Objects.requireNonNull(mcName, "mcName");
        Objects.requireNonNull(discordName, "discordName");
        if (discordUserId.isBlank()) {
            throw new IllegalArgumentException("discordUserId must not be blank");
        }
        if (ttlMs <= 0L) {
            throw new IllegalArgumentException("ttlMs must be > 0");
        }
        String sessionId = generateSessionId();
        long expiresAtMs = safeAdd(nowMs, ttlMs);
        WebSession session = new WebSession(
                sessionId, discordUserId, mcUuid, mcName, discordName, nowMs, expiresAtMs, nowMs, false);
        synchronized (dbLock) {
            ensureOpen();
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO web_sessions (session_id, discord_user_id, mc_uuid, mc_name, "
                            + "discord_name, created_at_ms, expires_at_ms, last_verified_ms, revoked) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0)")) {
                ps.setString(1, session.sessionId());
                ps.setString(2, session.discordUserId());
                ps.setString(3, session.mcUuid().toString());
                ps.setString(4, session.mcName());
                ps.setString(5, session.discordName());
                ps.setLong(6, session.createdAtMs());
                ps.setLong(7, session.expiresAtMs());
                ps.setLong(8, session.lastVerifiedMs());
                ps.executeUpdate();
                return session;
            } catch (SQLException ex) {
                throw new RuntimeException("failed to insert web session", ex);
            }
        }
    }

    public Optional<WebSession> findValidSession(String sessionId, long nowMs) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        synchronized (dbLock) {
            ensureOpen();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT session_id, discord_user_id, mc_uuid, mc_name, discord_name, "
                            + "created_at_ms, expires_at_ms, last_verified_ms, revoked "
                            + "FROM web_sessions WHERE session_id = ? AND revoked = 0 AND expires_at_ms > ?")) {
                ps.setString(1, sessionId);
                ps.setLong(2, nowMs);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readRow(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new RuntimeException("failed to query valid web session", ex);
            }
        }
    }

    public Optional<WebSession> findById(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        synchronized (dbLock) {
            ensureOpen();
            return findByIdLocked(sessionId);
        }
    }

    public Optional<WebSession> touchSession(
            String sessionId, long nowMs, long ttlMs, long maxLifetimeMs, boolean updateLastVerified) {
        if (sessionId == null || sessionId.isBlank() || ttlMs <= 0L || maxLifetimeMs <= 0L) {
            return Optional.empty();
        }
        synchronized (dbLock) {
            ensureOpen();
            Optional<WebSession> existingOpt = findByIdLocked(sessionId);
            if (existingOpt.isEmpty()) {
                return Optional.empty();
            }
            WebSession existing = existingOpt.get();
            if (existing.revoked() || nowMs >= existing.expiresAtMs()) {
                return Optional.empty();
            }
            long hardCap = safeAdd(existing.createdAtMs(), maxLifetimeMs);
            if (nowMs >= hardCap) {
                return Optional.empty();
            }
            long candidateExpiry = safeAdd(nowMs, ttlMs);
            long newExpiresAt = Math.min(candidateExpiry, hardCap);
            if (newExpiresAt < existing.expiresAtMs() && existing.expiresAtMs() <= hardCap) {
                newExpiresAt = existing.expiresAtMs();
            }
            long newLastVerified = updateLastVerified ? Math.max(existing.lastVerifiedMs(), nowMs) : existing.lastVerifiedMs();
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE web_sessions SET expires_at_ms = ?, last_verified_ms = ? "
                            + "WHERE session_id = ? AND revoked = 0")) {
                ps.setLong(1, newExpiresAt);
                ps.setLong(2, newLastVerified);
                ps.setString(3, sessionId);
                int updated = ps.executeUpdate();
                if (updated == 0) {
                    return Optional.empty();
                }
                return Optional.of(new WebSession(
                        existing.sessionId(),
                        existing.discordUserId(),
                        existing.mcUuid(),
                        existing.mcName(),
                        existing.discordName(),
                        existing.createdAtMs(),
                        newExpiresAt,
                        newLastVerified,
                        false));
            } catch (SQLException ex) {
                throw new RuntimeException("failed to touch web session", ex);
            }
        }
    }

    public Optional<WebSession> markVerified(String sessionId, long verifiedAtMs) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        synchronized (dbLock) {
            ensureOpen();
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE web_sessions SET last_verified_ms = ? "
                            + "WHERE session_id = ? AND revoked = 0 AND expires_at_ms > ?")) {
                ps.setLong(1, verifiedAtMs);
                ps.setString(2, sessionId);
                ps.setLong(3, verifiedAtMs);
                int updated = ps.executeUpdate();
                if (updated == 0) {
                    return Optional.empty();
                }
                return findByIdLocked(sessionId);
            } catch (SQLException ex) {
                throw new RuntimeException("failed to mark web session verified", ex);
            }
        }
    }

    public boolean revokeSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }
        synchronized (dbLock) {
            ensureOpen();
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE web_sessions SET revoked = 1 WHERE session_id = ? AND revoked = 0")) {
                ps.setString(1, sessionId);
                return ps.executeUpdate() > 0;
            } catch (SQLException ex) {
                throw new RuntimeException("failed to revoke web session", ex);
            }
        }
    }

    public List<String> revokeByMcUuid(UUID mcUuid) {
        if (mcUuid == null) {
            return List.of();
        }
        return revokeByColumn("mc_uuid", mcUuid.toString());
    }

    public List<String> revokeByDiscordId(String discordUserId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return List.of();
        }
        return revokeByColumn("discord_user_id", discordUserId);
    }

    public List<WebSession> findSessionsNeedingReverify(long nowMs, long reverifyIntervalMs) {
        long threshold = nowMs - Math.max(0L, reverifyIntervalMs);
        synchronized (dbLock) {
            ensureOpen();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT session_id, discord_user_id, mc_uuid, mc_name, discord_name, "
                            + "created_at_ms, expires_at_ms, last_verified_ms, revoked "
                            + "FROM web_sessions WHERE revoked = 0 AND expires_at_ms > ? AND last_verified_ms <= ?")) {
                ps.setLong(1, nowMs);
                ps.setLong(2, threshold);
                List<WebSession> out = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(readRow(rs));
                    }
                }
                return List.copyOf(out);
            } catch (SQLException ex) {
                throw new RuntimeException("failed to query sessions needing reverify", ex);
            }
        }
    }

    public int purgeExpired(long nowMs) {
        synchronized (dbLock) {
            ensureOpen();
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM web_sessions WHERE expires_at_ms <= ?")) {
                ps.setLong(1, nowMs);
                return ps.executeUpdate();
            } catch (SQLException ex) {
                throw new RuntimeException("failed to purge expired web sessions", ex);
            }
        }
    }

    public Path dbPath() {
        return dbPath;
    }

    @Override
    public void close() {
        synchronized (dbLock) {
            if (closed) {
                return;
            }
            closed = true;
            try (Statement st = connection.createStatement()) {
                st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            } catch (SQLException ignored) {
                // best effort on shutdown
            }
            closeQuietly(connection);
        }
    }

    private Optional<WebSession> findByIdLocked(String sessionId) {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT session_id, discord_user_id, mc_uuid, mc_name, discord_name, "
                        + "created_at_ms, expires_at_ms, last_verified_ms, revoked "
                        + "FROM web_sessions WHERE session_id = ?")) {
            ps.setString(1, sessionId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readRow(rs)) : Optional.empty();
            }
        } catch (SQLException ex) {
            throw new RuntimeException("failed to find web session by id", ex);
        }
    }

    private List<String> revokeByColumn(String columnName, String value) {
        synchronized (dbLock) {
            ensureOpen();
            boolean prevAutoCommit = true;
            try {
                prevAutoCommit = connection.getAutoCommit();
                connection.setAutoCommit(false);
                List<String> revokedIds = new ArrayList<>();
                try (PreparedStatement select = connection.prepareStatement(
                        "SELECT session_id FROM web_sessions WHERE " + columnName + " = ? AND revoked = 0")) {
                    select.setString(1, value);
                    try (ResultSet rs = select.executeQuery()) {
                        while (rs.next()) {
                            revokedIds.add(rs.getString(1));
                        }
                    }
                }
                if (!revokedIds.isEmpty()) {
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE web_sessions SET revoked = 1 WHERE " + columnName + " = ? AND revoked = 0")) {
                        update.setString(1, value);
                        update.executeUpdate();
                    }
                }
                connection.commit();
                return List.copyOf(revokedIds);
            } catch (SQLException ex) {
                try {
                    connection.rollback();
                } catch (SQLException suppressed) {
                    ex.addSuppressed(suppressed);
                }
                throw new RuntimeException("failed to revoke sessions by " + columnName, ex);
            } finally {
                try {
                    connection.setAutoCommit(prevAutoCommit);
                } catch (SQLException ignored) {
                    // best effort
                }
            }
        }
    }

    private static WebSession readRow(ResultSet rs) throws SQLException {
        return new WebSession(
                rs.getString(1),
                rs.getString(2),
                UUID.fromString(rs.getString(3)),
                rs.getString(4),
                rs.getString(5),
                rs.getLong(6),
                rs.getLong(7),
                rs.getLong(8),
                rs.getInt(9) != 0);
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("SessionStore is closed");
        }
    }

    private static String generateSessionId() {
        byte[] buf = new byte[SESSION_ID_BYTES];
        SECURE_RANDOM.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    private static long safeAdd(long a, long b) {
        if (b > 0 && a > Long.MAX_VALUE - b) {
            return Long.MAX_VALUE;
        }
        if (b < 0 && a < Long.MIN_VALUE - b) {
            return Long.MIN_VALUE;
        }
        return a + b;
    }

    private static void closeQuietly(Connection conn) {
        if (conn != null) {
            try {
                conn.close();
            } catch (SQLException ignored) {
                // best effort
            }
        }
    }
}
