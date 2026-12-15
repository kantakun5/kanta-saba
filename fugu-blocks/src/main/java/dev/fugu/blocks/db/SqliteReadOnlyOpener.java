package dev.fugu.blocks.db;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import java.util.Properties;
import org.sqlite.SQLiteConfig;

/**
 * Read-only SQLite openers under SQLite WAL section 5 / URI rules
 * (B-233b design 2.1 / 2.2.1). Two -- and only two -- legal routes to an
 * existing database file:
 *
 * <ol>
 *   <li><b>{@code immutable=1}</b>: only with a {@link QuiescenceProof} proving
 *       continuous writer exclusion <em>and</em> target identity (fileKey/size)
 *       across the read, plus a clean quiescent state ({@code -wal} absent or
 *       0 B and {@code -shm} absent). {@code immutable=1} never creates
 *       quiescence by itself; without proof it is refused outright.</li>
 *   <li><b>Approved single-generation inspection copy set</b>: the original is
 *       never opened; only a copy set ({@code .db} + sidecars of one generation,
 *       captured at one quiescent point and approved as {@link InspectionCopySet})
 *       is opened {@code SQLITE_OPEN_READONLY} with {@code PRAGMA query_only=ON}
 *       in an isolated directory.</li>
 * </ol>
 *
 * <p>Direct WAL connections to a running {@code fugu-core.db} original are
 * forbidden at every phase (startup and runtime): use quiescence-proved
 * immutable reads or an approved same-cross-section copy set, else the caller
 * must halt as UNREADABLE_UNKNOWN. Before/after sidecar + identity snapshots
 * are taken on every route; any original-directory {@code -wal}/{@code -shm}
 * appearance or identity drift closes the connection and fails.
 */
public final class SqliteReadOnlyOpener {
    private SqliteReadOnlyOpener() {}

    /**
     * Continuous-exclusion + identity proof for the immutable route. The holder
     * guarantees no writer process can touch the target from before the read
     * until after it, and that fileKey/size can be re-verified afterwards.
     */
    public record QuiescenceProof(
            String proofId, Path dbPath, String holderId,
            FileIdentity expectedIdentity, String expectedSha256) {
        public QuiescenceProof {
            Objects.requireNonNull(proofId, "proofId");
            Objects.requireNonNull(dbPath, "dbPath");
            Objects.requireNonNull(holderId, "holderId");
            if (proofId.isBlank() || holderId.isBlank()) {
                throw new IllegalArgumentException("quiescence proofId/holderId must not be blank");
            }
            requireBoundSha256(expectedSha256);
        }

        /** Legacy unbound proof (3-arg): compatible with existing callers. */
        public QuiescenceProof(String proofId, Path dbPath, String holderId) {
            this(proofId, dbPath, holderId, null, null);
        }

        /** Strict proof bound to the target file's identity + content SHA-256 at capture time. */
        public static QuiescenceProof bind(String proofId, Path dbPath, String holderId) throws IOException {
            FileIdentity identity = FileIdentity.observe(dbPath);
            String sha = identity.exists() ? sha256Hex(dbPath) : null;
            return new QuiescenceProof(proofId, dbPath, holderId, identity, sha);
        }

        public boolean isBound() {
            return expectedIdentity != null || expectedSha256 != null;
        }

        /**
         * Re-observes the bound target after a completed read: identity (size /
         * fileKey / symlink / lastModified) and, when bound, content SHA-256 must
         * match the capture-time values. Unbound (legacy) proofs return true.
         */
        public boolean verifyUnchangedAfterRead() {
            if (!isBound()) {
                return true;
            }
            try {
                verifyBoundIdentity(dbPath, expectedIdentity, expectedSha256, "quiescence proof target");
                return true;
            } catch (RuntimeException ex) {
                return false;
            }
        }
    }

    /**
     * Approved single-generation inspection copy set. {@code dbPath} is the copy
     * (never the original). {@code sourceDbPath} is optional; when present the
     * original directory is snapshot-verified untouched across the open.
     */
    public record InspectionCopySet(
            String inspectionCopySetId,
            String sourceGenerationProof,
            Path dbPath,
            Path sourceDbPath,
            FileIdentity expectedDbIdentity,
            String expectedDbSha256) {
        public InspectionCopySet {
            Objects.requireNonNull(inspectionCopySetId, "inspectionCopySetId");
            Objects.requireNonNull(sourceGenerationProof, "sourceGenerationProof");
            Objects.requireNonNull(dbPath, "dbPath");
            if (inspectionCopySetId.isBlank() || sourceGenerationProof.isBlank()) {
                throw new IllegalArgumentException("inspectionCopySetId/sourceGenerationProof must not be blank");
            }
            requireBoundSha256(expectedDbSha256);
        }

        /** Legacy unbound copy set (4-arg): compatible with existing callers. */
        public InspectionCopySet(
                String inspectionCopySetId, String sourceGenerationProof, Path dbPath, Path sourceDbPath) {
            this(inspectionCopySetId, sourceGenerationProof, dbPath, sourceDbPath, null, null);
        }

        public InspectionCopySet(String inspectionCopySetId, String sourceGenerationProof, Path dbPath) {
            this(inspectionCopySetId, sourceGenerationProof, dbPath, null, null, null);
        }

        /** Strict copy set bound to the copy file's identity + content SHA-256 at approval time. */
        public static InspectionCopySet bind(
                String inspectionCopySetId, String sourceGenerationProof, Path dbPath, Path sourceDbPath)
                throws IOException {
            FileIdentity identity = FileIdentity.observe(dbPath);
            String sha = identity.exists() ? sha256Hex(dbPath) : null;
            return new InspectionCopySet(
                    inspectionCopySetId, sourceGenerationProof, dbPath, sourceDbPath, identity, sha);
        }

        /**
         * Same-generation binding from a live source (P1-7 part 1): hashes the
         * live DB and the copy, refuses (fail closed) unless they are
         * byte-identical, and only then returns a copy set bound to the copy's
         * identity + SHA-256 with {@code sourceDbPath = liveDbPath}. A stale
         * copy from an older generation therefore can never be approved
         * against a newer live file. Call at a quiescent point where the live
         * {@code .db} file is not being written.
         */
        public static InspectionCopySet bindFromLiveSource(
                String inspectionCopySetId, String sourceGenerationProof, Path liveDbPath, Path copyDbPath)
                throws IOException {
            Objects.requireNonNull(liveDbPath, "liveDbPath");
            Objects.requireNonNull(copyDbPath, "copyDbPath");
            String liveSha = sha256Hex(liveDbPath);
            String copySha = sha256Hex(copyDbPath);
            if (!liveSha.equals(copySha)) {
                throw new IllegalStateException(
                        "live source sha256 does not match inspection copy sha256 (stale or torn copy): live="
                                + liveDbPath + " liveSha256=" + liveSha
                                + " copy=" + copyDbPath + " copySha256=" + copySha);
            }
            return bind(inspectionCopySetId, sourceGenerationProof, copyDbPath, liveDbPath);
        }

        public boolean isBound() {
            return expectedDbIdentity != null || expectedDbSha256 != null;
        }

        /**
         * Re-observes the bound copy after a completed read: identity and, when
         * bound, content SHA-256 must match approval-time values. Unbound
         * (legacy) copy sets return true.
         */
        public boolean verifyUnchangedAfterRead() {
            if (!isBound()) {
                return true;
            }
            try {
                verifyBoundIdentity(dbPath, expectedDbIdentity, expectedDbSha256, "inspection copy db");
                return true;
            } catch (RuntimeException ex) {
                return false;
            }
        }

        /**
         * Same-generation proof against the live source (P1-7 part 1): true
         * only when the live DB file's SHA-256 equals this copy set's bound
         * copy SHA-256 (and the copy itself is still unchanged since binding).
         * For an unbound (legacy) set the copy's current bytes are hashed
         * instead, so the check still proves copy == live at call time.
         * Returns false -- never throws -- on missing/symlink files, hash
         * errors, or any mismatch: callers must not promote a writer on
         * false. Call at a quiescent point where the live file is stable.
         */
        public boolean verifyLiveSourceMatchesCopy(Path liveDbPath) {
            Objects.requireNonNull(liveDbPath, "liveDbPath");
            try {
                if (!Files.isRegularFile(liveDbPath, LinkOption.NOFOLLOW_LINKS)
                        || Files.isSymbolicLink(liveDbPath)) {
                    return false;
                }
                if (!Files.isRegularFile(dbPath, LinkOption.NOFOLLOW_LINKS)
                        || Files.isSymbolicLink(dbPath)) {
                    return false;
                }
                String liveSha = sha256Hex(liveDbPath);
                if (expectedDbSha256 != null) {
                    if (!verifyUnchangedAfterRead()) {
                        return false;
                    }
                    return expectedDbSha256.equals(liveSha);
                }
                return sha256Hex(dbPath).equals(liveSha);
            } catch (IOException | RuntimeException ex) {
                return false;
            }
        }

        /**
         * {@link #verifyLiveSourceMatchesCopy(Path)} against this set's bound
         * {@code sourceDbPath}; false when no source path was bound.
         */
        public boolean verifyLiveSourceMatchesCopy() {
            return sourceDbPath != null && verifyLiveSourceMatchesCopy(sourceDbPath);
        }
    }

    /**
     * One file's observed identity: existence, size, fileKey, symlink flag and
     * last-modified time (epoch millis; -1 when unknown/absent or constructed
     * through the legacy 4-arg constructor).
     */
    public record FileIdentity(
            boolean exists, long size, String fileKey, boolean symlink, long lastModifiedEpochMs) {
        public static final FileIdentity ABSENT = new FileIdentity(false, -1L, null, false, -1L);

        /** Legacy constructor without modification time (mtime compares as unknown). */
        public FileIdentity(boolean exists, long size, String fileKey, boolean symlink) {
            this(exists, size, fileKey, symlink, -1L);
        }

        public static FileIdentity observe(Path path) throws IOException {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                return ABSENT;
            }
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            Object key = attrs.fileKey();
            return new FileIdentity(true, attrs.size(), key == null ? null : key.toString(),
                    Files.isSymbolicLink(path), attrs.lastModifiedTime().toMillis());
        }

        /**
         * Identity equality for binding checks: existence, symlink, size and
         * fileKey must match; modification time must match whenever both sides
         * observed it (>= 0).
         */
        public boolean matchesBound(FileIdentity other) {
            if (other == null || exists != other.exists || symlink != other.symlink) {
                return false;
            }
            if (!exists) {
                return true;
            }
            if (size != other.size || !Objects.equals(fileKey, other.fileKey)) {
                return false;
            }
            return lastModifiedEpochMs < 0L || other.lastModifiedEpochMs < 0L
                    || lastModifiedEpochMs == other.lastModifiedEpochMs;
        }
    }

    /** Before/after snapshot of a database file and its {@code -wal}/{@code -shm} sidecars. */
    public record SidecarSnapshot(FileIdentity db, FileIdentity wal, FileIdentity shm) {
        public static SidecarSnapshot observe(Path dbPath) throws IOException {
            return new SidecarSnapshot(
                    FileIdentity.observe(dbPath),
                    FileIdentity.observe(sidecar(dbPath, "-wal")),
                    FileIdentity.observe(sidecar(dbPath, "-shm")));
        }

        public boolean cleanForImmutable() {
            return db.exists() && !db.symlink()
                    && (!wal.exists() || wal.size() == 0L)
                    && !shm.exists();
        }

        /** True when no sidecar appeared/grew and the DB identity is unchanged. */
        public boolean unchangedFrom(SidecarSnapshot before) {
            return sameIdentity(db, before.db) && sameIdentity(wal, before.wal) && sameIdentity(shm, before.shm);
        }

        /**
         * Reader-completion re-verification: re-observes {@code dbPath} (db +
         * -wal/-shm) now and requires it unchanged from this snapshot,
         * including lastModified times captured by {@link FileIdentity#observe}.
         */
        public boolean verifyUnchangedAfterRead(Path dbPath) {
            try {
                return SidecarSnapshot.observe(dbPath).unchangedFrom(this);
            } catch (IOException ex) {
                return false;
            }
        }

        private static boolean sameIdentity(FileIdentity a, FileIdentity b) {
            if (a.exists() != b.exists() || a.symlink() != b.symlink()) {
                return false;
            }
            if (!a.exists()) {
                return true;
            }
            if (a.size() != b.size() || !Objects.equals(a.fileKey(), b.fileKey())) {
                return false;
            }
            // Modification time participates whenever both sides observed it.
            return a.lastModifiedEpochMs() < 0L || b.lastModifiedEpochMs() < 0L
                    || a.lastModifiedEpochMs() == b.lastModifiedEpochMs();
        }
    }

    public static Path sidecar(Path dbPath, String suffix) {
        return dbPath.resolveSibling(dbPath.getFileName() + suffix);
    }

    // ------------------------------------------------------------- immutable

    /**
     * Opens {@code file:<path>?immutable=1} read-only. Refuses (fail closed)
     * when: proof is null, proof path differs, target missing/symlink,
     * {@code -shm} present or {@code -wal} non-empty, or identity/sidecars
     * change across the open. The returned connection has
     * {@code PRAGMA query_only=ON}.
     */
    public static Connection openImmutable(Path dbPath, QuiescenceProof proof) throws SQLException {
        Objects.requireNonNull(dbPath, "dbPath");
        if (proof == null) {
            throw new IllegalArgumentException(
                    "immutable=1 requires a QuiescenceProof (continuous writer exclusion + target identity); refused without it");
        }
        Path target = dbPath.toAbsolutePath().normalize();
        Path proofPath = proof.dbPath().toAbsolutePath().normalize();
        if (!target.equals(proofPath)) {
            throw new IllegalStateException("quiescenceProof path does not match target: proof="
                    + proofPath + " target=" + target);
        }
        // Bound proofs pin the capture-time identity + content hash (P2-15).
        verifyBoundIfPresent(target, proof.expectedIdentity(), proof.expectedSha256(),
                "quiescence proof target");
        SidecarSnapshot before = observeOrThrow(target);
        if (!before.db().exists()) {
            throw new IllegalStateException("immutable target does not exist: " + target);
        }
        if (before.db().symlink()) {
            throw new IllegalStateException("immutable target must not be a symlink: " + target);
        }
        if (!before.cleanForImmutable()) {
            throw new IllegalStateException(
                    "immutable=1 requires clean quiescence (-wal absent/0B and -shm absent); wal="
                            + describe(before.wal()) + " shm=" + describe(before.shm())
                            + " -- use an approved inspection copy set instead");
        }
        String uri = "file:" + target.toUri().getPath() + "?immutable=1";
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        config.setSharedCache(false);
        Properties props = config.toProperties();
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + uri, props);
        try {
            verifyQueryOnly(connection);
        } catch (SQLException | RuntimeException ex) {
            closeQuietly(connection);
            throw ex;
        }
        SidecarSnapshot after = observeOrThrow(target);
        if (!after.unchangedFrom(before)) {
            closeQuietly(connection);
            throw new IllegalStateException("target identity/sidecars changed across immutable open: " + target);
        }
        try {
            // immutable=1 performs no writes, so the bound hash must still hold.
            verifyBoundIfPresent(target, proof.expectedIdentity(), proof.expectedSha256(),
                    "quiescence proof target");
        } catch (RuntimeException ex) {
            closeQuietly(connection);
            throw ex;
        }
        return connection;
    }

    /**
     * Strict verified immutable route: requires a proof bound to capture-time
     * identity AND content SHA-256 ({@link QuiescenceProof#bind}); an unbound
     * proof is refused here even though {@link #openImmutable} accepts it.
     */
    public static Connection openImmutableVerified(Path dbPath, QuiescenceProof proof) throws SQLException {
        Objects.requireNonNull(dbPath, "dbPath");
        if (proof == null || proof.expectedIdentity() == null || proof.expectedSha256() == null) {
            throw new IllegalArgumentException(
                    "verified immutable requires a QuiescenceProof bound to identity + sha256 (QuiescenceProof.bind)");
        }
        return openImmutable(dbPath, proof);
    }

    // -------------------------------------------------------- inspection copy

    /**
     * Opens an approved inspection copy set read-only ({@code query_only=ON}).
     * The original (when identified) is never opened; its snapshot is verified
     * unchanged across the open. Loose individual file copies are not accepted:
     * the set id + generation proof must both be present and match the copy path.
     */
    public static Connection openInspectionCopy(InspectionCopySet copySet) throws SQLException {
        Objects.requireNonNull(copySet, "copySet");
        Path copy = copySet.dbPath().toAbsolutePath().normalize();
        if (!Files.isRegularFile(copy, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(copy)) {
            throw new IllegalStateException("inspection copy db must be a regular non-symlink file: " + copy);
        }
        // Bound copy sets pin approval-time identity + content hash (P2-15).
        verifyBoundIfPresent(copy, copySet.expectedDbIdentity(), copySet.expectedDbSha256(),
                "inspection copy db");
        SidecarSnapshot sourceBefore = copySet.sourceDbPath() == null
                ? null
                : observeOrThrow(copySet.sourceDbPath().toAbsolutePath().normalize());
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        config.setSharedCache(false);
        Properties props = config.toProperties();
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + copy, props);
        try {
            verifyQueryOnly(connection);
        } catch (SQLException | RuntimeException ex) {
            closeQuietly(connection);
            throw ex;
        }
        if (sourceBefore != null) {
            SidecarSnapshot sourceAfter = observeOrThrow(
                    copySet.sourceDbPath().toAbsolutePath().normalize());
            if (!sourceAfter.unchangedFrom(sourceBefore)) {
                closeQuietly(connection);
                throw new IllegalStateException(
                        "original changed across inspection-copy open (sidecar/identity drift): "
                                + copySet.sourceDbPath());
            }
        }
        try {
            // Post-open identity re-check (mtime included). Content-hash
            // re-verification after the read itself belongs to
            // InspectionCopySet.verifyUnchangedAfterRead().
            if (copySet.expectedDbIdentity() != null) {
                verifyBoundIdentity(copy, copySet.expectedDbIdentity(), null, "inspection copy db");
            }
        } catch (RuntimeException ex) {
            closeQuietly(connection);
            throw ex;
        }
        return connection;
    }

    /**
     * Strict verified inspection-copy route: requires a copy set bound to
     * approval-time copy identity AND content SHA-256
     * ({@link InspectionCopySet#bind}); an unbound set is refused here even
     * though {@link #openInspectionCopy} accepts it.
     */
    public static Connection openInspectionCopyVerified(InspectionCopySet copySet) throws SQLException {
        Objects.requireNonNull(copySet, "copySet");
        if (copySet.expectedDbIdentity() == null || copySet.expectedDbSha256() == null) {
            throw new IllegalArgumentException(
                    "verified inspection copy requires identity + sha256 binding (InspectionCopySet.bind)");
        }
        return openInspectionCopy(copySet);
    }

    /** Convenience: builds the set for {@code copyDbPath} and opens it. */
    public static Connection openInspectionCopy(
            Path copyDbPath, String inspectionCopySetId, String sourceGenerationProof) throws SQLException {
        return openInspectionCopy(new InspectionCopySet(inspectionCopySetId, sourceGenerationProof, copyDbPath));
    }

    // --------------------------------------------------------------- dispatch

    /**
     * Unified read-only dispatch: inspection copy set wins when present,
     * otherwise a quiescence proof is mandatory. Neither present = refused
     * (caller must halt UNREADABLE_UNKNOWN, never fall back to a writer open).
     */
    public static Connection openReadOnly(Path dbPath, QuiescenceProof proof, InspectionCopySet copySet)
            throws SQLException {
        if (copySet != null) {
            return openInspectionCopy(copySet);
        }
        if (proof != null) {
            return openImmutable(dbPath, proof);
        }
        throw new IllegalArgumentException(
                "read-only open requires either a QuiescenceProof (immutable route) "
                        + "or an approved InspectionCopySet; refused without either");
    }

    /**
     * Forbidden route, kept as an explicit trap: a direct WAL connection to a
     * running {@code fugu-core.db} original. Always refuses -- Core evidence
     * must come from a quiescence-proved immutable read or an approved
     * same-cross-section inspection copy set.
     */
    public static Connection openRunningCoreDbOriginalWal(Path dbPath) {
        Objects.requireNonNull(dbPath, "dbPath");
        String name = dbPath.getFileName() == null ? "" : dbPath.getFileName().toString();
        if ("fugu-core.db".equalsIgnoreCase(name)) {
            throw new IllegalStateException(
                    "direct WAL connection to running fugu-core.db original is forbidden; "
                            + "use QuiescenceProof immutable=1 or an approved InspectionCopySet");
        }
        throw new IllegalStateException(
                "direct original WAL read-only open is not an approved route; "
                        + "use QuiescenceProof immutable=1 or an approved InspectionCopySet");
    }

    /** True when basename is {@code fugu-core.db} (the guarded Core original). */
    public static boolean isCoreDbOriginalName(Path path) {
        return path != null && path.getFileName() != null
                && "fugu-core.db".equalsIgnoreCase(path.getFileName().toString());
    }

    // ---------------------------------------------------------------- helpers

    private static void verifyQueryOnly(Connection connection) throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.execute("PRAGMA query_only = ON");
            try (ResultSet rs = st.executeQuery("PRAGMA query_only")) {
                if (!rs.next() || rs.getLong(1) != 1L) {
                    throw new SQLException("PRAGMA query_only read-back is not ON");
                }
            }
        }
    }

    private static SidecarSnapshot observeOrThrow(Path dbPath) throws SQLException {
        try {
            return SidecarSnapshot.observe(dbPath);
        } catch (IOException ex) {
            throw new SQLException("cannot observe target identity for " + dbPath, ex);
        }
    }

    private static void requireBoundSha256(String sha256) {
        if (sha256 != null && !sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("bound sha256 must be 64 lowercase hex: " + sha256);
        }
    }

    /** Streaming SHA-256 (lowercase hex) of a file's current bytes. */
    public static String sha256Hex(Path path) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
        try (InputStream in = Files.newInputStream(path)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
        }
        StringBuilder sb = new StringBuilder(64);
        for (byte b : digest.digest()) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /**
     * Verifies a bound file against its capture-time identity and content hash.
     * Identity covers existence/symlink/size/fileKey/lastModified; the hash
     * covers content even when size and mtime were restored after tampering.
     */
    private static void verifyBoundIdentity(Path path, FileIdentity expectedIdentity, String expectedSha256,
            String label) {
        try {
            if (expectedIdentity != null) {
                FileIdentity actual = FileIdentity.observe(path);
                if (!expectedIdentity.matchesBound(actual)) {
                    throw new IllegalStateException(label + " identity drift: expected="
                            + expectedIdentity + " actual=" + actual + " path=" + path);
                }
            }
            if (expectedSha256 != null) {
                String actualSha = sha256Hex(path);
                if (!expectedSha256.equals(actualSha)) {
                    throw new IllegalStateException(label + " sha256 mismatch: expected="
                            + expectedSha256 + " actual=" + actualSha + " path=" + path);
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException(label + " cannot verify bound identity for " + path, ex);
        }
    }

    private static void verifyBoundIfPresent(Path path, FileIdentity identity, String sha256, String label) {
        if (identity != null || sha256 != null) {
            verifyBoundIdentity(path, identity, sha256, label);
        }
    }

    private static String describe(FileIdentity identity) {
        return identity.exists() ? ("present size=" + identity.size()) : "absent";
    }

    private static void closeQuietly(Connection connection) {
        try {
            connection.close();
        } catch (SQLException ignored) {
            // preserve primary failure
        }
    }
}
