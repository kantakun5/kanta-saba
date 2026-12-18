package dev.fugu.paper.claim;

import dev.fugu.api.delivery.ClaimProofJournalReader;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.EntitlementId;
import java.io.IOException;
import java.nio.file.Files;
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
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Claim-proof journal ({@code claim-proofs.db}, WAL + {@code synchronous=FULL}) and the {@link
 * ClaimProofJournalReader} implementation injected into Core (B-238 design §3.1 Step 2, §3.4).
 *
 * <p>Stage lifecycle: {@code PROVEN_PENDING_CORE} (durable original written right after the
 * four-condition {@code .dat} read-back, before any proof token exists) → {@code CORE_CONFIRMED}
 * (after Core {@code completeClaimAsync} reports {@code CLAIMED/FULFILLED}) → {@code PRUNED}
 * (only after the receipt removal itself is read back from {@code .dat} with {@code
 * pruned_dat_sha256} recorded). {@code QUARANTINED} is reserved for journal-side anomalies and
 * is never written over a proven original by the runner.
 *
 * <p>Restore verification composes the in-deployment anchor, this journal's meta row, and the
 * external append-only ledger. Startup verification (disk work, {@code BOOT_CONFIRMED} append)
 * happens once before Core accepts claim work; per-claim verification is a pure in-memory cache
 * lookup so the Core writer thread never waits on disk. Journal lookups run on this journal's
 * own dedicated thread (never the claim-io worker), so {@code issueClaimProofToken} waiting on
 * {@link #lookupProofAsync} cannot deadlock the worker that stages originals.
 */
public final class ClaimReceiptJournal implements ClaimProofJournalReader, AutoCloseable {

    public static final String STAGE_PROVEN_PENDING_CORE = "PROVEN_PENDING_CORE";
    public static final String STAGE_CORE_CONFIRMED = "CORE_CONFIRMED";
    public static final String STAGE_PRUNED = "PRUNED";
    public static final String STAGE_QUARANTINED = "QUARANTINED";

    /** Journal meta mirrored from the anchor file (deployment + anchor generation + checkpoint). */
    public record JournalMeta(String deploymentId, long anchorGeneration, String restoreCheckpointId) {}

    private final Path dbFile;
    private final ClaimProofAnchorStore anchorStore;
    private final ExternalRestoreLedgerStore ledgerStore;
    private final Path dataFolder;
    private final Path deploymentRoot;
    private final ExecutorService lookupExecutor;

    private final Object lock = new Object();
    private Connection connection;
    private boolean closed;

    private volatile RestoreLedgerVerification cachedVerification;
    private volatile String cachedDeploymentId;
    private volatile int cachedSchemaVersion = -1;
    private volatile ClaimProofAnchorStore.Anchor cachedAnchor;
    private volatile long cachedRestoreLedgerGeneration;

    public ClaimReceiptJournal(
            Path dbFile,
            ClaimProofAnchorStore anchorStore,
            ExternalRestoreLedgerStore ledgerStore,
            Path dataFolder,
            Path deploymentRoot) {
        this.dbFile = Objects.requireNonNull(dbFile, "dbFile").toAbsolutePath().normalize();
        this.anchorStore = Objects.requireNonNull(anchorStore, "anchorStore");
        this.ledgerStore = ledgerStore;
        this.dataFolder = dataFolder;
        this.deploymentRoot = deploymentRoot;
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "claim-proof-journal");
            thread.setDaemon(true);
            return thread;
        };
        this.lookupExecutor = Executors.newSingleThreadExecutor(factory);
    }

    public Path dbFile() {
        return dbFile;
    }

    // -------------------------------------------------------------------------------------------------
    // Restore-ledger verification (ClaimProofJournalReader)
    // -------------------------------------------------------------------------------------------------

    @Override
    public RestoreLedgerVerification verifyRestoreLedgerOnStartup(
            String deploymentId, int coreSchemaVersion, String currentCoreDbSha256,
            long currentCoreOperationsCount) {
        Objects.requireNonNull(deploymentId, "deploymentId");
        try {
            RestoreLedgerVerification failure = checkExternalLedgerConfigured();
            if (failure != null) {
                return fail(deploymentId, coreSchemaVersion, failure.detailOrNull());
            }
            Optional<ClaimProofAnchorStore.Anchor> anchorOpt = anchorStore.read();
            Optional<JournalMeta> metaOpt = readMetaQuietly();
            List<ExternalRestoreLedgerStore.LedgerEntry> entries = ledgerStore.readVerifiedEntries();
            ExternalRestoreLedgerStore.LedgerEntry latest =
                    entries.isEmpty() ? null : entries.get(entries.size() - 1);

            if (anchorOpt.isEmpty() && metaOpt.isEmpty() && entries.isEmpty()) {
                // Brand-new claim-proof lineage: initialize anchor + meta + RESTORE/BOOT pair.
                return initializeFreshLocked(
                        deploymentId, coreSchemaVersion, currentCoreDbSha256,
                        currentCoreOperationsCount, null, null);
            }
            if (anchorOpt.isEmpty() || metaOpt.isEmpty() || latest == null) {
                return fail(
                        deploymentId, coreSchemaVersion,
                        "claim-proof lineage is partial (anchor/meta/ledger disagree on first boot)");
            }
            ClaimProofAnchorStore.Anchor anchor = anchorOpt.get();
            if (!anchor.selfHashValid()) {
                return fail(deploymentId, coreSchemaVersion, "anchor self-hash mismatch");
            }
            if (!anchor.deploymentId().equals(deploymentId)
                    || !metaOpt.get().deploymentId().equals(deploymentId)
                    || !latest.deploymentId().equals(deploymentId)) {
                return fail(deploymentId, coreSchemaVersion, "deployment id mismatch across anchor/meta/ledger");
            }
            if (metaOpt.get().anchorGeneration() != anchor.anchorGeneration()
                    || !metaOpt.get().restoreCheckpointId().equals(anchor.restoreCheckpointId())) {
                return fail(deploymentId, coreSchemaVersion, "journal meta does not match anchor");
            }
            if (latest.anchorGeneration() != anchor.anchorGeneration()
                    || !latest.restoreCheckpointId().equals(anchor.restoreCheckpointId())
                    || latest.coreSchemaVersion() != coreSchemaVersion) {
                return fail(deploymentId, coreSchemaVersion, "latest ledger entry does not match anchor/schema");
            }
            if (currentCoreOperationsCount < latest.minCoreOperationsCount()) {
                return fail(
                        deploymentId, coreSchemaVersion,
                        "core operations regressed below ledger minimum (db-only rollback suspected)");
            }
            if (latest.isRestore()) {
                String expected = latest.bootCoreDbSha256() == null ? "" : latest.bootCoreDbSha256();
                String actual = currentCoreDbSha256 == null ? "" : currentCoreDbSha256;
                if (!expected.equals(actual)) {
                    return fail(
                            deploymentId, coreSchemaVersion,
                            "pre-open core db hash does not match RESTORE entry (unapproved restore suspected)");
                }
            }
            long minOps = Math.max(latest.minCoreOperationsCount(), currentCoreOperationsCount);
            String bootId = UUID.randomUUID().toString();
            ExternalRestoreLedgerStore.LedgerEntry confirmed = ledgerStore.appendBootConfirmed(
                    deploymentId,
                    latest.restoreLedgerGeneration(),
                    anchor.restoreCheckpointId(),
                    anchor.anchorGeneration(),
                    coreSchemaVersion,
                    minOps,
                    currentCoreDbSha256,
                    bootId,
                    assetManifestSha256(deploymentId, anchor, latest.restoreLedgerGeneration(), coreSchemaVersion),
                    "core-runtime");
            return succeed(deploymentId, coreSchemaVersion, anchor, confirmed);
        } catch (Exception ex) {
            return fail(deploymentId, coreSchemaVersion, "restore verification failed: " + ex.getMessage());
        }
    }

    @Override
    public RestoreLedgerVerification verifyRestoreLedgerForClaim(
            String deploymentId, int coreSchemaVersion, long currentCoreOperationsCount) {
        RestoreLedgerVerification cached = cachedVerification;
        if (cached == null || !cached.ok()) {
            return RestoreLedgerVerification.failed("restore ledger not verified at startup");
        }
        if (!Objects.equals(deploymentId, cachedDeploymentId) || coreSchemaVersion != cachedSchemaVersion) {
            return RestoreLedgerVerification.failed("restore verification binding mismatch");
        }
        if (currentCoreOperationsCount < cached.minCoreOperationsCount()) {
            return RestoreLedgerVerification.failed("core operations regressed below ledger minimum");
        }
        return cached;
    }

    /** Cached startup verification (memory only); used by the runner before touching Core. */
    public Optional<RestoreLedgerVerification> cachedVerification(
            String deploymentId, int coreSchemaVersion) {
        RestoreLedgerVerification cached = cachedVerification;
        if (cached == null || !cached.ok()
                || !Objects.equals(deploymentId, cachedDeploymentId)
                || coreSchemaVersion != cachedSchemaVersion) {
            return Optional.empty();
        }
        return Optional.of(cached);
    }

    /** Current dataset fingerprint from the cached startup snapshot, when verified. */
    public Optional<String> currentDatasetFingerprint(String deploymentId, int coreSchemaVersion) {
        if (cachedVerification(deploymentId, coreSchemaVersion).isEmpty() || cachedAnchor == null) {
            return Optional.empty();
        }
        return Optional.of(ClaimProofJournalReader.datasetFingerprintSha256(
                deploymentId, cachedRestoreLedgerGeneration, cachedAnchor.anchorGeneration(),
                cachedAnchor.restoreCheckpointId(), coreSchemaVersion));
    }

    public Optional<String> currentRestoreCheckpointId(String deploymentId, int coreSchemaVersion) {
        if (cachedVerification(deploymentId, coreSchemaVersion).isEmpty() || cachedAnchor == null) {
            return Optional.empty();
        }
        return Optional.of(cachedAnchor.restoreCheckpointId());
    }

    /**
     * Explicit admin (re-)initialization ({@code /fugu core claim-proofs init}): bumps the anchor
     * generation, rewrites journal meta, and appends a RESTORE + BOOT_CONFIRMED pair for the
     * current boot so the next startup takes the normal BOOT_CONFIRMED path.
     */
    public RestoreLedgerVerification initializeFresh(
            String deploymentId,
            int coreSchemaVersion,
            String bootCoreDbSha256,
            long currentCoreOperationsCount,
            String checkpointIdOrNull,
            String legacyCutoffUtcOrNull) {
        try {
            RestoreLedgerVerification failure = checkExternalLedgerConfigured();
            if (failure != null) {
                return fail(deploymentId, coreSchemaVersion, failure.detailOrNull());
            }
            return initializeFreshLocked(
                    deploymentId, coreSchemaVersion, bootCoreDbSha256,
                    currentCoreOperationsCount, checkpointIdOrNull, legacyCutoffUtcOrNull);
        } catch (Exception ex) {
            return fail(deploymentId, coreSchemaVersion, "claim-proof init failed: " + ex.getMessage());
        }
    }

    /**
     * Appends the {@code BOOT_CONFIRMED} half of a register-restore pair for the already-running
     * boot: the preceding {@code RESTORE} entry fixed the restored DB hash, and this confirmation
     * (current ops count forward-fixed) is what lets the next startup take the normal
     * {@code BOOT_CONFIRMED} path instead of comparing a stale pre-open hash.
     */
    public RestoreLedgerVerification confirmCurrentBootAfterRegisterRestore(
            String deploymentId, int coreSchemaVersion, String bootCoreDbSha256,
            long currentCoreOperationsCount) {
        try {
            RestoreLedgerVerification failure = checkExternalLedgerConfigured();
            if (failure != null) {
                return fail(deploymentId, coreSchemaVersion, failure.detailOrNull());
            }
            ClaimProofAnchorStore.Anchor anchor = anchorStore.read()
                    .orElseThrow(() -> new IllegalStateException("anchor missing"));
            if (!anchor.selfHashValid() || !anchor.deploymentId().equals(deploymentId)) {
                return fail(deploymentId, coreSchemaVersion, "anchor invalid");
            }
            List<ExternalRestoreLedgerStore.LedgerEntry> entries = ledgerStore.readVerifiedEntries();
            if (entries.isEmpty()) {
                return fail(deploymentId, coreSchemaVersion, "restore ledger is empty");
            }
            ExternalRestoreLedgerStore.LedgerEntry latest = entries.get(entries.size() - 1);
            long minOps = Math.max(latest.minCoreOperationsCount(), currentCoreOperationsCount);
            ExternalRestoreLedgerStore.LedgerEntry confirmed = ledgerStore.appendBootConfirmed(
                    deploymentId, latest.restoreLedgerGeneration(), anchor.restoreCheckpointId(),
                    anchor.anchorGeneration(), coreSchemaVersion, minOps, bootCoreDbSha256,
                    UUID.randomUUID().toString(),
                    assetManifestSha256(deploymentId, anchor, latest.restoreLedgerGeneration(), coreSchemaVersion),
                    "core-runtime-register-restore");
            return succeed(deploymentId, coreSchemaVersion, anchor, confirmed);
        } catch (Exception ex) {
            return fail(deploymentId, coreSchemaVersion, "register-restore confirm failed: " + ex.getMessage());
        }
    }

    private RestoreLedgerVerification initializeFreshLocked(
            String deploymentId,
            int coreSchemaVersion,
            String bootCoreDbSha256,
            long currentCoreOperationsCount,
            String checkpointIdOrNull,
            String legacyCutoffUtcOrNull)
            throws Exception {
        ClaimProofAnchorStore.Anchor anchor =
                anchorStore.initialize(deploymentId, checkpointIdOrNull, legacyCutoffUtcOrNull);
        writeMeta(new JournalMeta(deploymentId, anchor.anchorGeneration(), anchor.restoreCheckpointId()));
        List<ExternalRestoreLedgerStore.LedgerEntry> entries = ledgerStore.readVerifiedEntries();
        long generation = entries.isEmpty()
                ? 1L
                : entries.get(entries.size() - 1).restoreLedgerGeneration() + 1L;
        String bootSha = bootCoreDbSha256 == null ? "" : bootCoreDbSha256;
        ledgerStore.appendRestore(
                deploymentId, generation, anchor.restoreCheckpointId(), anchor.anchorGeneration(),
                coreSchemaVersion, currentCoreOperationsCount, bootSha,
                assetManifestSha256(deploymentId, anchor, generation, coreSchemaVersion), "admin-init");
        ExternalRestoreLedgerStore.LedgerEntry confirmed = ledgerStore.appendBootConfirmed(
                deploymentId, generation, anchor.restoreCheckpointId(), anchor.anchorGeneration(),
                coreSchemaVersion, currentCoreOperationsCount, bootSha,
                UUID.randomUUID().toString(),
                assetManifestSha256(deploymentId, anchor, generation, coreSchemaVersion),
                "core-runtime-init");
        return succeed(deploymentId, coreSchemaVersion, anchor, confirmed);
    }

    private RestoreLedgerVerification checkExternalLedgerConfigured() {
        if (ledgerStore == null) {
            return RestoreLedgerVerification.failed(
                    "claim-proofs.external-ledger-path is not configured");
        }
        if (!ExternalRestoreLedgerStore.isExternalPath(
                ledgerStore.ledgerFile(), dataFolder, deploymentRoot)) {
            return RestoreLedgerVerification.failed(
                    "restore ledger path must be outside the deployment directory");
        }
        return null;
    }

    private RestoreLedgerVerification succeed(
            String deploymentId,
            int coreSchemaVersion,
            ClaimProofAnchorStore.Anchor anchor,
            ExternalRestoreLedgerStore.LedgerEntry confirmedEntry) {
        RestoreLedgerVerification ok = RestoreLedgerVerification.ok(
                confirmedEntry.restoreLedgerGeneration(),
                confirmedEntry.minCoreOperationsCount(),
                anchor.restoreCheckpointId());
        cachedAnchor = anchor;
        cachedRestoreLedgerGeneration = confirmedEntry.restoreLedgerGeneration();
        cachedDeploymentId = deploymentId;
        cachedSchemaVersion = coreSchemaVersion;
        cachedVerification = ok;
        return ok;
    }

    private RestoreLedgerVerification fail(
            String deploymentId, int coreSchemaVersion, String detail) {
        cachedDeploymentId = deploymentId;
        cachedSchemaVersion = coreSchemaVersion;
        cachedVerification = RestoreLedgerVerification.failed(detail);
        return cachedVerification;
    }

    private static String assetManifestSha256(
            String deploymentId,
            ClaimProofAnchorStore.Anchor anchor,
            long restoreLedgerGeneration,
            int coreSchemaVersion) {
        return Sha256.hexOfUtf8(
                deploymentId + "|" + restoreLedgerGeneration + "|" + anchor.anchorGeneration()
                        + "|" + anchor.restoreCheckpointId() + "|" + coreSchemaVersion);
    }

    // -------------------------------------------------------------------------------------------------
    // Journal originals
    // -------------------------------------------------------------------------------------------------

    @Override
    public CompletableFuture<Optional<ClaimProofRecord>> lookupProofAsync(ClaimAttemptId claimAttemptId) {
        Objects.requireNonNull(claimAttemptId, "claimAttemptId");
        try {
            return CompletableFuture.supplyAsync(() -> findByAttempt(claimAttemptId.value()), lookupExecutor);
        } catch (RuntimeException ex) {
            CompletableFuture<Optional<ClaimProofRecord>> failed = new CompletableFuture<>();
            failed.completeExceptionally(ex);
            return failed;
        }
    }

    /** Durable {@code PROVEN_PENDING_CORE} write (idempotent on identical re-stage). */
    public boolean stageProvenPendingCore(ClaimProofRecord record) {
        Objects.requireNonNull(record, "record");
        if (!STAGE_PROVEN_PENDING_CORE.equals(record.stage())) {
            throw new IllegalArgumentException("stageProvenPendingCore requires PROVEN_PENDING_CORE");
        }
        synchronized (lock) {
            try {
                Connection conn = connection();
                Optional<ClaimProofRecord> existing = findByAttemptLocked(conn, record.claimAttemptId().value());
                if (existing.isPresent()) {
                    return existing.get().equals(record);
                }
                String now = Instant.now().toString();
                try (PreparedStatement ps = conn.prepareStatement(
                        """
                        INSERT INTO claim_proofs(
                          claim_attempt_id, entitlement_id, operation_id, player_uuid, payload_sha256,
                          save_generation, saved_dat_sha256, stage, restore_checkpoint_id,
                          dataset_fingerprint_sha256, pruned_dat_sha256, created_at_utc, updated_at_utc)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?)
                        """)) {
                    bindRecord(ps, record, now);
                    ps.executeUpdate();
                }
                return true;
            } catch (SQLException ex) {
                throw new IllegalStateException("claim-proof journal write failed", ex);
            }
        }
    }

    public CompletableFuture<Boolean> stageProvenPendingCoreAsync(ClaimProofRecord record) {
        try {
            return CompletableFuture.supplyAsync(() -> stageProvenPendingCore(record), lookupExecutor);
        } catch (RuntimeException ex) {
            CompletableFuture<Boolean> failed = new CompletableFuture<>();
            failed.completeExceptionally(ex);
            return failed;
        }
    }

    /** {@code PROVEN_PENDING_CORE -> CORE_CONFIRMED} on exact original match (CAS). */
    public boolean promoteCoreConfirmed(String claimAttemptId, String savedDatSha256) {
        synchronized (lock) {
            try {
                Connection conn = connection();
                Optional<ClaimProofRecord> existing = findByAttemptLocked(conn, claimAttemptId);
                if (existing.isEmpty()) {
                    return false;
                }
                ClaimProofRecord current = existing.get();
                if (STAGE_CORE_CONFIRMED.equals(current.stage()) || STAGE_PRUNED.equals(current.stage())) {
                    return current.savedDatSha256().equals(savedDatSha256);
                }
                if (!STAGE_PROVEN_PENDING_CORE.equals(current.stage())
                        || !current.savedDatSha256().equals(savedDatSha256)) {
                    return false;
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        """
                        UPDATE claim_proofs SET stage = ?, updated_at_utc = ?
                        WHERE claim_attempt_id = ? AND stage = ? AND saved_dat_sha256 = ?
                        """)) {
                    ps.setString(1, STAGE_CORE_CONFIRMED);
                    ps.setString(2, Instant.now().toString());
                    ps.setString(3, claimAttemptId);
                    ps.setString(4, STAGE_PROVEN_PENDING_CORE);
                    ps.setString(5, savedDatSha256);
                    return ps.executeUpdate() == 1;
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("claim-proof journal promote failed", ex);
            }
        }
    }

    /** {@code CORE_CONFIRMED -> PRUNED} with the read-back pruned-image hash (CAS). */
    public boolean markPruned(String claimAttemptId, String prunedDatSha256) {
        if (prunedDatSha256 == null || !prunedDatSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("pruned_dat_sha256 must be 64 hex chars");
        }
        synchronized (lock) {
            try {
                Connection conn = connection();
                try (PreparedStatement ps = conn.prepareStatement(
                        """
                        UPDATE claim_proofs SET stage = ?, pruned_dat_sha256 = ?, updated_at_utc = ?
                        WHERE claim_attempt_id = ? AND stage = ?
                        """)) {
                    ps.setString(1, STAGE_PRUNED);
                    ps.setString(2, prunedDatSha256);
                    ps.setString(3, Instant.now().toString());
                    ps.setString(4, claimAttemptId);
                    ps.setString(5, STAGE_CORE_CONFIRMED);
                    return ps.executeUpdate() == 1;
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("claim-proof journal prune failed", ex);
            }
        }
    }

    public Optional<String> prunedDatSha256(String claimAttemptId) {
        synchronized (lock) {
            try {
                Connection conn = connection();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT pruned_dat_sha256 FROM claim_proofs WHERE claim_attempt_id = ?")) {
                    ps.setString(1, claimAttemptId);
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
                    }
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("claim-proof journal read failed", ex);
            }
        }
    }

    public Optional<ClaimProofRecord> findByAttempt(String claimAttemptId) {
        synchronized (lock) {
            try {
                return findByAttemptLocked(connection(), claimAttemptId);
            } catch (SQLException ex) {
                throw new IllegalStateException("claim-proof journal read failed", ex);
            }
        }
    }

    public List<ClaimProofRecord> findByEntitlement(String entitlementId) {
        synchronized (lock) {
            try {
                List<ClaimProofRecord> out = new ArrayList<>();
                try (PreparedStatement ps = connection().prepareStatement(
                        "SELECT * FROM claim_proofs WHERE entitlement_id = ? ORDER BY created_at_utc")) {
                    ps.setString(1, entitlementId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            out.add(rowToRecord(rs));
                        }
                    }
                }
                return List.copyOf(out);
            } catch (SQLException ex) {
                throw new IllegalStateException("claim-proof journal read failed", ex);
            }
        }
    }

    public List<ClaimProofRecord> findByPlayer(String playerUuid) {
        synchronized (lock) {
            try {
                List<ClaimProofRecord> out = new ArrayList<>();
                try (PreparedStatement ps = connection().prepareStatement(
                        "SELECT * FROM claim_proofs WHERE player_uuid = ? ORDER BY created_at_utc")) {
                    ps.setString(1, playerUuid);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            out.add(rowToRecord(rs));
                        }
                    }
                }
                return List.copyOf(out);
            } catch (SQLException ex) {
                throw new IllegalStateException("claim-proof journal read failed", ex);
            }
        }
    }

    public List<ClaimProofRecord> findByStage(String stage) {
        synchronized (lock) {
            try {
                List<ClaimProofRecord> out = new ArrayList<>();
                try (PreparedStatement ps = connection().prepareStatement(
                        "SELECT * FROM claim_proofs WHERE stage = ? ORDER BY created_at_utc")) {
                    ps.setString(1, stage);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            out.add(rowToRecord(rs));
                        }
                    }
                }
                return List.copyOf(out);
            } catch (SQLException ex) {
                throw new IllegalStateException("claim-proof journal read failed", ex);
            }
        }
    }

    // -------------------------------------------------------------------------------------------------
    // journal_meta
    // -------------------------------------------------------------------------------------------------

    public void writeMeta(JournalMeta meta) {
        Objects.requireNonNull(meta, "meta");
        synchronized (lock) {
            try {
                Connection conn = connection();
                conn.setAutoCommit(false);
                try {
                    upsertMeta(conn, "deployment_id", meta.deploymentId());
                    upsertMeta(conn, "anchor_generation", Long.toString(meta.anchorGeneration()));
                    upsertMeta(conn, "restore_checkpoint_id", meta.restoreCheckpointId());
                    conn.commit();
                } catch (SQLException ex) {
                    conn.rollback();
                    throw ex;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("journal meta write failed", ex);
            }
        }
    }

    public Optional<JournalMeta> readMeta() {
        synchronized (lock) {
            return readMetaLocked();
        }
    }

    private Optional<JournalMeta> readMetaQuietly() {
        try {
            synchronized (lock) {
                return readMetaLocked();
            }
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    private Optional<JournalMeta> readMetaLocked() {
        try {
            Connection conn = connection();
            String deployment = metaValue(conn, "deployment_id");
            String generation = metaValue(conn, "anchor_generation");
            String checkpoint = metaValue(conn, "restore_checkpoint_id");
            if (deployment == null || generation == null || checkpoint == null) {
                return Optional.empty();
            }
            return Optional.of(new JournalMeta(deployment, Long.parseLong(generation), checkpoint));
        } catch (SQLException ex) {
            throw new IllegalStateException("journal meta read failed", ex);
        }
    }

    private static void upsertMeta(Connection conn, String key, String value) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                """
                INSERT INTO journal_meta(meta_key, meta_value) VALUES (?, ?)
                ON CONFLICT(meta_key) DO UPDATE SET meta_value = excluded.meta_value
                """)) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    private static String metaValue(Connection conn, String key) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT meta_value FROM journal_meta WHERE meta_key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    // -------------------------------------------------------------------------------------------------
    // SQLite plumbing (single connection, serialized by lock; WAL + synchronous=FULL)
    // -------------------------------------------------------------------------------------------------

    private Connection connection() throws SQLException {
        if (closed) {
            throw new IllegalStateException("claim-proof journal is closed");
        }
        if (connection != null) {
            return connection;
        }
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException ignored) {
            // DriverManager fails below if truly absent; the shaded FuguCore jar carries it.
        }
        Path parent = dbFile.getParent();
        if (parent != null) {
            try {
                java.nio.file.Files.createDirectories(parent);
            } catch (IOException ex) {
                throw new SQLException("cannot create journal directory", ex);
            }
        }
        Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA synchronous=FULL");
            st.execute("PRAGMA busy_timeout=5000");
            st.execute(
                    """
                    CREATE TABLE IF NOT EXISTS journal_meta (
                      meta_key TEXT PRIMARY KEY,
                      meta_value TEXT NOT NULL
                    ) STRICT
                    """);
            st.execute(
                    """
                    CREATE TABLE IF NOT EXISTS claim_proofs (
                      claim_attempt_id TEXT PRIMARY KEY,
                      entitlement_id TEXT NOT NULL,
                      operation_id TEXT NOT NULL,
                      player_uuid TEXT NOT NULL,
                      payload_sha256 TEXT NOT NULL,
                      save_generation INTEGER NOT NULL,
                      saved_dat_sha256 TEXT NOT NULL,
                      stage TEXT NOT NULL CHECK(stage IN ('PROVEN_PENDING_CORE','CORE_CONFIRMED','PRUNED','QUARANTINED')),
                      restore_checkpoint_id TEXT,
                      dataset_fingerprint_sha256 TEXT,
                      pruned_dat_sha256 TEXT,
                      created_at_utc TEXT NOT NULL,
                      updated_at_utc TEXT NOT NULL
                    ) STRICT
                    """);
            st.execute(
                    "CREATE INDEX IF NOT EXISTS idx_claim_proofs_entitlement "
                            + "ON claim_proofs(entitlement_id)");
            st.execute(
                    "CREATE INDEX IF NOT EXISTS idx_claim_proofs_stage ON claim_proofs(stage)");
        }
        connection = conn;
        return connection;
    }

    private Optional<ClaimProofRecord> findByAttemptLocked(Connection conn, String claimAttemptId)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT * FROM claim_proofs WHERE claim_attempt_id = ?")) {
            ps.setString(1, claimAttemptId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rowToRecord(rs)) : Optional.empty();
            }
        }
    }

    private static ClaimProofRecord rowToRecord(ResultSet rs) throws SQLException {
        return new ClaimProofRecord(
                new ClaimAttemptId(rs.getString("claim_attempt_id")),
                new EntitlementId(rs.getString("entitlement_id")),
                rs.getString("operation_id"),
                rs.getString("player_uuid"),
                rs.getString("payload_sha256"),
                rs.getLong("save_generation"),
                rs.getString("saved_dat_sha256"),
                rs.getString("stage"),
                rs.getString("restore_checkpoint_id"),
                rs.getString("dataset_fingerprint_sha256"));
    }

    private static void bindRecord(PreparedStatement ps, ClaimProofRecord record, String now)
            throws SQLException {
        ps.setString(1, record.claimAttemptId().value());
        ps.setString(2, record.entitlementId().value());
        ps.setString(3, record.operationId());
        ps.setString(4, record.playerUuid());
        ps.setString(5, record.payloadSha256());
        ps.setLong(6, record.saveGeneration());
        ps.setString(7, record.savedDatSha256());
        ps.setString(8, record.stage());
        ps.setString(9, record.restoreCheckpointIdOrNull());
        ps.setString(10, record.datasetFingerprintSha256OrNull());
        ps.setString(11, now);
        ps.setString(12, now);
    }

    @Override
    public void close() {
        synchronized (lock) {
            closed = true;
            if (connection != null) {
                try {
                    connection.close();
                } catch (SQLException ignored) {
                    // Preserve shutdown.
                }
                connection = null;
            }
        }
        lookupExecutor.shutdownNow();
    }
}
