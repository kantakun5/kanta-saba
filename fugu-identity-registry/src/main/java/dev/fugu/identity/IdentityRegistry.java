package dev.fugu.identity;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.PersonId;
import dev.fugu.contracts.ids.PrincipalId;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.Optional;

/**
 * Minimal authoritative identity registry (separate SQLite).
 */
public final class IdentityRegistry implements AutoCloseable {
    private final Object dbLock = new Object();
    private final Connection connection;

    public IdentityRegistry(Path dbPath) {
        try {
            if (dbPath.toAbsolutePath().getParent() != null) {
                java.nio.file.Files.createDirectories(dbPath.toAbsolutePath().getParent());
            }
            this.connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
            try (Statement st = connection.createStatement()) {
                st.execute("PRAGMA busy_timeout=5000");
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=FULL");
                st.execute("PRAGMA foreign_keys=ON");
                st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS registry_meta (
                          id INTEGER NOT NULL PRIMARY KEY CHECK (id = 1),
                          revision INTEGER NOT NULL CHECK (revision >= 1)
                        ) STRICT
                        """);
                st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS person_bindings (
                          principal_id TEXT NOT NULL PRIMARY KEY,
                          person_id TEXT NOT NULL,
                          active INTEGER NOT NULL CHECK (active IN (0, 1)),
                          tombstoned INTEGER NOT NULL CHECK (tombstoned IN (0, 1)),
                          updated_at_utc TEXT NOT NULL
                        ) STRICT
                        """);
                st.execute(
                        "INSERT OR IGNORE INTO registry_meta(id, revision) VALUES (1, 1)");
            }
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    public long revision() {
        synchronized (dbLock) {
            try (Statement st = connection.createStatement();
                    ResultSet rs = st.executeQuery("SELECT revision FROM registry_meta WHERE id = 1")) {
                rs.next();
                return rs.getLong(1);
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    public FuguErrorCode bind(PrincipalId principalId, PersonId personId) {
        synchronized (dbLock) {
            try (Statement tx = connection.createStatement()) {
                tx.execute("BEGIN IMMEDIATE");
                try {
                    try (PreparedStatement existing =
                            connection.prepareStatement(
                                    "SELECT person_id, active, tombstoned FROM person_bindings WHERE principal_id = ?")) {
                        existing.setString(1, principalId.value());
                        try (ResultSet rs = existing.executeQuery()) {
                            if (rs.next()) {
                                if (rs.getInt("tombstoned") == 1) {
                                    tx.execute("ROLLBACK");
                                    return FuguErrorCode.PERMISSION_DENIED;
                                }
                                if (!personId.value().equals(rs.getString("person_id"))) {
                                    tx.execute("ROLLBACK");
                                    return FuguErrorCode.IDEMPOTENCY_CONFLICT;
                                }
                                tx.execute("ROLLBACK");
                                return FuguErrorCode.OK;
                            }
                        }
                    }
                    try (PreparedStatement ins =
                            connection.prepareStatement(
                                    """
                                    INSERT INTO person_bindings(principal_id, person_id, active, tombstoned, updated_at_utc)
                                    VALUES (?, ?, 1, 0, ?)
                                    """)) {
                        ins.setString(1, principalId.value());
                        ins.setString(2, personId.value());
                        ins.setString(3, Instant.now().toString());
                        ins.executeUpdate();
                    }
                    bumpRevision();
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

    public Optional<PersonId> resolve(PrincipalId principalId) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connection.prepareStatement(
                            """
                            SELECT person_id FROM person_bindings
                            WHERE principal_id = ? AND active = 1 AND tombstoned = 0
                            """)) {
                ps.setString(1, principalId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    return Optional.of(new PersonId(rs.getString(1)));
                }
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    private void bumpRevision() throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("UPDATE registry_meta SET revision = revision + 1 WHERE id = 1");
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
