package dev.fugu.fishing;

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
import java.io.IOException;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Core ledger integration for FuguFishing matching FuguMarket's CurrencyService,
 * ControlContext, scale, and COMMIT_UNKNOWN fail-closed conventions.
 */
public final class FishingEconomy {
    public static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    public static final String DEFAULT_REASON = "fishing";

    public record PayResult(boolean ok, boolean nsf, String operationId, FuguErrorCode errorCode) {
        static PayResult good(String operationId) {
            return new PayResult(true, false, operationId == null ? "" : operationId, FuguErrorCode.OK);
        }

        static PayResult bad(FuguErrorCode code) {
            FuguErrorCode resolved = code == null ? FuguErrorCode.INTERNAL : code;
            return new PayResult(false, resolved == FuguErrorCode.VALIDATION_FAILED, "", resolved);
        }

        public boolean isRetryableUnknown() {
            return errorCode == FuguErrorCode.COMMIT_UNKNOWN
                    || errorCode == FuguErrorCode.QUEUE_FULL
                    || errorCode == FuguErrorCode.CORE_BACKPRESSURE
                    || errorCode == FuguErrorCode.MAINTENANCE_REQUIRED
                    || errorCode == FuguErrorCode.STALE_CONTROL_EPOCH;
        }
    }

    public enum SellStatus {
        SOLD,
        DAILY_LIMIT_EXCEEDED,
        LEDGER_UNAVAILABLE,
        CREDIT_FAILED,
        INVALID_AMOUNT
    }

    public record SellOutcome(
            SellStatus status,
            long coinsCredited,
            long minorCredited,
            long dailySoldMinorAfter,
            long dailyRemainingMinor,
            FuguErrorCode errorCode,
            String operationId) {
        public boolean isOk() {
            return status == SellStatus.SOLD;
        }
    }

    private final FishingConfig config;
    private final CurrencyId currencyId;
    private final Supplier<Optional<CurrencyService>> currencySupplier;
    private final Supplier<Optional<ControlPlaneService>> controlPlaneSupplier;

    public FishingEconomy(FishingConfig config) {
        this(
                config,
                () -> registeredService(CurrencyService.class),
                () -> registeredService(ControlPlaneService.class));
    }

    public FishingEconomy(
            FishingConfig config,
            Supplier<Optional<CurrencyService>> currencySupplier,
            Supplier<Optional<ControlPlaneService>> controlPlaneSupplier) {
        this.config = Objects.requireNonNull(config, "config");
        this.currencyId = new CurrencyId(config.currency());
        this.currencySupplier = Objects.requireNonNull(currencySupplier, "currencySupplier");
        this.controlPlaneSupplier =
                Objects.requireNonNull(controlPlaneSupplier, "controlPlaneSupplier");
    }

    public CurrencyId currencyId() {
        return currencyId;
    }

    public boolean isLedgerAvailable() {
        return currencySupplier.get().isPresent() && activeContext().isPresent();
    }

    public long balanceMinor(UUID playerUuid) {
        if (playerUuid == null) {
            return 0L;
        }
        Optional<CurrencyService> currency = currencySupplier.get();
        Optional<ControlContext> ctx = activeContext();
        if (currency.isEmpty() || ctx.isEmpty()) {
            return 0L;
        }
        try {
            CurrencyService.BalanceResult res =
                    currency.get()
                            .getBalance(
                                    new CurrencyService.BalanceRequest(
                                            new PlayerId(playerUuid.toString()),
                                            currencyId,
                                            ctx.get()));
            if (res != null && res.errorCode() == FuguErrorCode.OK && res.balance().isPresent()) {
                return res.balance().get().amountMinor();
            }
        } catch (RuntimeException ignored) {
        }
        return 0L;
    }

    public long balanceCoins(UUID playerUuid) {
        return config.minorToCoins(balanceMinor(playerUuid));
    }

    public CompletableFuture<PayResult> creditSource(
            UUID operationKey, String step, UUID playerUuid, long amountMinor, String reason) {
        if (amountMinor <= 0L) {
            return CompletableFuture.completedFuture(PayResult.good(""));
        }
        Optional<CurrencyService> currency = currencySupplier.get();
        Optional<ControlContext> ctx = activeContext();
        if (currency.isEmpty() || ctx.isEmpty() || playerUuid == null || operationKey == null) {
            return CompletableFuture.completedFuture(PayResult.bad(FuguErrorCode.MAINTENANCE_REQUIRED));
        }
        String safeReason = (reason == null || reason.isBlank()) ? DEFAULT_REASON : reason;
        try {
            return currency
                    .get()
                    .postSourceRewardAsync(
                            new CurrencyService.PostingRequest(
                                    key(operationKey, step),
                                    new PlayerId(playerUuid.toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, amountMinor),
                                    ctx.get(),
                                    safeReason))
                    .handle((res, err) -> err != null ? PayResult.bad(FuguErrorCode.COMMIT_UNKNOWN) : toPayResult(res));
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(PayResult.bad(FuguErrorCode.COMMIT_UNKNOWN));
        }
    }

    public CompletableFuture<PayResult> chargeSink(
            UUID operationKey, String step, UUID playerUuid, long amountMinor, String reason) {
        if (amountMinor <= 0L) {
            return CompletableFuture.completedFuture(PayResult.good(""));
        }
        Optional<CurrencyService> currency = currencySupplier.get();
        Optional<ControlContext> ctx = activeContext();
        if (currency.isEmpty() || ctx.isEmpty() || playerUuid == null || operationKey == null) {
            return CompletableFuture.completedFuture(PayResult.bad(FuguErrorCode.MAINTENANCE_REQUIRED));
        }
        String safeReason = (reason == null || reason.isBlank()) ? DEFAULT_REASON : reason;
        try {
            return currency
                    .get()
                    .postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    key(operationKey, step),
                                    new PlayerId(playerUuid.toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, amountMinor),
                                    ctx.get(),
                                    safeReason))
                    .handle((res, err) -> err != null ? PayResult.bad(FuguErrorCode.COMMIT_UNKNOWN) : toPayResult(res));
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(PayResult.bad(FuguErrorCode.COMMIT_UNKNOWN));
        }
    }

    /**
     * Reserves daily sell quota in SQLite, credits the player via CurrencyService, and rolls back
     * the SQLite reservation on definite credit failure.
     */
    public SellOutcome sellFishAtomic(
            FishingDatabase db,
            UUID operationKey,
            UUID playerUuid,
            long sellCoins,
            Instant now)
            throws IOException {
        return sellFishAtomicAsync(db, operationKey, playerUuid, sellCoins, now).join();
    }

    /**
     * Async counterpart of {@link #sellFishAtomic}: reserves daily sell quota in SQLite and posts
     * a single CurrencyService credit, rolling back only on definite credit failure.
     */
    public CompletableFuture<SellOutcome> sellFishAtomicAsync(
            FishingDatabase db,
            UUID operationKey,
            UUID playerUuid,
            long sellCoins,
            Instant now)
            throws IOException {
        Objects.requireNonNull(db, "db");
        Objects.requireNonNull(operationKey, "operationKey");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(now, "now");

        String dayKey = FishingDatabase.dayKey(now);
        long limitMinor = config.dailySellLimitMinor();
        if (sellCoins <= 0L) {
            long sold = db.getDailySoldMinor(playerUuid, dayKey);
            return CompletableFuture.completedFuture(new SellOutcome(
                    SellStatus.INVALID_AMOUNT,
                    0L,
                    0L,
                    sold,
                    Math.max(0L, limitMinor - sold),
                    FuguErrorCode.INVALID_ARGUMENT,
                    ""));
        }

        if (!isLedgerAvailable()) {
            long sold = db.getDailySoldMinor(playerUuid, dayKey);
            return CompletableFuture.completedFuture(new SellOutcome(
                    SellStatus.LEDGER_UNAVAILABLE,
                    0L,
                    0L,
                    sold,
                    Math.max(0L, limitMinor - sold),
                    FuguErrorCode.MAINTENANCE_REQUIRED,
                    ""));
        }

        final long amountMinor;
        try {
            amountMinor = config.coinsToMinor(sellCoins);
        } catch (ArithmeticException ex) {
            long sold = db.getDailySoldMinor(playerUuid, dayKey);
            return CompletableFuture.completedFuture(new SellOutcome(
                    SellStatus.INVALID_AMOUNT,
                    0L,
                    0L,
                    sold,
                    Math.max(0L, limitMinor - sold),
                    FuguErrorCode.INVALID_ARGUMENT,
                    ""));
        }

        FishingDatabase.SellReservationResult reservation =
                db.reserveDailySell(playerUuid, dayKey, amountMinor, limitMinor);
        if (!reservation.allowed()) {
            return CompletableFuture.completedFuture(new SellOutcome(
                    SellStatus.DAILY_LIMIT_EXCEEDED,
                    0L,
                    0L,
                    reservation.soldAfterMinor(),
                    reservation.remainingMinor(),
                    FuguErrorCode.VALIDATION_FAILED,
                    ""));
        }

        return creditSource(operationKey, "sell", playerUuid, amountMinor, "fishing-sell")
                .thenApply(pay -> {
                    if (pay.ok()) {
                        return new SellOutcome(
                                SellStatus.SOLD,
                                sellCoins,
                                amountMinor,
                                reservation.soldAfterMinor(),
                                reservation.remainingMinor(),
                                FuguErrorCode.OK,
                                pay.operationId());
                    }
                    // Definite failure: safely roll back daily sell reservation. For COMMIT_UNKNOWN, keep cap
                    // reserved fail-closed until ledger reconciliation.
                    if (pay.errorCode() != FuguErrorCode.COMMIT_UNKNOWN) {
                        long afterRollback = reservation.soldAfterMinor();
                        try {
                            db.rollbackDailySell(playerUuid, dayKey, amountMinor);
                            afterRollback = db.getDailySoldMinor(playerUuid, dayKey);
                        } catch (IOException ignored) {
                        }
                        return new SellOutcome(
                                SellStatus.CREDIT_FAILED,
                                0L,
                                0L,
                                afterRollback,
                                Math.max(0L, limitMinor - afterRollback),
                                pay.errorCode(),
                                "");
                    }
                    return new SellOutcome(
                            SellStatus.CREDIT_FAILED,
                            0L,
                            0L,
                            reservation.soldAfterMinor(),
                            reservation.remainingMinor(),
                            pay.errorCode(),
                            "");
                });
    }

    private Optional<ControlContext> activeContext() {
        Optional<ControlPlaneService> cp = controlPlaneSupplier.get();
        if (cp.isEmpty()) {
            return Optional.empty();
        }
        ControlPlaneService.StatusResult status = cp.get().status();
        if (status == null
                || status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return Optional.empty();
        }
        return status.adoptedContext();
    }

    private static PayResult toPayResult(CurrencyService.PostingResult result) {
        if (result == null) {
            return PayResult.bad(FuguErrorCode.COMMIT_UNKNOWN);
        }
        if (result.errorCode() == FuguErrorCode.OK) {
            return PayResult.good(result.operationId().map(OperationId::value).orElse(""));
        }
        return PayResult.bad(result.errorCode());
    }

    static IdempotencyKey key(UUID operationKey, String step) {
        String cleanStep = (step == null || step.isBlank()) ? "op" : step.trim();
        return new IdempotencyKey("fish-" + operationKey + "-" + cleanStep);
    }

    private static <T> Optional<T> registeredService(Class<T> type) {
        if (Bukkit.getServer() == null) {
            return Optional.empty();
        }
        RegisteredServiceProvider<T> rsp = Bukkit.getServicesManager().getRegistration(type);
        return rsp == null ? Optional.empty() : Optional.of(rsp.getProvider());
    }
}
