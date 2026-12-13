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
import java.util.ArrayList;
import java.util.List;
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

    private volatile CurrencyId currencyId;

    public LoungeEconomy(LoungeConfig config) {
        Objects.requireNonNull(config, "config");
        this.currencyId = new CurrencyId(config.currency());
    }

    public LoungeEconomy(String currencyId) {
        this.currencyId = new CurrencyId(currencyId == null || currencyId.isBlank() ? LoungeConfig.DEFAULT_CURRENCY : currencyId);
    }

    /** Reload support: swaps the currency for subsequent postings (e.g. {@code FuguLoungePlugin.reloadLoungeConfig}). */
    public void setCurrencyId(String currencyId) {
        this.currencyId = new CurrencyId(currencyId == null || currencyId.isBlank() ? LoungeConfig.DEFAULT_CURRENCY : currencyId.trim());
    }

    public void setCurrencyId(CurrencyId currencyId) {
        this.currencyId = currencyId == null ? new CurrencyId(LoungeConfig.DEFAULT_CURRENCY) : currencyId;
    }

    public void reloadFromConfig(LoungeConfig config) {
        if (config != null) {
            setCurrencyId(config.currency());
        }
    }

    public CurrencyId currencyId() {
        return currencyId;
    }

    public String currencyIdValue() {
        return currencyId == null ? LoungeConfig.DEFAULT_CURRENCY : currencyId.value();
    }

    public enum HoldLookup {
        HELD,
        COMMITTED,
        RELEASED,
        NOT_FOUND,
        UNKNOWN
    }

    public record OpenHoldInfo(String operationId, UUID buyer, UUID seller, long amountMinor, String reason) {}

    /**
     * Financial response classification. {@code UNKNOWN_RETRYABLE} must be retried with the same
     * idempotency key; {@code REJECTED_DEFINITE} must never be retried as if it might have committed;
     * {@code SERVICE_UNAVAILABLE} means the ledger/control plane was absent, so nothing was decided.
     */
    public enum PayOutcome {
        OK,
        REJECTED_DEFINITE,
        UNKNOWN_RETRYABLE,
        SERVICE_UNAVAILABLE
    }

    public record Pay(boolean ok, boolean nsf, String operationId, FuguErrorCode errorCode, PayOutcome outcome) {
        public Pay {
            operationId = operationId == null ? "" : operationId;
            errorCode = errorCode == null ? FuguErrorCode.INTERNAL : errorCode;
            if (outcome == null) {
                outcome = deriveOutcome(ok, errorCode);
            }
            if (ok) {
                errorCode = FuguErrorCode.OK;
                outcome = PayOutcome.OK;
            }
        }

        /** Compatibility constructor: outcome is derived from the error code. */
        public Pay(boolean ok, boolean nsf, String operationId, FuguErrorCode errorCode) {
            this(ok, nsf, operationId, errorCode, deriveOutcome(ok, errorCode));
        }

        public static PayOutcome deriveOutcome(boolean ok, FuguErrorCode errorCode) {
            if (ok || errorCode == FuguErrorCode.OK) {
                return PayOutcome.OK;
            }
            if (errorCode == null) {
                return PayOutcome.REJECTED_DEFINITE;
            }
            return switch (errorCode) {
                case COMMIT_UNKNOWN, QUEUE_FULL, CORE_BACKPRESSURE, MAINTENANCE_REQUIRED, STALE_CONTROL_EPOCH ->
                        PayOutcome.UNKNOWN_RETRYABLE;
                default -> PayOutcome.REJECTED_DEFINITE;
            };
        }

        public static Pay good() {
            return new Pay(true, false, "", FuguErrorCode.OK, PayOutcome.OK);
        }

        public static Pay good(String operationId) {
            return new Pay(true, false, operationId == null ? "" : operationId, FuguErrorCode.OK, PayOutcome.OK);
        }

        public static Pay bad(boolean nsf) {
            return new Pay(false, nsf, "", nsf ? FuguErrorCode.VALIDATION_FAILED : FuguErrorCode.INTERNAL,
                    PayOutcome.REJECTED_DEFINITE);
        }

        public static Pay bad(FuguErrorCode errorCode) {
            FuguErrorCode code = errorCode == null ? FuguErrorCode.INTERNAL : errorCode;
            return new Pay(false, code == FuguErrorCode.VALIDATION_FAILED, "", code, deriveOutcome(false, code));
        }

        public static Pay rejectedDefinite(FuguErrorCode errorCode) {
            FuguErrorCode code = errorCode == null ? FuguErrorCode.INTERNAL : errorCode;
            return new Pay(false, code == FuguErrorCode.VALIDATION_FAILED, "", code, PayOutcome.REJECTED_DEFINITE);
        }

        public static Pay unknownRetryable(FuguErrorCode errorCode) {
            FuguErrorCode code = errorCode == null ? FuguErrorCode.COMMIT_UNKNOWN : errorCode;
            return new Pay(false, false, "", code, PayOutcome.UNKNOWN_RETRYABLE);
        }

        public static Pay serviceUnavailable() {
            return new Pay(false, false, "", FuguErrorCode.INTERNAL, PayOutcome.SERVICE_UNAVAILABLE);
        }

        public static Pay serviceUnavailable(FuguErrorCode errorCode) {
            return new Pay(false, false, "", errorCode == null ? FuguErrorCode.INTERNAL : errorCode,
                    PayOutcome.SERVICE_UNAVAILABLE);
        }

        public boolean isRetryableUnknown() {
            return outcome == PayOutcome.UNKNOWN_RETRYABLE
                    || errorCode == FuguErrorCode.COMMIT_UNKNOWN
                    || errorCode == FuguErrorCode.QUEUE_FULL
                    || errorCode == FuguErrorCode.CORE_BACKPRESSURE
                    || errorCode == FuguErrorCode.MAINTENANCE_REQUIRED
                    || errorCode == FuguErrorCode.STALE_CONTROL_EPOCH;
        }

        public boolean isDefiniteRejection() {
            return outcome == PayOutcome.REJECTED_DEFINITE;
        }

        public boolean isServiceUnavailable() {
            return outcome == PayOutcome.SERVICE_UNAVAILABLE;
        }
    }

    /**
     * Result of an open-holds query. {@code Confirmed} (possibly empty) is strictly separated from
     * {@code Unavailable} / {@code Error}: unconfirmed results must never drive capture or release.
     */
    public sealed interface OpenHoldsQueryResult {

        record Confirmed(List<OpenHoldInfo> holds) implements OpenHoldsQueryResult {
            public Confirmed {
                holds = holds == null ? List.of() : List.copyOf(holds);
            }
        }

        record Unavailable(String reason) implements OpenHoldsQueryResult {
            public Unavailable {
                reason = reason == null || reason.isBlank() ? "unavailable" : reason;
            }
        }

        record Error(String reason) implements OpenHoldsQueryResult {
            public Error {
                reason = reason == null || reason.isBlank() ? "error" : reason;
            }
        }

        default boolean isConfirmed() {
            return this instanceof Confirmed;
        }

        default List<OpenHoldInfo> holdsOrEmpty() {
            return this instanceof Confirmed confirmed ? confirmed.holds() : List.of();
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

        default CompletableFuture<Pay> holdFundsWithReason(
                UUID opId, String step, UUID from, UUID to, long minor, String reason) {
            return holdFunds(opId, step, from, to, minor);
        }

        default CompletableFuture<Pay> transfer(
                UUID opId, String step, UUID from, UUID to, long minor, String reason) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }

        default CompletableFuture<List<OpenHoldInfo>> listOpenHolds(UUID playerId, String reason) {
            return CompletableFuture.completedFuture(List.of());
        }

        /**
         * Safe default for ledger doubles that cannot answer: unconfirmed, so recovery
         * decides nothing. Real ledgers ({@link LoungeEconomy#asLedger()}) override this.
         */
        default CompletableFuture<OpenHoldsQueryResult> queryOpenHolds(UUID playerId, String reason) {
            return CompletableFuture.completedFuture(
                    new OpenHoldsQueryResult.Unavailable("ledger queryOpenHolds not implemented"));
        }

        /** Current currency id for durable records; real ledgers override with the live setting. */
        default String currencyId() {
            return LoungeConfig.DEFAULT_CURRENCY;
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
            public CompletableFuture<Pay> holdFundsWithReason(
                    UUID opId, String step, UUID from, UUID to, long minor, String reason) {
                return LoungeEconomy.this.holdFundsWithReason(opId, step, from, to, minor, reason);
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

            @Override
            public CompletableFuture<Pay> transfer(
                    UUID opId, String step, UUID from, UUID to, long minor, String reason) {
                return LoungeEconomy.this.transfer(opId, step, from, to, minor, reason);
            }

            @Override
            public CompletableFuture<List<OpenHoldInfo>> listOpenHolds(UUID playerId, String reason) {
                return LoungeEconomy.this.listOpenHolds(playerId, reason);
            }

            @Override
            public CompletableFuture<OpenHoldsQueryResult> queryOpenHolds(UUID playerId, String reason) {
                return LoungeEconomy.this.queryOpenHolds(playerId, reason);
            }

            @Override
            public String currencyId() {
                return LoungeEconomy.this.currencyIdValue();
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
        if (opId == null || player == null) {
            return CompletableFuture.completedFuture(Pay.bad(FuguErrorCode.INVALID_ARGUMENT));
        }
        if (currency.isEmpty() || ctx.isEmpty()) {
            return CompletableFuture.completedFuture(Pay.serviceUnavailable());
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
        if (opId == null || player == null) {
            return CompletableFuture.completedFuture(Pay.bad(FuguErrorCode.INVALID_ARGUMENT));
        }
        if (currency.isEmpty() || ctx.isEmpty()) {
            return CompletableFuture.completedFuture(Pay.serviceUnavailable());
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
        return holdFundsWithReason(opId, step, from, to, minor, REASON);
    }

    public CompletableFuture<Pay> holdFundsWithReason(
            UUID opId, String step, UUID from, UUID to, long minor, String reason) {
        if (minor <= 0L) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (opId == null || from == null || to == null) {
            return CompletableFuture.completedFuture(Pay.bad(FuguErrorCode.INVALID_ARGUMENT));
        }
        if (currency.isEmpty() || ctx.isEmpty()) {
            return CompletableFuture.completedFuture(Pay.serviceUnavailable());
        }
        String effectiveReason = (reason == null || reason.isBlank()) ? REASON : reason.trim();
        return currency.get()
                .holdFundsAsync(new CurrencyService.HoldRequest(
                        key(opId, step),
                        new PlayerId(from.toString()),
                        new PlayerId(to.toString()),
                        Money.ofMinor(currencyId, minor),
                        ctx.get(),
                        effectiveReason,
                        Optional.empty()))
                .handle(LoungeEconomy::payHold);
    }

    public CompletableFuture<Pay> transfer(
            UUID opId, String step, UUID from, UUID to, long minor, String reason) {
        if (minor <= 0L) {
            return CompletableFuture.completedFuture(Pay.good());
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (opId == null || from == null || to == null) {
            return CompletableFuture.completedFuture(Pay.bad(FuguErrorCode.INVALID_ARGUMENT));
        }
        if (currency.isEmpty() || ctx.isEmpty()) {
            return CompletableFuture.completedFuture(Pay.serviceUnavailable());
        }
        String effectiveReason = (reason == null || reason.isBlank()) ? REASON : reason.trim();
        return currency.get()
                .transferAsync(new CurrencyService.TransferRequest(
                        key(opId, step),
                        new PlayerId(from.toString()),
                        new PlayerId(to.toString()),
                        Money.ofMinor(currencyId, minor),
                        ctx.get(),
                        effectiveReason))
                .handle((result, err) -> err != null ? Pay.bad(FuguErrorCode.COMMIT_UNKNOWN) : pay(result));
    }

    /**
     * Primary open-holds contract: {@code Confirmed} (even when empty) is separated from
     * {@code Unavailable} (service/control absent) and {@code Error} (query failed).
     * Recovery must decide nothing on Unavailable/Error.
     */
    public CompletableFuture<OpenHoldsQueryResult> queryOpenHolds(UUID playerId, String reason) {
        if (playerId == null) {
            return CompletableFuture.completedFuture(new OpenHoldsQueryResult.Error("playerId is null"));
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty()) {
            return CompletableFuture.completedFuture(
                    new OpenHoldsQueryResult.Unavailable("currency service or control context unavailable"));
        }
        String filterReason = (reason == null || reason.isBlank()) ? null : reason.trim();
        return CompletableFuture.supplyAsync(() -> {
            try {
                List<CurrencyService.OpenHold> raw = currency.get()
                        .listOpenHolds(new PlayerId(playerId.toString()), ctx.get());
                if (raw == null) {
                    return new OpenHoldsQueryResult.Error("null listOpenHolds response");
                }
                if (raw.isEmpty()) {
                    return new OpenHoldsQueryResult.Confirmed(List.of());
                }
                List<OpenHoldInfo> out = new ArrayList<>();
                for (CurrencyService.OpenHold hold : raw) {
                    if (hold == null) {
                        continue;
                    }
                    if (filterReason != null && !filterReason.equals(hold.reason())) {
                        continue;
                    }
                    out.add(new OpenHoldInfo(
                            hold.operationId().value(),
                            parseUuidSafe(hold.buyerId().value(), playerId),
                            parseUuidSafe(hold.sellerId().value(), new UUID(0L, 0L)),
                            hold.amount().amountMinor(),
                            hold.reason()));
                }
                return new OpenHoldsQueryResult.Confirmed(List.copyOf(out));
            } catch (UnsupportedOperationException ex) {
                return new OpenHoldsQueryResult.Unavailable("listOpenHolds unsupported");
            } catch (RuntimeException ex) {
                return new OpenHoldsQueryResult.Error(ex.getClass().getSimpleName());
            }
        });
    }

    /**
     * Legacy compatibility view. New recovery code must use {@link #queryOpenHolds} instead:
     * this method retains the historical empty-list fallback for existing callers.
     */
    public CompletableFuture<List<OpenHoldInfo>> listOpenHolds(UUID playerId, String reason) {
        return queryOpenHolds(playerId, reason).thenApply(result ->
                result instanceof OpenHoldsQueryResult.Confirmed confirmed ? confirmed.holds() : List.of());
    }

    public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
        if (holdOperationId == null || holdOperationId.isBlank() || opId == null) {
            return CompletableFuture.completedFuture(Pay.bad(false));
        }
        Optional<CurrencyService> currency = currency();
        Optional<ControlContext> ctx = context();
        if (currency.isEmpty() || ctx.isEmpty()) {
            return CompletableFuture.completedFuture(Pay.serviceUnavailable());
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
            return CompletableFuture.completedFuture(Pay.serviceUnavailable());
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
        RegisteredServiceProvider<OperationService> rsp;
        try {
            rsp = Bukkit.getServicesManager().getRegistration(OperationService.class);
        } catch (RuntimeException | LinkageError ex) {
            return CompletableFuture.completedFuture(HoldLookup.UNKNOWN);
        }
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
        try {
            RegisteredServiceProvider<CurrencyService> rsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            return rsp == null ? Optional.empty() : Optional.ofNullable(rsp.getProvider());
        } catch (RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    private Optional<ControlContext> context() {
        try {
            RegisteredServiceProvider<ControlPlaneService> rsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (rsp == null) {
                return Optional.empty();
            }
            ControlPlaneService.StatusResult status = rsp.getProvider().status();
            if (status == null
                    || status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                return Optional.empty();
            }
            return status.adoptedContext();
        } catch (RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    private static UUID parseUuidSafe(String raw, UUID fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }
}
