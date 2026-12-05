package dev.fugu.trade;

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
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

final class TradeEconomy {
    static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    static final String REASON = "direct_trade";
    static final String TAX_REASON = "direct_trade_tax";
    static final String TAX_REFUND_REASON = "direct_trade_tax_refund";

    private final Logger logger;
    private final CurrencyId currencyId;
    private final int scale;
    private final int treasurySharePercent;
    private final UUID treasuryId;
    private final Supplier<Optional<CurrencyService>> currencySupplier;
    private final Supplier<Optional<ControlContext>> contextSupplier;
    private final Supplier<Optional<OperationService>> operationSupplier;

    TradeEconomy(JavaPlugin plugin) {
        this(
                plugin.getLogger(),
                plugin.getConfig().getString("currency-id", "fugu_coin"),
                plugin.getConfig().getInt("currency-scale", 2),
                plugin.getConfig()
                        .getInt("treasury-share-percent", TaxSplit.DEFAULT_TREASURY_SHARE_PERCENT),
                treasuryUuid(plugin),
                TradeEconomy::defaultCurrency,
                TradeEconomy::defaultActiveContext,
                TradeEconomy::defaultOperationService);
    }

    TradeEconomy(
            Logger logger,
            String currencyName,
            int scale,
            int treasurySharePercent,
            UUID treasuryId,
            Supplier<Optional<CurrencyService>> currencySupplier,
            Supplier<Optional<ControlContext>> contextSupplier) {
        this(
                logger,
                currencyName,
                scale,
                treasurySharePercent,
                treasuryId,
                currencySupplier,
                contextSupplier,
                TradeEconomy::defaultOperationService);
    }

    TradeEconomy(
            Logger logger,
            String currencyName,
            int scale,
            int treasurySharePercent,
            UUID treasuryId,
            Supplier<Optional<CurrencyService>> currencySupplier,
            Supplier<Optional<ControlContext>> contextSupplier,
            Supplier<Optional<OperationService>> operationSupplier) {
        this.logger = logger != null ? logger : Logger.getLogger(TradeEconomy.class.getName());
        this.currencyId =
                new CurrencyId(
                        currencyName == null || currencyName.isBlank() ? "fugu_coin" : currencyName);
        this.scale = Math.max(0, scale);
        this.treasurySharePercent = TaxSplit.clampPercent(treasurySharePercent);
        this.treasuryId =
                treasuryId != null ? treasuryId : UUID.fromString(TaxSplit.DEFAULT_TREASURY_UUID);
        this.currencySupplier = currencySupplier;
        this.contextSupplier = contextSupplier;
        this.operationSupplier =
                operationSupplier != null
                        ? operationSupplier
                        : TradeEconomy::defaultOperationService;
    }

    int treasurySharePercent() {
        return treasurySharePercent;
    }

    UUID treasuryId() {
        return treasuryId;
    }

    private static UUID treasuryUuid(JavaPlugin plugin) {
        String raw =
                plugin.getConfig().getString("treasury-player-uuid", TaxSplit.DEFAULT_TREASURY_UUID);
        try {
            return UUID.fromString(raw == null ? TaxSplit.DEFAULT_TREASURY_UUID : raw.trim());
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("bad treasury-player-uuid; using default");
            return UUID.fromString(TaxSplit.DEFAULT_TREASURY_UUID);
        }
    }

    CurrencyId currencyId() {
        return currencyId;
    }

    int scale() {
        return scale;
    }

    Optional<CurrencyService> currency() {
        return currencySupplier.get();
    }

    Optional<ControlContext> activeContext() {
        return contextSupplier.get();
    }

    private static Optional<CurrencyService> defaultCurrency() {
        if (Bukkit.getServer() == null) {
            return Optional.empty();
        }
        RegisteredServiceProvider<CurrencyService> rsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        return rsp == null ? Optional.empty() : Optional.of(rsp.getProvider());
    }

    private static Optional<OperationService> defaultOperationService() {
        if (Bukkit.getServer() == null) {
            return Optional.empty();
        }
        RegisteredServiceProvider<OperationService> rsp =
                Bukkit.getServicesManager().getRegistration(OperationService.class);
        return rsp == null ? Optional.empty() : Optional.of(rsp.getProvider());
    }

    private static Optional<ControlContext> defaultActiveContext() {
        if (Bukkit.getServer() == null) {
            return Optional.empty();
        }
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
        if (currency.isEmpty() || ctx.isEmpty() || playerId == null) {
            return Optional.empty();
        }
        try {
            CurrencyService.BalanceResult result =
                    currency
                            .get()
                            .getBalance(
                                    new CurrencyService.BalanceRequest(
                                            new PlayerId(playerId.toString()),
                                            currencyId,
                                            ctx.get()));
            if (result.errorCode() != FuguErrorCode.OK || result.balance().isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(result.balance().get().amountMinor());
        } catch (RuntimeException ex) {
            logger.warning("trade balance read failed player=" + playerId);
            return Optional.empty();
        }
    }

    CompletableFuture<CurrencyService.PostingResult> hold(
            UUID sessionId,
            long attempt,
            String step,
            UUID buyer,
            UUID seller,
            long minor,
            ControlContext ctx) {
        return holdWithKey(key(sessionId, attempt, step), buyer, seller, minor, ctx, REASON);
    }

    CompletableFuture<CurrencyService.PostingResult> holdTax(
            UUID sessionId,
            long attempt,
            String step,
            UUID payer,
            UUID partnerId,
            long minor,
            ControlContext ctx) {
        UUID recipient = payer.equals(treasuryId) ? partnerId : treasuryId;
        return holdWithKey(key(sessionId, attempt, step), payer, recipient, minor, ctx, REASON);
    }

    private CompletableFuture<CurrencyService.PostingResult> holdWithKey(
            String idempotencyKey,
            UUID buyer,
            UUID seller,
            long minor,
            ControlContext ctx,
            String reason) {
        Optional<CurrencyService> service = currency();
        if (service.isEmpty() || ctx == null || buyer == null || seller == null) {
            return CompletableFuture.completedFuture(null);
        }
        return service
                .get()
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(idempotencyKey),
                                new PlayerId(buyer.toString()),
                                new PlayerId(seller.toString()),
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                reason,
                                Optional.empty()));
    }

    CompletableFuture<CurrencyService.PostingResult> capture(
            UUID sessionId, long attempt, String step, OperationId holdOp, ControlContext ctx) {
        Optional<CurrencyService> service = currency();
        if (service.isEmpty() || ctx == null || holdOp == null) {
            return CompletableFuture.completedFuture(null);
        }
        return service
                .get()
                .captureHoldAsync(
                        new CurrencyService.CaptureRequest(
                                new IdempotencyKey(key(sessionId, attempt, step)), holdOp, ctx));
    }

    CompletableFuture<CurrencyService.PostingResult> release(
            UUID sessionId, long attempt, String step, OperationId holdOp, ControlContext ctx) {
        Optional<CurrencyService> service = currency();
        if (service.isEmpty() || ctx == null || holdOp == null) {
            return CompletableFuture.completedFuture(null);
        }
        return service
                .get()
                .releaseHoldAsync(
                        new CurrencyService.ReleaseRequest(
                                new IdempotencyKey(key(sessionId, attempt, step)), holdOp, ctx));
    }

    CompletableFuture<CurrencyService.PostingResult> sink(
            UUID sessionId, long attempt, String step, UUID playerId, long minor, ControlContext ctx) {
        Optional<CurrencyService> service = currency();
        if (service.isEmpty() || ctx == null || playerId == null) {
            return CompletableFuture.completedFuture(null);
        }
        return service
                .get()
                .postSinkChargeAsync(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(key(sessionId, attempt, step)),
                                new PlayerId(playerId.toString()),
                                UNUSED_SINK,
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                TAX_REASON));
    }

    /**
     * Collect {@code tax} from {@code payer}: burn share via {@link #sink}, treasury share via the
     * same hold+capture Core uses to pay the treasury player. Treasury failure burns that share
     * when the hold did not keep the funds.
     */
    CompletableFuture<TaxSplit.RouteResult> collectTax(
            UUID sessionId,
            long attempt,
            String side,
            UUID payer,
            long tax,
            ControlContext ctx,
            TaxSplit.FallbackMark mark) {
        return collectTax(sessionId, attempt, side, payer, tax, ctx, mark, null);
    }

    CompletableFuture<TaxSplit.RouteResult> collectTax(
            UUID sessionId,
            long attempt,
            String side,
            UUID payer,
            long tax,
            ControlContext ctx,
            TaxSplit.FallbackMark mark,
            AtomicReference<String> stuckTreasuryHoldOut) {
        Optional<CurrencyService> currency = currency();
        if (currency.isEmpty() || ctx == null || payer == null) {
            return CompletableFuture.completedFuture(TaxSplit.RouteResult.failed());
        }
        long treasuryShare = TradeLogic.treasuryMinor(tax, treasurySharePercent);
        return TaxSplit.route(
                        tax,
                        treasurySharePercent,
                        minor ->
                                payTreasury(
                                        currency.get(),
                                        sessionId,
                                        attempt,
                                        "treasury-" + side,
                                        payer,
                                        minor,
                                        ctx,
                                        stuckTreasuryHoldOut),
                        (step, minor) ->
                                sink(sessionId, attempt, "sink-" + step + "-" + side, payer, minor, ctx)
                                        .handle((res, err) -> err == null && ok(res)),
                        mark)
                .thenApply(
                        result -> {
                            if (result.treasuryFellBack()) {
                                if (result.treasuryStuck()) {
                                    logger.warning(
                                            "trade treasury leg failed; share left in escrow minor="
                                                    + treasuryShare
                                                    + " session="
                                                    + sessionId
                                                    + " side="
                                                    + side);
                                } else if (result.ok()) {
                                    logger.warning(
                                            "trade treasury leg failed; burning minor="
                                                    + treasuryShare
                                                    + " session="
                                                    + sessionId
                                                    + " side="
                                                    + side);
                                } else {
                                    logger.warning(
                                            "trade treasury fallback burn failed minor="
                                                    + treasuryShare
                                                    + " session="
                                                    + sessionId
                                                    + " side="
                                                    + side);
                                }
                            }
                            return result;
                        });
    }

    CompletableFuture<Boolean> refundTax(
            UUID sessionId,
            long attempt,
            String side,
            UUID playerId,
            long treasuryPaid,
            long burned,
            ControlContext ctx) {
        Optional<CurrencyService> service = currency();
        if (service.isEmpty() || ctx == null || playerId == null) {
            return CompletableFuture.completedFuture(false);
        }
        CompletableFuture<Boolean> chain = CompletableFuture.completedFuture(true);
        if (treasuryPaid > 0L && !playerId.equals(treasuryId)) {
            String trKey = key(sessionId, attempt, "refund-treasury-" + side);
            chain =
                    service
                            .get()
                            .transferAsync(
                                    new CurrencyService.TransferRequest(
                                            new IdempotencyKey(trKey),
                                            new PlayerId(treasuryId.toString()),
                                            new PlayerId(playerId.toString()),
                                            Money.ofMinor(currencyId, treasuryPaid),
                                            ctx,
                                            TAX_REFUND_REASON))
                            .handle((res, err) -> err == null && ok(res));
        }
        if (burned > 0L) {
            String burnKey = key(sessionId, attempt, "refund-burn-" + side);
            chain =
                    chain.thenCompose(
                            prevOk -> {
                                if (!Boolean.TRUE.equals(prevOk)) {
                                    return CompletableFuture.completedFuture(false);
                                }
                                return service
                                        .get()
                                        .postSourceRewardAsync(
                                                new CurrencyService.PostingRequest(
                                                        new IdempotencyKey(burnKey),
                                                        new PlayerId(playerId.toString()),
                                                        UNUSED_SINK,
                                                        Money.ofMinor(currencyId, burned),
                                                        ctx,
                                                        TAX_REFUND_REASON))
                                        .handle((res, err) -> err == null && ok(res));
                            });
        }
        return chain;
    }

    /**
     * Player -> treasury using {@code holdFundsAsync} then {@code captureHoldAsync}, the same Core
     * calls gacha / player-ux / villager-bridge use.
     */
    private CompletableFuture<TaxSplit.TreasuryAttempt> payTreasury(
            CurrencyService currency,
            UUID sessionId,
            long attempt,
            String step,
            UUID payer,
            long minor,
            ControlContext ctx,
            AtomicReference<String> stuckTreasuryHoldOut) {
        if (minor <= 0 || payer.equals(treasuryId)) {
            return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.FAILED_SAFE);
        }
        String holdKey = key(sessionId, attempt, step + "-hold");
        String capKey = key(sessionId, attempt, step + "-cap");
        String relKey = key(sessionId, attempt, step + "-rel");
        return currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(holdKey),
                                new PlayerId(payer.toString()),
                                new PlayerId(treasuryId.toString()),
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                TAX_REASON,
                                Optional.empty()))
                .handle(
                        (hold, err) ->
                                err == null && okHold(hold) ? hold.operationId().orElse(null) : null)
                .thenCompose(
                        op -> {
                            if (op == null) {
                                return CompletableFuture.completedFuture(
                                        TaxSplit.TreasuryAttempt.FAILED_SAFE);
                            }
                            return currency
                                    .captureHoldAsync(
                                            new CurrencyService.CaptureRequest(
                                                    new IdempotencyKey(capKey), op, ctx))
                                    .handle((cap, err) -> err == null && ok(cap))
                                    .thenCompose(
                                            captured -> {
                                                if (Boolean.TRUE.equals(captured)) {
                                                    return CompletableFuture.completedFuture(
                                                            TaxSplit.TreasuryAttempt.PAID);
                                                }
                                                return currency
                                                        .releaseHoldAsync(
                                                                new CurrencyService.ReleaseRequest(
                                                                        new IdempotencyKey(relKey),
                                                                        op,
                                                                        ctx))
                                                        .handle(
                                                                (rel, err) -> {
                                                                    if (err == null && ok(rel)) {
                                                                        return TaxSplit.TreasuryAttempt
                                                                                .FAILED_SAFE;
                                                                    }
                                                                    if (stuckTreasuryHoldOut != null) {
                                                                        stuckTreasuryHoldOut.set(
                                                                                op.value());
                                                                    }
                                                                    return TaxSplit.TreasuryAttempt
                                                                            .FAILED_HELD;
                                                                });
                                            });
                        });
    }

    CompletableFuture<Boolean> releaseAwait(
            UUID sessionId, long attempt, String step, String operationId, ControlContext ctx) {
        if (operationId == null || operationId.isBlank()) {
            return CompletableFuture.completedFuture(true);
        }
        if (ctx == null) {
            return CompletableFuture.completedFuture(false);
        }
        return release(sessionId, attempt, step, new OperationId(operationId), ctx)
                .handle(
                        (res, err) -> {
                            if (err != null || res == null) {
                                logger.warning(
                                        "trade release failed step="
                                                + step
                                                + " op="
                                                + operationId
                                                + " err="
                                                + err);
                                return false;
                            }
                            if (res.errorCode() == FuguErrorCode.OK
                                    || res.errorCode() == FuguErrorCode.NOT_FOUND) {
                                return true;
                            }
                            logger.warning(
                                    "trade release rejected step="
                                            + step
                                            + " op="
                                            + operationId
                                            + " code="
                                            + res.errorCode());
                            return false;
                        });
    }

    void releaseQuiet(UUID sessionId, String step, String operationId, ControlContext ctx) {
        if (operationId == null || operationId.isBlank() || ctx == null) {
            return;
        }
        release(sessionId, 0L, step, new OperationId(operationId), ctx)
                .whenComplete(
                        (res, err) -> {
                            if (err != null || res == null || res.errorCode() != FuguErrorCode.OK) {
                                logger.warning(
                                        "trade release failed step="
                                                + step
                                                + " op="
                                                + operationId
                                                + " err="
                                                + (err != null ? err : res));
                            }
                        });
    }

    Optional<List<CurrencyService.OpenHold>> listOpen(UUID playerId, ControlContext ctx) {
        Optional<CurrencyService> service = currency();
        if (service.isEmpty() || playerId == null || ctx == null) {
            return Optional.empty();
        }
        try {
            List<CurrencyService.OpenHold> holds =
                    service.get().listOpenHolds(new PlayerId(playerId.toString()), ctx);
            return Optional.of(holds == null ? List.of() : holds);
        } catch (RuntimeException ex) {
            logger.warning("trade listOpenHolds failed player=" + playerId);
            return Optional.empty();
        }
    }

    /**
     * Confirms a hold was definitively released (NEVER treats a CAPTURED/COMMITTED hold as
     * released solely because it disappeared from listOpenHolds).
     */
    boolean isHoldConfirmedReleased(String operationId) {
        if (operationId == null || operationId.isBlank()) {
            return true;
        }
        Optional<OperationService> ops = operationSupplier.get();
        if (ops.isEmpty()) {
            return false;
        }
        try {
            OperationService.OperationResult res = ops.get().getStatus(new OperationId(operationId));
            if (res == null) {
                return false;
            }
            if (res.errorCode() == FuguErrorCode.NOT_FOUND) {
                return true;
            }
            return res.errorCode() == FuguErrorCode.OK
                    && res.status().orElse(null) == OperationStatus.RELEASED;
        } catch (RuntimeException ex) {
            logger.warning("trade getStatus failed op=" + operationId);
            return false;
        }
    }

    private static String key(UUID sessionId, long attempt, String step) {
        return attempt > 0L
                ? TradeLogic.idempotencyKey(sessionId, attempt, step)
                : TradeLogic.idempotencyKey(sessionId, step);
    }

    static boolean ok(CurrencyService.PostingResult result) {
        return result != null
                && result.errorCode() == FuguErrorCode.OK
                && result.operationId().isPresent();
    }

    static boolean okHold(CurrencyService.PostingResult result) {
        return ok(result) && result.status().orElse(null) == OperationStatus.HELD;
    }

    static boolean okCommitted(CurrencyService.PostingResult result) {
        return ok(result) && result.status().orElse(null) == OperationStatus.COMMITTED;
    }
}
