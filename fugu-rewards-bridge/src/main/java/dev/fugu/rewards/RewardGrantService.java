package dev.fugu.rewards;

import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import java.util.Objects;

/**
 * Grants composite currency SOURCE + item entitlement through Core {@link OperationService} (mockable).
 */
public final class RewardGrantService {
    private final OperationService operationService;

    public RewardGrantService(OperationService operationService) {
        this.operationService = Objects.requireNonNull(operationService, "operationService");
    }

    public OperationService.OperationResult grant(
            IdempotencyKey idempotencyKey,
            PlayerId playerId,
            RewardDefinition definition,
            ControlContext controlContext) {
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(definition, "definition");
        Objects.requireNonNull(controlContext, "controlContext");

        Money sourceAmount = Money.ofMinor(new CurrencyId(definition.currencyId()), definition.currencyAmountMinor());
        OperationService.RewardOperationRequest request = new OperationService.RewardOperationRequest(
                idempotencyKey,
                playerId,
                sourceAmount,
                definition.itemEntitlementType(),
                definition.itemEntitlementPayloadJson(),
                controlContext);
        return operationService.executeReward(request);
    }
}
