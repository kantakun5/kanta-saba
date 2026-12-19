package dev.fugu.blocks.anchor;

import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.db.BlocksSchemaDdl;
import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.blocks.model.BoundaryPhase;
import dev.fugu.blocks.model.HaltCode;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.model.StartupClassificationReport;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Deterministic startup classification decision tree, Step 0 to Step 5
 * (B-233b design 2.2.1), fully read-only: no writes, no DDL, no sidecar
 * creation on the original database, no automatic cleanup. Wave-2 normal
 * startup produces a read-only report only; any maintenance sweep/restore is
 * a separately approved quiescent procedure outside this class.
 *
 * <p>Fixed priority: Step 0 (DB/PRAGMA unreadable) -&gt; 1a (external WAL +
 * referenced snapshots + mirror self-consistency, DB-independent) -&gt; 1b
 * (local DB self-consistency only) -&gt; 2a/2b (one side ahead) -&gt; 2c
 * (equal maxima: surviving-interval set + all-24-column mutual check) -&gt;
 * Step 3 (unfinished boundaries / residual rows, incl. ACTIVE
 * {@code operation_fences}) -&gt; 4a (independent area unavailable) -&gt;
 * 4b/4c (single-entry exclusive split of anomalies vs eligible expired
 * drafts) -&gt; Step 5 NORMAL_START. The three-frame report separates the
 * primary halt code, independently observed reasons, and checks that became
 * unobservable behind an earlier failure (never claimed clean).
 */
public final class StartupClassifier {

    /** Read-only Blocks DB access: exactly one approved route (proof or copy set). */
    public record BlocksDbAccess(
            Path dbPath,
            SqliteReadOnlyOpener.QuiescenceProof quiescenceProof,
            SqliteReadOnlyOpener.InspectionCopySet inspectionCopySet) {

        public BlocksDbAccess {
            Objects.requireNonNull(dbPath, "dbPath");
        }

        public static BlocksDbAccess immutable(Path dbPath, SqliteReadOnlyOpener.QuiescenceProof proof) {
            return new BlocksDbAccess(dbPath, proof, null);
        }

        public static BlocksDbAccess inspectionCopy(
                Path dbPath, SqliteReadOnlyOpener.InspectionCopySet copySet) {
            return new BlocksDbAccess(dbPath, null, copySet);
        }
    }

    /** Step 4a area availability (FILE_ABSENT etc. are unavailable, never clean). */
    public enum AreaAvailability {
        READABLE,
        FILE_ABSENT,
        UNREADABLE_UNKNOWN,
        OWNER_MISMATCH,
        MULTIPLE_OR_CORRUPT_OR_UNREADABLE;

        public boolean isReadable() {
            return this == READABLE;
        }
    }

    /**
     * One expired-draft candidate evaluated against the six eligibility
     * conditions of design Step 4 (all-batch stored/finished set non-empty,
     * gateway expiry at/before bootNow, reconstructed inventory match, whole
     * directory absence proved, zero unfinished related orders/PUT/DELETE,
     * and the owned-set completeness expressed by {@code ownedItemCount >= 1}
     * together with {@code allStoredFinishedOpenClosed} over the full set).
     */
    public record ExpiredDraftCandidate(
            String draftId,
            long ownedItemCount,
            boolean allStoredFinishedOpenClosed,
            Long gatewayExpiresEpochSec,
            long bootNowEpochSec,
            boolean inventoryMatches,
            boolean directoryAbsentProved,
            long unfinishedRelatedCount) {

        public ExpiredDraftCandidate {
            if (draftId == null || draftId.isBlank()) {
                throw new IllegalArgumentException("draftId must not be blank");
            }
            if (ownedItemCount < 0 || unfinishedRelatedCount < 0) {
                throw new IllegalArgumentException("counts must be >= 0");
            }
        }

        /** All six eligibility conditions (independent of other anomalies). */
        public boolean isEligible() {
            return ownedItemCount >= 1
                    && allStoredFinishedOpenClosed
                    && gatewayExpiresEpochSec != null
                    && gatewayExpiresEpochSec <= bootNowEpochSec
                    && inventoryMatches
                    && directoryAbsentProved
                    && unfinishedRelatedCount == 0;
        }
    }

    /** Step 4 inputs: area availability, anomalies, expired-draft candidates. */
    public record Step4Inputs(
            Map<IndependentEvidenceArea, AreaAvailability> areaAvailability,
            List<String> externalAnomalies,
            List<ExpiredDraftCandidate> expiredDraftCandidates) {

        public Step4Inputs {
            Map<IndependentEvidenceArea, AreaAvailability> copy =
                    new EnumMap<>(IndependentEvidenceArea.class);
            if (areaAvailability != null) {
                copy.putAll(areaAvailability);
            }
            areaAvailability = Map.copyOf(copy);
            externalAnomalies = externalAnomalies == null ? List.of() : List.copyOf(externalAnomalies);
            expiredDraftCandidates = expiredDraftCandidates == null
                    ? List.of() : List.copyOf(expiredDraftCandidates);
        }

        public static Step4Inputs allReadable() {
            Map<IndependentEvidenceArea, AreaAvailability> availability =
                    new EnumMap<>(IndependentEvidenceArea.class);
            for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
                availability.put(area, AreaAvailability.READABLE);
            }
            return new Step4Inputs(availability, List.of(), List.of());
        }
    }

    /** Detailed classification: the canonical report plus the Step-4 split. */
    public record ClassificationDetail(
            StartupClassificationReport report,
            List<String> eligibleOfflineExpiredDrafts,
            List<String> allExpiredDraftCandidateIds,
            List<String> externalAnomalies) {

        public ClassificationDetail {
            Objects.requireNonNull(report, "report");
            eligibleOfflineExpiredDrafts = List.copyOf(eligibleOfflineExpiredDrafts);
            allExpiredDraftCandidateIds = List.copyOf(allExpiredDraftCandidateIds);
            externalAnomalies = List.copyOf(externalAnomalies);
        }
    }

    /**
     * Expected deployment identity for the Step 1b seq-1 checkpoint check
     * (P2-7). Both values must be supplied together; the legacy constructor
     * leaves the expectation unset and skips the identity check.
     */
    public record ExpectedIdentity(String deploymentId, long controlEpoch) {
        public ExpectedIdentity {
            if (deploymentId == null || deploymentId.isBlank()) {
                throw new IllegalArgumentException("expected deploymentId must not be blank");
            }
            if (controlEpoch < 0L) {
                throw new IllegalArgumentException("expected controlEpoch must be >= 0");
            }
        }
    }

    private final ExternalWalStore walStore;
    private final ExpectedIdentity expectedIdentity;

    /** Runs after the read-only DB phase and before post-read verification. Test seam only. */
    private volatile Runnable postReadHookForTest;

    /** Legacy constructor: no expected deployment identity (Step 1b identity check skipped). */
    public StartupClassifier(ExternalWalStore walStore) {
        this(walStore, (ExpectedIdentity) null);
    }

    /** Expected-identity constructor (P2-7): seq-1 deploymentId/controlEpoch must match exactly. */
    public StartupClassifier(ExternalWalStore walStore, String expectedDeploymentId, long expectedControlEpoch) {
        this(walStore, new ExpectedIdentity(expectedDeploymentId, expectedControlEpoch));
    }

    public StartupClassifier(ExternalWalStore walStore, ExpectedIdentity expectedIdentity) {
        this.walStore = Objects.requireNonNull(walStore, "walStore");
        this.expectedIdentity = expectedIdentity;
    }

    /** Factory form of {@link #StartupClassifier(ExternalWalStore, String, long)}. */
    public static StartupClassifier withExpectedIdentity(
            ExternalWalStore walStore, String expectedDeploymentId, long expectedControlEpoch) {
        return new StartupClassifier(walStore, expectedDeploymentId, expectedControlEpoch);
    }

    public boolean hasExpectedIdentity() {
        return expectedIdentity != null;
    }

    /** Expected seq-1 {@code deployment_id}, or null when no expectation was supplied. */
    public String expectedDeploymentId() {
        return expectedIdentity == null ? null : expectedIdentity.deploymentId();
    }

    /** Expected seq-1 {@code control_epoch}, or -1 when no expectation was supplied. */
    public long expectedControlEpoch() {
        return expectedIdentity == null ? -1L : expectedIdentity.controlEpoch();
    }

    public java.util.Optional<ExpectedIdentity> expectedIdentity() {
        return java.util.Optional.ofNullable(expectedIdentity);
    }

    /**
     * Package-private test seam (same pattern as
     * {@code ExternalWalStore.setFailureHookForTest}): invoked after the
     * read-only classification reads complete and immediately before the
     * post-read {@code verifyUnchangedAfterRead()} re-verification, so tests
     * can simulate a writer landing during the read window deterministically.
     */
    void setPostReadHookForTest(Runnable hook) {
        this.postReadHookForTest = hook;
    }

    public StartupClassificationReport classify(BlocksDbAccess access, Step4Inputs step4) {
        return classifyDetailed(access, step4).report();
    }

    public ClassificationDetail classifyDetailed(BlocksDbAccess access, Step4Inputs step4) {
        ClassificationDetail result = classifyDetailedInternal(access, step4);
        // P1-7 part 1: after the read-only classification reads complete,
        // re-verify every bound handle. Any identity/SHA-256 drift since
        // binding fails closed: a NORMAL_START computed over a file that
        // changed under the reader must never reach writer promotion.
        List<String> drift = postReadDriftProblems(access);
        if (drift.isEmpty()) {
            return result;
        }
        if (result.report().isNormalStart()) {
            List<String> observed = new ArrayList<>();
            observed.add(HaltCode.DB_OR_PRAGMA_UNREADABLE.haltCode());
            observed.addAll(drift);
            return detail(StartupClassificationReport.halt(
                    HaltCode.DB_OR_PRAGMA_UNREADABLE, observed, List.of()), step4);
        }
        // Already halted: keep the primary code, append the drift fact.
        List<String> observed = new ArrayList<>(result.report().observedReasons());
        observed.addAll(drift);
        return detail(new StartupClassificationReport(
                result.report().primaryHaltCode(),
                observed,
                result.report().unobservableChecks(),
                result.report().unresolvedReconciliation()), step4);
    }

    /**
     * Post-read re-verification problems for every bound handle on
     * {@code access} (empty when both handles are unbound or unchanged).
     */
    List<String> postReadDriftProblems(BlocksDbAccess access) {
        Runnable hook = postReadHookForTest;
        if (hook != null) {
            hook.run();
        }
        List<String> problems = new ArrayList<>();
        var proof = access.quiescenceProof();
        if (proof != null && proof.isBound() && !proof.verifyUnchangedAfterRead()) {
            problems.add("Step0:post-read-identity-drift:verifyUnchangedAfterRead-failed:quiescenceProof");
        }
        var copySet = access.inspectionCopySet();
        if (copySet != null && copySet.isBound() && !copySet.verifyUnchangedAfterRead()) {
            problems.add("Step0:post-read-identity-drift:verifyUnchangedAfterRead-failed:inspectionCopySet");
        }
        return problems;
    }

    private ClassificationDetail classifyDetailedInternal(BlocksDbAccess access, Step4Inputs step4) {
        Objects.requireNonNull(access, "access");
        Objects.requireNonNull(step4, "step4");

        // Step 1a is DB-independent: observe it even when Step 0 fails, so a
        // broken external ledger is an observed fact, never hidden behind 0.
        ExternalWalStore.VerificationReport external = walStore.verifyExternalSelfConsistency();
        List<String> externalProblems = external.ok() ? List.of() : external.problems();

        // ------------------------------------------------------------ Step 0
        Connection connection = null;
        List<String> step0Reasons = new ArrayList<>();
        Map<Long, CanonicalStateDigest.AnchorCheckpoint> localRows = new TreeMap<>();
        String liveCanonicalDigest = null;
        try {
            connection = SqliteReadOnlyOpener.openReadOnly(
                    access.dbPath(), access.quiescenceProof(), access.inspectionCopySet());
            if (!journalModeAcceptable(connection, access)) {
                step0Reasons.add("Step0:journal_mode-not-wal");
            }
            try {
                // Counts AND sqlite_master.sql bodies must match the frozen DDL.
                BlocksSchemaDdl.verifySchema(connection, false);
            } catch (IllegalStateException ex) {
                step0Reasons.add("Step0:blocks-schema-inventory-mismatch:" + ex.getMessage());
            }
            if (!schemaMetaOk(connection)) {
                step0Reasons.add("Step0:schema_meta-mismatch");
            }
        } catch (Exception ex) {
            step0Reasons.add("Step0:blocks-db-unreadable:" + ex.getMessage());
        }
        if (!step0Reasons.isEmpty()) {
            List<String> observed = new ArrayList<>();
            observed.add(HaltCode.DB_OR_PRAGMA_UNREADABLE.haltCode());
            observed.addAll(step0Reasons);
            observed.addAll(externalProblems);
            // The read-only connection opened above must never leak on this
            // early-return path (P2-12).
            closeQuietly(connection);
            return detail(StartupClassificationReport.halt(
                    HaltCode.DB_OR_PRAGMA_UNREADABLE,
                    observed,
                    unobservable("Step 1b", "Step 2a/2b/2c", "Step 3", "Step 4a", "Step 4b/4c")),
                    step4);
        }

        // ------------------------------------------------------------ Step 1a
        if (!external.ok()) {
            List<String> observed = new ArrayList<>();
            observed.add(HaltCode.WAL_CORRUPT_OR_MIRROR_MISMATCH.haltCode());
            for (String problem : externalProblems) {
                observed.add("Step1a:" + problem);
            }
            try {
                connection.close();
            } catch (SQLException ignored) {
                // read-only connection; primary classification already decided
            }
            return detail(StartupClassificationReport.halt(
                    HaltCode.WAL_CORRUPT_OR_MIRROR_MISMATCH,
                    observed,
                    unobservable("Step 1b", "Step 2a/2b/2c", "Step 3", "Step 4a", "Step 4b/4c")),
                    step4);
        }

        // ------------------------------------------------------------ Step 1b
        List<String> step1bProblems = new ArrayList<>();
        try {
            localRows = readLocalCheckpoints(connection);
            if (localRows.isEmpty()) {
                step1bProblems.add("Step1b:no-local-checkpoints");
            } else {
                verifyLocalSelfChain(localRows, step1bProblems);
                verifyExpectedIdentity(localRows, step1bProblems);
                liveCanonicalDigest = computeLiveCanonicalDigest(connection);
                long maxLocal = localRows.keySet().stream().mapToLong(Long::longValue).max().orElse(0L);
                String stored = localRows.get(maxLocal).canonicalStateDigest();
                if (!stored.equals(liveCanonicalDigest)) {
                    step1bProblems.add("Step1b:live-canonical-digest-mismatch:maxLocalSeq=" + maxLocal);
                }
            }
        } catch (SQLException ex) {
            step1bProblems.add("Step1b:local-read-failed:" + ex.getMessage());
        }
        if (!step1bProblems.isEmpty()) {
            List<String> observed = new ArrayList<>();
            observed.add(HaltCode.LOCAL_DB_DIGEST_MISMATCH.haltCode());
            observed.addAll(step1bProblems);
            closeQuietly(connection);
            return detail(StartupClassificationReport.halt(
                    HaltCode.LOCAL_DB_DIGEST_MISMATCH,
                    observed,
                    unobservable("Step 2a/2b/2c", "Step 3", "Step 4a", "Step 4b/4c")),
                    step4);
        }

        // ------------------------------------------------------------ Step 2
        List<ExternalWalStore.WalEntry> externalEntries = external.entries();
        long maxExternal = external.maxSeq();
        long maxLocal = localRows.keySet().stream().mapToLong(Long::longValue).max().orElse(0L);
        if (maxLocal > maxExternal) {
            closeQuietly(connection);
            return detail(StartupClassificationReport.halt(
                    HaltCode.LOCAL_AHEAD,
                    List.of(HaltCode.LOCAL_AHEAD.haltCode(),
                            "Step2a:maxLocalSeq=" + maxLocal + ">maxExternalSeq=" + maxExternal),
                    unobservable("Step 3", "Step 4a", "Step 4b/4c")),
                    step4);
        }
        if (maxExternal > maxLocal) {
            closeQuietly(connection);
            return detail(StartupClassificationReport.halt(
                    HaltCode.EXTERNAL_AHEAD,
                    List.of(HaltCode.EXTERNAL_AHEAD.haltCode(),
                            "Step2b:maxExternalSeq=" + maxExternal + ">maxLocalSeq=" + maxLocal),
                    unobservable("Step 3", "Step 4a", "Step 4b/4c")),
                    step4);
        }
        // Step 2c: equal maxima -- surviving-interval set + stored-24 equality.
        List<String> step2cProblems = new ArrayList<>();
        Set<Long> expectedSeqs = new HashSet<>();
        for (long[] interval : walStore.expectedSurvivingIntervals(externalEntries)) {
            for (long seq = interval[0]; seq <= interval[1]; seq++) {
                expectedSeqs.add(seq);
            }
        }
        if (!expectedSeqs.equals(localRows.keySet())) {
            step2cProblems.add("Step2c:surviving-interval-seq-set-mismatch");
        }
        Map<Long, CanonicalStateDigest.AnchorCheckpoint> externalBySeq = new TreeMap<>();
        for (var entry : externalEntries) {
            externalBySeq.put(entry.checkpoint().anchorSeq(), entry.checkpoint());
        }
        for (Map.Entry<Long, CanonicalStateDigest.AnchorCheckpoint> local : localRows.entrySet()) {
            var remote = externalBySeq.get(local.getKey());
            if (remote == null || !local.getValue().storedEquals(remote)) {
                step2cProblems.add("Step2c:stored24-mismatch:seq=" + local.getKey());
            }
        }
        if (!step2cProblems.isEmpty()) {
            List<String> observed = new ArrayList<>();
            observed.add(HaltCode.WAL_CORRUPT_OR_MIRROR_MISMATCH.haltCode());
            observed.addAll(step2cProblems);
            closeQuietly(connection);
            return detail(StartupClassificationReport.halt(
                    HaltCode.WAL_CORRUPT_OR_MIRROR_MISMATCH,
                    observed,
                    unobservable("Step 3", "Step 4a", "Step 4b/4c")),
                    step4);
        }

        // ------------------------------------------------------------ Step 3
        List<String> residualReasons = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        try {
            collectUnfinishedBoundaries(localRows, residualReasons, unresolved);
            collectResidualRows(connection, externalEntries, residualReasons, unresolved);
        } catch (SQLException ex) {
            residualReasons.add("Step3:residual-scan-failed:" + ex.getMessage());
        }
        if (!residualReasons.isEmpty()) {
            List<String> observed = new ArrayList<>();
            observed.add(HaltCode.RESIDUAL_UNFINISHED.haltCode());
            observed.addAll(residualReasons);
            closeQuietly(connection);
            return detail(StartupClassificationReport.halt(
                    HaltCode.RESIDUAL_UNFINISHED, observed,
                    unobservable("Step 4a", "Step 4b/4c"), unresolved),
                    step4);
        }

        closeQuietly(connection);

        // ------------------------------------------------------------ Step 4a
        Map<IndependentEvidenceArea, AreaAvailability> availability = step4.areaAvailability();
        List<String> unavailable = new ArrayList<>();
        for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
            AreaAvailability state = availability.get(area);
            if (state == null || !state.isReadable()) {
                unavailable.add("Step4a:" + area.name() + "=" + (state == null ? "UNOBSERVED" : state.name()));
            }
        }
        if (!unavailable.isEmpty()) {
            List<String> observed = new ArrayList<>();
            observed.add(HaltCode.INDEPENDENT_SOURCE_UNAVAILABLE.haltCode());
            observed.addAll(unavailable);
            return detail(StartupClassificationReport.halt(
                    HaltCode.INDEPENDENT_SOURCE_UNAVAILABLE,
                    observed,
                    unobservable("Step 4b/4c")),
                    step4);
        }

        // --------------------------------------------------------- Step 4b/4c
        List<String> eligible = new ArrayList<>();
        for (ExpiredDraftCandidate candidate : step4.expiredDraftCandidates()) {
            if (candidate.isEligible()) {
                eligible.add(candidate.draftId());
            }
        }
        if (!step4.externalAnomalies().isEmpty()) {
            List<String> observed = new ArrayList<>();
            observed.add(HaltCode.PREMATURE_EXTERNAL_ADVANCE.haltCode());
            for (String anomaly : step4.externalAnomalies()) {
                observed.add("Step4b:" + anomaly);
            }
            for (String draftId : eligible) {
                observed.add("Step4c-candidate-coexisting:draftId=" + draftId);
            }
            return detail(StartupClassificationReport.halt(
                    HaltCode.PREMATURE_EXTERNAL_ADVANCE, observed, List.of()),
                    step4);
        }
        if (!eligible.isEmpty()) {
            List<String> observed = new ArrayList<>();
            observed.add(HaltCode.OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED.haltCode());
            List<String> unresolvedCarried = new ArrayList<>();
            for (String draftId : eligible) {
                observed.add("Step4c:eligibleOfflineExpiredDraft:draftId=" + draftId);
                unresolvedCarried.add("ELIGIBLE_OFFLINE_EXPIRED_DRAFT:" + draftId);
            }
            return detail(StartupClassificationReport.halt(
                    HaltCode.OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED, observed,
                    List.of(), unresolvedCarried),
                    step4);
        }

        // ------------------------------------------------------------ Step 5
        return detail(StartupClassificationReport.normalStart(), step4);
    }

    private ClassificationDetail detail(StartupClassificationReport report, Step4Inputs step4) {
        List<String> eligible = new ArrayList<>();
        List<String> allCandidateIds = new ArrayList<>();
        for (ExpiredDraftCandidate candidate : step4.expiredDraftCandidates()) {
            allCandidateIds.add(candidate.draftId());
            if (candidate.isEligible()) {
                eligible.add(candidate.draftId());
            }
        }
        // Eligibility is only established once the Step 4b/4c split is actually
        // reached. On every earlier stop (Step 0/1a/1b/2/3/4a) the candidates
        // were never evaluated against a surviving baseline, so the eligible
        // list stays empty (the raw candidate ids remain for reporting).
        boolean step4SplitReached = report.primaryHaltCode() == HaltCode.PREMATURE_EXTERNAL_ADVANCE
                || report.primaryHaltCode() == HaltCode.OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED;
        if (!step4SplitReached) {
            eligible = List.of();
        }
        return new ClassificationDetail(
                report, eligible, allCandidateIds, step4.externalAnomalies());
    }

    private static List<String> unobservable(String... steps) {
        List<String> out = new ArrayList<>();
        for (String step : steps) {
            out.add("UNOBSERVABLE_DUE_TO_PREREQUISITE_FAILURE(" + step + ")");
        }
        return out;
    }

    private static boolean journalModeAcceptable(Connection connection, BlocksDbAccess access)
            throws SQLException {
        String mode;
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
            mode = rs.next() ? rs.getString(1) : null;
        }
        if ("wal".equalsIgnoreCase(mode)) {
            return true;
        }
        if (access.inspectionCopySet() == null && access.quiescenceProof() != null) {
            // immutable=1 over a clean WAL-mode file reports the rollback view
            // ("delete"); the file header's write/read versions (2/2) prove WAL.
            try {
                byte[] header = Files.readAllBytes(access.dbPath());
                return header.length >= 20 && header[18] == 2 && header[19] == 2;
            } catch (IOException ex) {
                return false;
            }
        }
        return false;
    }

    private static boolean schemaMetaOk(Connection connection) throws SQLException {
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT version, schema_sha256 FROM schema_meta WHERE id = 1")) {
            if (!rs.next()) {
                return false;
            }
            // Format alone is not sufficient: the stored hash must equal the
            // frozen-DDL-derived expectation exactly (P1-2).
            return rs.getLong(1) == BlocksSchemaDdl.SCHEMA_VERSION
                    && BlocksSchemaDdl.EXPECTED_SCHEMA_SHA256.equals(rs.getString(2));
        }
    }

    private static Map<Long, CanonicalStateDigest.AnchorCheckpoint> readLocalCheckpoints(
            Connection connection) throws SQLException {
        String sql = "SELECT anchor_seq, wal_line_seq, boundary_id, boundary_step_seq, boundary_phase,"
                + " boundary_outcome, boundary_domain, boundary_ref_id, deployment_id, control_epoch,"
                + " restore_set_id, restore_manifest_sha256, supersedes_restore_set_id,"
                + " supersedes_anchor_seq, restored_from_local_seq, schema_version,"
                + " canonical_state_digest, event_chain_digest, prev_chain_digest,"
                + " core_independent_digest, world_independent_digest, players_independent_digest,"
                + " gateway_independent_digest, created_epoch_ms"
                + " FROM integrity_checkpoints ORDER BY anchor_seq ASC";
        Map<Long, CanonicalStateDigest.AnchorCheckpoint> rows = new TreeMap<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                var cp = CanonicalStateDigest.AnchorCheckpoint.fromResultSet(rs);
                rows.put(cp.anchorSeq(), cp);
            }
        }
        return rows;
    }

    /**
     * P2-7: when an expected identity was supplied, the seq-1 checkpoint's
     * {@code deployment_id} and {@code control_epoch} must match it exactly;
     * any mismatch is a Step 1b identity halt. A missing seq-1 row is already
     * reported as {@code local-head-missing} by the self-chain check, so it
     * is not duplicated here.
     */
    private void verifyExpectedIdentity(
            Map<Long, CanonicalStateDigest.AnchorCheckpoint> rows, List<String> problems) {
        if (expectedIdentity == null) {
            return;
        }
        var seq1 = rows.get(1L);
        if (seq1 == null) {
            return;
        }
        if (!expectedIdentity.deploymentId().equals(seq1.deploymentId())) {
            problems.add("Step1b:identity-mismatch:deploymentId:expected="
                    + expectedIdentity.deploymentId() + ":actual=" + seq1.deploymentId());
        }
        if (expectedIdentity.controlEpoch() != seq1.controlEpoch()) {
            problems.add("Step1b:identity-mismatch:controlEpoch:expected="
                    + expectedIdentity.controlEpoch() + ":actual=" + seq1.controlEpoch());
        }
    }

    private static void verifyLocalSelfChain(
            Map<Long, CanonicalStateDigest.AnchorCheckpoint> rows, List<String> problems) {
        CanonicalStateDigest.AnchorCheckpoint previous = null;
        // Expected next boundary_step_seq per boundary (two-phase boundaries
        // must run 1,2,3,... contiguously from their first surviving row).
        Map<String, Long> expectedStepByBoundary = new LinkedHashMap<>();
        for (var cp : rows.values()) {
            if (!cp.verifyEventChainDigest()) {
                problems.add("Step1b:event-chain-recompute-mismatch:seq=" + cp.anchorSeq());
            }
            if (previous == null) {
                // Local head must be seq 1 (INIT_EMPTY). A first surviving row
                // above seq 1 means the local head (or a whole prefix interval)
                // is missing -- never silently accept a mid-sequence start.
                if (cp.anchorSeq() != 1L) {
                    problems.add("Step1b:local-head-missing:firstSeq=" + cp.anchorSeq());
                } else {
                    String genesis = CanonicalStateDigest.genesisChainDigest(
                            cp.deploymentId(), cp.restoreSetId());
                    if (!genesis.equals(cp.prevChainDigest())) {
                        problems.add("Step1b:genesis-prev-mismatch:seq=1");
                    }
                }
            }
            if (previous != null && cp.anchorSeq() == previous.anchorSeq() + 1
                    && !"RESTORE_SEAL".equals(cp.boundaryPhase())
                    && !cp.prevChainDigest().equals(previous.eventChainDigest())) {
                problems.add("Step1b:local-prev-link-mismatch:seq=" + cp.anchorSeq());
            }
            boolean sealPhase = "RESTORE_SEAL".equals(cp.boundaryPhase());
            if (previous != null && !sealPhase && cp.anchorSeq() != previous.anchorSeq() + 1) {
                problems.add("Step1b:local-gap-without-seal:seq=" + cp.anchorSeq());
            }
            if (sealPhase && previous != null) {
                // A seal may restart the surviving interval, but its own linkage
                // must be sound: supersedes == sealSeq-1 and restored-from must
                // not point past the last surviving pre-seal local row.
                Long supersedes = cp.supersedesAnchorSeq();
                Long restoredFrom = cp.restoredFromLocalSeq();
                if (supersedes == null || supersedes.longValue() != cp.anchorSeq() - 1L
                        || restoredFrom == null || restoredFrom.longValue() > previous.anchorSeq()
                        || restoredFrom.longValue() < 1L) {
                    problems.add("Step1b:local-seal-link-mismatch:seq=" + cp.anchorSeq());
                }
            }
            // Boundary step structure: two-phase steps are contiguous from 1;
            // single-step phases (INIT_EMPTY/LOCAL_COMMIT/RESTORE_SEAL) are step 1.
            BoundaryPhase phase;
            try {
                phase = BoundaryPhase.fromWireName(cp.boundaryPhase());
            } catch (RuntimeException ex) {
                problems.add("Step1b:unknown-boundary-phase:seq=" + cp.anchorSeq());
                phase = null;
            }
            if (phase != null) {
                if (phase.isTwoPhase()) {
                    long expected = expectedStepByBoundary.getOrDefault(cp.boundaryId(), 1L);
                    if (cp.boundaryStepSeq() != expected) {
                        problems.add("Step1b:boundary-step-structure:boundaryId=" + cp.boundaryId()
                                + ":seq=" + cp.anchorSeq() + ":expectedStep=" + expected
                                + ":actualStep=" + cp.boundaryStepSeq());
                    } else {
                        expectedStepByBoundary.put(cp.boundaryId(), expected + 1L);
                    }
                } else if (cp.boundaryStepSeq() != 1L) {
                    problems.add("Step1b:boundary-step-structure:boundaryId=" + cp.boundaryId()
                            + ":seq=" + cp.anchorSeq() + ":expectedStep=1"
                            + ":actualStep=" + cp.boundaryStepSeq());
                }
            }
            previous = cp;
        }
    }

    private static String computeLiveCanonicalDigest(Connection connection) throws SQLException {
        boolean wasAutoCommit = connection.getAutoCommit();
        try {
            connection.setAutoCommit(false);
            String digest = CanonicalStateDigest.computeCanonicalStateDigest(connection);
            connection.rollback();
            return digest;
        } finally {
            try {
                connection.setAutoCommit(wasAutoCommit);
            } catch (SQLException ignored) {
                // surfaced by the caller's read failure path design
            }
        }
    }

    private static void collectUnfinishedBoundaries(
            Map<Long, CanonicalStateDigest.AnchorCheckpoint> rows,
            List<String> reasons, List<String> unresolved) {
        Map<String, List<Long>> stepsByBoundary = new LinkedHashMap<>();
        Map<String, Boolean> hasCommitted = new LinkedHashMap<>();
        for (var cp : rows.values()) {
            BoundaryPhase phase;
            try {
                phase = BoundaryPhase.fromWireName(cp.boundaryPhase());
            } catch (RuntimeException ex) {
                reasons.add("Step3:unknown-boundary-phase:seq=" + cp.anchorSeq());
                continue;
            }
            if (!phase.isTwoPhase()) {
                continue;
            }
            stepsByBoundary.computeIfAbsent(cp.boundaryId(), k -> new ArrayList<>())
                    .add(cp.boundaryStepSeq());
            if (phase == BoundaryPhase.COMMITTED_BOUNDARY) {
                hasCommitted.put(cp.boundaryId(), Boolean.TRUE);
            }
        }
        for (Map.Entry<String, List<Long>> boundary : stepsByBoundary.entrySet()) {
            String boundaryId = boundary.getKey();
            List<Long> steps = boundary.getValue().stream().sorted().toList();
            boolean contiguous = steps.get(0) == 1L;
            for (int i = 1; i < steps.size() && contiguous; i++) {
                contiguous = steps.get(i) == steps.get(i - 1) + 1;
            }
            if (!Boolean.TRUE.equals(hasCommitted.get(boundaryId))) {
                reasons.add("Step3:unfinished-boundary:" + boundaryId);
                unresolved.add("UNFINISHED_BOUNDARY:" + boundaryId);
            } else if (!contiguous) {
                reasons.add("Step3:boundary-step-gap:" + boundaryId);
                unresolved.add("UNFINISHED_BOUNDARY:" + boundaryId);
            }
        }
    }

    private static void collectResidualRows(
            Connection connection,
            List<ExternalWalStore.WalEntry> externalEntries,
            List<String> reasons, List<String> unresolved) throws SQLException {
        Set<String> externallyCommittedBoundaries = new HashSet<>();
        for (var entry : externalEntries) {
            var cp = entry.checkpoint();
            if ("COMMITTED_BOUNDARY".equals(cp.boundaryPhase())) {
                externallyCommittedBoundaries.add(cp.boundaryId());
            }
        }
        residualCount(connection, reasons, unresolved,
                "placed_block_intents.intent_state",
                "SELECT intent_id FROM placed_block_intents WHERE intent_state IN "
                        + "('RESERVED','WORLD_OBSERVED','MIRROR_PENDING','UNKNOWN')");
        residualCount(connection, reasons, unresolved,
                "cell_reservations",
                "SELECT world_uuid || ':' || x || ':' || y || ':' || z FROM cell_reservations");
        residualCount(connection, reasons, unresolved,
                "asset_attempts.phase",
                "SELECT attempt_id FROM asset_attempts WHERE phase IN ('PREPARED','SUBMITTED','UNKNOWN')");
        residualCount(connection, reasons, unresolved,
                "player_asset_gen_reservations.reservation_state",
                "SELECT actor_uuid || ':' || reserved_gen FROM player_asset_gen_reservations "
                        + "WHERE reservation_state IN ('RESERVED','SUBMITTED','UNKNOWN')");
        residualCount(connection, reasons, unresolved,
                "drop_ledger.status",
                "SELECT placement_id || ':' || placement_gen FROM drop_ledger "
                        + "WHERE status IN ('PENDING','SUBMITTED','UNKNOWN')");
        residualCount(connection, reasons, unresolved,
                "break_script_audit.fire_status",
                "SELECT placement_id || ':' || placement_gen FROM break_script_audit WHERE fire_status IN "
                        + "('PENDING','BOUNDARY_RESERVED','EXECUTING','UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY')");
        residualCount(connection, reasons, unresolved,
                "active_redstone_pulses.pulse_state",
                "SELECT pulse_id FROM active_redstone_pulses WHERE pulse_state IN "
                        + "('PREPARED','POWERED','EXTENDING','RESTORING','UNKNOWN')");
        residualCount(connection, reasons, unresolved,
                "generation_requests.status",
                "SELECT request_id FROM generation_requests WHERE status = 'SUBMITTED'");
        residualCount(connection, reasons, unresolved,
                "block_orders.order_status",
                "SELECT order_id FROM block_orders WHERE order_status IN "
                        + "('CREATED','SINK_SUBMITTING','MATERIAL_DEBITING','HOLD_SUBMITTING','HOLD_ACTIVE',"
                        + "'CAPTURING','RELEASING','DELIVERING','COMMIT_UNKNOWN','RELEASE_UNKNOWN',"
                        + "'MATERIAL_DEBIT_UNKNOWN','DELIVERY_UNKNOWN')");
        residualCount(connection, reasons, unresolved,
                "world_texture_assets.asset_status",
                "SELECT sha256 FROM world_texture_assets WHERE asset_status IN "
                        + "('RESERVED_UNSENT','PUT_SUBMITTED','PUT_UNKNOWN')");
        residualCount(connection, reasons, unresolved,
                "world_asset_uses.phase",
                "SELECT order_id FROM world_asset_uses WHERE phase IN "
                        + "('RESERVED','PUT_SUBMITTED','PUT_UNKNOWN','PUT_CONFIRMED')");
        residualCount(connection, reasons, unresolved,
                "draft_assets.residual",
                "SELECT draft_id || ':' || sha256 FROM draft_assets WHERE put_phase IN ('SUBMITTED','UNKNOWN') "
                        + "OR delete_phase IN ('SUBMITTED','UNKNOWN') OR status IN ('RESERVED','UNKNOWN')");

        // operation_fences: ACTIVE always residual; COMMITTED_AWAITING_ANCHOR
        // only when the external WAL has no COMMITTED_BOUNDARY for its boundary.
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT fence_id, bound_boundary_id, fence_state FROM operation_fences "
                                + "WHERE fence_kind = 'OP_SHORT_TERM' AND fence_state IN "
                                + "('ACTIVE','COMMITTED_AWAITING_ANCHOR')")) {
            while (rs.next()) {
                String fenceId = rs.getString(1);
                String boundaryId = rs.getString(2);
                String fenceState = rs.getString(3);
                boolean residual = "ACTIVE".equals(fenceState)
                        || !externallyCommittedBoundaries.contains(boundaryId);
                if (residual) {
                    reasons.add("Step3:operation_fences.OP_SHORT_TERM:" + fenceState + ":" + fenceId);
                    unresolved.add("RESIDUAL_FENCE:" + fenceId + ":" + boundaryId);
                }
            }
        }
    }

    private static void residualCount(
            Connection connection, List<String> reasons, List<String> unresolved,
            String label, String sql) throws SQLException {
        int count = 0;
        List<String> samples = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                count++;
                if (samples.size() < 3) {
                    samples.add(String.valueOf(rs.getObject(1)));
                }
            }
        }
        if (count > 0) {
            reasons.add("Step3:" + label + ":count=" + count);
            for (String sample : samples) {
                unresolved.add("RESIDUAL:" + label + ":" + sample);
            }
        }
    }

    private static void closeQuietly(Connection connection) {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // classification already decided read-only facts
            }
        }
    }
}
