package dev.fugu.core.operation;

import dev.fugu.api.admission.AdmissionService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.OperationStatus;
import dev.fugu.core.admission.AdmissionGate;
import dev.fugu.core.control.ControlPlane;
import dev.fugu.core.currency.CurrencyCore;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import dev.fugu.core.entitlement.EntitlementCore;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

public final class OperationCoordinator implements OperationService {
    private final SingleWriterSqliteEngine engine;
    private final AdmissionGate admissionGate;
    private final ControlPlane controlPlane;
    private final CurrencyCore currencyCore;
    private final EntitlementCore entitlementCore;
    private final List<Consumer<PlayerId>> entitlementListeners = new CopyOnWriteArrayList<>();

    public OperationCoordinator(
            SingleWriterSqliteEngine engine,
            AdmissionGate admissionGate,
            ControlPlane controlPlane,
            CurrencyCore currencyCore,
            EntitlementCore entitlementCore) {
        this.engine = engine;
        this.admissionGate = admissionGate;
        this.controlPlane = controlPlane;
        this.currencyCore = currencyCore;
        this.entitlementCore = entitlementCore;
    }

    /** Called after a reward creates an AVAILABLE entitlement (runs on the writer thread). */
    public void addEntitlementListener(Consumer<PlayerId> listener) {
        if (listener != null) {
            entitlementListeners.add(listener);
        }
    }

    @Override
    public OperationResult executeReward(RewardOperationRequest request) {
        AdmissionService.AdmissionResult admission =
                admissionGate.admit(new AdmissionService.AdmissionRequest("reward", request.controlContext()));
        if (admission.errorCode() != FuguErrorCode.OK) {
            return OperationResult.error(admission.errorCode());
        }
        try {
            return engine.submitAndJoin(() -> executeRewardTx(request, admission.assignedContext()));
        } catch (SingleWriterSqliteEngine.QueueFullException ex) {
            return OperationResult.error(FuguErrorCode.QUEUE_FULL);
        } catch (ControlPlane.StaleEpochException ex) {
            return OperationResult.error(FuguErrorCode.STALE_CONTROL_EPOCH);
        } catch (CurrencyCore.BalanceOverflowException ex) {
            return OperationResult.error(FuguErrorCode.INVALID_ARGUMENT);
        } catch (RuntimeException ex) {
            if (ex instanceof SingleWriterSqliteEngine.QueueFullException
                    || ex.getCause() instanceof SingleWriterSqliteEngine.QueueFullException) {
                return OperationResult.error(FuguErrorCode.QUEUE_FULL);
            }
            if (ex instanceof ControlPlane.StaleEpochException
                    || ex.getCause() instanceof ControlPlane.StaleEpochException) {
                return OperationResult.error(FuguErrorCode.STALE_CONTROL_EPOCH);
            }
            if (ex instanceof CurrencyCore.BalanceOverflowException
                    || ex.getCause() instanceof CurrencyCore.BalanceOverflowException) {
                return OperationResult.error(FuguErrorCode.INVALID_ARGUMENT);
            }
            throw ex;
        }
    }

    private OperationResult executeRewardTx(
            RewardOperationRequest request, dev.fugu.contracts.control.ControlContext assigned)
            throws SQLException {
        controlPlane.fenceStaleOrThrow(assigned);
        if (request.sourceAmount().amountMinor() < 0) {
            return OperationResult.error(FuguErrorCode.INVALID_ARGUMENT);
        }

        String payloadHash = CanonicalJson.encodeAndHashHex(Map.of(
                "amount_minor", request.sourceAmount().amountMinor(),
                "currency_id", request.sourceAmount().currencyId().value(),
                "entitlement_payload", request.entitlementPayloadJson(),
                "entitlement_type", request.entitlementType(),
                "idempotency_key", request.idempotencyKey().value(),
                "player_id", request.playerId().value()));

        try (PreparedStatement existing =
                engine.connection()
                        .prepareStatement(
                                """
                                SELECT o.operation_id, o.status, o.payload_hash, e.entitlement_id
                                FROM operations o
                                LEFT JOIN entitlements e ON e.operation_id = o.operation_id
                                WHERE o.idempotency_key = ?
                                """)) {
            existing.setString(1, request.idempotencyKey().value());
            try (ResultSet rs = existing.executeQuery()) {
                if (rs.next()) {
                    if (!payloadHash.equals(rs.getString("payload_hash"))) {
                        return OperationResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT);
                    }
                    return OperationResult.ok(
                            new OperationId(rs.getString("operation_id")),
                            OperationStatus.parseExact(OperationStatus.NAMESPACE, 1, rs.getString("status")),
                            rs.getString("entitlement_id"),
                            true);
                }
            }
        }

        OperationId operationId = new OperationId(UUID.randomUUID().toString());
        currencyCore.insertCommittedOperation(
                operationId,
                request.idempotencyKey().value(),
                payloadHash,
                assigned,
                request.playerId().value());
        if (request.sourceAmount().isPositive()) {
            currencyCore.applySourceRewardLegs(operationId, request.playerId(), request.sourceAmount());
        }
        EntitlementId entitlementId =
                entitlementCore.createAvailable(
                        operationId,
                        request.playerId(),
                        request.entitlementType(),
                        request.entitlementPayloadJson());
        for (Consumer<PlayerId> listener : entitlementListeners) {
            try {
                listener.accept(request.playerId());
            } catch (RuntimeException ignored) {
                // A UI cache hook must never fail the reward transaction.
            }
        }
        return OperationResult.ok(operationId, OperationStatus.COMMITTED, entitlementId.value(), false);
    }

    @Override
    public OperationResult getStatus(OperationId operationId) {
        return engine.submitAndJoin(() -> {
            try (PreparedStatement ps =
                    engine.connection()
                            .prepareStatement(
                                    """
                                    SELECT o.status, e.entitlement_id
                                    FROM operations o
                                    LEFT JOIN entitlements e ON e.operation_id = o.operation_id
                                    WHERE o.operation_id = ?
                                    """)) {
                ps.setString(1, operationId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return OperationResult.error(FuguErrorCode.NOT_FOUND);
                    }
                    return OperationResult.ok(
                            operationId,
                            OperationStatus.parseExact(OperationStatus.NAMESPACE, 1, rs.getString(1)),
                            rs.getString(2),
                            false);
                }
            }
        });
    }
}
