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
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Minimal authoritative identity registry (separate SQLite).
 *
 * <p>B-134 adds operator-facing conflict recovery: {@link #unbind(String)}, {@link
 * #rebind(String, String)} and {@link #tombstone(String)}. Removed bindings are deleted inside a
 * transaction so the same principal can be adopted again, and every removal is written to an audit
 * table for later inspection.
 */
public final class IdentityRegistry implements AutoCloseable {
    /** Outcome of {@link #rebind(String, String)}. */
    public enum RebindStatus {
        /** principal or person id was blank. */
        INVALID,
        /** no previous binding existed; a new binding was created. */
        CREATED,
        /** an existing binding was moved to another person id. */
        REBOUND,
        /** the principal was already bound to the requested person id. */
        UNCHANGED
    }

    /** Result of {@link #rebind(String, String)}. */
    public record RebindResult(
            RebindStatus status,
            String principal,
            String personId,
            String previousPersonId,
            long revision) {
        public boolean changed() {
            return status == RebindStatus.CREATED || status == RebindStatus.REBOUND;
        }
    }

    /** One row of the removal audit trail (unbind / tombstone / rebind). */
    public record AuditEntry(String principalId, String personId, String action, String atUtc) {}

    private static final String MC_PREFIX = "mc:";
    private static final String DISCORD_PREFIX = "discord:";
    private static final Pattern CANONICAL_UUID_PATTERN =
            Pattern.compile(
                    "\\A[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\z");
    private static final Pattern DISCORD_SNOWFLAKE_PATTERN = Pattern.compile("\\A[0-9]{17,20}\\z");
    private static final Pattern PERSON_ID_PATTERN = Pattern.compile("\\A[A-Za-z0-9._:-]{1,64}\\z");

    private final Object dbLock = new Object();
    private final Connection connection;

    /**
     * Validates and normalizes {@code mc:<uuid>} (canonical 36-char UUID, lowercased) or {@code
     * discord:<id>} (17-20 digit decimal Snowflake).
     */
    public static Optional<String> normalizeAndValidatePrincipal(String principal) {
        if (principal == null || principal.isEmpty()) {
            return Optional.empty();
        }
        if (principal.startsWith(MC_PREFIX)) {
            String rawUuid = principal.substring(MC_PREFIX.length());
            if (rawUuid.length() != 36 || !CANONICAL_UUID_PATTERN.matcher(rawUuid).matches()) {
                return Optional.empty();
            }
            try {
                UUID parsed = UUID.fromString(rawUuid);
                return Optional.of(MC_PREFIX + parsed.toString());
            } catch (IllegalArgumentException ignored) {
                return Optional.empty();
            }
        }
        if (principal.startsWith(DISCORD_PREFIX)) {
            String rawSnowflake = principal.substring(DISCORD_PREFIX.length());
            if (!DISCORD_SNOWFLAKE_PATTERN.matcher(rawSnowflake).matches()) {
                return Optional.empty();
            }
            return Optional.of(DISCORD_PREFIX + rawSnowflake);
        }
        return Optional.empty();
    }

    /** Validates {@code personId}: 1-64 chars of {@code [A-Za-z0-9._:-]}, no whitespace. */
    public static boolean isValidPersonId(String personId) {
        return personId != null && PERSON_ID_PATTERN.matcher(personId).matches();
    }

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
                // B-134: keep a short audit trail of removed bindings for operators.
                st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS binding_audit (
                          id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                          principal_id TEXT NOT NULL,
                          person_id TEXT NOT NULL,
                          action TEXT NOT NULL,
                          at_utc TEXT NOT NULL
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
                    rollbackQuietly(tx);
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

    /** Convenience lookup for operators: {@code mc:<uuid>} / {@code discord:<id>} -> person id. */
    public Optional<String> findByPrincipal(String principal) {
        Optional<String> normalized = normalizeAndValidatePrincipal(principal);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connection.prepareStatement(
                            """
                            SELECT person_id FROM person_bindings
                            WHERE principal_id = ? AND active = 1 AND tombstoned = 0
                            """)) {
                ps.setString(1, normalized.get());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(rs.getString(1)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    /** Every principal currently bound to {@code personId}, in stable order. */
    public List<String> listPrincipals(String personId) {
        if (!isValidPersonId(personId)) {
            return List.of();
        }
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connection.prepareStatement(
                            """
                            SELECT principal_id FROM person_bindings
                            WHERE person_id = ? AND active = 1 AND tombstoned = 0
                            ORDER BY principal_id
                            """)) {
                ps.setString(1, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    List<String> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(rs.getString(1));
                    }
                    return List.copyOf(out);
                }
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    /**
     * Removes the binding for {@code principal} inside a transaction.
     *
     * @return number of removed rows (0 or 1)
     */
    public int unbind(String principal) {
        Optional<String> normalized = normalizeAndValidatePrincipal(principal);
        if (normalized.isEmpty()) {
            return 0;
        }
        String key = normalized.get();
        synchronized (dbLock) {
            try (Statement tx = connection.createStatement()) {
                tx.execute("BEGIN IMMEDIATE");
                try {
                    String person = personOf(key);
                    if (person == null) {
                        tx.execute("ROLLBACK");
                        return 0;
                    }
                    int deleted;
                    try (PreparedStatement del =
                            connection.prepareStatement(
                                    "DELETE FROM person_bindings WHERE principal_id = ?")) {
                        del.setString(1, key);
                        deleted = del.executeUpdate();
                    }
                    if (deleted > 0) {
                        audit(key, person, "unbind");
                        bumpRevision();
                    }
                    tx.execute("COMMIT");
                    return deleted;
                } catch (SQLException | RuntimeException ex) {
                    rollbackQuietly(tx);
                    throw ex;
                }
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    /**
     * Safely moves (or creates) the binding of {@code principal} to {@code targetPersonId} inside a
     * transaction after checking the current state.
     */
    public RebindResult rebind(String principal, String targetPersonId) {
        Optional<String> normalized = normalizeAndValidatePrincipal(principal);
        if (normalized.isEmpty() || !isValidPersonId(targetPersonId)) {
            return new RebindResult(
                    RebindStatus.INVALID, principal, targetPersonId, null, revision());
        }
        String key = normalized.get();
        String target = targetPersonId;
        synchronized (dbLock) {
            try (Statement tx = connection.createStatement()) {
                tx.execute("BEGIN IMMEDIATE");
                try {
                    String previous = personOf(key);
                    if (previous != null && previous.equals(target)) {
                        tx.execute("ROLLBACK");
                        return new RebindResult(
                                RebindStatus.UNCHANGED, key, target, previous, revision());
                    }
                    if (previous == null) {
                        try (PreparedStatement ins =
                                connection.prepareStatement(
                                        """
                                        INSERT INTO person_bindings(principal_id, person_id, active, tombstoned, updated_at_utc)
                                        VALUES (?, ?, 1, 0, ?)
                                        """)) {
                            ins.setString(1, key);
                            ins.setString(2, target);
                            ins.setString(3, Instant.now().toString());
                            ins.executeUpdate();
                        }
                        audit(key, target, "rebind-create");
                        bumpRevision();
                        long rev = readRevision();
                        tx.execute("COMMIT");
                        return new RebindResult(RebindStatus.CREATED, key, target, null, rev);
                    }
                    try (PreparedStatement upd =
                            connection.prepareStatement(
                                    """
                                    UPDATE person_bindings
                                    SET person_id = ?, active = 1, tombstoned = 0, updated_at_utc = ?
                                    WHERE principal_id = ?
                                    """)) {
                        upd.setString(1, target);
                        upd.setString(2, Instant.now().toString());
                        upd.setString(3, key);
                        upd.executeUpdate();
                    }
                    audit(key, target, "rebind");
                    bumpRevision();
                    long rev = readRevision();
                    tx.execute("COMMIT");
                    return new RebindResult(RebindStatus.REBOUND, key, target, previous, rev);
                } catch (SQLException | RuntimeException ex) {
                    rollbackQuietly(tx);
                    throw ex;
                }
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    /**
     * Removes every principal binding under {@code personId} inside a transaction so the accounts can
     * be linked again from scratch.
     *
     * @return number of removed bindings
     */
    public int tombstone(String personId) {
        if (!isValidPersonId(personId)) {
            return 0;
        }
        String target = personId;
        synchronized (dbLock) {
            try (Statement tx = connection.createStatement()) {
                tx.execute("BEGIN IMMEDIATE");
                try {
                    List<String> principals = new ArrayList<>();
                    try (PreparedStatement ps =
                            connection.prepareStatement(
                                    """
                                    SELECT principal_id FROM person_bindings
                                    WHERE person_id = ?
                                    ORDER BY principal_id
                                    """)) {
                        ps.setString(1, target);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                principals.add(rs.getString(1));
                            }
                        }
                    }
                    if (principals.isEmpty()) {
                        tx.execute("ROLLBACK");
                        return 0;
                    }
                    int deleted;
                    try (PreparedStatement del =
                            connection.prepareStatement(
                                    "DELETE FROM person_bindings WHERE person_id = ?")) {
                        del.setString(1, target);
                        deleted = del.executeUpdate();
                    }
                    for (String principal : principals) {
                        audit(principal, target, "tombstone");
                    }
                    if (deleted > 0) {
                        bumpRevision();
                    }
                    tx.execute("COMMIT");
                    return deleted;
                } catch (SQLException | RuntimeException ex) {
                    rollbackQuietly(tx);
                    throw ex;
                }
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    /** Audit trail for {@code personId} (newest last). */
    public List<AuditEntry> auditForPerson(String personId) {
        if (!isValidPersonId(personId)) {
            return List.of();
        }
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connection.prepareStatement(
                            """
                            SELECT principal_id, person_id, action, at_utc FROM binding_audit
                            WHERE person_id = ?
                            ORDER BY id
                            """)) {
                ps.setString(1, personId);
                try (ResultSet rs = ps.executeQuery()) {
                    List<AuditEntry> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(
                                new AuditEntry(
                                        rs.getString(1),
                                        rs.getString(2),
                                        rs.getString(3),
                                        rs.getString(4)));
                    }
                    return List.copyOf(out);
                }
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    private String personOf(String principal) throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement(
                        "SELECT person_id FROM person_bindings WHERE principal_id = ?")) {
            ps.setString(1, principal);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private void audit(String principal, String person, String action) throws SQLException {
        try (PreparedStatement ins =
                connection.prepareStatement(
                        """
                        INSERT INTO binding_audit(principal_id, person_id, action, at_utc)
                        VALUES (?, ?, ?, ?)
                        """)) {
            ins.setString(1, principal);
            ins.setString(2, person);
            ins.setString(3, action);
            ins.setString(4, Instant.now().toString());
            ins.executeUpdate();
        }
    }

    private void bumpRevision() throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.executeUpdate("UPDATE registry_meta SET revision = revision + 1 WHERE id = 1");
        }
    }

    private long readRevision() throws SQLException {
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT revision FROM registry_meta WHERE id = 1")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static void rollbackQuietly(Statement tx) {
        try {
            tx.execute("ROLLBACK");
        } catch (SQLException ignored) {
            // nothing to do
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
