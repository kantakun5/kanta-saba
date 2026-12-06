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
import dev.fugu.contracts.state.OperationStatus;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

final class AuctionEconomy {
    static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    static final String REASON = "auction";
    static final String TAX_REASON = "auction_tax";
    static final String HOUSE_REASON = "auction_house";
    static final String HOUSE_TAX_REASON = "auction_house_tax";

    private final Logger logger;
    private final CurrencyId currencyId;
    private final int treasurySharePercent;
    private final UUID treasuryId;
    private final Supplier<Optional<CurrencyService>> currencySupplier;
    private final Supplier<Optional<ControlContext>> contextSupplier;

    AuctionEconomy(JavaPlugin plugin, String currencyName) {
        this(
                plugin.getLogger(),
                currencyName,
                TaxSplit.clampPercent(
                        plugin.getConfig()
                                .getInt("treasury-share-percent", TaxSplit.DEFAULT_TREASURY_SHARE_PERCENT)),
                treasuryUuid(plugin),
                AuctionEconomy::defaultCurrency,
                AuctionEconomy::defaultActiveContext);
    }

    AuctionEconomy(
            Logger logger,
            String currencyName,
            int treasurySharePercent,
            UUID treasuryId,
            Supplier<Optional<CurrencyService>> currencySupplier,
            Supplier<Optional<ControlContext>> contextSupplier) {
        this.logger = logger;
        this.currencyId = new CurrencyId(currencyName == null || currencyName.isBlank() ? "fugu_coin" : currencyName);
        this.treasurySharePercent = TaxSplit.clampPercent(treasurySharePercent);
        this.treasuryId = treasuryId;
        this.currencySupplier = currencySupplier;
        this.contextSupplier = contextSupplier;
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

    Optional<CurrencyService> currency() {
        return currencySupplier.get();
    }

    Optional<ControlContext> activeContext() {
        return contextSupplier.get();
    }

    private static Optional<CurrencyService> defaultCurrency() {
        RegisteredServiceProvider<CurrencyService> rsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        return rsp == null ? Optional.empty() : Optional.of(rsp.getProvider());
    }

    private static Optional<ControlContext> defaultActiveContext() {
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
        Optional<CurrencyService> service = currency();
        if (service.isEmpty()) {
            return failed();
        }
        return service
                .get()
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
        Optional<CurrencyService> service = currency();
        if (service.isEmpty()) {
            return failed();
        }
        return service
                .get()
                .captureHoldAsync(
                        new CurrencyService.CaptureRequest(
                                new IdempotencyKey(AuctionLogic.idempotencyKey(lotId, step)),
                                new OperationId(holdOp),
                                ctx));
    }

    CompletableFuture<CurrencyService.PostingResult> release(
            UUID lotId, String step, String holdOp, ControlContext ctx) {
        Optional<CurrencyService> service = currency();
        if (service.isEmpty()) {
            return failed();
        }
        return service
                .get()
                .releaseHoldAsync(
                        new CurrencyService.ReleaseRequest(
                                new IdempotencyKey(AuctionLogic.idempotencyKey(lotId, step)),
                                new OperationId(holdOp),
                                ctx));
    }

    CompletableFuture<CurrencyService.PostingResult> sink(
            UUID lotId, String step, UUID playerId, long minor, ControlContext ctx) {
        Optional<CurrencyService> service = currency();
        if (service.isEmpty()) {
            return failed();
        }
        return service
                .get()
                .postSinkChargeAsync(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(AuctionLogic.idempotencyKey(lotId, step)),
                                new PlayerId(playerId.toString()),
                                UNUSED_SINK,
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                REASON));
    }

    /**
     * After the tax hold is released: burn share via {@link #sink}, treasury share via hold+capture
     * to the treasury player. Treasury failure burns that share when the hold did not keep it.
     */
    CompletableFuture<TaxSplit.RouteResult> collectTax(
            UUID lotId, UUID payer, long tax, ControlContext ctx, TaxSplit.FallbackMark mark) {
        Optional<CurrencyService> currency = currency();
        if (currency.isEmpty() || ctx == null || payer == null) {
            return CompletableFuture.completedFuture(TaxSplit.RouteResult.failed());
        }
        long treasuryShare = AuctionLogic.treasuryMinor(tax, treasurySharePercent);
        return TaxSplit.route(
                        tax,
                        treasurySharePercent,
                        minor -> payTreasury(currency.get(), lotId, "treasury", payer, minor, ctx),
                        (step, minor) ->
                                sink(lotId, "sink-" + step, payer, minor, ctx)
                                        .handle((res, err) -> err == null && ok(res)),
                        mark)
                .thenApply(
                        result -> {
                            if (result.treasuryFellBack()) {
                                if (result.treasuryStuck()) {
                                    logger
                                            .warning(
                                                    "auction treasury leg failed; share left in escrow minor="
                                                            + treasuryShare
                                                            + " lot="
                                                            + lotId);
                                } else if (result.ok()) {
                                    logger
                                            .warning(
                                                    "auction treasury leg failed; burning minor="
                                                            + treasuryShare
                                                            + " lot="
                                                            + lotId);
                                } else {
                                    logger
                                            .warning(
                                                    "auction treasury fallback burn failed minor="
                                                            + treasuryShare
                                                            + " lot="
                                                            + lotId);
                                }
                            }
                            return result;
                        });
    }

    private CompletableFuture<TaxSplit.TreasuryAttempt> payTreasury(
            CurrencyService currency, UUID lotId, String step, UUID payer, long minor, ControlContext ctx) {
        if (minor <= 0 || payer.equals(treasuryId)) {
            return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.FAILED_SAFE);
        }
        String holdKey = AuctionLogic.idempotencyKey(lotId, step + "-hold");
        String capKey = AuctionLogic.idempotencyKey(lotId, step + "-cap");
        String relKey = AuctionLogic.idempotencyKey(lotId, step + "-rel");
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
                .handle((hold, err) -> err == null ? hold : null)
                .thenCompose(
                        hold -> {
                            if (isCommitted(hold)) {
                                return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.PAID);
                            }
                            if (!okHold(hold)) {
                                return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.FAILED_SAFE);
                            }
                            OperationId op = hold.operationId().orElseThrow();
                            return currency
                                    .captureHoldAsync(
                                            new CurrencyService.CaptureRequest(
                                                    new IdempotencyKey(capKey), op, ctx))
                                    .handle((cap, err) -> err == null && okCapture(cap))
                                    .thenCompose(
                                            captured -> {
                                                if (Boolean.TRUE.equals(captured)) {
                                                    return CompletableFuture.completedFuture(
                                                            TaxSplit.TreasuryAttempt.PAID);
                                                }
                                                return currency
                                                        .releaseHoldAsync(
                                                                new CurrencyService.ReleaseRequest(
                                                                        new IdempotencyKey(relKey), op, ctx))
                                                        .handle(
                                                                (rel, err) ->
                                                                        err == null && okRelease(rel)
                                                                                ? TaxSplit.TreasuryAttempt.FAILED_SAFE
                                                                                : TaxSplit.TreasuryAttempt
                                                                                        .FAILED_HELD);
                                            });
                        });
    }

    Optional<Long> balanceMinor(UUID playerId) {
        Optional<ControlContext> ctx = activeContext();
        if (ctx.isEmpty()) {
            return Optional.empty();
        }
        return balanceMinor(playerId, ctx.get());
    }

    Optional<Long> balanceMinor(UUID playerId, ControlContext ctx) {
        Optional<CurrencyService> currency = currency();
        if (currency.isEmpty() || ctx == null || playerId == null) {
            return Optional.empty();
        }
        try {
            CurrencyService.BalanceResult result =
                    currency
                            .get()
                            .getBalance(
                                    new CurrencyService.BalanceRequest(
                                            new PlayerId(playerId.toString()), currencyId, ctx));
            if (result.errorCode() != FuguErrorCode.OK || result.balance().isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(result.balance().get().amountMinor());
        } catch (RuntimeException ex) {
            logger.warning("auction balance read failed");
            return Optional.empty();
        }
    }

    Optional<List<CurrencyService.OpenHold>> listOpen(UUID playerId, ControlContext ctx) {
        Optional<CurrencyService> currency = currency();
        if (currency.isEmpty() || playerId == null || ctx == null) {
            return Optional.empty();
        }
        try {
            List<CurrencyService.OpenHold> holds =
                    currency.get().listOpenHolds(new PlayerId(playerId.toString()), ctx);
            return Optional.of(holds == null ? List.of() : holds);
        } catch (RuntimeException ex) {
            logger.warning("auction list holds failed player=" + playerId);
            return Optional.empty();
        }
    }

    CompletableFuture<CurrencyService.PostingResult> holdWithKey(
            String idempotencyKey, UUID buyer, UUID seller, long minor, String reason, ControlContext ctx) {
        Optional<CurrencyService> service = currency();
        if (service.isEmpty() || ctx == null || buyer == null || seller == null || minor <= 0L) {
            return failed();
        }
        String useReason = reason == null || reason.isBlank() ? HOUSE_REASON : reason;
        return service
                .get()
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(idempotencyKey),
                                new PlayerId(buyer.toString()),
                                new PlayerId(seller.toString()),
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                useReason,
                                Optional.empty()));
    }

    CompletableFuture<CurrencyService.PostingResult> captureWithKey(
            String idempotencyKey, String holdOp, ControlContext ctx) {
        Optional<CurrencyService> service = currency();
        if (service.isEmpty() || ctx == null || holdOp == null || holdOp.isBlank()) {
            return failed();
        }
        return service
                .get()
                .captureHoldAsync(
                        new CurrencyService.CaptureRequest(
                                new IdempotencyKey(idempotencyKey),
                                new OperationId(holdOp),
                                ctx));
    }

    CompletableFuture<CurrencyService.PostingResult> releaseWithKey(
            String idempotencyKey, String holdOp, ControlContext ctx) {
        Optional<CurrencyService> service = currency();
        if (service.isEmpty() || ctx == null || holdOp == null || holdOp.isBlank()) {
            return failed();
        }
        return service
                .get()
                .releaseHoldAsync(
                        new CurrencyService.ReleaseRequest(
                                new IdempotencyKey(idempotencyKey),
                                new OperationId(holdOp),
                                ctx));
    }

    CompletableFuture<CurrencyService.PostingResult> sinkWithKey(
            String idempotencyKey, UUID playerId, long minor, String reason, ControlContext ctx) {
        Optional<CurrencyService> service = currency();
        if (service.isEmpty() || ctx == null || playerId == null || minor <= 0L) {
            return failed();
        }
        String useReason = reason == null || reason.isBlank() ? HOUSE_REASON : reason;
        return service
                .get()
                .postSinkChargeAsync(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(idempotencyKey),
                                new PlayerId(playerId.toString()),
                                UNUSED_SINK,
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                useReason));
    }

    CompletableFuture<TaxSplit.RouteResult> collectTaxWithPrefix(
            String keyPrefix, UUID payer, long tax, ControlContext ctx, TaxSplit.FallbackMark mark) {
        Optional<CurrencyService> currency = currency();
        if (currency.isEmpty() || ctx == null || payer == null || keyPrefix == null || keyPrefix.isBlank()) {
            return CompletableFuture.completedFuture(TaxSplit.RouteResult.failed());
        }
        long treasuryShare = AuctionLogic.treasuryMinor(tax, treasurySharePercent);
        return TaxSplit.route(
                        tax,
                        treasurySharePercent,
                        minor -> payTreasuryWithPrefix(currency.get(), keyPrefix + "-treasury", payer, minor, ctx),
                        (step, minor) ->
                                sinkWithKey(keyPrefix + "-sink-" + step, payer, minor, HOUSE_REASON, ctx)
                                        .handle((res, err) -> err == null && ok(res)),
                        mark)
                .thenApply(
                        result -> {
                            if (result.treasuryFellBack()) {
                                logger.warning(
                                        "auction-house treasury fallback prefix="
                                                + keyPrefix
                                                + " shareMinor="
                                                + treasuryShare
                                                + " stuck="
                                                + result.treasuryStuck());
                            }
                            return result;
                        });
    }

    CompletableFuture<TaxSplit.TreasuryAttempt> payTreasuryWithPrefix(
            CurrencyService currency, String prefix, UUID payer, long minor, ControlContext ctx) {
        if (minor <= 0L || payer.equals(treasuryId)) {
            return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.FAILED_SAFE);
        }
        return currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(prefix + "-hold"),
                                new PlayerId(payer.toString()),
                                new PlayerId(treasuryId.toString()),
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                HOUSE_TAX_REASON,
                                Optional.empty()))
                .handle((hold, err) -> err == null ? hold : null)
                .thenCompose(
                        hold -> {
                            if (isCommitted(hold)) {
                                return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.PAID);
                            }
                            if (!okHold(hold)) {
                                return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.FAILED_SAFE);
                            }
                            OperationId op = hold.operationId().orElseThrow();
                            return currency
                                    .captureHoldAsync(
                                            new CurrencyService.CaptureRequest(
                                                    new IdempotencyKey(prefix + "-cap"), op, ctx))
                                    .handle((cap, err) -> err == null && okCapture(cap))
                                    .thenCompose(
                                            captured -> {
                                                if (Boolean.TRUE.equals(captured)) {
                                                    return CompletableFuture.completedFuture(
                                                            TaxSplit.TreasuryAttempt.PAID);
                                                }
                                                return currency
                                                        .releaseHoldAsync(
                                                                new CurrencyService.ReleaseRequest(
                                                                        new IdempotencyKey(prefix + "-rel"), op, ctx))
                                                        .handle(
                                                                (rel, err) ->
                                                                        err == null && okRelease(rel)
                                                                                ? TaxSplit.TreasuryAttempt.FAILED_SAFE
                                                                                : TaxSplit.TreasuryAttempt.FAILED_HELD);
                                            });
                        });
    }

    static boolean ok(CurrencyService.PostingResult result) {
        return result != null && result.errorCode() == FuguErrorCode.OK && result.operationId().isPresent();
    }

    static boolean okHold(CurrencyService.PostingResult result) {
        return ok(result) && result.status().orElse(null) == OperationStatus.HELD;
    }

    static boolean isCommitted(CurrencyService.PostingResult result) {
        return result != null
                && result.errorCode() == FuguErrorCode.OK
                && result.status().orElse(null) == OperationStatus.COMMITTED;
    }

    static boolean isReleased(CurrencyService.PostingResult result) {
        return result != null
                && result.errorCode() == FuguErrorCode.OK
                && result.status().orElse(null) == OperationStatus.RELEASED;
    }

    static boolean okCapture(CurrencyService.PostingResult result) {
        return isCommitted(result) || (ok(result) && result.status().isEmpty());
    }

    static boolean okRelease(CurrencyService.PostingResult result) {
        return isReleased(result) || (ok(result) && result.status().isEmpty());
    }

    static CompletableFuture<CurrencyService.PostingResult> failed() {
        return CompletableFuture.completedFuture(null);
    }
}
