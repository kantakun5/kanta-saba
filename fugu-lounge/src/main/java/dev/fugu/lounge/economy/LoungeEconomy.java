package dev.fugu.lounge.economy;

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
import dev.fugu.lounge.core.LoungeConfig;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Core ledger bridge for FuguLounge.
 * Uses stable idempotency keys ({@code lng-<opId>-<step>}) so retries replay safely.
 */
public final class LoungeEconomy {
    static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    static final String REASON = "lounge";

    private final CurrencyId currencyId;

    public LoungeEconomy(LoungeConfig config) {
        Objects.requireNonNull(config, "config");
        this.currencyId = new CurrencyId(config.currency());
    }

    public LoungeEconomy(String currencyId) {
        this.currencyId = new CurrencyId(currencyId == null || currencyId.isBlank() ? LoungeConfig.DEFAULT_CURRENCY : currencyId);
    }

    public enum HoldLookup {
        HELD,
        COMMITTED,
        RELEASED,
        NOT_FOUND,
        UNKNOWN
    }

    public record Pay(boolean ok, boolean nsf, String operationId, FuguErrorCode errorCode) {
        public static Pay good() {
            return new Pay(true, false, "", FuguErrorCode.OK);
        }

        public static Pay good(String operationId) {
            return new Pay(true, false, operationId == null ? "" : operationId, FuguErrorCode.OK);
        }

        public static Pay bad(boolean nsf) {
            return new Pay(false, nsf, "", nsf ? FuguErrorCode.VALIDATION_FAILED : FuguErrorCode.INTERNAL);
        }

        public static Pay bad(FuguErrorCode errorCode) {
            FuguErrorCode code = errorCode == null ? FuguErrorCode.INTERNAL : errorCode;
            return new Pay(false, code == FuguErrorCode.VALIDATION_FAILED, "", code);
        }

        public boolean isRetryableUnknown() {
            return errorCode == FuguErrorCode.COMMIT_UNKNOWN
                    || errorCode == FuguErrorCode.QUEUE_FULL
                    || errorCode == FuguErrorCode.CORE_BACKPRESSURE
                    || errorCode == FuguErrorCode.MAINTENANCE_REQUIRED
                    || errorCode == FuguErrorCode.STALE_CONTROL_EPOCH;
        }
    }

    /** Testable ledger interface decoupling Bukkit ServicesManager from escrow orchestration. */
    public interface Ledger {
        CompletableFuture<Long> getBalanceMinor(UUID playerId);

        CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor);

        CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor);

        CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor);

        CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId);

        CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId);

        default CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
            return CompletableFuture.completedFuture(HoldLookup.UNKNOWN);
        }
    }

    public Ledger asLedger() {
        return new Ledger() {
            @Override
            public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
                return CompletableFuture.completedFuture(LoungeEconomy.this.getBalanceMinor(playerId));
            }

            @Override
            public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
                return LoungeEconomy.this.sinkCharge(opId, step, player, minor);
            }

            @Override
            public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
                return LoungeEconomy.this.sourceRefund(opId, step, player, minor);
            }

            @Override
            public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
                return LoungeEconomy.this.holdFunds(opId, step, from, to, minor);
            }

            @Override
            public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
                return LoungeEconomy.this.captureHold(opId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
                return LoungeEconomy.this.releaseHold(opId, step, holdOperationId);
            }

            @Override
            public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
                return LoungeEconomy.this.holdStatus(holdOperationId);
            }
        };
    }

    public long getBalanceMinor(UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty()) {
            return 0L;
        }
        try {
            CurrencyService.BalanceResult res = currency.get()
                    .getBalance(new CurrencyService.BalanceRequest(
                            new PlayerId(playerId.toString()), currencyId, ctx.get()));
            if (res != null && res.errorCode() == FuguErrorCode.OK && res.balance().isPresent()) {
                return res.balance().get().amountMinor();
            }
        } catch (RuntimeException ignored) {
        }
        return 0L;
    }

    /** 100% currency sink charge for furniture purchase. */
    public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
        if (minor <= 0L) {
            return CompletableFuture.completedFuture(Pay.good());
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty() || opId == null || player == null) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        return currency.get()
                .postSinkChargeAsync(new CurrencyService.PostingRequest(
                        key(opId, step),
                        new PlayerId(player.toString()),
                        UNUSED_SINK,
                        Money.ofMinor(currencyId, minor),
                        ctx.get(),
                        REASON))
                .handle((result, err) -> err != null ? Pay.bad(FuguErrorCode.COMMIT_UNKNOWN) : pay(result));
    }

    /** Refunds a confirmed furniture purchase debit if item delivery fails (never used for wagers). */
    public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
        if (minor <= 0L) {
            return CompletableFuture.completedFuture(Pay.good());
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty() || opId == null || player == null) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        return currency.get()
                .postSourceRewardAsync(new CurrencyService.PostingRequest(
                        key(opId, step),
                        new PlayerId(player.toString()),
                        UNUSED_SINK,
                        Money.ofMinor(currencyId, minor),
                        ctx.get(),
                        REASON))
                .handle((result, err) -> err != null ? Pay.bad(FuguErrorCode.COMMIT_UNKNOWN) : pay(result));
    }

    public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
        if (minor <= 0L) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty() || opId == null || from == null || to == null) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        return currency.get()
                .holdFundsAsync(new CurrencyService.HoldRequest(
                        key(opId, step),
                        new PlayerId(from.toString()),
                        new PlayerId(to.toString()),
                        Money.ofMinor(currencyId, minor),
                        ctx.get(),
                        REASON,
                        Optional.empty()))
                .handle(LoungeEconomy::payHold);
    }

    public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
        if (holdOperationId == null || holdOperationId.isBlank() || opId == null) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty()) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        return currency.get()
                .captureHoldAsync(new CurrencyService.CaptureRequest(
                        key(opId, step), new OperationId(holdOperationId), ctx.get()))
                .handle((result, err) -> err != null ? Pay.bad(FuguErrorCode.COMMIT_UNKNOWN) : pay(result));
    }

    public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
        if (holdOperationId == null || holdOperationId.isBlank() || opId == null) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty()) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        return currency.get()
                .releaseHoldAsync(new CurrencyService.ReleaseRequest(
                        key(opId, step), new OperationId(holdOperationId), ctx.get()))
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
        return CompletableFuture.supplyAsync(() -> {
            try {
                OperationService.OperationResult res = ops.getStatus(new OperationId(holdOperationId));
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
                return switch (st) {
                    case HELD -> HoldLookup.HELD;
                    case COMMITTED -> HoldLookup.COMMITTED;
                    case RELEASED -> HoldLookup.RELEASED;
                    default -> HoldLookup.UNKNOWN;
                };
            } catch (RuntimeException ex) {
                return HoldLookup.UNKNOWN;
            }
        });
    }

    static IdempotencyKey key(UUID opId, String step) {
        String safeStep = (step == null || step.isBlank()) ? "op" : step.trim();
        return new IdempotencyKey("lng-" + opId + "-" + safeStep);
    }

    private static Pay payHold(CurrencyService.PostingResult result, Throwable err) {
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
}
