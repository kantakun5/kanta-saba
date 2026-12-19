package dev.fugu.blocks.plugin;

import dev.fugu.blocks.anchor.EffectLaunchPermit;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.vm.VmPulsePort;
import dev.fugu.blocks.world.MonotonicOrder;
import dev.fugu.blocks.world.PhysicalBlockAuthority;
import dev.fugu.blocks.world.PulsePhysicalEvidence;
import dev.fugu.blocks.world.RegionMcaFileReader;
import dev.fugu.blocks.world.WorldCell;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Paper/DB-backed {@link VmPulsePort} (B-233b design 4.3):
 * {@link #findActivePulse} reads the live {@code active_redstone_pulses} row
 * from the single-writer DB; a DB that is unavailable or unreadable is an
 * explicit error (thrown), never an empty "no pulse" answer the VM could
 * mistake for a proved absence.
 *
 * <p>Durable pulse orchestration (Round 2 N-3): while unbound the start/extend/
 * restore requests refuse with {@link PulseOutcome#UNKNOWN} instead of
 * fabricating a success. Once {@link #bindAuthority} has wired a
 * {@link PhysicalBlockAuthority} plus a {@link PulseWorldBridge}, start/extend
 * run the authority begin/bridge-apply/live-{@code .mca}-verify/commit sequence
 * ({@code START_LIVE}/{@code EXTEND_LIVE} evidence — live only, closure kept)
 * and restore runs begin/bridge-apply/full three-point {@code .mca} verify/
 * commit ({@code RESTORE_MCA} evidence — the only closure-releasing phase).
 * Any post-begin bridge or disk failure marks the pulse intent UNKNOWN
 * (reservations and ACTIVE fence retained) and returns UNKNOWN; it never
 * reports STARTED/EXTENDED/RESTORED on hope.
 */
public final class PaperVmPulsePort implements VmPulsePort {

    /**
     * Live-world side of pulse orchestration, implemented by the plugin lane.
     *
     * <p>Contract: apply {@code targetBlockData} at the cell on the main thread,
     * stamp the chunk-PDC mirror when {@code mirrorGen >= 1} (chunk_gen =
     * {@code mirrorGen}, index intent = {@code intentId}; {@code mirrorGen <= 0}
     * means "save the live block only, stamp no new mirror"), save the chunk to
     * its {@code .mca} sector and flush, then return the applied block-data
     * string read back from the live block (a non-block-data receipt token is
     * tolerated by the caller only because the subsequent {@code .mca} proof —
     * not this return value — is authoritative). Failures must throw, never
     * return a success-looking token.
     */
    public interface PulseWorldBridge {
        String applyBlockAndSave(String worldUuid, int x, int y, int z,
                String targetBlockData, long mirrorGen, String intentId);

        Path worldFolder(String worldUuid);
    }

    /**
     * P2-4: single-timer expiry scheduler (design 4.3), bound by the plugin lane to the
     * server tick scheduler. Implementations must run {@code restoreTask} after
     * {@code delayTicks} on the main thread; a stale (pre-EXTEND) task is harmless because
     * {@link #requestRestore} generation-CAS-rejects it.
     */
    @FunctionalInterface
    public interface PulseExpiryScheduler {
        void scheduleRestore(long delayTicks, Runnable restoreTask);
    }

    private static final String LIVE_POWERED_BLOCK = "minecraft:redstone_block";

    private final Supplier<BlocksDatabase> databaseSupplier;
    private final AtomicLong pulseSequence = new AtomicLong(0L);
    /**
     * Round 7 P1: per-instance run tag (24 hex chars) embedded in every
     * durable ID derived from {@link #pulseSequence}. Without it a
     * restart resets the sequence to 0 and the first post-restart pulse
     * reissues a pulse/intent/epoch/boundary/fence ID that already
     * exists in the DB (same tick + seq), halting fail-closed at once.
     */
    private final String runTag = UUID.randomUUID().toString().replace("-", "").substring(0, 24);
    private final Set<WorldCell> activePulseCells = ConcurrentHashMap.newKeySet();
    private volatile boolean activePulseCacheLoaded = false;
    private volatile PhysicalBlockAuthority authority;
    private volatile PulseWorldBridge bridge;
    private volatile PulseExpiryScheduler expiryScheduler;
    private volatile dev.fugu.blocks.net.DbStudioActionPort.AnchorPublishPort anchorPort;
    private volatile dev.fugu.blocks.anchor.RuntimeExecutionGate executionGate;

    public PaperVmPulsePort(Supplier<BlocksDatabase> databaseSupplier) {
        this.databaseSupplier = Objects.requireNonNull(databaseSupplier, "databaseSupplier");
    }

    /** Wires the durable authority + live bridge (called once from plugin startup). */
    public void bindAuthority(PhysicalBlockAuthority authority, PulseWorldBridge bridge) {
        this.authority = Objects.requireNonNull(authority, "authority");
        this.bridge = Objects.requireNonNull(bridge, "bridge");
    }

    public boolean isAuthorityBound() {
        return authority != null && bridge != null;
    }

    /** Round 7 P1: this instance's per-run durable-ID tag (24 hex chars). */
    String runTag() {
        return runTag;
    }

    /** Wires the single expiry timer (P2-4, called once from plugin startup). */
    public void bindExpiryScheduler(PulseExpiryScheduler scheduler) {
        this.expiryScheduler = Objects.requireNonNull(scheduler, "scheduler");
    }

    /**
     * Wires the external-WAL anchor port + execution gate (B-233b Round 5
     * FENCE_GC, called once from plugin startup). While unbound the pulse
     * phases keep their pre-existing behaviour: no proven-fence release
     * before begin and no {@code COMMITTED_BOUNDARY} publication after a
     * local commit (unit-test compatibility), so a locally committed fence
     * simply stays {@code COMMITTED_AWAITING_ANCHOR}.
     */
    public void bindAnchorPort(
            dev.fugu.blocks.net.DbStudioActionPort.AnchorPublishPort anchorPort,
            dev.fugu.blocks.anchor.RuntimeExecutionGate executionGate) {
        this.anchorPort = Objects.requireNonNull(anchorPort, "anchorPort");
        this.executionGate = Objects.requireNonNull(executionGate, "executionGate");
    }

    /**
     * P1-1: reloads the in-memory pulse-owned cell set from every
     * {@code active_redstone_pulses} row. On success the set is replaced and the cache is
     * marked loaded; on a null DB or any read failure the cache is (left) marked unloaded
     * (fail-closed) and the failure is thrown. Callers on the main thread must never read
     * SQLite synchronously — they consult {@link #isCellPulseOwnedCached} instead.
     */
    public void reloadActivePulseCellsFromDb() throws SQLException {
        BlocksDatabase database = databaseSupplier.get();
        if (database == null) {
            activePulseCacheLoaded = false;
            throw new SQLException(
                    "active pulse cache reload failed: blocks DB unavailable");
        }
        Set<WorldCell> loaded = ConcurrentHashMap.newKeySet();
        try {
            synchronized (database) {
                Connection conn = database.connection();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT world_uuid, x, y, z FROM active_redstone_pulses");
                        ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        loaded.add(new WorldCell(
                                rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getInt(4)));
                    }
                }
            }
        } catch (SQLException ex) {
            activePulseCacheLoaded = false;
            throw ex;
        } catch (RuntimeException ex) {
            activePulseCacheLoaded = false;
            throw ex;
        }
        activePulseCells.clear();
        activePulseCells.addAll(loaded);
        activePulseCacheLoaded = true;
    }

    /**
     * P1-1: O(1) in-memory pulse-ownership check (no SQLite access). Fail-closed:
     * while the cache has never been successfully loaded it answers {@code true}
     * (owned) for every cell.
     */
    public boolean isCellPulseOwnedCached(WorldCell cell) {
        Objects.requireNonNull(cell, "cell");
        if (!activePulseCacheLoaded) {
            return true;
        }
        return activePulseCells.contains(cell);
    }

    @Override
    public Optional<ActivePulse> findActivePulse(
            String worldUuid, int x, int y, int z, String placementId, long placementGen) {
        BlocksDatabase database = databaseSupplier.get();
        if (database == null) {
            throw new IllegalStateException(
                    "active pulse read failed: blocks DB unavailable (unknown, not empty)");
        }
        try {
            synchronized (database) {
                Connection conn = database.connection();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT pulse_id, pulse_gen, placement_id, placement_gen, pulse_state, expires_tick"
                                + " FROM active_redstone_pulses"
                                + " WHERE world_uuid = ? AND x = ? AND y = ? AND z = ?"
                                + " AND placement_id = ? AND placement_gen = ?")) {
                    ps.setString(1, worldUuid);
                    ps.setInt(2, x);
                    ps.setInt(3, y);
                    ps.setInt(4, z);
                    ps.setString(5, placementId);
                    ps.setLong(6, placementGen);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            return Optional.empty();
                        }
                        return Optional.of(new ActivePulse(
                                rs.getString(1), rs.getLong(2), rs.getString(3), rs.getLong(4),
                                rs.getString(5), rs.getLong(6)));
                    }
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException(
                    "active pulse read failed: DB unreadable (unknown, not empty)", ex);
        }
    }

    @Override
    public PulseResult requestStart(PulseRequest request) {
        Objects.requireNonNull(request, "request");
        PhysicalBlockAuthority auth = authority;
        PulseWorldBridge worldBridge = bridge;
        if (auth == null || worldBridge == null) {
            return PulseResult.unknown("pulse-start orchestration not bound in PaperVmPulsePort: "
                    + "refusing to fabricate STARTED");
        }
        WorldCell cell = new WorldCell(request.worldUuid(), request.x(), request.y(), request.z());
        String intentId = null;
        boolean began = false;
        boolean committed = false;
        try {
            PhysicalBlockAuthority.PlacedCellInfo placed = auth.findPlacedCell(cell)
                    .orElseThrow(() -> new IllegalStateException("no placed row at " + cell));
            if (!placed.placementId().equals(request.placementId())
                    || placed.placementGen() != request.placementGen()
                    || !"ACTIVE".equals(placed.cellState())) {
                return PulseResult.rejected(PulseOutcome.REJECTED_CONFLICT,
                        "pulse start placement/state mismatch at " + cell
                                + " cell_state=" + placed.cellState());
            }
            long seq = pulseSequence.incrementAndGet();
            String pulseId = "pulse-" + request.placementId() + "-" + request.placementGen()
                    + "-" + runTag + "-" + seq + "-" + request.currentTick();
            intentId = "intent-pulse-start-" + runTag + "-" + seq;
            String boundaryId = "pls-s:" + pulseId + ":1:a1";
            long expiresTick = request.currentTick() + request.durationTicks();
            long expireEpochMs = nowMs() + request.durationTicks() * 50L;
            releaseProvenAwaitingFenceBeforeBegin(auth, cell);
            auth.beginPulseStart(new PhysicalBlockAuthority.PulseStartRequest(
                    intentId, boundaryId, cell, request.placementId(), request.placementGen(),
                    request.blockDefId(), placed.hostMaterialKey(), placed.expectedBlockData(),
                    LIVE_POWERED_BLOCK, pulseId, "fence-" + intentId, "{\"op\":\"PULSE_START\"}",
                    "{}", "{}", "epoch-pulse-" + runTag + "-" + seq, expiresTick, expireEpochMs,
                    nowSec(), nowMs()));
            began = true;
            publishPulsePreBoundary(auth, boundaryId, pulseId);
            activePulseCells.add(cell);
            String applied = applyAndSave(worldBridge, cell, LIVE_POWERED_BLOCK, 0L, intentId);
            verifyLiveBlockOnDisk(worldBridge, cell, LIVE_POWERED_BLOCK);
            PulsePhysicalEvidence evidence = new PulsePhysicalEvidence(
                    PulsePhysicalEvidence.Phase.START_LIVE, pulseId, 1L,
                    request.placementId(), request.placementGen(), request.blockDefId(), cell,
                    placed.expectedBlockData(), LIVE_POWERED_BLOCK,
                    "pre:placed=" + placed.expectedBlockData(),
                    "post:applied=" + applied + "|mca-live-block-proved",
                    false, 0L,
                    MonotonicOrder.of(Math.max(0L, request.currentTick()), System.nanoTime(), 1L));
            auth.commitPulseStart(intentId, evidence, nowMs());
            committed = true;
            publishPulseCommittedBoundaryAndReleaseFence(
                    auth, boundaryId, pulseId, "fence-" + intentId);
            scheduleExpiryRestore(request, pulseId, 1L, expiresTick);
            return PulseResult.started(pulseId, 1L);
        } catch (IllegalStateException ex) {
            if (committed) {
                // Local commit already landed: never mark UNKNOWN (the helper
                // has already halted fail-closed on an anchor publish failure).
                return PulseResult.unknown("pulse-start anchor publish failed after local commit: "
                        + ex.getMessage());
            }
            if (began) {
                markPulseUnknownQuietly(auth, intentId);
                return PulseResult.unknown("pulse-start failed after begin: " + ex.getMessage());
            }
            if (isUnknownStateFailure(auth, ex)) {
                return PulseResult.unknown("pulse-start failed: " + ex.getMessage());
            }
            return PulseResult.rejected(PulseOutcome.REJECTED_CONFLICT,
                    "pulse start rejected: " + ex.getMessage());
        } catch (Exception ex) {
            if (committed) {
                return PulseResult.unknown("pulse-start anchor publish failed after local commit: "
                        + ex.getMessage());
            }
            if (began) {
                markPulseUnknownQuietly(auth, intentId);
            }
            return PulseResult.unknown("pulse-start failed: " + ex.getMessage());
        }
    }

    @Override
    public PulseResult requestExtend(PulseRequest request) {
        Objects.requireNonNull(request, "request");
        PhysicalBlockAuthority auth = authority;
        PulseWorldBridge worldBridge = bridge;
        if (auth == null || worldBridge == null) {
            return PulseResult.unknown("pulse-extend orchestration not bound in PaperVmPulsePort: "
                    + "refusing to fabricate EXTENDED");
        }
        WorldCell cell = new WorldCell(request.worldUuid(), request.x(), request.y(), request.z());
        String intentId = null;
        boolean began = false;
        boolean committed = false;
        try {
            String pulseId = request.existingPulseId();
            long currentGen = request.existingPulseGen() == null ? 0L : request.existingPulseGen();
            PhysicalBlockAuthority.PulseCellInfo pulse = auth.findPulse(pulseId)
                    .orElseThrow(() -> new IllegalStateException("no pulse row " + pulseId));
            if (!pulse.cell().equals(cell)
                    || !pulse.placementId().equals(request.placementId())
                    || pulse.placementGen() != request.placementGen()
                    || pulse.pulseGen() != currentGen
                    || !"POWERED".equals(pulse.pulseState())) {
                return PulseResult.rejected(PulseOutcome.REJECTED_CONFLICT,
                        "pulse extend identity/state mismatch pulse=" + pulseId
                                + " state=" + pulse.pulseState() + " gen=" + pulse.pulseGen());
            }
            long newGen = currentGen + 1;
            long seq = pulseSequence.incrementAndGet();
            intentId = "intent-pulse-extend-" + runTag + "-" + seq;
            String boundaryId = "pls-e:" + pulseId + ":" + newGen + ":a1";
            long newExpiresTick = request.currentTick() + request.durationTicks();
            long newExpireEpochMs = nowMs() + request.durationTicks() * 50L;
            releaseProvenAwaitingFenceBeforeBegin(auth, cell);
            auth.beginPulseExtend(new PhysicalBlockAuthority.PulseExtendRequest(
                    pulseId, currentGen, intentId, boundaryId, cell, "fence-" + intentId,
                    "{\"op\":\"PULSE_EXTEND\"}", "{}", newExpiresTick, newExpireEpochMs,
                    nowSec(), nowMs()));
            began = true;
            publishPulsePreBoundary(auth, boundaryId, pulseId);
            String applied = applyAndSave(worldBridge, cell,
                    pulse.expectedAfterBlockData(), 0L, intentId);
            verifyLiveBlockOnDisk(worldBridge, cell, pulse.expectedAfterBlockData());
            PulsePhysicalEvidence evidence = new PulsePhysicalEvidence(
                    PulsePhysicalEvidence.Phase.EXTEND_LIVE, pulseId, newGen,
                    pulse.placementId(), pulse.placementGen(), pulse.blockDefId(), cell,
                    pulse.originalBlockData(), pulse.expectedAfterBlockData(),
                    "pre:pulse_state=POWERED",
                    "post:applied=" + applied + "|mca-live-block-proved",
                    false, 0L,
                    MonotonicOrder.of(Math.max(0L, request.currentTick()), System.nanoTime(), newGen));
            auth.commitPulseExtend(intentId, evidence, nowMs());
            committed = true;
            publishPulseCommittedBoundaryAndReleaseFence(
                    auth, boundaryId, pulseId, "fence-" + intentId);
            scheduleExpiryRestore(request, pulseId, newGen, newExpiresTick);
            return PulseResult.extended(pulseId, newGen);
        } catch (IllegalStateException ex) {
            if (committed) {
                // Local commit already landed: never mark UNKNOWN (the helper
                // has already halted fail-closed on an anchor publish failure).
                return PulseResult.unknown("pulse-extend anchor publish failed after local commit: "
                        + ex.getMessage());
            }
            if (began) {
                markPulseUnknownQuietly(auth, intentId);
                return PulseResult.unknown("pulse-extend failed after begin: " + ex.getMessage());
            }
            if (isUnknownStateFailure(auth, ex)) {
                return PulseResult.unknown("pulse-extend failed: " + ex.getMessage());
            }
            return PulseResult.rejected(PulseOutcome.REJECTED_CONFLICT,
                    "pulse extend rejected: " + ex.getMessage());
        } catch (Exception ex) {
            if (committed) {
                return PulseResult.unknown("pulse-extend anchor publish failed after local commit: "
                        + ex.getMessage());
            }
            if (began) {
                markPulseUnknownQuietly(auth, intentId);
            }
            return PulseResult.unknown("pulse-extend failed: " + ex.getMessage());
        }
    }

    @Override
    public PulseResult requestRestore(PulseRequest request) {
        Objects.requireNonNull(request, "request");
        PhysicalBlockAuthority auth = authority;
        PulseWorldBridge worldBridge = bridge;
        if (auth == null || worldBridge == null) {
            return PulseResult.unknown("pulse-restore orchestration not bound in PaperVmPulsePort: "
                    + "refusing to fabricate RESTORED");
        }
        WorldCell cell = new WorldCell(request.worldUuid(), request.x(), request.y(), request.z());
        String intentId = null;
        boolean began = false;
        boolean committed = false;
        try {
            String pulseId = request.existingPulseId();
            Long pulseGen = request.existingPulseGen();
            if (pulseId == null || pulseGen == null) {
                Optional<ActivePulse> active = findActivePulse(
                        request.worldUuid(), request.x(), request.y(), request.z(),
                        request.placementId(), request.placementGen());
                if (active.isEmpty()) {
                    return PulseResult.rejected(PulseOutcome.REJECTED_CONFLICT,
                            "pulse restore: no active pulse row at " + cell);
                }
                pulseId = active.get().pulseId();
                pulseGen = active.get().pulseGen();
            }
            final String resolvedPulseId = pulseId;
            PhysicalBlockAuthority.PulseCellInfo pulse = auth.findPulse(resolvedPulseId)
                    .orElseThrow(() -> new IllegalStateException("no pulse row " + resolvedPulseId));
            pulseId = resolvedPulseId;
            if (!pulse.cell().equals(cell)
                    || !pulse.placementId().equals(request.placementId())
                    || pulse.placementGen() != request.placementGen()
                    || pulse.pulseGen() != pulseGen.longValue()
                    || !"POWERED".equals(pulse.pulseState())) {
                return PulseResult.rejected(PulseOutcome.REJECTED_CONFLICT,
                        "pulse restore identity/state mismatch pulse=" + pulseId
                                + " state=" + pulse.pulseState() + " gen=" + pulse.pulseGen());
            }
            Optional<Long> currentMirror = auth.currentMirrorGen(cell);
            if (currentMirror.isEmpty()) {
                return PulseResult.unknown(
                        "pulse restore: chunk_sync_meta row absent for chunk of " + cell
                                + "; refusing to fabricate a fresh mirror generation");
            }
            long nextMirrorGen = currentMirror.get().longValue() + 1L;
            if (nextMirrorGen < 1L) {
                return PulseResult.unknown("pulse restore: mirror generation overflow at " + cell);
            }
            long seq = pulseSequence.incrementAndGet();
            intentId = "intent-pulse-restore-" + runTag + "-" + seq;
            String boundaryId = "pls-r:" + pulseId + ":" + pulseGen + ":a1";
            releaseProvenAwaitingFenceBeforeBegin(auth, cell);
            auth.beginPulseRestore(new PhysicalBlockAuthority.PulseRestoreRequest(
                    pulseId, pulseGen.longValue(), intentId, boundaryId, cell,
                    "fence-" + intentId, "{\"op\":\"PULSE_RESTORE\"}", "{}", nowSec(), nowMs()));
            began = true;
            publishPulsePreBoundary(auth, boundaryId, pulseId);
            String applied = applyAndSave(worldBridge, cell,
                    pulse.originalBlockData(), nextMirrorGen, intentId);
            Path folder = requireWorldFolder(worldBridge, cell.worldUuid());
            RegionMcaFileReader.Verification verification = RegionMcaFileReader
                    .verifySuccessAfterImage(folder, cell, nextMirrorGen, intentId,
                            pulse.originalBlockData());
            if (!verification.proved()) {
                throw new IllegalStateException(
                        "pulse restore .mca three-point proof failed: " + verification.violations());
            }
            RegionMcaFileReader.ChunkObservation observed = verification.observation();
            // Round 3 P2-4: restore's expected after-image is the restored ORIGINAL
            // block data (what was actually applied and .mca-proved above), not the
            // powered-block data recorded at pulse start (expectedAfterBlockData).
            PulsePhysicalEvidence evidence = new PulsePhysicalEvidence(
                    PulsePhysicalEvidence.Phase.RESTORE_MCA, pulseId, pulseGen.longValue(),
                    pulse.placementId(), pulse.placementGen(), pulse.blockDefId(), cell,
                    pulse.originalBlockData(), pulse.originalBlockData(),
                    "pre:pulse_state=POWERED",
                    "post:applied=" + applied
                            + "|mca:block=" + observed.observedBlockData()
                            + "|mirror=" + observed.observedMirrorGen()
                            + "|intent=" + observed.observedIntentId(),
                    true, nextMirrorGen,
                    MonotonicOrder.of(Math.max(0L, request.currentTick()), System.nanoTime(),
                            nextMirrorGen));
            auth.commitPulseRestore(intentId, evidence, nowMs());
            committed = true;
            publishPulseCommittedBoundaryAndReleaseFence(
                    auth, boundaryId, pulseId, "fence-" + intentId);
            activePulseCells.remove(cell);
            return PulseResult.restored(pulseId, pulseGen.longValue(), nextMirrorGen);
        } catch (IllegalStateException ex) {
            if (committed) {
                // Local commit already landed: never mark UNKNOWN (the helper
                // has already halted fail-closed on an anchor publish failure).
                return PulseResult.unknown("pulse-restore anchor publish failed after local commit: "
                        + ex.getMessage());
            }
            if (began) {
                markPulseUnknownQuietly(auth, intentId);
                return PulseResult.unknown("pulse-restore failed after begin: " + ex.getMessage());
            }
            if (isUnknownStateFailure(auth, ex)) {
                return PulseResult.unknown("pulse-restore failed: " + ex.getMessage());
            }
            return PulseResult.rejected(PulseOutcome.REJECTED_CONFLICT,
                    "pulse restore rejected: " + ex.getMessage());
        } catch (Exception ex) {
            if (committed) {
                return PulseResult.unknown("pulse-restore anchor publish failed after local commit: "
                        + ex.getMessage());
            }
            if (began) {
                markPulseUnknownQuietly(auth, intentId);
            }
            return PulseResult.unknown("pulse-restore failed: " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Round 5 FENCE_GC hand-over before a new pulse boundary begins: if the
     * cell's single blocking short-term fence is
     * {@code COMMITTED_AWAITING_ANCHOR} and its bound boundary is
     * independently proved {@code COMMITTED_BOUNDARY} in the external WAL,
     * release that fence. The local fence is read in its own short
     * transaction ({@link PhysicalBlockAuthority#findBlockingShortTermFence});
     * the WAL proof ({@code isExternallyCommitted}) is taken only after that
     * transaction has ended and never inside a held DB transaction (N-7).
     * While the anchor port is unbound, or the proof is absent, nothing is
     * released — the following {@code beginPulse*} then fails closed on the
     * still-blocking fence instead of fabricating progress.
     */
    private void releaseProvenAwaitingFenceBeforeBegin(
            PhysicalBlockAuthority auth, WorldCell cell) throws SQLException {
        var port = anchorPort;
        var gate = executionGate;
        if (port == null || gate == null) {
            return;
        }
        Optional<ShortFenceGate.Fence> found = auth.findBlockingShortTermFence(cell);
        if (found.isEmpty()) {
            return;
        }
        ShortFenceGate.Fence fence = found.get();
        if (!ShortFenceGate.STATE_AWAITING.equals(fence.fenceState())) {
            return;
        }
        if (fence.boundBoundaryId() == null) {
            return;
        }
        if (!port.isExternallyCommitted(fence.boundBoundaryId())) {
            return;
        }
        releasePulseFenceWithCheckpoint(auth, fence.fenceId());
    }

    /**
     * Round 6 P1-1: records {@code PRE_BOUNDARY(step=1, domain="PULSE")} for
     * one begun pulse phase before any world-physical effect. Called only
     * after {@code beginPulse*} has succeeded, so a conflict-refused begin
     * publishes nothing. While either anchor dependency is unbound this is
     * a no-op (pre-existing unbound unit-test behaviour).
     */
    private void publishPulsePreBoundary(
            PhysicalBlockAuthority auth, String boundaryId, String pulseId)
            throws SQLException {
        var port = anchorPort;
        var gate = executionGate;
        if (port == null || gate == null) {
            return;
        }
        EffectLaunchPermit permit = null;
        try {
            port.ensureInitialized();
            permit = port.grantPublishPermit(boundaryId, "PRE_BOUNDARY", "PULSE");
            if (permit == null) {
                throw new IllegalStateException(
                        "anchor publish permit refused for " + boundaryId);
            }
            var cp = auth.database().inImmediateTransaction(conn -> {
                var next = port.nextCheckpoint(conn, boundaryId, 1L, "PRE_BOUNDARY",
                        null, "PULSE", pulseId);
                DbStudioActionPort.insertCheckpoint(conn, next);
                return next;
            });
            port.publishCheckpoint(cp, permit);
            permit = null;
        } catch (Exception ex) {
            if (permit != null) {
                try {
                    gate.withdrawUnused(permit);
                } catch (RuntimeException ignored) {
                    // Best-effort: the halt below is the fail-closed state.
                }
            }
            gate.triggerHalt("pulse-anchor-pre-failed:" + boundaryId);
            if (ex instanceof IllegalStateException illegalState) {
                throw illegalState;
            }
            if (ex instanceof SQLException sqlException) {
                throw sqlException;
            }
            throw new IllegalStateException(
                    "pulse anchor PRE_BOUNDARY publish failed for boundary " + boundaryId
                            + ": " + ex.getMessage(), ex);
        }
    }

    /**
     * Round 5 step-6/step-7 for one locally committed pulse phase: publish
     * the {@code COMMITTED_BOUNDARY} checkpoint to the external WAL through
     * the anchor port (the same orthodox sequence as
     * {@code PaperBlockEventAdapter.publishCheckpointOnly}: ensure
     * initialized, grant the publish permit, insert the checkpoint row in a
     * short transaction, then publish it), and only once the external WAL
     * has proved the boundary, release this phase's own
     * {@code COMMITTED_AWAITING_ANCHOR} fence. A publish failure withdraws
     * the unused permit, halts the execution gate fail-closed and throws,
     * leaving the fence unreleased. While either anchor dependency is
     * unbound this is a no-op (pre-existing unbound unit-test behaviour).
     */
    private void publishPulseCommittedBoundaryAndReleaseFence(
            PhysicalBlockAuthority auth, String boundaryId, String pulseId, String fenceId)
            throws SQLException {
        var port = anchorPort;
        var gate = executionGate;
        if (port == null || gate == null) {
            return;
        }
        EffectLaunchPermit permit = null;
        try {
            port.ensureInitialized();
            permit = port.grantPublishPermit(boundaryId, "COMMITTED_BOUNDARY", "PULSE");
            if (permit == null) {
                throw new IllegalStateException(
                        "anchor publish permit refused for " + boundaryId);
            }
            var cp = auth.database().inImmediateTransaction(conn -> {
                var next = port.nextCheckpoint(conn, boundaryId, 2L, "COMMITTED_BOUNDARY",
                        "COMMITTED", "PULSE", pulseId);
                DbStudioActionPort.insertCheckpoint(conn, next);
                return next;
            });
            port.publishCheckpoint(cp, permit);
            permit = null;
            releasePulseFenceWithCheckpoint(auth, fenceId);
        } catch (Exception ex) {
            if (permit != null) {
                try {
                    gate.withdrawUnused(permit);
                } catch (RuntimeException ignored) {
                    // Best-effort: the halt below is the fail-closed state.
                }
            }
            gate.triggerHalt("pulse-anchor-publish-failed:" + boundaryId);
            if (ex instanceof IllegalStateException illegalState) {
                throw illegalState;
            }
            if (ex instanceof SQLException sqlException) {
                throw sqlException;
            }
            throw new IllegalStateException(
                    "pulse anchor publish failed for boundary " + boundaryId
                            + ": " + ex.getMessage(), ex);
        }
    }

    /**
     * Round 6 P1-2: releases one externally proved
     * {@code COMMITTED_AWAITING_ANCHOR} fence in the same transaction that
     * inserts its {@code FENCE_GC} {@code LOCAL_COMMIT} checkpoint, so the
     * canonical digest recorded by that checkpoint already includes the
     * fence release ({@code operation_fences} is a canonical table) and a
     * clean restart sees no {@code LOCAL_DB_DIGEST_MISMATCH}. While either
     * anchor dependency is unbound this is a no-op.
     */
    private void releasePulseFenceWithCheckpoint(
            PhysicalBlockAuthority auth, String fenceId) throws SQLException {
        var port = anchorPort;
        var gate = executionGate;
        if (port == null || gate == null) {
            return;
        }
        String gcBoundaryId = "fence-gc:" + fenceId;
        EffectLaunchPermit permit = null;
        try {
            port.ensureInitialized();
            permit = port.grantPublishPermit(gcBoundaryId, "LOCAL_COMMIT", "FENCE_GC");
            if (permit == null) {
                throw new IllegalStateException(
                        "anchor publish permit refused for " + gcBoundaryId);
            }
            var cp = auth.database().inImmediateTransaction(conn -> {
                ShortFenceGate.releaseCommittedAwaitingAnchor(conn, fenceId, true);
                var next = port.nextCheckpoint(conn, gcBoundaryId, 1L, "LOCAL_COMMIT",
                        "RELEASED", "FENCE_GC", fenceId);
                DbStudioActionPort.insertCheckpoint(conn, next);
                return next;
            });
            port.publishCheckpoint(cp, permit);
            permit = null;
        } catch (Exception ex) {
            if (permit != null) {
                try {
                    gate.withdrawUnused(permit);
                } catch (RuntimeException ignored) {
                    // Best-effort: the halt below is the fail-closed state.
                }
            }
            gate.triggerHalt("pulse-fence-gc-failed:" + fenceId);
            if (ex instanceof IllegalStateException illegalState) {
                throw illegalState;
            }
            if (ex instanceof SQLException sqlException) {
                throw sqlException;
            }
            throw new IllegalStateException(
                    "pulse fence GC checkpoint publish failed for fence " + fenceId
                            + ": " + ex.getMessage(), ex);
        }
    }

    /**
     * P2-4: arms the single expiry timer for a freshly committed START/EXTEND. The restore
     * request carries the committed {@code (pulseId, pulseGen)} generation, the cell /
     * placement / blockDef identity of the originating request and the committed expiry
     * tick as its current tick. If EXTEND advanced the generation in the meantime, the old
     * task's {@link #requestRestore} generation-CAS rejects it as a no-op and only the
     * latest timer restores. A null scheduler (unbound) schedules nothing.
     */
    private void scheduleExpiryRestore(
            PulseRequest request, String pulseId, long pulseGen, long expiresTick) {
        PulseExpiryScheduler scheduler = expiryScheduler;
        if (scheduler == null) {
            return;
        }
        PulseRequest restoreRequest = new PulseRequest(
                PulseRequestKind.RESTORE,
                request.worldUuid(), request.x(), request.y(), request.z(),
                request.placementId(), request.placementGen(), request.blockDefId(),
                0, request.causeOriginId(), request.chainDepth(),
                pulseId, pulseGen, expiresTick, request.physics());
        scheduler.scheduleRestore(
                Math.max(1L, request.durationTicks()),
                () -> this.requestRestore(restoreRequest));
    }

    private static String applyAndSave(
            PulseWorldBridge worldBridge, WorldCell cell, String targetBlockData,
            long mirrorGen, String intentId) {
        String applied = worldBridge.applyBlockAndSave(
                cell.worldUuid(), cell.x(), cell.y(), cell.z(), targetBlockData, mirrorGen, intentId);
        if (applied == null || applied.isBlank()) {
            throw new IllegalStateException(
                    "pulse bridge returned no applied block data for " + cell);
        }
        // A block-data-shaped return must equal the target; a bare receipt token is
        // tolerated only because the .mca proof below is authoritative.
        if (applied.contains(":") && !RegionMcaFileReader.blockDataMatches(targetBlockData, applied)) {
            throw new IllegalStateException("pulse bridge applied unexpected block: applied="
                    + applied + " target=" + targetBlockData);
        }
        return applied;
    }

    private static void verifyLiveBlockOnDisk(
            PulseWorldBridge worldBridge, WorldCell cell, String targetBlockData) {
        Path folder = requireWorldFolder(worldBridge, cell.worldUuid());
        RegionMcaFileReader.Verification verification =
                RegionMcaFileReader.verifyLiveBlock(folder, cell, targetBlockData);
        if (!verification.proved()) {
            throw new IllegalStateException("pulse live-block .mca proof failed for "
                    + cell + ": " + verification.violations());
        }
    }

    private static Path requireWorldFolder(PulseWorldBridge worldBridge, String worldUuid) {
        Path folder = worldBridge.worldFolder(worldUuid);
        if (folder == null) {
            throw new IllegalStateException("pulse bridge returned no world folder for " + worldUuid);
        }
        return folder;
    }

    /**
     * Pre-begin failures that are {@code UNKNOWN}, not genuine conflicts: a halted
     * runtime gate or an unreadable active-pulse DB read must never be downgraded
     * to a VM denial.
     */
    private static boolean isUnknownStateFailure(
            PhysicalBlockAuthority auth, IllegalStateException ex) {
        try {
            if (auth.gate().isHalted()) {
                return true;
            }
        } catch (RuntimeException ignored) {
            // Fall through to message classification.
        }
        String message = ex.getMessage();
        return message != null
                && (message.contains("HALTED") || message.startsWith("active pulse read failed"));
    }

    private void markPulseUnknownQuietly(PhysicalBlockAuthority auth, String intentId) {
        if (intentId == null) {
            return;
        }
        try {
            auth.markPulseUnknown(intentId, nowMs());
        } catch (Exception ignored) {
            // The UNKNOWN result returned to the caller still fails closed; a gate
            // halt during quarantine is retained as-is (never rebuilt/replayed).
        }
    }

    private static long nowMs() {
        return System.currentTimeMillis();
    }

    private static long nowSec() {
        return nowMs() / 1000L;
    }
}
