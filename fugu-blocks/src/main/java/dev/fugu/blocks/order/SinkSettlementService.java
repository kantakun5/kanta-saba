package dev.fugu.blocks.order;

import dev.fugu.blocks.anchor.EffectLaunchPermit;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.model.GatewayDiskProbeState;
import dev.fugu.blocks.verify.CoreSchemaVerifier;
import dev.fugu.contracts.blocks.BlockOrderKind;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.state.OperationStatus;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/**
 * Core SINK settlement orchestration (B-233b design 3.2, APR-22):
 * pre-send {@code expected_core_payload_hash} fixation
 * ({@link CoreSchemaVerifier#computeExpectedCorePayloadHash}), external
 * handoff through {@link RuntimeExecutionGate#handoffExternalEffect}, then the
 * mutually exclusive response classification evaluated strictly head-first:
 *
 * <ul>
 *   <li><b>Class 0</b> — any independent source unreadable (Core evidence or
 *       Gateway disk): confirms nothing, keeps {@code SINK_SUBMITTING} and both
 *       fences {@code ACTIVE}, and fires {@code triggerHalt} immediately.</li>
 *   <li><b>Class 1</b> — real success, only when all 8 conditions hold
 *       (see {@link #classify}): {@code PAID_PENDING_DELIVERY} +
 *       {@code OP_SHORT_TERM='COMMITTED_AWAITING_ANCHOR'} in one transaction
 *       (registration additionally creates the definition through the
 *       {@link DefinitionRegistrationPort}).</li>
 *   <li><b>Class 2</b> — proven never-sent (2a) or proven Core pre-rejection
 *       with {@code operations} count 0 (2b, error codes
 *       {@code VALIDATION_FAILED/INVALID_ARGUMENT/STALE_CONTROL_EPOCH/QUEUE_FULL}
 *       with empty operation/status and no replay): {@code FAILED_PRE_SETTLEMENT}
 *       + long fence released + the order's own {@code world_asset_uses} row
 *       terminated in the same transaction ({@code RELEASED_POST_PUT_SHARED}
 *       while other references remain, {@code RETAINED_ORPHAN} only for the
 *       last reference with no definition references).</li>
 *   <li><b>Class 3a</b> — readable but unknown/mismatched (including
 *       {@code replay == true}): {@code COMMIT_UNKNOWN} with
 *       {@code OP_SHORT_TERM='ACTIVE'} and {@code RIGHT_LONG_TERM='ACTIVE'}
 *       both kept (never awaiting-anchor, never step-7 released).</li>
 * </ul>
 *
 * <p>Production flow: {@link #prepare} inside the PRE_BOUNDARY transaction,
 * anchor sync (anchor lane), {@link #dispatch} (handoff + async Core call,
 * no DB), post-call evidence reads off-thread (Core evidence port + Gateway
 * disk probe), then {@link #classifyAndFinalize} inside the finalizing
 * transaction. {@link #settle} is the convenience composition for callers
 * already holding a prepared order. {@code CATALOG_BUY_PAID} never reaches
 * this service (APR-17 closed gate in {@link OrderQuoteService}).
 */
public final class SinkSettlementService {

    /** Pre-rejection error codes that may classify as class 2b (design 3.2). */
    public static final Set<FuguErrorCode> CLASS2_PRE_REJECT_CODES = Set.of(
            FuguErrorCode.VALIDATION_FAILED,
            FuguErrorCode.INVALID_ARGUMENT,
            FuguErrorCode.STALE_CONTROL_EPOCH,
            FuguErrorCode.QUEUE_FULL);

    public static final String SINK_KEY_PREFIX = "fugu-blocks:";

    /** Adapter to Core {@code CurrencyService.postSinkChargeAsync} (plugin lane). */
    public interface SinkGatewayPort {
        CompletableFuture<SinkResult> chargeAsync(SinkChargeRequest request);
    }

    public record SinkChargeRequest(
            String idempotencyKey,
            String buyerUuid,
            long amountMinor,
            String reasonCode,
            String deploymentId,
            long controlEpoch) {}

    /** Mirror of Core {@code CurrencyService.PostingResult} without Core types. */
    public record SinkResult(
            FuguErrorCode errorCode,
            Optional<String> operationId,
            Optional<OperationStatus> status,
            boolean replay) {
        public SinkResult {
            Objects.requireNonNull(errorCode, "errorCode");
            operationId = operationId == null ? Optional.empty() : operationId;
            status = status == null ? Optional.empty() : status;
        }

        public static SinkResult ok(String operationId) {
            return new SinkResult(FuguErrorCode.OK, Optional.of(operationId),
                    Optional.of(OperationStatus.COMMITTED), false);
        }

        public static SinkResult error(FuguErrorCode code) {
            return new SinkResult(code, Optional.empty(), Optional.empty(), false);
        }
    }

    /**
     * Read-only Core evidence from an approved snapshot (plugin lane adapter
     * over {@link CoreSchemaVerifier}): {@code readable} is false on any I/O
     * failure (class 0), {@code operationCount} counts rows for the sink key,
     * and {@code committedSinkVerified} is the full payload/postings proof.
     */
    public interface CoreEvidencePort {
        CoreEvidence readCommittedSink(
                String sinkIdempotencyKey, String buyerUuid, long amountMinor,
                String reasonCode, String deploymentId, long controlEpoch);
    }

    public record CoreEvidence(boolean readable, long operationCount, boolean committedSinkVerified) {
        public static CoreEvidence unreadable() {
            return new CoreEvidence(false, 0L, false);
        }
    }

    /**
     * Creates {@code block_defs}/{@code block_scripts} and binds
     * {@code world_asset_uses='BOUND_ACTIVE'} for a class-1
     * {@code REGISTER_PAID} settlement, inside the caller's transaction.
     */
    public interface DefinitionRegistrationPort {
        void registerFromPaidOrder(Connection connection, RegistrationContext context) throws SQLException;
    }

    public record RegistrationContext(
            String orderId,
            String targetBlockDefId,
            String buyerUuid,
            String draftId,
            String termsJson,
            String textureSha256) {}

    public enum Classification {
        CLASS1_REAL_SUCCESS,
        CLASS2_PRE_REJECT_PROVED,
        CLASS3A_COMMIT_UNKNOWN,
        CLASS0_UNREADABLE_HALT
    }

    /** Every input of the head-first classification, factored for exact tests. */
    public record ClassificationInputs(
            boolean coreReadable,
            GatewayDiskProbeState gatewayProbe,
            SinkResult sinkResult,
            boolean handedOff,
            boolean preHandoffCancelled,
            long coreOperationCount,
            boolean coreCommittedVerified,
            boolean orderInvariantsMatch,
            boolean controlContextActive,
            boolean operationIdUnassigned) {}

    /**
     * Pure head-first classification (design 3.2). Class 1 requires all eight
     * conditions: (1) error OK, (2) status COMMITTED, (3) replay false,
     * (4) operation id present/non-blank/no-pipe and unassigned,
     * (5) order invariants identical to pre-send, (6) control context still
     * ACTIVE for the same deployment/epoch, (7) Core snapshot fully verified,
     * (8) Gateway world file {@code PRESENT_VERIFIED}.
     */
    public static Classification classify(ClassificationInputs in) {
        Objects.requireNonNull(in, "in");
        // Class 0 is the head gate: unreadable confirms nothing, ever.
        if (!in.coreReadable() || in.gatewayProbe() == null || in.gatewayProbe().requiresClass0Halt()) {
            return Classification.CLASS0_UNREADABLE_HALT;
        }
        SinkResult r = in.sinkResult();
        boolean class1 = r != null
                && r.errorCode() == FuguErrorCode.OK
                && r.status().isPresent() && r.status().get() == OperationStatus.COMMITTED
                && !r.replay()
                && r.operationId().isPresent()
                && !r.operationId().get().isBlank()
                && !r.operationId().get().contains("|")
                && in.operationIdUnassigned()
                && in.orderInvariantsMatch()
                && in.controlContextActive()
                && in.coreCommittedVerified()
                && in.gatewayProbe().isPresentVerified();
        if (class1) {
            return Classification.CLASS1_REAL_SUCCESS;
        }
        boolean class2a = in.preHandoffCancelled() && !in.handedOff() && in.coreOperationCount() == 0L;
        boolean class2b = r != null
                && CLASS2_PRE_REJECT_CODES.contains(r.errorCode())
                && r.operationId().isEmpty()
                && r.status().isEmpty()
                && !r.replay()
                && in.coreOperationCount() == 0L;
        if (class2a || class2b) {
            return Classification.CLASS2_PRE_REJECT_PROVED;
        }
        return Classification.CLASS3A_COMMIT_UNKNOWN;
    }

    // ---------------------------------------------------------------- records

    public record PrepareCommand(
            String orderId,
            String fenceId,
            String longFenceId,
            String boundaryId,
            String attemptId,
            long stepGen,
            String sinkIdempotencyKey,
            String reasonCode,
            String deploymentId,
            long controlEpoch,
            long nowEpochSec,
            boolean previousShortFenceExternallyCommitted) {}

    public record PrepareResult(
            String orderId, String boundaryId, String expectedCorePayloadHash, long stepGen) {}

    public record DispatchCommand(
            EffectLaunchPermit permit,
            long capturedHaltEpoch,
            SinkChargeRequest request,
            Duration timeout) {}

    public record DispatchResult(
            boolean handedOff, SinkResult result, String transportError) {}

    /**
     * @param sinkResult the dispatched Core result (null only on paths that
     *        never handed off; classification then decides 0/2a/3a from the
     *        evidence reads, never from a fabricated success)
     */
    public record FinalizeCommand(
            String orderId,
            String fenceId,
            String boundaryId,
            String attemptId,
            long stepGen,
            String sinkIdempotencyKey,
            String reasonCode,
            String deploymentId,
            long controlEpoch,
            GatewayDiskProbeState gatewayProbeAfter,
            boolean controlContextActive,
            EffectLaunchPermit permit,
            long nowEpochSec,
            SinkResult sinkResult) {

        /** Legacy arity without a dispatch result (null result: class 1 can never be proved). */
        public FinalizeCommand(
                String orderId,
                String fenceId,
                String boundaryId,
                String attemptId,
                long stepGen,
                String sinkIdempotencyKey,
                String reasonCode,
                String deploymentId,
                long controlEpoch,
                GatewayDiskProbeState gatewayProbeAfter,
                boolean controlContextActive,
                EffectLaunchPermit permit,
                long nowEpochSec) {
            this(orderId, fenceId, boundaryId, attemptId, stepGen, sinkIdempotencyKey, reasonCode,
                    deploymentId, controlEpoch, gatewayProbeAfter, controlContextActive, permit,
                    nowEpochSec, null);
        }
    }

    public record SettlementOutcome(
            String orderId,
            Classification classification,
            String orderStatusAfter,
            String expectedCorePayloadHash,
            Optional<String> operationId) {}

    /**
     * Abort input carrying the <em>actually observed</em> Gateway disk state
     * and control-context verdict. Nothing here may be fabricated by the
     * caller: an unreadable Gateway ({@code UNREADABLE_UNKNOWN}) or an
     * inactive control context goes through the Classification 0 head gate
     * (halt, confirm nothing) before any FAILED_PRE_SETTLEMENT closure.
     */
    public record AbortCommand(
            String orderId,
            String fenceId,
            String boundaryId,
            String attemptId,
            long stepGen,
            String sinkIdempotencyKey,
            String reasonCode,
            String deploymentId,
            long controlEpoch,
            EffectLaunchPermit permit,
            long nowEpochSec,
            GatewayDiskProbeState gatewayProbeAfter,
            boolean controlContextActive) {

        /** Legacy arity: no observed Gateway/control proof exists, so both default fail-closed (class 0). */
        public AbortCommand(
                String orderId,
                String fenceId,
                String boundaryId,
                String attemptId,
                long stepGen,
                String sinkIdempotencyKey,
                String reasonCode,
                String deploymentId,
                long controlEpoch,
                EffectLaunchPermit permit,
                long nowEpochSec) {
            this(orderId, fenceId, boundaryId, attemptId, stepGen, sinkIdempotencyKey, reasonCode,
                    deploymentId, controlEpoch, permit, nowEpochSec,
                    GatewayDiskProbeState.UNREADABLE_UNKNOWN, false);
        }
    }

    public record SettleCommand(
            String orderId,
            String fenceId,
            String boundaryId,
            String attemptId,
            long stepGen,
            String sinkIdempotencyKey,
            String reasonCode,
            String deploymentId,
            long controlEpoch,
            GatewayDiskProbeState gatewayProbeAfter,
            boolean controlContextActive,
            EffectLaunchPermit permit,
            long capturedHaltEpoch,
            Duration timeout,
            long nowEpochSec) {}

    private record OrderRow(
            String orderId, String orderKind, String orderStatus, String buyerUuid,
            String blockDefId, String draftId, long stepGen, String deploymentId,
            long controlEpoch, long amountMinor, String sinkIdempotencyKey,
            String expectedCorePayloadHash, String termsFingerprint,
            String immutableTermsJson) {}

    private final RuntimeExecutionGate gate;
    private final SinkGatewayPort sinkGateway;
    private final CoreEvidencePort coreEvidence;
    private final DefinitionRegistrationPort registrationPort;

    public SinkSettlementService(
            RuntimeExecutionGate gate,
            SinkGatewayPort sinkGateway,
            CoreEvidencePort coreEvidence,
            DefinitionRegistrationPort registrationPort) {
        this.gate = Objects.requireNonNull(gate, "gate");
        this.sinkGateway = Objects.requireNonNull(sinkGateway, "sinkGateway");
        this.coreEvidence = Objects.requireNonNull(coreEvidence, "coreEvidence");
        this.registrationPort = registrationPort;
    }

    // ----------------------------------------------------------------- prepare

    /**
     * PRE_BOUNDARY step: fixes {@code SINK_SUBMITTING} + sink key +
     * expected payload hash on the order and acquires both fences
     * ({@code OP_SHORT_TERM} and {@code RIGHT_LONG_TERM} on resource
     * {@code order:<orderId>}).
     */
    public PrepareResult prepare(Connection connection, PrepareCommand command) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        OrderRow order = requireOrder(connection, command.orderId());
        if (order.orderKind().equals(BlockOrderKind.CATALOG_BUY_PAID.name())) {
            throw new OrderRejectedException(
                    CustomBlockErrorCode.FORBIDDEN, OrderQuoteService.DETAIL_PAID_HOLD_DISABLED);
        }
        if (!order.orderKind().equals(BlockOrderKind.REGISTER_PAID.name())
                && !order.orderKind().equals(BlockOrderKind.MASS_PRODUCE_COIN.name())) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        if (!"CREATED".equals(order.orderStatus())) {
            throw new IllegalStateException("SINK prepare requires CREATED order, got " + order.orderStatus());
        }
        if (command.sinkIdempotencyKey() == null
                || !command.sinkIdempotencyKey().startsWith(SINK_KEY_PREFIX)) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        if (!order.deploymentId().equals(command.deploymentId()) || order.controlEpoch() != command.controlEpoch()) {
            throw new OrderRejectedException(CustomBlockErrorCode.TRANSFER_REVISION_CONFLICT, null);
        }
        if (command.stepGen() <= order.stepGen()) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        String expectedHash = CoreSchemaVerifier.computeExpectedCorePayloadHash(
                command.sinkIdempotencyKey(), order.buyerUuid(), order.amountMinor(), command.reasonCode());
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE block_orders SET order_status = 'SINK_SUBMITTING', sink_idempotency_key = ?,"
                        + " expected_core_payload_hash = ?, step_gen = ?, updated_epoch_sec = ?"
                        + " WHERE order_id = ? AND order_status = 'CREATED'")) {
            ps.setString(1, command.sinkIdempotencyKey());
            ps.setString(2, expectedHash);
            ps.setLong(3, command.stepGen());
            ps.setLong(4, command.nowEpochSec());
            ps.setString(5, command.orderId());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new IllegalStateException("SINK prepare CAS failed for order " + command.orderId());
        }
        if (command.previousShortFenceExternallyCommitted()) {
            Optional<ShortFenceGate.Fence> blocking =
                    ShortFenceGate.findBlockingShortTerm(connection, "order:" + command.orderId());
            if (blocking.isPresent()
                    && ShortFenceGate.STATE_AWAITING.equals(blocking.get().fenceState())) {
                ShortFenceGate.releaseCommittedAwaitingAnchor(connection, blocking.get().fenceId(), true);
            }
        }
        ShortFenceGate.acquireShortTerm(connection, command.fenceId(), "order:" + command.orderId(),
                "ORDER", command.orderId(), command.orderId(), command.boundaryId(), command.stepGen());
        ShortFenceGate.acquireLongTerm(connection, command.longFenceId(), "order:" + command.orderId(),
                "ORDER", command.orderId(), command.orderId(), command.boundaryId(), command.stepGen());
        insertEvent(connection, command.orderId(), command.boundaryId(), "CREATED", "SINK_SUBMITTING",
                "SINK_PREPARED", command.nowEpochSec());
        return new PrepareResult(command.orderId(), command.boundaryId(), expectedHash, command.stepGen());
    }

    // ---------------------------------------------------------------- dispatch

    /**
     * Handoff + async Core call. Performs no DB writes. A rejected handoff
     * returns {@code handedOff=false} and never calls the gateway; a transport
     * failure/timeout returns a null result (classification decides 0/3a from
     * the evidence reads, never from guessing).
     */
    public DispatchResult dispatch(DispatchCommand command) {
        Objects.requireNonNull(command, "command");
        // A bounded timeout and a real permit are mandatory proof inputs:
        // an unbounded join() could hang the caller forever, and a missing
        // permit can never prove handoff state.
        Objects.requireNonNull(command.timeout(), "timeout");
        Objects.requireNonNull(command.permit(), "permit");
        RuntimeExecutionGate.HandoffResult handoff =
                gate.handoffExternalEffect(command.permit(), command.capturedHaltEpoch());
        if (handoff != RuntimeExecutionGate.HandoffResult.HANDED_OFF) {
            return new DispatchResult(false, null, handoff.name());
        }
        try {
            CompletableFuture<SinkResult> future = sinkGateway.chargeAsync(command.request());
            Objects.requireNonNull(future, "sink gateway returned null future");
            SinkResult result = future.get(
                    command.timeout().toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
            return new DispatchResult(true, result, null);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new DispatchResult(true, null, "INTERRUPTED");
        } catch (ExecutionException | RuntimeException | java.util.concurrent.TimeoutException ex) {
            return new DispatchResult(true, null, ex.getClass().getSimpleName());
        }
    }

    // --------------------------------------------------------------- finalize

    public SettlementOutcome classifyAndFinalize(Connection connection, FinalizeCommand command)
            throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(command.permit(), "permit");
        return classifyAndFinalizeInternal(connection,
                command.orderId(), command.fenceId(), command.boundaryId(), command.stepGen(),
                command.sinkIdempotencyKey(), command.reasonCode(), command.deploymentId(),
                command.controlEpoch(), command.gatewayProbeAfter(), command.controlContextActive(),
                command.permit(), command.sinkResult(), command.nowEpochSec());
    }

    /**
     * Convenience composition: handoff + dispatch + classify/finalize for an
     * already-prepared order. Production code should prefer the split
     * {@code prepare} / {@code dispatch} / {@code classifyAndFinalize} flow so
     * no transaction is held across the Core call.
     */
    public SettlementOutcome settle(Connection connection, SettleCommand command) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(command.timeout(), "timeout");
        Objects.requireNonNull(command.permit(), "permit");
        OrderRow order = requireOrder(connection, command.orderId());
        SinkChargeRequest request = new SinkChargeRequest(command.sinkIdempotencyKey(), order.buyerUuid(),
                order.amountMinor(), command.reasonCode(), command.deploymentId(), command.controlEpoch());
        DispatchResult dispatched = dispatch(new DispatchCommand(
                command.permit(), command.capturedHaltEpoch(), request, command.timeout()));
        if (!dispatched.handedOff()) {
            throw new IllegalStateException("SINK handoff rejected: " + dispatched.transportError());
        }
        return classifyAndFinalizeInternal(connection,
                command.orderId(), command.fenceId(), command.boundaryId(), command.stepGen(),
                command.sinkIdempotencyKey(), command.reasonCode(), command.deploymentId(),
                command.controlEpoch(), command.gatewayProbeAfter(), command.controlContextActive(),
                command.permit(), dispatched.result(), command.nowEpochSec());
    }

    /**
     * Class 2a path: the permit was cancelled before any handoff. Cancellation
     * is only possible on a never-handed permit; the Core {@code operations}
     * count must still be proven 0 (unreadable -> class 0 halt, count &gt; 0 ->
     * class 3a quarantine).
     */
    public SettlementOutcome abortBeforeHandoff(Connection connection, AbortCommand command)
            throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(command.permit(), "permit");
        if (!gate.cancelBeforeStart(command.permit())) {
            throw new IllegalStateException("abortBeforeHandoff requires a never-started permit");
        }
        // Never fabricate PRESENT_VERIFIED / an active control context: the
        // caller's real observed values enter the head-first classification.
        // A null observation is unreadable (Classification 0 -> halt, nothing
        // confirmed, fences stay ACTIVE) before any class-2 closure runs.
        GatewayDiskProbeState observed = command.gatewayProbeAfter() == null
                ? GatewayDiskProbeState.UNREADABLE_UNKNOWN
                : command.gatewayProbeAfter();
        return classifyAndFinalizeInternal(connection,
                command.orderId(), command.fenceId(), command.boundaryId(), command.stepGen(),
                command.sinkIdempotencyKey(), command.reasonCode(), command.deploymentId(),
                command.controlEpoch(), observed, command.controlContextActive(),
                command.permit(), null, command.nowEpochSec());
    }

    private SettlementOutcome classifyAndFinalizeInternal(
            Connection connection,
            String orderId, String fenceId, String boundaryId, long stepGen,
            String sinkKey, String reasonCode, String deploymentId, long controlEpoch,
            GatewayDiskProbeState gatewayProbe, boolean controlContextActive,
            EffectLaunchPermit permit, SinkResult sinkResult, long nowSec) throws SQLException {
        OrderRow order = requireOrder(connection, orderId);
        CoreEvidence evidence;
        try {
            evidence = coreEvidence.readCommittedSink(
                    sinkKey, order.buyerUuid(), order.amountMinor(), reasonCode, deploymentId, controlEpoch);
        } catch (RuntimeException ex) {
            evidence = CoreEvidence.unreadable();
        }
        if (evidence == null) {
            evidence = CoreEvidence.unreadable();
        }
        String operationId = sinkResult != null && sinkResult.operationId().isPresent()
                ? sinkResult.operationId().get() : null;
        boolean operationIdUnassigned = operationId == null || count(connection,
                "SELECT COUNT(*) FROM block_orders WHERE core_operation_id = ? AND order_id <> ?",
                operationId, orderId) == 0L;
        boolean invariants = orderInvariantsMatch(order, stepGen, sinkKey, reasonCode, deploymentId, controlEpoch);
        ClassificationInputs inputs = new ClassificationInputs(
                evidence.readable(),
                gatewayProbe,
                sinkResult,
                permit != null && permit.everHandedOff(),
                permit != null && permit.state() == EffectLaunchPermit.PermitState.CANCELLED_BEFORE_START,
                evidence.operationCount(),
                evidence.committedSinkVerified(),
                invariants,
                controlContextActive,
                operationIdUnassigned);
        Classification classification = classify(inputs);
        return switch (classification) {
            case CLASS0_UNREADABLE_HALT -> {
                // Head gate: confirm nothing, write nothing, halt now.
                gate.triggerHalt("SINK_CLASS0_UNREADABLE:" + orderId);
                yield new SettlementOutcome(orderId, classification, order.orderStatus(),
                        order.expectedCorePayloadHash(), Optional.ofNullable(operationId));
            }
            case CLASS1_REAL_SUCCESS -> finalizeClass1(
                    connection, order, fenceId, boundaryId, operationId, nowSec);
            case CLASS2_PRE_REJECT_PROVED -> {
                int updated = updateOrderStatus(connection, orderId, "SINK_SUBMITTING",
                        "FAILED_PRE_SETTLEMENT", "PRE_REJECT_PROVED", nowSec, null);
                if (updated != 1) {
                    throw new IllegalStateException("class2 CAS failed for order " + orderId);
                }
                terminateWorldUseAfterPreReject(connection, orderId);
                releaseActiveLongFenceForOrder(connection, orderId);
                ShortFenceGate.markCommittedAwaitingAnchor(connection, fenceId, boundaryId);
                insertEvent(connection, orderId, boundaryId, "SINK_SUBMITTING",
                        "FAILED_PRE_SETTLEMENT", "SINK_CLASS2_PRE_REJECT", nowSec);
                yield new SettlementOutcome(orderId, classification, "FAILED_PRE_SETTLEMENT",
                        order.expectedCorePayloadHash(), Optional.empty());
            }
            case CLASS3A_COMMIT_UNKNOWN -> {
                int updated = updateOrderStatus(connection, orderId, "SINK_SUBMITTING",
                        "COMMIT_UNKNOWN", "SINK_CLASS3A_UNKNOWN", nowSec, null);
                if (updated != 1) {
                    throw new IllegalStateException("class3a CAS failed for order " + orderId);
                }
                // UNKNOWN keeps OP_SHORT_TERM='ACTIVE' and RIGHT_LONG_TERM='ACTIVE'.
                ShortFenceGate.assertUnknownKeepsActive(connection, fenceId);
                insertEvent(connection, orderId, boundaryId, "SINK_SUBMITTING",
                        "COMMIT_UNKNOWN", "SINK_CLASS3A_UNKNOWN", nowSec);
                yield new SettlementOutcome(orderId, classification, "COMMIT_UNKNOWN",
                        order.expectedCorePayloadHash(), Optional.ofNullable(operationId));
            }
        };
    }

    private SettlementOutcome finalizeClass1(
            Connection connection, OrderRow order, String fenceId, String boundaryId,
            String operationId, long nowSec) throws SQLException {
        if (order.orderKind().equals(BlockOrderKind.REGISTER_PAID.name())) {
            if (registrationPort == null) {
                throw new IllegalStateException(
                        "REGISTER_PAID class1 requires DefinitionRegistrationPort (no partial finalize)");
            }
            QuoteTerms terms = QuoteTerms.fromCanonicalJson(order.immutableTermsJson());
            registrationPort.registerFromPaidOrder(connection, new RegistrationContext(
                    order.orderId(), order.blockDefId(), order.buyerUuid(), order.draftId(),
                    order.immutableTermsJson(), terms.textureSha256()));
        }
        int updated = updateOrderStatus(connection, order.orderId(), "SINK_SUBMITTING",
                "PAID_PENDING_DELIVERY", null, nowSec, operationId);
        if (updated != 1) {
            throw new IllegalStateException("class1 CAS failed for order " + order.orderId());
        }
        ShortFenceGate.markCommittedAwaitingAnchor(connection, fenceId, boundaryId);
        insertEvent(connection, order.orderId(), boundaryId, "SINK_SUBMITTING",
                "PAID_PENDING_DELIVERY", "SINK_CLASS1_PAID", nowSec);
        return new SettlementOutcome(order.orderId(), Classification.CLASS1_REAL_SUCCESS,
                "PAID_PENDING_DELIVERY", order.expectedCorePayloadHash(), Optional.ofNullable(operationId));
    }

    /**
     * Class-2 world-use termination in the caller's transaction: only a
     * {@code PUT_CONFIRMED} use is terminated. Decrements
     * {@code world_texture_assets.ref_count} together with the use row:
     * remaining references keep the asset {@code UPLOADED_REFERENCED} and this
     * row becomes {@code RELEASED_POST_PUT_SHARED}; the last reference with no
     * {@code block_defs} references becomes {@code RETAINED_ORPHAN} and the
     * asset {@code ORPHAN_UNRECLAIMED} ({@code ever_put_submitted} stays 1).
     */
    public static boolean terminateWorldUseAfterPreReject(Connection connection, String orderId)
            throws SQLException {
        String sha;
        String phase;
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT sha256, phase FROM world_asset_uses WHERE order_id = ?")) {
            ps.setString(1, orderId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return false;
                }
                sha = rs.getString(1);
                phase = rs.getString(2);
            }
        }
        if (!"PUT_CONFIRMED".equals(phase)) {
            return false;
        }
        int decremented;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE world_texture_assets SET ref_count = ref_count - 1"
                        + " WHERE sha256 = ? AND ref_count > 0")) {
            ps.setString(1, sha);
            decremented = ps.executeUpdate();
        }
        if (decremented != 1) {
            throw new IllegalStateException("world ref_count decrement failed for sha " + sha);
        }
        long refCount;
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT ref_count FROM world_texture_assets WHERE sha256 = ?")) {
            ps.setString(1, sha);
            try (ResultSet rs = ps.executeQuery()) {
                refCount = rs.next() ? rs.getLong(1) : -1L;
            }
        }
        long defRefs = count(connection,
                "SELECT COUNT(*) FROM block_defs WHERE texture_sha256 = ?", sha);
        String usePhase;
        if (refCount > 0 || defRefs > 0) {
            usePhase = "RELEASED_POST_PUT_SHARED";
        } else {
            usePhase = "RETAINED_ORPHAN";
            int promoted;
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE world_texture_assets SET asset_status = 'ORPHAN_UNRECLAIMED'"
                            + " WHERE sha256 = ? AND asset_status = 'UPLOADED_REFERENCED'"
                            + " AND ever_put_submitted = 1 AND ref_count = 0")) {
                ps.setString(1, sha);
                promoted = ps.executeUpdate();
            }
            if (promoted != 1) {
                throw new IllegalStateException("orphan promotion failed for sha " + sha);
            }
        }
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE world_asset_uses SET phase = ? WHERE order_id = ? AND phase = 'PUT_CONFIRMED'")) {
            ps.setString(1, usePhase);
            ps.setString(2, orderId);
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new IllegalStateException("world_asset_uses termination CAS failed for order " + orderId);
        }
        return true;
    }

    /** Releases the order's ACTIVE long-term fence when one exists (class 2). */
    static void releaseActiveLongFenceForOrder(Connection connection, String orderId) throws SQLException {
        String fenceId = null;
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT fence_id FROM operation_fences WHERE resource_key = ?"
                        + " AND owner_kind = 'ORDER' AND owner_id = ? AND fence_kind = 'RIGHT_LONG_TERM'"
                        + " AND fence_state = 'ACTIVE'")) {
            ps.setString(1, "order:" + orderId);
            ps.setString(2, orderId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    fenceId = rs.getString(1);
                }
            }
        }
        if (fenceId != null) {
            ShortFenceGate.releaseLongTerm(connection, fenceId);
        }
    }

    // ------------------------------------------------------------------ helpers

    private boolean orderInvariantsMatch(
            OrderRow order, long stepGen, String sinkKey, String reasonCode,
            String deploymentId, long controlEpoch) {
        if (!"SINK_SUBMITTING".equals(order.orderStatus())) {
            return false;
        }
        if (order.stepGen() != stepGen) {
            return false;
        }
        if (!order.deploymentId().equals(deploymentId) || order.controlEpoch() != controlEpoch) {
            return false;
        }
        if (order.sinkIdempotencyKey() == null || !order.sinkIdempotencyKey().equals(sinkKey)) {
            return false;
        }
        if (order.expectedCorePayloadHash() == null) {
            return false;
        }
        try {
            String expected = CoreSchemaVerifier.computeExpectedCorePayloadHash(
                    sinkKey, order.buyerUuid(), order.amountMinor(), reasonCode);
            if (!expected.equals(order.expectedCorePayloadHash())) {
                return false;
            }
        } catch (IllegalArgumentException ex) {
            return false;
        }
        return order.termsFingerprint().equals(Sha256.hexOfUtf8(order.immutableTermsJson()));
    }

    private static int updateOrderStatus(
            Connection connection, String orderId, String fromStatus, String toStatus,
            String terminalReason, long nowSec, String coreOperationId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE block_orders SET order_status = ?, terminal_reason = ?,"
                        + " core_operation_id = COALESCE(?, core_operation_id), updated_epoch_sec = ?"
                        + " WHERE order_id = ? AND order_status = ?")) {
            ps.setString(1, toStatus);
            ps.setString(2, terminalReason);
            ps.setString(3, coreOperationId);
            ps.setLong(4, nowSec);
            ps.setString(5, orderId);
            ps.setString(6, fromStatus);
            return ps.executeUpdate();
        }
    }

    private static void insertEvent(
            Connection connection, String orderId, String boundaryId, String fromStatus,
            String toStatus, String detailCode, long nowSec) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO block_order_events(order_id, boundary_id, from_status, to_status,"
                        + " detail_code, created_epoch_sec) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, orderId);
            ps.setString(2, boundaryId);
            ps.setString(3, fromStatus);
            ps.setString(4, toStatus);
            ps.setString(5, detailCode);
            ps.setLong(6, nowSec);
            ps.executeUpdate();
        }
    }

    private static OrderRow requireOrder(Connection connection, String orderId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT order_id, order_kind, order_status, buyer_uuid, block_def_id, draft_id,"
                        + " step_gen, deployment_id, control_epoch, amount_minor, sink_idempotency_key,"
                        + " expected_core_payload_hash, terms_fingerprint, immutable_terms_json"
                        + " FROM block_orders WHERE order_id = ?")) {
            ps.setString(1, orderId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_NOT_FOUND, null);
                }
                return new OrderRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getLong(7), rs.getString(8), rs.getLong(9),
                        rs.getLong(10), rs.getString(11), rs.getString(12), rs.getString(13), rs.getString(14));
            }
        }
    }

    private static long count(Connection connection, String sql, String... params) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setString(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }
}
