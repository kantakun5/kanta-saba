package dev.fugu.blocks.net;

import dev.fugu.api.blocks.PublicCatalogBlockView;
import dev.fugu.blocks.anchor.AnchorInventorySource;
import dev.fugu.blocks.anchor.AnchorPublishGate;
import dev.fugu.blocks.anchor.EffectLaunchPermit;
import dev.fugu.blocks.anchor.ExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.GatewayDiskFileProbe;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.client.GatewayTextureClient;
import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.model.GatewayDiskProbeEvidence;
import dev.fugu.blocks.model.GatewayDiskProbeState;
import dev.fugu.blocks.model.GateState;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.order.BlockLogicalDeleteService;
import dev.fugu.blocks.order.DraftLifecycleService;
import dev.fugu.blocks.order.OrderQuoteService;
import dev.fugu.blocks.order.OrderRejectedException;
import dev.fugu.blocks.order.QuoteTerms;
import dev.fugu.blocks.order.SinkSettlementService;
import dev.fugu.blocks.vm.BlockScriptPolicyValidator;
import dev.fugu.blocks.world.ImmutableCustomBlockService;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockScriptAst;
import dev.fugu.contracts.blocks.BlockStudioActionsV2;
import dev.fugu.contracts.blocks.BlockWireChannel;
import dev.fugu.contracts.blocks.BlockWireMessages;
import dev.fugu.contracts.blocks.BlockWireMessagesV2;
import dev.fugu.contracts.blocks.BlockWireProtocol;
import dev.fugu.contracts.blocks.CanonicalDecimal;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.blocks.StudioErrorDetail;
import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Database-backed {@link BlocksWireRouter.StudioActionPort} (B-233b design
 * 5.2/6.1): every write runs on the single-writer
 * {@link BlocksDatabase} transaction and through the order-lane services —
 * draft lifecycle, quote/confirm, logical delete with the six-condition
 * exclusion, and the strictly separated public trio as single atomic CAS
 * updates (publish never sets price implicitly beyond its own explicit
 * price; unpublish never touches price; set-price never touches visibility).
 *
 * <p>Legacy wire actions keep their old decoder but never settle directly:
 * {@code buy_block} is refused fail-closed and {@code delist} must use the V2
 * {@code unpublish_block} separation. Responses reuse the legacy frames with
 * their legacy omission rules intact ({@code tokenRef} stays omitted).
 */
public final class DbStudioActionPort implements BlocksWireRouter.StudioActionPort {

    /** Async Worker dispatch seam (plugin lane): durable SUBMITTED/CANCELLED state precedes every call. */
    public interface GenerationDispatchPort {
        void dispatchGenerate(String playerUuid, String workerRequestId, String draftId,
                              long draftRev, String prompt, int resolutionEdge);

        void dispatchEditRegion(String playerUuid, String workerRequestId, String draftId,
                                long draftRev, String baseSha256, String face,
                                int x0, int y0, int x1, int y1, int resolutionEdge);

        void dispatchCancel(String workerRequestId);
    }

    /** Explicit-claim seam (plugin lane owns inventory/.dat evidence); mandatory, never null. */
    @FunctionalInterface
    public interface ClaimPort {
        void claim(String playerUuid, String orderId, String requestId);
    }

    /**
     * Projection-refresh seam: invoked immediately after every
     * definition/publication/price/deletion/registration mutation commits,
     * so token eligibility is never served from a stale startup snapshot.
     */
    @FunctionalInterface
    public interface EligibilityRefreshPort {
        void refreshAfterMutation();
    }

    /**
     * Durable anchor publication seam (P1-1): every mutating boundary in this
     * port inserts its {@code integrity_checkpoints} row inside the mutation
     * transaction and then publishes the matching external WAL row through
     * {@link AnchorPublishGate}; a publish failure halts the runtime gate
     * fail-closed. {@link #isExternallyCommitted(String)} is an independent
     * strict WAL re-read (never local fence state) used for next-boundary
     * handovers after a prior {@code COMMITTED_AWAITING_ANCHOR} fence.
     */
    public interface AnchorPublishPort {
        /** Loads WAL/DB tail state (genesis INIT on a truly fresh ledger); idempotent on the writer lane. */
        void ensureInitialized();

        /** Grants a publish permit for one boundary; null when the gate is not OPEN. */
        EffectLaunchPermit grantPublishPermit(String boundaryId, String phase, String domain);

        /** Builds the next checkpoint over the in-transaction canonical projection. */
        CanonicalStateDigest.AnchorCheckpoint nextCheckpoint(
                Connection connection, String boundaryId, long stepSeq, String phase,
                String outcome, String domain, String refId) throws SQLException;

        /** Publishes one already-inserted checkpoint row; halts + throws on any non-PROVED result. */
        long publishCheckpoint(CanonicalStateDigest.AnchorCheckpoint checkpoint, EffectLaunchPermit permit);

        /**
         * Independent WAL proof: a COMMITTED_BOUNDARY entry exists for the
         * boundary in the external WAL. Implementations answer from the
         * in-memory boundary index (N-7), never by scanning the WAL from disk
         * inside a caller's DB transaction; local fence state alone never
         * counts.
         */
        boolean isExternallyCommitted(String boundaryId);
    }

    /** One {@code integrity_checkpoints} INSERT (24 stored columns, DDL order). */
    public static void insertCheckpoint(Connection connection, CanonicalStateDigest.AnchorCheckpoint cp)
            throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(cp, "checkpoint");
        String sql = "INSERT INTO integrity_checkpoints(anchor_seq, wal_line_seq, boundary_id,"
                + " boundary_step_seq, boundary_phase, boundary_outcome, boundary_domain, boundary_ref_id,"
                + " deployment_id, control_epoch, restore_set_id, restore_manifest_sha256,"
                + " supersedes_restore_set_id, supersedes_anchor_seq, restored_from_local_seq,"
                + " schema_version, canonical_state_digest, event_chain_digest, prev_chain_digest,"
                + " core_independent_digest, world_independent_digest, players_independent_digest,"
                + " gateway_independent_digest, created_epoch_ms)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            List<Object> values = cp.stored24();
            for (int i = 0; i < values.size(); i++) {
                ps.setObject(i + 1, values.get(i));
            }
            ps.executeUpdate();
        }
    }

    /**
     * {@link AnchorPublishPort} over a real {@link ExternalWalStore} +
     * {@link AnchorPublishGate} + lock-out {@link ExternalEvidenceReader}.
     * Serialized on the single-writer lane: the next-seq/prev-chain state only
     * advances after a PROVED publish, so a local checkpoint row inserted by a
     * committed mutation tx always matches the WAL row published for it.
     */
    public static final class WalAnchorPublisher implements AnchorPublishPort {
        private final ExternalWalStore walStore;
        private final AnchorPublishGate publishGate;
        private final RuntimeExecutionGate gate;
        private final Supplier<BlocksDatabase> databaseSupplier;
        private final ExternalEvidenceReader evidenceReader;
        private final String deploymentId;
        private final long controlEpoch;
        private final LongSupplier nowEpochMs;
        /** INIT_EMPTY sealed restore-set id for genesis; null in existing-history mode. */
        private final String sealedRestoreSetId;
        /**
         * Optional production inventory source (B-233b SEEDED-STORED-DRAFT-SNAPSHOT):
         * null keeps the legacy behavior byte-for-byte — checkpoints reuse the
         * baseline snapshot and its four digests and never capture inventory.
         * Non-null captures the current records inside every
         * {@link #nextCheckpoint} and issues a fresh inventory snapshot only
         * when the records differ from the baseline snapshot's records.
         */
        private final AnchorInventorySource inventorySource;

        private boolean initialized;
        private long lastSeq;
        private String prevChainDigest;
        private String restoreSetId;
        private long restoreGen;
        private long baseSeq;
        private String baseManifestSha;
        private Map<IndependentEvidenceArea, String> baselineDigests;
        /** Records of the baseline (latest snapshot-issuing) snapshot; empty at genesis. */
        private List<ExternalWalStore.InventoryRecord> baselineRecords = List.of();

        /** Pending inventory decision for one built-but-not-yet-published checkpoint seq. */
        private record PendingInventory(
                boolean issuing,
                List<ExternalWalStore.InventoryRecord> records,
                Map<IndependentEvidenceArea, String> digests) {}

        /**
         * (anchorSeq, boundaryId) -> pending inventory decision recorded by
         * {@link #nextCheckpoint}. Keying by both keeps a rolled-back
         * transaction that computed the same seq under a different boundary
         * from overwriting (and later misbinding) the surviving boundary's
         * decision; regenerating the same boundary+seq overwrites only its
         * own entry. Entries are removed by {@link #publishCheckpoint} on
         * both success and failure.
         */
        private record PendingKey(long anchorSeq, String boundaryId) {}

        private final ConcurrentHashMap<PendingKey, PendingInventory> pendingInventoryByKey =
                new ConcurrentHashMap<>();

        private static List<ExternalWalStore.InventoryRecord> sortedByCanonicalLine(
                List<ExternalWalStore.InventoryRecord> records) {
            List<ExternalWalStore.InventoryRecord> sorted = new ArrayList<>(
                    Objects.requireNonNull(records, "inventory records"));
            sorted.sort((a, b) -> a.canonicalLine().compareTo(b.canonicalLine()));
            return List.copyOf(sorted);
        }

        private static List<String> canonicalLines(
                List<ExternalWalStore.InventoryRecord> records) {
            List<String> lines = new ArrayList<>(records.size());
            for (ExternalWalStore.InventoryRecord record : records) {
                lines.add(record.canonicalLine());
            }
            lines.sort(String::compareTo);
            return lines;
        }

        /** Whether this publisher captures production inventory (false = legacy baseline-only mode). */
        public boolean hasInventorySource() {
            return inventorySource != null;
        }

        /** Immutable records of the current baseline snapshot (empty at genesis / legacy seq-1). */
        public synchronized List<ExternalWalStore.InventoryRecord> baselineInventoryRecords() {
            return baselineRecords;
        }

        /** Number of built-but-unpublished pending inventory decisions (diagnostic/test seam). */
        public int pendingInventoryCount() {
            return pendingInventoryByKey.size();
        }

        /**
         * N-7: boundaryId -&gt; latest boundary phase, built once from the strict
         * WAL read in {@link #ensureInitialized()} (outside any DB transaction)
         * and updated on every successful {@link #publishCheckpoint}. A
         * {@code COMMITTED_BOUNDARY} entry is never downgraded by a later phase
         * for the same boundary, so {@link #isExternallyCommitted} is an O(1)
         * memory lookup that never re-scans the full WAL from disk — least of
         * all while the single-writer DB transaction is held.
         */
        private final ConcurrentHashMap<String, String> boundaryPhaseIndex = new ConcurrentHashMap<>();
        private volatile boolean boundaryIndexReady;

        private void indexBoundary(CanonicalStateDigest.AnchorCheckpoint checkpoint) {
            if (checkpoint == null || checkpoint.boundaryId() == null
                    || checkpoint.boundaryPhase() == null) {
                return;
            }
            boundaryPhaseIndex.merge(checkpoint.boundaryId(), checkpoint.boundaryPhase(),
                    (existing, incoming) -> "COMMITTED_BOUNDARY".equals(existing) ? existing : incoming);
        }

        /** Test/diagnostic snapshot of the in-memory boundary phase index. */
        public Map<String, String> boundaryPhaseIndexSnapshot() {
            return Map.copyOf(boundaryPhaseIndex);
        }

        public WalAnchorPublisher(
                ExternalWalStore walStore, AnchorPublishGate publishGate, RuntimeExecutionGate gate,
                Supplier<BlocksDatabase> databaseSupplier, ExternalEvidenceReader evidenceReader,
                String deploymentId, long controlEpoch, LongSupplier nowEpochMs) {
            this(walStore, publishGate, gate, databaseSupplier, evidenceReader,
                    deploymentId, controlEpoch, nowEpochMs, null, null);
        }

        /**
         * INIT_EMPTY form (B-233b BASELINE-INIT-EMPTY): a non-blank
         * {@code sealedRestoreSetId} is minted as the genesis restore-set id (checkpoint,
         * snapshot and prev-chain digest all use it); null/blank keeps the legacy
         * deployment-derived {@code rset-...} genesis id.
         */
        public WalAnchorPublisher(
                ExternalWalStore walStore, AnchorPublishGate publishGate, RuntimeExecutionGate gate,
                Supplier<BlocksDatabase> databaseSupplier, ExternalEvidenceReader evidenceReader,
                String deploymentId, long controlEpoch, LongSupplier nowEpochMs,
                String sealedRestoreSetId) {
            this(walStore, publishGate, gate, databaseSupplier, evidenceReader,
                    deploymentId, controlEpoch, nowEpochMs, sealedRestoreSetId, null);
        }

        /** Inventory-source form without a sealed restore-set id (null source = legacy mode). */
        public WalAnchorPublisher(
                ExternalWalStore walStore, AnchorPublishGate publishGate, RuntimeExecutionGate gate,
                Supplier<BlocksDatabase> databaseSupplier, ExternalEvidenceReader evidenceReader,
                String deploymentId, long controlEpoch, LongSupplier nowEpochMs,
                AnchorInventorySource inventorySource) {
            this(walStore, publishGate, gate, databaseSupplier, evidenceReader,
                    deploymentId, controlEpoch, nowEpochMs, null, inventorySource);
        }

        /**
         * Canonical full form (B-233b SEEDED-STORED-DRAFT-SNAPSHOT): when
         * {@code inventorySource} is non-null, every checkpoint captures the
         * current inventory over its own connection and issues a new
         * immutable snapshot whenever the records differ from the baseline;
         * when null, behavior is exactly the legacy baseline-only mode.
         */
        public WalAnchorPublisher(
                ExternalWalStore walStore, AnchorPublishGate publishGate, RuntimeExecutionGate gate,
                Supplier<BlocksDatabase> databaseSupplier, ExternalEvidenceReader evidenceReader,
                String deploymentId, long controlEpoch, LongSupplier nowEpochMs,
                String sealedRestoreSetId, AnchorInventorySource inventorySource) {
            this.walStore = Objects.requireNonNull(walStore, "walStore");
            this.publishGate = Objects.requireNonNull(publishGate, "publishGate");
            this.gate = Objects.requireNonNull(gate, "gate");
            this.databaseSupplier = Objects.requireNonNull(databaseSupplier, "databaseSupplier");
            this.evidenceReader = Objects.requireNonNull(evidenceReader, "evidenceReader");
            this.deploymentId = Objects.requireNonNull(deploymentId, "deploymentId");
            this.controlEpoch = controlEpoch;
            this.nowEpochMs = Objects.requireNonNull(nowEpochMs, "nowEpochMs");
            this.sealedRestoreSetId = sealedRestoreSetId;
            this.inventorySource = inventorySource;
        }

        public WalAnchorPublisher(
                ExternalWalStore walStore, RuntimeExecutionGate gate,
                Supplier<BlocksDatabase> databaseSupplier, ExternalEvidenceReader evidenceReader,
                String deploymentId, long controlEpoch, LongSupplier nowEpochMs) {
            this(walStore, new AnchorPublishGate(walStore, gate), gate, databaseSupplier,
                    evidenceReader, deploymentId, controlEpoch, nowEpochMs, null, null);
        }

        /** INIT_EMPTY convenience form delegating to the full constructor with the sealed id. */
        public WalAnchorPublisher(
                ExternalWalStore walStore, RuntimeExecutionGate gate,
                Supplier<BlocksDatabase> databaseSupplier, ExternalEvidenceReader evidenceReader,
                String deploymentId, long controlEpoch, LongSupplier nowEpochMs,
                String sealedRestoreSetId) {
            this(walStore, new AnchorPublishGate(walStore, gate), gate, databaseSupplier,
                    evidenceReader, deploymentId, controlEpoch, nowEpochMs, sealedRestoreSetId, null);
        }

        /** Inventory-source convenience form (null source = legacy mode). */
        public WalAnchorPublisher(
                ExternalWalStore walStore, RuntimeExecutionGate gate,
                Supplier<BlocksDatabase> databaseSupplier, ExternalEvidenceReader evidenceReader,
                String deploymentId, long controlEpoch, LongSupplier nowEpochMs,
                AnchorInventorySource inventorySource) {
            this(walStore, new AnchorPublishGate(walStore, gate), gate, databaseSupplier,
                    evidenceReader, deploymentId, controlEpoch, nowEpochMs, null, inventorySource);
        }

        /** INIT_EMPTY + inventory-source convenience form (null source = legacy mode). */
        public WalAnchorPublisher(
                ExternalWalStore walStore, RuntimeExecutionGate gate,
                Supplier<BlocksDatabase> databaseSupplier, ExternalEvidenceReader evidenceReader,
                String deploymentId, long controlEpoch, LongSupplier nowEpochMs,
                String sealedRestoreSetId, AnchorInventorySource inventorySource) {
            this(walStore, new AnchorPublishGate(walStore, gate), gate, databaseSupplier,
                    evidenceReader, deploymentId, controlEpoch, nowEpochMs,
                    sealedRestoreSetId, inventorySource);
        }

        /** Configured INIT_EMPTY sealed restore-set id, or empty in existing-history mode. */
        public java.util.Optional<String> sealedRestoreSetId() {
            return java.util.Optional.ofNullable(sealedRestoreSetId);
        }

        public ExternalWalStore walStore() {
            return walStore;
        }

        @Override
        public synchronized void ensureInitialized() {
            if (initialized) {
                return;
            }
            List<ExternalWalStore.WalEntry> entries;
            try {
                entries = walStore.readWalEntriesStrict();
            } catch (IOException ex) {
                gate.triggerHalt("ANCHOR_TAIL_UNREADABLE:" + ex.getMessage());
                throw new IllegalStateException("external WAL tail unreadable (fail-closed halt)", ex);
            }
            if (entries.isEmpty()) {
                genesis();
            } else {
                loadFromEntries(entries);
            }
            initialized = true;
        }

        private void loadFromEntries(List<ExternalWalStore.WalEntry> entries) {
            ExternalWalStore.WalEntry tail = entries.get(entries.size() - 1);
            long tailSeq = tail.checkpoint().anchorSeq();
            ExternalWalStore.WalEntry issuing = null;
            for (ExternalWalStore.WalEntry entry : entries) {
                if (entry.inventoryBaseAnchorSeq() == entry.checkpoint().anchorSeq()) {
                    issuing = entry;
                }
            }
            if (issuing == null) {
                gate.triggerHalt("ANCHOR_BASE_SNAPSHOT_MISSING");
                throw new IllegalStateException("no snapshot-issuing WAL row (fail-closed halt)");
            }
            Map<IndependentEvidenceArea, String> digests;
            List<ExternalWalStore.InventoryRecord> baseline;
            try {
                byte[] bytes = Files.readAllBytes(walStore.snapshotPath(issuing.checkpoint().anchorSeq()));
                String sha = Sha256.hex(Sha256.digest(bytes));
                if (!sha.equals(issuing.inventorySnapshotManifestSha256())) {
                    gate.triggerHalt("ANCHOR_BASE_SNAPSHOT_SHA_MISMATCH");
                    throw new IllegalStateException("base snapshot sha mismatch (fail-closed halt)");
                }
                baseline = ExternalWalStore.parseSnapshotBytes(bytes).records();
                digests = ExternalWalStore.computeDigests(baseline);
            } catch (IOException ex) {
                gate.triggerHalt("ANCHOR_BASE_SNAPSHOT_UNREADABLE:" + ex.getMessage());
                throw new IllegalStateException("base snapshot unreadable (fail-closed halt)", ex);
            }
            BlocksDatabase db = databaseSupplier.get();
            if (db != null) {
                long dbMax;
                try {
                    synchronized (db) {
                        try (PreparedStatement ps = db.connection().prepareStatement(
                                "SELECT COALESCE(MAX(anchor_seq), 0) FROM integrity_checkpoints");
                             ResultSet rs = ps.executeQuery()) {
                            dbMax = rs.next() ? rs.getLong(1) : 0L;
                        }
                    }
                } catch (SQLException ex) {
                    gate.triggerHalt("ANCHOR_LOCAL_TAIL_UNREADABLE:" + ex.getMessage());
                    throw new IllegalStateException("local checkpoint tail unreadable (fail-closed halt)", ex);
                }
                if (dbMax != tailSeq) {
                    gate.triggerHalt("ANCHOR_DB_WAL_TAIL_MISMATCH:db=" + dbMax + ":wal=" + tailSeq);
                    throw new IllegalStateException(
                            "local/WAL checkpoint tails diverge (db=" + dbMax + ", wal=" + tailSeq
                                    + "); fail-closed halt");
                }
            }
            this.lastSeq = tailSeq;
            this.prevChainDigest = tail.checkpoint().eventChainDigest();
            this.restoreSetId = tail.checkpoint().restoreSetId();
            this.restoreGen = tail.restoreGen();
            this.baseSeq = issuing.checkpoint().anchorSeq();
            this.baseManifestSha = issuing.inventorySnapshotManifestSha256();
            this.baselineDigests = digests;
            this.baselineRecords = List.copyOf(baseline);
            for (ExternalWalStore.WalEntry entry : entries) {
                indexBoundary(entry.checkpoint());
            }
            this.boundaryIndexReady = true;
        }

        private void genesis() {
            BlocksDatabase db = databaseSupplier.get();
            if (db == null) {
                throw new IllegalStateException("anchor genesis requires the promoted blocks DB");
            }
            String specified = sealedRestoreSetId == null ? null : sealedRestoreSetId.strip();
            String rset = specified != null && !specified.isEmpty()
                    ? specified
                    : "rset-" + deploymentId.replaceAll("[^A-Za-z0-9_-]", "-");
            AtomicReference<CanonicalStateDigest.AnchorCheckpoint> ref = new AtomicReference<>();
            try {
                db.inImmediateTransactionVoid(conn -> {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT COUNT(*) FROM integrity_checkpoints");
                         ResultSet rs = ps.executeQuery()) {
                        if (rs.next() && rs.getLong(1) > 0) {
                            throw new IllegalStateException(
                                    "local checkpoints exist without an external WAL (fail-closed halt)");
                        }
                    }
                    String canonical = CanonicalStateDigest.computeCanonicalStateDigest(conn);
                    var cp = buildCheckpoint(1L, "init:" + rset, 1L, "INIT_EMPTY", null, "INIT", rset,
                            CanonicalStateDigest.genesisChainDigest(deploymentId, rset), canonical,
                            ExternalWalStore.computeDigests(List.of()), rset);
                    insertCheckpoint(conn, cp);
                    ref.set(cp);
                });
            } catch (SQLException ex) {
                gate.triggerHalt("ANCHOR_GENESIS_TX_FAILED:" + ex.getMessage());
                throw new IllegalStateException("genesis checkpoint transaction failed", ex);
            }
            var cp = ref.get();
            EffectLaunchPermit permit = grantPublishPermit(cp.boundaryId(), "INIT_EMPTY", "INIT");
            if (permit == null) {
                gate.triggerHalt("ANCHOR_GENESIS_PERMIT_REFUSED");
                throw new IllegalStateException("genesis permit refused: gate not OPEN (fail-closed)");
            }
            var snapshot = new ExternalWalStore.InventorySnapshot(1L, rset, 0L, List.of());
            // N-9: pre-capture the real observed generation (lock-out) instead
            // of hardcoding 0L — the four independent areas observe unrelated
            // real generations, so only the value captured here can match the
            // publish-time re-capture unless an area drifts in between.
            var preCapture = evidenceReader.capture(
                    new ExternalEvidenceReader.EvidenceRequest(cp.boundaryId(), 0L, 0L, 0L));
            if (preCapture == null || !preCapture.allReadable()) {
                gate.triggerHalt("ANCHOR_GENESIS_EVIDENCE_UNREADABLE");
                throw new IllegalStateException(
                        "genesis evidence unreadable on pre-capture (fail-closed halt)");
            }
            long expectedGen = preCapture.targetObservedGen();
            var command = AnchorPublishGate.PublishCommand.builder(
                    evidenceReader,
                    new ExternalEvidenceReader.EvidenceRequest(cp.boundaryId(), 0L, 0L, expectedGen), permit)
                    .purpose(RuntimeExecutionGate.LinearizePurpose.SAME_BOUNDARY_TERMINAL)
                    .expectedTargetObservedGen(expectedGen)
                    .expectedUnresolvedIds(Set.of())
                    .checkpointFactory(evidence -> cp)
                    .inventoryBaseAnchorSeq(1L)
                    .snapshotFactory(evidence -> snapshot)
                    .deltaFactory(evidence -> "")
                    .build();
            var result = publishGate.publishWithEvidence(command);
            if (result.status() != AnchorPublishGate.PublishStatus.ANCHOR_COMMIT_PROVED) {
                gate.triggerHalt("ANCHOR_GENESIS_PUBLISH_FAILED:" + result.status());
                throw new IllegalStateException("genesis anchor publish failed: " + result.detail());
            }
            this.lastSeq = 1L;
            this.prevChainDigest = cp.eventChainDigest();
            this.restoreSetId = rset;
            this.restoreGen = 0L;
            this.baseSeq = 1L;
            this.baseManifestSha = ExternalWalStore.snapshotManifestSha256(snapshot);
            this.baselineDigests = ExternalWalStore.computeDigests(List.of());
            this.baselineRecords = List.of();
            indexBoundary(cp);
            this.boundaryIndexReady = true;
        }

        @Override
        public EffectLaunchPermit grantPublishPermit(String boundaryId, String phase, String domain) {
            return gate.grantPermit(boundaryId, phase + "_PUBLISH", domain,
                    EffectLaunchPermit.PathKind.LINEARIZABLE_LOCAL, boundaryId, true).orElse(null);
        }

        @Override
        public CanonicalStateDigest.AnchorCheckpoint nextCheckpoint(
                Connection connection, String boundaryId, long stepSeq, String phase,
                String outcome, String domain, String refId) throws SQLException {
            if (inventorySource == null) {
                // Legacy mode (byte-compatible): baseline snapshot digests only,
                // never capture inventory and never issue a new snapshot.
                String rset;
                String prev;
                Map<IndependentEvidenceArea, String> digests;
                synchronized (this) {
                    ensureInitialized();
                    rset = restoreSetId;
                    prev = prevChainDigest;
                    digests = baselineDigests;
                }
                long seq;
                synchronized (this) {
                    seq = lastSeq + 1L;
                }
                String canonical = CanonicalStateDigest.computeCanonicalStateDigest(connection);
                return buildCheckpoint(seq, boundaryId, stepSeq, phase, outcome, domain, refId,
                        prev, canonical, digests, rset);
            }
            // Inventory-source mode: seq allocation, the same-connection capture,
            // the baseline comparison and the pending decision are one atomic
            // step under the publisher monitor (publishCheckpoint is
            // synchronized on the same monitor), so no concurrent publish can
            // move the baseline between capture and decision.
            synchronized (this) {
                ensureInitialized();
                long seq = lastSeq + 1L;
                List<ExternalWalStore.InventoryRecord> captured;
                try {
                    captured = inventorySource.capture(connection);
                } catch (IOException ex) {
                    gate.triggerHalt("ANCHOR_INVENTORY_CAPTURE_FAILED:" + ex.getMessage());
                    throw new SQLException(
                            "anchor inventory capture failed (fail-closed halt)", ex);
                } catch (SQLException ex) {
                    gate.triggerHalt("ANCHOR_INVENTORY_CAPTURE_FAILED:" + ex.getMessage());
                    throw ex;
                } catch (RuntimeException ex) {
                    gate.triggerHalt("ANCHOR_INVENTORY_CAPTURE_FAILED:" + ex.getMessage());
                    throw ex;
                }
                Objects.requireNonNull(captured, "inventorySource returned null records");
                List<ExternalWalStore.InventoryRecord> records = sortedByCanonicalLine(captured);
                Map<IndependentEvidenceArea, String> digests;
                try {
                    digests = ExternalWalStore.computeDigests(records);
                } catch (RuntimeException ex) {
                    gate.triggerHalt("ANCHOR_INVENTORY_DIGEST_FAILED:" + ex.getMessage());
                    throw ex;
                }
                boolean issuing = !canonicalLines(records).equals(canonicalLines(baselineRecords));
                String canonical = CanonicalStateDigest.computeCanonicalStateDigest(connection);
                var checkpoint = buildCheckpoint(seq, boundaryId, stepSeq, phase, outcome, domain,
                        refId, prevChainDigest, canonical, digests, restoreSetId);
                pendingInventoryByKey.put(
                        new PendingKey(checkpoint.anchorSeq(), checkpoint.boundaryId()),
                        new PendingInventory(issuing, records, digests));
                return checkpoint;
            }
        }

        @Override
        public synchronized long publishCheckpoint(
                CanonicalStateDigest.AnchorCheckpoint checkpoint, EffectLaunchPermit permit) {
            Objects.requireNonNull(checkpoint, "checkpoint");
            Objects.requireNonNull(permit, "permit");
            ensureInitialized();
            PendingKey pendingKey = new PendingKey(checkpoint.anchorSeq(), checkpoint.boundaryId());
            PendingInventory pending = inventorySource == null
                    ? null : pendingInventoryByKey.get(pendingKey);
            if (inventorySource != null && pending == null) {
                // Inventory mode proves a checkpoint only through the decision
                // recorded by nextCheckpoint for its (seq, boundaryId): without
                // one there is no captured record set to bind the checkpoint
                // digests to.
                gate.triggerHalt("ANCHOR_INVENTORY_PENDING_MISSING:" + checkpoint.boundaryId());
                throw new IllegalStateException("no pending inventory decision for anchor seq "
                        + checkpoint.anchorSeq() + " boundary " + checkpoint.boundaryId()
                        + " (fail-closed halt)");
            }
            try {
                long baseAtPublish = lastSeq;
                long genAtPublish = restoreGen;
                String rsetAtPublish = restoreSetId;
                long base = baseSeq;
                String manifest = baseManifestSha;
                boolean issuing = pending != null && pending.issuing();
                // N-9: pre-capture the real observed generation (lock-out) instead
                // of hardcoding 0L: if any independent area drifts between this
                // capture and the publish gate's re-capture, the generation CAS
                // mismatches and the publish below is refused (halted here).
                var preCapture = evidenceReader.capture(
                        new ExternalEvidenceReader.EvidenceRequest(
                                checkpoint.boundaryId(), baseAtPublish, genAtPublish, 0L));
                if (preCapture == null || !preCapture.allReadable()) {
                    gate.triggerHalt("ANCHOR_PUBLISH_EVIDENCE_UNREADABLE:" + checkpoint.boundaryId());
                    throw new IllegalStateException("anchor publish evidence unreadable on pre-capture"
                            + " for boundary " + checkpoint.boundaryId() + " (fail-closed halt)");
                }
                long expectedGen = preCapture.targetObservedGen();
                var builder = AnchorPublishGate.PublishCommand.builder(
                        evidenceReader,
                        new ExternalEvidenceReader.EvidenceRequest(
                                checkpoint.boundaryId(), baseAtPublish, genAtPublish, expectedGen), permit)
                        .purpose(RuntimeExecutionGate.LinearizePurpose.SAME_BOUNDARY_TERMINAL)
                        .expectedTargetObservedGen(expectedGen)
                        .expectedUnresolvedIds(Set.of())
                        .checkpointFactory(evidence -> checkpoint)
                        .deltaFactory(evidence -> "");
                ExternalWalStore.InventorySnapshot issuingSnapshot = null;
                if (issuing) {
                    // Snapshot-issuing row: the production ExternalWalStore
                    // writes the immutable snapshot FIRST, validates the
                    // checkpoint digests against these records, then appends
                    // WAL + mirror. The delta stays empty (snapshot = baseline).
                    issuingSnapshot = new ExternalWalStore.InventorySnapshot(
                            checkpoint.anchorSeq(), rsetAtPublish, genAtPublish, pending.records());
                    final ExternalWalStore.InventorySnapshot snapshot = issuingSnapshot;
                    builder.inventoryBaseAnchorSeq(checkpoint.anchorSeq())
                            .inventorySnapshotManifestSha256(null)
                            .snapshotFactory(evidence -> snapshot);
                } else {
                    // Non-issuing row (legacy mode and unchanged inventory):
                    // reference the existing baseline snapshot, no new snapshot.
                    builder.inventoryBaseAnchorSeq(base)
                            .inventorySnapshotManifestSha256(manifest);
                }
                var result = publishGate.publishWithEvidence(builder.build());
                if (result.status() != AnchorPublishGate.PublishStatus.ANCHOR_COMMIT_PROVED) {
                    gate.triggerHalt("ANCHOR_PUBLISH_FAILED:" + checkpoint.boundaryId()
                            + ":" + result.status());
                    throw new IllegalStateException("anchor publish failed for boundary "
                            + checkpoint.boundaryId() + ": " + result.detail());
                }
                // Only a proved publish moves the baseline: seq/manifest,
                // retained records and digests now describe the new snapshot.
                if (issuing) {
                    this.baseSeq = checkpoint.anchorSeq();
                    this.baseManifestSha =
                            ExternalWalStore.snapshotManifestSha256(issuingSnapshot);
                    this.baselineRecords = pending.records();
                    this.baselineDigests = pending.digests();
                }
                this.lastSeq = checkpoint.anchorSeq();
                this.prevChainDigest = checkpoint.eventChainDigest();
                indexBoundary(checkpoint);
                this.boundaryIndexReady = true;
                return result.anchorSeq();
            } finally {
                if (pending != null) {
                    pendingInventoryByKey.remove(pendingKey, pending);
                }
            }
        }

        /**
         * N-7: O(1) memory-index lookup — never a full WAL disk scan. The index
         * is built once by {@link #ensureInitialized()} (the only full strict
         * read, outside any DB transaction) and kept current by every
         * successful {@link #publishCheckpoint}. If the index was never built
         * (publisher used before initialization), initialization runs here —
         * callers that already hold a transaction must initialize first
         * ({@code anchoredTx} does); a failed initialization answers false:
         * unproved is never proved.
         */
        @Override
        public boolean isExternallyCommitted(String boundaryId) {
            if (boundaryId == null || boundaryId.isBlank()) {
                return false;
            }
            if (!boundaryIndexReady) {
                try {
                    ensureInitialized();
                } catch (RuntimeException ex) {
                    return false;
                }
            }
            return "COMMITTED_BOUNDARY".equals(boundaryPhaseIndex.get(boundaryId));
        }

        private CanonicalStateDigest.AnchorCheckpoint buildCheckpoint(
                long seq, String boundaryId, long stepSeq, String phase, String outcome,
                String domain, String refId, String prev, String canonical,
                Map<IndependentEvidenceArea, String> digests, String rset) {
            var raw = new CanonicalStateDigest.AnchorCheckpoint(
                    seq, seq, boundaryId, stepSeq, phase, outcome, domain, refId,
                    deploymentId, controlEpoch, rset, null, null, null, null,
                    1L, canonical, "0".repeat(64), prev,
                    digests.get(IndependentEvidenceArea.CORE),
                    digests.get(IndependentEvidenceArea.WORLD),
                    digests.get(IndependentEvidenceArea.PLAYERS),
                    digests.get(IndependentEvidenceArea.GATEWAY),
                    nowEpochMs.getAsLong());
            return ExternalWalStore.withEventChainDigest(raw);
        }
    }

    private final Supplier<BlocksDatabase> databaseSupplier;
    private final DraftLifecycleService draftService;
    private final OrderQuoteService quoteService;
    private final BlockLogicalDeleteService deleteService;
    private final BlockScriptPolicyValidator scriptValidator;
    private final ImmutableCustomBlockService customBlockService;
    private final BlocksWireRouter.OutboundSink sink;
    private final GenerationDispatchPort generationPort;
    private final ClaimPort claimPort;
    private final SinkSettlementService sinkSettlementService;
    private final RuntimeExecutionGate executionGate;
    private final Supplier<Path> gatewayBlocksRootSupplier;
    private final EligibilityRefreshPort eligibilityRefreshPort;
    private final String deploymentId;
    private final long controlEpoch;
    private final LongSupplier nowEpochMs;
    private final AnchorPublishPort anchorPort;
    private final GatewayTextureClient gatewayClient;
    private final java.util.concurrent.atomic.AtomicLong stepSequence = new java.util.concurrent.atomic.AtomicLong(0L);
    /** Per-instance run tag (Round 7): boundary ids stay unique across restarts even if the numeric step sequence rewinds. */
    private final String runTag = UUID.randomUUID().toString().replace("-", "").substring(0, 24);
    private final AtomicBoolean stepSequenceSeeded = new AtomicBoolean(false);

    public DbStudioActionPort(
            Supplier<BlocksDatabase> databaseSupplier,
            DraftLifecycleService draftService,
            OrderQuoteService quoteService,
            BlockLogicalDeleteService deleteService,
            BlockScriptPolicyValidator scriptValidator,
            ImmutableCustomBlockService customBlockService,
            BlocksWireRouter.OutboundSink sink,
            GenerationDispatchPort generationPort,
            ClaimPort claimPort,
            SinkSettlementService sinkSettlementService,
            RuntimeExecutionGate executionGate,
            Supplier<Path> gatewayBlocksRootSupplier,
            EligibilityRefreshPort eligibilityRefreshPort,
            String deploymentId, long controlEpoch, LongSupplier nowEpochMs,
            AnchorPublishPort anchorPort, GatewayTextureClient gatewayClient) {
        this.databaseSupplier = Objects.requireNonNull(databaseSupplier, "databaseSupplier");
        this.draftService = Objects.requireNonNull(draftService, "draftService");
        this.quoteService = Objects.requireNonNull(quoteService, "quoteService");
        this.deleteService = Objects.requireNonNull(deleteService, "deleteService");
        this.scriptValidator = Objects.requireNonNull(scriptValidator, "scriptValidator");
        this.customBlockService = Objects.requireNonNull(customBlockService, "customBlockService");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.generationPort = generationPort;
        // Claim, SINK settlement and projection refresh are mandatory wiring:
        // confirmed orders must never dead-end at CREATED / claimPort=null.
        this.claimPort = Objects.requireNonNull(claimPort, "claimPort");
        this.sinkSettlementService = Objects.requireNonNull(sinkSettlementService, "sinkSettlementService");
        this.executionGate = Objects.requireNonNull(executionGate, "executionGate");
        this.gatewayBlocksRootSupplier =
                Objects.requireNonNull(gatewayBlocksRootSupplier, "gatewayBlocksRootSupplier");
        this.eligibilityRefreshPort =
                Objects.requireNonNull(eligibilityRefreshPort, "eligibilityRefreshPort");
        this.deploymentId = Objects.requireNonNull(deploymentId, "deploymentId");
        this.controlEpoch = controlEpoch;
        this.nowEpochMs = Objects.requireNonNull(nowEpochMs, "nowEpochMs");
        // Anchor publication and the Gateway world-PUT client are mandatory
        // wiring: a durable mutation without its checkpoint/WAL row, or a
        // REGISTER_PAID settlement without the ever_put-recorded PUT, must
        // never be configured away.
        this.anchorPort = Objects.requireNonNull(anchorPort, "anchorPort");
        this.gatewayClient = Objects.requireNonNull(gatewayClient, "gatewayClient");
    }

    public AnchorPublishPort anchorPort() {
        return anchorPort;
    }

    /** P2-8 guard: mutations are admitted only while the single gate is OPEN. */
    private void requireGateOpen() {
        if (executionGate.state() != GateState.OPEN) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
    }

    private record AnchorSpec(String phase, long stepSeq, String outcome) {}

    private static AnchorSpec localCommit() {
        return new AnchorSpec("LOCAL_COMMIT", 1L, "COMMITTED");
    }

    /**
     * One anchored durable boundary: gate-OPEN check + publish permit first,
     * mutation + checkpoint INSERT in one transaction, then the external WAL
     * publish through {@link AnchorPublishPort} (fail-closed halt on failure).
     * The publish permit is granted before the transaction so a HALT/DRAINING
     * race can never leave a committed local row without its anchor attempt.
     */
    private <T> T anchoredTx(
            String boundaryId, String domain, String refId,
            Function<T, AnchorSpec> specFn, Predicate<T> publishWhen,
            Function<T, EffectLaunchPermit> permitFn, TxWork<T> work) {
        requireGateOpen();
        anchorPort.ensureInitialized();
        EffectLaunchPermit freshPermit = anchorPort.grantPublishPermit(boundaryId, domain, domain);
        if (freshPermit == null) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        AtomicReference<CanonicalStateDigest.AnchorCheckpoint> cpRef = new AtomicReference<>();
        AtomicReference<EffectLaunchPermit> usedPermit = new AtomicReference<>();
        T result;
        try {
            result = inTx(conn -> {
                T r = work.run(conn);
                if (publishWhen.test(r)) {
                    AnchorSpec spec = specFn.apply(r);
                    var cp = anchorPort.nextCheckpoint(conn, boundaryId, spec.stepSeq(),
                            spec.phase(), spec.outcome(), domain, refId);
                    insertCheckpoint(conn, cp);
                    cpRef.set(cp);
                }
                return r;
            });
        } catch (RuntimeException ex) {
            retireUnusedPublishPermit(freshPermit);
            throw ex;
        }
        var cp = cpRef.get();
        if (cp != null) {
            EffectLaunchPermit permit = permitFn.apply(result);
            if (permit == null) {
                permit = freshPermit;
            }
            usedPermit.set(permit);
            anchorPort.publishCheckpoint(cp, permit);
        }
        if (usedPermit.get() != freshPermit) {
            retireUnusedPublishPermit(freshPermit);
        }
        return result;
    }

    /**
     * Retires a never-started publish permit instead of merely withdrawing it:
     * withdrawal alone leaves the permit in the gate's live registry
     * ({@code livePermitCount()} leak, N-6), while a FAILED_PRE_HANDOFF
     * retirement removes it. Falls back to withdrawal when retirement is
     * impossible (e.g. the gate already HALTED inside the failed work).
     */
    private void retireUnusedPublishPermit(EffectLaunchPermit freshPermit) {
        if (freshPermit == null || freshPermit.isRetired()
                || freshPermit.retiredOutcome() != null) {
            return;
        }
        if (executionGate.retire(freshPermit,
                RuntimeExecutionGate.PermitOutcome.FAILED_PRE_HANDOFF, 0L, null)
                != RuntimeExecutionGate.RetireResult.RETIRED) {
            executionGate.withdrawUnused(freshPermit);
        }
    }

    private <T> T anchoredTx(
            String boundaryId, String domain, String refId,
            Function<T, AnchorSpec> specFn, TxWork<T> work) {
        return anchoredTx(boundaryId, domain, refId, specFn, r -> true, r -> null, work);
    }

    private void anchoredTxVoid(
            String boundaryId, String domain, String refId, AnchorSpec spec, TxWork<?> work) {
        anchoredTx(boundaryId, domain, refId, r -> spec, conn -> {
            work.run(conn);
            return null;
        });
    }

    // ------------------------------------------------------------------ V2

    @Override
    public void handleV2(String playerUuid, BlockStudioActionsV2.Action action) {
        Objects.requireNonNull(action, "action");
        if (action instanceof BlockStudioActionsV2.CreateDraftAction a) {
            createDraft(playerUuid, a);
        } else if (action instanceof BlockStudioActionsV2.UpdateDraftScriptAction a) {
            updateScript(playerUuid, a);
        } else if (action instanceof BlockStudioActionsV2.UndoDraftAction a) {
            undoRedo(playerUuid, a.requestId(), a.draftId(), a.baseRev(), a.processingGen(), -1);
        } else if (action instanceof BlockStudioActionsV2.RedoDraftAction a) {
            undoRedo(playerUuid, a.requestId(), a.draftId(), a.baseRev(), a.processingGen(), +1);
        } else if (action instanceof BlockStudioActionsV2.DiscardDraftAction a) {
            discard(playerUuid, a);
        } else if (action instanceof BlockStudioActionsV2.RequestQuoteAction a) {
            requestQuote(playerUuid, a);
        } else if (action instanceof BlockStudioActionsV2.ConfirmOrderAction a) {
            confirmOrder(playerUuid, a);
        } else if (action instanceof BlockStudioActionsV2.ClaimOrderAction a) {
            claim(playerUuid, a);
        } else if (action instanceof BlockStudioActionsV2.PublishBlockAction a) {
            publishTrio(playerUuid, a.blockDefId(), a.baseRev(), "PRIVATE", "PUBLIC", a.priceMinor(), true);
        } else if (action instanceof BlockStudioActionsV2.UnpublishBlockAction a) {
            publishTrio(playerUuid, a.blockDefId(), a.baseRev(), "PUBLIC", "PRIVATE", null, false);
        } else if (action instanceof BlockStudioActionsV2.SetPublicPriceAction a) {
            setPrice(playerUuid, a);
        } else if (action instanceof BlockStudioActionsV2.DeleteBlockAction a) {
            generalDelete(playerUuid, a);
        } else if (action instanceof BlockStudioActionsV2.GenerateV2Action a) {
            generate(playerUuid, a);
        } else if (action instanceof BlockStudioActionsV2.EditRegionV2Action a) {
            editRegion(playerUuid, a);
        } else if (action instanceof BlockStudioActionsV2.CancelV2Action a) {
            cancelV2(playerUuid, a);
        } else {
            // client_hello/chunk_sync_ack/resync/token_refresh are router-owned and never reach here.
            throw new IllegalStateException("action is router-owned: " + action.action());
        }
    }

    // ------------------------------------------------------------------ legacy

    @Override
    public void handleLegacy(String playerUuid, BlockWireMessages.StudioActionMessage action) {
        Objects.requireNonNull(action, "action");
        switch (action.action()) {
            case "open_studio", "list_catalog", "list_public", "next_page", "prev_page" -> catalogPage(playerUuid, action);
            case "select_block" -> { /* read-only selection hint: no durable state, no frame owed */ }
            case "generate" -> legacyGenerate(playerUuid, action);
            case "edit_region" -> legacyEditRegion(playerUuid, action);
            case "cancel" -> legacyCancel(playerUuid, action);
            case "buy_block" -> throw new OrderRejectedException(
                    CustomBlockErrorCode.FORBIDDEN,
                    StudioErrorDetail.PAID_CATALOG_HOLD_DISABLED_UNPROVED.name());
            case "delist" -> throw new OrderRejectedException(
                    CustomBlockErrorCode.FORBIDDEN,
                    StudioErrorDetail.OPERATION_CLOSED_FAIL_CLOSED.name());
            default -> throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
    }

    // ------------------------------------------------------------------ draft ops

    private void createDraft(String playerUuid, BlockStudioActionsV2.CreateDraftAction a) {
        requireGateOpen();
        String draftId = truncate(
                ("draft-" + a.requestId()).toLowerCase(java.util.Locale.ROOT), 64);
        String physicsJson = physicsJson(a.physics());
        DraftLifecycleService.DraftRow row = anchoredTx(
                "draft-new:" + draftId + ":" + nextStepTag(), "DRAFT_LIFECYCLE", draftId,
                r -> localCommit(),
                conn -> draftService.createDraft(conn,
                        new DraftLifecycleService.CreateCommand(
                                draftId, playerUuid, a.displayName(), a.resolutionEdge(), physicsJson, nowSec())));
        sendDraftState(playerUuid, a.requestId(), row);
    }

    private void updateScript(String playerUuid, BlockStudioActionsV2.UpdateDraftScriptAction a) {
        DraftLifecycleService.DraftRow current = inTx(conn -> draftService.findDraft(conn, a.draftId()))
                .orElseThrow(() -> new OrderRejectedException(CustomBlockErrorCode.DRAFT_NOT_FOUND, null));
        BlockPhysicsSpec physics = parsePhysicsSpec(current.physicsJson());
        var verdict = scriptValidator.validate(a.script(), physics);
        if (!verdict.valid()) {
            throw new OrderRejectedException(
                    verdict.errorCode() == null ? CustomBlockErrorCode.SCRIPT_INVALID : verdict.errorCode(),
                    verdict.detail());
        }
        String scriptJson = canonicalScriptJson(a.script());
        DraftLifecycleService.DraftRow row = anchoredTx(
                "draft-edit:" + a.draftId() + ":" + a.processingGen() + ":" + nextStepTag(),
                "DRAFT_LIFECYCLE", a.draftId(), r -> localCommit(),
                conn -> draftService.updateScript(conn,
                        new DraftLifecycleService.UpdateScriptCommand(
                                a.draftId(), playerUuid, a.baseRev(), a.processingGen(), scriptJson, nowSec())));
        sink.send(playerUuid, BlockWireChannel.STUDIO_S2C, BlockWireMessagesV2.encodeScriptValidation(
                new BlockWireMessagesV2.ScriptValidationMessage(
                        a.requestId(), a.draftId(), a.baseRev(), row.processingGen(),
                        true, row.scriptJson() == null, List.of())));
        sendDraftState(playerUuid, a.requestId(), row);
    }

    private void discard(String playerUuid, BlockStudioActionsV2.DiscardDraftAction a) {
        DraftLifecycleService.DraftRow row = anchoredTx(
                "draft-close:" + a.draftId() + ":" + nextStepTag(), "DRAFT_LIFECYCLE", a.draftId(),
                r -> localCommit(),
                conn -> draftService.discardDraft(conn,
                        new DraftLifecycleService.DiscardCommand(
                                a.draftId(), playerUuid, a.baseRev(), a.processingGen(), nowSec())));
        sendDraftState(playerUuid, a.requestId(), row);
    }

    /**
     * Undo/redo moves only the display pointer inside {@code history_json}
     * (format {@code {"items":[sha,...],"pointer":n}}; a bare legacy array is
     * read with the pointer at {@code display_rev}) and increments
     * {@code processing_gen} monotonically. Expiry is never extended.
     */
    private void undoRedo(
            String playerUuid, String requestId, String draftId,
            long baseRev, long processingGen, int direction) {
        DraftLifecycleService.DraftRow result = anchoredTx(
                "draft-undoredo:" + draftId + ":" + nextStepTag(), "DRAFT_LIFECYCLE", draftId,
                r -> localCommit(), conn -> {
            DraftLifecycleService.DraftRow row = draftService.findDraft(conn, draftId)
                    .orElseThrow(() -> new OrderRejectedException(CustomBlockErrorCode.DRAFT_NOT_FOUND, null));
            if (!row.ownerUuid().equals(playerUuid)) {
                throw new OrderRejectedException(CustomBlockErrorCode.FORBIDDEN, null);
            }
            if ("cancelled".equals(row.status()) || "expired".equals(row.status())) {
                throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
            }
            if (row.expiresEpochSec() <= nowSec()) {
                throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_EXPIRED, null);
            }
            if (row.displayRev() != baseRev || row.processingGen() != processingGen) {
                throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
            }
            History history = parseHistory(row.historyJson(), row.displayRev());
            int pointer = history.pointer() + direction;
            if (pointer < 0 || pointer >= history.items().size()) {
                throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
            }
            String currentSha = history.items().get(pointer);
            String encoded = encodeHistory(history.items(), pointer);
            int updated;
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE block_drafts SET history_json = ?, display_rev = ?,"
                            + " processing_gen = processing_gen + 1, current_sha256 = ?, updated_epoch_sec = ?"
                            + " WHERE draft_id = ? AND display_rev = ? AND processing_gen = ?")) {
                ps.setString(1, encoded);
                ps.setLong(2, pointer);
                ps.setString(3, currentSha);
                ps.setLong(4, nowSec());
                ps.setString(5, draftId);
                ps.setLong(6, baseRev);
                ps.setLong(7, processingGen);
                updated = ps.executeUpdate();
            }
            if (updated != 1) {
                throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
            }
            return draftService.findDraft(conn, draftId).orElseThrow();
        });
        sendDraftState(playerUuid, requestId, result);
    }

    private record History(List<String> items, int pointer) {}

    private static History parseHistory(String historyJson, long displayRev) {
        if (historyJson == null || historyJson.isBlank()) {
            return new History(List.of(), -1);
        }
        Object parsed;
        try {
            parsed = BlockWireProtocol.parseStrictJson(historyJson);
        } catch (RuntimeException ex) {
            return new History(List.of(), -1);
        }
        if (parsed instanceof List<?> list) {
            List<String> items = stringItems(list);
            int pointer = items.isEmpty() ? -1 : (int) Math.min(displayRev, items.size() - 1L);
            return new History(items, pointer);
        }
        if (parsed instanceof Map<?, ?> map && map.get("items") instanceof List<?> list) {
            List<String> items = stringItems(list);
            long pointerRaw = map.get("pointer") instanceof Long n ? n : -1L;
            int pointer = pointerRaw < Integer.MIN_VALUE || pointerRaw > Integer.MAX_VALUE
                    ? -1 : (int) pointerRaw;
            return new History(items, pointer);
        }
        return new History(List.of(), -1);
    }

    private static List<String> stringItems(List<?> list) {
        List<String> items = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof String s) {
                items.add(s);
            }
        }
        return List.copyOf(items);
    }

    private static String encodeHistory(List<String> items, int pointer) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("items", new ArrayList<>(items));
        map.put("pointer", (long) pointer);
        return CanonicalJson.encode(map);
    }

    // ------------------------------------------------------------------ quote / confirm / claim

    private void requestQuote(String playerUuid, BlockStudioActionsV2.RequestQuoteAction a) {
        String quoteId = truncate("q-" + a.requestId(), 64);
        // Optimistic concurrency is enforced inside the same transaction as
        // quote creation, before any terms are computed: REGISTER_PAID pins
        // (displayRev, processingGen) of the draft, every other kind pins
        // the definition revision. A stale base refuses with no quote row.
        OrderQuoteService.QuoteResult quote = anchoredTx(
                "quote:" + quoteId + ":" + nextStepTag(), "QUOTE_ORDER", quoteId,
                r -> localCommit(), conn -> {
            enforceQuoteBaseRevision(conn, playerUuid, a);
            return quoteService.createQuote(conn,
                    new OrderQuoteService.CreateQuoteCommand(
                            quoteId, playerUuid, a.orderKind(), a.draftId(), plannedTargetDefId(a),
                            nowSec() + 300L, nowSec()));
        });
        sink.send(playerUuid, BlockWireChannel.STUDIO_S2C, BlockWireMessagesV2.encodeOrderQuote(
                new BlockWireMessagesV2.OrderQuoteMessage(
                        a.requestId(), quote.quoteId(), quote.orderKind(), quote.targetBlockDefId(),
                        quote.expectedRevision(), quote.quantity(), quote.amountMinor(),
                        quote.currencyId(), quote.baseMaterialKey(), quote.baseMaterialCount(),
                        quote.deliveryMode(), quote.expiresEpochSec(), quote.termsFingerprint())));
    }

    /**
     * Planned definition id for a REGISTER_PAID quote: the wire action carries
     * no blockDefId for this kind, so the studio derives the reserved planned
     * id deterministically from the draft id ({@code blk-<sha256(draftId)[0..24]>},
     * unique per draft and within the 48-byte def-id budget).
     */
    private static String plannedTargetDefId(BlockStudioActionsV2.RequestQuoteAction a) {
        if (a.orderKind() == dev.fugu.contracts.blocks.BlockOrderKind.REGISTER_PAID) {
            return "blk-" + Sha256.hexOfUtf8(a.draftId()).substring(0, 24);
        }
        return a.blockDefId();
    }

    private void enforceQuoteBaseRevision(
            Connection conn, String playerUuid, BlockStudioActionsV2.RequestQuoteAction a)
            throws SQLException {
        if (a.orderKind() == dev.fugu.contracts.blocks.BlockOrderKind.REGISTER_PAID) {
            DraftLifecycleService.DraftRow draft = draftService.findDraft(conn, a.draftId())
                    .orElseThrow(() -> new OrderRejectedException(CustomBlockErrorCode.DRAFT_NOT_FOUND, null));
            if (draft.displayRev() != a.baseRev()
                    || a.processingGen() == null
                    || draft.processingGen() != a.processingGen()) {
                throw new OrderRejectedException(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, null);
            }
            return;
        }
        long revision;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT revision FROM block_defs WHERE block_def_id = ?")) {
            ps.setString(1, a.blockDefId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_NOT_FOUND, null);
                }
                revision = rs.getLong(1);
            }
        }
        if (revision != a.baseRev()) {
            throw new OrderRejectedException(CustomBlockErrorCode.TRANSFER_REVISION_CONFLICT,
                    StudioErrorDetail.REQUOTE_REQUIRED.name());
        }
    }

    private record OrderSnapshot(
            String orderId, String orderKind, String orderStatus, String buyerUuid,
            long amountMinor, String immutableTermsJson) {}

    private void confirmOrder(String playerUuid, BlockStudioActionsV2.ConfirmOrderAction a) {
        String orderId = truncate("o-" + a.requestId(), 64);
        OrderQuoteService.OrderResult result = anchoredTx(
                "ord-new:" + orderId + ":" + nextStepTag(), "QUOTE_ORDER", orderId,
                r -> localCommit(),
                conn -> quoteService.confirmOrder(conn,
                        new OrderQuoteService.ConfirmOrderCommand(
                                orderId, a.quoteId(), playerUuid, a.requestId(), a.termsFingerprint(),
                                "CONFIRM_ORDER", deploymentId, controlEpoch, nowSec())));
        String finalStatus = result.status().name();
        OrderSnapshot snapshot = readOrderSnapshot(result.orderId());
        boolean paidKind = "REGISTER_PAID".equals(snapshot.orderKind())
                || "MASS_PRODUCE_COIN".equals(snapshot.orderKind());
        if (paidKind && "CREATED".equals(snapshot.orderStatus())) {
            // Fresh (or replayed-still-CREATED) paid order: settle through the
            // real SINK flow now — prepare, handoff+dispatch off-transaction,
            // classify/finalize — instead of dead-ending at CREATED. A
            // replayed order already past CREATED never re-charges.
            SinkSettlementService.SettlementOutcome outcome = settlePaidOrder(snapshot);
            finalStatus = outcome.orderStatusAfter();
            refreshEligibilityAfterMutation();
        } else {
            finalStatus = snapshot.orderStatus();
        }
        sink.send(playerUuid, BlockWireChannel.STUDIO_S2C, BlockWireMessagesV2.encodeOrderResult(
                new BlockWireMessagesV2.OrderResultMessage(
                        a.requestId(), result.orderId(), result.quoteId(),
                        dev.fugu.contracts.blocks.BlockOrderStatus.fromWireName(finalStatus), true)));
    }

    private OrderSnapshot readOrderSnapshot(String orderId) {
        return inTx(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT order_kind, order_status, buyer_uuid, amount_minor, immutable_terms_json"
                            + " FROM block_orders WHERE order_id = ?")) {
                ps.setString(1, orderId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_NOT_FOUND, null);
                    }
                    return new OrderSnapshot(orderId, rs.getString(1), rs.getString(2),
                            rs.getString(3), rs.getLong(4), rs.getString(5));
                }
            }
        });
    }

    /**
     * SINK settlement for one CREATED paid order: real Gateway disk probe
     * precondition (unreadable halt-refuses before any charge; absent/corrupt
     * refuses retryably), REGISTER_PAID world-asset use binding, permit
     * handoff + bounded dispatch with no transaction held, then head-first
     * classification/finalization in its own transaction.
     */
    private SinkSettlementService.SettlementOutcome settlePaidOrder(OrderSnapshot order) {
        requireGateOpen();
        QuoteTerms terms = QuoteTerms.fromCanonicalJson(order.immutableTermsJson());
        String reasonCode = "REGISTER_PAID".equals(order.orderKind())
                ? "block.register_paid" : "block.mass_produce_coin";
        long stepGen = nextStep();
        String attemptId = "sink" + stepGen;
        String boundaryId = "pay:" + order.orderId() + ":" + stepGen + ":" + attemptId;
        String fenceId = "fence-sink-" + attemptId;
        String longFenceId = "fence-long-" + attemptId;
        String sinkKey = SinkSettlementService.SINK_KEY_PREFIX + "sink:" + order.orderId();
        // P2-9: the launch permit is acquired BEFORE any ensureWorldAssetUse
        // write (PUT_CONFIRMED + ref_count+1), so a HALT/DRAINING between the
        // bind and the charge can never leave an uncharged PUT_CONFIRMED orphan.
        EffectLaunchPermit permit = executionGate.grantPermit(
                        boundaryId, "ORDER_PAYMENT", "CORE_SINK",
                        EffectLaunchPermit.PathKind.EXTERNAL_HANDOFF, attemptId, true)
                .orElseThrow(() -> new OrderRejectedException(
                        CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null));
        try {
            if ("REGISTER_PAID".equals(order.orderKind())) {
                // P1-6: reserve the asset row, PUT the verified draft bytes to
                // the Gateway world store (ever_put PRE recording inside the
                // client), prove the world file on disk, only then bind the
                // PUT_CONFIRMED use and proceed to SINK settlement.
                reserveWorldAsset(terms);
                putWorldFromDraftIfNeeded(terms);
                GatewayDiskProbeState verified = probeGatewayWorld(
                        terms.textureSha256(), terms.resolutionEdge());
                if (verified.requiresClass0Halt()) {
                    executionGate.triggerHalt("SINK_PRECONDITION_GATEWAY_UNREADABLE:" + order.orderId());
                    throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                            OrderQuoteService.DETAIL_WORLD_ASSET_UNPROVED);
                }
                if (verified != GatewayDiskProbeState.PRESENT_VERIFIED) {
                    throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                            OrderQuoteService.DETAIL_WORLD_ASSET_UNPROVED);
                }
                ensureWorldAssetUse(order.orderId(), terms);
            } else {
                GatewayDiskProbeState pre = probeGatewayWorld(terms.textureSha256(), terms.resolutionEdge());
                if (pre.requiresClass0Halt()) {
                    executionGate.triggerHalt("SINK_PRECONDITION_GATEWAY_UNREADABLE:" + order.orderId());
                    throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                            OrderQuoteService.DETAIL_WORLD_ASSET_UNPROVED);
                }
                if (pre != GatewayDiskProbeState.PRESENT_VERIFIED) {
                    throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                            OrderQuoteService.DETAIL_WORLD_ASSET_UNPROVED);
                }
            }
            // P2-3 (Round 3): prepare runs INSIDE the pre-handoff try. Its
            // anchoredTxVoid can reject (OrderRejectedException), fail a
            // fence/CAS step, or throw from checkpoint publication; every
            // such pre-handoff failure must retire the EXTERNAL_HANDOFF sink
            // permit below instead of leaking it in the live registry.
            anchoredTxVoid(boundaryId, "ORDER_PAYMENT", order.orderId(),
                    new AnchorSpec("PRE_BOUNDARY", 1L, null),
                    conn -> sinkSettlementService.prepare(conn, new SinkSettlementService.PrepareCommand(
                            order.orderId(), fenceId, longFenceId, boundaryId, attemptId, stepGen,
                            sinkKey, reasonCode, deploymentId, controlEpoch, nowSec(), false)));
        } catch (RuntimeException ex) {
            // Never handed off yet (precondition, ensureWorldAssetUse, or
            // prepare): retire FAILED_PRE_HANDOFF (removes the permit from
            // the live registry) instead of withdraw-only, which would leak
            // a live permit (N-6/P2-3). When the failure already halted the
            // gate, retirement is refused by design and withdrawal is the
            // best available terminal mark.
            if (executionGate.retire(permit,
                    RuntimeExecutionGate.PermitOutcome.FAILED_PRE_HANDOFF, 0L, null)
                    != RuntimeExecutionGate.RetireResult.RETIRED) {
                executionGate.withdrawUnused(permit);
            }
            throw ex;
        }
        SinkSettlementService.SettlementOutcome outcome;
        try {
            var request = new SinkSettlementService.SinkChargeRequest(
                    sinkKey, order.buyerUuid(), order.amountMinor(), reasonCode, deploymentId, controlEpoch);
            SinkSettlementService.DispatchResult dispatched = sinkSettlementService.dispatch(
                    new SinkSettlementService.DispatchCommand(
                            permit, permit.boundHaltEpoch(), request, Duration.ofSeconds(30)));
            GatewayDiskProbeState after = probeGatewayWorld(terms.textureSha256(), terms.resolutionEdge());
            boolean controlActive = executionGate.state() == GateState.OPEN;
            if (!dispatched.handedOff()) {
                outcome = anchoredTx(boundaryId, "ORDER_PAYMENT", order.orderId(),
                        r -> new AnchorSpec("COMMITTED_BOUNDARY", 2L, "ABORTED_PRE_HANDOFF"),
                        r -> r.classification() != SinkSettlementService.Classification.CLASS0_UNREADABLE_HALT,
                        r -> null,
                        conn -> sinkSettlementService.abortBeforeHandoff(conn,
                                new SinkSettlementService.AbortCommand(
                                        order.orderId(), fenceId, boundaryId, attemptId, stepGen,
                                        sinkKey, reasonCode, deploymentId, controlEpoch, permit, nowSec(),
                                        after, controlActive)));
            } else {
                outcome = anchoredTx(boundaryId, "ORDER_PAYMENT", order.orderId(),
                        r -> r.classification() == SinkSettlementService.Classification.CLASS3A_COMMIT_UNKNOWN
                                ? new AnchorSpec("INTERMEDIATE_UPDATE", 2L, null)
                                : new AnchorSpec("COMMITTED_BOUNDARY", 2L,
                                        r.classification() == SinkSettlementService.Classification.CLASS1_REAL_SUCCESS
                                                ? "COMMITTED" : "ABORTED_PRE_SETTLEMENT"),
                        r -> r.classification() != SinkSettlementService.Classification.CLASS0_UNREADABLE_HALT,
                        // CLASS1 retires through the handed-off SINK permit itself; the
                        // other classes publish on a fresh publisher permit and retire
                        // the SINK permit explicitly below (N-6).
                        r -> r.classification() == SinkSettlementService.Classification.CLASS1_REAL_SUCCESS
                                ? permit : null,
                        conn -> sinkSettlementService.classifyAndFinalize(conn,
                                new SinkSettlementService.FinalizeCommand(
                                        order.orderId(), fenceId, boundaryId, attemptId, stepGen,
                                        sinkKey, reasonCode, deploymentId, controlEpoch, after, controlActive,
                                        permit, nowSec(), dispatched.result())));
            }
        } catch (RuntimeException ex) {
            // N-6: a finalize/post-handoff failure must never strand the
            // (gate OPEN, live SINK permit, order SINK_SUBMITTING) triple.
            // Quarantine the submission as COMMIT_UNKNOWN (fences stay ACTIVE,
            // exactly the class-3a posture), retire/seal the SINK permit while
            // retirement is still available, halt fail-closed, then rethrow —
            // the fresh publisher permit was already retired by anchoredTx.
            quarantineSinkSubmissionUnknown(order, boundaryId);
            retireSinkPermit(permit, null);
            executionGate.triggerHalt("SINK_FINALIZE_FAILED_UNKNOWN:" + order.orderId());
            throw ex;
        }
        retireSinkPermit(permit, outcome.classification());
        return outcome;
    }

    /**
     * N-6: retires the SINK launch permit on every terminal classification.
     * CLASS1 already retired through the anchor publish (no-op here). CLASS2
     * on a never-started permit retires FAILED_PRE_HANDOFF; a handed-off
     * CLASS2 and every CLASS3A/CLASS0 seal SEALED_UNKNOWN, because only a
     * never-started permit may retire FAILED_PRE_HANDOFF. A null classification
     * means the finalize path threw: the outcome follows the permit's own
     * started state. Retirement refused for one outcome falls back to the
     * other started-state-appropriate outcome, best effort.
     */
    private void retireSinkPermit(
            EffectLaunchPermit permit, SinkSettlementService.Classification classification) {
        if (permit == null || permit.isRetired() || permit.retiredOutcome() != null) {
            return;
        }
        RuntimeExecutionGate.PermitOutcome outcome = !permit.everStarted()
                        && classification != SinkSettlementService.Classification.CLASS3A_COMMIT_UNKNOWN
                        && classification != SinkSettlementService.Classification.CLASS0_UNREADABLE_HALT
                ? RuntimeExecutionGate.PermitOutcome.FAILED_PRE_HANDOFF
                : RuntimeExecutionGate.PermitOutcome.SEALED_UNKNOWN;
        if (executionGate.retire(permit, outcome, 0L, null)
                != RuntimeExecutionGate.RetireResult.RETIRED) {
            RuntimeExecutionGate.PermitOutcome fallback = outcome
                    == RuntimeExecutionGate.PermitOutcome.FAILED_PRE_HANDOFF
                    ? RuntimeExecutionGate.PermitOutcome.SEALED_UNKNOWN
                    : RuntimeExecutionGate.PermitOutcome.FAILED_PRE_HANDOFF;
            executionGate.retire(permit, fallback, 0L, null);
        }
    }

    /**
     * N-6 quarantine for a failed finalize: moves a still-SINK_SUBMITTING
     * order to COMMIT_UNKNOWN with an event row, leaving both fences ACTIVE
     * (the class-3a unknown posture). Best effort only — the caller halts and
     * rethrows the original failure regardless of this outcome.
     */
    private void quarantineSinkSubmissionUnknown(OrderSnapshot order, String boundaryId) {
        try {
            inTxVoid(conn -> {
                int updated;
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE block_orders SET order_status = 'COMMIT_UNKNOWN',"
                                + " terminal_reason = 'SINK_FINALIZE_FAILED_UNKNOWN',"
                                + " updated_epoch_sec = ? WHERE order_id = ?"
                                + " AND order_status = 'SINK_SUBMITTING'")) {
                    ps.setLong(1, nowSec());
                    ps.setString(2, order.orderId());
                    updated = ps.executeUpdate();
                }
                if (updated == 1) {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT INTO block_order_events(order_id, boundary_id, from_status,"
                                    + " to_status, detail_code, created_epoch_sec)"
                                    + " VALUES (?, ?, 'SINK_SUBMITTING', 'COMMIT_UNKNOWN',"
                                    + " 'SINK_FINALIZE_FAILED_UNKNOWN', ?)")) {
                        ps.setString(1, order.orderId());
                        ps.setString(2, boundaryId);
                        ps.setLong(3, nowSec());
                        ps.executeUpdate();
                    }
                }
                return null;
            });
        } catch (RuntimeException ignored) {
            // The halt + rethrow in the caller is the fail-closed guarantee;
            // a quarantined row is re-derived from the fences on restart.
        }
    }

    /** Reserves the world asset row (RESERVED_UNSENT) so the Gateway client's ever_put PRE recording can land. */
    private void reserveWorldAsset(QuoteTerms terms) {
        requireGateOpen();
        inTxVoid(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO world_texture_assets(sha256, bytes, asset_status, ever_put_submitted,"
                            + " observed_storage_gen, ref_count, created_epoch_sec)"
                            + " VALUES (?, ?, 'RESERVED_UNSENT', 0, 0, 0, ?)"
                            + " ON CONFLICT(sha256) DO NOTHING")) {
                ps.setString(1, terms.textureSha256());
                ps.setLong(2, terms.textureBytes());
                ps.setLong(3, nowSec());
                ps.executeUpdate();
            }
            return null;
        });
    }

    /**
     * P1-6: PUTs the verified draft texture to the Gateway world store before
     * SINK settlement checks {@code world/<sha>.png}. Skipped only when the
     * asset is already confirmed (UPLOADED_REFERENCED/ORPHAN_UNRECLAIMED) and
     * the world file verifies on disk — reuse is then proven by probe, and the
     * client's shared-SHA no-rewind guard correctly refuses a re-PUT.
     */
    private void putWorldFromDraftIfNeeded(QuoteTerms terms) {
        String status = inTx(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT asset_status FROM world_texture_assets WHERE sha256 = ?")) {
                ps.setString(1, terms.textureSha256());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getString(1) : null;
                }
            }
        });
        boolean confirmed = "UPLOADED_REFERENCED".equals(status) || "ORPHAN_UNRECLAIMED".equals(status);
        if (confirmed
                && probeGatewayWorld(terms.textureSha256(), terms.resolutionEdge())
                        == GatewayDiskProbeState.PRESENT_VERIFIED) {
            return;
        }
        byte[] png = readVerifiedDraftPng(terms);
        GatewayTextureClient.GatewayResult result;
        try {
            result = gatewayClient.putWorld(terms.textureSha256(), png)
                    .get(30L, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                    OrderQuoteService.DETAIL_WORLD_ASSET_UNPROVED);
        } catch (Exception ex) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                    OrderQuoteService.DETAIL_WORLD_ASSET_UNPROVED);
        }
        if (result == null || !result.ok()) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                    OrderQuoteService.DETAIL_WORLD_ASSET_UNPROVED);
        }
    }

    /** Reads the draft PNG from Gateway draft disk after a PRESENT_VERIFIED draft probe. */
    private byte[] readVerifiedDraftPng(QuoteTerms terms) {
        Path root = gatewayBlocksRootSupplier.get();
        if (root == null || terms.draftId() == null) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                    OrderQuoteService.DETAIL_WORLD_ASSET_UNPROVED);
        }
        GatewayDiskProbeEvidence evidence = GatewayDiskFileProbe
                .draftFile(root, terms.draftId(), terms.textureSha256()).observe();
        if (evidence.state().requiresClass0Halt()) {
            executionGate.triggerHalt("SINK_DRAFT_PROBE_GATEWAY_UNREADABLE:" + terms.draftId());
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                    OrderQuoteService.DETAIL_WORLD_ASSET_UNPROVED);
        }
        if (evidence.state() != GatewayDiskProbeState.PRESENT_VERIFIED
                || !terms.textureSha256().equals(evidence.diskSha256())
                || evidence.pngHeight() != terms.resolutionEdge()) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                    OrderQuoteService.DETAIL_WORLD_ASSET_UNPROVED);
        }
        Path file = root.resolve("draft").resolve(terms.draftId())
                .resolve(terms.textureSha256() + ".png");
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (IOException ex) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                    OrderQuoteService.DETAIL_WORLD_ASSET_UNPROVED);
        }
        if (bytes.length != terms.textureBytes()
                || !Sha256.hex(Sha256.digest(bytes)).equals(terms.textureSha256())) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                    OrderQuoteService.DETAIL_WORLD_ASSET_UNPROVED);
        }
        return bytes;
    }

    /** Real Gateway world-file probe; PRESENT_VERIFIED only when sha + strip height match the frozen terms. */
    private GatewayDiskProbeState probeGatewayWorld(String sha256, int resolutionEdge) {
        Path root = gatewayBlocksRootSupplier.get();
        if (root == null) {
            return GatewayDiskProbeState.UNREADABLE_UNKNOWN;
        }
        GatewayDiskProbeEvidence evidence = GatewayDiskFileProbe.world(root, sha256).observe();
        if (evidence.state() == GatewayDiskProbeState.PRESENT_VERIFIED
                && (!sha256.equals(evidence.diskSha256()) || evidence.pngHeight() != resolutionEdge)) {
            return GatewayDiskProbeState.PRESENT_CORRUPT_OR_MISMATCH;
        }
        return evidence.state();
    }

    /** Binds the order's world_asset_use (PUT_CONFIRMED, ref_count+1); only called after the P2-9 permit + P1-6 PUT. */
    private void ensureWorldAssetUse(String orderId, QuoteTerms terms) {
        requireGateOpen();
        inTxVoid(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO world_texture_assets(sha256, bytes, asset_status, ever_put_submitted,"
                            + " observed_storage_gen, ref_count, created_epoch_sec)"
                            + " VALUES (?, ?, 'UPLOADED_REFERENCED', 1, 0, 0, ?)"
                            + " ON CONFLICT(sha256) DO NOTHING")) {
                ps.setString(1, terms.textureSha256());
                ps.setLong(2, terms.textureBytes());
                ps.setLong(3, nowSec());
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE world_texture_assets SET ever_put_submitted = 1,"
                            + " asset_status = 'UPLOADED_REFERENCED'"
                            + " WHERE sha256 = ? AND asset_status IN ('RESERVED_UNSENT', 'PUT_SUBMITTED')")) {
                ps.setString(1, terms.textureSha256());
                ps.executeUpdate();
            }
            int inserted;
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO world_asset_uses(order_id, sha256, phase) VALUES (?, ?, 'PUT_CONFIRMED')"
                            + " ON CONFLICT(order_id) DO NOTHING")) {
                ps.setString(1, orderId);
                ps.setString(2, terms.textureSha256());
                inserted = ps.executeUpdate();
            }
            if (inserted == 1) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE world_texture_assets SET ref_count = ref_count + 1 WHERE sha256 = ?")) {
                    ps.setString(1, terms.textureSha256());
                    ps.executeUpdate();
                }
            }
            return null;
        });
    }

    private void refreshEligibilityAfterMutation() {
        try {
            eligibilityRefreshPort.refreshAfterMutation();
        } catch (RuntimeException ignored) {
            // The mutation is already committed; the eligibility port marks
            // its projection stale on refresh failure, so tokens stay refused.
        }
    }

    private void claim(String playerUuid, BlockStudioActionsV2.ClaimOrderAction a) {
        requireGateOpen();
        claimPort.claim(playerUuid, a.orderId(), a.requestId());
    }

    // ------------------------------------------------------------------ public trio (strict separation)

    private void publishTrio(
            String playerUuid, String blockDefId, long baseRev,
            String fromVisibility, String toVisibility, Long priceMinor, boolean setPrice) {
        anchoredTxVoid(
                (setPrice ? "def-vis:" : "def-unvis:") + blockDefId + ":" + baseRev + ":" + nextStepTag(),
                "DEF_LIFECYCLE", blockDefId, localCommit(), conn -> {
            DefRow def = requireDef(conn, blockDefId);
            if (!def.creatorUuid().equals(playerUuid)) {
                throw new OrderRejectedException(CustomBlockErrorCode.FORBIDDEN, null);
            }
            if (!"ACTIVE".equals(def.lifecycleState())) {
                throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
            }
            int updated;
            try (PreparedStatement ps = conn.prepareStatement(setPrice
                    ? "UPDATE block_defs SET visibility = ?, public_price_minor = ?,"
                            + " revision = revision + 1, updated_epoch_sec = ?"
                            + " WHERE block_def_id = ? AND creator_uuid = ? AND lifecycle_state = 'ACTIVE'"
                            + " AND visibility = ? AND revision = ?"
                    : "UPDATE block_defs SET visibility = ?,"
                            + " revision = revision + 1, updated_epoch_sec = ?"
                            + " WHERE block_def_id = ? AND creator_uuid = ? AND lifecycle_state = 'ACTIVE'"
                            + " AND visibility = ? AND revision = ?")) {
                int i = 1;
                ps.setString(i++, toVisibility);
                if (setPrice) {
                    ps.setLong(i++, priceMinor);
                }
                ps.setLong(i++, nowSec());
                ps.setString(i++, blockDefId);
                ps.setString(i++, playerUuid);
                ps.setString(i++, fromVisibility);
                ps.setLong(i++, baseRev);
                updated = ps.executeUpdate();
            }
            if (updated != 1) {
                throw new OrderRejectedException(CustomBlockErrorCode.TRANSFER_REVISION_CONFLICT,
                        StudioErrorDetail.REQUOTE_REQUIRED.name());
            }
            return null;
        });
        refreshEligibilityAfterMutation();
    }

    private void setPrice(String playerUuid, BlockStudioActionsV2.SetPublicPriceAction a) {
        anchoredTxVoid(
                "def-price:" + a.blockDefId() + ":" + a.baseRev() + ":" + nextStepTag(),
                "DEF_LIFECYCLE", a.blockDefId(), localCommit(), conn -> {
            DefRow def = requireDef(conn, a.blockDefId());
            if (!def.creatorUuid().equals(playerUuid)) {
                throw new OrderRejectedException(CustomBlockErrorCode.FORBIDDEN, null);
            }
            if (!"ACTIVE".equals(def.lifecycleState())) {
                throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
            }
            // Price only: visibility is a CAS precondition (expectedVisibility), never a write target.
            int updated;
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE block_defs SET public_price_minor = ?, revision = revision + 1,"
                            + " updated_epoch_sec = ?"
                            + " WHERE block_def_id = ? AND creator_uuid = ? AND lifecycle_state = 'ACTIVE'"
                            + " AND visibility = ? AND revision = ?")) {
                ps.setLong(1, a.priceMinor());
                ps.setLong(2, nowSec());
                ps.setString(3, a.blockDefId());
                ps.setString(4, playerUuid);
                ps.setString(5, a.expectedVisibility().name());
                ps.setLong(6, a.baseRev());
                updated = ps.executeUpdate();
            }
            if (updated != 1) {
                throw new OrderRejectedException(CustomBlockErrorCode.TRANSFER_REVISION_CONFLICT,
                        StudioErrorDetail.REQUOTE_REQUIRED.name());
            }
            return null;
        });
        refreshEligibilityAfterMutation();
    }

    private record DefRow(String creatorUuid, String lifecycleState, long revision) {}

    private static DefRow requireDef(Connection conn, String blockDefId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT creator_uuid, lifecycle_state, revision FROM block_defs WHERE block_def_id = ?")) {
            ps.setString(1, blockDefId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_NOT_FOUND, null);
                }
                return new DefRow(rs.getString(1), rs.getString(2), rs.getLong(3));
            }
        }
    }

    /**
     * P1-8 independent proof for a retry after a prior ABORT: true only when
     * the blocking {@code def:<id>} fence sits at COMMITTED_AWAITING_ANCHOR
     * and its bound boundary is independently confirmed in the external WAL.
     * Local fence state alone never counts as proof.
     */
    private boolean previousDefFenceExternallyCommitted(String blockDefId) {
        // N-7: read the awaiting fence in its own short transaction, end that
        // transaction, and only then take the external-WAL proof. The WAL
        // check (memory index in WalAnchorPublisher) must never run while a
        // DB transaction is held; the single-writer lane serializes writers,
        // so the fence fact cannot change between the two steps.
        String awaitingBoundary = inTx(conn -> dev.fugu.blocks.db.ShortFenceGate
                .findBlockingShortTerm(conn, "def:" + blockDefId)
                .filter(fence -> dev.fugu.blocks.db.ShortFenceGate.STATE_AWAITING.equals(fence.fenceState()))
                .map(dev.fugu.blocks.db.ShortFenceGate.Fence::boundBoundaryId)
                .orElse(null));
        return awaitingBoundary != null && anchorPort.isExternallyCommitted(awaitingBoundary);
    }

    private void generalDelete(String playerUuid, BlockStudioActionsV2.DeleteBlockAction a) {
        requireGateOpen();
        String boundaryId = "del:" + a.blockDefId() + ":" + a.baseRev() + ":" + a.requestId();
        boolean previousProved = previousDefFenceExternallyCommitted(a.blockDefId());
        anchoredTxVoid(boundaryId, "DEF_LIFECYCLE", a.blockDefId(),
                new AnchorSpec("PRE_BOUNDARY", 1L, null), conn -> null);
        BlockLogicalDeleteService.DeleteResult result = anchoredTx(
                boundaryId, "DEF_LIFECYCLE", a.blockDefId(),
                r -> new AnchorSpec("COMMITTED_BOUNDARY", 2L, r.deleted() ? "COMMITTED" : "ABORTED"),
                conn -> deleteService.delete(conn,
                        new BlockLogicalDeleteService.DeleteCommand(
                                a.blockDefId(),
                                truncate("delop-" + a.requestId(), 64),
                                boundaryId,
                                truncate("fence-del-" + a.requestId(), 64),
                                BlockLogicalDeleteService.ActorKind.CREATOR,
                                playerUuid, a.baseRev(), nextStep(), nowSec(), previousProved)));
        if (!result.deleted()) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        refreshEligibilityAfterMutation();
    }

    /** Admin tombstone entry shared with {@code /blockadmin tombstone|delete} (never a bypass). */
    public String adminTombstone(String actorUuid, String blockDefId, Long expectedRevision, String requestTag) {
        requireGateOpen();
        long revisionProbe = expectedRevision == null ? -1L : expectedRevision;
        DefRow current = inTx(conn -> requireDef(conn, blockDefId));
        long rev = expectedRevision == null ? current.revision() : expectedRevision;
        String boundaryId = "del:" + blockDefId + ":" + current.revision() + ":" + requestTag;
        boolean previousProved = previousDefFenceExternallyCommitted(blockDefId);
        anchoredTxVoid(boundaryId, "DEF_LIFECYCLE", blockDefId,
                new AnchorSpec("PRE_BOUNDARY", 1L, null), conn -> null);
        BlockLogicalDeleteService.DeleteResult result = anchoredTx(
                boundaryId, "DEF_LIFECYCLE", blockDefId,
                r -> new AnchorSpec("COMMITTED_BOUNDARY", 2L, r.deleted() ? "COMMITTED" : "ABORTED"),
                conn -> deleteService.delete(conn, new BlockLogicalDeleteService.DeleteCommand(
                        blockDefId,
                        truncate("delop-admin-" + requestTag, 64),
                        boundaryId,
                        truncate("fence-del-admin-" + requestTag, 64),
                        BlockLogicalDeleteService.ActorKind.ADMIN,
                        actorUuid, rev, nextStep(), nowSec(), previousProved)));
        if (!result.deleted()) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        refreshEligibilityAfterMutation();
        return "tombstoned rev=" + result.revisionAfter() + " pending=" + result.tombstonePendingCount()
                + " (expectedRevProbe=" + revisionProbe + ")";
    }

    // ------------------------------------------------------------------ generation

    private void generate(String playerUuid, BlockStudioActionsV2.GenerateV2Action a) {
        if (generationPort == null) {
            throw new OrderRejectedException(CustomBlockErrorCode.WORKER_UNAVAILABLE, null);
        }
        DraftLifecycleService.GenerationSubmitResult submitted = anchoredTx(
                "draft-gen-sub:" + a.requestId() + ":" + nextStepTag(), "DRAFT_LIFECYCLE", a.draftId(),
                r -> localCommit(),
                conn -> draftService.submitGeneration(conn,
                        new DraftLifecycleService.GenerationSubmitCommand(
                                a.requestId(), a.draftId(), playerUuid,
                                Sha256.hexOfUtf8(a.prompt()), nowSec(), nowMs())));
        DraftLifecycleService.DraftRow draft = inTx(conn -> draftService.findDraft(conn, a.draftId())).orElseThrow();
        try {
            generationPort.dispatchGenerate(
                    playerUuid, submitted.requestId(), a.draftId(), submitted.processingGen(),
                    a.prompt(), (int) draft.resolutionEdge());
        } catch (RuntimeException ex) {
            cancelSubmitted(playerUuid, a.draftId(), submitted);
            throw new OrderRejectedException(CustomBlockErrorCode.WORKER_UNAVAILABLE, null);
        }
        // Post-dispatch snapshot: reflects the submitted (bumped-gen) draft row.
        DraftLifecycleService.DraftRow after = inTx(conn -> draftService.findDraft(conn, a.draftId()))
                .orElseThrow();
        sendDraftState(playerUuid, a.requestId(), after);
    }

    private void editRegion(String playerUuid, BlockStudioActionsV2.EditRegionV2Action a) {
        if (generationPort == null) {
            throw new OrderRejectedException(CustomBlockErrorCode.WORKER_UNAVAILABLE, null);
        }
        DraftLifecycleService.DraftRow before = inTx(conn -> draftService.findDraft(conn, a.draftId()))
                .orElseThrow(() -> new OrderRejectedException(CustomBlockErrorCode.DRAFT_NOT_FOUND, null));
        if (before.currentSha256() == null) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        String contentHash = Sha256.hexOfUtf8(
                a.face() + ":" + a.x0() + "," + a.y0() + "," + a.x1() + "," + a.y1());
        DraftLifecycleService.GenerationSubmitResult submitted = anchoredTx(
                "draft-gen-sub:" + a.requestId() + ":" + nextStepTag(), "DRAFT_LIFECYCLE", a.draftId(),
                r -> localCommit(),
                conn -> draftService.submitGeneration(conn,
                        new DraftLifecycleService.GenerationSubmitCommand(
                                a.requestId(), a.draftId(), playerUuid, contentHash, nowSec(), nowMs())));
        try {
            generationPort.dispatchEditRegion(
                    playerUuid, submitted.requestId(), a.draftId(), submitted.processingGen(),
                    before.currentSha256(), a.face().name(), a.x0(), a.y0(), a.x1(), a.y1(),
                    (int) before.resolutionEdge());
        } catch (RuntimeException ex) {
            cancelSubmitted(playerUuid, a.draftId(), submitted);
            throw new OrderRejectedException(CustomBlockErrorCode.WORKER_UNAVAILABLE, null);
        }
        // Post-update snapshot (never the pre-update row): re-read after the
        // SUBMITTED transition so the client sees the bumped processing gen.
        DraftLifecycleService.DraftRow after = inTx(conn -> draftService.findDraft(conn, a.draftId()))
                .orElseThrow();
        sendDraftState(playerUuid, a.requestId(), after);
    }

    private void cancelV2(String playerUuid, BlockStudioActionsV2.CancelV2Action a) {
        String boundaryId = "draft-cancel:" + a.activeRequestId() + ":" + a.requestId()
                + ":" + nextStepTag();
        anchoredTxVoid(
                boundaryId,
                "DRAFT_LIFECYCLE", a.draftId(), localCommit(),
                conn -> draftService.cancelGeneration(conn,
                        new DraftLifecycleService.CancelGenerationCommand(
                                a.draftId(), playerUuid, a.activeRequestId(), a.processingGen(),
                                truncate("fence-gencancel-" + a.requestId(), 64),
                                boundaryId,
                                nextStep(), nowSec())));
        // Durable cancel first; only then the loopback Worker cancel (design 5.1).
        if (generationPort != null) {
            generationPort.dispatchCancel(a.activeRequestId());
        }
        DraftLifecycleService.DraftRow row = inTx(conn -> draftService.findDraft(conn, a.draftId())).orElseThrow();
        sendDraftState(playerUuid, a.requestId(), row);
    }

    /**
     * Rolls a synchronously-failed dispatch back out of SUBMITTED: cancel
     * first, then the FAILED/idle transition. If neither lands the caller
     * sees INTERNAL_ERROR instead of a silent stuck SUBMITTED row.
     */
    private void cancelSubmitted(String playerUuid, String draftId, DraftLifecycleService.GenerationSubmitResult submitted) {
        try {
            anchoredTxVoid(
                    "draft-cancel:" + submitted.requestId() + ":rollback:" + nextStepTag(),
                    "DRAFT_LIFECYCLE", draftId, localCommit(),
                    conn -> draftService.cancelGeneration(conn,
                            new DraftLifecycleService.CancelGenerationCommand(
                                    draftId, playerUuid, submitted.requestId(), submitted.processingGen(),
                                    truncate("fence-gencancel-" + submitted.requestId(), 64),
                                    "draft-cancel:" + submitted.requestId() + ":rollback",
                                    nextStep(), nowSec())));
            return;
        } catch (RuntimeException cancelFailure) {
            // fall through to the FAILED transition
        }
        try {
            anchoredTxVoid(
                    "draft-gen-fail:" + submitted.requestId() + ":" + nextStepTag(),
                    "DRAFT_LIFECYCLE", draftId, localCommit(),
                    conn -> draftService.failGeneration(conn,
                            new DraftLifecycleService.FailGenerationCommand(
                                    submitted.requestId(), draftId, playerUuid,
                                    submitted.processingGen(), nowSec())));
        } catch (RuntimeException failFailure) {
            throw new OrderRejectedException(CustomBlockErrorCode.INTERNAL_ERROR, null);
        }
    }

    private void legacyGenerate(String playerUuid, BlockWireMessages.StudioActionMessage a) {
        if (a.draftId() == null || a.prompt() == null || a.prompt().isBlank()) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        if (generationPort == null) {
            throw new OrderRejectedException(CustomBlockErrorCode.WORKER_UNAVAILABLE, null);
        }
        // Legacy wire carries no processingGen: read the current gen from the draft row below.
        DraftLifecycleService.DraftRow before = inTx(conn -> draftService.findDraft(conn, a.draftId()))
                .orElseThrow(() -> new OrderRejectedException(CustomBlockErrorCode.DRAFT_NOT_FOUND, null));
        var withGen = new BlockStudioActionsV2.GenerateV2Action(
                a.requestId(), a.draftId(), before.displayRev(), before.processingGen(), a.prompt());
        generate(playerUuid, withGen);
    }

    private void legacyEditRegion(String playerUuid, BlockWireMessages.StudioActionMessage a) {
        if (a.draftId() == null || a.face() == null || a.x0() == null) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        DraftLifecycleService.DraftRow before = inTx(conn -> draftService.findDraft(conn, a.draftId()))
                .orElseThrow(() -> new OrderRejectedException(CustomBlockErrorCode.DRAFT_NOT_FOUND, null));
        var rect = a.rect();
        var action = new BlockStudioActionsV2.EditRegionV2Action(
                a.requestId(), a.draftId(), before.displayRev(), before.processingGen(),
                dev.fugu.contracts.blocks.BlockFace6.fromWireName(a.face()),
                rect.x0(), rect.y0(), rect.x1(), rect.y1());
        editRegion(playerUuid, action);
    }

    private void legacyCancel(String playerUuid, BlockWireMessages.StudioActionMessage a) {
        if (a.draftId() == null) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        DraftLifecycleService.DraftRow before = inTx(conn -> draftService.findDraft(conn, a.draftId()))
                .orElseThrow(() -> new OrderRejectedException(CustomBlockErrorCode.DRAFT_NOT_FOUND, null));
        if (before.activeRequestId() == null) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        var action = new BlockStudioActionsV2.CancelV2Action(
                a.requestId(), a.draftId(), before.displayRev(), before.processingGen(), before.activeRequestId());
        cancelV2(playerUuid, action);
    }

    // ------------------------------------------------------------------ catalog (legacy omission preserved)

    private void catalogPage(String playerUuid, BlockWireMessages.StudioActionMessage a) {
        List<PublicCatalogBlockView> catalog;
        try {
            catalog = customBlockService.listPublicCatalogPage(a.page(), 24);
        } catch (IllegalStateException ex) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        int total = customBlockService.currentSnapshot().publicCatalogSorted().size();
        int totalPages = total == 0 ? 0 : (total + 23) / 24;
        List<BlockWireMessages.CatalogEntry> items = new ArrayList<>(catalog.size());
        for (PublicCatalogBlockView view : catalog) {
            items.add(new BlockWireMessages.CatalogEntry(
                    view.blockDefId(), view.displayName(), view.textureSha256(), view.hostMaterialKey(),
                    view.resolution().edge(), view.priceMinor(), view.revision()));
        }
        // tokenRef omitted on purpose: the legacy 3-form omission rule is preserved exactly.
        sink.send(playerUuid, BlockWireChannel.STUDIO_S2C, BlockWireMessages.encodeCatalogPage(
                new BlockWireMessages.CatalogPageMessage(a.page(), Math.max(totalPages, a.page()), items, 0L, null)));
    }

    // ------------------------------------------------------------------ helpers

    private void sendDraftState(String playerUuid, String requestId, DraftLifecycleService.DraftRow row) {
        sink.send(playerUuid, BlockWireChannel.STUDIO_S2C, BlockWireMessagesV2.encodeDraftState(
                new BlockWireMessagesV2.DraftStateMessage(
                        requestId, row.draftId(), row.displayRev(), row.processingGen(),
                        row.activeRequestId(), row.status(), row.expiresEpochSec(),
                        (int) Math.min(row.uniqueShaCount(), 32L))));
    }

    static String physicsJson(BlockPhysicsSpec p) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("renderLayer", p.renderLayer().name());
        map.put("lightLevel", (long) p.lightLevel());
        map.put("redstoneConductive", p.redstoneConductive());
        map.put("toolKind", p.toolKind().name());
        map.put("hardnessTier", p.hardnessTier().name());
        map.put("blastTier", p.blastTier().name());
        map.put("pistonPolicy", p.pistonPolicy().name());
        return CanonicalJson.encode(map);
    }

    /** Merges host/base material keys into a stored physics JSON (generation-apply enrichment). */
    public static String withHostKeys(String physicsJson, String hostMaterialKey, String baseCraftMaterialKey) {
        Object parsed = BlockWireProtocol.parseStrictJson(physicsJson);
        if (!(parsed instanceof Map<?, ?> raw)) {
            throw new IllegalArgumentException("physics_json must be an object");
        }
        Map<String, Object> map = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            map.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        map.put("hostMaterialKey", hostMaterialKey);
        map.put("baseCraftMaterialKey", baseCraftMaterialKey);
        return CanonicalJson.encode(map);
    }

    public static BlockPhysicsSpec parsePhysicsSpec(String physicsJson) {
        if (physicsJson == null || physicsJson.isBlank()) {
            return null;
        }
        try {
            Object parsed = BlockWireProtocol.parseStrictJson(physicsJson);
            if (!(parsed instanceof Map<?, ?> map)) {
                return null;
            }
            return new BlockPhysicsSpec(
                    dev.fugu.contracts.blocks.BlockRenderLayer.valueOf(reqStr(map, "renderLayer")),
                    (int) reqLong(map, "lightLevel"),
                    Boolean.TRUE.equals(map.get("redstoneConductive")),
                    dev.fugu.contracts.blocks.BlockToolKind.valueOf(reqStr(map, "toolKind")),
                    dev.fugu.contracts.blocks.BlockHardnessTier.valueOf(reqStr(map, "hardnessTier")),
                    dev.fugu.contracts.blocks.BlockBlastTier.valueOf(reqStr(map, "blastTier")),
                    dev.fugu.contracts.blocks.BlockPistonPolicy.valueOf(reqStr(map, "pistonPolicy")));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String reqStr(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof String s)) {
            throw new IllegalArgumentException("physics field must be a string: " + key);
        }
        return s;
    }

    private static long reqLong(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof Long n)) {
            throw new IllegalArgumentException("physics field must be an integer: " + key);
        }
        return n;
    }

    static String canonicalScriptJson(BlockScriptAst script) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("scriptVersion", (long) script.scriptVersion());
        List<Object> nodes = new ArrayList<>(script.nodes().size());
        for (BlockScriptAst.ScriptNode n : script.nodes()) {
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("trigger", n.trigger().name());
            node.put("condition", n.condition().name());
            node.put("action", n.action().name());
            putLong(node, "periodicIntervalTicks", n.periodicIntervalTicks());
            putLong(node, "chancePercent", n.chancePercent());
            putLong(node, "playerRadius", n.playerRadius());
            putStr(node, "message", n.message());
            putStr(node, "soundId", n.soundId());
            putStr(node, "particleId", n.particleId());
            putStr(node, "effectId", n.effectId());
            putLong(node, "effectAmplifier", n.effectAmplifier());
            putLong(node, "effectDurationSeconds", n.effectDurationSeconds());
            if (n.launchSpeed() != null) {
                node.put("launchSpeed", CanonicalDecimal.format(n.launchSpeed()));
            }
            if (n.teleportDistance() != null) {
                node.put("teleportDistance", CanonicalDecimal.format(n.teleportDistance()));
            }
            putLong(node, "durationTicks", n.durationTicks());
            node.put("chainDepth", (long) n.chainDepth());
            nodes.add(node);
        }
        map.put("nodes", nodes);
        return CanonicalJson.encode(map);
    }

    private static void putLong(Map<String, Object> map, String key, Integer value) {
        if (value != null) {
            map.put(key, (long) value);
        }
    }

    private static void putStr(Map<String, Object> map, String key, String value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    private long nextStep() {
        ensureStepSequenceSeeded();
        return stepSequence.incrementAndGet();
    }

    /** Restart-safe string step tag for boundary ids: per-run random prefix + monotonic step. */
    private String nextStepTag() {
        return runTag + "-" + nextStep();
    }

    /**
     * Round 7: raises {@code stepSequence} once from the durable maxima
     * ({@code integrity_checkpoints.anchor_seq}, {@code operation_fences.step_gen})
     * so a restarted instance never rewinds an already-persisted step/fence
     * generation. The read runs directly on the writer connection under the
     * DB lock (never a nested transaction); when the DB is not yet promoted
     * or unreadable the seeding is carried over to the next call instead of
     * freezing at a rewound value.
     */
    private void ensureStepSequenceSeeded() {
        if (stepSequenceSeeded.get()) {
            return;
        }
        BlocksDatabase db;
        try {
            db = databaseSupplier.get();
        } catch (RuntimeException ex) {
            return;
        }
        if (db == null) {
            return;
        }
        try {
            long dbMax;
            synchronized (db) {
                try (PreparedStatement ps = db.connection().prepareStatement(
                        "SELECT MAX(v) FROM (SELECT COALESCE(MAX(anchor_seq), 0) AS v"
                                + " FROM integrity_checkpoints"
                                + " UNION ALL SELECT COALESCE(MAX(step_gen), 0) AS v FROM operation_fences)");
                     ResultSet rs = ps.executeQuery()) {
                    dbMax = rs.next() ? rs.getLong(1) : 0L;
                }
            }
            if (dbMax > 0L) {
                stepSequence.accumulateAndGet(dbMax, Math::max);
            }
            stepSequenceSeeded.set(true);
        } catch (SQLException | RuntimeException ex) {
            // Carry over to the next call: the per-run tag still keeps every
            // string boundary id unique across restarts.
        }
    }

    private long nowSec() {
        return nowEpochMs.getAsLong() / 1000L;
    }

    private long nowMs() {
        return nowEpochMs.getAsLong();
    }

    @FunctionalInterface
    private interface TxWork<T> {
        T run(Connection connection) throws Exception;
    }

    private <T> T inTx(TxWork<T> work) {
        try {
            return databaseSupplier.get().inImmediateTransaction(work::run);
        } catch (OrderRejectedException ex) {
            throw ex;
        } catch (SQLException ex) {
            throw new OrderRejectedException(CustomBlockErrorCode.INTERNAL_ERROR, null);
        }
    }

    private void inTxVoid(TxWork<?> work) {
        inTx(conn -> {
            work.run(conn);
            return null;
        });
    }

    // ------------------------------------------------------------ command facade (same state machines, chat entry)

    public String createDraftFromCommand(String playerUuid, int resolutionEdge, String displayName, String tag) {
        var physics = new BlockPhysicsSpec(
                dev.fugu.contracts.blocks.BlockRenderLayer.SOLID, 0, false,
                dev.fugu.contracts.blocks.BlockToolKind.ANY,
                dev.fugu.contracts.blocks.BlockHardnessTier.NORMAL,
                dev.fugu.contracts.blocks.BlockBlastTier.NORMAL,
                dev.fugu.contracts.blocks.BlockPistonPolicy.IMMOVABLE);
        var action = new BlockStudioActionsV2.CreateDraftAction(tag, resolutionEdge, physics, displayName);
        createDraft(playerUuid, action);
        return truncate(("draft-" + tag).toLowerCase(java.util.Locale.ROOT), 64);
    }

    public void discardFromCommand(String playerUuid, String draftId, long baseRev, long processingGen, String tag) {
        discard(playerUuid, new BlockStudioActionsV2.DiscardDraftAction(tag, draftId, baseRev, processingGen));
    }

    public void undoFromCommand(String playerUuid, String draftId, long baseRev, long processingGen, String tag) {
        undoRedo(playerUuid, tag, draftId, baseRev, processingGen, -1);
    }

    public void redoFromCommand(String playerUuid, String draftId, long baseRev, long processingGen, String tag) {
        undoRedo(playerUuid, tag, draftId, baseRev, processingGen, +1);
    }

    public String quoteFromCommand(
            String playerUuid, dev.fugu.contracts.blocks.BlockOrderKind kind,
            String draftIdOrBlockDefId, long baseRev, String tag) {
        BlockStudioActionsV2.RequestQuoteAction action;
        if (kind == dev.fugu.contracts.blocks.BlockOrderKind.REGISTER_PAID) {
            DraftLifecycleService.DraftRow row = draftRow(draftIdOrBlockDefId);
            action = new BlockStudioActionsV2.RequestQuoteAction(
                    tag, kind, baseRev, draftIdOrBlockDefId, row.processingGen(), null);
        } else {
            action = new BlockStudioActionsV2.RequestQuoteAction(
                    tag, kind, baseRev, null, null, draftIdOrBlockDefId);
        }
        requestQuote(playerUuid, action);
        return truncate("q-" + tag, 64);
    }

    public void claimFromCommand(String playerUuid, String orderId, String tag) {
        claim(playerUuid, new BlockStudioActionsV2.ClaimOrderAction(tag, orderId));
    }

    public void publishFromCommand(String playerUuid, String blockDefId, long baseRev, long priceMinor) {
        publishTrio(playerUuid, blockDefId, baseRev, "PRIVATE", "PUBLIC", priceMinor, true);
    }

    public void unpublishFromCommand(String playerUuid, String blockDefId, long baseRev) {
        publishTrio(playerUuid, blockDefId, baseRev, "PUBLIC", "PRIVATE", null, false);
    }

    public void setPriceFromCommand(String playerUuid, String blockDefId, long baseRev,
                                    long priceMinor, String expectedVisibility, String tag) {
        setPrice(playerUuid, new BlockStudioActionsV2.SetPublicPriceAction(
                tag, blockDefId, baseRev, priceMinor,
                dev.fugu.contracts.blocks.BlockVisibility.valueOf(expectedVisibility)));
    }

    public void generalDeleteFromCommand(String playerUuid, String blockDefId, long baseRev, String tag) {
        generalDelete(playerUuid, new BlockStudioActionsV2.DeleteBlockAction(tag, blockDefId, baseRev));
    }

    /** Test/adapter seam: current draft row read inside one immediate transaction. */
    public DraftLifecycleService.DraftRow draftRow(String draftId) {
        return inTx(conn -> draftService.findDraft(conn, draftId))
                .orElseThrow(() -> new OrderRejectedException(CustomBlockErrorCode.DRAFT_NOT_FOUND, null));
    }
}
