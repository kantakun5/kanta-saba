package dev.fugu.market;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.OperationStatus;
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

    enum HoldLookup {
        HELD,
        COMMITTED,
        RELEASED,
        NOT_FOUND,
        UNKNOWN
    }

    public record Pay(boolean ok, boolean nsf, String operationId, FuguErrorCode errorCode) {
        public Pay(boolean ok, boolean nsf) {
            this(ok, nsf, "", ok ? FuguErrorCode.OK : (nsf ? FuguErrorCode.VALIDATION_FAILED : FuguErrorCode.INTERNAL));
        }

        public Pay(boolean ok, boolean nsf, String operationId) {
            this(ok, nsf, operationId, ok ? FuguErrorCode.OK : (nsf ? FuguErrorCode.VALIDATION_FAILED : FuguErrorCode.INTERNAL));
        }

        static Pay good() {
            return new Pay(true, false, "", FuguErrorCode.OK);
        }

        static Pay good(String operationId) {
            return new Pay(true, false, operationId == null ? "" : operationId, FuguErrorCode.OK);
        }

        static Pay bad(boolean nsf) {
            return new Pay(false, nsf, "", nsf ? FuguErrorCode.VALIDATION_FAILED : FuguErrorCode.INTERNAL);
        }

        static Pay bad(FuguErrorCode errorCode) {
            FuguErrorCode code = errorCode == null ? FuguErrorCode.INTERNAL : errorCode;
            return new Pay(false, code == FuguErrorCode.VALIDATION_FAILED, "", code);
        }

        boolean isRetryableUnknown() {
            return errorCode == FuguErrorCode.COMMIT_UNKNOWN
                    || errorCode == FuguErrorCode.QUEUE_FULL
                    || errorCode == FuguErrorCode.CORE_BACKPRESSURE
                    || errorCode == FuguErrorCode.MAINTENANCE_REQUIRED
                    || errorCode == FuguErrorCode.STALE_CONTROL_EPOCH;
        }
    }

    /** Ledger abstraction so {@link MarketBroker} can be unit-tested without Bukkit. */
    interface Ledger {
        UUID escrowId();

        CompletableFuture<Pay> hold(UUID orderId, String step, UUID buyer, UUID seller, long minor);

        CompletableFuture<Pay> capture(UUID orderId, String step, String holdOperationId);

        CompletableFuture<Pay> release(UUID orderId, String step, String holdOperationId);

        CompletableFuture<Pay> transfer(UUID orderId, String step, UUID from, UUID to, long minor);

        CompletableFuture<Pay> source(UUID orderId, String step, UUID player, long minor);

        CompletableFuture<FeeSplit.RouteResult> fee(UUID orderId, String prefix, UUID payer, long minor);

        default CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
            return CompletableFuture.completedFuture(HoldLookup.UNKNOWN);
        }
    }

    Ledger asLedger() {
        return new Ledger() {
            @Override
            public UUID escrowId() {
                return MarketEconomy.this.escrowId();
            }

            @Override
            public CompletableFuture<Pay> hold(UUID orderId, String step, UUID buyer, UUID seller, long minor) {
                return MarketEconomy.this.hold(orderId, step, buyer, seller, minor);
            }

            @Override
            public CompletableFuture<Pay> capture(UUID orderId, String step, String holdOperationId) {
                return MarketEconomy.this.capture(orderId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<Pay> release(UUID orderId, String step, String holdOperationId) {
                return MarketEconomy.this.release(orderId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<Pay> transfer(UUID orderId, String step, UUID from, UUID to, long minor) {
                return MarketEconomy.this.transfer(orderId, step, from, to, minor);
            }

            @Override
            public CompletableFuture<Pay> source(UUID orderId, String step, UUID player, long minor) {
                return MarketEconomy.this.source(orderId, step, player, minor);
            }

            @Override
            public CompletableFuture<FeeSplit.RouteResult> fee(UUID orderId, String prefix, UUID payer, long minor) {
                return MarketEconomy.this.fee(orderId, prefix, payer, minor);
            }

            @Override
            public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
                return MarketEconomy.this.holdStatus(holdOperationId);
            }
        };
    }

    public CompletableFuture<Pay> hold(UUID orderId, String step, UUID buyer, UUID seller, long minor) {
        if (minor <= 0) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty() || buyer == null || seller == null) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        return currency
                .get()
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                key(orderId, step),
                                new PlayerId(buyer.toString()),
                                new PlayerId(seller.toString()),
                                Money.ofMinor(currencyId, minor),
                                ctx.get(),
                                REASON,
                                Optional.empty()))
                .handle(MarketEconomy::payHold);
    }

    public CompletableFuture<Pay> capture(UUID orderId, String step, String holdOperationId) {
        if (holdOperationId == null || holdOperationId.isBlank()) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty()) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        return currency
                .get()
                .captureHoldAsync(
                        new CurrencyService.CaptureRequest(
                                key(orderId, step), new OperationId(holdOperationId), ctx.get()))
                .handle((result, err) -> err != null ? Pay.bad(FuguErrorCode.COMMIT_UNKNOWN) : pay(result));
    }

    public CompletableFuture<Pay> release(UUID orderId, String step, String holdOperationId) {
        if (holdOperationId == null || holdOperationId.isBlank()) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty()) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        return currency
                .get()
                .releaseHoldAsync(
                        new CurrencyService.ReleaseRequest(
                                key(orderId, step), new OperationId(holdOperationId), ctx.get()))
                .handle((result, err) -> err != null ? Pay.bad(FuguErrorCode.COMMIT_UNKNOWN) : pay(result));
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
                .handle((result, err) -> err != null ? Pay.bad(FuguErrorCode.COMMIT_UNKNOWN) : pay(result));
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
                .handle((result, err) -> err != null ? Pay.bad(FuguErrorCode.COMMIT_UNKNOWN) : pay(result));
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

    /** Posts a 100% currency sink charge (used for non-trade utility purchases such as wall boards). */
    public CompletableFuture<Pay> sinkCharge(UUID operationKey, String step, UUID player, long minor) {
        if (minor <= 0) {
            return CompletableFuture.completedFuture(Pay.good());
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty() || player == null || operationKey == null) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        return sink(currency.get(), ctx.get(), operationKey, step, player, minor);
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
                .handle((result, err) -> err != null ? Pay.bad(FuguErrorCode.COMMIT_UNKNOWN) : pay(result));
    }

    public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
        if (holdOperationId == null || holdOperationId.isBlank()) {
            return CompletableFuture.completedFuture(HoldLookup.NOT_FOUND);
        }
        RegisteredServiceProvider<OperationService> rsp =
                Bukkit.getServicesManager().getRegistration(OperationService.class);
        if (rsp == null) {
            return CompletableFuture.completedFuture(HoldLookup.UNKNOWN);
        }
        OperationService ops = rsp.getProvider();
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        OperationService.OperationResult res =
                                ops.getStatus(new OperationId(holdOperationId));
                        if (res == null) {
                            return HoldLookup.UNKNOWN;
                        }
                        if (res.errorCode() == FuguErrorCode.NOT_FOUND) {
                            return HoldLookup.NOT_FOUND;
                        }
                        if (res.errorCode() != FuguErrorCode.OK || res.status().isEmpty()) {
                            return HoldLookup.UNKNOWN;
                        }
                        OperationStatus st = res.status().get();
                        if (st == OperationStatus.HELD) {
                            return HoldLookup.HELD;
                        }
                        if (st == OperationStatus.COMMITTED) {
                            return HoldLookup.COMMITTED;
                        }
                        if (st == OperationStatus.RELEASED) {
                            return HoldLookup.RELEASED;
                        }
                        return HoldLookup.UNKNOWN;
                    } catch (RuntimeException ex) {
                        return HoldLookup.UNKNOWN;
                    }
                });
    }

    static Pay payHold(CurrencyService.PostingResult result, Throwable err) {
        if (err != null || result == null) {
            return Pay.bad(FuguErrorCode.COMMIT_UNKNOWN);
        }
        if (result.errorCode() == FuguErrorCode.OK && result.operationId().isPresent()) {
            return Pay.good(result.operationId().get().value());
        }
        if (result.errorCode() == FuguErrorCode.OK) {
            return Pay.bad(FuguErrorCode.COMMIT_UNKNOWN);
        }
        return Pay.bad(result.errorCode());
    }

    private static Pay pay(CurrencyService.PostingResult result) {
        if (result == null) {
            return Pay.bad(FuguErrorCode.COMMIT_UNKNOWN);
        }
        if (result.errorCode() == FuguErrorCode.OK) {
            return Pay.good(result.operationId().map(OperationId::value).orElse(""));
        }
        return Pay.bad(result.errorCode());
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

    public long balanceMinor(UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty()) {
            return 0L;
        }
        try {
            CurrencyService.BalanceResult res =
                    currency.get()
                            .getBalance(
                                    new CurrencyService.BalanceRequest(
                                            new PlayerId(playerId.toString()),
                                            currencyId,
                                            ctx.get()));
            if (res != null && res.errorCode() == FuguErrorCode.OK && res.balance().isPresent()) {
                return res.balance().get().amountMinor();
            }
        } catch (RuntimeException ignored) {
        }
        return 0L;
    }

    UUID escrowId() {
        return settings.escrowId();
    }
}
