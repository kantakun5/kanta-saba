package dev.fugu.blocks.order;

import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.db.PlayerLineageStore;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.model.DatProbeContext;
import dev.fugu.blocks.model.PlayerDatProbeEvaluation;
import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;

/**
 * Material debit / item grant delivery (B-233b design 3.3, boundary
 * {@code asset:<attemptId>}). Covers {@code MASS_PRODUCE_MATERIAL} base-material
 * {@code DEBIT} (64 vanilla items consumed, then the order becomes
 * {@code PAID_PENDING_DELIVERY}) and {@code GRANT} delivery for every paid/free
 * order (items granted only on the explicit claim; ground-drop substitution is
 * forbidden and lives in the plugin lane).
 *
 * <p>All methods run on the caller's single-writer transaction. Frozen rules:
 *
 * <ul>
 *   <li>First-ever attempt creates {@code player_asset_generations} +
 *       reservation gen 1 atomically in the same transaction
 *       ({@link PlayerLineageStore#allocateReservation} refuses autoCommit);
 *       later attempts allocate {@code next_alloc_gen} with no reuse of a
 *       burned {@code NO_EFFECT} generation.</li>
 *   <li>Phase-1 gate: generation 0 requires
 *       {@code READABLE_CLEAN_NO_CUSTOM_MARKERS} plus 1-to-1 bijection
 *       classification {@code G0/G1} (begin) or {@code G2} (PREPARED
 *       unexercised); {@code FILE_ABSENT}/{@code OWNER_MISMATCH}/
 *       {@code MULTIPLE_OR_CORRUPT_OR_UNREADABLE} are never genesis successes.
 *       Generation &gt;= 1 requires {@code READABLE_WITH_CUSTOM_MARKERS} and a
 *       holding bijection. The .dat before-image proof itself (gen/fingerprint
 *       unchanged, nonce/receipt absent) is supplied by the world-lane probe
 *       as {@code preEffectAbsenceProved}; this service never guesses it.</li>
 *   <li>{@code INTERMEDIATE_UPDATE} moves {@code asset_attempts} and the
 *       reservation to {@code SUBMITTED} in the same transaction; after that
 *       point {@code NO_EFFECT} is impossible ({@link #markUnknownAttempt}).</li>
 *   <li>{@code GRANT PREPARED} proven-unexercised close is one transaction:
 *       attempt + reservation {@code NO_EFFECT}, order back to
 *       {@code PAID_PENDING_DELIVERY} with {@code delivery_attempt_id=NULL}
 *       and the long-term right kept {@code ACTIVE}. {@code DEBIT} instead
 *       ends {@code CANCELLED_PRE_SETTLEMENT} with the long fence released.
 *       The next claim uses a fresh attempt/boundary/generation/nonce.</li>
 *   <li>After {@code HALTED}, .dat reads are observations only:
 *       {@link #observeAfterHalt} writes nothing, and every mutating method
 *       refuses before any write while the gate is halted.</li>
 *   <li>Success ({@code PROVED}) promotes the committed generation with all
 *       {@code last_*} columns in the same transaction and moves the short
 *       fence to {@code COMMITTED_AWAITING_ANCHOR}.</li>
 * </ul>
 */
public final class DeliveryGrantService {

    public static final String OP_DEBIT = "DEBIT";
    public static final String OP_GRANT = "GRANT";

    private final RuntimeExecutionGate gate;

    public DeliveryGrantService(RuntimeExecutionGate gate) {
        this.gate = Objects.requireNonNull(gate, "gate");
    }

    // ---------------------------------------------------------------- records

    public record BeginCommand(
            String attemptId,
            String boundaryId,
            String fenceId,
            String orderId,
            String actorUuid,
            String opKind,
            String sessionGen,
            String saveNonce,
            String receiptKey,
            String liveStateVer,
            String beforeJson,
            String afterJson,
            PlayerDatProbeState probeState,
            long stepGen,
            long nowEpochSec,
            long nowEpochMs,
            boolean previousShortFenceExternallyCommitted) {}

    public record BeginResult(
            String attemptId, long reservedGen, String lineageFingerprint,
            String boundaryId, String orderStatusAfter) {}

    public record ProveCommand(
            String attemptId,
            String boundaryId,
            String fenceId,
            String orderId,
            String actorUuid,
            String opKind,
            String evidenceJson,
            String trackedStateDigest,
            long nowEpochSec,
            long nowEpochMs) {}

    public record NoEffectCommand(
            String orderId,
            String attemptId,
            String boundaryId,
            String fenceId,
            String actorUuid,
            String opKind,
            PlayerDatProbeState probeState,
            boolean preEffectAbsenceProved,
            long nowEpochSec,
            long nowEpochMs) {}

    public record NoEffectResult(
            String attemptId, long reservedGen, String orderStatusAfter) {}

    public record UnknownCommand(
            String orderId,
            String attemptId,
            String boundaryId,
            String actorUuid,
            String opKind,
            String reasonCode,
            long nowEpochSec,
            long nowEpochMs) {}

    public record FreePurchaseCommand(
            String orderId,
            String buyerUuid,
            String fenceId,
            String longFenceId,
            String boundaryId,
            long stepGen,
            boolean worldTexturePresentVerified,
            boolean previousShortFenceExternallyCommitted,
            long nowEpochSec) {}

    /**
     * Free catalog purchase settlement ({@code CATALOG_BUY_FREE} boundary
     * {@code free:<orderId>:<attemptId>}): re-validates buyer != creator,
     * {@code PUBLIC+ACTIVE+price==0} and the world texture's proved presence
     * (attested by the caller's Gateway disk probe), acquires short + long
     * fences and moves {@code CREATED -> PAID_PENDING_DELIVERY} with the long
     * right kept ACTIVE for the later GRANT. No currency API is called.
     */
    public void confirmFreePurchase(Connection connection, FreePurchaseCommand command)
            throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        requireNotHalted();
        String orderKind;
        String orderStatus;
        String buyerUuid;
        String sellerUuid;
        String blockDefId;
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT order_kind, order_status, buyer_uuid, seller_uuid, block_def_id"
                        + " FROM block_orders WHERE order_id = ?")) {
            ps.setString(1, command.orderId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_NOT_FOUND, null);
                }
                orderKind = rs.getString(1);
                orderStatus = rs.getString(2);
                buyerUuid = rs.getString(3);
                sellerUuid = rs.getString(4);
                blockDefId = rs.getString(5);
            }
        }
        if (!"CATALOG_BUY_FREE".equals(orderKind) || !"CREATED".equals(orderStatus)) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        if (!buyerUuid.equals(command.buyerUuid())) {
            throw new OrderRejectedException(CustomBlockErrorCode.FORBIDDEN, null);
        }
        if (!command.worldTexturePresentVerified()) {
            throw new OrderRejectedException(
                    CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, OrderQuoteService.DETAIL_WORLD_ASSET_UNPROVED);
        }
        String creatorUuid;
        String visibility;
        String lifecycle;
        long price;
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT creator_uuid, visibility, lifecycle_state, public_price_minor"
                        + " FROM block_defs WHERE block_def_id = ?")) {
            ps.setString(1, blockDefId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_NOT_FOUND, null);
                }
                creatorUuid = rs.getString(1);
                visibility = rs.getString(2);
                lifecycle = rs.getString(3);
                price = rs.getLong(4);
            }
        }
        if (buyerUuid.equals(creatorUuid)) {
            throw new OrderRejectedException(
                    CustomBlockErrorCode.FORBIDDEN, OrderQuoteService.DETAIL_SELF_PURCHASE);
        }
        if (!creatorUuid.equals(sellerUuid) || !"PUBLIC".equals(visibility)
                || !"ACTIVE".equals(lifecycle) || price != 0L) {
            throw new OrderRejectedException(CustomBlockErrorCode.TRANSFER_NOT_ELIGIBLE, null);
        }
        releaseAwaitingShortFenceIfProved(connection, "order:" + command.orderId(),
                command.previousShortFenceExternallyCommitted());
        ShortFenceGate.acquireShortTerm(connection, command.fenceId(), "order:" + command.orderId(),
                "ORDER", command.orderId(), command.orderId(), command.boundaryId(), command.stepGen());
        ShortFenceGate.acquireLongTerm(connection, command.longFenceId(), "order:" + command.orderId(),
                "ORDER", command.orderId(), command.orderId(), command.boundaryId(), command.stepGen());
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE block_orders SET order_status = 'PAID_PENDING_DELIVERY', updated_epoch_sec = ?"
                        + " WHERE order_id = ? AND order_status = 'CREATED'")) {
            ps.setLong(1, command.nowEpochSec());
            ps.setString(2, command.orderId());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new IllegalStateException("free purchase CAS failed for order " + command.orderId());
        }
        ShortFenceGate.markCommittedAwaitingAnchor(connection, command.fenceId(), command.boundaryId());
        insertEvent(connection, command.orderId(), command.boundaryId(), "CREATED",
                "PAID_PENDING_DELIVERY", "FREE_PURCHASE_PAID", command.nowEpochSec());
    }

    /** Read-only observation after HALTED; never a business confirmation. */
    public record HaltObservation(
            PlayerDatProbeState probeState,
            PlayerDatProbeEvaluation.Disposition disposition,
            long minCommittedGen) {}

    private record AttemptRow(
            String attemptId, String orderId, String actorUuid, String action,
            long expectedAssetGen, String phase, String boundaryId) {}

    private record OrderLite(String orderKind, String orderStatus, String buyerUuid) {}

    // -------------------------------------------------------------------- begin

    /**
     * BEGIN_BOUNDARY for one DEBIT/GRANT attempt: phase-1 probe gate,
     * atomic generation-row creation (first time) + reservation allocation,
     * {@code asset_attempts(PREPARED)} insert, order transition, short fence.
     */
    public BeginResult beginAttempt(Connection connection, BeginCommand command) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        requireNotHalted();
        validateOpKind(command.opKind());
        if (!CustomBlockContract.isValidCanonicalUuid(command.actorUuid())) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_UUID, null);
        }
        if (!CustomBlockContract.isValidSha256(command.liveStateVer())) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        requireNonBlank(command.attemptId(), "attemptId");
        requireNonBlank(command.boundaryId(), "boundaryId");
        requireNonBlank(command.saveNonce(), "saveNonce");
        requireNonBlank(command.receiptKey(), "receiptKey");
        requireNonBlank(command.beforeJson(), "beforeJson");
        requireNonBlank(command.afterJson(), "afterJson");
        OrderLite order = requireOrder(connection, command.orderId());
        if (!order.buyerUuid().equals(command.actorUuid())) {
            throw new OrderRejectedException(CustomBlockErrorCode.FORBIDDEN, null);
        }
        String expectedStatus;
        if (OP_DEBIT.equals(command.opKind())) {
            if (!"MASS_PRODUCE_MATERIAL".equals(order.orderKind())) {
                throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
            }
            expectedStatus = "CREATED";
            if (!expectedStatus.equals(order.orderStatus())) {
                throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
            }
        } else {
            expectedStatus = "PAID_PENDING_DELIVERY";
            if (!expectedStatus.equals(order.orderStatus())) {
                throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
            }
        }
        if (count(connection,
                "SELECT COUNT(*) FROM asset_attempts WHERE order_id = ? AND action = ? AND phase <> 'NO_EFFECT'",
                command.orderId(), command.opKind()) > 0) {
            throw new OrderRejectedException(CustomBlockErrorCode.PLAYER_IN_FLIGHT, null);
        }
        requirePhase1ForBegin(connection, command.actorUuid(), command.probeState());

        PlayerLineageStore.ReservationRow reservation = PlayerLineageStore.allocateReservation(
                connection, command.actorUuid(), command.opKind(), command.attemptId(),
                command.saveNonce(), null, command.nowEpochMs());
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO asset_attempts(attempt_id, boundary_id, order_id, actor_uuid, session_gen,"
                        + " action, expected_asset_gen, lineage_fingerprint, live_state_ver, before_json,"
                        + " after_json, receipt_key, save_nonce, evidence_json, phase, created_epoch_sec,"
                        + " updated_epoch_sec) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL,"
                        + " 'PREPARED', ?, ?)")) {
            ps.setString(1, command.attemptId());
            ps.setString(2, command.boundaryId());
            ps.setString(3, command.orderId());
            ps.setString(4, command.actorUuid());
            ps.setString(5, command.sessionGen());
            ps.setString(6, command.opKind());
            ps.setLong(7, reservation.reservedGen());
            ps.setString(8, reservation.lineageFingerprint());
            ps.setString(9, command.liveStateVer());
            ps.setString(10, command.beforeJson());
            ps.setString(11, command.afterJson());
            ps.setString(12, command.receiptKey());
            ps.setString(13, command.saveNonce());
            ps.setLong(14, command.nowEpochSec());
            ps.setLong(15, command.nowEpochSec());
            ps.executeUpdate();
        }
        String newStatus = OP_DEBIT.equals(command.opKind()) ? "MATERIAL_DEBITING" : "DELIVERING";
        String attemptColumn = OP_DEBIT.equals(command.opKind()) ? "material_attempt_id" : "delivery_attempt_id";
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE block_orders SET order_status = ?, " + attemptColumn + " = ?, updated_epoch_sec = ?"
                        + " WHERE order_id = ? AND order_status = ?")) {
            ps.setString(1, newStatus);
            ps.setString(2, command.attemptId());
            ps.setLong(3, command.nowEpochSec());
            ps.setString(4, command.orderId());
            ps.setString(5, expectedStatus);
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new IllegalStateException("order transition CAS failed for attempt " + command.attemptId());
        }
        if (OP_DEBIT.equals(command.opKind())) {
            // DEBIT PRE_BOUNDARY also takes the long-term right: it survives
            // PROVED (PAID_PENDING_DELIVERY) and is released by NO_EFFECT.
            ShortFenceGate.acquireLongTerm(connection, command.fenceId() + "-long",
                    "order:" + command.orderId(), "ORDER", command.orderId(), command.orderId(),
                    command.boundaryId(), command.stepGen());
        }
        releaseAwaitingShortFenceIfProved(connection, "order:" + command.orderId(),
                command.previousShortFenceExternallyCommitted());
        ShortFenceGate.acquireShortTerm(connection, command.fenceId(), "order:" + command.orderId(),
                "ORDER", command.orderId(), command.orderId(), command.boundaryId(), command.stepGen());
        insertEvent(connection, command.orderId(), command.boundaryId(), expectedStatus, newStatus,
                "ASSET_BEGIN_" + command.opKind(), command.nowEpochSec());
        return new BeginResult(command.attemptId(), reservation.reservedGen(),
                reservation.lineageFingerprint(), command.boundaryId(), newStatus);
    }

    // ------------------------------------------------------------------- submit

    /**
     * INTERMEDIATE_UPDATE: attempt and reservation move to SUBMITTED in the
     * same transaction. After this point the attempt can never close as
     * NO_EFFECT.
     */
    public void submitAttempt(Connection connection, String attemptId, long nowEpochMs) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        requireNotHalted();
        AttemptRow attempt = requireAttempt(connection, attemptId);
        if (!"PREPARED".equals(attempt.phase())) {
            throw new IllegalStateException("submit requires PREPARED attempt, got " + attempt.phase());
        }
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE asset_attempts SET phase = 'SUBMITTED', updated_epoch_sec = ?"
                        + " WHERE attempt_id = ? AND phase = 'PREPARED'")) {
            ps.setLong(1, nowEpochMs / 1000L);
            ps.setString(2, attemptId);
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new IllegalStateException("asset_attempts SUBMITTED CAS failed for " + attemptId);
        }
        PlayerLineageStore.markSubmitted(connection, attempt.actorUuid(), attempt.expectedAssetGen(), nowEpochMs);
    }

    // -------------------------------------------------------------------- prove

    /**
     * FINALIZE success: attempt PROVED (with evidence), reservation COMMITTED
     * and generation {@code last_*} promoted atomically, order terminal
     * transition (DEBIT -&gt; PAID_PENDING_DELIVERY keeping the long right;
     * GRANT -&gt; DELIVERED releasing it), short fence awaiting-anchor.
     */
    public void proveAttempt(Connection connection, ProveCommand command) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        requireNotHalted();
        validateOpKind(command.opKind());
        requireNonBlank(command.evidenceJson(), "evidenceJson");
        if (!CustomBlockContract.isValidSha256(command.trackedStateDigest())) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        AttemptRow attempt = requireAttempt(connection, command.attemptId());
        if (!attempt.orderId().equals(command.orderId())
                || !attempt.actorUuid().equals(command.actorUuid())
                || !attempt.action().equals(command.opKind())
                || !attempt.boundaryId().equals(command.boundaryId())) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        if (!"SUBMITTED".equals(attempt.phase())) {
            throw new IllegalStateException("prove requires SUBMITTED attempt, got " + attempt.phase());
        }
        PlayerLineageStore.commitGeneration(connection, command.actorUuid(), attempt.expectedAssetGen(),
                command.attemptId(), command.opKind(), command.trackedStateDigest(), command.nowEpochMs());
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE asset_attempts SET phase = 'PROVED', evidence_json = ?, updated_epoch_sec = ?"
                        + " WHERE attempt_id = ? AND phase = 'SUBMITTED'")) {
            ps.setString(1, command.evidenceJson());
            ps.setLong(2, command.nowEpochSec());
            ps.setString(3, command.attemptId());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new IllegalStateException("asset_attempts PROVED CAS failed for " + command.attemptId());
        }
        String toStatus = OP_DEBIT.equals(command.opKind()) ? "PAID_PENDING_DELIVERY" : "DELIVERED";
        String fromStatus = OP_DEBIT.equals(command.opKind()) ? "MATERIAL_DEBITING" : "DELIVERING";
        int orderUpdated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE block_orders SET order_status = ?, updated_epoch_sec = ?"
                        + " WHERE order_id = ? AND order_status = ?")) {
            ps.setString(1, toStatus);
            ps.setLong(2, command.nowEpochSec());
            ps.setString(3, command.orderId());
            ps.setString(4, fromStatus);
            orderUpdated = ps.executeUpdate();
        }
        if (orderUpdated != 1) {
            throw new IllegalStateException("prove order CAS failed for order " + command.orderId());
        }
        if (OP_GRANT.equals(command.opKind())) {
            SinkSettlementService.releaseActiveLongFenceForOrder(connection, command.orderId());
        }
        ShortFenceGate.markCommittedAwaitingAnchor(connection, command.fenceId(), command.boundaryId());
        insertEvent(connection, command.orderId(), command.boundaryId(), fromStatus, toStatus,
                "ASSET_PROVED_" + command.opKind(), command.nowEpochSec());
    }

    // ----------------------------------------------------------------- no-effect

    /**
     * PREPARED proven-unexercised close (same transaction): attempt and
     * reservation {@code NO_EFFECT} (generation stays burned), GRANT returns
     * to {@code PAID_PENDING_DELIVERY} with the long right kept ACTIVE, DEBIT
     * ends {@code CANCELLED_PRE_SETTLEMENT} with the long fence released,
     * short fence awaiting-anchor. Refused entirely while HALTED (the .dat
     * observation is then read-only — see {@link #observeAfterHalt}) and
     * refused after SUBMITTED.
     */
    public NoEffectResult closeNoEffectPrepared(Connection connection, NoEffectCommand command)
            throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        requireNotHalted();
        validateOpKind(command.opKind());
        AttemptRow attempt = requireAttempt(connection, command.attemptId());
        if (!attempt.orderId().equals(command.orderId())
                || !attempt.actorUuid().equals(command.actorUuid())
                || !attempt.action().equals(command.opKind())
                || !attempt.boundaryId().equals(command.boundaryId())) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        if (!"PREPARED".equals(attempt.phase())) {
            throw new IllegalStateException(
                    "NO_EFFECT close requires PREPARED attempt, got " + attempt.phase()
                            + " (SUBMITTED attempts quarantine as UNKNOWN instead)");
        }
        if (!command.preEffectAbsenceProved()) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        requirePhase1ForNoEffect(connection, command.actorUuid(), command.probeState(), command.attemptId());

        int attemptUpdated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE asset_attempts SET phase = 'NO_EFFECT', updated_epoch_sec = ?"
                        + " WHERE attempt_id = ? AND phase = 'PREPARED'")) {
            ps.setLong(1, command.nowEpochSec());
            ps.setString(2, command.attemptId());
            attemptUpdated = ps.executeUpdate();
        }
        if (attemptUpdated != 1) {
            throw new IllegalStateException("asset_attempts NO_EFFECT CAS failed for " + command.attemptId());
        }
        PlayerLineageStore.markNoEffect(
                connection, command.actorUuid(), attempt.expectedAssetGen(), command.nowEpochMs());

        String toStatus;
        int orderUpdated;
        if (OP_GRANT.equals(command.opKind())) {
            toStatus = "PAID_PENDING_DELIVERY";
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE block_orders SET order_status = 'PAID_PENDING_DELIVERY',"
                            + " delivery_attempt_id = NULL, updated_epoch_sec = ?"
                            + " WHERE order_id = ? AND order_status = 'DELIVERING'")) {
                ps.setLong(1, command.nowEpochSec());
                ps.setString(2, command.orderId());
                orderUpdated = ps.executeUpdate();
            }
        } else {
            toStatus = "CANCELLED_PRE_SETTLEMENT";
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE block_orders SET order_status = 'CANCELLED_PRE_SETTLEMENT',"
                            + " material_attempt_id = NULL, updated_epoch_sec = ?"
                            + " WHERE order_id = ? AND order_status = 'MATERIAL_DEBITING'")) {
                ps.setLong(1, command.nowEpochSec());
                ps.setString(2, command.orderId());
                orderUpdated = ps.executeUpdate();
            }
        }
        if (orderUpdated != 1) {
            throw new IllegalStateException("NO_EFFECT order CAS failed for order " + command.orderId());
        }
        if (OP_DEBIT.equals(command.opKind())) {
            SinkSettlementService.releaseActiveLongFenceForOrder(connection, command.orderId());
        }
        // GRANT keeps RIGHT_LONG_TERM ACTIVE (the long-lived claim right).
        ShortFenceGate.markCommittedAwaitingAnchor(connection, command.fenceId(), command.boundaryId());
        insertEvent(connection, command.orderId(), command.boundaryId(),
                OP_GRANT.equals(command.opKind()) ? "DELIVERING" : "MATERIAL_DEBITING",
                toStatus, "ASSET_NO_EFFECT_" + command.opKind(), command.nowEpochSec());
        return new NoEffectResult(command.attemptId(), attempt.expectedAssetGen(), toStatus);
    }

    // ------------------------------------------------------------------ unknown

    /**
     * UNKNOWN quarantine: attempt + reservation UNKNOWN, order
     * {@code MATERIAL_DEBIT_UNKNOWN}/{@code DELIVERY_UNKNOWN}, both fences
     * kept ACTIVE (step-7 excluded). Never rewrites to NO_EFFECT.
     */
    public void markUnknownAttempt(Connection connection, UnknownCommand command) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        requireNotHalted();
        validateOpKind(command.opKind());
        AttemptRow attempt = requireAttempt(connection, command.attemptId());
        if (!attempt.orderId().equals(command.orderId())
                || !attempt.actorUuid().equals(command.actorUuid())
                || !attempt.action().equals(command.opKind())
                || !attempt.boundaryId().equals(command.boundaryId())) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        int attemptUpdated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE asset_attempts SET phase = 'UNKNOWN', evidence_json = ?, updated_epoch_sec = ?"
                        + " WHERE attempt_id = ? AND phase IN ('PREPARED', 'SUBMITTED')")) {
            ps.setString(1, command.reasonCode());
            ps.setLong(2, command.nowEpochSec());
            ps.setString(3, command.attemptId());
            attemptUpdated = ps.executeUpdate();
        }
        if (attemptUpdated != 1) {
            throw new IllegalStateException("asset_attempts UNKNOWN CAS failed for " + command.attemptId());
        }
        PlayerLineageStore.markUnknown(
                connection, command.actorUuid(), attempt.expectedAssetGen(), command.nowEpochMs());
        String toStatus = OP_DEBIT.equals(command.opKind()) ? "MATERIAL_DEBIT_UNKNOWN" : "DELIVERY_UNKNOWN";
        String fromStatus = OP_DEBIT.equals(command.opKind()) ? "MATERIAL_DEBITING" : "DELIVERING";
        int orderUpdated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE block_orders SET order_status = ?, updated_epoch_sec = ?"
                        + " WHERE order_id = ? AND order_status = ?")) {
            ps.setString(1, toStatus);
            ps.setLong(2, command.nowEpochSec());
            ps.setString(3, command.orderId());
            ps.setString(4, fromStatus);
            orderUpdated = ps.executeUpdate();
        }
        if (orderUpdated != 1) {
            throw new IllegalStateException("UNKNOWN order CAS failed for order " + command.orderId());
        }
        insertEvent(connection, command.orderId(), command.boundaryId(), fromStatus, toStatus,
                "ASSET_UNKNOWN_" + command.opKind(), command.nowEpochSec());
    }

    // ------------------------------------------------------------- halt observe

    /**
     * Read-only .dat observation after HALTED (or Step-3 residual): returns
     * the separated disposition and changes no business row. The claim right
     * ({@code PAID_PENDING_DELIVERY} + long fence) stays as-is for the
     * separate approved quiescence-preservation flow.
     */
    public HaltObservation observeAfterHalt(
            Connection connection, String actorUuid, PlayerDatProbeState probeState) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(probeState, "probeState");
        if (!gate.isHalted()) {
            throw new IllegalStateException("observeAfterHalt requires a HALTED gate");
        }
        long minGen = 0L;
        Optional<PlayerLineageStore.GenerationRow> generation =
                PlayerLineageStore.findGeneration(connection, actorUuid);
        if (generation.isPresent()) {
            minGen = generation.get().minCommittedGen();
        }
        PlayerDatProbeEvaluation.Disposition disposition = PlayerDatProbeEvaluation.evaluate(
                probeState, minGen, DatProbeContext.HALTED_OR_STEP3_OBSERVATION_ONLY, false);
        return new HaltObservation(probeState, disposition, minGen);
    }

    // -------------------------------------------------------------------- gates

    private void requirePhase1ForBegin(Connection c, String actorUuid, PlayerDatProbeState probe)
            throws SQLException {
        Objects.requireNonNull(probe, "probeState");
        Optional<PlayerLineageStore.GenerationRow> generation =
                PlayerLineageStore.findGeneration(c, actorUuid);
        if (generation.isEmpty() || generation.get().minCommittedGen() == 0L) {
            PlayerLineageStore.Phase1Classification cls =
                    PlayerLineageStore.classifyPhase1(c, actorUuid, probe, null);
            if (cls != PlayerLineageStore.Phase1Classification.G0
                    && cls != PlayerLineageStore.Phase1Classification.G1) {
                throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, cls.name());
            }
            return;
        }
        if (probe != PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        PlayerLineageStore.BijectionResult bijection = PlayerLineageStore.checkBijection(c, actorUuid);
        if (!bijection.holds()) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                    bijection.violations().isEmpty() ? "BIJECTION" : bijection.violations().get(0));
        }
    }

    private void requirePhase1ForNoEffect(
            Connection c, String actorUuid, PlayerDatProbeState probe, String attemptId) throws SQLException {
        Objects.requireNonNull(probe, "probeState");
        Optional<PlayerLineageStore.GenerationRow> generation =
                PlayerLineageStore.findGeneration(c, actorUuid);
        if (generation.isEmpty() || generation.get().minCommittedGen() == 0L) {
            PlayerLineageStore.Phase1Classification cls =
                    PlayerLineageStore.classifyPhase1(c, actorUuid, probe, attemptId);
            if (cls != PlayerLineageStore.Phase1Classification.G2) {
                throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, cls.name());
            }
            return;
        }
        if (probe != PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        PlayerLineageStore.BijectionResult bijection = PlayerLineageStore.checkBijection(c, actorUuid);
        if (!bijection.holds()) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                    bijection.violations().isEmpty() ? "BIJECTION" : bijection.violations().get(0));
        }
    }

    /**
     * Next-boundary handover (design 2.2.3 step 1): only an
     * externally-proved {@code COMMITTED_AWAITING_ANCHOR} fence may move to
     * {@code RELEASED} in this transaction; the caller attests the external
     * WAL proof through the command flag. ACTIVE fences are never touched.
     */
    private static void releaseAwaitingShortFenceIfProved(
            Connection c, String resourceKey, boolean externallyCommitted) throws SQLException {
        if (!externallyCommitted) {
            return;
        }
        Optional<ShortFenceGate.Fence> blocking = ShortFenceGate.findBlockingShortTerm(c, resourceKey);
        if (blocking.isPresent()
                && ShortFenceGate.STATE_AWAITING.equals(blocking.get().fenceState())) {
            ShortFenceGate.releaseCommittedAwaitingAnchor(c, blocking.get().fenceId(), true);
        }
    }

    private void requireNotHalted() {
        if (gate.isHalted()) {
            throw new IllegalStateException(
                    "HALTED: .dat observation is read-only; business confirmation is forbidden");
        }
    }

    // ------------------------------------------------------------------ queries

    private static AttemptRow requireAttempt(Connection c, String attemptId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT attempt_id, order_id, actor_uuid, action, expected_asset_gen, phase,"
                        + " boundary_id FROM asset_attempts WHERE attempt_id = ?")) {
            ps.setString(1, attemptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_NOT_FOUND, null);
                }
                return new AttemptRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getLong(5), rs.getString(6), rs.getString(7));
            }
        }
    }

    private static OrderLite requireOrder(Connection c, String orderId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT order_kind, order_status, buyer_uuid FROM block_orders WHERE order_id = ?")) {
            ps.setString(1, orderId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_NOT_FOUND, null);
                }
                return new OrderLite(rs.getString(1), rs.getString(2), rs.getString(3));
            }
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

    private static long count(Connection c, String sql, String... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setString(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static void validateOpKind(String opKind) {
        if (!OP_DEBIT.equals(opKind) && !OP_GRANT.equals(opKind)) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
    }

    private static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
    }
}
