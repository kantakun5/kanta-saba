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
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Minimal authoritative identity registry (separate SQLite).
 *
 * <p>All access to the single {@link Connection} is serialized on {@code dbLock} so concurrent
 * callers (bind/resolve/revision/findActivePrincipals/close) cannot interleave statements or
 * transactions on the shared connection. The database runs in WAL mode with a busy timeout so a
 * briefly locked file degrades to waiting instead of failing.
 */
public final class IdentityRegistry implements AutoCloseable {
    private final Object dbLock = new Object();
    private final Connection connection;

    public IdentityRegistry(Path dbPath) {
        Connection connection = null;
        try {
            connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
            synchronized (dbLock) {
                try (Statement st = connection.createStatement()) {
                    st.execute("PRAGMA busy_timeout=5000");
                    st.execute("PRAGMA journal_mode=WAL");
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
                    st.execute(
                            "CREATE INDEX IF NOT EXISTS idx_person_bindings_person_id"
                                    + " ON person_bindings(person_id)");
                }
            }
        } catch (SQLException ex) {
            if (connection != null) {
                try {
                    connection.close();
                } catch (SQLException closeEx) {
                    ex.addSuppressed(closeEx);
                }
            }
            throw new IllegalStateException(ex);
        }
        this.connection = connection;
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
            Objects.requireNonNull(principalId, "principalId");
            Objects.requireNonNull(personId, "personId");
            boolean committed = false;
            try {
                connection.setAutoCommit(false);
                try (PreparedStatement existing =
                        connection.prepareStatement(
                                "SELECT person_id, active, tombstoned FROM person_bindings WHERE principal_id = ?")) {
                    existing.setString(1, principalId.value());
                    try (ResultSet rs = existing.executeQuery()) {
                        if (rs.next()) {
                            if (rs.getInt("tombstoned") == 1) {
                                connection.rollback();
                                return FuguErrorCode.PERMISSION_DENIED;
                            }
                            if (!personId.value().equals(rs.getString("person_id"))) {
                                connection.rollback();
                                return FuguErrorCode.IDEMPOTENCY_CONFLICT;
                            }
                            connection.rollback();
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
                connection.commit();
                committed = true;
                return FuguErrorCode.OK;
            } catch (SQLException ex) {
                try {
                    connection.rollback();
                } catch (SQLException ignored) {
                }
                throw new IllegalStateException(ex);
            } finally {
                if (!committed) {
                    try {
                        connection.rollback();
                    } catch (SQLException ignored) {
                    }
                }
                try {
                    connection.setAutoCommit(true);
                } catch (SQLException ignored) {
                }
            }
        }
    }

    public Optional<PersonId> resolve(PrincipalId principalId) {
        synchronized (dbLock) {
            Objects.requireNonNull(principalId, "principalId");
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

    /**
     * Reverse lookup: every active, non-tombstoned principal currently bound to {@code personId},
     * ordered by {@code principal_id} ascending. The returned list is immutable.
     */
    public List<PrincipalId> findActivePrincipals(PersonId personId) {
        synchronized (dbLock) {
            Objects.requireNonNull(personId, "personId");
            try (PreparedStatement ps =
                    connection.prepareStatement(
                            """
                            SELECT principal_id FROM person_bindings
                            WHERE person_id = ? AND active = 1 AND tombstoned = 0
                            ORDER BY principal_id ASC
                            """)) {
                ps.setString(1, personId.value());
                List<PrincipalId> principals = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        principals.add(new PrincipalId(rs.getString(1)));
                    }
                }
                return List.copyOf(principals);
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
