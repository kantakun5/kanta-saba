package dev.fugu.api.operation;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.OperationStatus;
import java.util.Optional;

public interface OperationService {
    OperationResult executeReward(RewardOperationRequest request);

    OperationResult getStatus(OperationId operationId);

    record RewardOperationRequest(
            IdempotencyKey idempotencyKey,
            PlayerId playerId,
            Money sourceAmount,
            String entitlementType,
            String entitlementPayloadJson,
            ControlContext controlContext) {}

    record OperationResult(
            FuguErrorCode errorCode,
            Optional<OperationId> operationId,
            Optional<OperationStatus> status,
            Optional<String> entitlementId,
            boolean replay) {
        public static OperationResult ok(
                OperationId operationId, OperationStatus status, String entitlementId, boolean replay) {
            return new OperationResult(
                    FuguErrorCode.OK,
                    Optional.of(operationId),
                    Optional.of(status),
                    Optional.ofNullable(entitlementId),
                    replay);
        }

        public static OperationResult error(FuguErrorCode code) {
            return new OperationResult(code, Optional.empty(), Optional.empty(), Optional.empty(), false);
        }
    }
}
