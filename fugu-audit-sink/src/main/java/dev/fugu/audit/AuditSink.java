package dev.fugu.audit;

import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.error.FuguErrorCode;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.Map;

/** Append-only external audit sink backed by SQLite. */
public final class AuditSink implements AutoCloseable {
    private final Object dbLock = new Object();
    private final Connection connection;

    public AuditSink(Path dbPath) {
        try {
            if (dbPath.toAbsolutePath().getParent() != null) {
                java.nio.file.Files.createDirectories(dbPath.toAbsolutePath().getParent());
            }
            this.connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
            try (Statement st = connection.createStatement()) {
                st.execute("PRAGMA busy_timeout=5000");
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=FULL");
                st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS audit_entries (
                          sequence INTEGER NOT NULL PRIMARY KEY,
                          entry_hash TEXT NOT NULL,
                          prev_hash TEXT NOT NULL,
                          payload_json TEXT NOT NULL,
                          created_at_utc TEXT NOT NULL
                        ) STRICT
                        """);
            }
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    public FuguErrorCode append(Map<String, ?> payload) {
        synchronized (dbLock) {
            try (Statement tx = connection.createStatement()) {
                tx.execute("BEGIN IMMEDIATE");
                try {
                    long next = nextSequence();
                    String prevHash = next == 1L ? "GENESIS" : latestHash();
                    String payloadJson = CanonicalJson.encode(payload);
                    String entryHash = Sha256.hexOfUtf8(next + "|" + prevHash + "|" + payloadJson);
                    try (PreparedStatement ps =
                            connection.prepareStatement(
                                    """
                                    INSERT INTO audit_entries(sequence, entry_hash, prev_hash, payload_json, created_at_utc)
                                    VALUES (?, ?, ?, ?, ?)
                                    """)) {
                        ps.setLong(1, next);
                        ps.setString(2, entryHash);
                        ps.setString(3, prevHash);
                        ps.setString(4, payloadJson);
                        ps.setString(5, Instant.now().toString());
                        ps.executeUpdate();
                    }
                    tx.execute("COMMIT");
                    return FuguErrorCode.OK;
                } catch (SQLException | RuntimeException ex) {
                    try {
                        tx.execute("ROLLBACK");
                    } catch (SQLException ignored) {
                    }
                    throw ex;
                }
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    public long size() {
        synchronized (dbLock) {
            try (Statement st = connection.createStatement();
                    ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM audit_entries")) {
                rs.next();
                return rs.getLong(1);
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    public boolean verifyChain() {
        synchronized (dbLock) {
            try (Statement st = connection.createStatement();
                    ResultSet rs =
                            st.executeQuery(
                                    "SELECT sequence, entry_hash, prev_hash, payload_json FROM audit_entries ORDER BY sequence")) {
                String expectedPrev = "GENESIS";
                long expectedSeq = 1L;
                while (rs.next()) {
                    long seq = rs.getLong(1);
                    String entryHash = rs.getString(2);
                    String prevHash = rs.getString(3);
                    String payload = rs.getString(4);
                    if (seq != expectedSeq || !expectedPrev.equals(prevHash)) {
                        return false;
                    }
                    String recomputed = Sha256.hexOfUtf8(seq + "|" + prevHash + "|" + payload);
                    if (!recomputed.equals(entryHash)) {
                        return false;
                    }
                    expectedPrev = entryHash;
                    expectedSeq++;
                }
                return true;
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    private long nextSequence() throws SQLException {
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT COALESCE(MAX(sequence), 0) + 1 FROM audit_entries")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private String latestHash() throws SQLException {
        try (Statement st = connection.createStatement();
                ResultSet rs =
                        st.executeQuery(
                                "SELECT entry_hash FROM audit_entries ORDER BY sequence DESC LIMIT 1")) {
            if (!rs.next()) {
                return "GENESIS";
            }
            return rs.getString(1);
        }
    }

    @Override
    public void close() {
        synchronized (dbLock) {
            try {
                connection.close();
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }
}
