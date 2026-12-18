package dev.fugu.blocks.world;

import dev.fugu.blocks.anchor.EffectLaunchPermit;
import dev.fugu.blocks.anchor.NoOpClosureProof;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.PlayerLineageStore;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.model.GateState;
import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.contracts.blocks.BlockPistonPolicy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Durable physical-block authority (B-233b design 2.4): the single-writer local side of the
 * unified seven-step boundary protocol for {@code WORLD_PHYSICAL}/{@code DROP}/
 * {@code BREAK_SCRIPT}/{@code PULSE} operations. The Paper lane performs the live vanilla
 * effect and the off-thread {@code .mca}/{@code .dat} disk verification, then calls the
 * finalize methods here with the operation-specific {@link PhysicalEvidence}; this class owns
 * the {@code FINALIZE_LOCAL} transactions (intent state, lineage promotion, cell-reservation
 * deletion with row-count proof, fence {@code ACTIVE -> COMMITTED_AWAITING_ANCHOR}) and the
 * confirmed-inventory delta. External anchor publication (step 6) stays with
 * {@code AnchorPublishGate} in the plugin lane; {@link #reportAnchorSyncFailedAfterLocalCommit}
 * is the step-6 failure hook (failure class 4).
 *
 * <p>Contract discipline: {@code COMMITTED} finalizes require contract-I (success after-image)
 * evidence; {@code ABORTED} finalizes require contract-II (no-effect pre-image) evidence and
 * never promote the committed generation or the confirmed inventory. {@code UNKNOWN} keeps
 * cell reservations and the {@code ACTIVE} fence forever (never step-7 eligible).
 */
public final class PhysicalBlockAuthority {

    public enum Branch {
        COMMITTED,
        ABORTED,
        UNKNOWN
    }

    /**
     * Sentinel stored in {@code active_redstone_pulses.last_committed_boundary_id} for a
     * {@code PREPARED} pulse that has no previously committed boundary yet (P2-11). The
     * column is {@code TEXT NOT NULL} in the schema, so SQL {@code NULL} cannot be stored;
     * the empty string is the NULL-equivalent "none" marker and can never collide with a
     * real boundary id because {@link #requireBasic} rejects blank boundary ids. It is
     * replaced with the attempt's boundary id only inside the commit transaction
     * ({@link #commitPulseStart} / {@link #commitPulseExtend}).
     */
    public static final String NO_COMMITTED_BOUNDARY_ID = "";

    /** The four strict failure classes of design 2.4 step 5 (never reprocess the same event). */
    public enum FailureKind {
        /** Class 1: local TX failed before commit; rollback proved, reservations/fence retained. */
        PRE_COMMIT_ROLLBACK,
        /** Class 2: local commit outcome unknown; halted, nothing asserted about row survival. */
        LOCAL_COMMIT_OUTCOME_UNKNOWN,
        /** Class 3: UNKNOWN intent write committed, step-6 outcome unknown/failed; quarantine. */
        UNKNOWN_INTENT_COMMITTED,
        /** Class 4: normal local commit done, step-6 anchor sync failed/lost; halt, never rebuild. */
        ANCHOR_SYNC_FAILED_AFTER_LOCAL_COMMIT
    }

    public record FinalizeResult(
            String intentId, Branch branch, FailureKind failureKind, String detail) {

        public FinalizeResult {
            Objects.requireNonNull(branch, "branch");
            Objects.requireNonNull(detail, "detail");
            if (branch != Branch.UNKNOWN && failureKind != null) {
                throw new IllegalArgumentException("only UNKNOWN outcomes carry a failure kind");
            }
            if (branch == Branch.UNKNOWN && failureKind == null) {
                throw new IllegalArgumentException("UNKNOWN outcomes must classify their failure");
            }
        }

        public static FinalizeResult committed(String intentId, String detail) {
            return new FinalizeResult(intentId, Branch.COMMITTED, null, detail);
        }

        public static FinalizeResult aborted(String intentId, String detail) {
            return new FinalizeResult(intentId, Branch.ABORTED, null, detail);
        }

        public static FinalizeResult unknown(String intentId, FailureKind kind, String detail) {
            return new FinalizeResult(intentId, Branch.UNKNOWN, kind, detail);
        }
    }

    /**
     * Explicit post-commit class-4 failure (P2-10): the local DB transaction already
     * committed its terminal/reservation state, but the paired in-memory
     * confirmed-inventory update failed afterwards. The runtime gate has been halted
     * ({@code HALTED_POST_COMMIT_INVENTORY_FAILED}) before this exception is thrown, so
     * the divergence between the durable DB state and the in-memory mirror can never be
     * silently carried on with the gate still {@code OPEN}. The durable local terminal
     * is retained as-is (never rebuilt/replayed); {@link #failureKind()} classifies the
     * failure and {@link #toFinalizeResult()} exposes the same classification in the
     * {@link FinalizeResult} form used by the class-4 anchor-sync hook.
     */
    public static final class PostCommitHaltException extends IllegalStateException {

        private final String intentId;
        private final FailureKind failureKind;

        public PostCommitHaltException(
                String intentId, FailureKind failureKind, String detail, Throwable cause) {
            super(detail, cause);
            this.intentId = intentId;
            this.failureKind = Objects.requireNonNull(failureKind, "failureKind");
        }

        public String intentId() {
            return intentId;
        }

        public FailureKind failureKind() {
            return failureKind;
        }

        public FinalizeResult toFinalizeResult() {
            return FinalizeResult.unknown(intentId, failureKind, getMessage());
        }
    }

    /**
     * Pure four-class classifier. Precedence mirrors the design: a committed UNKNOWN intent
     * (class 3) and a committed local terminal followed by anchor failure (class 4) outrank
     * the pre-commit/local-unknown split, which itself requires proved rollback for class 1.
     */
    public static FailureKind classifyFailure(
            boolean rollbackProved,
            boolean localOutcomeUnknown,
            boolean unknownIntentCommitted,
            boolean localTerminalCommitted,
            boolean anchorSyncProved) {
        if (unknownIntentCommitted) {
            return FailureKind.UNKNOWN_INTENT_COMMITTED;
        }
        if (localTerminalCommitted && !anchorSyncProved) {
            return FailureKind.ANCHOR_SYNC_FAILED_AFTER_LOCAL_COMMIT;
        }
        if (rollbackProved && !localOutcomeUnknown) {
            return FailureKind.PRE_COMMIT_ROLLBACK;
        }
        return FailureKind.LOCAL_COMMIT_OUTCOME_UNKNOWN;
    }

    // ------------------------------------------------------------------ requests

    public record PlaceRequest(
            String intentId,
            String boundaryId,
            String actorUuid,
            String saveNonce,
            WorldCell cell,
            String worldKey,
            String blockDefId,
            String expectedJson,
            String payloadJson,
            String liveStateVer,
            String fenceId,
            long createdEpochSec,
            long nowEpochMs) {
        public PlaceRequest {
            requireBasic(intentId, boundaryId, fenceId);
            Objects.requireNonNull(actorUuid, "actorUuid");
            Objects.requireNonNull(saveNonce, "saveNonce");
            Objects.requireNonNull(cell, "cell");
            Objects.requireNonNull(worldKey, "worldKey");
            Objects.requireNonNull(blockDefId, "blockDefId");
            Objects.requireNonNull(expectedJson, "expectedJson");
            Objects.requireNonNull(payloadJson, "payloadJson");
            Objects.requireNonNull(liveStateVer, "liveStateVer");
        }
    }

    public record PlacedBlockData(
            String placementId,
            String worldKey,
            String blockDefId,
            long defRevision,
            String hostMaterialKey,
            String expectedBlockData,
            int stateIndex,
            String placerUuid) {
        public PlacedBlockData {
            if (placementId == null || placementId.isBlank()) {
                throw new IllegalArgumentException("placementId must not be blank");
            }
            Objects.requireNonNull(worldKey, "worldKey");
            Objects.requireNonNull(blockDefId, "blockDefId");
            if (defRevision < 1) {
                throw new IllegalArgumentException("defRevision (content_rev) must be >= 1");
            }
            Objects.requireNonNull(hostMaterialKey, "hostMaterialKey");
            Objects.requireNonNull(expectedBlockData, "expectedBlockData");
            if (stateIndex < 0 || stateIndex > 255) {
                throw new IllegalArgumentException("stateIndex must be in 0..255");
            }
        }
    }

    public enum DropMode {
        SURVIVAL_DROP,
        CREATIVE_NO_DROP,
        DO_TILE_DROPS_FALSE,
        UNMANNED_NO_TOKEN
    }

    public record BreakRequest(
            String intentId,
            String boundaryId,
            WorldCell cell,
            String placementId,
            long placementGen,
            String fenceId,
            String dropPayloadJson,
            String breakTokenJson,
            String actorUuid,
            DropMode dropMode,
            long createdEpochSec,
            long nowEpochMs) {
        public BreakRequest {
            requireBasic(intentId, boundaryId, fenceId);
            Objects.requireNonNull(cell, "cell");
            Objects.requireNonNull(placementId, "placementId");
            if (placementGen < 1) {
                throw new IllegalArgumentException("placementGen must be >= 1");
            }
            Objects.requireNonNull(dropPayloadJson, "dropPayloadJson");
            Objects.requireNonNull(dropMode, "dropMode");
        }
    }

    public record BreakBoundary1Result(
            String intentId,
            String boundaryId,
            BreakBoundaryTransitions.DropStatus dropStatus,
            BreakBoundaryTransitions.FireStatus fireStatus,
            boolean boundary1Terminal) {
    }

    public record TombstoneRequest(
            String intentId,
            String boundaryId,
            WorldCell cell,
            String placementId,
            long placementGen,
            String blockDefId,
            String fenceId,
            String payloadJson,
            String expectedJson,
            long createdEpochSec,
            long nowEpochMs) {
        public TombstoneRequest {
            requireBasic(intentId, boundaryId, fenceId);
            Objects.requireNonNull(cell, "cell");
            Objects.requireNonNull(payloadJson, "payloadJson");
            Objects.requireNonNull(expectedJson, "expectedJson");
        }
    }

    public record PistonCellMove(
            WorldCell from,
            WorldCell to,
            String placementId,
            long placementGen,
            String blockDefId,
            long defRevision,
            String hostMaterialKey,
            String expectedBlockData,
            int stateIndex,
            BlockPistonPolicy policy) {
        public PistonCellMove {
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            Objects.requireNonNull(policy, "policy");
            if (placementGen < 1) {
                throw new IllegalArgumentException("placementGen must be >= 1");
            }
        }
    }

    public record PistonMoveRequest(
            String intentId,
            String boundaryId,
            WorldCell pistonCell,
            String direction,
            UnmannedPistonEvidence.ActionKind actionKind,
            long pistonExecGen,
            String pistonOriginJson,
            List<PistonCellMove> moves,
            String fenceId,
            String payloadJson,
            long createdEpochSec,
            long nowEpochMs) {
        public PistonMoveRequest {
            requireBasic(intentId, boundaryId, fenceId);
            Objects.requireNonNull(pistonCell, "pistonCell");
            Objects.requireNonNull(actionKind, "actionKind");
            Objects.requireNonNull(pistonOriginJson, "pistonOriginJson");
            moves = List.copyOf(Objects.requireNonNull(moves, "moves"));
            if (moves.isEmpty()) {
                throw new IllegalArgumentException("moves must not be empty");
            }
            Objects.requireNonNull(payloadJson, "payloadJson");
        }
    }

    public record PulseStartRequest(
            String intentId,
            String boundaryId,
            WorldCell cell,
            String placementId,
            long placementGen,
            String blockDefId,
            String hostMaterialKey,
            String originalBlockData,
            String expectedAfterBlockData,
            String pulseId,
            String fenceId,
            String payloadJson,
            String expectedJson,
            String originJson,
            String epochId,
            long expiresTick,
            long expireEpochMs,
            long createdEpochSec,
            long nowEpochMs) {
        public PulseStartRequest {
            requireBasic(intentId, boundaryId, fenceId);
            Objects.requireNonNull(cell, "cell");
        }
    }

    public record PulseExtendRequest(
            String pulseId,
            long currentPulseGen,
            String intentId,
            String boundaryId,
            WorldCell cell,
            String fenceId,
            String payloadJson,
            String expectedJson,
            long newExpiresTick,
            long newExpireEpochMs,
            long createdEpochSec,
            long nowEpochMs) {
        public PulseExtendRequest {
            requireBasic(intentId, boundaryId, fenceId);
            Objects.requireNonNull(cell, "cell");
        }
    }

    public record PulseRestoreRequest(
            String pulseId,
            long pulseGen,
            String intentId,
            String boundaryId,
            WorldCell cell,
            String fenceId,
            String payloadJson,
            String expectedJson,
            long createdEpochSec,
            long nowEpochMs) {
        public PulseRestoreRequest {
            requireBasic(intentId, boundaryId, fenceId);
            Objects.requireNonNull(cell, "cell");
        }
    }

    // ------------------------------------------------------------------ state

    private final BlocksDatabase database;
    private final RuntimeExecutionGate gate;
    private final ConfirmedWorldInventory inventory;

    public PhysicalBlockAuthority(
            BlocksDatabase database, RuntimeExecutionGate gate, ConfirmedWorldInventory inventory) {
        this.database = Objects.requireNonNull(database, "database");
        this.gate = Objects.requireNonNull(gate, "gate");
        this.inventory = Objects.requireNonNull(inventory, "inventory");
    }

    public BlocksDatabase database() {
        return database;
    }

    public RuntimeExecutionGate gate() {
        return gate;
    }

    public ConfirmedWorldInventory inventory() {
        return inventory;
    }

    private static void requireBasic(String intentId, String boundaryId, String fenceId) {
        if (intentId == null || intentId.isBlank()) {
            throw new IllegalArgumentException("intentId must not be blank");
        }
        if (boundaryId == null || boundaryId.isBlank()) {
            throw new IllegalArgumentException("boundaryId must not be blank");
        }
        if (fenceId == null || fenceId.isBlank()) {
            throw new IllegalArgumentException("fenceId must not be blank");
        }
    }

    private void requireNotHalted() {
        if (gate.isHalted()) {
            throw new IllegalStateException(
                    "runtime gate HALTED (reason=" + gate.haltReason().orElse("?") + ")");
        }
    }

    /**
     * P2-10 halt classifier for failures AFTER a local DB commit: the durable state is
     * already committed (terminal intent / reservation / fence awaiting anchor), so the
     * failure cannot roll back and must not leak as an unclassified exception with the
     * gate still OPEN. Halts the runtime and returns the explicit class-4 exception to
     * throw (local terminal committed, downstream sync of the in-memory mirror failed).
     */
    private PostCommitHaltException postCommitHalt(
            String intentId, String operation, RuntimeException cause) {
        gate.triggerHalt("HALTED_POST_COMMIT_INVENTORY_FAILED");
        return new PostCommitHaltException(
                intentId,
                FailureKind.ANCHOR_SYNC_FAILED_AFTER_LOCAL_COMMIT,
                operation + ": local DB commit already succeeded but the post-commit"
                        + " confirmed-inventory update failed; classified as class-4"
                        + " ANCHOR_SYNC_FAILED_AFTER_LOCAL_COMMIT and halted"
                        + " (durable local terminal retained, never rebuilt/replayed): "
                        + cause.getMessage(),
                cause);
    }

    /**
     * Runs a post-commit in-memory inventory/mirror update (P2-10). Any runtime failure
     * is re-classified via {@link #postCommitHalt} instead of leaking unclassified while
     * the gate stays OPEN.
     */
    private void runPostCommitInventoryUpdate(
            String intentId, String operation, Runnable update) {
        try {
            update.run();
        } catch (RuntimeException e) {
            throw postCommitHalt(intentId, operation, e);
        }
    }

    /** Grants a LINEARIZABLE_LOCAL permit through the single runtime gate (boundary 1). */
    public Optional<EffectLaunchPermit> grantLocalPermit(
            String boundaryId, String stageKind, String effectKind, String attemptId,
            boolean drainTerminable) {
        return gate.grantPermit(boundaryId, stageKind, effectKind,
                EffectLaunchPermit.PathKind.LINEARIZABLE_LOCAL, attemptId, drainTerminable);
    }

    /** Linearises new work picked before the live effect (O(1), no I/O under the gate lock). */
    public RuntimeExecutionGate.LinearizeResult linearizeNewWork(EffectLaunchPermit permit) {
        Objects.requireNonNull(permit, "permit");
        return gate.linearizeLocalCommitOrEffect(
                permit, permit.boundHaltEpoch(), RuntimeExecutionGate.LinearizePurpose.NEW_WORK);
    }

    /**
     * P2-7: admission for one physical boundary in this authority. Every begin/commit
     * method grants a {@code LINEARIZABLE_LOCAL} permit and linearises it as
     * {@code NEW_WORK} before any physical/DB work, so a {@code DRAINING}/{@code HALTED}
     * gate rejects new physical work at the boundary (grant is refused outside OPEN and
     * {@code NEW_WORK} linearisation is refused while DRAINING) instead of racing a
     * drain/halt transition with only a {@code requireNotHalted()} check. The permit is
     * an internal admission token for this method call only: {@code drainTerminable=true}
     * lets this same boundary retire in its own {@code finally} while draining, it never
     * admits new work (grant + NEW_WORK linearise still refuse). On refusal the permit
     * (if one was granted) is retired before the exception escapes, so no live permit leaks.
     */
    private EffectLaunchPermit acquireLinearizedPermit(
            String boundaryId, String stageKind, String attemptId) {
        Optional<EffectLaunchPermit> granted = grantLocalPermit(
                boundaryId, stageKind, "WORLD_PHYSICAL", attemptId, true);
        if (granted.isEmpty()) {
            throw new IllegalStateException(
                    "runtime gate " + gate.state() + " rejects new physical work at boundary "
                            + boundaryId + " (DRAINING/HALTED admit no new permits)");
        }
        EffectLaunchPermit permit = granted.get();
        RuntimeExecutionGate.LinearizeResult result = linearizeNewWork(permit);
        if (result != RuntimeExecutionGate.LinearizeResult.LINEARIZED) {
            retirePermit(permit);
            throw new IllegalStateException(
                    "physical boundary linearisation rejected at boundary " + boundaryId
                            + ": " + result + " (gate=" + gate.state() + ")");
        }
        return permit;
    }

    /**
     * P2-7: retires an internal admission permit on every exit path of its boundary
     * method (success, validation/DB failure, post-commit halt), keeping
     * {@code gate.livePermitCount() == 0} between calls. This authority performs no
     * step-6 anchor publication (that stays with {@code AnchorPublishGate} in the plugin
     * lane under its own permit), so no anchor proof exists here to retire COMMITTED
     * under: a linearised permit is sealed {@code SEALED_UNKNOWN} (the only outcome the
     * gate accepts for a started permit without anchor proof; sealing retires it from
     * the live registry in every gate state) and a never-started permit retires
     * {@code FAILED_PRE_HANDOFF}, with the opposite outcome as fallback. Sealing this
     * internal token never rewrites durable state: committed intents/fences stay
     * {@code COMMITTED_AWAITING_ANCHOR} for the plugin lane. Best-effort only — a gate
     * that halted before linearisation may refuse retirement of a never-started permit
     * by design, and that refusal must never mask the boundary's own outcome.
     */
    private void retirePermit(EffectLaunchPermit permit) {
        if (permit == null || permit.isRetired() || permit.retiredOutcome() != null) {
            return;
        }
        try {
            RuntimeExecutionGate.PermitOutcome outcome = permit.everStarted()
                    ? RuntimeExecutionGate.PermitOutcome.SEALED_UNKNOWN
                    : RuntimeExecutionGate.PermitOutcome.FAILED_PRE_HANDOFF;
            if (gate.retire(permit, outcome, 0L, null)
                    != RuntimeExecutionGate.RetireResult.RETIRED) {
                RuntimeExecutionGate.PermitOutcome fallback = outcome
                        == RuntimeExecutionGate.PermitOutcome.SEALED_UNKNOWN
                        ? RuntimeExecutionGate.PermitOutcome.FAILED_PRE_HANDOFF
                        : RuntimeExecutionGate.PermitOutcome.SEALED_UNKNOWN;
                if (gate.retire(permit, fallback, 0L, null)
                        != RuntimeExecutionGate.RetireResult.RETIRED) {
                    gate.withdrawUnused(permit);
                }
            }
        } catch (RuntimeException ignored) {
            // Never mask the boundary outcome with a retirement refusal.
        }
    }

    /**
     * P1-2: idempotently creates the {@code chunk_sync_meta} row for a first-ever chunk
     * inside the caller's transaction, so the first mirror advance on a chunk with no
     * pre-existing meta row can CAS from genesis generation 0 instead of rolling back
     * (and halting) on "row absent". Fitted strictly to the real schema in
     * {@code BlocksSchemaDdl} ({@code world_key}, {@code chunk_gen}, {@code mirror_gen}
     * and {@code content_version} are {@code NOT NULL} with no defaults, so the insert
     * supplies {@code world_key} and genesis zeroes): an existing row — including its
     * stored {@code world_key} and generations — is left untouched ({@code INSERT OR IGNORE}).
     */
    static void ensureChunkSyncMetaRow(
            Connection conn, String worldUuid, String worldKey, int chunkX, int chunkZ)
            throws SQLException {
        Objects.requireNonNull(conn, "conn");
        Objects.requireNonNull(worldUuid, "worldUuid");
        Objects.requireNonNull(worldKey, "worldKey");
        if (worldUuid.isBlank() || worldKey.isBlank()) {
            throw new IllegalArgumentException("worldUuid/worldKey must not be blank");
        }
        exec(conn,
                "INSERT OR IGNORE INTO chunk_sync_meta(world_uuid, chunk_x, chunk_z, world_key,"
                        + " chunk_gen, mirror_gen, content_version) VALUES (?, ?, ?, ?, 0, 0, 0)",
                worldUuid, chunkX, chunkZ, worldKey);
    }

    /** Mints the step-7 no-op closure proof for an ABORTED (never-started) permit close. */
    public NoOpClosureProof noopProofFor(
            EffectLaunchPermit permit, PhysicalEvidence evidence, long anchorSeq) {
        Objects.requireNonNull(evidence, "evidence");
        return NoOpClosureProof.forPermit(permit, evidence.sha256(), anchorSeq);
    }

    // ===================================================================== PLACE

    /**
     * Step 1 ({@code BEGIN_BOUNDARY}) for PLACE in one transaction: lineage reservation
     * allocation (first-ever place atomically creates the {@code player_asset_generations}
     * parent row {@code next=2/min=0} together with reservation gen 1), the intent row, its
     * cell, the cell reservation and the short fence. The confirmed inventory is untouched.
     */
    public PlayerLineageStore.ReservationRow beginPlace(PlaceRequest req) throws SQLException {
        Objects.requireNonNull(req, "req");
        EffectLaunchPermit permit = acquireLinearizedPermit(
                req.boundaryId(), "PLACE_BEGIN", req.intentId());
        try {
            return beginPlaceInternal(req);
        } finally {
            retirePermit(permit);
        }
    }

    private PlayerLineageStore.ReservationRow beginPlaceInternal(PlaceRequest req) throws SQLException {
        requireNotHalted();
        PlayerLineageStore.ReservationRow reservation = database.inImmediateTransaction(conn -> {
            PlayerLineageStore.ReservationRow row = PlayerLineageStore.allocateReservation(
                    conn, req.actorUuid(), "PLACE", req.intentId(), req.saveNonce(), req.nowEpochMs());
            insertIntent(conn, new IntentSpec(req.intentId(), req.boundaryId(), req.cell(),
                    req.actorUuid(), row.reservedGen(), row.lineageFingerprint(), req.liveStateVer(),
                    null, null, "PLACE", req.payloadJson(), req.createdEpochSec()));
            insertIntentCells(conn, req.intentId(),
                    List.of(new IntentCellSpec(req.cell(), req.blockDefId(), req.expectedJson())));
            insertCellReservations(conn, req.intentId(), List.of(req.cell()));
            ShortFenceGate.acquireShortTerm(conn, req.fenceId(), req.cell().resourceKey(),
                    "WORLD_PHYSICAL", req.intentId(), null, req.boundaryId(), 1L);
            return row;
        });
        runPostCommitInventoryUpdate(req.intentId(), "beginPlace",
                () -> inventory.beginAttempt(req.intentId(), req.cell()));
        return reservation;
    }

    /**
     * Step 3 ({@code WORLD_OBSERVED}): intent {@code RESERVED -> WORLD_OBSERVED} and, in the
     * same transaction, lineage reservation {@code RESERVED -> SUBMITTED} (never either alone).
     */
    public void markPlaceWorldObservedSubmitted(
            String intentId, String actorUuid, long reservedGen, long nowEpochMs) throws SQLException {
        IntentRow intent = requireIntent(intentId);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                intent.boundaryId(), "PLACE_WORLD_OBSERVED", intentId);
        try {
            markPlaceWorldObservedSubmittedInternal(intentId, actorUuid, reservedGen, nowEpochMs);
        } finally {
            retirePermit(permit);
        }
    }

    private void markPlaceWorldObservedSubmittedInternal(
            String intentId, String actorUuid, long reservedGen, long nowEpochMs) throws SQLException {
        requireNotHalted();
        database.inImmediateTransactionVoid(conn -> {
            updateIntentState(conn, intentId, "WORLD_OBSERVED", null,
                    Set.of("RESERVED"));
            PlayerLineageStore.markSubmitted(conn, actorUuid, reservedGen, nowEpochMs);
        });
    }

    /** Contract I: committed PLACE (placed row + lineage promotion + inventory add). */
    public FinalizeResult commitPlaceCommitted(
            String intentId, PlacedBlockData placed, PlayerPhysicalEvidence evidence,
            String trackedStateDigest, long nowEpochMs) throws SQLException {
        Objects.requireNonNull(placed, "placed");
        IntentRow intentForPermit = requireIntent(intentId);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                intentForPermit.boundaryId(), "PLACE_COMMIT", intentId);
        try {
            return commitPlaceCommittedInternal(
                    intentId, placed, evidence, trackedStateDigest, nowEpochMs);
        } finally {
            retirePermit(permit);
        }
    }

    private FinalizeResult commitPlaceCommittedInternal(
            String intentId, PlacedBlockData placed, PlayerPhysicalEvidence evidence,
            String trackedStateDigest, long nowEpochMs) throws SQLException {
        Objects.requireNonNull(evidence, "evidence");
        evidence.validate();
        requireNotHalted();
        if (evidence.contract() != PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE) {
            throw new IllegalArgumentException(
                    "commitPlaceCommitted requires contract-I SUCCESS_AFTER_IMAGE evidence");
        }
        if (!"PLACE".equals(evidence.opKind())) {
            throw new IllegalArgumentException("commitPlaceCommitted requires PLACE evidence");
        }
        IntentRow intent = requireIntent(intentId);
        if (!intent.opKind().equals("PLACE")) {
            throw new IllegalStateException("intent is not PLACE: " + intent.opKind());
        }
        WorldCell cell = intentCell(intentId);
        if (evidence.allCells().size() != 1 || !evidence.allCells().get(0).equals(cell)) {
            throw new IllegalArgumentException("evidence cells do not match the intent cell");
        }
        if (queryPlaced(intent.worldUuid(), cell.x(), cell.y(), cell.z()).isPresent()) {
            throw new IllegalStateException("cell already has a placed_blocks row: " + cell);
        }
        // P-2 #11: prove the in-memory confirmed-inventory add cannot collide BEFORE
        // the DB transaction commits — a collision here must leave no placed_blocks row.
        inventory.validateCommittedDelta(
                Set.of(ConfirmedWorldInventory.ConfirmedCell.of(
                        cell, placed.placementId(), 1L, placed.blockDefId(), placed.defRevision())),
                Set.of());
        // Round 3 lane tie-in: the Paper lane stamps freshMirrorGen = DB current + 1 and
        // proves it in .mca (contract I); the DB mirror_gen must advance to that proved
        // generation in this TX, otherwise it stays at genesis 0 and every later
        // place/break on the chunk re-derives generation 1.
        long proofMirrorGen = evidence.regionMcaProofs().stream()
                .filter(p -> p.chunkX() == cell.chunkX() && p.chunkZ() == cell.chunkZ())
                .mapToLong(RegionMcaProof::mirrorGen)
                .max().orElse(0L);
        database.inImmediateTransactionVoid(conn -> {
            // P1-2: first-ever chunk gets its chunk_sync_meta row (genesis gen 0) in this TX.
            ensureChunkSyncMetaRow(conn, cell.worldUuid(), placed.worldKey(),
                    cell.chunkX(), cell.chunkZ());
            advanceChunkMirrorIfFresh(conn, cell.worldUuid(), placed.worldKey(),
                    cell.chunkX(), cell.chunkZ(), proofMirrorGen);
            exec(conn, "INSERT INTO placed_blocks(world_uuid, x, y, z, world_key, chunk_x, chunk_z,"
                            + " placement_id, placement_gen, block_def_id, def_revision,"
                            + " host_material_key, expected_block_data, state_index, placer_uuid,"
                            + " cell_state, placed_epoch_sec)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?)",
                    cell.worldUuid(), cell.x(), cell.y(), cell.z(), placed.worldKey(),
                    cell.chunkX(), cell.chunkZ(), placed.placementId(), placed.blockDefId(),
                    placed.defRevision(), placed.hostMaterialKey(), placed.expectedBlockData(),
                    placed.stateIndex(), placed.placerUuid(), intent.createdEpochSec());
            finalizeIntentCommitted(conn, intent, evidence.toJson());
            deleteCellReservationsChecked(conn, intentId);
            PlayerLineageStore.commitGeneration(conn, intent.actorUuid(), intent.expectedGen(),
                    intentId, "PLACE", trackedStateDigest, nowEpochMs);
            markFenceAwaitingAnchor(conn, intent.boundaryId());
        });
        runPostCommitInventoryUpdate(intentId, "commitPlaceCommitted", () -> {
            inventory.applyCommittedDelta(
                    Set.of(ConfirmedWorldInventory.ConfirmedCell.of(
                            cell, placed.placementId(), 1L, placed.blockDefId(), placed.defRevision())),
                    Set.of());
            inventory.endAttemptAfterCommit(intentId);
        });
        return FinalizeResult.committed(intentId, "PLACE committed (contract I)");
    }

    /** Contract II: aborted PLACE (NO_EFFECT lineage, inventory/generation untouched). */
    public FinalizeResult abortPlace(
            String intentId, PlayerPhysicalEvidence evidence, long nowEpochMs) throws SQLException {
        Objects.requireNonNull(evidence, "evidence");
        IntentRow intentForPermit = requireIntent(intentId);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                intentForPermit.boundaryId(), "PLACE_ABORT", intentId);
        try {
            return abortPlaceInternal(intentId, evidence, nowEpochMs);
        } finally {
            retirePermit(permit);
        }
    }

    private FinalizeResult abortPlaceInternal(
            String intentId, PlayerPhysicalEvidence evidence, long nowEpochMs) throws SQLException {
        evidence.validate();
        requireNotHalted();
        if (evidence.contract() != PhysicalEvidence.ProofContract.NO_EFFECT_PRE_IMAGE) {
            throw new IllegalArgumentException(
                    "abortPlace requires contract-II NO_EFFECT_PRE_IMAGE evidence");
        }
        if (!"PLACE".equals(evidence.opKind())) {
            throw new IllegalArgumentException("abortPlace requires PLACE evidence");
        }
        IntentRow intent = requireIntent(intentId);
        if (!intent.opKind().equals("PLACE")) {
            throw new IllegalStateException("intent is not PLACE: " + intent.opKind());
        }
        database.inImmediateTransactionVoid(conn -> {
            updateIntentState(conn, intentId, "ABORTED", evidence.toJson(),
                    Set.of("RESERVED", "WORLD_OBSERVED", "MIRROR_PENDING"));
            // NO_EFFECT from either pre-submit or post-submit state; generation stays burned.
            String state = queryReservationState(conn, intent.actorUuid(), intent.expectedGen());
            if ("RESERVED".equals(state)) {
                PlayerLineageStore.markNoEffect(conn, intent.actorUuid(), intent.expectedGen(), nowEpochMs);
            } else if ("SUBMITTED".equals(state)) {
                PlayerLineageStore.transitionReservationState(conn, intent.actorUuid(),
                        intent.expectedGen(), "SUBMITTED", "NO_EFFECT", nowEpochMs);
            } else {
                throw new IllegalStateException("reservation state cannot NO_EFFECT-close: " + state);
            }
            deleteCellReservationsChecked(conn, intentId);
            markFenceAwaitingAnchor(conn, intent.boundaryId());
        });
        runPostCommitInventoryUpdate(intentId, "abortPlace",
                () -> inventory.endAttemptWithoutDelta(intentId));
        return FinalizeResult.aborted(intentId, "PLACE aborted (contract II, no-effect)");
    }

    // ===================================================================== generic finalize helpers

    /**
     * Marks an intent UNKNOWN (failure class 3 once this write commits): cell reservations and
     * the ACTIVE fence are retained, the lineage reservation (if any) goes UNKNOWN, and the
     * confirmed inventory is unchanged. UNKNOWN is never step-7 eligible.
     */
    public FinalizeResult markIntentUnknown(String intentId, long nowEpochMs) throws SQLException {
        IntentRow intentForPermit = requireIntent(intentId);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                intentForPermit.boundaryId(), "INTENT_UNKNOWN", intentId);
        try {
            return markIntentUnknownInternal(intentId, nowEpochMs);
        } finally {
            retirePermit(permit);
        }
    }

    private FinalizeResult markIntentUnknownInternal(String intentId, long nowEpochMs)
            throws SQLException {
        requireNotHalted();
        IntentRow intent = requireIntent(intentId);
        database.inImmediateTransactionVoid(conn -> {
            updateIntentState(conn, intentId, "UNKNOWN", null,
                    Set.of("RESERVED", "WORLD_OBSERVED", "MIRROR_PENDING"));
            if (intent.actorUuid() != null && intent.expectedGen() != null) {
                PlayerLineageStore.markUnknown(
                        conn, intent.actorUuid(), intent.expectedGen(), nowEpochMs);
            }
            assertFenceStillActive(conn, intent.boundaryId());
        });
        return FinalizeResult.unknown(intentId, FailureKind.UNKNOWN_INTENT_COMMITTED,
                "intent UNKNOWN committed; reservations and ACTIVE fence retained");
    }

    /**
     * Failure class 2 hook: the local commit outcome could not be determined. Halts the whole
     * runtime and asserts nothing about surviving rows (read-back classification decides later).
     */
    public FinalizeResult reportLocalCommitOutcomeUnknown(String intentId) {
        gate.triggerHalt("HALTED_LOCAL_COMMIT_OUTCOME_UNKNOWN");
        return FinalizeResult.unknown(intentId, FailureKind.LOCAL_COMMIT_OUTCOME_UNKNOWN,
                "local commit outcome unknown; runtime halted, reservations retained in DB state");
    }

    /**
     * Failure class 4 hook: a normal local terminal commit already happened (intent
     * COMMITTED/ABORTED, fence COMMITTED_AWAITING_ANCHOR) but step-6 anchor sync failed or its
     * response was lost. Halts the runtime and never recreates cell reservations.
     */
    public FinalizeResult reportAnchorSyncFailedAfterLocalCommit(String intentId) throws SQLException {
        IntentRow intent = requireIntent(intentId);
        if (!"COMMITTED".equals(intent.state()) && !"ABORTED".equals(intent.state())) {
            throw new IllegalStateException(
                    "class-4 requires a locally COMMITTED/ABORTED intent, got " + intent.state());
        }
        Connection conn = database.connection();
        String fenceId = fenceIdByBoundary(conn, intent.boundaryId());
        ShortFenceGate.Fence fence = ShortFenceGate.requireFence(conn, fenceId);
        if (!ShortFenceGate.STATE_AWAITING.equals(fence.fenceState())) {
            throw new IllegalStateException(
                    "class-4 requires fence COMMITTED_AWAITING_ANCHOR, got " + fence.fenceState());
        }
        if (countCellReservations(conn, intentId) != 0) {
            throw new IllegalStateException(
                    "committed intent must have zero cell_reservations (never recreate them)");
        }
        gate.triggerHalt("HALTED_ANCHOR_SYNC_FAILED");
        return FinalizeResult.unknown(intentId, FailureKind.ANCHOR_SYNC_FAILED_AFTER_LOCAL_COMMIT,
                "local terminal committed but anchor sync failed; halted, no reservation rebuild");
    }

    /**
     * Releases a {@code COMMITTED_AWAITING_ANCHOR} short fence after its COMMITTED_BOUNDARY was
     * independently proved in the external WAL (step 7 / FENCE_GC bookkeeping; the caller owns
     * the proof, this method refuses to release without it).
     */
    public void releaseFenceAfterAnchorProved(String fenceId) throws SQLException {
        database.inImmediateTransactionVoid(conn ->
                ShortFenceGate.releaseCommittedAwaitingAnchor(conn, fenceId, true));
    }

    /**
     * Short-TX read of the single blocking short-term fence on {@code cell}
     * (B-233b Round 5 FENCE_GC hand-over): returns the {@code ACTIVE} or
     * {@code COMMITTED_AWAITING_ANCHOR} fence on the cell's resource key, if
     * any. This is a pure local-DB read inside its own short transaction —
     * no external WAL read happens here (N-7); the caller takes the external
     * {@code COMMITTED_BOUNDARY} proof only after this transaction has ended.
     */
    public Optional<ShortFenceGate.Fence> findBlockingShortTermFence(WorldCell cell)
            throws SQLException {
        Objects.requireNonNull(cell, "cell");
        return database.inImmediateTransaction(conn ->
                ShortFenceGate.findBlockingShortTerm(conn, cell.resourceKey()));
    }

    // ===================================================================== BREAK (3 boundaries)

    /**
     * Boundary 1 ({@code WORLD_PHYSICAL}) via {@code commitBreakOnce}: CAS-deletes the placed
     * row exactly once (a second call finds no row and fails), then in the same transaction
     * writes the committed BREAK intent, {@code drop_ledger} and {@code break_script_audit}.
     * Unmanned/tokenless/creative drops terminate completely here as
     * {@code SKIP} + {@code NOT_ELIGIBLE_PRE_BOUNDARY} (both boundary ids NULL); eligible
     * breaks start {@code PENDING}/{@code PENDING}.
     */
    public BreakBoundary1Result commitBreakOnce(
            BreakRequest req, PlayerPhysicalEvidence evidence) throws SQLException {
        Objects.requireNonNull(req, "req");
        EffectLaunchPermit permit = acquireLinearizedPermit(
                req.boundaryId(), "BREAK_BOUNDARY1", req.intentId());
        try {
            return commitBreakOnceInternal(req, evidence);
        } finally {
            retirePermit(permit);
        }
    }

    private BreakBoundary1Result commitBreakOnceInternal(
            BreakRequest req, PlayerPhysicalEvidence evidence) throws SQLException {
        Objects.requireNonNull(evidence, "evidence");
        evidence.validate();
        requireNotHalted();
        if (evidence.contract() != PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE) {
            throw new IllegalArgumentException(
                    "commitBreakOnce requires contract-I evidence (the break really happened)");
        }
        if (!"BREAK".equals(evidence.opKind())) {
            throw new IllegalArgumentException("commitBreakOnce requires BREAK evidence");
        }
        PlacedRow placed = queryPlaced(req.cell().worldUuid(), req.cell().x(), req.cell().y(), req.cell().z())
                .orElseThrow(() -> new IllegalStateException(
                        "commitBreakOnce: no placed_blocks row at " + req.cell()
                                + " (already broken or never placed — second break rejected)"));
        if (!placed.placementId().equals(req.placementId()) || placed.placementGen() != req.placementGen()) {
            throw new IllegalStateException("commitBreakOnce placement identity mismatch");
        }
        if (!"ACTIVE".equals(placed.cellState())) {
            throw new IllegalStateException("commitBreakOnce requires ACTIVE cell, got " + placed.cellState());
        }
        if (isCellClosedByPulse(req.cell())) {
            throw new IllegalStateException("cell is pulse-owned (POWERED closure); break rejected");
        }
        ConfirmedWorldInventory.ConfirmedCell confirmed = ConfirmedWorldInventory.ConfirmedCell.of(
                req.cell(), placed.placementId(), placed.placementGen(), placed.blockDefId(),
                placed.defRevision());
        if (!inventory.contains(confirmed)) {
            throw new IllegalStateException(
                    "confirmed inventory does not hold the placed cell (pre-image divergence)");
        }
        boolean dropEligible = req.dropMode() == DropMode.SURVIVAL_DROP
                && req.breakTokenJson() != null && !req.breakTokenJson().isBlank();
        BreakBoundaryTransitions.DropStatus dropStatus = dropEligible
                ? BreakBoundaryTransitions.DropStatus.PENDING
                : BreakBoundaryTransitions.DropStatus.SKIP;
        BreakBoundaryTransitions.FireStatus fireStatus = dropEligible
                ? BreakBoundaryTransitions.FireStatus.PENDING
                : BreakBoundaryTransitions.FireStatus.NOT_ELIGIBLE_PRE_BOUNDARY;
        // Round 3 lane tie-in: same mirror advance as PLACE — the .mca-proved fresh
        // generation (DB current + 1 in the Paper lane) becomes the DB mirror_gen.
        long proofMirrorGen = evidence.regionMcaProofs().stream()
                .filter(p -> p.chunkX() == req.cell().chunkX()
                        && p.chunkZ() == req.cell().chunkZ())
                .mapToLong(RegionMcaProof::mirrorGen)
                .max().orElse(0L);
        database.inImmediateTransactionVoid(conn -> {
            // P1-2: a break on a chunk whose meta row was never created gets genesis row here.
            ensureChunkSyncMetaRow(conn, req.cell().worldUuid(), placed.worldKey(),
                    req.cell().chunkX(), req.cell().chunkZ());
            advanceChunkMirrorIfFresh(conn, req.cell().worldUuid(), placed.worldKey(),
                    req.cell().chunkX(), req.cell().chunkZ(), proofMirrorGen);
            insertIntent(conn, new IntentSpec(req.intentId(), req.boundaryId(), req.cell(),
                    req.actorUuid(), null, null, null, null, null, "BREAK",
                    req.dropPayloadJson(), req.createdEpochSec()));
            insertIntentCells(conn, req.intentId(), List.of(new IntentCellSpec(
                    req.cell(), placed.blockDefId(), placed.expectedBlockData())));
            insertCellReservations(conn, req.intentId(), List.of(req.cell()));
            ShortFenceGate.acquireShortTerm(conn, req.fenceId(), req.cell().resourceKey(),
                    "WORLD_PHYSICAL", req.intentId(), null, req.boundaryId(), 1L);
            int deleted = exec(conn,
                    "DELETE FROM placed_blocks WHERE world_uuid = ? AND x = ? AND y = ? AND z = ?"
                            + " AND placement_id = ? AND placement_gen = ? AND cell_state = 'ACTIVE'",
                    req.cell().worldUuid(), req.cell().x(), req.cell().y(), req.cell().z(),
                    req.placementId(), req.placementGen());
            if (deleted != 1) {
                throw new IllegalStateException("commitBreakOnce CAS deleted rows=" + deleted);
            }
            updateIntentState(conn, req.intentId(), "COMMITTED", evidence.toJson(), Set.of("RESERVED"));
            exec(conn, "INSERT INTO drop_ledger(intent_id, drop_boundary_id, placement_id,"
                            + " placement_gen, block_def_id, payload_json, status)"
                            + " VALUES (?, NULL, ?, ?, ?, ?, ?)",
                    req.intentId(), req.placementId(), req.placementGen(), placed.blockDefId(),
                    req.dropPayloadJson(), dropStatus.name());
            exec(conn, "INSERT INTO break_script_audit(intent_id, script_boundary_id, placement_id,"
                            + " placement_gen, block_def_id, prev_def_revision, prev_cell_state,"
                            + " old_world_uuid, old_x, old_y, old_z, actor_uuid, break_token_json,"
                            + " drop_status_snapshot, fire_status, reason_code, updated_epoch_ms)"
                            + " VALUES (?, NULL, ?, ?, ?, ?, 'ACTIVE', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    req.intentId(), req.placementId(), req.placementGen(), placed.blockDefId(),
                    placed.defRevision(), req.cell().worldUuid(), req.cell().x(), req.cell().y(),
                    req.cell().z(), req.actorUuid(), req.breakTokenJson(), dropStatus.name(),
                    fireStatus.name(), "BOUNDARY1_" + dropStatus.name(), req.nowEpochMs());
            deleteCellReservationsChecked(conn, req.intentId());
            markFenceAwaitingAnchor(conn, req.boundaryId());
        });
        runPostCommitInventoryUpdate(req.intentId(), "commitBreakOnce", () -> {
            inventory.applyCommittedDelta(Set.of(), Set.of(confirmed));
            inventory.endAttemptAfterCommit(req.intentId());
        });
        return new BreakBoundary1Result(req.intentId(), req.boundaryId(), dropStatus, fireStatus,
                dropStatus == BreakBoundaryTransitions.DropStatus.SKIP);
    }

    /** Boundary 2 begin: {@code PENDING -> SUBMITTED} with its own DROP boundary + fence. */
    public void advanceDropToSubmitted(
            String placementId, long placementGen, String dropBoundaryId, String fenceId)
            throws SQLException {
        EffectLaunchPermit permit = acquireLinearizedPermit(
                dropBoundaryId, "DROP_SUBMIT", dropBoundaryId);
        try {
            advanceDropToSubmittedInternal(placementId, placementGen, dropBoundaryId, fenceId);
        } finally {
            retirePermit(permit);
        }
    }

    private void advanceDropToSubmittedInternal(
            String placementId, long placementGen, String dropBoundaryId, String fenceId)
            throws SQLException {
        requireNotHalted();
        BreakBoundaryTransitions.DropStatus current = queryDropStatus(placementId, placementGen);
        BreakBoundaryTransitions.assertDropTransition(
                current, BreakBoundaryTransitions.DropStatus.SUBMITTED);
        database.inImmediateTransactionVoid(conn -> {
            int updated = exec(conn,
                    "UPDATE drop_ledger SET status = 'SUBMITTED', drop_boundary_id = ?"
                            + " WHERE placement_id = ? AND placement_gen = ? AND status = 'PENDING'",
                    dropBoundaryId, placementId, placementGen);
            if (updated != 1) {
                throw new IllegalStateException("drop SUBMITTED CAS failed rows=" + updated);
            }
            ShortFenceGate.acquireShortTerm(conn, fenceId,
                    "drop:" + placementId + ":" + placementGen, "DROP", dropBoundaryId, null,
                    dropBoundaryId, 1L);
        });
    }

    /** Boundary 2 normal terminal: {@code SUBMITTED -> OBSERVED}, fence awaits anchor proof. */
    public FinalizeResult commitDropObserved(
            String placementId, long placementGen, String dropBoundaryId) throws SQLException {
        EffectLaunchPermit permit = acquireLinearizedPermit(
                dropBoundaryId, "DROP_OBSERVED", dropBoundaryId);
        try {
            return commitDropObservedInternal(placementId, placementGen, dropBoundaryId);
        } finally {
            retirePermit(permit);
        }
    }

    private FinalizeResult commitDropObservedInternal(
            String placementId, long placementGen, String dropBoundaryId) throws SQLException {
        requireNotHalted();
        BreakBoundaryTransitions.DropStatus current = queryDropStatus(placementId, placementGen);
        BreakBoundaryTransitions.assertDropTransition(
                current, BreakBoundaryTransitions.DropStatus.OBSERVED);
        database.inImmediateTransactionVoid(conn -> {
            int updated = exec(conn,
                    "UPDATE drop_ledger SET status = 'OBSERVED' WHERE placement_id = ?"
                            + " AND placement_gen = ? AND status = 'SUBMITTED'"
                            + " AND drop_boundary_id = ?",
                    placementId, placementGen, dropBoundaryId);
            if (updated != 1) {
                throw new IllegalStateException("drop OBSERVED CAS failed rows=" + updated);
            }
            markFenceAwaitingAnchor(conn, dropBoundaryId);
        });
        return FinalizeResult.committed(dropBoundaryId, "drop OBSERVED (boundary 2 terminal)");
    }

    /** Boundary 2 unknown terminal: {@code SUBMITTED -> UNKNOWN}, DROP fence stays ACTIVE. */
    public FinalizeResult commitDropUnknown(
            String placementId, long placementGen, String dropBoundaryId) throws SQLException {
        EffectLaunchPermit permit = acquireLinearizedPermit(
                dropBoundaryId, "DROP_UNKNOWN", dropBoundaryId);
        try {
            return commitDropUnknownInternal(placementId, placementGen, dropBoundaryId);
        } finally {
            retirePermit(permit);
        }
    }

    private FinalizeResult commitDropUnknownInternal(
            String placementId, long placementGen, String dropBoundaryId) throws SQLException {
        requireNotHalted();
        BreakBoundaryTransitions.DropStatus current = queryDropStatus(placementId, placementGen);
        BreakBoundaryTransitions.assertDropTransition(
                current, BreakBoundaryTransitions.DropStatus.UNKNOWN);
        database.inImmediateTransactionVoid(conn -> {
            int updated = exec(conn,
                    "UPDATE drop_ledger SET status = 'UNKNOWN' WHERE placement_id = ?"
                            + " AND placement_gen = ? AND status = 'SUBMITTED'"
                            + " AND drop_boundary_id = ?",
                    placementId, placementGen, dropBoundaryId);
            if (updated != 1) {
                throw new IllegalStateException("drop UNKNOWN CAS failed rows=" + updated);
            }
            assertFenceStillActive(conn, dropBoundaryId);
        });
        return FinalizeResult.unknown(dropBoundaryId, FailureKind.UNKNOWN_INTENT_COMMITTED,
                "drop UNKNOWN committed; DROP fence/publish closure retained (entry-2/entry-3 only)");
    }

    /** Boundary 3 normal entry step 1: {@code PENDING -> BOUNDARY_RESERVED} (+OBSERVED snapshot). */
    public void reserveBreakScriptBoundary(
            String placementId, long placementGen, String scriptBoundaryId, String fenceId,
            long nowEpochMs) throws SQLException {
        EffectLaunchPermit permit = acquireLinearizedPermit(
                scriptBoundaryId, "BREAK_SCRIPT_RESERVE", scriptBoundaryId);
        try {
            reserveBreakScriptBoundaryInternal(
                    placementId, placementGen, scriptBoundaryId, fenceId, nowEpochMs);
        } finally {
            retirePermit(permit);
        }
    }

    private void reserveBreakScriptBoundaryInternal(
            String placementId, long placementGen, String scriptBoundaryId, String fenceId,
            long nowEpochMs) throws SQLException {
        requireNotHalted();
        BreakBoundaryTransitions.DropStatus drop = queryDropStatus(placementId, placementGen);
        BreakBoundaryTransitions.FireStatus fire = queryFireStatus(placementId, placementGen);
        if (!BreakBoundaryTransitions.canStartBoundary3Normal(fire, drop)) {
            throw new IllegalStateException(
                    "boundary 3 requires PENDING + OBSERVED, got fire=" + fire + " drop=" + drop);
        }
        BreakBoundaryTransitions.assertFireTransition(
                fire, BreakBoundaryTransitions.FireStatus.BOUNDARY_RESERVED);
        database.inImmediateTransactionVoid(conn -> {
            int updated = exec(conn,
                    "UPDATE break_script_audit SET fire_status = 'BOUNDARY_RESERVED',"
                            + " script_boundary_id = ?, drop_status_snapshot = 'OBSERVED',"
                            + " updated_epoch_ms = ? WHERE placement_id = ? AND placement_gen = ?"
                            + " AND fire_status = 'PENDING'",
                    scriptBoundaryId, nowEpochMs, placementId, placementGen);
            if (updated != 1) {
                throw new IllegalStateException("break script reserve CAS failed rows=" + updated);
            }
            ShortFenceGate.acquireShortTerm(conn, fenceId,
                    "brk:" + placementId + ":" + placementGen, "BREAK_SCRIPT", scriptBoundaryId,
                    null, scriptBoundaryId, 1L);
        });
    }

    /**
     * Boundary 3 re-authorization denial: {@code -> DENIED_POST_BOUNDARY}.
     * Legal from {@code BOUNDARY_RESERVED} (pre-execution re-authorization) and from
     * {@code EXECUTING} only for a zero-effect denial: {@code executedActions} is
     * threaded into the executed-aware guard checked against the live fire status
     * inside the closing transaction, so {@code EXECUTING -> DENIED_POST_BOUNDARY}
     * with {@code executedActions > 0} is rejected by this CAS layer itself (a
     * partial execution must close as UNKNOWN_PARTIAL, never as a denial).
     */
    public void denyBreakScriptPostBoundary(
            String placementId, long placementGen, int executedActions, long nowEpochMs)
            throws SQLException {
        String scriptBoundaryId = queryScriptBoundaryId(placementId, placementGen);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                scriptBoundaryId, "BREAK_SCRIPT_DENY", scriptBoundaryId);
        try {
            denyBreakScriptPostBoundaryInternal(
                    placementId, placementGen, executedActions, nowEpochMs);
        } finally {
            retirePermit(permit);
        }
    }

    private void denyBreakScriptPostBoundaryInternal(
            String placementId, long placementGen, int executedActions, long nowEpochMs)
            throws SQLException {
        if (executedActions < 0) {
            throw new IllegalArgumentException("executedActions must be >= 0: " + executedActions);
        }
        requireNotHalted();
        String boundaryId = queryScriptBoundaryId(placementId, placementGen);
        database.inImmediateTransactionVoid(conn -> {
            BreakBoundaryTransitions.FireStatus fire = queryFireStatusOn(conn, placementId, placementGen);
            BreakBoundaryTransitions.assertFireTransition(
                    fire, BreakBoundaryTransitions.FireStatus.DENIED_POST_BOUNDARY, executedActions);
            updateFireStatus(conn, placementId, placementGen, fire,
                    BreakBoundaryTransitions.FireStatus.DENIED_POST_BOUNDARY, nowEpochMs);
            markFenceAwaitingAnchor(conn, boundaryId);
        });
    }

    public void markBreakScriptExecuting(
            String placementId, long placementGen, long nowEpochMs) throws SQLException {
        String scriptBoundaryId = queryScriptBoundaryId(placementId, placementGen);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                scriptBoundaryId, "BREAK_SCRIPT_EXECUTING", scriptBoundaryId);
        try {
            markBreakScriptExecutingInternal(placementId, placementGen, nowEpochMs);
        } finally {
            retirePermit(permit);
        }
    }

    private void markBreakScriptExecutingInternal(
            String placementId, long placementGen, long nowEpochMs) throws SQLException {
        requireNotHalted();
        BreakBoundaryTransitions.FireStatus fire = queryFireStatus(placementId, placementGen);
        BreakBoundaryTransitions.assertFireTransition(
                fire, BreakBoundaryTransitions.FireStatus.EXECUTING);
        database.inImmediateTransactionVoid(conn -> updateFireStatus(conn, placementId, placementGen,
                BreakBoundaryTransitions.FireStatus.BOUNDARY_RESERVED,
                BreakBoundaryTransitions.FireStatus.EXECUTING, nowEpochMs));
    }

    /** Boundary 3 success: {@code EXECUTING -> FIRED} (only after the single VM execution). */
    public void commitBreakScriptFired(
            String placementId, long placementGen, long nowEpochMs) throws SQLException {
        String scriptBoundaryId = queryScriptBoundaryId(placementId, placementGen);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                scriptBoundaryId, "BREAK_SCRIPT_FIRED", scriptBoundaryId);
        try {
            commitBreakScriptFiredInternal(placementId, placementGen, nowEpochMs);
        } finally {
            retirePermit(permit);
        }
    }

    private void commitBreakScriptFiredInternal(
            String placementId, long placementGen, long nowEpochMs) throws SQLException {
        requireNotHalted();
        String boundaryId = queryScriptBoundaryId(placementId, placementGen);
        BreakBoundaryTransitions.FireStatus fire = queryFireStatus(placementId, placementGen);
        BreakBoundaryTransitions.assertFireTransition(
                fire, BreakBoundaryTransitions.FireStatus.FIRED);
        database.inImmediateTransactionVoid(conn -> {
            updateFireStatus(conn, placementId, placementGen,
                    BreakBoundaryTransitions.FireStatus.EXECUTING,
                    BreakBoundaryTransitions.FireStatus.FIRED, nowEpochMs);
            markFenceAwaitingAnchor(conn, boundaryId);
        });
    }

    /**
     * Boundary 3 partial/unknown: {@code EXECUTING -> UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY}.
     * This label is not a never-fired proof: the BREAK_SCRIPT fence stays ACTIVE and the
     * asset/definition protection is retained (no replay, no step-7 release).
     */
    public FinalizeResult markBreakScriptUnknownPartial(
            String placementId, long placementGen, long nowEpochMs) throws SQLException {
        String scriptBoundaryId = queryScriptBoundaryId(placementId, placementGen);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                scriptBoundaryId, "BREAK_SCRIPT_UNKNOWN", scriptBoundaryId);
        try {
            return markBreakScriptUnknownPartialInternal(placementId, placementGen, nowEpochMs);
        } finally {
            retirePermit(permit);
        }
    }

    private FinalizeResult markBreakScriptUnknownPartialInternal(
            String placementId, long placementGen, long nowEpochMs) throws SQLException {
        requireNotHalted();
        String boundaryId = queryScriptBoundaryId(placementId, placementGen);
        BreakBoundaryTransitions.FireStatus fire = queryFireStatus(placementId, placementGen);
        BreakBoundaryTransitions.assertFireTransition(
                fire, BreakBoundaryTransitions.FireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY);
        database.inImmediateTransactionVoid(conn -> {
            updateFireStatus(conn, placementId, placementGen,
                    BreakBoundaryTransitions.FireStatus.EXECUTING,
                    BreakBoundaryTransitions.FireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY,
                    nowEpochMs);
            assertFenceStillActive(conn, boundaryId);
        });
        return FinalizeResult.unknown(boundaryId, FailureKind.UNKNOWN_INTENT_COMMITTED,
                "break script UNKNOWN_PARTIAL committed; fence ACTIVE retained, never replayed");
    }

    /**
     * Entry 2 with the full coordinator-equivalent pre-inspection (P-2 #3), all inside
     * the single closing transaction: {@code PENDING (NULL) + drop UNKNOWN}, gate
     * {@code OPEN}, drop-boundary anchor confirmed, zero old
     * {@code BREAK_SCRIPT} {@code PRE_BOUNDARY} checkpoints for this placement, and zero
     * blocking {@code brk:} / {@code brk-reconcile:} short fences. Any residue rejects
     * with no new boundary id and no fence acquired; the old {@code drop:} fence is
     * never touched and the VM is never entered.
     *
     * <p>There is deliberately no legacy overload and no caller-supplied gate state:
     * the gate is read live via {@code gate.state()} inside the DB transaction, and
     * anything other than {@code OPEN} (including {@code DRAINING} and {@code HALTED})
     * rejects before any fence/boundary write.
     */
    public FinalizeResult closePendingAfterDropUnknown(
            String placementId, long placementGen, String reconcileBoundaryId, String fenceId,
            long nowEpochMs, boolean dropBoundaryAnchorConfirmed)
            throws SQLException {
        EffectLaunchPermit permit = acquireLinearizedPermit(
                reconcileBoundaryId, "BREAK_SCRIPT_ENTRY2", reconcileBoundaryId);
        try {
            return closePendingAfterDropUnknownInternal(placementId, placementGen,
                    reconcileBoundaryId, fenceId, nowEpochMs, dropBoundaryAnchorConfirmed);
        } finally {
            retirePermit(permit);
        }
    }

    private FinalizeResult closePendingAfterDropUnknownInternal(
            String placementId, long placementGen, String reconcileBoundaryId, String fenceId,
            long nowEpochMs, boolean dropBoundaryAnchorConfirmed)
            throws SQLException {
        database.inImmediateTransactionVoid(c -> {
            GateState liveGateState = gate.state();
            if (liveGateState != GateState.OPEN) {
                throw new IllegalStateException(
                        "entry 2 requires gate OPEN, got live gate.state()=" + liveGateState
                                + " (DRAINING/HALTED reject)");
            }
            BreakBoundaryTransitions.DropStatus drop = queryDropStatusOn(c, placementId, placementGen);
            BreakBoundaryTransitions.FireStatus fire = queryFireStatusOn(c, placementId, placementGen);
            if (!BreakBoundaryTransitions.canStartReconcilerEntry2(fire, drop)) {
                throw new IllegalStateException(
                        "entry 2 requires PENDING + UNKNOWN drop, got fire=" + fire + " drop=" + drop);
            }
            BreakBoundaryTransitions.assertFireTransition(
                    fire, BreakBoundaryTransitions.FireStatus.ABORTED_NO_REPLAY_PRE_EXEC);
            if (!dropBoundaryAnchorConfirmed) {
                throw new IllegalStateException("entry 2 requires confirmed drop-boundary anchor");
            }
            long preCount = countBreakScriptPreCheckpoints(c, placementId, placementGen);
            if (preCount != 0) {
                throw new IllegalStateException(
                        "old BREAK_SCRIPT PRE_BOUNDARY checkpoints exist (" + preCount
                                + "); entry 2 must not create a new id — delegate to entry 3");
            }
            long residue = ShortFenceGate.countBlockingShortTerm(
                    c, "brk:" + placementId + ":" + placementGen)
                    + ShortFenceGate.countBlockingShortTerm(
                            c, "brk-reconcile:" + placementId + ":" + placementGen);
            if (residue != 0) {
                throw new IllegalStateException(
                        "old BREAK_SCRIPT fence residue exists (" + residue
                                + "); entry 2 must not create a new id — delegate to entry 3");
            }
            ShortFenceGate.acquireShortTerm(c, fenceId,
                    "brk-reconcile:" + placementId + ":" + placementGen, "BREAK_SCRIPT",
                    reconcileBoundaryId, null, reconcileBoundaryId, 1L);
            int updated = exec(c,
                    "UPDATE break_script_audit SET fire_status = 'ABORTED_NO_REPLAY_PRE_EXEC',"
                            + " script_boundary_id = ?, reason_code = 'RECONCILED_AFTER_DROP_UNKNOWN',"
                            + " updated_epoch_ms = ? WHERE placement_id = ? AND placement_gen = ?"
                            + " AND fire_status = 'PENDING' AND script_boundary_id IS NULL",
                    reconcileBoundaryId, nowEpochMs, placementId, placementGen);
            if (updated != 1) {
                throw new IllegalStateException("entry-2 close CAS failed rows=" + updated);
            }
            markFenceAwaitingAnchor(c, reconcileBoundaryId);
        });
        return FinalizeResult.committed(reconcileBoundaryId,
                "entry-2 reconciler closed PENDING after DROP UNKNOWN (VM never entered)");
    }

    // ===================================================================== TOMBSTONE_STONE

    public void beginTombstoneStone(TombstoneRequest req) throws SQLException {
        Objects.requireNonNull(req, "req");
        EffectLaunchPermit permit = acquireLinearizedPermit(
                req.boundaryId(), "TOMBSTONE_BEGIN", req.intentId());
        try {
            beginTombstoneStoneInternal(req);
        } finally {
            retirePermit(permit);
        }
    }

    private void beginTombstoneStoneInternal(TombstoneRequest req) throws SQLException {
        requireNotHalted();
        PlacedRow placed = queryPlaced(req.cell().worldUuid(), req.cell().x(), req.cell().y(), req.cell().z())
                .orElseThrow(() -> new IllegalStateException("tombstone: no placed row at " + req.cell()));
        if (!placed.placementId().equals(req.placementId())
                || placed.placementGen() != req.placementGen()
                || !"TOMBSTONE_PENDING".equals(placed.cellState())) {
            throw new IllegalStateException("tombstone requires the TOMBSTONE_PENDING placement row");
        }
        database.inImmediateTransactionVoid(conn -> {
            insertIntent(conn, new IntentSpec(req.intentId(), req.boundaryId(), req.cell(),
                    null, null, null, null, null, null, "TOMBSTONE_STONE", req.payloadJson(),
                    req.createdEpochSec()));
            insertIntentCells(conn, req.intentId(),
                    List.of(new IntentCellSpec(req.cell(), req.blockDefId(), req.expectedJson())));
            insertCellReservations(conn, req.intentId(), List.of(req.cell()));
            ShortFenceGate.acquireShortTerm(conn, req.fenceId(), req.cell().resourceKey(),
                    "WORLD_PHYSICAL", req.intentId(), null, req.boundaryId(), 1L);
        });
        runPostCommitInventoryUpdate(req.intentId(), "beginTombstoneStone",
                () -> inventory.beginAttempt(req.intentId(), req.cell()));
    }

    /**
     * Commits the stone replacement. The evidence's delete-audit fields must equal the durable
     * {@code block_defs.deleted_*} columns (the definition-deletion transaction is the only
     * source); the cell must still be {@code TOMBSTONE_PENDING} with zero active pulses.
     */
    public FinalizeResult commitTombstoneStone(
            String intentId, TombstoneStoneEvidence evidence, long nowEpochMs) throws SQLException {
        Objects.requireNonNull(evidence, "evidence");
        IntentRow intentForPermit = requireIntent(intentId);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                intentForPermit.boundaryId(), "TOMBSTONE_COMMIT", intentId);
        try {
            return commitTombstoneStoneInternal(intentId, evidence, nowEpochMs);
        } finally {
            retirePermit(permit);
        }
    }

    private FinalizeResult commitTombstoneStoneInternal(
            String intentId, TombstoneStoneEvidence evidence, long nowEpochMs) throws SQLException {
        evidence.validate();
        requireNotHalted();
        IntentRow intent = requireIntent(intentId);
        if (!"TOMBSTONE_STONE".equals(intent.opKind())) {
            throw new IllegalStateException("intent is not TOMBSTONE_STONE: " + intent.opKind());
        }
        WorldCell cell = intentCell(intentId);
        if (!cell.equals(evidence.targetCell())) {
            throw new IllegalArgumentException("evidence targetCell does not match the intent cell");
        }
        PlacedRow placed = queryPlaced(cell.worldUuid(), cell.x(), cell.y(), cell.z())
                .orElseThrow(() -> new IllegalStateException("tombstone: placed row vanished"));
        if (!placed.placementId().equals(evidence.placementId())
                || placed.placementGen() != evidence.placementGen()
                || !"TOMBSTONE_PENDING".equals(placed.cellState())) {
            throw new IllegalStateException("tombstone placement/cell_state mismatch");
        }
        if (countPulsesAtCell(cell) != 0 || evidence.preExecutionProof().activePulseCount() != 0) {
            throw new IllegalStateException("tombstone stone requires activePulseCount == 0");
        }
        ConfirmedWorldInventory.ConfirmedCell confirmed = ConfirmedWorldInventory.ConfirmedCell.of(
                cell, placed.placementId(), placed.placementGen(), placed.blockDefId(),
                placed.defRevision());
        if (!inventory.contains(confirmed)) {
            throw new IllegalStateException("confirmed inventory lacks the tombstone cell");
        }
        database.inImmediateTransactionVoid(conn -> {
            // Durable definition-deletion facts (NOT the excluded audit log).
            String[] defFacts = queryDeletedDefFacts(conn, evidence.blockDefId());
            long contentRev = Long.parseLong(defFacts[0]);
            String lifecycle = defFacts[1];
            String deletedKind = defFacts[2];
            String deletedBoundary = defFacts[3];
            if (!"DELETED_TOMBSTONE".equals(lifecycle)
                    || contentRev != evidence.deletedDefRevision()
                    || !evidence.deleteAuditActorKind().name().equals(deletedKind)
                    || !evidence.deleteAuditBoundaryId().equals(deletedBoundary)) {
                throw new IllegalStateException(
                        "tombstone evidence does not match durable block_defs.deleted_* facts");
            }
            if (!placed.blockDefId().equals(evidence.blockDefId())) {
                throw new IllegalStateException("tombstone blockDefId mismatch with placed row");
            }
            String worldKey = placed.worldKey();
            // P1-2: ensure the chunk meta row in this TX before the mirror advance below.
            ensureChunkSyncMetaRow(conn, cell.worldUuid(), worldKey, cell.chunkX(), cell.chunkZ());
            int deleted = exec(conn,
                    "DELETE FROM placed_blocks WHERE world_uuid = ? AND x = ? AND y = ? AND z = ?"
                            + " AND placement_id = ? AND placement_gen = ?"
                            + " AND cell_state = 'TOMBSTONE_PENDING'",
                    cell.worldUuid(), cell.x(), cell.y(), cell.z(),
                    evidence.placementId(), evidence.placementGen());
            if (deleted != 1) {
                throw new IllegalStateException("tombstone CAS deleted rows=" + deleted);
            }
            finalizeIntentCommitted(conn, intent, evidence.toJson());
            deleteCellReservationsChecked(conn, intentId);
            markFenceAwaitingAnchor(conn, intent.boundaryId());
            updateChunkMirror(conn, cell.worldUuid(), worldKey, cell.chunkX(), cell.chunkZ(),
                    evidence.postExecutionProof().newChunkMirrorGen());
        });
        runPostCommitInventoryUpdate(intentId, "commitTombstoneStone", () -> {
            inventory.applyCommittedDelta(Set.of(), Set.of(confirmed));
            inventory.endAttemptAfterCommit(intentId);
        });
        return FinalizeResult.committed(intentId, "TOMBSTONE_STONE committed (stone replaced)");
    }

    /**
     * P2-1: deterministic pre-effect abort for a begun {@code TOMBSTONE_STONE}. Only an
     * unterminated ({@code RESERVED}/{@code WORLD_OBSERVED}/{@code MIRROR_PENDING})
     * TOMBSTONE_STONE intent may be aborted this way: in one {@code BEGIN IMMEDIATE} TX the
     * intent goes {@code ABORTED} (the schema CHECK requires non-empty {@code evidence_json}
     * for ABORTED, so the reason is stored as a small JSON object), its cell reservations are
     * deleted with the row-count proof, and its short fence is moved
     * {@code ACTIVE -> COMMITTED_AWAITING_ANCHOR -> RELEASED} through the existing
     * {@link ShortFenceGate} transitions inside the same TX (the intermediate state is never
     * visible outside the TX and the resource key is free for an immediate retry). The caller
     * asserts no physical (stone-replacement) effect has happened yet. After the TX the
     * in-flight attempt is ended, so the same cell can be begun again with no PK/fence clash.
     */
    public void abortTombstoneStoneBeforePhysicalEffect(String intentId, String reason)
            throws SQLException {
        IntentRow intentForPermit = requireIntent(intentId);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                intentForPermit.boundaryId(), "TOMBSTONE_ABORT_PRE_EFFECT", intentId);
        try {
            abortTombstoneStoneBeforePhysicalEffectInternal(intentId, reason);
        } finally {
            retirePermit(permit);
        }
    }

    private void abortTombstoneStoneBeforePhysicalEffectInternal(String intentId, String reason)
            throws SQLException {
        requireNotHalted();
        IntentRow intent = requireIntent(intentId);
        if (!"TOMBSTONE_STONE".equals(intent.opKind())) {
            throw new IllegalStateException(
                    "abortTombstoneStoneBeforePhysicalEffect requires a TOMBSTONE_STONE intent, got "
                            + intent.opKind());
        }
        if ("COMMITTED".equals(intent.state()) || "ABORTED".equals(intent.state())
                || "UNKNOWN".equals(intent.state())) {
            throw new IllegalStateException(
                    "TOMBSTONE_STONE intent already terminal (" + intent.state() + "): " + intentId);
        }
        String evidenceJson = tombstoneTerminalEvidenceJson(
                "ABORTED_BEFORE_PHYSICAL_EFFECT", reason);
        database.inImmediateTransactionVoid(conn -> {
            updateIntentState(conn, intentId, "ABORTED", evidenceJson,
                    Set.of("RESERVED", "WORLD_OBSERVED", "MIRROR_PENDING"));
            deleteCellReservationsChecked(conn, intentId);
            String fenceId = fenceIdByBoundary(conn, intent.boundaryId());
            ShortFenceGate.markCommittedAwaitingAnchor(conn, fenceId, intent.boundaryId());
            ShortFenceGate.releaseCommittedAwaitingAnchor(conn, fenceId, true);
        });
        runPostCommitInventoryUpdate(intentId, "abortTombstoneStoneBeforePhysicalEffect",
                () -> inventory.endAttemptAfterCommit(intentId));
    }

    /**
     * P2-1: post-effect UNKNOWN quarantine for a begun {@code TOMBSTONE_STONE} whose physical
     * effect may already have started when the failure occurred. In one
     * {@code BEGIN IMMEDIATE} TX the intent goes {@code UNKNOWN}; per design 2.4/4.3 (same
     * convention as {@link #markPulseUnknown}) the cell reservations and the {@code ACTIVE}
     * short fence are retained (never deleted/released here), so the cell stays closed to
     * any retry until manual reconciliation.
     */
    public void markTombstoneStoneUnknown(String intentId, String reason) throws SQLException {
        IntentRow intentForPermit = requireIntent(intentId);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                intentForPermit.boundaryId(), "TOMBSTONE_UNKNOWN", intentId);
        try {
            markTombstoneStoneUnknownInternal(intentId, reason);
        } finally {
            retirePermit(permit);
        }
    }

    private void markTombstoneStoneUnknownInternal(String intentId, String reason)
            throws SQLException {
        requireNotHalted();
        IntentRow intent = requireIntent(intentId);
        if (!"TOMBSTONE_STONE".equals(intent.opKind())) {
            throw new IllegalStateException(
                    "markTombstoneStoneUnknown requires a TOMBSTONE_STONE intent, got "
                            + intent.opKind());
        }
        if ("COMMITTED".equals(intent.state()) || "ABORTED".equals(intent.state())
                || "UNKNOWN".equals(intent.state())) {
            throw new IllegalStateException(
                    "TOMBSTONE_STONE intent already terminal (" + intent.state() + "): " + intentId);
        }
        String evidenceJson = tombstoneTerminalEvidenceJson(
                "UNKNOWN_AFTER_PHYSICAL_EFFECT", reason);
        database.inImmediateTransactionVoid(conn -> {
            updateIntentState(conn, intentId, "UNKNOWN", evidenceJson,
                    Set.of("RESERVED", "WORLD_OBSERVED", "MIRROR_PENDING"));
            assertFenceStillActive(conn, intent.boundaryId());
        });
    }

    /** Minimal JSON evidence for the P2-1 tombstone terminals (fits the TEXT column/CHECK). */
    private static String tombstoneTerminalEvidenceJson(String outcome, String reason) {
        String safeReason = reason == null ? "" : reason
                .replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
        return "{\"op\":\"TOMBSTONE_STONE\",\"outcome\":\"" + outcome
                + "\",\"reason\":\"" + safeReason + "\"}";
    }

    // ===================================================================== PISTON_MOVE

    /**
     * Begins a proven-{@code MOVABLE} unmanned piston move: pure protection verdict first
     * ({@code BREAK_ON_PUSH}/{@code IMMOVABLE}/unloaded/quarantined/pulse/other-intent all
     * reject), then intent + input/output cell reservations + fence in one transaction.
     */
    public void beginPistonMove(PistonMoveRequest req) throws SQLException {
        Objects.requireNonNull(req, "req");
        EffectLaunchPermit permit = acquireLinearizedPermit(
                req.boundaryId(), "PISTON_BEGIN", req.intentId());
        try {
            beginPistonMoveInternal(req);
        } finally {
            retirePermit(permit);
        }
    }

    private void beginPistonMoveInternal(PistonMoveRequest req) throws SQLException {
        requireNotHalted();
        // Round 2 N-1: a chained push (A->B, B->C) reuses B as both destination and
        // source. Duplicate sources/destinations inside one request are still illegal
        // (two blocks cannot vacate or land on the same cell), but a destination that
        // is itself a vacating source of this same request is legal and must not be
        // rejected as "occupied" nor inserted twice into intent_cells.
        Set<WorldCell> distinctSources = new LinkedHashSet<>();
        Set<WorldCell> distinctDestinations = new LinkedHashSet<>();
        Map<WorldCell, PistonCellMove> vacatingBySource = new LinkedHashMap<>();
        for (PistonCellMove move : req.moves()) {
            if (move.from().equals(move.to())) {
                throw new IllegalArgumentException("piston move source equals destination: " + move.from());
            }
            if (!distinctSources.add(move.from())) {
                throw new IllegalArgumentException("duplicate piston source cell: " + move.from());
            }
            if (!distinctDestinations.add(move.to())) {
                throw new IllegalArgumentException("duplicate piston destination cell: " + move.to());
            }
            vacatingBySource.put(move.from(), move);
        }
        List<PistonProtection.CellFact> facts = new ArrayList<>();
        for (PistonCellMove move : req.moves()) {
            if (!move.from().worldUuid().equals(move.to().worldUuid())
                    || !move.from().worldUuid().equals(req.pistonCell().worldUuid())) {
                throw new IllegalArgumentException("piston move must stay in the piston world");
            }
            if (move.policy() != BlockPistonPolicy.MOVABLE) {
                throw new IllegalArgumentException(
                        "Wave-2 unmanned piston requires MOVABLE, got " + move.policy());
            }
            PlacedRow from = queryPlaced(move.from().worldUuid(), move.from().x(), move.from().y(),
                    move.from().z()).orElseThrow(() -> new IllegalStateException(
                    "piston source has no placed row: " + move.from()));
            if (!from.placementId().equals(move.placementId())
                    || !"ACTIVE".equals(from.cellState())) {
                throw new IllegalStateException("piston source placement/state mismatch");
            }
            Optional<PlacedRow> occupant = queryPlaced(move.to().worldUuid(), move.to().x(),
                    move.to().y(), move.to().z());
            if (occupant.isPresent()) {
                // Chained push: the occupant may stay only when it is the vacating
                // source of another move in this same request (same placement, ACTIVE).
                PistonCellMove vacating = vacatingBySource.get(move.to());
                PlacedRow occ = occupant.get();
                if (vacating == null
                        || !occ.placementId().equals(vacating.placementId())
                        || occ.placementGen() != vacating.placementGen()
                        || !"ACTIVE".equals(occ.cellState())) {
                    throw new IllegalStateException("piston destination occupied: " + move.to());
                }
            }
            // P-2 #2: the source cell gets the same live facts as the destination —
            // pulse ownership (POWERED/PREPARED/...) and other unfinished intents are
            // actually queried, so a POWERED MOVABLE source can never begin a move.
            facts.add(PistonProtection.CellFact.customChecked(move.from(), move.policy(),
                    true, false,
                    isCellClosedByPulse(move.from()),
                    countUnfinishedIntentsAt(move.from()) > 0));
            facts.add(new PistonProtection.CellFact(move.to(), null, true, false,
                    isCellClosedByPulse(move.to()),
                    countUnfinishedIntentsAt(move.to()) > 0, null));
        }
        if (PistonProtection.evaluatePistonBegin(facts) != PistonProtection.PistonDecision.ALLOW_MOVE) {
            throw new IllegalStateException("piston begin protection verdict: PROTECT_CANCEL");
        }
        database.inImmediateTransactionVoid(conn -> {
            insertIntent(conn, new IntentSpec(req.intentId(), req.boundaryId(), req.pistonCell(),
                    null, null, null, null, req.pistonExecGen(), req.pistonOriginJson(),
                    "PISTON_MOVE", req.payloadJson(), req.createdEpochSec()));
            // Round 2 N-1: dedupe per cell before INSERT so the intent_cells PK
            // (intent_id, world_uuid, x, y, z) can never see B twice for A->B, B->C.
            // Sources are inserted first and destinations overwrite them, so a cell
            // that is both a source and a destination carries the destination spec.
            Map<WorldCell, IntentCellSpec> cellByCoord = new LinkedHashMap<>();
            List<WorldCell> reservations = new ArrayList<>();
            for (PistonCellMove move : req.moves()) {
                cellByCoord.put(move.from(), new IntentCellSpec(
                        move.from(), move.blockDefId(), move.expectedBlockData()));
            }
            for (PistonCellMove move : req.moves()) {
                cellByCoord.put(move.to(), new IntentCellSpec(
                        move.to(), move.blockDefId(), move.expectedBlockData()));
                reservations.add(move.from());
                reservations.add(move.to());
            }
            insertIntentCells(conn, req.intentId(), new ArrayList<>(cellByCoord.values()));
            insertCellReservations(conn, req.intentId(), reservations);
            ShortFenceGate.acquireShortTerm(conn, req.fenceId(),
                    "piston-move:" + req.intentId(), "WORLD_PHYSICAL", req.intentId(), null,
                    req.boundaryId(), 1L);
        });
        runPostCommitInventoryUpdate(req.intentId(), "beginPistonMove",
                () -> inventory.beginAttempt(req.intentId()));
    }

    /** Commits a piston move: identity-checked row moves, evidence-bound, inventory delta. */
    public FinalizeResult commitPistonMove(
            String intentId, List<PistonCellMove> moves, UnmannedPistonEvidence evidence,
            long nowEpochMs) throws SQLException {
        Objects.requireNonNull(moves, "moves");
        IntentRow intentForPermit = requireIntent(intentId);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                intentForPermit.boundaryId(), "PISTON_COMMIT", intentId);
        try {
            return commitPistonMoveInternal(intentId, moves, evidence, nowEpochMs);
        } finally {
            retirePermit(permit);
        }
    }

    private FinalizeResult commitPistonMoveInternal(
            String intentId, List<PistonCellMove> moves, UnmannedPistonEvidence evidence,
            long nowEpochMs) throws SQLException {
        Objects.requireNonNull(evidence, "evidence");
        evidence.validate();
        requireNotHalted();
        if (evidence.contract() != PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE) {
            throw new IllegalArgumentException("commitPistonMove requires contract-I evidence");
        }
        IntentRow intent = requireIntent(intentId);
        if (!"PISTON_MOVE".equals(intent.opKind())) {
            throw new IllegalStateException("intent is not PISTON_MOVE: " + intent.opKind());
        }
        if (!evidence.boundaryId().equals(intent.boundaryId())
                || intent.pistonExecGen() == null
                || evidence.pistonExecGen() != intent.pistonExecGen().longValue()) {
            throw new IllegalArgumentException("piston evidence boundary/execGen mismatch");
        }
        List<ConfirmedWorldInventory.ConfirmedCell> adds = new ArrayList<>();
        List<ConfirmedWorldInventory.ConfirmedCell> removes = new ArrayList<>();
        Set<WorldCell> distinctSources = new LinkedHashSet<>();
        Set<WorldCell> distinctDestinations = new LinkedHashSet<>();
        for (PistonCellMove move : moves) {
            if (move.policy() != BlockPistonPolicy.MOVABLE) {
                throw new IllegalArgumentException(
                        "commitPistonMove requires MOVABLE, got " + move.policy());
            }
            if (move.from().equals(move.to())
                    || !distinctSources.add(move.from())
                    || !distinctDestinations.add(move.to())) {
                throw new IllegalArgumentException(
                        "commitPistonMove duplicate/degenerate move: " + move.from() + " -> " + move.to());
            }
            adds.add(ConfirmedWorldInventory.ConfirmedCell.of(move.to(), move.placementId(),
                    move.placementGen(), move.blockDefId(), move.defRevision()));
            removes.add(ConfirmedWorldInventory.ConfirmedCell.of(move.from(), move.placementId(),
                    move.placementGen(), move.blockDefId(), move.defRevision()));
        }
        // P-2 #11 (piston addition side): the whole move delta (source exists, no
        // destination collision after the delta's own removes) is pre-validated before
        // any DB row moves.
        inventory.validateCommittedDelta(
                new LinkedHashSet<>(adds), new LinkedHashSet<>(removes));
        String pistonWorldKey = queryPlaced(moves.get(0).from())
                .orElseThrow(() -> new IllegalStateException("piston source row missing")).worldKey();
        database.inImmediateTransactionVoid(conn -> {
            // Round 2 N-1: delete every source before inserting any destination, so a
            // chained push (A->B, B->C) never collides with the still-present B row.
            for (PistonCellMove move : moves) {
                int deleted = exec(conn,
                        "DELETE FROM placed_blocks WHERE world_uuid = ? AND x = ? AND y = ? AND z = ?"
                                + " AND placement_id = ? AND placement_gen = ? AND cell_state = 'ACTIVE'",
                        move.from().worldUuid(), move.from().x(), move.from().y(), move.from().z(),
                        move.placementId(), move.placementGen());
                if (deleted != 1) {
                    throw new IllegalStateException("piston source CAS deleted rows=" + deleted);
                }
            }
            for (PistonCellMove move : moves) {
                exec(conn, "INSERT INTO placed_blocks(world_uuid, x, y, z, world_key, chunk_x,"
                                + " chunk_z, placement_id, placement_gen, block_def_id, def_revision,"
                                + " host_material_key, expected_block_data, state_index, placer_uuid,"
                                + " cell_state, placed_epoch_sec) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,"
                                + " ?, ?, ?, NULL, 'ACTIVE', ?)",
                        move.to().worldUuid(), move.to().x(), move.to().y(), move.to().z(),
                        pistonWorldKey, move.to().chunkX(), move.to().chunkZ(),
                        move.placementId(), move.placementGen(), move.blockDefId(),
                        move.defRevision(), move.hostMaterialKey(), move.expectedBlockData(),
                        move.stateIndex(), intent.createdEpochSec());
            }
            finalizeIntentCommitted(conn, intent, evidence.toJson());
            deleteCellReservationsChecked(conn, intentId);
            markFenceAwaitingAnchor(conn, intent.boundaryId());
            // Round 2 N-1: one monotonic mirror advance per chunk (the maximum observed
            // generation). A second updateChunkMirror for the same chunk/gen would CAS
            // to zero rows and roll the whole commit back into a HALT.
            Map<String, Long> maxMirrorByChunk = new LinkedHashMap<>();
            Map<String, int[]> chunkCoords = new LinkedHashMap<>();
            for (RegionMcaProof proof : evidence.regionMcaProofs()) {
                String key = proof.chunkX() + ":" + proof.chunkZ();
                maxMirrorByChunk.merge(key, proof.mirrorGen(), Math::max);
                chunkCoords.putIfAbsent(key, new int[] {proof.chunkX(), proof.chunkZ()});
            }
            for (Map.Entry<String, Long> entry : maxMirrorByChunk.entrySet()) {
                int[] coords = chunkCoords.get(entry.getKey());
                // P1-2: first-ever chunk gets its meta row (genesis gen 0) in this TX.
                ensureChunkSyncMetaRow(conn, intent.worldUuid(), pistonWorldKey,
                        coords[0], coords[1]);
                updateChunkMirror(conn, intent.worldUuid(), pistonWorldKey,
                        coords[0], coords[1], entry.getValue().longValue());
            }
        });
        runPostCommitInventoryUpdate(intentId, "commitPistonMove", () -> {
            inventory.applyCommittedDelta(new LinkedHashSet<>(adds), new LinkedHashSet<>(removes));
            inventory.endAttemptAfterCommit(intentId);
        });
        return FinalizeResult.committed(intentId, "PISTON_MOVE committed (MOVABLE only)");
    }

    // ===================================================================== PULSE

    public void beginPulseStart(PulseStartRequest req) throws SQLException {
        Objects.requireNonNull(req, "req");
        EffectLaunchPermit permit = acquireLinearizedPermit(
                req.boundaryId(), "PULSE_START_BEGIN", req.intentId());
        try {
            beginPulseStartInternal(req);
        } finally {
            retirePermit(permit);
        }
    }

    private void beginPulseStartInternal(PulseStartRequest req) throws SQLException {
        requireNotHalted();
        PlacedRow placed = queryPlaced(req.cell().worldUuid(), req.cell().x(), req.cell().y(), req.cell().z())
                .orElseThrow(() -> new IllegalStateException("pulse start: no placed row at " + req.cell()));
        if (!placed.placementId().equals(req.placementId())
                || placed.placementGen() != req.placementGen()
                || !"ACTIVE".equals(placed.cellState())) {
            throw new IllegalStateException("pulse start placement/state mismatch");
        }
        if (countPulsesAtCell(req.cell()) != 0) {
            throw new IllegalStateException("pulse start: cell already has an active pulse row");
        }
        database.inImmediateTransactionVoid(conn -> {
            insertIntent(conn, new IntentSpec(req.intentId(), req.boundaryId(), req.cell(),
                    null, null, null, null, null, null, "PULSE_START", req.payloadJson(),
                    req.createdEpochSec()));
            insertIntentCells(conn, req.intentId(), List.of(
                    new IntentCellSpec(req.cell(), req.blockDefId(), req.expectedJson())));
            insertCellReservations(conn, req.intentId(), List.of(req.cell()));
            // P2-11: last_committed_boundary_id must NOT claim this uncommitted attempt.
            // Store the previously committed boundary for this pulse if one exists, else
            // the NULL-equivalent sentinel (column is NOT NULL; see NO_COMMITTED_*). The
            // real boundary id is written only by commitPulseStart on commit.
            String previousCommittedBoundaryId = queryString(conn,
                    "SELECT last_committed_boundary_id FROM active_redstone_pulses"
                            + " WHERE pulse_id = ?",
                    req.pulseId());
            String lastCommittedAtReserve = previousCommittedBoundaryId != null
                    && !previousCommittedBoundaryId.isBlank()
                    ? previousCommittedBoundaryId
                    : NO_COMMITTED_BOUNDARY_ID;
            exec(conn, "INSERT INTO active_redstone_pulses(world_uuid, x, y, z, placement_id,"
                            + " placement_gen, block_def_id, host_material_key, original_block_data,"
                            + " expected_after_block_data, pulse_id, pulse_gen, active_boundary_id,"
                            + " last_committed_boundary_id, origin_json, pulse_state, expires_tick,"
                            + " epoch_id, expire_epoch_ms, pending_expires_tick, pending_expire_epoch_ms)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?, 'PREPARED', ?, ?, ?, NULL, NULL)",
                    req.cell().worldUuid(), req.cell().x(), req.cell().y(), req.cell().z(),
                    req.placementId(), req.placementGen(), req.blockDefId(), req.hostMaterialKey(),
                    req.originalBlockData(), req.expectedAfterBlockData(), req.pulseId(),
                    req.boundaryId(), lastCommittedAtReserve, req.originJson(), req.expiresTick(),
                    req.epochId(), req.expireEpochMs());
            ShortFenceGate.acquireShortTerm(conn, req.fenceId(), req.cell().resourceKey(),
                    "PULSE", req.intentId(), null, req.boundaryId(), 1L);
        });
        runPostCommitInventoryUpdate(req.intentId(), "beginPulseStart",
                () -> inventory.beginAttempt(req.intentId(), req.cell()));
    }

    /**
     * Commits {@code PULSE_START} with live evidence only: pulse becomes {@code POWERED}, but
     * the confirmed inventory and the cell closure do not change — the POWERED row itself keeps
     * the cell closed against break/piston/tombstone until {@code PULSE_RESTORE} proves disk.
     */
    public FinalizeResult commitPulseStart(
            String intentId, PulsePhysicalEvidence evidence, long nowEpochMs) throws SQLException {
        Objects.requireNonNull(evidence, "evidence");
        IntentRow intentForPermit = requireIntent(intentId);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                intentForPermit.boundaryId(), "PULSE_START_COMMIT", intentId);
        try {
            return commitPulseStartInternal(intentId, evidence, nowEpochMs);
        } finally {
            retirePermit(permit);
        }
    }

    private FinalizeResult commitPulseStartInternal(
            String intentId, PulsePhysicalEvidence evidence, long nowEpochMs) throws SQLException {
        evidence.validate();
        requireNotHalted();
        if (evidence.pulsePhase() != PulsePhysicalEvidence.Phase.START_LIVE) {
            throw new IllegalArgumentException("commitPulseStart requires START_LIVE evidence");
        }
        IntentRow intent = requirePulseIntent(intentId, "PULSE_START", evidence);
        database.inImmediateTransactionVoid(conn -> {
            // P2-11: last_committed_boundary_id advances to this attempt's boundary
            // only here, inside the commit transaction (never at PULSE_START reserve).
            int updated = exec(conn,
                    "UPDATE active_redstone_pulses SET pulse_state = 'POWERED',"
                            + " last_committed_boundary_id = ?"
                            + " WHERE pulse_id = ? AND pulse_gen = ? AND placement_id = ?"
                            + " AND placement_gen = ? AND pulse_state = 'PREPARED'"
                            + " AND active_boundary_id = ?",
                    intent.boundaryId(), evidence.pulseId(), evidence.pulseGen(),
                    evidence.placementId(), evidence.placementGen(), intent.boundaryId());
            if (updated != 1) {
                throw new IllegalStateException("pulse START CAS rows=" + updated);
            }
            finalizeIntentCommitted(conn, intent, evidence.toJson());
            deleteCellReservationsChecked(conn, intentId);
            markFenceAwaitingAnchor(conn, intent.boundaryId());
        });
        runPostCommitInventoryUpdate(intentId, "commitPulseStart",
                () -> inventory.endAttemptAfterCommit(intentId));
        return FinalizeResult.committed(intentId,
                "PULSE_START live-committed; cell closure NOT released (POWERED continues)");
    }

    /**
     * Begins {@code PULSE_EXTEND}: single-writer CAS {@code POWERED -> EXTENDING} with pending
     * expiry only (committed gen/expiry untouched until anchor sync). Rejected while any
     * unreleased short fence blocks the cell (restore/other extend exclusivity).
     */
    public void beginPulseExtend(PulseExtendRequest req) throws SQLException {
        Objects.requireNonNull(req, "req");
        EffectLaunchPermit permit = acquireLinearizedPermit(
                req.boundaryId(), "PULSE_EXTEND_BEGIN", req.intentId());
        try {
            beginPulseExtendInternal(req);
        } finally {
            retirePermit(permit);
        }
    }

    private void beginPulseExtendInternal(PulseExtendRequest req) throws SQLException {
        requireNotHalted();
        Connection conn = database.connection();
        if (ShortFenceGate.findBlockingShortTerm(conn, req.cell().resourceKey()).isPresent()) {
            throw new IllegalStateException(
                    "pulse EXTEND blocked by an ACTIVE/awaiting fence on the cell (exclusivity)");
        }
        database.inImmediateTransactionVoid(c -> {
            int updated = exec(c,
                    "UPDATE active_redstone_pulses SET pulse_state = 'EXTENDING',"
                            + " active_boundary_id = ?, pending_expires_tick = ?,"
                            + " pending_expire_epoch_ms = ? WHERE pulse_id = ? AND pulse_gen = ?"
                            + " AND placement_id = ? AND placement_gen = ? AND pulse_state = 'POWERED'"
                            + " AND world_uuid = ? AND x = ? AND y = ? AND z = ?",
                    req.boundaryId(), req.newExpiresTick(), req.newExpireEpochMs(), req.pulseId(),
                    req.currentPulseGen(), queryPulsePlacement(c, req.pulseId())[0],
                    Long.parseLong(queryPulsePlacement(c, req.pulseId())[1]),
                    req.cell().worldUuid(), req.cell().x(), req.cell().y(), req.cell().z());
            if (updated != 1) {
                throw new IllegalStateException("pulse EXTEND CAS rows=" + updated);
            }
            insertIntent(c, new IntentSpec(req.intentId(), req.boundaryId(), req.cell(),
                    null, null, null, null, null, null, "PULSE_EXTEND", req.payloadJson(),
                    req.createdEpochSec()));
            insertIntentCells(c, req.intentId(), List.of(
                    new IntentCellSpec(req.cell(), queryPulseBlockDef(c, req.pulseId()), req.expectedJson())));
            insertCellReservations(c, req.intentId(), List.of(req.cell()));
            ShortFenceGate.acquireShortTerm(c, req.fenceId(), req.cell().resourceKey(),
                    "PULSE", req.intentId(), null, req.boundaryId(), 1L);
        });
        runPostCommitInventoryUpdate(req.intentId(), "beginPulseExtend",
                () -> inventory.beginAttempt(req.intentId(), req.cell()));
    }

    /** Commits {@code PULSE_EXTEND} with EXTEND_LIVE evidence; closure still held by POWERED. */
    public FinalizeResult commitPulseExtend(
            String intentId, PulsePhysicalEvidence evidence, long nowEpochMs) throws SQLException {
        Objects.requireNonNull(evidence, "evidence");
        IntentRow intentForPermit = requireIntent(intentId);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                intentForPermit.boundaryId(), "PULSE_EXTEND_COMMIT", intentId);
        try {
            return commitPulseExtendInternal(intentId, evidence, nowEpochMs);
        } finally {
            retirePermit(permit);
        }
    }

    private FinalizeResult commitPulseExtendInternal(
            String intentId, PulsePhysicalEvidence evidence, long nowEpochMs) throws SQLException {
        evidence.validate();
        requireNotHalted();
        if (evidence.pulsePhase() != PulsePhysicalEvidence.Phase.EXTEND_LIVE) {
            throw new IllegalArgumentException("commitPulseExtend requires EXTEND_LIVE evidence");
        }
        IntentRow intent = requirePulseIntent(intentId, "PULSE_EXTEND", evidence);
        database.inImmediateTransactionVoid(conn -> {
            int updated = exec(conn,
                    "UPDATE active_redstone_pulses SET pulse_gen = ?, pulse_state = 'POWERED',"
                            + " expires_tick = pending_expires_tick,"
                            + " expire_epoch_ms = pending_expire_epoch_ms,"
                            + " pending_expires_tick = NULL, pending_expire_epoch_ms = NULL,"
                            + " last_committed_boundary_id = ? WHERE pulse_id = ?"
                            + " AND placement_id = ? AND placement_gen = ? AND pulse_state = 'EXTENDING'"
                            + " AND pulse_gen = ?",
                    evidence.pulseGen(), intent.boundaryId(), evidence.pulseId(),
                    evidence.placementId(), evidence.placementGen(), evidence.pulseGen() - 1);
            if (updated != 1) {
                throw new IllegalStateException("pulse EXTEND finalize CAS rows=" + updated);
            }
            finalizeIntentCommitted(conn, intent, evidence.toJson());
            deleteCellReservationsChecked(conn, intentId);
            markFenceAwaitingAnchor(conn, intent.boundaryId());
        });
        runPostCommitInventoryUpdate(intentId, "commitPulseExtend",
                () -> inventory.endAttemptAfterCommit(intentId));
        return FinalizeResult.committed(intentId,
                "PULSE_EXTEND committed; POWERED closure continues, new timer only after anchor");
    }

    /** Begins {@code PULSE_RESTORE}: CAS {@code POWERED -> RESTORING} (EXTENDING always rejects). */
    public void beginPulseRestore(PulseRestoreRequest req) throws SQLException {
        Objects.requireNonNull(req, "req");
        EffectLaunchPermit permit = acquireLinearizedPermit(
                req.boundaryId(), "PULSE_RESTORE_BEGIN", req.intentId());
        try {
            beginPulseRestoreInternal(req);
        } finally {
            retirePermit(permit);
        }
    }

    private void beginPulseRestoreInternal(PulseRestoreRequest req) throws SQLException {
        requireNotHalted();
        Connection conn = database.connection();
        if (ShortFenceGate.findBlockingShortTerm(conn, req.cell().resourceKey()).isPresent()) {
            throw new IllegalStateException(
                    "pulse RESTORE blocked by an ACTIVE/awaiting fence on the cell (exclusivity)");
        }
        database.inImmediateTransactionVoid(c -> {
            int updated = exec(c,
                    "UPDATE active_redstone_pulses SET pulse_state = 'RESTORING',"
                            + " active_boundary_id = ? WHERE pulse_id = ? AND pulse_gen = ?"
                            + " AND pulse_state = 'POWERED' AND world_uuid = ? AND x = ? AND y = ? AND z = ?",
                    req.boundaryId(), req.pulseId(), req.pulseGen(),
                    req.cell().worldUuid(), req.cell().x(), req.cell().y(), req.cell().z());
            if (updated != 1) {
                throw new IllegalStateException(
                        "pulse RESTORE CAS rows=" + updated + " (EXTENDING or stale gen rejects)");
            }
            String[] placement = queryPulsePlacement(c, req.pulseId());
            insertIntent(c, new IntentSpec(req.intentId(), req.boundaryId(), req.cell(),
                    null, null, null, null, null, null, "PULSE_RESTORE", req.payloadJson(),
                    req.createdEpochSec()));
            insertIntentCells(c, req.intentId(), List.of(
                    new IntentCellSpec(req.cell(), queryPulseBlockDef(c, req.pulseId()), req.expectedJson())));
            insertCellReservations(c, req.intentId(), List.of(req.cell()));
            ShortFenceGate.acquireShortTerm(c, req.fenceId(), req.cell().resourceKey(),
                    "PULSE", req.intentId(), null, req.boundaryId(), 1L);
            if (placement == null) {
                throw new IllegalStateException("pulse row vanished during RESTORE begin");
            }
        });
        runPostCommitInventoryUpdate(req.intentId(), "beginPulseRestore",
                () -> inventory.beginAttempt(req.intentId(), req.cell()));
    }

    /**
     * Commits {@code PULSE_RESTORE} — the only closure-releasing pulse terminal: the pulse row
     * is deleted after RESTORE_MCA evidence (three-point .mca proof + new mirror gen). Only
     * here does the confirmed inventory gain the restored cell's refreshed mirror generation.
     */
    public FinalizeResult commitPulseRestore(
            String intentId, PulsePhysicalEvidence evidence, long nowEpochMs) throws SQLException {
        Objects.requireNonNull(evidence, "evidence");
        IntentRow intentForPermit = requireIntent(intentId);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                intentForPermit.boundaryId(), "PULSE_RESTORE_COMMIT", intentId);
        try {
            return commitPulseRestoreInternal(intentId, evidence, nowEpochMs);
        } finally {
            retirePermit(permit);
        }
    }

    private FinalizeResult commitPulseRestoreInternal(
            String intentId, PulsePhysicalEvidence evidence, long nowEpochMs) throws SQLException {
        evidence.validate();
        requireNotHalted();
        if (evidence.pulsePhase() != PulsePhysicalEvidence.Phase.RESTORE_MCA) {
            throw new IllegalArgumentException("commitPulseRestore requires RESTORE_MCA evidence");
        }
        IntentRow intent = requirePulseIntent(intentId, "PULSE_RESTORE", evidence);
        WorldCell cell = evidence.targetCell();
        database.inImmediateTransactionVoid(conn -> {
            int deleted = exec(conn,
                    "DELETE FROM active_redstone_pulses WHERE pulse_id = ? AND pulse_gen = ?"
                            + " AND placement_id = ? AND placement_gen = ? AND pulse_state = 'RESTORING'",
                    evidence.pulseId(), evidence.pulseGen(), evidence.placementId(),
                    evidence.placementGen());
            if (deleted != 1) {
                throw new IllegalStateException("pulse RESTORE delete CAS rows=" + deleted);
            }
            finalizeIntentCommitted(conn, intent, evidence.toJson());
            deleteCellReservationsChecked(conn, intentId);
            markFenceAwaitingAnchor(conn, intent.boundaryId());
            String worldKey = queryChunkWorldKey(conn, cell.worldUuid(), cell.chunkX(), cell.chunkZ());
            if (worldKey == null) {
                // P1-2: first-ever chunk has no meta row yet; resolve world_key from the
                // durable placed row so the genesis row can be created in this TX below.
                worldKey = queryString(conn,
                        "SELECT world_key FROM placed_blocks WHERE world_uuid = ? AND x = ?"
                                + " AND y = ? AND z = ?",
                        cell.worldUuid(), cell.x(), cell.y(), cell.z());
            }
            if (worldKey == null) {
                throw new IllegalStateException(
                        "chunk_sync_meta world_key unresolvable for pulse restore cell " + cell);
            }
            ensureChunkSyncMetaRow(conn, cell.worldUuid(), worldKey, cell.chunkX(), cell.chunkZ());
            updateChunkMirror(conn, cell.worldUuid(), worldKey, cell.chunkX(), cell.chunkZ(),
                    evidence.newMirrorGen());
        });
        runPostCommitInventoryUpdate(intentId, "commitPulseRestore",
                () -> inventory.endAttemptAfterCommit(intentId));
        return FinalizeResult.committed(intentId,
                "PULSE_RESTORE committed; cell closure explicitly released here");
    }

    /**
     * UNKNOWN pulse quarantine: intent UNKNOWN, pulse UNKNOWN, fence ACTIVE and cell
     * reservations retained (step-7 ineligible). Pending expiry candidates are cleared only
     * because the DDL forbids them outside EXTENDING; identity/origin stay on the row.
     */
    public FinalizeResult markPulseUnknown(String intentId, long nowEpochMs) throws SQLException {
        IntentRow intentForPermit = requireIntent(intentId);
        EffectLaunchPermit permit = acquireLinearizedPermit(
                intentForPermit.boundaryId(), "PULSE_UNKNOWN", intentId);
        try {
            return markPulseUnknownInternal(intentId, nowEpochMs);
        } finally {
            retirePermit(permit);
        }
    }

    private FinalizeResult markPulseUnknownInternal(String intentId, long nowEpochMs)
            throws SQLException {
        requireNotHalted();
        IntentRow intent = requireIntent(intentId);
        if (!intent.opKind().startsWith("PULSE_")) {
            throw new IllegalStateException("markPulseUnknown requires a PULSE intent");
        }
        database.inImmediateTransactionVoid(conn -> {
            updateIntentState(conn, intentId, "UNKNOWN", null,
                    Set.of("RESERVED", "WORLD_OBSERVED", "MIRROR_PENDING"));
            exec(conn,
                    "UPDATE active_redstone_pulses SET pulse_state = 'UNKNOWN',"
                            + " pending_expires_tick = NULL, pending_expire_epoch_ms = NULL"
                            + " WHERE active_boundary_id = ?",
                    intent.boundaryId());
            assertFenceStillActive(conn, intent.boundaryId());
        });
        return FinalizeResult.unknown(intentId, FailureKind.UNKNOWN_INTENT_COMMITTED,
                "pulse UNKNOWN committed; closure and ACTIVE fence retained");
    }

    // ------------------------------------------------------------ read helpers (Round 2 lanes)

    /** Durable placed-cell facts read back for break guards and pulse orchestration. */
    public record PlacedCellInfo(
            WorldCell cell,
            String worldKey,
            String placementId,
            long placementGen,
            String blockDefId,
            long defRevision,
            String hostMaterialKey,
            String expectedBlockData,
            int stateIndex,
            String cellState) {}

    /** Durable {@code active_redstone_pulses} facts read back for pulse orchestration. */
    public record PulseCellInfo(
            String pulseId,
            long pulseGen,
            String placementId,
            long placementGen,
            String blockDefId,
            String hostMaterialKey,
            String originalBlockData,
            String expectedAfterBlockData,
            String pulseState,
            String worldUuid,
            int x,
            int y,
            int z,
            long expiresTick) {

        public WorldCell cell() {
            return new WorldCell(worldUuid, x, y, z);
        }
    }

    /** The durable placed row at a cell, if any (never a snapshot guess). */
    public Optional<PlacedCellInfo> findPlacedCell(WorldCell cell) throws SQLException {
        Objects.requireNonNull(cell, "cell");
        return queryPlaced(cell).map(row -> new PlacedCellInfo(
                cell, row.worldKey(), row.placementId(), row.placementGen(), row.blockDefId(),
                row.defRevision(), row.hostMaterialKey(), row.expectedBlockData(),
                row.stateIndex(), row.cellState()));
    }

    /**
     * Durable {@code cell_state} at a cell ({@code ACTIVE}/{@code TOMBSTONE_PENDING}/
     * {@code QUARANTINED}); empty when no placed row exists. Break routing must consult
     * this (or the immutable snapshot fact) before {@link #commitBreakOnce}, which
     * requires {@code ACTIVE} and would otherwise HALT a stone-waiting cell.
     */
    public Optional<String> cellStateAt(WorldCell cell) throws SQLException {
        return findPlacedCell(cell).map(PlacedCellInfo::cellState);
    }

    /** The durable pulse row for a pulse id, if any. */
    public Optional<PulseCellInfo> findPulse(String pulseId) throws SQLException {
        Objects.requireNonNull(pulseId, "pulseId");
        Connection conn = database.connection();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT pulse_id, pulse_gen, placement_id, placement_gen, block_def_id,"
                        + " host_material_key, original_block_data, expected_after_block_data,"
                        + " pulse_state, world_uuid, x, y, z, expires_tick"
                        + " FROM active_redstone_pulses WHERE pulse_id = ?")) {
            ps.setString(1, pulseId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new PulseCellInfo(
                        rs.getString(1), rs.getLong(2), rs.getString(3), rs.getLong(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                        rs.getString(9), rs.getString(10), rs.getInt(11), rs.getInt(12),
                        rs.getInt(13), rs.getLong(14)));
            }
        }
    }

    /**
     * Current durable {@code mirror_gen} for a cell's chunk (P1-2). A chunk with no
     * {@code chunk_sync_meta} row yet is a first-ever chunk at genesis generation 0, so
     * absence is reported as {@code 0L} (never empty): callers deriving the next fresh
     * generation (pulse restore) must not be stuck permanently UNKNOWN on a first chunk
     * merely because no production path had inserted the meta row.
     */
    public Optional<Long> currentMirrorGen(WorldCell cell) throws SQLException {
        Objects.requireNonNull(cell, "cell");
        Long gen = queryLong(database.connection(),
                "SELECT mirror_gen FROM chunk_sync_meta WHERE world_uuid = ? AND chunk_x = ?"
                        + " AND chunk_z = ?",
                cell.worldUuid(), cell.chunkX(), cell.chunkZ());
        return Optional.of(gen != null ? gen : 0L);
    }

    /** True while any pulse row (PREPARED/POWERED/EXTENDING/RESTORING/UNKNOWN) owns the cell. */
    public boolean isCellClosedByPulse(WorldCell cell) throws SQLException {
        Objects.requireNonNull(cell, "cell");
        return countPulsesAtCell(cell) > 0;
    }

    // ===================================================================== internal records

    private record IntentSpec(
            String intentId, String boundaryId, WorldCell cell, String actorUuid,
            Long expectedGen, String lineageFingerprint, String liveStateVer,
            Long pistonExecGen, String pistonOriginJson, String opKind, String payloadJson,
            long createdEpochSec) {
    }

    private record IntentRow(
            String intentId, String boundaryId, String worldUuid, int chunkX, int chunkZ,
            String actorUuid, Long expectedGen, Long pistonExecGen, String opKind,
            String state, long createdEpochSec) {
    }

    private record IntentCellSpec(WorldCell cell, String blockDefId, String expectedJson) {
    }

    private record PlacedRow(
            String worldUuid, int x, int y, int z, String worldKey, int chunkX, int chunkZ,
            String placementId, long placementGen, String blockDefId, long defRevision,
            String hostMaterialKey, String expectedBlockData, int stateIndex, String cellState) {
    }

    // ===================================================================== internal DB helpers

    private static int exec(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            return ps.executeUpdate();
        }
    }

    private static long count(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static String queryString(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private IntentRow requireIntent(String intentId) throws SQLException {
        Connection conn = database.connection();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT intent_id, boundary_id, world_uuid, chunk_x, chunk_z, actor_uuid,"
                        + " expected_asset_gen, piston_exec_gen, op_kind, intent_state,"
                        + " created_epoch_sec FROM placed_block_intents WHERE intent_id = ?")) {
            ps.setString(1, intentId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("placed_block_intents row missing: " + intentId);
                }
                return new IntentRow(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getInt(4), rs.getInt(5), rs.getString(6),
                        rs.getObject(7) == null ? null : rs.getLong(7),
                        rs.getObject(8) == null ? null : rs.getLong(8),
                        rs.getString(9), rs.getString(10), rs.getLong(11));
            }
        }
    }

    private IntentRow requirePulseIntent(
            String intentId, String opKind, PulsePhysicalEvidence evidence) throws SQLException {
        IntentRow intent = requireIntent(intentId);
        if (!opKind.equals(intent.opKind())) {
            throw new IllegalStateException("intent is not " + opKind + ": " + intent.opKind());
        }
        if (!evidence.targetCell().worldUuid().equals(intent.worldUuid())
                || evidence.targetCell().chunkX() != intent.chunkX()
                || evidence.targetCell().chunkZ() != intent.chunkZ()) {
            throw new IllegalArgumentException("pulse evidence cell does not match the intent chunk");
        }
        return intent;
    }

    private WorldCell intentCell(String intentId) throws SQLException {
        Connection conn = database.connection();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT world_uuid, x, y, z FROM intent_cells WHERE intent_id = ? ORDER BY x, y, z")) {
            ps.setString(1, intentId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("intent_cells row missing: " + intentId);
                }
                return new WorldCell(rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getInt(4));
            }
        }
    }

    private String intentWorldKey(Connection conn, String intentId) throws SQLException {
        String key = null;
        WorldCell cell = null;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT world_uuid, x, y, z FROM intent_cells WHERE intent_id = ? ORDER BY x, y, z")) {
            ps.setString(1, intentId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    cell = new WorldCell(rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getInt(4));
                }
            }
        }
        if (cell != null) {
            key = queryChunkWorldKey(conn, cell.worldUuid(), cell.chunkX(), cell.chunkZ());
            if (key != null) {
                return key;
            }
            Optional<PlacedRow> placed = queryPlaced(cell);
            if (placed.isPresent()) {
                return placed.get().worldKey();
            }
        }
        throw new IllegalStateException(
                "cannot resolve world_key for intent " + intentId + " (chunk_sync_meta/placed row absent)");
    }

    private Optional<PlacedRow> queryPlaced(WorldCell cell) throws SQLException {
        return queryPlaced(cell.worldUuid(), cell.x(), cell.y(), cell.z());
    }

    private Optional<PlacedRow> queryPlaced(String worldUuid, int x, int y, int z) throws SQLException {
        Connection conn = database.connection();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT world_uuid, x, y, z, world_key, chunk_x, chunk_z, placement_id,"
                        + " placement_gen, block_def_id, def_revision, host_material_key,"
                        + " expected_block_data, state_index, cell_state FROM placed_blocks"
                        + " WHERE world_uuid = ? AND x = ? AND y = ? AND z = ?")) {
            ps.setString(1, worldUuid);
            ps.setInt(2, x);
            ps.setInt(3, y);
            ps.setInt(4, z);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new PlacedRow(rs.getString(1), rs.getInt(2), rs.getInt(3),
                        rs.getInt(4), rs.getString(5), rs.getInt(6), rs.getInt(7),
                        rs.getString(8), rs.getLong(9), rs.getString(10), rs.getLong(11),
                        rs.getString(12), rs.getString(13), rs.getInt(14), rs.getString(15)));
            }
        }
    }

    private long countPulsesAtCell(WorldCell cell) throws SQLException {
        return count(database.connection(),
                "SELECT COUNT(*) FROM active_redstone_pulses WHERE world_uuid = ? AND x = ? AND y = ? AND z = ?",
                cell.worldUuid(), cell.x(), cell.y(), cell.z());
    }

    private long countUnfinishedIntentsAt(WorldCell cell) throws SQLException {
        return count(database.connection(),
                "SELECT COUNT(*) FROM intent_cells c JOIN placed_block_intents i"
                        + " ON i.intent_id = c.intent_id WHERE c.world_uuid = ? AND c.x = ? AND c.y = ?"
                        + " AND c.z = ? AND i.intent_state NOT IN ('COMMITTED','ABORTED')",
                cell.worldUuid(), cell.x(), cell.y(), cell.z());
    }

    private long countCellReservations(Connection conn, String intentId) throws SQLException {
        return count(conn, "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = ?", intentId);
    }

    private BreakBoundaryTransitions.DropStatus queryDropStatus(String placementId, long placementGen)
            throws SQLException {
        return queryDropStatusOn(database.connection(), placementId, placementGen);
    }

    private BreakBoundaryTransitions.DropStatus queryDropStatusOn(
            Connection conn, String placementId, long placementGen) throws SQLException {
        String status = queryString(conn,
                "SELECT status FROM drop_ledger WHERE placement_id = ? AND placement_gen = ?",
                placementId, placementGen);
        if (status == null) {
            throw new IllegalStateException("drop_ledger row missing for " + placementId);
        }
        return BreakBoundaryTransitions.DropStatus.valueOf(status);
    }

    private BreakBoundaryTransitions.FireStatus queryFireStatus(String placementId, long placementGen)
            throws SQLException {
        return queryFireStatusOn(database.connection(), placementId, placementGen);
    }

    private BreakBoundaryTransitions.FireStatus queryFireStatusOn(
            Connection conn, String placementId, long placementGen) throws SQLException {
        String status = queryString(conn,
                "SELECT fire_status FROM break_script_audit WHERE placement_id = ? AND placement_gen = ?",
                placementId, placementGen);
        if (status == null) {
            throw new IllegalStateException("break_script_audit row missing for " + placementId);
        }
        return BreakBoundaryTransitions.FireStatus.valueOf(status);
    }

    /** Distinct old BREAK_SCRIPT PRE_BOUNDARY checkpoint ids belonging to this placement. */
    private long countBreakScriptPreCheckpoints(
            Connection conn, String placementId, long placementGen) throws SQLException {
        long found = 0;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT boundary_id FROM integrity_checkpoints WHERE boundary_domain = 'BREAK_SCRIPT'"
                        + " AND boundary_phase = 'PRE_BOUNDARY'")) {
            try (ResultSet rs = ps.executeQuery()) {
                java.util.Set<String> ids = new java.util.LinkedHashSet<>();
                while (rs.next()) {
                    String boundaryId = rs.getString(1);
                    if (belongsToPlacement(boundaryId, placementId, placementGen)) {
                        ids.add(boundaryId);
                    }
                }
                found = ids.size();
            }
        }
        return found;
    }

    /** Mirrors JdbcBreakScriptAuditRepository.belongsToPlacement for the brk family. */
    private static boolean belongsToPlacement(String boundaryId, String placementId, long placementGen) {
        if (boundaryId == null) {
            return false;
        }
        String infix = ":" + placementId + ":" + placementGen + ":";
        for (String prefix : List.of("brk:", "brk-vm:", "brk-close:", "brk-maint-close:", "brk-reconcile:")) {
            if (boundaryId.startsWith(prefix) && boundaryId.contains(infix)) {
                return true;
            }
        }
        return false;
    }

    private String queryScriptBoundaryId(String placementId, long placementGen) throws SQLException {
        String boundaryId = queryString(database.connection(),
                "SELECT script_boundary_id FROM break_script_audit WHERE placement_id = ?"
                        + " AND placement_gen = ?",
                placementId, placementGen);
        if (boundaryId == null) {
            throw new IllegalStateException("script_boundary_id is NULL for " + placementId);
        }
        return boundaryId;
    }

    private void updateFireStatus(
            Connection conn, String placementId, long placementGen,
            BreakBoundaryTransitions.FireStatus from, BreakBoundaryTransitions.FireStatus to,
            long nowEpochMs) throws SQLException {
        int updated = exec(conn,
                "UPDATE break_script_audit SET fire_status = ?, updated_epoch_ms = ?"
                        + " WHERE placement_id = ? AND placement_gen = ? AND fire_status = ?",
                to.name(), nowEpochMs, placementId, placementGen, from.name());
        if (updated != 1) {
            throw new IllegalStateException(
                    "fire_status CAS " + from + " -> " + to + " failed rows=" + updated);
        }
    }

    private String queryReservationState(Connection conn, String actorUuid, Long gen) throws SQLException {
        if (actorUuid == null || gen == null) {
            throw new IllegalStateException("PLACE intent lacks lineage identity");
        }
        String state = queryString(conn,
                "SELECT reservation_state FROM player_asset_gen_reservations"
                        + " WHERE actor_uuid = ? AND reserved_gen = ?",
                actorUuid, gen);
        if (state == null) {
            throw new IllegalStateException("lineage reservation missing for gen " + gen);
        }
        return state;
    }

    private String queryChunkWorldKey(Connection conn, String worldUuid, int chunkX, int chunkZ)
            throws SQLException {
        return queryString(conn,
                "SELECT world_key FROM chunk_sync_meta WHERE world_uuid = ? AND chunk_x = ? AND chunk_z = ?",
                worldUuid, chunkX, chunkZ);
    }

    /** Returns {placement_id, placement_gen} for a pulse row (must exist in the TX). */
    private String[] queryPulsePlacement(Connection conn, String pulseId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT placement_id, placement_gen FROM active_redstone_pulses WHERE pulse_id = ?")) {
            ps.setString(1, pulseId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("active_redstone_pulses row missing: " + pulseId);
                }
                return new String[] {rs.getString(1), String.valueOf(rs.getLong(2))};
            }
        }
    }

    private String queryPulseBlockDef(Connection conn, String pulseId) throws SQLException {
        String def = queryString(conn,
                "SELECT block_def_id FROM active_redstone_pulses WHERE pulse_id = ?", pulseId);
        if (def == null) {
            throw new IllegalStateException("active_redstone_pulses row missing: " + pulseId);
        }
        return def;
    }

    /** {content_rev, lifecycle_state, deleted_actor_kind, deleted_boundary_id} for a definition. */
    private String[] queryDeletedDefFacts(Connection conn, String blockDefId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT content_rev, lifecycle_state, deleted_actor_kind, deleted_boundary_id"
                        + " FROM block_defs WHERE block_def_id = ?")) {
            ps.setString(1, blockDefId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("block_defs row missing: " + blockDefId);
                }
                return new String[] {String.valueOf(rs.getLong(1)), rs.getString(2),
                        rs.getString(3), rs.getString(4)};
            }
        }
    }

    private static void insertIntent(Connection conn, IntentSpec spec) throws SQLException {
        exec(conn, "INSERT INTO placed_block_intents(intent_id, boundary_id, world_uuid, chunk_x,"
                        + " chunk_z, actor_uuid, expected_asset_gen, lineage_fingerprint,"
                        + " live_state_ver, piston_exec_gen, piston_origin_json, op_kind,"
                        + " payload_json, evidence_json, intent_state, created_epoch_sec)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, 'RESERVED', ?)",
                spec.intentId(), spec.boundaryId(), spec.cell().worldUuid(), spec.cell().chunkX(),
                spec.cell().chunkZ(), spec.actorUuid(), spec.expectedGen(),
                spec.lineageFingerprint(), spec.liveStateVer(), spec.pistonExecGen(),
                spec.pistonOriginJson(), spec.opKind(), spec.payloadJson(), spec.createdEpochSec());
    }

    private static void insertIntentCells(Connection conn, String intentId, List<IntentCellSpec> cells)
            throws SQLException {
        // Round 2 N-1 safety net for every caller: one row per cell, last spec wins
        // (piston destinations are listed after sources, so they take priority).
        Map<WorldCell, IntentCellSpec> deduped = new LinkedHashMap<>();
        for (IntentCellSpec spec : cells) {
            deduped.put(spec.cell(), spec);
        }
        for (IntentCellSpec spec : deduped.values()) {
            exec(conn, "INSERT INTO intent_cells(intent_id, world_uuid, x, y, z, block_def_id,"
                            + " expected_json, observed_json) VALUES (?, ?, ?, ?, ?, ?, ?, NULL)",
                    intentId, spec.cell().worldUuid(), spec.cell().x(), spec.cell().y(),
                    spec.cell().z(), spec.blockDefId(), spec.expectedJson());
        }
    }

    private static void insertCellReservations(Connection conn, String intentId, List<WorldCell> cells)
            throws SQLException {
        Set<WorldCell> distinct = new LinkedHashSet<>(cells);
        for (WorldCell cell : distinct) {
            exec(conn, "INSERT INTO cell_reservations(world_uuid, x, y, z, intent_id)"
                            + " VALUES (?, ?, ?, ?, ?)",
                    cell.worldUuid(), cell.x(), cell.y(), cell.z(), intentId);
        }
    }

    private void updateIntentState(
            Connection conn, String intentId, String toState, String evidenceJson, Set<String> fromStates)
            throws SQLException {
        StringBuilder sql = new StringBuilder(
                "UPDATE placed_block_intents SET intent_state = ?");
        List<Object> params = new ArrayList<>();
        params.add(toState);
        if (evidenceJson != null) {
            sql.append(", evidence_json = ?");
            params.add(evidenceJson);
        }
        sql.append(" WHERE intent_id = ? AND intent_state IN (");
        for (int i = 0; i < fromStates.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append("?");
        }
        sql.append(")");
        params.add(intentId);
        params.addAll(fromStates);
        int updated = exec(conn, sql.toString(), params.toArray());
        if (updated != 1) {
            throw new IllegalStateException(
                    "intent state CAS to " + toState + " failed rows=" + updated + " intent=" + intentId);
        }
    }

    private void finalizeIntentCommitted(Connection conn, IntentRow intent, String evidenceJson)
            throws SQLException {
        updateIntentState(conn, intent.intentId(), "COMMITTED", evidenceJson,
                Set.of("RESERVED", "WORLD_OBSERVED", "MIRROR_PENDING"));
    }

    private void deleteCellReservationsChecked(Connection conn, String intentId) throws SQLException {
        // Round 2 N-1: reservations are per distinct cell, so the expected count is the
        // distinct-cell count even if a legacy intent_cells set contained duplicates.
        long expected = count(conn,
                "SELECT COUNT(*) FROM (SELECT DISTINCT world_uuid, x, y, z FROM intent_cells"
                        + " WHERE intent_id = ?)",
                intentId);
        int deleted = exec(conn, "DELETE FROM cell_reservations WHERE intent_id = ?", intentId);
        if (deleted != expected) {
            throw new IllegalStateException(
                    "cell_reservations delete rows=" + deleted + " expected=" + expected
                            + " intent=" + intentId);
        }
    }

    private String fenceIdByBoundary(Connection conn, String boundaryId) throws SQLException {
        String fenceId = queryString(conn,
                "SELECT fence_id FROM operation_fences WHERE bound_boundary_id = ?"
                        + " AND fence_kind = 'OP_SHORT_TERM' ORDER BY fence_id LIMIT 1",
                boundaryId);
        if (fenceId == null) {
            throw new IllegalStateException("operation_fences row missing for boundary " + boundaryId);
        }
        return fenceId;
    }

    private void markFenceAwaitingAnchor(Connection conn, String boundaryId) throws SQLException {
        ShortFenceGate.markCommittedAwaitingAnchor(conn, fenceIdByBoundary(conn, boundaryId), boundaryId);
    }

    private void assertFenceStillActive(Connection conn, String boundaryId) throws SQLException {
        ShortFenceGate.assertUnknownKeepsActive(conn, fenceIdByBoundary(conn, boundaryId));
    }

    /**
     * Round 3 lane tie-in for PLACE/BREAK commits: advance {@code chunk_sync_meta.mirror_gen}
     * to the contract-I proved generation inside the committing transaction, but only when
     * that generation is strictly fresh ({@code proofMirrorGen > cur}). A proof generation
     * of 0 or at/below the stored value (synthetic DB-only fixtures, replays of an equal
     * generation) is a no-op rather than a CAS failure, so it can never roll back an
     * otherwise valid place/break commit; a strictly greater generation advances
     * monotonically via {@link #updateChunkMirror}. The meta row must already exist (the
     * caller ensures the genesis row in the same TX); absence reads as genesis 0.
     */
    private void advanceChunkMirrorIfFresh(
            Connection conn, String worldUuid, String worldKey, int chunkX, int chunkZ,
            long proofMirrorGen) throws SQLException {
        if (proofMirrorGen < 1) {
            return;
        }
        Long current = queryLong(conn,
                "SELECT mirror_gen FROM chunk_sync_meta WHERE world_uuid = ? AND chunk_x = ?"
                        + " AND chunk_z = ?",
                worldUuid, chunkX, chunkZ);
        long cur = current != null ? current.longValue() : 0L;
        if (proofMirrorGen > cur) {
            updateChunkMirror(conn, worldUuid, worldKey, chunkX, chunkZ, proofMirrorGen);
        }
    }

    /**
     * Monotonic CAS mirror update (P-2 #6, P1-2): the stored generation may only move
     * forward. A null {@code worldKey}, a non-positive target, or a target at/below the
     * current generation all reject (throwing rolls back the caller's transaction —
     * nothing is "confirmed" on a silent no-op). A chunk with no {@code chunk_sync_meta}
     * row yet is a first-ever chunk at genesis generation 0: the row is created
     * idempotently in this transaction ({@link #ensureChunkSyncMetaRow}) and the CAS
     * then advances it, instead of the first chunk rolling back and halting forever.
     */
    private void updateChunkMirror(
            Connection conn, String worldUuid, String worldKey, int chunkX, int chunkZ, long newMirrorGen)
            throws SQLException {
        if (newMirrorGen < 1) {
            throw new IllegalArgumentException(
                    "newMirrorGen must be >= 1 (fresh generation): " + newMirrorGen);
        }
        if (worldKey == null) {
            throw new IllegalStateException(
                    "chunk_sync_meta world_key unresolvable for " + worldUuid
                            + " chunk " + chunkX + "," + chunkZ + " — refusing to confirm mirror update");
        }
        ensureChunkSyncMetaRow(conn, worldUuid, worldKey, chunkX, chunkZ);
        int updated = exec(conn,
                "UPDATE chunk_sync_meta SET mirror_gen = ? WHERE world_uuid = ? AND chunk_x = ?"
                        + " AND chunk_z = ? AND mirror_gen < ?",
                newMirrorGen, worldUuid, chunkX, chunkZ, newMirrorGen);
        if (updated != 1) {
            Long current = queryLong(conn,
                    "SELECT mirror_gen FROM chunk_sync_meta WHERE world_uuid = ? AND chunk_x = ?"
                            + " AND chunk_z = ?",
                    worldUuid, chunkX, chunkZ);
            throw new IllegalStateException(
                    "mirror_gen must advance monotonically: current=" + current
                            + " candidate=" + newMirrorGen + " (chunk " + chunkX + "," + chunkZ + ")");
        }
    }

    private static Long queryLong(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /** Genesis probe helper: true only for the clean no-markers state (never FILE_ABSENT etc.). */
    public static boolean isGenesisProbeClean(PlayerDatProbeState probeState) {
        return probeState != null && probeState.isGenesisCandidate();
    }
}
