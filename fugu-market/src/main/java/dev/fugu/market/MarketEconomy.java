package dev.fugu.market;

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

/** Core ledger calls. Keys are stable per order step so a resume is a replay. */
public final class MarketEconomy {
    static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    static final String REASON = "market";

    private final MarketSettings settings;
    private final CurrencyId currencyId;
    private final UUID treasuryId;
    private final int treasurySharePercent;

    public MarketEconomy(MarketSettings settings) {
        this.settings = settings;
        this.currencyId = new CurrencyId(settings.currency());
        this.treasuryId = settings.treasuryId();
        this.treasurySharePercent = settings.rules().treasurySharePercent();
    }

    public record Pay(boolean ok, boolean nsf) {
        static Pay good() {
            return new Pay(true, false);
        }

        static Pay bad(boolean nsf) {
            return new Pay(false, nsf);
        }
    }

    public CompletableFuture<Pay> transfer(UUID orderId, String step, UUID from, UUID to, long minor) {
        if (minor <= 0) {
            return CompletableFuture.completedFuture(Pay.good());
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty() || from == null || to == null) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        return currency
                .get()
                .transferAsync(
                        new CurrencyService.TransferRequest(
                                key(orderId, step),
                                new PlayerId(from.toString()),
                                new PlayerId(to.toString()),
                                Money.ofMinor(currencyId, minor),
                                ctx.get(),
                                REASON))
                .handle((result, err) -> err != null ? Pay.bad(false) : pay(result));
    }

    public CompletableFuture<Pay> source(UUID orderId, String step, UUID player, long minor) {
        if (minor <= 0) {
            return CompletableFuture.completedFuture(Pay.good());
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty() || player == null) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        return currency
                .get()
                .postSourceRewardAsync(
                        new CurrencyService.PostingRequest(
                                key(orderId, step),
                                new PlayerId(player.toString()),
                                UNUSED_SINK,
                                Money.ofMinor(currencyId, minor),
                                ctx.get(),
                                REASON))
                .handle((result, err) -> err != null ? Pay.bad(false) : pay(result));
    }

    public CompletableFuture<FeeSplit.RouteResult> fee(UUID orderId, String prefix, UUID payer, long minor) {
        if (minor <= 0) {
            return CompletableFuture.completedFuture(FeeSplit.RouteResult.done(0L, 0L, false, false));
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty() || payer == null) {
            return CompletableFuture.completedFuture(FeeSplit.RouteResult.failed());
        }
        return FeeSplit.route(
                minor,
                treasurySharePercent,
                amount -> payTreasury(currency.get(), ctx.get(), orderId, prefix, payer, amount),
                (step, amount) ->
                        sink(currency.get(), ctx.get(), orderId, prefix + "-" + step, payer, amount)
                                .handle((result, err) -> err == null && result.ok()),
                FeeSplit.FallbackMark.memory());
    }

    private CompletableFuture<FeeSplit.TreasuryAttempt> payTreasury(
            CurrencyService currency,
            ControlContext ctx,
            UUID orderId,
            String prefix,
            UUID payer,
            long minor) {
        if (minor <= 0 || payer.equals(treasuryId)) {
            return CompletableFuture.completedFuture(FeeSplit.TreasuryAttempt.FAILED_SAFE);
        }
        return currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                key(orderId, prefix + "-hold"),
                                new PlayerId(payer.toString()),
                                new PlayerId(treasuryId.toString()),
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                REASON,
                                Optional.empty()))
                .handle((hold, err) -> err == null && pay(hold).ok() ? hold.operationId().orElse(null) : null)
                .thenCompose(
                        op -> {
                            if (op == null) {
                                return CompletableFuture.completedFuture(FeeSplit.TreasuryAttempt.FAILED_SAFE);
                            }
                            return currency
                                    .captureHoldAsync(
                                            new CurrencyService.CaptureRequest(
                                                    key(orderId, prefix + "-cap"), op, ctx))
                                    .handle((cap, err) -> err == null && pay(cap).ok())
                                    .thenCompose(
                                            captured -> {
                                                if (Boolean.TRUE.equals(captured)) {
                                                    return CompletableFuture.completedFuture(
                                                            FeeSplit.TreasuryAttempt.PAID);
                                                }
                                                return currency
                                                        .releaseHoldAsync(
                                                                new CurrencyService.ReleaseRequest(
                                                                        key(orderId, prefix + "-rel"), op, ctx))
                                                        .handle(
                                                                (rel, err) ->
                                                                        err == null && pay(rel).ok()
                                                                                ? FeeSplit.TreasuryAttempt.FAILED_SAFE
                                                                                : FeeSplit.TreasuryAttempt.FAILED_HELD);
                                            });
                        });
    }

    private CompletableFuture<Pay> sink(
            CurrencyService currency, ControlContext ctx, UUID orderId, String step, UUID player, long minor) {
        return currency
                .postSinkChargeAsync(
                        new CurrencyService.PostingRequest(
                                key(orderId, step),
                                new PlayerId(player.toString()),
                                UNUSED_SINK,
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                REASON))
                .handle((result, err) -> err != null ? Pay.bad(false) : pay(result));
    }

    private static Pay pay(CurrencyService.PostingResult result) {
        if (result == null) {
            return Pay.bad(false);
        }
        if (result.errorCode() == FuguErrorCode.OK) {
            return Pay.good();
        }
        return Pay.bad(result.errorCode() == FuguErrorCode.VALIDATION_FAILED);
    }

    private static IdempotencyKey key(UUID orderId, String step) {
        return new IdempotencyKey("mkt-" + orderId + "-" + step);
    }

    private Optional<CurrencyService> currency() {
        RegisteredServiceProvider<CurrencyService> rsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        return rsp == null ? Optional.empty() : Optional.of(rsp.getProvider());
    }

    private Optional<ControlContext> context() {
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

    UUID escrowId() {
        return settings.escrowId();
    }
}
