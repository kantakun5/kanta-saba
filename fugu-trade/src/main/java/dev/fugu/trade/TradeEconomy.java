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
    private final int treasurySharePercent;
    private final UUID treasuryId;

    TradeEconomy(JavaPlugin plugin) {
        this.plugin = plugin;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.scale = plugin.getConfig().getInt("currency-scale", 2);
        this.treasurySharePercent =
                TaxSplit.clampPercent(
                        plugin.getConfig()
                                .getInt("treasury-share-percent", TaxSplit.DEFAULT_TREASURY_SHARE_PERCENT));
        this.treasuryId = treasuryUuid(plugin);
    }

    int treasurySharePercent() {
        return treasurySharePercent;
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

    /**
     * Collect {@code tax} from {@code payer}: burn share via {@link #sink}, treasury share via the
     * same hold+capture Core uses to pay the treasury player. Treasury failure burns that share
     * when the hold did not keep the funds.
     */
    CompletableFuture<TaxSplit.RouteResult> collectTax(
            UUID sessionId,
            String side,
            UUID payer,
            long tax,
            ControlContext ctx,
            TaxSplit.FallbackMark mark) {
        Optional<CurrencyService> currency = currency();
        if (currency.isEmpty() || ctx == null || payer == null) {
            return CompletableFuture.completedFuture(TaxSplit.RouteResult.failed());
        }
        long treasuryShare = TradeLogic.treasuryMinor(tax, treasurySharePercent);
        return TaxSplit.route(
                        tax,
                        treasurySharePercent,
                        minor -> payTreasury(currency.get(), sessionId, "treasury-" + side, payer, minor, ctx),
                        (step, minor) ->
                                sink(sessionId, "sink-" + step + "-" + side, payer, minor, ctx)
                                        .handle((res, err) -> err == null && ok(res)),
                        mark)
                .thenApply(
                        result -> {
                            if (result.treasuryFellBack()) {
                                if (result.treasuryStuck()) {
                                    plugin.getLogger()
                                            .warning(
                                                    "trade treasury leg failed; share left in escrow minor="
                                                            + treasuryShare
                                                            + " session="
                                                            + sessionId
                                                            + " side="
                                                            + side);
                                } else if (result.ok()) {
                                    plugin.getLogger()
                                            .warning(
                                                    "trade treasury leg failed; burning minor="
                                                            + treasuryShare
                                                            + " session="
                                                            + sessionId
                                                            + " side="
                                                            + side);
                                } else {
                                    plugin.getLogger()
                                            .warning(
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

    /**
     * Player → treasury using {@code holdFundsAsync} then {@code captureHoldAsync}, the same Core
     * calls gacha / player-ux / villager-bridge use.
     */
    private CompletableFuture<TaxSplit.TreasuryAttempt> payTreasury(
            CurrencyService currency, UUID sessionId, String step, UUID payer, long minor, ControlContext ctx) {
        if (minor <= 0 || payer.equals(treasuryId)) {
            return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.FAILED_SAFE);
        }
        String holdKey = TradeLogic.idempotencyKey(sessionId, step + "-hold");
        String capKey = TradeLogic.idempotencyKey(sessionId, step + "-cap");
        String relKey = TradeLogic.idempotencyKey(sessionId, step + "-rel");
        return currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(holdKey),
                                new PlayerId(payer.toString()),
                                new PlayerId(treasuryId.toString()),
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                REASON,
                                Optional.empty()))
                .handle((hold, err) -> err == null && ok(hold) ? hold.operationId().orElse(null) : null)
                .thenCompose(
                        op -> {
                            if (op == null) {
                                return CompletableFuture.completedFuture(TaxSplit.TreasuryAttempt.FAILED_SAFE);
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
                                                                        new IdempotencyKey(relKey), op, ctx))
                                                        .handle(
                                                                (rel, err) ->
                                                                        err == null && ok(rel)
                                                                                ? TaxSplit.TreasuryAttempt.FAILED_SAFE
                                                                                : TaxSplit.TreasuryAttempt
                                                                                        .FAILED_HELD);
                                            });
                        });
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
