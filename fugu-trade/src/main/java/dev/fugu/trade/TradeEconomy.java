package dev.fugu.trade;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

final class TradeEconomy {
    static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    static final String REASON = "direct_trade";

    private final JavaPlugin plugin;
    private final CurrencyId currencyId;
    private final int scale;

    TradeEconomy(JavaPlugin plugin) {
        this.plugin = plugin;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.scale = plugin.getConfig().getInt("currency-scale", 2);
    }

    CurrencyId currencyId() {
        return currencyId;
    }

    int scale() {
        return scale;
    }

    Optional<CurrencyService> currency() {
        RegisteredServiceProvider<CurrencyService> rsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        return rsp == null ? Optional.empty() : Optional.of(rsp.getProvider());
    }

    Optional<ControlContext> activeContext() {
        RegisteredServiceProvider<ControlPlaneService> rsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (rsp == null) {
            return Optional.empty();
        }
        ControlPlaneService.StatusResult status = rsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return Optional.empty();
        }
        return status.adoptedContext();
    }

    Optional<Long> balanceMinor(UUID playerId) {
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = activeContext();
        if (currency.isEmpty() || ctx.isEmpty()) {
            return Optional.empty();
        }
        CurrencyService.BalanceResult result =
                currency
                        .get()
                        .getBalance(
                                new CurrencyService.BalanceRequest(
                                        new PlayerId(playerId.toString()), currencyId, ctx.get()));
        if (result.errorCode() != FuguErrorCode.OK || result.balance().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(result.balance().get().amountMinor());
    }

    CompletableFuture<CurrencyService.PostingResult> hold(
            UUID sessionId, String step, UUID buyer, UUID seller, long minor, ControlContext ctx) {
        return currency()
                .orElseThrow()
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(TradeLogic.idempotencyKey(sessionId, step)),
                                new PlayerId(buyer.toString()),
                                new PlayerId(seller.toString()),
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                REASON,
                                Optional.empty()));
    }

    CompletableFuture<CurrencyService.PostingResult> capture(
            UUID sessionId, String step, OperationId holdOp, ControlContext ctx) {
        return currency()
                .orElseThrow()
                .captureHoldAsync(
                        new CurrencyService.CaptureRequest(
                                new IdempotencyKey(TradeLogic.idempotencyKey(sessionId, step)), holdOp, ctx));
    }

    CompletableFuture<CurrencyService.PostingResult> release(
            UUID sessionId, String step, OperationId holdOp, ControlContext ctx) {
        return currency()
                .orElseThrow()
                .releaseHoldAsync(
                        new CurrencyService.ReleaseRequest(
                                new IdempotencyKey(TradeLogic.idempotencyKey(sessionId, step)), holdOp, ctx));
    }

    CompletableFuture<CurrencyService.PostingResult> sink(
            UUID sessionId, String step, UUID playerId, long minor, ControlContext ctx) {
        return currency()
                .orElseThrow()
                .postSinkChargeAsync(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(TradeLogic.idempotencyKey(sessionId, step)),
                                new PlayerId(playerId.toString()),
                                UNUSED_SINK,
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                REASON));
    }

    void releaseQuiet(UUID sessionId, String step, String operationId, ControlContext ctx) {
        if (operationId == null || operationId.isBlank() || ctx == null) {
            return;
        }
        release(sessionId, step, new OperationId(operationId), ctx)
                .whenComplete(
                        (res, err) -> {
                            if (err != null || res == null || res.errorCode() != FuguErrorCode.OK) {
                                plugin.getLogger()
                                        .warning(
                                                "trade release failed step="
                                                        + step
                                                        + " op="
                                                        + operationId
                                                        + " err="
                                                        + (err != null ? err : res));
                            }
                        });
    }

    void releaseOpenTradeHolds(UUID playerId, UUID sessionId, ControlContext ctx) {
        Optional<CurrencyService> currency = currency();
        if (currency.isEmpty() || ctx == null) {
            return;
        }
        int i = 0;
        for (CurrencyService.OpenHold hold :
                currency.get().listOpenHolds(new PlayerId(playerId.toString()), ctx)) {
            if (!REASON.equals(hold.reason())) {
                continue;
            }
            i++;
            releaseQuiet(sessionId, "boot-rel-" + playerId + "-" + i, hold.operationId().value(), ctx);
        }
    }

    static boolean ok(CurrencyService.PostingResult result) {
        return result != null
                && result.errorCode() == FuguErrorCode.OK
                && result.operationId().isPresent();
    }
}
