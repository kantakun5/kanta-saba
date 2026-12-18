package dev.fugu.blocks.plugin;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.blocks.order.SinkSettlementService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * {@link SinkSettlementService.SinkGatewayPort} adapter over Core's
 * {@code CurrencyService.postSinkChargeAsync} (B-233b design 3.2): the only
 * class translating the settlement mirror types into Core contract types.
 * A missing CurrencyService completes with a non-class-2 error so the
 * settlement classifier treats the charge as unknown, never as proved.
 */
public final class CoreSinkGatewayPort implements SinkSettlementService.SinkGatewayPort {

    private final Supplier<CurrencyService> currencySupplier;

    public CoreSinkGatewayPort(Supplier<CurrencyService> currencySupplier) {
        this.currencySupplier = Objects.requireNonNull(currencySupplier, "currencySupplier");
    }

    @Override
    public CompletableFuture<SinkSettlementService.SinkResult> chargeAsync(
            SinkSettlementService.SinkChargeRequest request) {
        Objects.requireNonNull(request, "request");
        CurrencyService currency = currencySupplier.get();
        if (currency == null) {
            return CompletableFuture.completedFuture(
                    SinkSettlementService.SinkResult.error(FuguErrorCode.MAINTENANCE_REQUIRED));
        }
        var posting = new CurrencyService.PostingRequest(
                new IdempotencyKey(request.idempotencyKey()),
                new PlayerId(request.buyerUuid()),
                new AccountId("system:sink"),
                Money.ofMinor(new CurrencyId("fugu_coin"), request.amountMinor()),
                new ControlContext(new DeploymentId(request.deploymentId()), request.controlEpoch()),
                request.reasonCode());
        return currency.postSinkChargeAsync(posting).thenApply(result -> new SinkSettlementService.SinkResult(
                result.errorCode(),
                result.operationId().map(id -> id.value()),
                result.status(),
                result.replay()));
    }
}
