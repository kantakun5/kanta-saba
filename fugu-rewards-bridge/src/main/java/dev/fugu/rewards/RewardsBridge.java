package dev.fugu.rewards;

import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Typed composite grant adapter: one idempotency key → Core executeReward.
 */
public final class RewardsBridge {
    private final OperationService operationService;

    public RewardsBridge(OperationService operationService) {
        this.operationService = Objects.requireNonNull(operationService, "operationService");
    }

    public OperationService.OperationResult grantComposite(CompositeGrantRequest request) {
        Objects.requireNonNull(request, "request");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("grant_type", request.grantType());
        payload.put("components", request.components());
        String payloadJson = dev.fugu.contracts.codec.CanonicalJson.encode(payload);
        return operationService.executeReward(
                new OperationService.RewardOperationRequest(
                        request.idempotencyKey(),
                        request.playerId(),
                        request.currencyAmount(),
                        request.grantType(),
                        payloadJson,
                        request.controlContext()));
    }

    public record CompositeGrantRequest(
            IdempotencyKey idempotencyKey,
            PlayerId playerId,
            Money currencyAmount,
            String grantType,
            Map<String, Object> components,
            ControlContext controlContext) {
        public CompositeGrantRequest {
            Objects.requireNonNull(idempotencyKey, "idempotencyKey");
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(currencyAmount, "currencyAmount");
            Objects.requireNonNull(grantType, "grantType");
            Objects.requireNonNull(components, "components");
            Objects.requireNonNull(controlContext, "controlContext");
            components = Map.copyOf(components);
        }
    }
}
