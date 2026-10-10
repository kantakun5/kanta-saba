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
    private final Connection connection;

    public AuditSink(Path dbPath) {
        try {
            this.connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
            try (Statement st = connection.createStatement()) {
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
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public FuguErrorCode append(Map<String, ?> payload) {
        try {
            connection.setAutoCommit(false);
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
            connection.commit();
            return FuguErrorCode.OK;
        } catch (SQLException ex) {
            try {
                connection.rollback();
            } catch (SQLException ignored) {
            }
            throw new IllegalStateException(ex);
        } finally {
            try {
                connection.setAutoCommit(true);
            } catch (SQLException ignored) {
            }
        }
    }

    public long size() {
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM audit_entries")) {
            rs.next();
            return rs.getLong(1);
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public boolean verifyChain() {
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
        try {
            connection.close();
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
