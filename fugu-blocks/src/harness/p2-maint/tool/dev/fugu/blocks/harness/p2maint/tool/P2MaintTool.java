package dev.fugu.blocks.harness.p2maint.tool;

import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.StartupClassifier;
import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.vm.JdbcBreakScriptAuditRepository;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.blocks.model.StartupClassificationReport;
import dev.fugu.blocks.vm.BlockScriptVm;
import dev.fugu.blocks.vm.BreakScriptAuditRecord;
import dev.fugu.blocks.vm.OnBreakScriptCoordinator;
import dev.fugu.blocks.vm.OnBreakScriptCoordinator.QuiescentApproval;
import dev.fugu.blocks.vm.OnBreakScriptCoordinator.QuiescentCase;
import dev.fugu.blocks.vm.OnBreakScriptCoordinator.QuiescentClosePlan;
import dev.fugu.blocks.vm.OnBreakScriptCoordinator.QuiescentCloseResult;
import dev.fugu.blocks.vm.OnBreakScriptCoordinator.ResidualClassification;
import dev.fugu.blocks.vm.VmPulsePort;
import dev.fugu.blocks.vm.VmWorldPort;
import dev.fugu.contracts.codec.Sha256;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lane V offline quiescent-maintenance tool for B-233b P2-MAINT (cases P2M-01..10).
 * All work happens on an isolated copy of the sealed B1 baseline inside the
 * given work dir; production classes are called verbatim and no process is
 * started. Output is {@code p2-maint-result.json} (UTF-8, no BOM, atomic move).
 */
public final class P2MaintTool {

    private P2MaintTool() {}

    // ------------------------------------------------------------ constants

    static final String EXPECTED_MANIFEST_SHA =
            "119b53bf6ef9eb5e46683dfeb31db9ccd0f736816b3c318a210e03a25b7edc00";
    static final String EXPECTED_PROOF_SHA =
            "46b086fae3b7ca4fa45eefcbde73bd1c6e383f775cf0403f66896d7390b8d0b2";
    static final String SEALED_SET = "sealed-8ef40dd34703eb74d42a2910f7834f03";
    static final String DEPLOY = "deploy-s3-paper-26.2-87";
    static final long CONTROL_EPOCH = 1L;
    static final String DEF1 = "def1";
    static final String TEXTURE_SHA = "a".repeat(64);
    static final String UUID1 = "123e4567-e89b-42d3-a456-426614174000";
    static final String WORLD1 = "223e4567-e89b-42d3-a456-426614174000";
    static final String SCHEMA = "b233b-p2-maint-result/v1";

    static final Map<String, List<String>> REQUIRED = requiredIds();

    private static Map<String, List<String>> requiredIds() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        String c4 = "BASELINE_B1_IDENTITY";
        // common four are emitted under these ids in every case
        m.put("P2M-01-B1A", List.of(c4, "EXTERNAL_WAL_SELF_CONSISTENT", "LOCAL_EXTERNAL_ROWS_MATCH",
                "STARTUP_CLASSIFIER_EXPECTED", "B1A_CLASSIFY_READONLY", "B1A_PLAN_SHAPE",
                "B1A_CLOSE_RESULT", "B1A_TWO_PHASE_RECORDED", "B1A_OLD_DROP_FENCE_PRESERVED",
                "B1A_STEP3_RESIDUAL_DROP_FENCE", "B1A_CLEAN_VARIANT_NORMAL_START"));
        m.put("P2M-02-B1B", List.of(c4, "EXTERNAL_WAL_SELF_CONSISTENT", "LOCAL_EXTERNAL_ROWS_MATCH",
                "STARTUP_CLASSIFIER_EXPECTED", "B1B_CLASSIFY_READONLY", "B1B_MISMATCH_REJECTED_ZERO_WRITE",
                "B1B_PLAN_INHERITS_ID", "B1B_CLOSE_RESULT", "B1B_TWO_PHASE_RECORDED",
                "B1B_OLD_DROP_FENCE_PRESERVED", "B1B_SCOPE_FALSE_KEEPS_FENCE_ACTIVE"));
        m.put("P2M-03-B1C-PRE-REINTERRUPT", List.of(c4, "EXTERNAL_WAL_SELF_CONSISTENT",
                "LOCAL_EXTERNAL_ROWS_MATCH", "STARTUP_CLASSIFIER_EXPECTED", "B1C_CLASSIFY_READONLY",
                "B1C_MISMATCH_REJECTED_ZERO_WRITE", "B1C_PLAN_INHERITS_OLD_ID", "B1C_CLOSE_RESULT_SAME_ID",
                "B1C_NO_NEW_ID_ANYWHERE", "B1C_TWO_PHASE_RECORDED"));
        m.put("P2M-04-B2", List.of(c4, "EXTERNAL_WAL_SELF_CONSISTENT", "LOCAL_EXTERNAL_ROWS_MATCH",
                "STARTUP_CLASSIFIER_EXPECTED", "B2_CLASSIFY_READONLY", "B2_MISMATCH_REJECTED_ZERO_WRITE",
                "B2_PLAN_INHERITS_OLD_ID", "B2_CLOSE_RESULT", "B2_TWO_PHASE_RECORDED",
                "B2_SCOPE_FALSE_KEEPS_FENCE_ACTIVE"));
        m.put("P2M-05-C-UNKNOWN-PARTIAL", List.of(c4, "EXTERNAL_WAL_SELF_CONSISTENT",
                "LOCAL_EXTERNAL_ROWS_MATCH", "STARTUP_CLASSIFIER_EXPECTED", "C_CLASSIFY_READONLY",
                "C_MISMATCH_REJECTED_ZERO_WRITE", "C_PLAN_INHERITS_OLD_ID", "C_CLOSE_RESULT_UNKNOWN_PARTIAL",
                "C_FENCE_STAYS_ACTIVE", "C_TWO_PHASE_RECORDED", "C_LOGICAL_DELETE_STILL_BLOCKED",
                "C_STEP3_RESIDUAL_UNRESOLVED"));
        m.put("P2M-06-SAME-BOUNDARY-CONTINUATION", List.of(c4, "EXTERNAL_WAL_SELF_CONSISTENT",
                "LOCAL_EXTERNAL_ROWS_MATCH", "STARTUP_CLASSIFIER_EXPECTED", "CONTINUATION_SAME_ID_ALLOWED",
                "CONTINUATION_NO_NEW_ID_CREATED", "CONTINUATION_TERMINAL_REEXEC_REJECTED_ZERO_WRITE",
                "CONTINUATION_NEW_ID_APPROVAL_REJECTED", "CONTINUATION_COMPLETED_B1A_REEXEC_REJECTED"));
        m.put("P2M-07-OWNERSHIP-SCOPE-REJECT", List.of(c4, "EXTERNAL_WAL_SELF_CONSISTENT",
                "LOCAL_EXTERNAL_ROWS_MATCH", "STARTUP_CLASSIFIER_EXPECTED", "REJECT_PLACEMENT_GEN_MISMATCH",
                "REJECT_B1A_NONNULL_PREV", "REJECT_B1B_NULL_WRONG_PREV", "REJECT_B1C_WRONG_PREV",
                "REJECT_B2_WRONG_PREV", "REJECT_C_WRONG_PREV", "REJECT_MULTIPLE_PRES_BLOCKED",
                "REJECT_FOREIGN_PRE_BLOCKED", "REJECT_BLOCKING_BRK_FENCE_BLOCKED",
                "REJECT_BLOCKING_RECONCILE_FENCE_BLOCKED", "REJECT_APPROVAL_INVALID_INPUT",
                "REJECT_ALL_ZERO_WRITE"));
        m.put("P2M-08-RESTORE-SEAL-CHAIN", List.of(c4, "EXTERNAL_WAL_SELF_CONSISTENT",
                "LOCAL_EXTERNAL_ROWS_MATCH", "STARTUP_CLASSIFIER_EXPECTED", "RESTORE_MULTI_SEAL_TWO_ROWS",
                "RESTORE_SURVIVING_INTERVALS_MATCH", "RESTORE_LOCAL_EXTERNAL_24COL",
                "RESTORE_MANIFEST_AND_SNAPSHOT_BINDINGS", "RESTORE_CLASSIFIER_NORMAL_START",
                "NEG_NON_MONOTONIC_SECOND_SEAL", "NEG_RESTORED_FROM_OUT_OF_RANGE",
                "NEG_PAST_SEAL_MANIFEST_SNAPSHOT_TAMPER", "NEG_WAL_HISTORY_ROLLBACK",
                "NEG_LIVE_22TABLE_DRIFT_STEP1B"));
        m.put("P2M-09-STALE-PREFLIGHT-REJECT", List.of(c4, "EXTERNAL_WAL_SELF_CONSISTENT",
                "LOCAL_EXTERNAL_ROWS_MATCH", "STARTUP_CLASSIFIER_EXPECTED", "STALE_PROOF_FIELDS_V0",
                "RESTORE_SEAL1_RECORDED", "STALE_PROOF_MISMATCH_RESTOREGEN1",
                "OFFLINE_CLASSIFIER_NORMAL_START", "OLD_PROOF_FILE_UNCHANGED_SHA"));
        m.put("P2M-10-PREFLIGHT-CONTROL", List.of(c4, "EXTERNAL_WAL_SELF_CONSISTENT",
                "LOCAL_EXTERNAL_ROWS_MATCH", "STARTUP_CLASSIFIER_EXPECTED", "CONTROL_PROOF_FIELDS_V0_MATCH",
                "OFFLINE_CLASSIFIER_NORMAL_START"));
        return Map.copyOf(m);
    }

    // ------------------------------------------------------------ noop ports

    static final class NoopWorld implements VmWorldPort {
        @Override public boolean isChunkLoaded(String w, int x, int z) { return false; }
        @Override public boolean isWithinWorldBorder(String w, double x, double z) { return false; }
        @Override public boolean isActorAliveOnline(String a) { return false; }
        @Override public boolean isDay(String w) { return false; }
        @Override public boolean isRedstonePowered(String w, int x, int y, int z) { return false; }
        @Override public boolean hasPlayerWithinRadius(String w, double x, double y, double z, int r) { return false; }
        @Override public TeleportSafetyEvidence probeTeleport(
                String actor, String actorWorld, TeleportDestination dest, double distance) {
            return new TeleportSafetyEvidence(actorWorld, dest.worldUuid(), dest.worldUuid(),
                    dest.x(), dest.y(), dest.z(), 0.0, false, false, false, false, false, false);
        }
        @Override public void sendMessage(String a, String m) {}
        @Override public void playSound(String w, double x, double y, double z, String s) {}
        @Override public void spawnParticle(String w, double x, double y, double z, String s) {}
        @Override public void applyEffect(String a, String e, int amp, int dur) {}
        @Override public void launchActor(String a, double speed) {}
        @Override public void teleportActor(String a, TeleportDestination d) {}
        @Override public void glowCell(String w, int x, int y, int z, int t) {}
        @Override public boolean requestBreakSelf(String w, int x, int y, int z, String a) { return false; }
    }

    static final class NoopPulse implements VmPulsePort {
        @Override public Optional<VmPulsePort.ActivePulse> findActivePulse(
                String w, int x, int y, int z, String pid, long gen) { return Optional.empty(); }
        @Override public VmPulsePort.PulseResult requestStart(VmPulsePort.PulseRequest r) {
            return VmPulsePort.PulseResult.rejected(VmPulsePort.PulseOutcome.REJECTED_CONFLICT, "noop-port");
        }
        @Override public VmPulsePort.PulseResult requestExtend(VmPulsePort.PulseRequest r) {
            return VmPulsePort.PulseResult.rejected(VmPulsePort.PulseOutcome.REJECTED_CONFLICT, "noop-port");
        }
        @Override public VmPulsePort.PulseResult requestRestore(VmPulsePort.PulseRequest r) {
            return VmPulsePort.PulseResult.rejected(VmPulsePort.PulseOutcome.REJECTED_CONFLICT, "noop-port");
        }
    }

    // ------------------------------------------------------------ check / ctx

    record Check(String id, boolean passed, Map<String, Object> observed, String detail) {}

    static final class Ctx {
        final String caseId;
        final String workDirArg;
        final String runId;
        final String runExecId;
        final Path workDir;
        final Path dbPath;
        final Path storeDir;
        final Path sourceManifest;
        final Path p1Proof;
        final Path outPath;
        final List<Check> checks = new ArrayList<>();
        final Set<String> emitted = new LinkedHashSet<>();
        ExternalWalStore store;
        BlocksDatabase db;
        OnBreakScriptCoordinator coordinator;
        JdbcBreakScriptAuditRepository repo;
        int copyCounter = 0;
        String proofShaAtStart;

        Ctx(String caseId, String workDirArg, String runId, String runExecId,
                Path workDir, Path sourceManifest, Path p1Proof, Path outPath) {
            this.caseId = caseId;
            this.workDirArg = workDirArg;
            this.runId = runId;
            this.runExecId = runExecId;
            this.workDir = workDir;
            this.dbPath = workDir.resolve(Path.of("blocks-db", "blocks.db"));
            this.storeDir = workDir.resolve("external-anchor");
            this.sourceManifest = sourceManifest;
            this.p1Proof = p1Proof;
            this.outPath = outPath;
        }

        void add(String id, boolean passed, Map<String, Object> observed, String detail) {
            if (!emitted.add(id)) {
                throw new IllegalStateException("duplicate check id: " + id);
            }
            checks.add(new Check(id, passed, observed, detail));
        }

        ExternalWalStore store() {
            if (store == null) {
                store = new ExternalWalStore(storeDir, d -> {});
            }
            return store;
        }

        BlocksDatabase ensureDb() throws SQLException {
            if (db == null) {
                db = BlocksDatabase.open(dbPath);
                repo = new JdbcBreakScriptAuditRepository(db);
                coordinator = new OnBreakScriptCoordinator(
                        db, repo, new BlockScriptVm(new NoopWorld(), new NoopPulse()));
            }
            return db;
        }

        Connection conn() throws SQLException {
            return ensureDb().connection();
        }

        OnBreakScriptCoordinator coord() throws SQLException {
            ensureDb();
            return coordinator;
        }

        void closeDb() throws SQLException {
            if (db != null) {
                BlocksDatabase toClose = db;
                db = null;
                coordinator = null;
                repo = null;
                try {
                    try (Statement st = toClose.connection().createStatement();
                            ResultSet rs = st.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
                        if (rs.next() && rs.getLong(1) != 0L) {
                            throw new SQLException("wal_checkpoint(TRUNCATE) busy=" + rs.getLong(1));
                        }
                    }
                } finally {
                    toClose.close();
                }
            }
            assertWalSidecarClean();
        }

        void assertWalSidecarClean() throws SQLException {
            Path wal = dbPath.resolveSibling(dbPath.getFileName() + "-wal");
            try {
                if (Files.isRegularFile(wal) && Files.size(wal) > 0L) {
                    throw new IllegalStateException("non-empty WAL sidecar remains: " + wal);
                }
            } catch (IOException ex) {
                throw new SQLException("cannot inspect WAL sidecar " + wal, ex);
            }
        }

        String liveDigest() throws SQLException {
            return CanonicalStateDigest.computeCanonicalStateDigest(conn());
        }

        // ---------------------------------------------------------- recorder

        List<ExternalWalStore.WalEntry> walEntries() throws IOException {
            return store().readWalEntriesStrict();
        }

        ExternalWalStore.WalEntry walTail() throws IOException {
            var e = walEntries();
            if (e.isEmpty()) {
                throw new IllegalStateException("WAL empty");
            }
            return e.get(e.size() - 1);
        }

        CanonicalStateDigest.AnchorCheckpoint seq1Cp() throws IOException {
            var e = walEntries();
            if (e.isEmpty()) {
                throw new IllegalStateException("WAL empty (no seq1)");
            }
            return e.get(0).checkpoint();
        }

        CanonicalStateDigest.AnchorCheckpoint buildCp(
                String boundaryId, long step, String phase, String outcome, String domain, String refId,
                String restoreSetId, String manifestSha, String supSet, Long supSeq, Long restoredFrom,
                String canonical) throws IOException {
            var entries = walEntries();
            long seq = entries.size() + 1L;
            String prev = entries.get(entries.size() - 1).checkpoint().eventChainDigest();
            var s1 = entries.get(0).checkpoint();
            var raw = new CanonicalStateDigest.AnchorCheckpoint(
                    seq, seq, boundaryId, step, phase, outcome, domain, refId,
                    s1.deploymentId(), s1.controlEpoch(), restoreSetId, manifestSha,
                    supSet, supSeq, restoredFrom, 1L, canonical, "0".repeat(64), prev,
                    s1.coreIndependentDigest(), s1.worldIndependentDigest(),
                    s1.playersIndependentDigest(), s1.gatewayIndependentDigest(),
                    System.currentTimeMillis());
            return ExternalWalStore.withEventChainDigest(raw);
        }

        void insertLocal(CanonicalStateDigest.AnchorCheckpoint cp) throws Exception {
            ensureDb().inImmediateTransactionVoid(c -> {
                String sql = "INSERT INTO integrity_checkpoints(anchor_seq, wal_line_seq, boundary_id,"
                        + " boundary_step_seq, boundary_phase, boundary_outcome, boundary_domain,"
                        + " boundary_ref_id, deployment_id, control_epoch, restore_set_id,"
                        + " restore_manifest_sha256, supersedes_restore_set_id, supersedes_anchor_seq,"
                        + " restored_from_local_seq, schema_version, canonical_state_digest,"
                        + " event_chain_digest, prev_chain_digest, core_independent_digest,"
                        + " world_independent_digest, players_independent_digest,"
                        + " gateway_independent_digest, created_epoch_ms)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    List<Object> v = cp.stored24();
                    for (int i = 0; i < v.size(); i++) {
                        ps.setObject(i + 1, v.get(i));
                    }
                    ps.executeUpdate();
                }
            });
        }

        /** Latest snapshot-issuing WAL entry (base == own seq: init or latest RESTORE_SEAL). */
        ExternalWalStore.WalEntry latestIssuingEntry(List<ExternalWalStore.WalEntry> entries) {
            ExternalWalStore.WalEntry latest = null;
            for (var e : entries) {
                if (e.inventoryBaseAnchorSeq() == e.checkpoint().anchorSeq()) {
                    latest = e;
                }
            }
            if (latest == null) {
                throw new IllegalStateException("no snapshot-issuing WAL entry");
            }
            return latest;
        }

        /** Publishes only the external WAL row (local insert is caller's responsibility). */
        CanonicalStateDigest.AnchorCheckpoint publishExternalOnly(
                CanonicalStateDigest.AnchorCheckpoint cp, long restoreGen) throws Exception {
            var base = latestIssuingEntry(walEntries());
            store().publish(new ExternalWalStore.PublishEnvelope(
                    cp, base.checkpoint().anchorSeq(), base.inventorySnapshotManifestSha256(),
                    restoreGen, "", null, null));
            return cp;
        }

        CanonicalStateDigest.AnchorCheckpoint publishNonIssuing(
                CanonicalStateDigest.AnchorCheckpoint cp, long restoreGen) throws Exception {
            publishExternalOnly(cp, restoreGen);
            insertLocal(cp);
            return cp;
        }

        /**
         * True B1a PRE: build with pre-close canonical digest and publish external-only.
         * Caller closes B1A first (coordinator sees no local PRE), then inserts this cp local.
         */
        CanonicalStateDigest.AnchorCheckpoint preparePreExternalOnly(String boundaryId) throws Exception {
            long gen = walTail().restoreGen();
            String restoreSet = walTail().checkpoint().restoreSetId();
            var cp = buildCp(boundaryId, 1L, "PRE_BOUNDARY", null, "BREAK_SCRIPT", boundaryId,
                    restoreSet, null, null, null, null, liveDigest());
            return publishExternalOnly(cp, gen);
        }

        CanonicalStateDigest.AnchorCheckpoint recordBreak(
                String boundaryId, long step, String phase, String outcome) throws Exception {
            long gen = walTail().restoreGen();
            String restoreSet = walTail().checkpoint().restoreSetId();
            var cp = buildCp(boundaryId, step, phase, outcome, "BREAK_SCRIPT", boundaryId,
                    restoreSet, null, null, null, null, liveDigest());
            return publishNonIssuing(cp, gen);
        }

        CanonicalStateDigest.AnchorCheckpoint recordLocalCommit(
                String boundaryId, String outcome, String domain) throws Exception {
            long gen = walTail().restoreGen();
            String restoreSet = walTail().checkpoint().restoreSetId();
            var cp = buildCp(boundaryId, 1L, "LOCAL_COMMIT", outcome, domain, boundaryId,
                    restoreSet, null, null, null, null, liveDigest());
            return publishNonIssuing(cp, gen);
        }

        record SealResult(CanonicalStateDigest.AnchorCheckpoint cp, String manifestJson) {}

        SealResult recordSeal(String newSet, String supersedesSet, long supersedesSeq,
                              long restoredFrom, long newGen) throws Exception {
            var entries = walEntries();
            long seq = entries.size() + 1L;
            String manifestJson = "{"
                    + "\"restoreSetId\":" + jsonStr(newSet)
                    + ",\"sealAnchorSeq\":" + seq
                    + ",\"supersedesRestoreSetId\":" + jsonStr(supersedesSet)
                    + ",\"supersedesAnchorSeq\":" + supersedesSeq
                    + ",\"restoredFromLocalSeq\":" + restoredFrom
                    + ",\"restoreGen\":" + newGen + "}";
            String manifestSha = Sha256.hexOfUtf8(manifestJson);
            var cp = buildCp("restore:" + newSet, 1L, "RESTORE_SEAL", "RESTORED_NEW_GENERATION",
                    "RESTORE", newSet, newSet, manifestSha, supersedesSet, supersedesSeq,
                    restoredFrom, liveDigest());
            var snapshot = new ExternalWalStore.InventorySnapshot(seq, newSet, newGen, List.of());
            store().publish(new ExternalWalStore.PublishEnvelope(
                    cp, seq, null, newGen, "", snapshot, manifestJson));
            ensureDb().inImmediateTransactionVoid(c -> {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM integrity_checkpoints WHERE anchor_seq > ? AND anchor_seq < ?")) {
                    ps.setLong(1, restoredFrom);
                    ps.setLong(2, seq);
                    ps.executeUpdate();
                }
            });
            insertLocal(cp);
            return new SealResult(cp, manifestJson);
        }

        // ---------------------------------------------------------- DB seeds

        void seedBase() throws Exception {
            ensureDb().inImmediateTransactionVoid(c -> {
                if (queryCount(c, "SELECT COUNT(*) FROM world_texture_assets WHERE sha256 = ?", TEXTURE_SHA) == 0) {
                    exec(c, "INSERT INTO world_texture_assets(sha256, bytes, asset_status,"
                            + " ever_put_submitted, observed_storage_gen, ref_count, created_epoch_sec)"
                            + " VALUES (?, 10, 'UPLOADED_REFERENCED', 1, 0, 1, 100)", TEXTURE_SHA);
                }
                if (queryCount(c, "SELECT COUNT(*) FROM block_defs WHERE block_def_id = ?", DEF1) == 0) {
                    exec(c, "INSERT INTO block_defs(block_def_id, creator_uuid, display_name,"
                            + " resolution_edge, texture_sha256, host_material_key, base_craft_material_key,"
                            + " physics_json, visibility, lifecycle_state, deleted_actor_kind,"
                            + " deleted_boundary_id, public_price_minor, has_script, revision, content_rev,"
                            + " created_epoch_sec, updated_epoch_sec)"
                            + " VALUES (?, ?, 'name', 16, ?, 'minecraft:stone', 'minecraft:stone', '{}',"
                            + " 'PRIVATE', 'ACTIVE', NULL, NULL, 0, 0, 0, 1, 100, 100)",
                            DEF1, UUID1, TEXTURE_SHA);
                }
            });
        }

        void seedPlacement(String pid, String dropStatus, String dropBoundaryId, String dropSnapshot,
                           String fireStatus, String scriptBoundaryId) throws Exception {
            String intentId = "i-" + pid;
            ensureDb().inImmediateTransactionVoid(c -> {
                exec(c, "INSERT INTO placed_block_intents(intent_id, boundary_id, world_uuid, chunk_x,"
                        + " chunk_z, actor_uuid, expected_asset_gen, lineage_fingerprint, live_state_ver,"
                        + " piston_exec_gen, piston_origin_json, op_kind, payload_json, evidence_json,"
                        + " intent_state, created_epoch_sec)"
                        + " VALUES (?, ?, ?, 0, 0, NULL, NULL, NULL, NULL, NULL, NULL, 'BREAK', '{}',"
                        + " '{\"seed\":1}', 'COMMITTED', 100)", intentId, "b-" + pid, WORLD1);
                exec(c, "INSERT INTO drop_ledger(intent_id, drop_boundary_id, placement_id,"
                        + " placement_gen, block_def_id, payload_json, status)"
                        + " VALUES (?, ?, ?, 1, ?, '{}', ?)", intentId, dropBoundaryId, pid, DEF1, dropStatus);
                exec(c, "INSERT INTO break_script_audit(intent_id, script_boundary_id, placement_id,"
                        + " placement_gen, block_def_id, prev_def_revision, prev_cell_state,"
                        + " old_world_uuid, old_x, old_y, old_z, actor_uuid, break_token_json,"
                        + " drop_status_snapshot, fire_status, reason_code, updated_epoch_ms)"
                        + " VALUES (?, ?, ?, 1, ?, 1, 'ACTIVE', ?, 10, 64, -5, ?, 'tok', ?, ?, 'seed', 100)",
                        intentId, scriptBoundaryId, pid, DEF1, WORLD1, UUID1, dropSnapshot, fireStatus);
            });
        }

        void acquireFence(String fenceId, String resource, String ownerKind, String ownerId,
                          String boundBoundaryId) throws Exception {
            ensureDb().inImmediateTransactionVoid(c ->
                    ShortFenceGate.acquireShortTerm(c, fenceId, resource, ownerKind, ownerId, null,
                            boundBoundaryId, 0L));
        }

        Optional<BreakScriptAuditRecord> audit(String pid) throws SQLException {
            return repo.find(conn(), pid, 1L);
        }

        Map<String, Object> auditObs(String pid) throws SQLException {
            var found = audit(pid);
            Map<String, Object> m = new LinkedHashMap<>();
            if (found.isEmpty()) {
                m.put("present", false);
                return m;
            }
            var r = found.get();
            m.put("present", true);
            m.put("placementId", r.placementId());
            m.put("fireStatus", r.fireStatus().name());
            m.put("scriptBoundaryId", r.scriptBoundaryId());
            m.put("reasonCode", r.reasonCode());
            m.put("dropStatusSnapshot", r.dropStatusSnapshot());
            return m;
        }

        Map<String, Object> fenceObs(String fenceId) throws SQLException {
            var found = ShortFenceGate.findFence(conn(), fenceId);
            Map<String, Object> m = new LinkedHashMap<>();
            if (found.isEmpty()) {
                m.put("present", false);
                m.put("fenceId", fenceId);
                return m;
            }
            var f = found.get();
            m.put("present", true);
            m.put("fenceId", f.fenceId());
            m.put("resourceKey", f.resourceKey());
            m.put("fenceState", f.fenceState());
            m.put("boundBoundaryId", f.boundBoundaryId());
            m.put("ownerKind", f.ownerKind());
            return m;
        }

        String fenceState(String fenceId) throws SQLException {
            return ShortFenceGate.findFence(conn(), fenceId).map(ShortFenceGate.Fence::fenceState).orElse(null);
        }

        /**
         * Full deterministic zero-write snapshot: every row and column of all
         * 24 SQLite tables (SELECT * ordered by PK, falling back to rowid),
         * plus the SHA-256 of the external WAL bytes when present. Any write
         * to any table/column or to the external WAL changes this string.
         */
        String logicalSnapshot() throws Exception {
            Connection c = conn();
            StringBuilder sb = new StringBuilder();
            List<String> tables = new ArrayList<>();
            try (Statement st = c.createStatement();
                    ResultSet rs = st.executeQuery("SELECT name FROM sqlite_master"
                            + " WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
            if (tables.size() != 24) {
                throw new IllegalStateException(
                        "logicalSnapshot expected 24 tables, found " + tables.size() + ": " + tables);
            }
            for (String table : tables) {
                Map<Integer, String> pkByPos = new TreeMap<>();
                try (Statement st = c.createStatement();
                        ResultSet rs = st.executeQuery("PRAGMA table_info(" + quoteIdent(table) + ")")) {
                    while (rs.next()) {
                        int pk = rs.getInt("pk");
                        if (pk > 0) {
                            pkByPos.put(pk, rs.getString("name"));
                        }
                    }
                }
                String orderBy;
                if (pkByPos.isEmpty()) {
                    orderBy = "rowid";
                } else {
                    StringBuilder ob = new StringBuilder();
                    for (String col : pkByPos.values()) {
                        if (ob.length() > 0) {
                            ob.append(", ");
                        }
                        ob.append(quoteIdent(col));
                    }
                    orderBy = ob.toString();
                }
                dumpQuery(sb, c, "TABLE:" + table,
                        "SELECT * FROM " + quoteIdent(table) + " ORDER BY " + orderBy);
            }
            Path walPath = storeDir.resolve("external-anchor.wal.jsonl").toAbsolutePath().normalize();
            Path workNorm = workDir.toAbsolutePath().normalize();
            if (!walPath.startsWith(workNorm)) {
                throw new IllegalStateException("external WAL path escapes workDir: " + walPath);
            }
            if (Files.isRegularFile(walPath)) {
                sb.append("EXTERNAL_WAL_SHA256:").append(sha256File(walPath)).append('\n');
            } else {
                sb.append("EXTERNAL_WAL_ABSENT\n");
            }
            return sb.toString();
        }

        String snapshotSha() throws Exception {
            return sha256Hex(logicalSnapshot());
        }

        record ClassifyOutcome(ResidualClassification classification, boolean zeroWrite,
                               String beforeSha, String afterSha) {}

        ClassifyOutcome classifyReadonly(String pid) throws Exception {
            String before = logicalSnapshot();
            var cl = coord().classifyResidual(conn(), pid, 1L);
            String after = logicalSnapshot();
            return new ClassifyOutcome(cl, before.equals(after), sha256Hex(before), sha256Hex(after));
        }

        QuiescentClosePlan plan(String pid, QuiescentApproval approval) throws Exception {
            var cl = coord().classifyResidual(conn(), pid, 1L);
            return coord().planQuiescentClose(cl, approval);
        }

        QuiescentCloseResult closeMaint(QuiescentApproval approval) {
            return coordUnchecked().closeResidualInQuiescentMaintenance(approval, System.currentTimeMillis());
        }

        OnBreakScriptCoordinator coordUnchecked() {
            try {
                return coord();
            } catch (SQLException ex) {
                throw new IllegalStateException(ex);
            }
        }

        Map<String, Object> planObs(QuiescentClosePlan p) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("caseKind", p.caseKind() == null ? null : p.caseKind().name());
            m.put("allowed", p.allowed());
            m.put("boundaryIdToUse", p.boundaryIdToUse());
            m.put("createsNewBoundaryId", p.createsNewBoundaryId());
            m.put("targetStatus", p.targetStatus() == null ? null : p.targetStatus().name());
            m.put("boundaryOutcome", p.boundaryOutcome());
            m.put("committedBoundaryStep", p.committedBoundaryStep());
            m.put("boundaryDomain", p.boundaryDomain() == null ? null : p.boundaryDomain().name());
            m.put("localCommitAllowed", p.localCommitAllowed());
            m.put("preservesOldDropFenceActive", p.preservesOldDropFenceActive());
            m.put("marksBreakFenceAwaitingAnchor", p.marksBreakFenceAwaitingAnchor());
            m.put("keepsBreakFenceActive", p.keepsBreakFenceActive());
            m.put("reasonCode", p.reasonCode());
            m.put("reasons", p.reasons());
            return m;
        }

        Map<String, Object> classObs(ResidualClassification cl) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("caseKind", cl.caseKind() == null ? null : cl.caseKind().name());
            m.put("fireStatus", cl.fireStatus() == null ? null : cl.fireStatus().name());
            m.put("placementId", cl.placementId());
            m.put("placementGen", cl.placementGen());
            m.put("scriptBoundaryId", cl.scriptBoundaryId());
            m.put("dropStatus", cl.dropStatus());
            m.put("preBoundaryIds", cl.preBoundaryIds());
            m.put("prevMaxStep", cl.prevMaxStep());
            m.put("oldDropFenceState", cl.oldDropFenceState());
            m.put("blockingBrkFenceIds", cl.blockingBrkFenceIds());
            return m;
        }

        Map<String, Object> closeObs(QuiescentCloseResult r) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("classification", classObs(r.classification()));
            m.put("plan", planObs(r.plan()));
            m.put("finalStatus", r.finalStatus() == null ? null : r.finalStatus().name());
            m.put("fenceStateAfter", r.fenceStateAfter());
            m.put("oldDropFenceStateAfter", r.oldDropFenceStateAfter());
            return m;
        }

        /** Blocked approval attempt: plan + close, with global zero-write proof. */
        Map<String, Object> attemptBlocked(QuiescentApproval approval) throws Exception {
            String before = logicalSnapshot();
            long walBefore = walEntries().size();
            ResidualClassification cl = coord().classifyResidual(
                    conn(), approval.placementId(), approval.placementGen());
            QuiescentClosePlan p = coord().planQuiescentClose(cl, approval);
            QuiescentCloseResult r = closeMaint(approval);
            String after = logicalSnapshot();
            long walAfter = walEntries().size();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("approvalPlacement", approval.placementId());
            m.put("approvalGen", approval.placementGen());
            m.put("approvedPrevBoundaryId", approval.approvedPrevBoundaryId());
            m.put("maintBatchId", approval.maintBatchId());
            m.put("releaseOldBreakFenceApproved", approval.releaseOldBreakFenceApproved());
            m.put("classification", classObs(cl));
            m.put("classificationCaseKind", cl.caseKind() == null ? null : cl.caseKind().name());
            m.put("planAllowed", p.allowed());
            m.put("planCaseKind", p.caseKind() == null ? null : p.caseKind().name());
            m.put("planReasons", p.reasons());
            m.put("closeFinalStatus", r.finalStatus() == null ? null : r.finalStatus().name());
            m.put("zeroWrite", before.equals(after) && walBefore == walAfter);
            m.put("snapshotShaBefore", sha256Hex(before));
            m.put("snapshotShaAfter", sha256Hex(after));
            m.put("walRowsBefore", walBefore);
            m.put("walRowsAfter", walAfter);
            return m;
        }

        Map<String, Object> twoPhaseObs(String boundaryId) throws Exception {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("boundaryId", boundaryId);
            List<Map<String, Object>> local = new ArrayList<>();
            List<Long> localSeqs = new ArrayList<>();
            try (PreparedStatement ps = conn().prepareStatement(
                    "SELECT anchor_seq, boundary_step_seq, boundary_phase, ifnull(boundary_outcome,''),"
                            + " canonical_state_digest"
                            + " FROM integrity_checkpoints WHERE boundary_id = ? ORDER BY anchor_seq")) {
                ps.setString(1, boundaryId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("seq", rs.getLong(1));
                        row.put("step", rs.getLong(2));
                        row.put("phase", rs.getString(3));
                        row.put("outcome", rs.getString(4));
                        row.put("canonicalStateDigest", rs.getString(5));
                        local.add(row);
                        localSeqs.add(rs.getLong(1));
                    }
                }
            }
            List<Map<String, Object>> wal = new ArrayList<>();
            boolean match24 = true;
            var bySeq = new TreeMap<Long, CanonicalStateDigest.AnchorCheckpoint>();
            for (var e : walEntries()) {
                bySeq.put(e.checkpoint().anchorSeq(), e.checkpoint());
                if (boundaryId.equals(e.checkpoint().boundaryId())) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("seq", e.checkpoint().anchorSeq());
                    row.put("step", e.checkpoint().boundaryStepSeq());
                    row.put("phase", e.checkpoint().boundaryPhase());
                    row.put("outcome", e.checkpoint().boundaryOutcome());
                    row.put("canonicalStateDigest", e.checkpoint().canonicalStateDigest());
                    wal.add(row);
                }
            }
            for (Long seq : localSeqs) {
                var w = bySeq.get(seq);
                if (w == null || !CanonicalStateDigest.AnchorCheckpoint.readStored(conn(), seq).storedEquals(w)) {
                    match24 = false;
                }
            }
            // First PRE / first COMMITTED local checkpoints (rows are anchor_seq-ordered).
            // A genuine pair is seq-ordered, and COMMITTED carries the post-close canonical
            // digest, which must differ from PRE's pre-close digest: a PRE fabricated after
            // the close would share the COMMITTED (post-close) digest and/or follow it in seq.
            CanonicalStateDigest.AnchorCheckpoint pre = null;
            CanonicalStateDigest.AnchorCheckpoint committed = null;
            for (Map<String, Object> r : local) {
                long seq = ((Number) r.get("seq")).longValue();
                if (pre == null && "PRE_BOUNDARY".equals(r.get("phase"))) {
                    pre = CanonicalStateDigest.AnchorCheckpoint.readStored(conn(), seq);
                } else if (committed == null && "COMMITTED_BOUNDARY".equals(r.get("phase"))) {
                    committed = CanonicalStateDigest.AnchorCheckpoint.readStored(conn(), seq);
                }
            }
            boolean preBeforeCommitted = pre != null && committed != null
                    && pre.anchorSeq() < committed.anchorSeq();
            boolean digestDiffers = pre != null && committed != null
                    && pre.canonicalStateDigest() != null && committed.canonicalStateDigest() != null
                    && !pre.canonicalStateDigest().equals(committed.canonicalStateDigest());
            m.put("localRows", local);
            m.put("walRows", wal);
            m.put("localWal24Match", match24);
            m.put("hasPre", local.stream().anyMatch(r -> "PRE_BOUNDARY".equals(r.get("phase"))));
            m.put("hasCommitted", local.stream().anyMatch(r -> "COMMITTED_BOUNDARY".equals(r.get("phase"))));
            m.put("preAnchorSeq", pre == null ? null : pre.anchorSeq());
            m.put("committedAnchorSeq", committed == null ? null : committed.anchorSeq());
            m.put("preCanonicalStateDigest", pre == null ? null : pre.canonicalStateDigest());
            m.put("committedCanonicalStateDigest",
                    committed == null ? null : committed.canonicalStateDigest());
            m.put("preBeforeCommitted", preBeforeCommitted);
            m.put("preCommittedCanonicalDigestDiffers", digestDiffers);
            return m;
        }

        boolean twoPhasePassed(Map<String, Object> obs) {
            Object preSeq = obs.get("preAnchorSeq");
            Object committedSeq = obs.get("committedAnchorSeq");
            Object preDigest = obs.get("preCanonicalStateDigest");
            Object committedDigest = obs.get("committedCanonicalStateDigest");
            boolean seqOrdered = preSeq instanceof Number p && committedSeq instanceof Number c
                    && p.longValue() < c.longValue();
            boolean digestDiffers = preDigest instanceof String ps && committedDigest instanceof String cs
                    && !ps.equals(cs);
            return Boolean.TRUE.equals(obs.get("hasPre"))
                    && Boolean.TRUE.equals(obs.get("hasCommitted"))
                    && Boolean.TRUE.equals(obs.get("localWal24Match"))
                    && Boolean.TRUE.equals(obs.get("preBeforeCommitted"))
                    && Boolean.TRUE.equals(obs.get("preCommittedCanonicalDigestDiffers"))
                    && seqOrdered
                    && digestDiffers;
        }

        // --------------------------------------------------- local checkpoint reads

        Map<Long, CanonicalStateDigest.AnchorCheckpoint> localCheckpointsWriter() throws SQLException {
            Map<Long, CanonicalStateDigest.AnchorCheckpoint> rows = new TreeMap<>();
            try (Statement st = conn().createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT anchor_seq, wal_line_seq, boundary_id, boundary_step_seq,"
                                    + " boundary_phase, boundary_outcome, boundary_domain,"
                                    + " boundary_ref_id, deployment_id, control_epoch, restore_set_id,"
                                    + " restore_manifest_sha256, supersedes_restore_set_id,"
                                    + " supersedes_anchor_seq, restored_from_local_seq, schema_version,"
                                    + " canonical_state_digest, event_chain_digest, prev_chain_digest,"
                                    + " core_independent_digest, world_independent_digest,"
                                    + " players_independent_digest, gateway_independent_digest,"
                                    + " created_epoch_ms FROM integrity_checkpoints ORDER BY anchor_seq")) {
                while (rs.next()) {
                    var cp = CanonicalStateDigest.AnchorCheckpoint.fromResultSet(rs);
                    rows.put(cp.anchorSeq(), cp);
                }
            }
            return rows;
        }

        Map<Long, CanonicalStateDigest.AnchorCheckpoint> localCheckpointsCopyRead() throws Exception {
            closeDb();
            assertWalSidecarClean();
            Path tmp = freshCopyPath("readonly");
            Files.createDirectories(tmp.getParent());
            Files.copy(dbPath, tmp, StandardCopyOption.REPLACE_EXISTING);
            Map<Long, CanonicalStateDigest.AnchorCheckpoint> rows = new TreeMap<>();
            try {
                var bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                        "ro-" + caseId + "-" + copyCounter, "gen-" + caseId + "-" + copyCounter,
                        tmp, dbPath);
                try (Connection c = SqliteReadOnlyOpener.openInspectionCopyVerified(bound);
                        Statement st = c.createStatement();
                        ResultSet rs = st.executeQuery(
                                "SELECT anchor_seq, wal_line_seq, boundary_id, boundary_step_seq,"
                                        + " boundary_phase, boundary_outcome, boundary_domain,"
                                        + " boundary_ref_id, deployment_id, control_epoch, restore_set_id,"
                                        + " restore_manifest_sha256, supersedes_restore_set_id,"
                                        + " supersedes_anchor_seq, restored_from_local_seq, schema_version,"
                                        + " canonical_state_digest, event_chain_digest, prev_chain_digest,"
                                        + " core_independent_digest, world_independent_digest,"
                                        + " players_independent_digest, gateway_independent_digest,"
                                        + " created_epoch_ms FROM integrity_checkpoints ORDER BY anchor_seq")) {
                    while (rs.next()) {
                        var cp = CanonicalStateDigest.AnchorCheckpoint.fromResultSet(rs);
                        rows.put(cp.anchorSeq(), cp);
                    }
                }
            } finally {
                deleteCopyAndAssertAbsent(tmp);
            }
            return rows;
        }

        Path freshCopyPath(String tag) {
            copyCounter++;
            Path dir = workDir.resolve("verifier-tmp");
            Path p = dir.resolve(tag + "-" + copyCounter + "-" + caseId + ".db");
            deleteQuietly(p);
            deleteQuietly(p.resolveSibling(p.getFileName() + "-wal"));
            deleteQuietly(p.resolveSibling(p.getFileName() + "-shm"));
            deleteQuietly(p.resolveSibling(p.getFileName() + "-journal"));
            return p;
        }

        // ---------------------------------------------------------- classifier

        StartupClassificationReport classifyNow() throws Exception {
            closeDb();
            assertWalSidecarClean();
            Path tmp = freshCopyPath("inspection");
            Files.createDirectories(tmp.getParent());
            Files.copy(dbPath, tmp, StandardCopyOption.REPLACE_EXISTING);
            try {
                var bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                        "insp-" + caseId + "-" + copyCounter, "gen-" + caseId + "-" + copyCounter,
                        tmp, dbPath);
                var store2 = new ExternalWalStore(storeDir, d -> {});
                var classifier = StartupClassifier.withExpectedIdentity(store2, DEPLOY, CONTROL_EPOCH);
                var access = StartupClassifier.BlocksDbAccess.inspectionCopy(dbPath, bound);
                return classifier.classify(access, StartupClassifier.Step4Inputs.allReadable());
            } finally {
                deleteCopyAndAssertAbsent(tmp);
            }
        }

        Map<String, Object> classifierObs(StartupClassificationReport r) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("primaryHaltCode", r.primaryHaltCode() == null ? null : r.primaryHaltCode().name());
            m.put("haltCode", r.primaryHaltCode() == null ? null : r.primaryHaltCode().haltCode());
            m.put("isNormalStart", r.isNormalStart());
            m.put("observedReasons", r.observedReasons());
            m.put("unobservableChecks", r.unobservableChecks());
            m.put("unresolvedReconciliation", r.unresolvedReconciliation());
            return m;
        }

        boolean noStep012Problems(StartupClassificationReport r) {
            for (String s : r.observedReasons()) {
                if (s.startsWith("Step0:") || s.startsWith("Step1a:") || s.startsWith("Step1b:")
                        || s.startsWith("Step2")) {
                    return false;
                }
            }
            return true;
        }

        // ---------------------------------------------------------- common checks

        void baselineCheck() throws Exception {
            Path workdirProof = workDir.resolve("p1-preflight-proof.json");
            String manifestSha = sha256File(sourceManifest);
            String proofArgSha = sha256File(p1Proof);
            String workdirProofSha = Files.isRegularFile(workdirProof) ? sha256File(workdirProof) : null;
            if (proofShaAtStart == null) {
                proofShaAtStart = workdirProofSha;
            }
            var s1 = seq1Cp();
            boolean localMatch;
            if (db != null) {
                localMatch = CanonicalStateDigest.AnchorCheckpoint.readStored(conn(), 1L).storedEquals(s1);
            } else {
                var local = localCheckpointsCopyRead();
                localMatch = local.get(1L) != null && local.get(1L).storedEquals(s1);
            }
            boolean ok = EXPECTED_MANIFEST_SHA.equals(manifestSha)
                    && EXPECTED_PROOF_SHA.equals(proofArgSha)
                    && EXPECTED_PROOF_SHA.equals(workdirProofSha)
                    && DEPLOY.equals(s1.deploymentId())
                    && s1.controlEpoch() == CONTROL_EPOCH
                    && SEALED_SET.equals(s1.restoreSetId())
                    && s1.schemaVersion() == 1L
                    && "INIT_EMPTY".equals(s1.boundaryPhase())
                    && localMatch;
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("sourceManifestSha256", manifestSha);
            o.put("expectedSourceManifestSha256", EXPECTED_MANIFEST_SHA);
            o.put("p1ProofSha256", proofArgSha);
            o.put("workdirProofSha256", workdirProofSha);
            o.put("expectedProofSha256", EXPECTED_PROOF_SHA);
            o.put("seq1DeploymentId", s1.deploymentId());
            o.put("seq1ControlEpoch", s1.controlEpoch());
            o.put("seq1RestoreSetId", s1.restoreSetId());
            o.put("seq1SchemaVersion", s1.schemaVersion());
            o.put("seq1BoundaryPhase", s1.boundaryPhase());
            o.put("seq1BoundaryId", s1.boundaryId());
            o.put("localSeq1MatchesWal", localMatch);
            add("BASELINE_B1_IDENTITY", ok, o, "B1 manifest/proof SHA + seq1 identity + local/WAL seq1 match");
        }

        void finalWalAndMatchChecks() throws Exception {
            var store2 = new ExternalWalStore(storeDir, d -> {});
            var verify = store2.verifyExternalSelfConsistency();
            Map<String, Object> wo = new LinkedHashMap<>();
            wo.put("ok", verify.ok());
            wo.put("problems", verify.problems());
            wo.put("maxSeq", verify.maxSeq());
            wo.put("entryCount", verify.entries().size());
            wo.put("sealCount", verify.restoreSeals().size());
            add("EXTERNAL_WAL_SELF_CONSISTENT", verify.ok(), wo,
                    "verifyExternalSelfConsistency on final WAL/mirror/snapshots");

            Map<Long, CanonicalStateDigest.AnchorCheckpoint> local =
                    db != null ? localCheckpointsWriter() : localCheckpointsCopyRead();
            var walMap = new TreeMap<Long, CanonicalStateDigest.AnchorCheckpoint>();
            List<Long> walSeqs = new ArrayList<>();
            for (var e : verify.entries()) {
                walMap.put(e.checkpoint().anchorSeq(), e.checkpoint());
                walSeqs.add(e.checkpoint().anchorSeq());
            }
            var intervals = store2.expectedSurvivingIntervals(verify.entries());
            List<String> intervalStrs = new ArrayList<>();
            Set<Long> surviving = new TreeSet<>();
            for (long[] iv : intervals) {
                intervalStrs.add("[" + iv[0] + ".." + iv[1] + "]");
                for (long s = iv[0]; s <= iv[1]; s++) {
                    surviving.add(s);
                }
            }
            List<String> mismatches = new ArrayList<>();
            for (var en : local.entrySet()) {
                var w = walMap.get(en.getKey());
                if (w == null || !en.getValue().storedEquals(w)) {
                    mismatches.add("stored24-mismatch:seq=" + en.getKey());
                }
                if (!surviving.contains(en.getKey())) {
                    mismatches.add("unexpectedLocal:seq=" + en.getKey());
                }
            }
            for (Long s : surviving) {
                if (!local.containsKey(s)) {
                    mismatches.add("missingLocal:seq=" + s);
                }
            }
            Map<String, Object> mo = new LinkedHashMap<>();
            mo.put("localSeqs", new ArrayList<>(local.keySet()));
            mo.put("walSeqs", walSeqs);
            mo.put("survivingIntervals", intervalStrs);
            mo.put("survivingSeqs", new ArrayList<>(surviving));
            mo.put("mismatches", mismatches);
            add("LOCAL_EXTERNAL_ROWS_MATCH", mismatches.isEmpty(), mo,
                    "local checkpoints vs WAL 24-col + surviving interval set");
        }

        void classifierExpectedCheck(String expectedPrimary, String expectedHalt) throws Exception {
            var report = classifyNow();
            Map<String, Object> o = classifierObs(report);
            o.put("expectedPrimaryHaltCode", expectedPrimary);
            o.put("expectedHaltCode", expectedHalt);
            boolean ok;
            if ("NORMAL_START".equals(expectedPrimary)) {
                ok = report.isNormalStart();
            } else {
                ok = report.primaryHaltCode() != null
                        && report.primaryHaltCode().name().equals(expectedPrimary)
                        && expectedHalt.equals(report.primaryHaltCode().haltCode())
                        && noStep012Problems(report);
            }
            add("STARTUP_CLASSIFIER_EXPECTED", ok, o, "final StartupClassifier vs case expectation");
        }

        /** Syncs live blocks.db bytes to inspection/blocks-inspection-copy.db (Paper rank5 binding). */
        Map<String, Object> syncInspectionCopy() throws Exception {
            closeDb();
            assertWalSidecarClean();
            Path insp = workDir.resolve(Path.of("inspection", "blocks-inspection-copy.db"));
            Files.createDirectories(insp.getParent());
            Path tmp = insp.resolveSibling(insp.getFileName() + ".tmp-sync");
            Files.copy(dbPath, tmp, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(tmp, insp, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, insp, StandardCopyOption.REPLACE_EXISTING);
            }
            deleteQuietly(insp.resolveSibling(insp.getFileName() + "-wal"));
            deleteQuietly(insp.resolveSibling(insp.getFileName() + "-shm"));
            deleteQuietly(insp.resolveSibling(insp.getFileName() + "-journal"));
            // Actually observe the sidecars after cleanup (never assume clean).
            Path inspWal = insp.resolveSibling(insp.getFileName() + "-wal");
            Path inspShm = insp.resolveSibling(insp.getFileName() + "-shm");
            Path liveWal = dbPath.resolveSibling(dbPath.getFileName() + "-wal");
            boolean inspWalOk = sidecarAbsentOrEmpty(inspWal);
            boolean inspShmOk = sidecarAbsentOrEmpty(inspShm);
            boolean liveWalOk = sidecarAbsentOrEmpty(liveWal);
            boolean allOk = inspWalOk && inspShmOk && liveWalOk;
            String liveSha = sha256File(dbPath);
            String inspSha = sha256File(insp);
            if (!liveSha.equals(inspSha)) {
                throw new IllegalStateException(
                        "inspection copy SHA mismatch after sync: live=" + liveSha + " copy=" + inspSha);
            }
            if (!allOk) {
                throw new IllegalStateException("sidecar not absent/empty after inspection sync:"
                        + " inspectionWalAbsentOrEmpty=" + inspWalOk + " size=" + sidecarSize(inspWal)
                        + " inspectionShmAbsentOrEmpty=" + inspShmOk + " size=" + sidecarSize(inspShm)
                        + " liveWalAbsentOrEmpty=" + liveWalOk + " size=" + sidecarSize(liveWal));
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("liveBlocksSha256", liveSha);
            m.put("inspectionCopySha256", inspSha);
            m.put("inspectionCopySynced", true);
            m.put("inspectionWalAbsentOrEmpty", inspWalOk);
            m.put("inspectionWalSize", sidecarSize(inspWal));
            m.put("inspectionShmAbsentOrEmpty", inspShmOk);
            m.put("inspectionShmSize", sidecarSize(inspShm));
            m.put("liveWalAbsentOrEmpty", liveWalOk);
            m.put("liveWalSize", sidecarSize(liveWal));
            m.put("walSidecarAbsentOrEmpty", allOk);
            m.put("inspectionCopyPath", "inspection/blocks-inspection-copy.db");
            return m;
        }
    }

    // ------------------------------------------------------------ main / args

    public static void main(String[] argv) {
        int code = run(argv);
        if (code != 0) {
            System.exit(code);
        }
    }

    static int run(String[] argv) {
        Map<String, String> args = new LinkedHashMap<>();
        boolean bad = false;
        String badWhy = "";
        for (int i = 0; i < argv.length; i++) {
            String a = argv[i];
            if (!a.startsWith("--") || i + 1 >= argv.length) {
                bad = true;
                badWhy = "bad token: " + a;
                break;
            }
            args.put(a.substring(2), argv[++i]);
        }
        String caseId = args.get("case");
        String workDirArg = args.get("work-dir");
        String runId = args.get("run-id");
        String runExecId = args.get("run-execution-id");
        String sourceManifest = args.get("source-manifest");
        String p1Proof = args.get("p1-proof");
        String out = args.get("out");
        if (!bad) {
            for (String req : List.of("case", "work-dir", "run-id", "run-execution-id",
                    "source-manifest", "p1-proof", "out")) {
                if (args.get(req) == null || args.get(req).isBlank()) {
                    bad = true;
                    badWhy = "missing --" + req;
                    break;
                }
            }
        }
        if (!bad && !REQUIRED.containsKey(caseId)) {
            bad = true;
            badWhy = "unknown case: " + caseId;
        }
        if (bad) {
            System.err.println("P2MaintTool bad args: " + badWhy);
            System.err.println("usage: --case <id> --work-dir <dir> --run-id <id>"
                    + " --run-execution-id <id> --source-manifest <json> --p1-proof <json> --out <json>");
            if (out != null && !out.isBlank()) {
                try {
                    writeResult(Path.of(out).toAbsolutePath().normalize(),
                            caseId == null ? "" : caseId, runId == null ? "" : runId,
                            runExecId == null ? "" : runExecId, workDirArg == null ? "" : workDirArg,
                            false, List.of(), "bad args: " + badWhy);
                } catch (Exception ignored) {
                    // exit code still reports the failure
                }
            }
            return 2;
        }

        Path workDir = Path.of(workDirArg).toAbsolutePath().normalize();
        Path outPath = Path.of(out).toAbsolutePath().normalize();
        Ctx ctx = new Ctx(caseId, workDirArg, runId, runExecId, workDir,
                Path.of(sourceManifest).toAbsolutePath().normalize(),
                Path.of(p1Proof).toAbsolutePath().normalize(), outPath);
        String error = null;
        try {
            Path wp = workDir.resolve("p1-preflight-proof.json");
            ctx.proofShaAtStart = Files.isRegularFile(wp) ? sha256File(wp) : null;
            dispatch(ctx);
        } catch (Throwable t) {
            error = sanitize(t);
            t.printStackTrace(System.err);
        } finally {
            try {
                ctx.closeDb();
            } catch (Throwable closeEx) {
                if (error == null) {
                    error = sanitize(closeEx);
                }
                closeEx.printStackTrace(System.err);
            }
            try {
                assertNoVerifierTmpLeftovers(workDir);
            } catch (Throwable sweepEx) {
                if (error == null) {
                    error = sanitize(sweepEx);
                }
                sweepEx.printStackTrace(System.err);
            }
        }
        if (error != null) {
            for (String id : REQUIRED.get(caseId)) {
                if (!ctx.emitted.contains(id)) {
                    Map<String, Object> o = new LinkedHashMap<>();
                    o.put("error", error);
                    ctx.add(id, false, o, "not completed due to exception");
                }
            }
        }
        boolean ok = error == null && ctx.checks.size() == REQUIRED.get(caseId).size()
                && ctx.checks.stream().allMatch(Check::passed);
        if (error == null && ctx.checks.stream().anyMatch(c -> !c.passed())) {
            error = "one or more checks failed";
        }
        try {
            writeResult(outPath, caseId, runId, runExecId, workDirArg, ok, ctx.checks,
                    ok ? null : (error == null ? "checks failed" : error));
        } catch (Exception ex) {
            System.err.println("P2MaintTool cannot write result: " + ex.getMessage());
            return 1;
        }
        return ok ? 0 : 1;
    }

    static void dispatch(Ctx ctx) throws Exception {
        switch (ctx.caseId) {
            case "P2M-01-B1A" -> case01(ctx);
            case "P2M-02-B1B" -> case02(ctx);
            case "P2M-03-B1C-PRE-REINTERRUPT" -> case03(ctx);
            case "P2M-04-B2" -> case04(ctx);
            case "P2M-05-C-UNKNOWN-PARTIAL" -> case05(ctx);
            case "P2M-06-SAME-BOUNDARY-CONTINUATION" -> case06(ctx);
            case "P2M-07-OWNERSHIP-SCOPE-REJECT" -> case07(ctx);
            case "P2M-08-RESTORE-SEAL-CHAIN" -> case08(ctx);
            case "P2M-09-STALE-PREFLIGHT-REJECT" -> case09(ctx);
            case "P2M-10-PREFLIGHT-CONTROL" -> case10(ctx);
            default -> throw new IllegalArgumentException("unknown case " + ctx.caseId);
        }
    }

    // ------------------------------------------------------------ cases

    static void case01(Ctx ctx) throws Exception {
        ctx.ensureDb();
        ctx.baselineCheck();
        ctx.seedBase();

        // clean p2 variant first (classifier NORMAL before p1 drop residual is seeded)
        // true two-phase B1a: PRE published external-only (pre-close digest), close B1A, PRE local, COMMITTED.
        ctx.seedPlacement("p2", "OBSERVED", "drp:p2:1:a1", "OBSERVED", "PENDING", null);
        var maint2 = OnBreakScriptCoordinator.maintenanceBoundaryId("p2", 1L, "m1");
        var pre2 = ctx.preparePreExternalOnly(maint2);
        var close2 = ctx.closeMaint(new QuiescentApproval("p2", 1L, "m1", null, true));
        ctx.insertLocal(pre2);
        ctx.recordBreak(maint2, close2.plan().committedBoundaryStep(), "COMMITTED_BOUNDARY",
                close2.plan().boundaryOutcome());
        var audit2 = ctx.auditObs("p2");
        var two2 = ctx.twoPhaseObs(maint2);
        var report2 = ctx.classifyNow();
        ctx.ensureDb();
        Map<String, Object> cleanObs = new LinkedHashMap<>();
        cleanObs.put("close", ctx.closeObs(close2));
        cleanObs.put("audit", audit2);
        cleanObs.put("twoPhase", two2);
        cleanObs.put("classifier", ctx.classifierObs(report2));
        boolean cleanOk = report2.isNormalStart()
                && maint2.equals(close2.plan().boundaryIdToUse())
                && "ABORTED_NO_REPLAY_PRE_EXEC".equals(audit2.get("fireStatus"))
                && String.valueOf(audit2.get("reasonCode")).contains("prev_script_boundary_id=NULL")
                && ctx.twoPhasePassed(two2);
        ctx.add("B1A_CLEAN_VARIANT_NORMAL_START", cleanOk, cleanObs,
                "p2 clean B1a closes and classifier reaches NORMAL_START");

        // p1 with old drop fence
        ctx.seedPlacement("p1", "PENDING", null, "PENDING", "PENDING", null);
        ctx.acquireFence("fence-drop-p1", "drop:p1:1", "DROP", "p1", "drp:p1:1:a1");
        var classify = ctx.classifyReadonly("p1");
        Map<String, Object> co = new LinkedHashMap<>();
        co.put("classification", ctx.classObs(classify.classification()));
        co.put("zeroWrite", classify.zeroWrite());
        co.put("snapshotShaBefore", classify.beforeSha());
        co.put("snapshotShaAfter", classify.afterSha());
        ctx.add("B1A_CLASSIFY_READONLY",
                classify.classification().caseKind() == QuiescentCase.B1A && classify.zeroWrite(), co,
                "classifyResidual B1A read-only, zero writes");

        var approval = new QuiescentApproval("p1", 1L, "m1", null, true);
        var plan = ctx.plan("p1", approval);
        Map<String, Object> po = ctx.planObs(plan);
        boolean planOk = plan.allowed() && plan.createsNewBoundaryId()
                && "brk-maint-close:p1:1:m1".equals(plan.boundaryIdToUse())
                && plan.committedBoundaryStep() == 2
                && plan.boundaryDomain() != null && "BREAK_SCRIPT".equals(plan.boundaryDomain().name())
                && !plan.localCommitAllowed()
                && "ABORTED_NO_REPLAY_PRE_EXEC".equals(plan.targetStatus().name())
                && "MAINT_ABORTED_NO_REPLAY_PRE_EXEC".equals(plan.boundaryOutcome())
                && plan.reasonCode().contains("prev_status=PENDING")
                && plan.reasonCode().contains("prev_script_boundary_id=NULL")
                && plan.reasonCode().contains("drop_status=PENDING")
                && plan.reasonCode().contains("maintBatch=m1")
                && plan.preservesOldDropFenceActive();
        ctx.add("B1A_PLAN_SHAPE", planOk, po, "B1a plan creates new brk-maint-close id, step2 committed");

        // true two-phase B1a: PRE external-only (pre-close digest), close B1A, PRE local, COMMITTED.
        var maint1 = plan.boundaryIdToUse();
        var pre1 = ctx.preparePreExternalOnly(maint1);
        var closed = ctx.closeMaint(approval);
        ctx.insertLocal(pre1);
        Map<String, Object> clo = ctx.closeObs(closed);
        var audit1 = ctx.auditObs("p1");
        clo.put("audit", audit1);
        clo.put("brkFence", ctx.fenceObs("fence:" + maint1));
        ctx.add("B1A_CLOSE_RESULT",
                "ABORTED_NO_REPLAY_PRE_EXEC".equals(closed.finalStatus().name())
                        && "COMMITTED_AWAITING_ANCHOR".equals(closed.fenceStateAfter())
                        && maint1.equals(closed.plan().boundaryIdToUse())
                        && maint1.equals(audit1.get("scriptBoundaryId"))
                        && String.valueOf(audit1.get("reasonCode")).contains("prev_script_boundary_id=NULL"),
                clo, "true B1a close -> ABORTED, reason prev_script_boundary_id=NULL, fence awaiting");
        ctx.recordBreak(maint1, closed.plan().committedBoundaryStep(), "COMMITTED_BOUNDARY",
                closed.plan().boundaryOutcome());

        var two = ctx.twoPhaseObs(maint1);
        ctx.add("B1A_TWO_PHASE_RECORDED", ctx.twoPhasePassed(two), two,
                "PRE step1 + COMMITTED step2 local+WAL 24-col match");

        Map<String, Object> dofs = ctx.fenceObs("fence-drop-p1");
        dofs.put("audit", ctx.auditObs("p1"));
        ctx.add("B1A_OLD_DROP_FENCE_PRESERVED",
                "ACTIVE".equals(dofs.get("fenceState")), dofs, "old drop:* fence stays ACTIVE");

        ctx.finalWalAndMatchChecks();
        var report = ctx.classifyNow();
        Map<String, Object> so = ctx.classifierObs(report);
        boolean step3Ok = "RESIDUAL_UNFINISHED".equals(so.get("primaryHaltCode"))
                && ctx.noStep012Problems(report)
                && report.unresolvedReconciliation().stream()
                        .anyMatch(s -> s.contains("RESIDUAL_FENCE:fence-drop-p1"));
        ctx.add("B1A_STEP3_RESIDUAL_DROP_FENCE", step3Ok, so,
                "Step3 residual via old drop fence only (no Step1a/1b/2 problems)");
        ctx.add("STARTUP_CLASSIFIER_EXPECTED",
                "RESIDUAL_UNFINISHED".equals(so.get("primaryHaltCode")) && ctx.noStep012Problems(report),
                so, "final classifier Step3 HALT-RESIDUAL-UNFINISHED");
    }

    static void case02(Ctx ctx) throws Exception {
        ctx.ensureDb();
        ctx.baselineCheck();
        ctx.seedBase();

        ctx.seedPlacement("p1", "UNKNOWN", "drp:p1:1:a1", "PENDING", "PENDING", null);
        ctx.acquireFence("fence:drp:p1:1:a1", "drop:p1:1", "DROP", "p1", "drp:p1:1:a1");
        ctx.acquireFence("fence:brk-close:p1:1:a1", "brk-reconcile:p1:1", "BREAK_SCRIPT", "p1",
                "brk-close:p1:1:a1");
        ctx.recordBreak("brk-close:p1:1:a1", 1L, "PRE_BOUNDARY", null);

        var classify = ctx.classifyReadonly("p1");
        Map<String, Object> co = new LinkedHashMap<>();
        co.put("classification", ctx.classObs(classify.classification()));
        co.put("zeroWrite", classify.zeroWrite());
        ctx.add("B1B_CLASSIFY_READONLY",
                classify.classification().caseKind() == QuiescentCase.B1B && classify.zeroWrite(), co,
                "classify -> B1B read-only");

        Map<String, Object> mismatchObs = new LinkedHashMap<>();
        List<Object> attempts = new ArrayList<>();
        attempts.add(ctx.attemptBlocked(new QuiescentApproval("p1", 1L, "m1", null, true)));
        attempts.add(ctx.attemptBlocked(new QuiescentApproval("p1", 1L, "m1", "brk-close:p1:1:WRONG", true)));
        mismatchObs.put("attempts", attempts);
        mismatchObs.put("audit", ctx.auditObs("p1"));
        mismatchObs.put("reconcileFence", ctx.fenceObs("fence:brk-close:p1:1:a1"));
        boolean mismatchOk = attempts.stream().allMatch(a -> {
            Map<?, ?> m = (Map<?, ?>) a;
            return Boolean.FALSE.equals(m.get("planAllowed")) && Boolean.TRUE.equals(m.get("zeroWrite"));
        }) && "ACTIVE".equals(ctx.fenceState("fence:brk-close:p1:1:a1"));
        ctx.add("B1B_MISMATCH_REJECTED_ZERO_WRITE", mismatchOk, mismatchObs,
                "null/wrong approvedPrev plan blocked, close zero writes, fences unchanged");

        var approval = new QuiescentApproval("p1", 1L, "m1", "brk-close:p1:1:a1", true);
        var plan = ctx.plan("p1", approval);
        Map<String, Object> po = ctx.planObs(plan);
        ctx.add("B1B_PLAN_INHERITS_ID",
                plan.allowed() && !plan.createsNewBoundaryId()
                        && "brk-close:p1:1:a1".equals(plan.boundaryIdToUse())
                        && plan.committedBoundaryStep() == 2
                        && plan.reasonCode().contains("prev_script_boundary_id=brk-close:p1:1:a1"),
                po, "exact approval inherits old brk-close id, committedStep=2");

        var closed = ctx.closeMaint(approval);
        Map<String, Object> clo = ctx.closeObs(closed);
        clo.put("audit", ctx.auditObs("p1"));
        clo.put("reconcileFence", ctx.fenceObs("fence:brk-close:p1:1:a1"));
        ctx.add("B1B_CLOSE_RESULT",
                "ABORTED_NO_REPLAY_PRE_EXEC".equals(closed.finalStatus().name())
                        && "COMMITTED_AWAITING_ANCHOR".equals(closed.fenceStateAfter())
                        && "brk-close:p1:1:a1".equals(
                                ((Map<?, ?>) clo.get("audit")).get("scriptBoundaryId")),
                clo, "close ABORTED, reconcile fence awaiting, audit carries old id");
        ctx.recordBreak("brk-close:p1:1:a1", closed.plan().committedBoundaryStep(),
                "COMMITTED_BOUNDARY", closed.plan().boundaryOutcome());

        var two = ctx.twoPhaseObs("brk-close:p1:1:a1");
        ctx.add("B1B_TWO_PHASE_RECORDED", ctx.twoPhasePassed(two), two,
                "prior PRE step1 + COMMITTED step2 local+WAL");

        Map<String, Object> dofs = ctx.fenceObs("fence:drp:p1:1:a1");
        ctx.add("B1B_OLD_DROP_FENCE_PRESERVED", "ACTIVE".equals(dofs.get("fenceState")), dofs,
                "old drop fence ACTIVE preserved");

        // p2 release=false
        ctx.seedPlacement("p2", "UNKNOWN", "drp:p2:1:a1", "PENDING", "PENDING", null);
        ctx.acquireFence("fence:drp:p2:1:a1", "drop:p2:1", "DROP", "p2", "drp:p2:1:a1");
        ctx.acquireFence("fence:brk-close:p2:1:a1", "brk-reconcile:p2:1", "BREAK_SCRIPT", "p2",
                "brk-close:p2:1:a1");
        ctx.recordBreak("brk-close:p2:1:a1", 1L, "PRE_BOUNDARY", null);
        var approval2 = new QuiescentApproval("p2", 1L, "m1", "brk-close:p2:1:a1", false);
        var plan2 = ctx.plan("p2", approval2);
        var closed2 = ctx.closeMaint(approval2);
        ctx.recordBreak("brk-close:p2:1:a1", closed2.plan().committedBoundaryStep(),
                "COMMITTED_BOUNDARY", closed2.plan().boundaryOutcome());
        Map<String, Object> so = new LinkedHashMap<>();
        so.put("plan", ctx.planObs(plan2));
        so.put("close", ctx.closeObs(closed2));
        so.put("audit", ctx.auditObs("p2"));
        so.put("reconcileFence", ctx.fenceObs("fence:brk-close:p2:1:a1"));
        ctx.add("B1B_SCOPE_FALSE_KEEPS_FENCE_ACTIVE",
                plan2.allowed() && !plan2.marksBreakFenceAwaitingAnchor()
                        && "ABORTED_NO_REPLAY_PRE_EXEC".equals(closed2.finalStatus().name())
                        && "ACTIVE".equals(ctx.fenceState("fence:brk-close:p2:1:a1")),
                so, "release=false: audit terminal but reconcile fence stays ACTIVE");

        ctx.finalWalAndMatchChecks();
        ctx.classifierExpectedCheck("RESIDUAL_UNFINISHED", "HALT-RESIDUAL-UNFINISHED");
    }

    static void case03(Ctx ctx) throws Exception {
        ctx.ensureDb();
        ctx.baselineCheck();
        ctx.seedBase();
        String oldId = "brk-maint-close:p1:1:m0";
        ctx.seedPlacement("p1", "OBSERVED", "drp:p1:1:a1", "OBSERVED", "PENDING", null);
        ctx.acquireFence("fence:" + oldId, "brk:p1:1", "BREAK_SCRIPT", "p1", oldId);
        ctx.recordBreak(oldId, 1L, "PRE_BOUNDARY", null);

        var classify = ctx.classifyReadonly("p1");
        Map<String, Object> co = new LinkedHashMap<>();
        co.put("classification", ctx.classObs(classify.classification()));
        co.put("zeroWrite", classify.zeroWrite());
        ctx.add("B1C_CLASSIFY_READONLY",
                classify.classification().caseKind() == QuiescentCase.B1C && classify.zeroWrite(), co,
                "classify -> B1C read-only");

        List<Object> attempts = new ArrayList<>();
        attempts.add(ctx.attemptBlocked(new QuiescentApproval("p1", 1L, "m1", null, true)));
        attempts.add(ctx.attemptBlocked(new QuiescentApproval("p1", 1L, "m1", "brk-maint-close:p1:1:WRONG", true)));
        attempts.add(ctx.attemptBlocked(new QuiescentApproval("pX", 1L, "m1", oldId, true)));
        attempts.add(ctx.attemptBlocked(new QuiescentApproval("p1", 2L, "m1", oldId, true)));
        Map<String, Object> mo = new LinkedHashMap<>();
        mo.put("attempts", attempts);
        mo.put("audit", ctx.auditObs("p1"));
        mo.put("brkFence", ctx.fenceObs("fence:" + oldId));
        boolean mismatchOk = attempts.stream().allMatch(a -> {
            Map<?, ?> m = (Map<?, ?>) a;
            return Boolean.FALSE.equals(m.get("planAllowed")) && Boolean.TRUE.equals(m.get("zeroWrite"));
        }) && "PENDING".equals(((Map<?, ?>) mo.get("audit")).get("fireStatus"));
        ctx.add("B1C_MISMATCH_REJECTED_ZERO_WRITE", mismatchOk, mo,
                "wrong approvals (null/WRONG/pX/gen2) blocked, zero writes");

        var approval = new QuiescentApproval("p1", 1L, "m1", oldId, true);
        var plan = ctx.plan("p1", approval);
        ctx.add("B1C_PLAN_INHERITS_OLD_ID",
                plan.allowed() && !plan.createsNewBoundaryId()
                        && oldId.equals(plan.boundaryIdToUse()) && plan.committedBoundaryStep() == 2,
                ctx.planObs(plan), "exact approval inherits old maint id");

        var closed = ctx.closeMaint(approval);
        Map<String, Object> clo = ctx.closeObs(closed);
        var audit = ctx.auditObs("p1");
        clo.put("audit", audit);
        clo.put("brkFence", ctx.fenceObs("fence:" + oldId));
        String reason = String.valueOf(audit.get("reasonCode"));
        ctx.add("B1C_CLOSE_RESULT_SAME_ID",
                "ABORTED_NO_REPLAY_PRE_EXEC".equals(closed.finalStatus().name())
                        && oldId.equals(audit.get("scriptBoundaryId"))
                        && reason.contains(oldId) && reason.contains("maintBatch=m1")
                        && "COMMITTED_AWAITING_ANCHOR".equals(ctx.fenceState("fence:" + oldId)),
                clo, "close keeps old id, reason stamps old id + maintBatch=m1, fence awaiting");
        ctx.recordBreak(oldId, closed.plan().committedBoundaryStep(), "COMMITTED_BOUNDARY",
                closed.plan().boundaryOutcome());

        String newId = "brk-maint-close:p1:1:m1";
        boolean absent = boundaryIdAbsentEverywhere(ctx, newId);
        Map<String, Object> noObs = new LinkedHashMap<>();
        noObs.put("checkedId", newId);
        noObs.put("absentEverywhere", absent);
        noObs.put("audit", ctx.auditObs("p1"));
        ctx.add("B1C_NO_NEW_ID_ANYWHERE", absent, noObs,
                "no checkpoint/fence/audit row carries brk-maint-close:p1:1:m1");

        var two = ctx.twoPhaseObs(oldId);
        ctx.add("B1C_TWO_PHASE_RECORDED", ctx.twoPhasePassed(two), two,
                "PRE m0 step1 + COMMITTED m0 step2 local+WAL");

        ctx.finalWalAndMatchChecks();
        ctx.classifierExpectedCheck("NORMAL_START", "NORMAL_START");
    }

    static boolean boundaryIdAbsentEverywhere(Ctx ctx, String boundaryId) throws Exception {
        Connection c = ctx.conn();
        long cpCount = queryCount(c,
                "SELECT COUNT(*) FROM integrity_checkpoints WHERE boundary_id = ?", boundaryId);
        long fenceCount = queryCount(c,
                "SELECT COUNT(*) FROM operation_fences WHERE bound_boundary_id = ?", boundaryId);
        long auditCount = queryCount(c,
                "SELECT COUNT(*) FROM break_script_audit WHERE script_boundary_id = ?", boundaryId);
        boolean walAbsent = ctx.walEntries().stream()
                .noneMatch(e -> boundaryId.equals(e.checkpoint().boundaryId()));
        return cpCount == 0 && fenceCount == 0 && auditCount == 0 && walAbsent;
    }

    static void case04(Ctx ctx) throws Exception {
        ctx.ensureDb();
        ctx.baselineCheck();
        ctx.seedBase();

        String id1 = "brk-vm:p1:1:a1";
        ctx.seedPlacement("p1", "OBSERVED", "drp:p1:1:a1", "OBSERVED", "BOUNDARY_RESERVED", id1);
        ctx.acquireFence("fence:" + id1, "brk:p1:1", "BREAK_SCRIPT", "p1", id1);
        ctx.recordBreak(id1, 1L, "PRE_BOUNDARY", null);

        var classify = ctx.classifyReadonly("p1");
        Map<String, Object> co = new LinkedHashMap<>();
        co.put("classification", ctx.classObs(classify.classification()));
        co.put("zeroWrite", classify.zeroWrite());
        ctx.add("B2_CLASSIFY_READONLY",
                classify.classification().caseKind() == QuiescentCase.B2 && classify.zeroWrite(), co,
                "classify -> B2 read-only");

        List<Object> attempts = new ArrayList<>();
        attempts.add(ctx.attemptBlocked(new QuiescentApproval("p1", 1L, "m1", null, true)));
        attempts.add(ctx.attemptBlocked(new QuiescentApproval("p1", 1L, "m1", "brk-vm:p1:1:WRONG", true)));
        Map<String, Object> mo = new LinkedHashMap<>();
        mo.put("attempts", attempts);
        boolean mismatchOk = attempts.stream().allMatch(a -> {
            Map<?, ?> m = (Map<?, ?>) a;
            return Boolean.FALSE.equals(m.get("planAllowed")) && Boolean.TRUE.equals(m.get("zeroWrite"));
        });
        ctx.add("B2_MISMATCH_REJECTED_ZERO_WRITE", mismatchOk, mo,
                "null/wrong approval rejected, zero writes");

        var approval = new QuiescentApproval("p1", 1L, "m1", id1, true);
        var plan = ctx.plan("p1", approval);
        ctx.add("B2_PLAN_INHERITS_OLD_ID",
                plan.allowed() && !plan.createsNewBoundaryId() && id1.equals(plan.boundaryIdToUse())
                        && plan.committedBoundaryStep() == 2,
                ctx.planObs(plan), "exact approval inherits brk-vm id, committedStep=2");

        var closed = ctx.closeMaint(approval);
        ctx.recordBreak(id1, closed.plan().committedBoundaryStep(), "COMMITTED_BOUNDARY",
                closed.plan().boundaryOutcome());
        var reportMid = ctx.classifyNow();
        ctx.ensureDb();
        Map<String, Object> clo = ctx.closeObs(closed);
        clo.put("audit", ctx.auditObs("p1"));
        clo.put("brkFence", ctx.fenceObs("fence:" + id1));
        clo.put("midClassifierAfterP1", ctx.classifierObs(reportMid));
        ctx.add("B2_CLOSE_RESULT",
                "ABORTED_NO_REPLAY_PRE_EXEC".equals(closed.finalStatus().name())
                        && "COMMITTED_AWAITING_ANCHOR".equals(ctx.fenceState("fence:" + id1))
                        && reportMid.isNormalStart(),
                clo, "close ABORTED, fence awaiting, classifier NORMAL after p1 alone");

        var two = ctx.twoPhaseObs(id1);
        ctx.add("B2_TWO_PHASE_RECORDED", ctx.twoPhasePassed(two), two,
                "PRE brk-vm step1 + COMMITTED step2 local+WAL");

        String id2 = "brk-vm:p2:1:a1";
        ctx.seedPlacement("p2", "OBSERVED", "drp:p2:1:a1", "OBSERVED", "BOUNDARY_RESERVED", id2);
        ctx.acquireFence("fence:" + id2, "brk:p2:1", "BREAK_SCRIPT", "p2", id2);
        ctx.recordBreak(id2, 1L, "PRE_BOUNDARY", null);
        var approval2 = new QuiescentApproval("p2", 1L, "m1", id2, false);
        var plan2 = ctx.plan("p2", approval2);
        var closed2 = ctx.closeMaint(approval2);
        ctx.recordBreak(id2, closed2.plan().committedBoundaryStep(), "COMMITTED_BOUNDARY",
                closed2.plan().boundaryOutcome());
        Map<String, Object> so = new LinkedHashMap<>();
        so.put("plan", ctx.planObs(plan2));
        so.put("close", ctx.closeObs(closed2));
        so.put("audit", ctx.auditObs("p2"));
        so.put("brkFence", ctx.fenceObs("fence:" + id2));
        ctx.add("B2_SCOPE_FALSE_KEEPS_FENCE_ACTIVE",
                plan2.allowed() && !plan2.marksBreakFenceAwaitingAnchor()
                        && "ABORTED_NO_REPLAY_PRE_EXEC".equals(closed2.finalStatus().name())
                        && "ACTIVE".equals(ctx.fenceState("fence:" + id2)),
                so, "release=false: audit terminal, brk fence ACTIVE kept");

        ctx.finalWalAndMatchChecks();
        ctx.classifierExpectedCheck("RESIDUAL_UNFINISHED", "HALT-RESIDUAL-UNFINISHED");
    }

    static void case05(Ctx ctx) throws Exception {
        ctx.ensureDb();
        ctx.baselineCheck();
        ctx.seedBase();
        String id1 = "brk-vm:p1:1:a1";
        ctx.seedPlacement("p1", "OBSERVED", "drp:p1:1:a1", "OBSERVED", "EXECUTING", id1);
        ctx.acquireFence("fence:" + id1, "brk:p1:1", "BREAK_SCRIPT", "p1", id1);
        ctx.recordBreak(id1, 1L, "PRE_BOUNDARY", null);

        var classify = ctx.classifyReadonly("p1");
        Map<String, Object> co = new LinkedHashMap<>();
        co.put("classification", ctx.classObs(classify.classification()));
        co.put("zeroWrite", classify.zeroWrite());
        ctx.add("C_CLASSIFY_READONLY",
                classify.classification().caseKind() == QuiescentCase.C && classify.zeroWrite(), co,
                "classify -> C read-only");

        List<Object> attempts = new ArrayList<>();
        attempts.add(ctx.attemptBlocked(new QuiescentApproval("p1", 1L, "m1", null, true)));
        attempts.add(ctx.attemptBlocked(new QuiescentApproval("p1", 1L, "m1", "brk-vm:p1:1:WRONG", true)));
        Map<String, Object> mo = new LinkedHashMap<>();
        mo.put("attempts", attempts);
        boolean mismatchOk = attempts.stream().allMatch(a -> {
            Map<?, ?> m = (Map<?, ?>) a;
            return Boolean.FALSE.equals(m.get("planAllowed")) && Boolean.TRUE.equals(m.get("zeroWrite"));
        });
        ctx.add("C_MISMATCH_REJECTED_ZERO_WRITE", mismatchOk, mo,
                "mismatched approvals rejected, zero writes");

        var approval = new QuiescentApproval("p1", 1L, "m1", id1, true);
        var plan = ctx.plan("p1", approval);
        ctx.add("C_PLAN_INHERITS_OLD_ID",
                plan.allowed() && !plan.createsNewBoundaryId() && id1.equals(plan.boundaryIdToUse())
                        && "UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY".equals(plan.targetStatus().name())
                        && "MAINT_UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY".equals(plan.boundaryOutcome())
                        && plan.keepsBreakFenceActive() && !plan.marksBreakFenceAwaitingAnchor(),
                ctx.planObs(plan), "C plan inherits id, UNKNOWN_PARTIAL target, fence kept active");

        var closed = ctx.closeMaint(approval);
        Map<String, Object> clo = ctx.closeObs(closed);
        var audit = ctx.auditObs("p1");
        clo.put("audit", audit);
        ctx.add("C_CLOSE_RESULT_UNKNOWN_PARTIAL",
                "UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY".equals(closed.finalStatus().name())
                        && "UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY".equals(audit.get("fireStatus")),
                clo, "close leaves audit UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY");

        boolean keepsActive;
        try {
            String fenceId = "fence:" + id1;
            ShortFenceGate.assertUnknownKeepsActive(ctx.conn(), fenceId);
            keepsActive = true;
        } catch (Exception ex) {
            keepsActive = false;
        }
        Map<String, Object> fo = ctx.fenceObs("fence:" + id1);
        fo.put("assertUnknownKeepsActivePassed", keepsActive);
        ctx.add("C_FENCE_STAYS_ACTIVE",
                keepsActive && "ACTIVE".equals(fo.get("fenceState")), fo,
                "brk fence stays ACTIVE (assertUnknownKeepsActive)");

        ctx.recordBreak(id1, closed.plan().committedBoundaryStep(), "COMMITTED_BOUNDARY",
                closed.plan().boundaryOutcome());
        var two = ctx.twoPhaseObs(id1);
        ctx.add("C_TWO_PHASE_RECORDED", ctx.twoPhasePassed(two), two,
                "PRE step1 + COMMITTED (prevMax+1) UNKNOWN_PARTIAL outcome local+WAL");

        long unresolved = ctx.repo.countUnresolvedForDef(ctx.conn(), DEF1);
        var delCheck = ShortFenceGate.checkLogicalDeleteSixConditions(
                ctx.conn(), DEF1, "del-op-p2m05", "del:p1:1:a1", null);
        Map<String, Object> lo = new LinkedHashMap<>();
        lo.put("countUnresolvedForDef", unresolved);
        lo.put("logicalDeleteAllowed", delCheck.allowed());
        lo.put("condition5NoUnresolvedBreakScripts", delCheck.condition5NoUnresolvedBreakScripts());
        lo.put("unresolvedBreakCount", delCheck.unresolvedBreakCount());
        lo.put("relatedPlacementFenceCount", delCheck.relatedPlacementFenceCount());
        lo.put("brkFenceState", ctx.fenceState("fence:" + id1));
        ctx.add("C_LOGICAL_DELETE_STILL_BLOCKED",
                unresolved >= 1 && !delCheck.allowed()
                        && !delCheck.condition5NoUnresolvedBreakScripts()
                        && "ACTIVE".equals(ctx.fenceState("fence:" + id1)),
                lo, "unresolved audit + ACTIVE fence keep logical deletion blocked");

        ctx.finalWalAndMatchChecks();
        var report = ctx.classifyNow();
        Map<String, Object> ro = ctx.classifierObs(report);
        boolean mentionsFire = report.observedReasons().stream()
                .anyMatch(s -> s.contains("break_script_audit.fire_status"));
        boolean mentionsFence = report.unresolvedReconciliation().stream()
                .anyMatch(s -> s.startsWith("RESIDUAL_FENCE:"));
        ctx.add("C_STEP3_RESIDUAL_UNRESOLVED",
                "RESIDUAL_UNFINISHED".equals(ro.get("primaryHaltCode")) && mentionsFire && mentionsFence
                        && ctx.noStep012Problems(report),
                ro, "Step3 lists break_script_audit.fire_status + ACTIVE fence as unresolved");
        ctx.add("STARTUP_CLASSIFIER_EXPECTED",
                "RESIDUAL_UNFINISHED".equals(ro.get("primaryHaltCode")) && ctx.noStep012Problems(report),
                ro, "final classifier Step3 HALT-RESIDUAL-UNFINISHED");
    }

    static void case06(Ctx ctx) throws Exception {
        ctx.ensureDb();
        ctx.baselineCheck();
        ctx.seedBase();

        // (B) p2 B1c m0, approval naming new m1 id -> blocked, zero writes
        String m0p2 = "brk-maint-close:p2:1:m0";
        ctx.seedPlacement("p2", "OBSERVED", "drp:p2:1:a1", "OBSERVED", "PENDING", null);
        ctx.acquireFence("fence:" + m0p2, "brk:p2:1", "BREAK_SCRIPT", "p2", m0p2);
        ctx.recordBreak(m0p2, 1L, "PRE_BOUNDARY", null);
        var attemptB = ctx.attemptBlocked(new QuiescentApproval("p2", 1L, "m1", "brk-maint-close:p2:1:m1", true));
        boolean bAbsent = boundaryIdAbsentEverywhere(ctx, "brk-maint-close:p2:1:m1");
        Map<String, Object> bo = new LinkedHashMap<>();
        bo.put("attempt", attemptB);
        bo.put("newIdAbsentEverywhere", bAbsent);
        bo.put("audit", ctx.auditObs("p2"));
        ctx.add("CONTINUATION_NEW_ID_APPROVAL_REJECTED",
                Boolean.FALSE.equals(attemptB.get("planAllowed"))
                        && Boolean.TRUE.equals(attemptB.get("zeroWrite")) && bAbsent,
                bo, "approval naming new m1 id for p2 blocked, zero writes, no m1 id created");

        // (A) p1 B1c m0 continuation with maintBatch m1, inheriting old id
        String m0p1 = "brk-maint-close:p1:1:m0";
        ctx.seedPlacement("p1", "OBSERVED", "drp:p1:1:a1", "OBSERVED", "PENDING", null);
        ctx.acquireFence("fence:" + m0p1, "brk:p1:1", "BREAK_SCRIPT", "p1", m0p1);
        ctx.recordBreak(m0p1, 1L, "PRE_BOUNDARY", null);
        var approvalA = new QuiescentApproval("p1", 1L, "m1", m0p1, true);
        var planA = ctx.plan("p1", approvalA);
        var closedA = ctx.closeMaint(approvalA);
        ctx.recordBreak(m0p1, closedA.plan().committedBoundaryStep(), "COMMITTED_BOUNDARY",
                closedA.plan().boundaryOutcome());
        Map<String, Object> ao = new LinkedHashMap<>();
        ao.put("plan", ctx.planObs(planA));
        ao.put("close", ctx.closeObs(closedA));
        ao.put("audit", ctx.auditObs("p1"));
        ctx.add("CONTINUATION_SAME_ID_ALLOWED",
                planA.allowed() && !planA.createsNewBoundaryId() && m0p1.equals(planA.boundaryIdToUse())
                        && "ABORTED_NO_REPLAY_PRE_EXEC".equals(closedA.finalStatus().name())
                        && m0p1.equals(ctx.auditObs("p1").get("scriptBoundaryId")),
                ao, "p1 B1c continues on old m0 id under maintBatch m1 approval");

        boolean p1NewAbsent = boundaryIdAbsentEverywhere(ctx, "brk-maint-close:p1:1:m1");
        Map<String, Object> noObs = new LinkedHashMap<>();
        noObs.put("checkedId", "brk-maint-close:p1:1:m1");
        noObs.put("absentEverywhere", p1NewAbsent);
        ctx.add("CONTINUATION_NO_NEW_ID_CREATED", p1NewAbsent, noObs,
                "no brk-maint-close:p1:1:m1 checkpoint/fence/audit/WAL row");

        // terminal re-exec on p1
        var reexecA = ctx.attemptBlocked(approvalA);
        ctx.add("CONTINUATION_TERMINAL_REEXEC_REJECTED_ZERO_WRITE",
                Boolean.FALSE.equals(reexecA.get("planAllowed"))
                        && Boolean.TRUE.equals(reexecA.get("zeroWrite"))
                        && "NOT_RESIDUAL".equals(((Map<?, ?>) reexecA.get("classification")).get("caseKind")),
                reexecA, "second close on terminal p1 -> NOT_RESIDUAL blocked, zero writes");

        // (C) p3 B1a true two-phase: PRE external-only, close B1A, PRE local, COMMITTED; then re-close rejected
        ctx.seedPlacement("p3", "OBSERVED", "drp:p3:1:a1", "OBSERVED", "PENDING", null);
        String maint3 = OnBreakScriptCoordinator.maintenanceBoundaryId("p3", 1L, "m1");
        var pre3 = ctx.preparePreExternalOnly(maint3);
        var closed3 = ctx.closeMaint(new QuiescentApproval("p3", 1L, "m1", null, true));
        ctx.insertLocal(pre3);
        ctx.recordBreak(maint3, closed3.plan().committedBoundaryStep(), "COMMITTED_BOUNDARY",
                closed3.plan().boundaryOutcome());
        var reexec3 = ctx.attemptBlocked(new QuiescentApproval("p3", 1L, "m1", maint3, true));
        Map<String, Object> co3 = new LinkedHashMap<>();
        co3.put("initialClose", ctx.closeObs(closed3));
        co3.put("reexecAttempt", reexec3);
        co3.put("audit", ctx.auditObs("p3"));
        ctx.add("CONTINUATION_COMPLETED_B1A_REEXEC_REJECTED",
                maint3.equals(closed3.plan().boundaryIdToUse())
                        && "ABORTED_NO_REPLAY_PRE_EXEC".equals(closed3.finalStatus().name())
                        && String.valueOf(ctx.auditObs("p3").get("reasonCode"))
                                .contains("prev_script_boundary_id=NULL")
                        && Boolean.FALSE.equals(reexec3.get("planAllowed"))
                        && Boolean.TRUE.equals(reexec3.get("zeroWrite"))
                        && "NOT_RESIDUAL".equals(((Map<?, ?>) reexec3.get("classification")).get("caseKind")),
                co3, "completed B1a p3 (true B1a, NULL prev) re-close rejected, zero writes");

        ctx.finalWalAndMatchChecks();
        ctx.classifierExpectedCheck("RESIDUAL_UNFINISHED", "HALT-RESIDUAL-UNFINISHED");
    }

    static void case07(Ctx ctx) throws Exception {
        ctx.ensureDb();
        ctx.baselineCheck();
        ctx.seedBase();

        ctx.seedPlacement("p1", "OBSERVED", "drp:p1:1:a1", "OBSERVED", "PENDING", null);
        ctx.seedPlacement("p2", "UNKNOWN", "drp:p2:1:a1", "PENDING", "PENDING", null);
        ctx.seedPlacement("p3", "OBSERVED", "drp:p3:1:a1", "OBSERVED", "PENDING", null);
        ctx.seedPlacement("p4", "OBSERVED", "drp:p4:1:a1", "OBSERVED", "BOUNDARY_RESERVED", "brk-vm:p4:1:a1");
        ctx.seedPlacement("p5", "OBSERVED", "drp:p5:1:a1", "OBSERVED", "EXECUTING", "brk-vm:p5:1:a1");
        ctx.seedPlacement("p6", "OBSERVED", "drp:p6:1:a1", "OBSERVED", "PENDING", null);
        ctx.seedPlacement("p7", "OBSERVED", "drp:p7:1:a1", "OBSERVED", "PENDING", null);
        ctx.seedPlacement("p8", "OBSERVED", "drp:p8:1:a1", "OBSERVED", "PENDING", null);
        ctx.seedPlacement("p9", "OBSERVED", "drp:p9:1:a1", "OBSERVED", "PENDING", null);

        ctx.acquireFence("fence:drp:p2:1:a1", "drop:p2:1", "DROP", "p2", "drp:p2:1:a1");
        ctx.acquireFence("fence:brk-close:p2:1:a1", "brk-reconcile:p2:1", "BREAK_SCRIPT", "p2",
                "brk-close:p2:1:a1");
        ctx.acquireFence("fence:brk-maint-close:p3:1:m0", "brk:p3:1", "BREAK_SCRIPT", "p3",
                "brk-maint-close:p3:1:m0");
        ctx.acquireFence("fence:brk-vm:p4:1:a1", "brk:p4:1", "BREAK_SCRIPT", "p4", "brk-vm:p4:1:a1");
        ctx.acquireFence("fence:brk-vm:p5:1:a1", "brk:p5:1", "BREAK_SCRIPT", "p5", "brk-vm:p5:1:a1");
        ctx.acquireFence("fence:brk:p8:1:x", "brk:p8:1", "BREAK_SCRIPT", "p8", "brk:p8:1:x");
        ctx.acquireFence("fence:brk-reconcile:p9:1:x", "brk-reconcile:p9:1", "BREAK_SCRIPT", "p9",
                "brk-reconcile:p9:1:x");

        ctx.recordBreak("brk-close:p2:1:a1", 1L, "PRE_BOUNDARY", null);
        ctx.recordBreak("brk-maint-close:p3:1:m0", 1L, "PRE_BOUNDARY", null);
        ctx.recordBreak("brk-vm:p4:1:a1", 1L, "PRE_BOUNDARY", null);
        ctx.recordBreak("brk-vm:p5:1:a1", 1L, "PRE_BOUNDARY", null);
        ctx.recordBreak("brk-maint-close:p6:1:m0", 1L, "PRE_BOUNDARY", null);
        ctx.recordBreak("brk-close:p6:1:a1", 1L, "PRE_BOUNDARY", null);
        ctx.recordBreak("brk:p7:1:x", 1L, "PRE_BOUNDARY", null);

        String snapBefore = ctx.logicalSnapshot();
        long walBefore = ctx.walEntries().size();

        List<Object> genAttempts = new ArrayList<>();
        genAttempts.add(ctx.attemptBlocked(new QuiescentApproval("p1", 2L, "m1", null, true)));
        genAttempts.add(ctx.attemptBlocked(new QuiescentApproval("pX", 1L, "m1", null, true)));
        addReject(ctx, "REJECT_PLACEMENT_GEN_MISMATCH", genAttempts,
                "placement/gen mismatch approvals blocked");

        addReject(ctx, "REJECT_B1A_NONNULL_PREV",
                List.of(ctx.attemptBlocked(new QuiescentApproval("p1", 1L, "m1", "brk-maint-close:p1:1:m1", true))),
                "B1a with non-null approvedPrev blocked");
        var b1bAttempts = new ArrayList<>();
        b1bAttempts.add(ctx.attemptBlocked(new QuiescentApproval("p2", 1L, "m1", null, true)));
        b1bAttempts.add(ctx.attemptBlocked(new QuiescentApproval("p2", 1L, "m1", "brk-close:p2:1:WRONG", true)));
        addReject(ctx, "REJECT_B1B_NULL_WRONG_PREV", b1bAttempts, "B1b null/wrong approvedPrev blocked");
        addReject(ctx, "REJECT_B1C_WRONG_PREV",
                List.of(ctx.attemptBlocked(new QuiescentApproval("p3", 1L, "m1", "brk-maint-close:p3:1:WRONG", true))),
                "B1c wrong approvedPrev blocked");
        var b2Attempts = new ArrayList<>();
        b2Attempts.add(ctx.attemptBlocked(new QuiescentApproval("p4", 1L, "m1", null, true)));
        b2Attempts.add(ctx.attemptBlocked(new QuiescentApproval("p4", 1L, "m1", "brk-vm:p4:1:WRONG", true)));
        addReject(ctx, "REJECT_B2_WRONG_PREV", b2Attempts, "B2 wrong approvedPrev blocked");
        addReject(ctx, "REJECT_C_WRONG_PREV",
                List.of(ctx.attemptBlocked(new QuiescentApproval("p5", 1L, "m1", "brk-vm:p5:1:WRONG", true))),
                "C wrong approvedPrev blocked");
        addRejectBlocked(ctx, "REJECT_MULTIPLE_PRES_BLOCKED",
                List.of(ctx.attemptBlocked(new QuiescentApproval("p6", 1L, "m1", "brk-maint-close:p6:1:m0", true))),
                "p6 multiple PREs classify BLOCKED, plan blocked");
        addRejectBlocked(ctx, "REJECT_FOREIGN_PRE_BLOCKED",
                List.of(ctx.attemptBlocked(new QuiescentApproval("p7", 1L, "m1", "brk:p7:1:x", true))),
                "p7 foreign PRE classify BLOCKED, plan blocked");
        addRejectBlocked(ctx, "REJECT_BLOCKING_BRK_FENCE_BLOCKED",
                List.of(ctx.attemptBlocked(new QuiescentApproval("p8", 1L, "m1", null, true))),
                "p8 pure pending + ACTIVE brk fence classify BLOCKED");
        addRejectBlocked(ctx, "REJECT_BLOCKING_RECONCILE_FENCE_BLOCKED",
                List.of(ctx.attemptBlocked(new QuiescentApproval("p9", 1L, "m1", null, true))),
                "p9 pure pending + blocking brk-reconcile fence classify BLOCKED");

        Map<String, Object> invObs = new LinkedHashMap<>();
        List<Object> invAttempts = new ArrayList<>();
        invAttempts.add(invalidApprovalObs("blank maintBatch", () -> new QuiescentApproval("p1", 1L, " ", null, true)));
        invAttempts.add(invalidApprovalObs("colon maintBatch", () -> new QuiescentApproval("p1", 1L, "m:1", null, true)));
        invAttempts.add(invalidApprovalObs("gen<1", () -> new QuiescentApproval("p1", 0L, "m1", null, true)));
        invObs.put("attempts", invAttempts);
        boolean invOk = invAttempts.stream().allMatch(a -> {
            Map<?, ?> m = (Map<?, ?>) a;
            return Boolean.TRUE.equals(m.get("rejectedIllegalArgument"));
        });
        ctx.add("REJECT_APPROVAL_INVALID_INPUT", invOk, invObs,
                "QuiescentApproval blank/colon maintBatch and gen<1 throw IllegalArgumentException");

        String snapAfter = ctx.logicalSnapshot();
        long walAfter = ctx.walEntries().size();
        Map<String, Object> zo = new LinkedHashMap<>();
        zo.put("snapshotShaBeforeAttempts", sha256Hex(snapBefore));
        zo.put("snapshotShaAfterAttempts", sha256Hex(snapAfter));
        zo.put("walRowsBefore", walBefore);
        zo.put("walRowsAfter", walAfter);
        zo.put("logicalEqual", snapBefore.equals(snapAfter));
        ctx.add("REJECT_ALL_ZERO_WRITE", snapBefore.equals(snapAfter) && walBefore == walAfter, zo,
                "all rejection attempts leave audit/fence/checkpoint/WAL unchanged");

        // No final sync row: last PRE (seq8) digest already equals final live state.

        ctx.finalWalAndMatchChecks();
        ctx.classifierExpectedCheck("RESIDUAL_UNFINISHED", "HALT-RESIDUAL-UNFINISHED");
    }

    static void addReject(Ctx ctx, String checkId, List<Object> attempts, String detail) throws Exception {
        addReject(ctx, checkId, attempts, detail, false);
    }

    static void addRejectBlocked(Ctx ctx, String checkId, List<Object> attempts, String detail) throws Exception {
        addReject(ctx, checkId, attempts, detail, true);
    }

    static void addReject(Ctx ctx, String checkId, List<Object> attempts, String detail,
                          boolean requireBlocked) throws Exception {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("attempts", attempts);
        boolean ok = attempts.stream().allMatch(a -> {
            Map<?, ?> m = (Map<?, ?>) a;
            boolean base = Boolean.FALSE.equals(m.get("planAllowed"))
                    && Boolean.TRUE.equals(m.get("zeroWrite"));
            return requireBlocked
                    ? base && "BLOCKED".equals(m.get("classificationCaseKind"))
                    : base;
        });
        ctx.add(checkId, ok, o, detail);
    }

    interface ApprovalCtor { QuiescentApproval get(); }

    static Map<String, Object> invalidApprovalObs(String label, ApprovalCtor ctor) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", label);
        try {
            ctor.get();
            m.put("rejectedIllegalArgument", false);
            m.put("outcome", "constructed");
        } catch (IllegalArgumentException ex) {
            m.put("rejectedIllegalArgument", true);
            m.put("exception", ex.getClass().getSimpleName());
            m.put("message", ex.getMessage());
        } catch (RuntimeException ex) {
            m.put("rejectedIllegalArgument", false);
            m.put("exception", ex.getClass().getSimpleName());
            m.put("message", ex.getMessage());
        }
        return m;
    }

    static void case08(Ctx ctx) throws Exception {
        ctx.ensureDb();
        ctx.baselineCheck();

        var s1 = ctx.seq1Cp();
        ctx.recordLocalCommit("p2m08-normal-2", "DONE", "DRAFT_LIFECYCLE");
        ctx.recordLocalCommit("p2m08-normal-3", "DONE", "DRAFT_LIFECYCLE");
        var seal1 = ctx.recordSeal("maint-restored-1", s1.restoreSetId(), 3L, 2L, 1L);
        ctx.recordLocalCommit("p2m08-normal-5", "DONE", "DRAFT_LIFECYCLE");
        var seal2 = ctx.recordSeal("maint-restored-2", "maint-restored-1", 5L, 4L, 2L);
        ctx.recordLocalCommit("p2m08-normal-7", "DONE", "DRAFT_LIFECYCLE");

        var store2 = new ExternalWalStore(ctx.storeDir, d -> {});
        var verify = store2.verifyExternalSelfConsistency();
        Map<String, Object> sealObs = new LinkedHashMap<>();
        List<Object> seals = new ArrayList<>();
        for (var s : verify.restoreSeals()) {
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("sealSeq", s.sealSeq());
            sm.put("restoredFromLocalSeq", s.restoredFromLocalSeq());
            sm.put("supersedesAnchorSeq", s.supersedesAnchorSeq());
            sm.put("supersedesRestoreSetId", s.supersedesRestoreSetId());
            sm.put("restoreSetId", s.restoreSetId());
            sm.put("restoreGen", s.restoreGen());
            seals.add(sm);
        }
        sealObs.put("seals", seals);
        sealObs.put("verifyOk", verify.ok());
        sealObs.put("seal1Seq", seal1.cp().anchorSeq());
        sealObs.put("seal2Seq", seal2.cp().anchorSeq());
        boolean multiOk = verify.restoreSeals().size() == 2
                && verify.restoreSeals().get(0).sealSeq() == 4L
                && verify.restoreSeals().get(0).restoredFromLocalSeq() == 2L
                && verify.restoreSeals().get(0).restoreGen() == 1L
                && verify.restoreSeals().get(1).sealSeq() == 6L
                && verify.restoreSeals().get(1).restoredFromLocalSeq() == 4L
                && verify.restoreSeals().get(1).restoreGen() == 2L;
        ctx.add("RESTORE_MULTI_SEAL_TWO_ROWS", multiOk, sealObs,
                "two RESTORE_SEAL rows seq4/6 restoredFrom 2/4 restoreGen 1/2");

        var local = ctx.localCheckpointsWriter();
        var intervals = store2.expectedSurvivingIntervals(verify.entries());
        List<String> intervalStrs = new ArrayList<>();
        Set<Long> surviving = new TreeSet<>();
        for (long[] iv : intervals) {
            intervalStrs.add("[" + iv[0] + ".." + iv[1] + "]");
            for (long s = iv[0]; s <= iv[1]; s++) {
                surviving.add(s);
            }
        }
        Map<String, Object> io = new LinkedHashMap<>();
        io.put("expectedIntervals", List.of("[1..2]", "[4..4]", "[6..7]"));
        io.put("actualIntervals", intervalStrs);
        io.put("localSeqs", new ArrayList<>(local.keySet()));
        io.put("expectedLocalSeqs", List.of(1L, 2L, 4L, 6L, 7L));
        ctx.add("RESTORE_SURVIVING_INTERVALS_MATCH",
                intervalStrs.equals(List.of("[1..2]", "[4..4]", "[6..7]"))
                        && surviving.equals(new TreeSet<>(List.of(1L, 2L, 4L, 6L, 7L)))
                        && local.keySet().equals(surviving),
                io, "surviving intervals [1..2][4..4][6..7] == local seq set {1,2,4,6,7}");

        var walBySeq = new TreeMap<Long, CanonicalStateDigest.AnchorCheckpoint>();
        for (var e : verify.entries()) {
            walBySeq.put(e.checkpoint().anchorSeq(), e.checkpoint());
        }
        List<String> mismatches = new ArrayList<>();
        for (var en : local.entrySet()) {
            var w = walBySeq.get(en.getKey());
            if (w == null || !en.getValue().storedEquals(w)) {
                mismatches.add("seq=" + en.getKey());
            }
        }
        Map<String, Object> mo = new LinkedHashMap<>();
        mo.put("localSeqs", new ArrayList<>(local.keySet()));
        mo.put("mismatchedSeqs", mismatches);
        ctx.add("RESTORE_LOCAL_EXTERNAL_24COL", mismatches.isEmpty(), mo,
                "surviving local rows equal WAL rows on all 24 columns");

        Map<String, Object> bo = new LinkedHashMap<>();
        List<Object> bindings = new ArrayList<>();
        boolean bindOk = true;
        for (var seal : List.of(seal1, seal2)) {
            var cp = seal.cp();
            Path manifestPath = ctx.storeDir.resolve("restore-manifest-" + cp.restoreSetId() + ".json");
            String manifestText = Files.readString(manifestPath, StandardCharsets.UTF_8);
            String manifestSha = Sha256.hexOfUtf8(manifestText);
            Path snapPath = ctx.storeDir.resolve("inventory-snapshots/anchor-" + cp.anchorSeq() + ".json");
            String snapSha = sha256File(snapPath);
            var walEntry = verify.entries().stream()
                    .filter(e -> e.checkpoint().anchorSeq() == cp.anchorSeq()).findFirst().orElseThrow();
            var snap = ExternalWalStore.parseSnapshotBytes(Files.readAllBytes(snapPath));
            Map<String, Object> bm = new LinkedHashMap<>();
            bm.put("sealSeq", cp.anchorSeq());
            bm.put("restoreSetId", cp.restoreSetId());
            bm.put("manifestShaMatchesCp", cp.restoreManifestSha256().equals(manifestSha));
            bm.put("manifestRestoreSetId", extractString(manifestText, "restoreSetId"));
            bm.put("manifestSealAnchorSeq", extractLong(manifestText, "sealAnchorSeq"));
            bm.put("manifestSupersedesRestoreSetId", extractString(manifestText, "supersedesRestoreSetId"));
            bm.put("manifestSupersedesAnchorSeq", extractLong(manifestText, "supersedesAnchorSeq"));
            bm.put("manifestRestoredFromLocalSeq", extractLong(manifestText, "restoredFromLocalSeq"));
            bm.put("manifestRestoreGen", extractLong(manifestText, "restoreGen"));
            bm.put("snapshotShaMatchesWal", snapSha.equals(walEntry.inventorySnapshotManifestSha256()));
            bm.put("snapshotRestoreSetId", snap.restoreSetId());
            bm.put("snapshotRestoreGen", snap.restoreGen());
            bindings.add(bm);
            bindOk &= Boolean.TRUE.equals(bm.get("manifestShaMatchesCp"))
                    && Boolean.TRUE.equals(bm.get("snapshotShaMatchesWal"))
                    && cp.restoreSetId().equals(bm.get("manifestRestoreSetId"))
                    && cp.restoreSetId().equals(snap.restoreSetId())
                    && snap.restoreGen() == walEntry.restoreGen();
        }
        bo.put("bindings", bindings);
        for (long[] sb : new long[][] {{5L, 4L}, {7L, 6L}}) {
            long seq = sb[0];
            long base = sb[1];
            var e = verify.entries().stream()
                    .filter(x -> x.checkpoint().anchorSeq() == seq).findFirst().orElseThrow();
            String baseFileSha = sha256File(
                    ctx.storeDir.resolve("inventory-snapshots/anchor-" + base + ".json"));
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("seq" + seq + "InventoryBaseAnchorSeq", e.inventoryBaseAnchorSeq());
            sm.put("seq" + seq + "ExpectedBase", base);
            sm.put("seq" + seq + "BaseSnapshotShaMatchesFile",
                    baseFileSha.equals(e.inventorySnapshotManifestSha256()));
            sm.put("seq" + seq + "InventorySnapshotManifestSha256", e.inventorySnapshotManifestSha256());
            bo.putAll(sm);
            bindOk &= e.inventoryBaseAnchorSeq() == base
                    && baseFileSha.equals(e.inventorySnapshotManifestSha256());
        }
        ctx.add("RESTORE_MANIFEST_AND_SNAPSHOT_BINDINGS", bindOk, bo,
                "seal manifest SHA/fields + snapshot identity/SHA + seq5 base4/seq7 base6 bindings");

        ctx.finalWalAndMatchChecks();
        var report = ctx.classifyNow();
        Map<String, Object> ro = ctx.classifierObs(report);
        ctx.add("RESTORE_CLASSIFIER_NORMAL_START", report.isNormalStart(), ro,
                "StartupClassifier NORMAL_START on multi-seal chain");
        ctx.add("STARTUP_CLASSIFIER_EXPECTED", report.isNormalStart(), ro,
                "final classifier NORMAL_START");

        runNegativeControls(ctx);
    }

    static void runNegativeControls(Ctx ctx) throws Exception {
        Path negRoot = ctx.workDir.resolve("neg-controls");
        Files.createDirectories(negRoot);

        // 1 non-monotonic second seal (restoredFrom 4 -> 3 on seq6 line)
        {
            Path dir = copyAnchorDir(ctx, negRoot.resolve("neg-nonmono"));
            tamperWalLine(dir, 6L, "\"restoredFromLocalSeq\":4", "\"restoredFromLocalSeq\":3");
            var v = new ExternalWalStore(dir, d -> {}).verifyExternalSelfConsistency();
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("verifyOk", v.ok());
            o.put("problems", v.problems());
            ctx.add("NEG_NON_MONOTONIC_SECOND_SEAL",
                    !v.ok() && v.problems().stream().anyMatch(p -> p.contains("NON_MONOTONIC")), o,
                    "copy with r2=3 < s1=4 rejected as RESTORE_SEAL_NON_MONOTONIC");
        }
        // 2 restored-from out of range (seq4 restoredFrom 2 -> 99)
        {
            Path dir = copyAnchorDir(ctx, negRoot.resolve("neg-outofrange"));
            tamperWalLine(dir, 4L, "\"restoredFromLocalSeq\":2", "\"restoredFromLocalSeq\":99");
            var v = new ExternalWalStore(dir, d -> {}).verifyExternalSelfConsistency();
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("verifyOk", v.ok());
            o.put("problems", v.problems());
            ctx.add("NEG_RESTORED_FROM_OUT_OF_RANGE",
                    !v.ok() && v.problems().stream().anyMatch(p -> p.contains("NON_MONOTONIC")), o,
                    "copy with restoredFrom > sealSeq-1 rejected");
        }
        // 3 past seal manifest tamper AND past-seal snapshot tamper (separate copies)
        {
            Path dirM = copyAnchorDir(ctx, negRoot.resolve("neg-manifest-tamper"));
            Path manifest = dirM.resolve("restore-manifest-maint-restored-1.json");
            Files.writeString(manifest, Files.readString(manifest, StandardCharsets.UTF_8) + " ",
                    StandardCharsets.UTF_8);
            var vm = new ExternalWalStore(dirM, d -> {}).verifyExternalSelfConsistency();
            Path dirS = copyAnchorDir(ctx, negRoot.resolve("neg-snapshot-tamper"));
            Path snap4 = dirS.resolve("inventory-snapshots/anchor-4.json");
            Files.write(snap4, new byte[] {'{', '}'});
            var vs = new ExternalWalStore(dirS, d -> {}).verifyExternalSelfConsistency();
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("manifestTamperVerifyOk", vm.ok());
            o.put("manifestTamperProblems", vm.problems());
            o.put("snapshotTamperVerifyOk", vs.ok());
            o.put("snapshotTamperProblems", vs.problems());
            boolean manifestBad = !vm.ok() && vm.problems().stream()
                    .anyMatch(p -> p.contains("RESTORE_MANIFEST_SHA"));
            boolean snapshotBad = !vs.ok() && vs.problems().stream()
                    .anyMatch(p -> p.contains("SNAPSHOT_MANIFEST_SHA_MISMATCH"));
            o.put("manifestShaMismatchDetected", manifestBad);
            o.put("snapshotShaMismatchDetected", snapshotBad);
            ctx.add("NEG_PAST_SEAL_MANIFEST_SNAPSHOT_TAMPER", manifestBad && snapshotBad, o,
                    "past-seal manifest and snapshot tampering both rejected by SHA");
        }
        // 4 WAL history rollback (drop last line, mirror still seq7)
        {
            Path dir = copyAnchorDir(ctx, negRoot.resolve("neg-wal-rollback"));
            Path wal = dir.resolve("external-anchor.wal.jsonl");
            String content = Files.readString(wal, StandardCharsets.UTF_8);
            String[] lines = content.substring(0, content.length() - 1).split("\n", -1);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < lines.length - 1; i++) {
                sb.append(lines[i]).append("\n");
            }
            Files.writeString(wal, sb.toString(), StandardCharsets.UTF_8);
            var v = new ExternalWalStore(dir, d -> {}).verifyExternalSelfConsistency();
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("verifyOk", v.ok());
            o.put("problems", v.problems());
            o.put("maxSeqAfterRollback", v.maxSeq());
            ctx.add("NEG_WAL_HISTORY_ROLLBACK",
                    !v.ok() && v.problems().stream().anyMatch(p -> p.contains("MIRROR")), o,
                    "truncated WAL vs mirror rejected (history not rolled back silently)");
        }
        // 5 live 22-table drift -> Step1b
        {
            ctx.closeDb();
            Path negDbDir = Files.createDirectories(negRoot.resolve("neg-live-drift"));
            Path negDb = negDbDir.resolve("blocks.db");
            Files.copy(ctx.dbPath, negDb, StandardCopyOption.REPLACE_EXISTING);
            long cpBusy = -1L;
            long cpLog = -1L;
            long cpCheckpointed = -1L;
            try (BlocksDatabase ndb = BlocksDatabase.open(negDb)) {
                ndb.inImmediateTransactionVoid(c -> exec(c,
                        "INSERT INTO world_texture_assets(sha256, bytes, asset_status,"
                                + " ever_put_submitted, observed_storage_gen, ref_count, created_epoch_sec)"
                                + " VALUES (?, 10, 'RESERVED_UNSENT', 0, 0, 0, 100)", "b".repeat(64)));
                try (Statement st = ndb.connection().createStatement();
                        ResultSet rs = st.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
                    if (!rs.next()) {
                        throw new IllegalStateException("wal_checkpoint(TRUNCATE) returned no row");
                    }
                    cpBusy = rs.getLong(1);
                    cpLog = rs.getLong(2);
                    cpCheckpointed = rs.getLong(3);
                }
            }
            if (cpBusy != 0L || cpLog != 0L) {
                throw new IllegalStateException("wal_checkpoint(TRUNCATE) incomplete:"
                        + " busy=" + cpBusy + " log=" + cpLog + " checkpointed=" + cpCheckpointed);
            }
            Path negWal = negDb.resolveSibling(negDb.getFileName() + "-wal");
            boolean negWalAbsentOrEmpty = sidecarAbsentOrEmpty(negWal);
            long negWalSize = sidecarSize(negWal);
            if (!negWalAbsentOrEmpty) {
                throw new IllegalStateException("non-empty WAL sidecar remains before inspection copy:"
                        + " " + negWal + " size=" + negWalSize);
            }
            Path insp = negDbDir.resolve("inspection.db");
            Files.copy(negDb, insp, StandardCopyOption.REPLACE_EXISTING);
            StartupClassificationReport report;
            try {
                var bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                        "insp-neg-live", "gen-neg-live", insp, negDb);
                var store2 = new ExternalWalStore(ctx.storeDir, d -> {});
                var classifier = StartupClassifier.withExpectedIdentity(store2, DEPLOY, CONTROL_EPOCH);
                var access = StartupClassifier.BlocksDbAccess.inspectionCopy(negDb, bound);
                report = classifier.classify(access, StartupClassifier.Step4Inputs.allReadable());
            } finally {
                deleteCopyAndAssertAbsent(insp);
            }
            Map<String, Object> o = ctx.classifierObs(report);
            o.put("walCheckpointBusy", cpBusy);
            o.put("walCheckpointLog", cpLog);
            o.put("walCheckpointCheckpointed", cpCheckpointed);
            o.put("negWalAbsentOrEmptyBeforeCopy", negWalAbsentOrEmpty);
            o.put("negWalSizeBeforeCopy", negWalSize);
            o.put("inspectionCopyBound", true);
            ctx.add("NEG_LIVE_22TABLE_DRIFT_STEP1B",
                    "LOCAL_DB_DIGEST_MISMATCH".equals(o.get("primaryHaltCode")), o,
                    "live 22-table drift halts Step1b LOCAL_DB_DIGEST_MISMATCH");
        }
    }

    static Path copyAnchorDir(Ctx ctx, Path dest) throws IOException {
        deleteTreeQuietly(dest);
        Files.createDirectories(dest);
        List<Path> files = new ArrayList<>();
        try (var walk = Files.walk(ctx.storeDir)) {
            walk.filter(Files::isRegularFile).sorted(Comparator.reverseOrder()).forEach(files::add);
        }
        for (Path f : files) {
            Path target = dest.resolve(ctx.storeDir.relativize(f));
            Files.createDirectories(target.getParent());
            Files.copy(f, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return dest;
    }

    static void tamperWalLine(Path anchorDir, long seq, String from, String to) throws IOException {
        Path wal = anchorDir.resolve("external-anchor.wal.jsonl");
        String content = Files.readString(wal, StandardCharsets.UTF_8);
        String[] lines = content.substring(0, content.length() - 1).split("\n", -1);
        boolean done = false;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].contains("\"anchorSeq\":" + seq + ",") && lines[i].contains(from)) {
                lines[i] = lines[i].replace(from, to);
                done = true;
            }
        }
        if (!done) {
            throw new IllegalStateException("tamper target not found seq=" + seq);
        }
        Files.writeString(wal, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    static void case09(Ctx ctx) throws Exception {
        ctx.ensureDb();
        ctx.baselineCheck();
        String proofTextAtStart = Files.readString(ctx.p1Proof, StandardCharsets.UTF_8);
        long issuedGen = extractLong(proofTextAtStart, "issuedRestoreGen");
        long minValid = extractLong(proofTextAtStart, "minValidRestoreAnchorSeq");
        String issuedSet = extractString(proofTextAtStart, "issuedRestoreSetId");
        var s1 = ctx.seq1Cp();

        var seal = ctx.recordSeal("maint-restored-1", s1.restoreSetId(), 1L, 1L, 1L);
        Map<String, Object> so = new LinkedHashMap<>();
        so.put("sealSeq", seal.cp().anchorSeq());
        so.put("restoreSetId", seal.cp().restoreSetId());
        so.put("supersedesRestoreSetId", seal.cp().supersedesRestoreSetId());
        so.put("supersedesAnchorSeq", seal.cp().supersedesAnchorSeq());
        so.put("restoredFromLocalSeq", seal.cp().restoredFromLocalSeq());
        so.put("restoreManifestSha256", seal.cp().restoreManifestSha256());
        so.put("twoPhaseLikeLocalWal", ctx.twoPhaseObs(seal.cp().boundaryId()));
        boolean sealOk = seal.cp().anchorSeq() == 2L
                && "maint-restored-1".equals(seal.cp().restoreSetId())
                && Long.valueOf(1L).equals(seal.cp().supersedesAnchorSeq())
                && Long.valueOf(1L).equals(seal.cp().restoredFromLocalSeq())
                && Files.isRegularFile(ctx.storeDir.resolve("restore-manifest-maint-restored-1.json"))
                && Files.isRegularFile(ctx.storeDir.resolve("inventory-snapshots/anchor-2.json"));
        ctx.add("RESTORE_SEAL1_RECORDED", sealOk, so, "RESTORE_SEAL seq2 recorded local+WAL+manifest+snapshot");

        Map<String, Object> fo = new LinkedHashMap<>();
        fo.put("issuedRestoreGen", issuedGen);
        fo.put("minValidRestoreAnchorSeq", minValid);
        fo.put("issuedRestoreSetId", issuedSet);
        fo.put("sealedRestoreSetIdSeq1", s1.restoreSetId());
        fo.put("proofSha256", sha256File(ctx.p1Proof));
        boolean fieldsOk = issuedGen == 0L && minValid == 0L
                && EXPECTED_PROOF_SHA.equals(sha256File(ctx.p1Proof));
        ctx.add("STALE_PROOF_FIELDS_V0", fieldsOk, fo,
                "baseline proof fields at generation 0 (actual issued set recorded verbatim)");

        long currentGen = ctx.store().currentRestoreGen();
        Map<String, Object> mo = new LinkedHashMap<>();
        mo.put("issuedRestoreGen", issuedGen);
        mo.put("currentRestoreGen", currentGen);
        mo.put("staleMismatch", issuedGen != currentGen);
        ctx.add("STALE_PROOF_MISMATCH_RESTOREGEN1", issuedGen == 0L && currentGen == 1L, mo,
                "issuedRestoreGen=0 != currentRestoreGen=1 after seal");

        ctx.finalWalAndMatchChecks();
        ctx.classifierExpectedCheck("NORMAL_START", "NORMAL_START");
        // offline classifier recomputed on same final state for the dedicated id
        var report = ctx.classifyNow();
        // Paper rank5 binds live DB to inspection copy byte-identically: sync last.
        var syncObs = ctx.syncInspectionCopy();
        var offlineObs = ctx.classifierObs(report);
        offlineObs.putAll(syncObs);
        ctx.add("OFFLINE_CLASSIFIER_NORMAL_START",
                report.isNormalStart() && Boolean.TRUE.equals(syncObs.get("inspectionCopySynced"))
                        && Boolean.TRUE.equals(syncObs.get("walSidecarAbsentOrEmpty")),
                offlineObs,
                "offline NORMAL_START + inspection copy synced to live blocks.db bytes");

        Path workdirProof = ctx.workDir.resolve("p1-preflight-proof.json");
        String endSha = Files.isRegularFile(workdirProof) ? sha256File(workdirProof) : null;
        Map<String, Object> po = new LinkedHashMap<>();
        po.put("shaAtStart", ctx.proofShaAtStart);
        po.put("shaAtEnd", endSha);
        po.put("expected", EXPECTED_PROOF_SHA);
        ctx.add("OLD_PROOF_FILE_UNCHANGED_SHA",
                EXPECTED_PROOF_SHA.equals(endSha) && Objects.equals(ctx.proofShaAtStart, endSha), po,
                "old p1-preflight-proof.json left byte-identical in workdir");
    }

    static void case10(Ctx ctx) throws Exception {
        // No writer DB open in this case: baseline + match use read-only copy reads.
        ctx.baselineCheck();
        String proofText = Files.readString(ctx.p1Proof, StandardCharsets.UTF_8);
        long issuedGen = extractLong(proofText, "issuedRestoreGen");
        long minValid = extractLong(proofText, "minValidRestoreAnchorSeq");
        String issuedSet = extractString(proofText, "issuedRestoreSetId");
        var s1 = ctx.seq1Cp();
        long currentGen = ctx.store().currentRestoreGen();
        Map<String, Object> fo = new LinkedHashMap<>();
        fo.put("issuedRestoreGen", issuedGen);
        fo.put("minValidRestoreAnchorSeq", minValid);
        fo.put("issuedRestoreSetId", issuedSet);
        fo.put("sealedRestoreSetIdSeq1", s1.restoreSetId());
        fo.put("currentRestoreGen", currentGen);
        fo.put("proofSha256", sha256File(ctx.p1Proof));
        Path inspCopy = ctx.workDir.resolve(Path.of("inspection", "blocks-inspection-copy.db"));
        String liveSha = Files.isRegularFile(ctx.dbPath) ? sha256File(ctx.dbPath) : null;
        String inspSha = Files.isRegularFile(inspCopy) ? sha256File(inspCopy) : null;
        fo.put("liveBlocksSha256", liveSha);
        fo.put("inspectionCopySha256", inspSha);
        fo.put("inspectionCopyPresent", inspSha != null);
        fo.put("inspectionCopyMatchesLive", inspSha != null && inspSha.equals(liveSha));
        ctx.add("CONTROL_PROOF_FIELDS_V0_MATCH",
                issuedGen == 0L && currentGen == 0L && minValid == 0L
                        && issuedSet != null && !issuedSet.isBlank()
                        && EXPECTED_PROOF_SHA.equals(sha256File(ctx.p1Proof))
                        && inspSha != null && inspSha.equals(liveSha),
                fo, "unmutated baseline: gen0 match + inspection copy exists and SHA equals live DB");

        ctx.finalWalAndMatchChecks();
        var report = ctx.classifyNow();
        Map<String, Object> ro = ctx.classifierObs(report);
        ctx.add("OFFLINE_CLASSIFIER_NORMAL_START", report.isNormalStart(), ro,
                "offline classifier NORMAL_START on untouched baseline");
        ctx.add("STARTUP_CLASSIFIER_EXPECTED", report.isNormalStart(), ro,
                "final classifier NORMAL_START");
    }

    // ------------------------------------------------------------ small helpers

    static void exec(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }

    static long queryCount(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    static String quoteIdent(String ident) {
        return "\"" + ident.replace("\"", "\"\"") + "\"";
    }

    static void dumpQuery(StringBuilder sb, Connection c, String label, String sql) throws SQLException {
        sb.append(label).append('\n');
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            ResultSetMetaData md = rs.getMetaData();
            int n = md.getColumnCount();
            sb.append("COLS:");
            for (int i = 1; i <= n; i++) {
                sb.append(md.getColumnLabel(i)).append(';');
            }
            sb.append('\n');
            while (rs.next()) {
                for (int i = 1; i <= n; i++) {
                    Object v = rs.getObject(i);
                    if (v == null) {
                        sb.append("N;");
                    } else if (v instanceof byte[] b) {
                        sb.append("B:").append(b.length).append(':').append(hex(b)).append(';');
                    } else {
                        String s = String.valueOf(v);
                        sb.append(v.getClass().getSimpleName()).append(':')
                                .append(s.length()).append(':').append(s).append(';');
                    }
                }
                sb.append('\n');
            }
        }
    }

    /** -1 when absent, size when a regular file, -2 when present but not a regular file. */
    static long sidecarSize(Path p) throws IOException {
        if (!Files.exists(p)) {
            return -1L;
        }
        if (!Files.isRegularFile(p)) {
            return -2L;
        }
        return Files.size(p);
    }

    static boolean sidecarAbsentOrEmpty(Path p) throws IOException {
        long size = sidecarSize(p);
        return size == -1L || size == 0L;
    }

    static Map<String, Object> obs(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    static String sha256Hex(String text) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return hex(d);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static String sha256File(Path path) throws IOException {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path));
            return hex(d);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    static long extractLong(String text, String key) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(-?\\d+)").matcher(text);
        return m.find() ? Long.parseLong(m.group(1)) : -999999L;
    }

    static String extractString(String text, String key) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"").matcher(text);
        return m.find() ? m.group(1) : null;
    }

    static String sanitize(Throwable t) {
        String msg = t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
        msg = msg.replace('\n', ' ').replace('\r', ' ').strip();
        return msg.length() > 2000 ? msg.substring(0, 2000) : msg;
    }

    static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // stale copy cleanup is best effort; copy uses REPLACE_EXISTING
        }
    }

    /**
     * Deletes a temp inspection copy and its -wal/-shm/-journal sidecars, then
     * fails loudly if anything remains. Also removes the now-empty
     * {@code verifier-tmp} directory when the copy lived directly inside it.
     */
    static void deleteCopyAndAssertAbsent(Path copy) {
        if (copy == null) {
            return;
        }
        String name = copy.getFileName().toString();
        List<Path> targets = List.of(copy,
                copy.resolveSibling(name + "-wal"),
                copy.resolveSibling(name + "-shm"),
                copy.resolveSibling(name + "-journal"));
        for (Path t : targets) {
            deleteQuietly(t);
        }
        List<String> leftovers = new ArrayList<>();
        for (Path t : targets) {
            if (Files.exists(t)) {
                leftovers.add(t.toString());
            }
        }
        if (!leftovers.isEmpty()) {
            throw new IllegalStateException("inspection copy cleanup left files behind: " + leftovers);
        }
        Path parent = copy.toAbsolutePath().normalize().getParent();
        if (parent != null && parent.getFileName() != null
                && "verifier-tmp".equals(parent.getFileName().toString())) {
            try {
                Files.delete(parent);
            } catch (IOException ignored) {
                // non-empty because another copy is still in flight; final sweep re-checks
            }
        }
    }

    /** Fails if any regular file remains under {@code <workDir>/verifier-tmp}; removes empty dirs. */
    static void assertNoVerifierTmpLeftovers(Path workDirPath) {
        Path tmpDir = workDirPath.resolve("verifier-tmp");
        if (!Files.isDirectory(tmpDir)) {
            return;
        }
        List<Path> all = new ArrayList<>();
        try (var walk = Files.walk(tmpDir)) {
            walk.forEach(all::add);
        } catch (IOException ex) {
            throw new IllegalStateException("cannot walk verifier-tmp: " + tmpDir, ex);
        }
        List<String> files = new ArrayList<>();
        for (Path p : all) {
            if (Files.isRegularFile(p)) {
                files.add(tmpDir.relativize(p).toString());
            }
        }
        if (!files.isEmpty()) {
            files.sort(null);
            throw new IllegalStateException("verifier-tmp leftovers remain: " + files);
        }
        all.sort(Comparator.reverseOrder());
        for (Path p : all) {
            try {
                Files.delete(p);
            } catch (IOException ignored) {
                // empty-dir removal is best effort once no files remain
            }
        }
    }

    static void deleteTreeQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        List<Path> all = new ArrayList<>();
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(all::add);
        } catch (IOException ignored) {
            return;
        }
        for (Path p : all) {
            deleteQuietly(p);
        }
    }

    // ------------------------------------------------------------ JSON output

    static String jsonStr(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(s.length() + 2);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (ch < 0x20) {
                        sb.append(String.format("\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    static void jsonValue(StringBuilder sb, Object v) {
        if (v == null) {
            sb.append("null");
        } else if (v instanceof String s) {
            sb.append(jsonStr(s));
        } else if (v instanceof Boolean || v instanceof Number) {
            sb.append(v.toString());
        } else if (v instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (var e : map.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append(jsonStr(String.valueOf(e.getKey()))).append(':');
                jsonValue(sb, e.getValue());
            }
            sb.append('}');
        } else if (v instanceof Iterable<?> it) {
            sb.append('[');
            boolean first = true;
            for (Object o : it) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                jsonValue(sb, o);
            }
            sb.append(']');
        } else {
            sb.append(jsonStr(String.valueOf(v)));
        }
    }

    static void writeResult(Path outPath, String caseId, String runId, String runExecId, String workDir,
                            boolean ok, List<Check> checks, String error) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        sb.append("\"schema\":").append(jsonStr(SCHEMA));
        sb.append(",\"caseId\":").append(jsonStr(caseId));
        sb.append(",\"runId\":").append(jsonStr(runId));
        sb.append(",\"runExecutionId\":").append(jsonStr(runExecId));
        sb.append(",\"workDir\":").append(jsonStr(workDir));
        sb.append(",\"ok\":").append(ok);
        sb.append(",\"checks\":[");
        boolean first = true;
        for (Check c : checks) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('{');
            sb.append("\"id\":").append(jsonStr(c.id()));
            sb.append(",\"passed\":").append(c.passed());
            sb.append(",\"observed\":");
            jsonValue(sb, c.observed());
            sb.append(",\"detail\":").append(jsonStr(c.detail()));
            sb.append('}');
        }
        sb.append(']');
        sb.append(",\"error\":").append(jsonStr(error));
        sb.append('}');
        if (outPath.getParent() != null) {
            Files.createDirectories(outPath.getParent());
        }
        Path tmp = outPath.resolveSibling(outPath.getFileName() + ".tmp");
        Files.write(tmp, sb.toString().getBytes(StandardCharsets.UTF_8));
        try {
            Files.move(tmp, outPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp, outPath, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
