package dev.fugu.auction;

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
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

final class AuctionEconomy {
    static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    static final String REASON = "auction";

    private final JavaPlugin plugin;
    private final CurrencyId currencyId;

    AuctionEconomy(JavaPlugin plugin, String currencyName) {
        this.plugin = plugin;
        this.currencyId = new CurrencyId(currencyName == null || currencyName.isBlank() ? "fugu_coin" : currencyName);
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

    CompletableFuture<CurrencyService.PostingResult> hold(
            UUID lotId, String step, UUID buyer, UUID seller, long minor, ControlContext ctx) {
        return currency()
                .orElseThrow()
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(AuctionLogic.idempotencyKey(lotId, step)),
                                new PlayerId(buyer.toString()),
                                new PlayerId(seller.toString()),
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                REASON,
                                Optional.empty()));
    }

    CompletableFuture<CurrencyService.PostingResult> capture(
            UUID lotId, String step, String holdOp, ControlContext ctx) {
        return currency()
                .orElseThrow()
                .captureHoldAsync(
                        new CurrencyService.CaptureRequest(
                                new IdempotencyKey(AuctionLogic.idempotencyKey(lotId, step)),
                                new OperationId(holdOp),
                                ctx));
    }

    CompletableFuture<CurrencyService.PostingResult> release(
            UUID lotId, String step, String holdOp, ControlContext ctx) {
        return currency()
                .orElseThrow()
                .releaseHoldAsync(
                        new CurrencyService.ReleaseRequest(
                                new IdempotencyKey(AuctionLogic.idempotencyKey(lotId, step)),
                                new OperationId(holdOp),
                                ctx));
    }

    CompletableFuture<CurrencyService.PostingResult> sink(
            UUID lotId, String step, UUID playerId, long minor, ControlContext ctx) {
        return currency()
                .orElseThrow()
                .postSinkChargeAsync(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(AuctionLogic.idempotencyKey(lotId, step)),
                                new PlayerId(playerId.toString()),
                                UNUSED_SINK,
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                REASON));
    }

    Optional<Long> balanceMinor(UUID playerId) {
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = activeContext();
        if (currency.isEmpty() || ctx.isEmpty() || playerId == null) {
            return Optional.empty();
        }
        try {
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
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("auction balance read failed");
            return Optional.empty();
        }
    }

    List<CurrencyService.OpenHold> listOpen(UUID playerId, ControlContext ctx) {
        Optional<CurrencyService> currency = currency();
        if (currency.isEmpty() || playerId == null || ctx == null) {
            return List.of();
        }
        try {
            return currency.get().listOpenHolds(new PlayerId(playerId.toString()), ctx);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("auction list holds failed player=" + playerId);
            return List.of();
        }
    }

    static boolean ok(CurrencyService.PostingResult result) {
        return result != null && result.errorCode() == FuguErrorCode.OK && result.operationId().isPresent();
    }

    static CompletableFuture<CurrencyService.PostingResult> failed() {
        return CompletableFuture.completedFuture(null);
    }
}
