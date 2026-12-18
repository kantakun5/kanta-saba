package dev.fugu.blocks.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** WAL section 5 / URI read-only discipline (design 2.1): no proof, no immutable; no original sidecars. */
class SqliteReadOnlyOpenerTest {
    @TempDir
    Path tempDir;

    /** Creates a clean WAL blocks DB (checkpointed, closed) and returns its path. */
    private Path createCleanDb(Path dir, String name) throws Exception {
        Path dbPath = dir.resolve(name);
        try (BlocksDatabase db = BlocksDatabase.open(dbPath)) {
            BlocksSchemaDdl.applySchema(db.connection());
            BlocksDbTestSupport.exec(db.connection(),
                    "INSERT INTO schema_meta(id, version, schema_sha256, applied_at) VALUES (1, 1, ?, 1000)",
                    BlocksSchemaDdl.EXPECTED_SCHEMA_SHA256);
            try (Statement st = db.connection().createStatement()) {
                st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            }
        }
        return dbPath;
    }

    private static long queryLong(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : -1L;
        }
    }

    private static String queryString(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    @Test
    void immutableWithoutProofIsRefused() throws Exception {
        Path dbPath = createCleanDb(tempDir, "blocks.db");
        assertThrows(IllegalArgumentException.class,
                () -> SqliteReadOnlyOpener.openImmutable(dbPath, null));
        assertThrows(IllegalArgumentException.class,
                () -> SqliteReadOnlyOpener.openReadOnly(dbPath, null, null));
    }

    @Test
    void immutableWithProofReadsAndCreatesNoSidecars() throws Exception {
        Path dbPath = createCleanDb(tempDir, "blocks.db");
        Path wal = SqliteReadOnlyOpener.sidecar(dbPath, "-wal");
        Path shm = SqliteReadOnlyOpener.sidecar(dbPath, "-shm");
        // Precondition for the immutable route: clean quiescence.
        assertTrue(!Files.exists(wal) || Files.size(wal) == 0L, "wal must be absent/0 before immutable: " + wal);
        assertFalse(Files.exists(shm), "shm must be absent before immutable");
        SqliteReadOnlyOpener.SidecarSnapshot before = SqliteReadOnlyOpener.SidecarSnapshot.observe(dbPath);
        assertTrue(before.cleanForImmutable());

        SqliteReadOnlyOpener.QuiescenceProof proof =
                new SqliteReadOnlyOpener.QuiescenceProof("proof-1", dbPath, "test-supervisor");
        try (Connection ro = SqliteReadOnlyOpener.openImmutable(dbPath, proof)) {
            assertEquals(1L, queryLong(ro, "SELECT version FROM schema_meta WHERE id = 1"));
            // immutable=1 with an absent -wal reports the rollback-journal view
            // ("delete") in SQLite; the WAL header check belongs to the copy route.
            String mode = queryString(ro, "PRAGMA journal_mode");
            assertTrue("wal".equals(mode) || "delete".equals(mode), "mode=" + mode);
            assertEquals(1L, queryLong(ro, "PRAGMA query_only"));
            // Read-only really is read-only.
            assertThrows(SQLException.class, () -> {
                try (Statement st = ro.createStatement()) {
                    st.executeUpdate("INSERT INTO schema_meta VALUES (2, 1, 'x', 1)");
                }
            });
        }
        SqliteReadOnlyOpener.SidecarSnapshot after = SqliteReadOnlyOpener.SidecarSnapshot.observe(dbPath);
        assertTrue(after.unchangedFrom(before), "identity/sidecars changed across immutable read");
        assertFalse(Files.exists(shm));
        assertTrue(!Files.exists(wal) || Files.size(wal) == 0L);

        // Proof bound to a different file is refused.
        SqliteReadOnlyOpener.QuiescenceProof foreign =
                new SqliteReadOnlyOpener.QuiescenceProof("proof-2", tempDir.resolve("other.db"), "test-supervisor");
        assertThrows(IllegalStateException.class, () -> SqliteReadOnlyOpener.openImmutable(dbPath, foreign));
    }

    @Test
    void immutableRefusedWhileWalResidualExists() throws Exception {
        Path dbPath = createCleanDb(tempDir, "blocks.db");
        Path wal = SqliteReadOnlyOpener.sidecar(dbPath, "-wal");
        Files.write(wal, new byte[16]); // residual WAL content: not clean-quiescent
        SqliteReadOnlyOpener.QuiescenceProof proof =
                new SqliteReadOnlyOpener.QuiescenceProof("proof-1", dbPath, "test-supervisor");
        assertThrows(IllegalStateException.class, () -> SqliteReadOnlyOpener.openImmutable(dbPath, proof));
    }

    @Test
    void inspectionCopyRouteReadsWithoutTouchingOriginal() throws Exception {
        Path srcDir = Files.createDirectories(tempDir.resolve("src"));
        Path copyDir = Files.createDirectories(tempDir.resolve("copy"));
        Path original = createCleanDb(srcDir, "blocks.db");
        SqliteReadOnlyOpener.SidecarSnapshot before = SqliteReadOnlyOpener.SidecarSnapshot.observe(original);

        Path copy = copyDir.resolve("blocks.db");
        Files.copy(original, copy);
        // Carry a -wal sidecar along when the source generation has one.
        Path srcWal = SqliteReadOnlyOpener.sidecar(original, "-wal");
        if (Files.exists(srcWal) && Files.size(srcWal) > 0L) {
            Files.copy(srcWal, SqliteReadOnlyOpener.sidecar(copy, "-wal"));
        }

        SqliteReadOnlyOpener.InspectionCopySet set = new SqliteReadOnlyOpener.InspectionCopySet(
                "inspect-1", "gen-proof-1", copy, original);
        try (Connection ro = SqliteReadOnlyOpener.openInspectionCopy(set)) {
            assertEquals(1L, queryLong(ro, "SELECT version FROM schema_meta WHERE id = 1"));
            assertEquals(1L, queryLong(ro, "PRAGMA query_only"));
            assertThrows(SQLException.class, () -> {
                try (Statement st = ro.createStatement()) {
                    st.executeUpdate("UPDATE schema_meta SET version = 9 WHERE id = 1");
                }
            });
        }
        SqliteReadOnlyOpener.SidecarSnapshot after = SqliteReadOnlyOpener.SidecarSnapshot.observe(original);
        assertTrue(after.unchangedFrom(before), "original changed across inspection-copy read");
        assertFalse(Files.exists(SqliteReadOnlyOpener.sidecar(original, "-shm")));

        // Mismatched set path / missing ids are refused.
        SqliteReadOnlyOpener.InspectionCopySet wrongPath = new SqliteReadOnlyOpener.InspectionCopySet(
                "inspect-2", "gen-proof-2", copyDir.resolve("nope.db"), original);
        assertThrows(IllegalStateException.class, () -> SqliteReadOnlyOpener.openInspectionCopy(wrongPath));
        assertThrows(IllegalArgumentException.class, () -> new SqliteReadOnlyOpener.InspectionCopySet(
                " ", "gen-proof", copy));
    }

    @Test
    void runningCoreDbOriginalDirectWalIsRefused() throws Exception {
        Path coreDir = Files.createDirectories(tempDir.resolve("core-src"));
        Path coreDb = createCleanDb(coreDir, "fugu-core.db");
        assertTrue(SqliteReadOnlyOpener.isCoreDbOriginalName(coreDb));
        // Explicit trap route always refuses for the Core original.
        assertThrows(IllegalStateException.class,
                () -> SqliteReadOnlyOpener.openRunningCoreDbOriginalWal(coreDb));
        // Immutable without proof refuses; with proof but residual wal refuses too.
        assertThrows(IllegalArgumentException.class,
                () -> SqliteReadOnlyOpener.openImmutable(coreDb, null));
        Files.write(SqliteReadOnlyOpener.sidecar(coreDb, "-wal"), new byte[8]);
        SqliteReadOnlyOpener.QuiescenceProof proof =
                new SqliteReadOnlyOpener.QuiescenceProof("core-proof", coreDb, "test-supervisor");
        assertThrows(IllegalStateException.class,
                () -> SqliteReadOnlyOpener.openImmutable(coreDb, proof));
        // The approved route for Core evidence is an inspection copy set.
        Path copyDir = Files.createDirectories(tempDir.resolve("core-copy"));
        Path copy = copyDir.resolve("fugu-core.db");
        Files.copy(coreDb, copy);
        SqliteReadOnlyOpener.InspectionCopySet set = new SqliteReadOnlyOpener.InspectionCopySet(
                "core-inspect-1", "core-gen-proof", copy);
        try (Connection ro = SqliteReadOnlyOpener.openInspectionCopy(set)) {
            assertEquals(1L, queryLong(ro, "SELECT version FROM schema_meta WHERE id = 1"));
        }
    }

    @Test
    void fileIdentityCapturesLastModifiedAndSnapshotReverifies() throws Exception {
        Path dbPath = createCleanDb(tempDir, "blocks.db");
        SqliteReadOnlyOpener.FileIdentity identity = SqliteReadOnlyOpener.FileIdentity.observe(dbPath);
        assertTrue(identity.exists());
        assertEquals(Files.getLastModifiedTime(dbPath).toMillis(), identity.lastModifiedEpochMs());
        SqliteReadOnlyOpener.SidecarSnapshot before = SqliteReadOnlyOpener.SidecarSnapshot.observe(dbPath);
        assertTrue(before.verifyUnchangedAfterRead(dbPath));
        // Touching mtime alone is identity drift for the strict snapshot.
        long originalMtime = identity.lastModifiedEpochMs();
        Files.setLastModifiedTime(dbPath,
                java.nio.file.attribute.FileTime.fromMillis(originalMtime + 60_000L));
        assertFalse(before.verifyUnchangedAfterRead(dbPath), "mtime drift must be detected");
        Files.setLastModifiedTime(dbPath, java.nio.file.attribute.FileTime.fromMillis(originalMtime));
        assertTrue(before.verifyUnchangedAfterRead(dbPath));
    }

    @Test
    void boundQuiescenceProofAndCopySetDetectContentTampering() throws Exception {
        // P2-15: bound proofs/sets pin identity + SHA-256; tampering with the
        // content (even restoring size/mtime afterwards) is detected both at
        // open time and by verifyUnchangedAfterRead().
        Path dbPath = createCleanDb(tempDir, "blocks.db");
        SqliteReadOnlyOpener.QuiescenceProof proof =
                SqliteReadOnlyOpener.QuiescenceProof.bind("proof-bound", dbPath, "test-supervisor");
        assertTrue(proof.isBound());
        assertTrue(proof.verifyUnchangedAfterRead());
        // The strict verified route requires the binding.
        assertThrows(IllegalArgumentException.class, () -> SqliteReadOnlyOpener.openImmutableVerified(
                dbPath, new SqliteReadOnlyOpener.QuiescenceProof("proof-legacy", dbPath, "test-supervisor")));
        try (Connection ro = SqliteReadOnlyOpener.openImmutableVerified(dbPath, proof)) {
            assertEquals(1L, queryLong(ro, "SELECT version FROM schema_meta WHERE id = 1"));
        }
        assertTrue(proof.verifyUnchangedAfterRead());

        // Tamper one content byte, then restore the original mtime: identity
        // (size/mtime/fileKey) looks intact, only the hash catches it.
        long mtime = SqliteReadOnlyOpener.FileIdentity.observe(dbPath).lastModifiedEpochMs();
        byte[] bytes = Files.readAllBytes(dbPath);
        bytes[200] = (byte) (bytes[200] ^ 0xFF);
        Files.write(dbPath, bytes);
        Files.setLastModifiedTime(dbPath, java.nio.file.attribute.FileTime.fromMillis(mtime));
        assertFalse(proof.verifyUnchangedAfterRead(), "content tampering must break the bound hash");
        assertThrows(IllegalStateException.class,
                () -> SqliteReadOnlyOpener.openImmutableVerified(dbPath, proof));

        // Same binding discipline for an approved inspection copy set.
        Path cleanDb = createCleanDb(tempDir.resolve("src2"), "blocks.db");
        Path copy = tempDir.resolve("copy-bound.db");
        Files.copy(cleanDb, copy);
        SqliteReadOnlyOpener.InspectionCopySet boundSet = SqliteReadOnlyOpener.InspectionCopySet.bind(
                "inspect-bound", "gen-proof-bound", copy, cleanDb);
        assertTrue(boundSet.verifyUnchangedAfterRead());
        assertThrows(IllegalArgumentException.class, () -> SqliteReadOnlyOpener.openInspectionCopyVerified(
                new SqliteReadOnlyOpener.InspectionCopySet("inspect-legacy", "gen-proof", copy, cleanDb)));
        try (Connection ro = SqliteReadOnlyOpener.openInspectionCopyVerified(boundSet)) {
            assertEquals(1L, queryLong(ro, "SELECT version FROM schema_meta WHERE id = 1"));
        }
        byte[] copyBytes = Files.readAllBytes(copy);
        copyBytes[300] = (byte) (copyBytes[300] ^ 0xFF);
        Files.write(copy, copyBytes);
        assertFalse(boundSet.verifyUnchangedAfterRead());
        assertThrows(IllegalStateException.class,
                () -> SqliteReadOnlyOpener.openInspectionCopyVerified(boundSet));
    }

    @Test
    void liveSourceMatchesCopyOnlyForSameGenerationBytes() throws Exception {
        // P1-7 part 1: the live DB's SHA-256 must equal the bound copy's
        // SHA-256 before writer promotion; a diverged live file (newer
        // generation or tampering) is rejected.
        Path live = createCleanDb(tempDir.resolve("live-src"), "blocks.db");
        Path copy = tempDir.resolve("live-copy").resolve("blocks.db");
        Files.createDirectories(copy.getParent());
        Files.copy(live, copy);

        var boundSet = SqliteReadOnlyOpener.InspectionCopySet.bind(
                "inspect-live", "gen-live", copy, live);
        assertTrue(boundSet.verifyLiveSourceMatchesCopy(live));
        assertTrue(boundSet.verifyLiveSourceMatchesCopy(), "bound sourceDbPath is the live path");

        // bindFromLiveSource approves the same-generation pair and binds it.
        var fromLive = SqliteReadOnlyOpener.InspectionCopySet.bindFromLiveSource(
                "inspect-live-2", "gen-live-2", live, copy);
        assertEquals(live, fromLive.sourceDbPath());
        assertEquals(SqliteReadOnlyOpener.sha256Hex(live), fromLive.expectedDbSha256());
        assertTrue(fromLive.verifyLiveSourceMatchesCopy(live));

        // Live file diverges (one byte): same-generation proof fails for the
        // already-bound sets, and a fresh bindFromLiveSource refuses.
        byte[] liveBytes = Files.readAllBytes(live);
        liveBytes[250] = (byte) (liveBytes[250] ^ 0xFF);
        Files.write(live, liveBytes);
        assertFalse(boundSet.verifyLiveSourceMatchesCopy(live),
                "diverged live DB must not match the bound copy");
        assertFalse(boundSet.verifyLiveSourceMatchesCopy());
        assertThrows(IllegalStateException.class,
                () -> SqliteReadOnlyOpener.InspectionCopySet.bindFromLiveSource(
                        "inspect-stale", "gen-stale", live, copy));

        // Restoring the live bytes re-proves the same generation.
        liveBytes[250] = (byte) (liveBytes[250] ^ 0xFF);
        Files.write(live, liveBytes);
        assertTrue(boundSet.verifyLiveSourceMatchesCopy(live));

        // Missing live file never matches; unbound sets compare current copy
        // bytes against the live file.
        assertFalse(boundSet.verifyLiveSourceMatchesCopy(tempDir.resolve("absent.db")));
        var unbound = new SqliteReadOnlyOpener.InspectionCopySet(
                "inspect-unbound", "gen-unbound", copy, live);
        assertTrue(unbound.verifyLiveSourceMatchesCopy(live));
    }

    @Test
    void dispatchPrefersCopySetAndRefusesBarePath() throws Exception {
        Path dbPath = createCleanDb(tempDir, "blocks.db");
        Path copy = tempDir.resolve("blocks-copy.db");
        Files.copy(dbPath, copy);
        SqliteReadOnlyOpener.InspectionCopySet set = new SqliteReadOnlyOpener.InspectionCopySet(
                "inspect-dispatch", "gen-proof", copy);
        try (Connection ro = SqliteReadOnlyOpener.openReadOnly(dbPath, null, set)) {
            assertEquals(1L, queryLong(ro, "SELECT version FROM schema_meta WHERE id = 1"));
        }
        assertThrows(IllegalArgumentException.class,
                () -> SqliteReadOnlyOpener.openReadOnly(dbPath, null, null));
    }
}
