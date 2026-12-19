package dev.fugu.playerux;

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
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Currency bridge for FuguPlayerUx.
 *
 * <p>All UX charges (RTP, magic mirror, death keep) burn 100% into {@code system:sink} via {@link
 * CurrencyService#postSinkChargeAsync}. Post-charge delivery failures issue a full {@link
 * CurrencyService#postSourceRewardAsync} refund.
 */
public final class EconomyClient {
    static final AccountId UNUSED_SINK = new AccountId("unused:sink");

    private final JavaPlugin plugin;
    private final CurrencyId currencyId;

    public EconomyClient(JavaPlugin plugin) {
        this.plugin = plugin;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
    }

    public Optional<Long> balanceMinor(UUID playerId) {
        Optional<ActiveEco> eco = activeEconomy();
        if (eco.isEmpty() || playerId == null) {
            return Optional.empty();
        }
        try {
            CurrencyService.BalanceResult result =
                    eco.get()
                            .currency()
                            .getBalance(
                                    new CurrencyService.BalanceRequest(
                                            new PlayerId(playerId.toString()),
                                            currencyId,
                                            eco.get().ctx()));
            if (result == null
                    || result.errorCode() != FuguErrorCode.OK
                    || result.balance().isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(result.balance().get().amountMinor());
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "UX balance lookup failed player=" + playerId, ex);
            return Optional.empty();
        }
    }

    /**
     * Charges {@code minor} from {@code payer} to {@code system:sink} (100% burn) and invokes
     * {@code onMainThread} on the server primary thread.
     */
    public void chargeSinkAsync(UUID payer, long minor, String reason, String idemSuffix, Consumer<Boolean> onMainThread) {
        if (payer == null || minor <= 0L || !plugin.isEnabled()) {
            if (plugin.isEnabled()) {
                PluginTasks.runSync(plugin, () -> onMainThread.accept(false));
            }
            return;
        }
        Optional<ActiveEco> eco = activeEconomy();
        if (eco.isEmpty()) {
            if (plugin.isEnabled()) {
                PluginTasks.runSync(plugin, () -> onMainThread.accept(false));
            }
            return;
        }
        ActiveEco active = eco.get();
        String idem = buildIdemKey(reason, payer, idemSuffix);
        postSinkCharge(
                        active.currency(),
                        active.ctx(),
                        currencyId,
                        payer,
                        minor,
                        reason,
                        idem,
                        plugin.getLogger())
                .whenComplete(
                        (ok, err) -> {
                            boolean charged = err == null && Boolean.TRUE.equals(ok);
                            handleChargeCompletion(
                                    plugin.isEnabled(),
                                    charged,
                                    () ->
                                            PluginTasks.runSync(
                                                    plugin, () -> onMainThread.accept(charged)),
                                    () -> {
                                        plugin.getLogger()
                                                .warning(
                                                        "UX sink charge completed while plugin disabled; issuing shutdown refund player="
                                                                + payer
                                                                + " minor="
                                                                + minor
                                                                + " reason="
                                                                + reason);
                                        postSourceReward(
                                                active.currency(),
                                                active.ctx(),
                                                currencyId,
                                                payer,
                                                minor,
                                                reason + "_shutdown_refund",
                                                "shutdown-refund-" + idem,
                                                plugin.getLogger());
                                    });
                        });
    }

    enum CostPolicy {
        NEGATIVE_INVALID,
        FREE,
        PAID
    }

    static CostPolicy classifyCost(long costMinor) {
        if (costMinor < 0L) {
            return CostPolicy.NEGATIVE_INVALID;
        }
        if (costMinor == 0L) {
            return CostPolicy.FREE;
        }
        return CostPolicy.PAID;
    }

    static void handleChargeCompletion(
            boolean pluginEnabled,
            boolean chargeSuccess,
            Runnable syncDelivery,
            Runnable shutdownRefund) {
        if (pluginEnabled) {
            syncDelivery.run();
            return;
        }
        if (chargeSuccess && shutdownRefund != null) {
            shutdownRefund.run();
        }
    }

    /**
     * Legacy entry point kept source-compatible; routes to 100% SINK ({@code unusedTreasury} is
     * ignored).
     */
    public void chargeAsync(
            UUID payer,
            UUID unusedTreasury,
            long minor,
            String reason,
            String idemSuffix,
            Consumer<Boolean> onMainThread) {
        chargeSinkAsync(payer, minor, reason, idemSuffix, onMainThread);
    }

    /**
     * Issues a full SOURCE refund after a SINK charge succeeded but service delivery failed
     * (disconnect, combat, death, unsafe destination, expired escrow, etc.).
     */
    public CompletableFuture<Boolean> refundSinkAsync(
            UUID playerId, long minor, String reason, String idemSuffix) {
        if (playerId == null || minor <= 0L) {
            return CompletableFuture.completedFuture(false);
        }
        Optional<ActiveEco> eco = activeEconomy();
        if (eco.isEmpty()) {
            plugin.getLogger()
                    .warning(
                            "UX refund skipped (economy unavailable/inactive) player="
                                    + playerId
                                    + " minor="
                                    + minor
                                    + " reason="
                                    + reason);
            return CompletableFuture.completedFuture(false);
        }
        String idem = buildIdemKey(reason, playerId, idemSuffix);
        return postSourceReward(
                eco.get().currency(),
                eco.get().ctx(),
                currencyId,
                playerId,
                minor,
                reason,
                idem,
                plugin.getLogger());
    }

    static CompletableFuture<Boolean> postSinkCharge(
            CurrencyService currency,
            ControlContext ctx,
            CurrencyId currencyId,
            UUID payer,
            long minor,
            String reason,
            String idemKey,
            Logger logger) {
        if (currency == null || ctx == null || currencyId == null || payer == null || minor <= 0L) {
            return CompletableFuture.completedFuture(false);
        }
        String safeReason = sanitizeSegment(reason, "ux_charge");
        String safeIdem = sanitizeSegment(idemKey, safeReason + "-" + payer + "-" + UUID.randomUUID());
        try {
            return currency
                    .postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(safeIdem),
                                    new PlayerId(payer.toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, minor),
                                    ctx,
                                    safeReason))
                    .handle(
                            (res, err) -> {
                                if (err != null) {
                                    if (logger != null) {
                                        logger.log(
                                                Level.WARNING,
                                                "UX sink charge failed player="
                                                        + payer
                                                        + " minor="
                                                        + minor
                                                        + " reason="
                                                        + safeReason,
                                                err);
                                    }
                                    return false;
                                }
                                return res != null && res.errorCode() == FuguErrorCode.OK;
                            });
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(
                        Level.WARNING,
                        "UX sink charge threw synchronously player="
                                + payer
                                + " minor="
                                + minor
                                + " reason="
                                + safeReason,
                        ex);
            }
            return CompletableFuture.completedFuture(false);
        }
    }

    static CompletableFuture<Boolean> postSourceReward(
            CurrencyService currency,
            ControlContext ctx,
            CurrencyId currencyId,
            UUID playerId,
            long minor,
            String reason,
            String idemKey,
            Logger logger) {
        if (currency == null || ctx == null || currencyId == null || playerId == null || minor <= 0L) {
            if (logger != null) {
                logger.warning(
                        "UX refund rejected due to invalid state/args player="
                                + playerId
                                + " minor="
                                + minor
                                + " reason="
                                + reason);
            }
            return CompletableFuture.completedFuture(false);
        }
        String safeReason = sanitizeSegment(reason, "ux_refund");
        String safeIdem = sanitizeSegment(idemKey, safeReason + "-" + playerId + "-" + UUID.randomUUID());
        try {
            return currency
                    .postSourceRewardAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(safeIdem),
                                    new PlayerId(playerId.toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, minor),
                                    ctx,
                                    safeReason))
                    .handle(
                            (res, err) -> {
                                if (err != null) {
                                    if (logger != null) {
                                        logger.log(
                                                Level.WARNING,
                                                "UX refund failed player="
                                                        + playerId
                                                        + " minor="
                                                        + minor
                                                        + " reason="
                                                        + safeReason,
                                                err);
                                    }
                                    return false;
                                }
                                if (res == null || res.errorCode() != FuguErrorCode.OK) {
                                    if (logger != null) {
                                        logger.warning(
                                                "UX refund rejected player="
                                                        + playerId
                                                        + " minor="
                                                        + minor
                                                        + " reason="
                                                        + safeReason
                                                        + " code="
                                                        + (res == null ? "null" : res.errorCode()));
                                    }
                                    return false;
                                }
                                return true;
                            });
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(
                        Level.WARNING,
                        "UX refund threw synchronously player="
                                + playerId
                                + " minor="
                                + minor
                                + " reason="
                                + safeReason,
                        ex);
            }
            return CompletableFuture.completedFuture(false);
        }
    }

    /**
     * Safe hold+capture helper that always releases the hold if {@code captureHoldAsync} fails,
     * returns non-OK, or throws, preventing permanent fund locks.
     */
    static CompletableFuture<Boolean> holdAndCaptureSafe(
            CurrencyService currency,
            ControlContext ctx,
            CurrencyId currencyId,
            UUID payer,
            UUID payee,
            long minor,
            String reason,
            String idemKey,
            Logger logger) {
        if (currency == null
                || ctx == null
                || currencyId == null
                || payer == null
                || payee == null
                || minor <= 0L) {
            return CompletableFuture.completedFuture(false);
        }
        String safeReason = sanitizeSegment(reason, "ux_hold");
        String safeIdem = sanitizeSegment(idemKey, safeReason + "-" + payer + "-" + UUID.randomUUID());
        try {
            return currency
                    .holdFundsAsync(
                            new CurrencyService.HoldRequest(
                                    new IdempotencyKey(safeIdem),
                                    new PlayerId(payer.toString()),
                                    new PlayerId(payee.toString()),
                                    Money.ofMinor(currencyId, minor),
                                    ctx,
                                    safeReason,
                                    Optional.empty()))
                    .handle((hold, holdErr) -> holdErr == null ? hold : null)
                    .thenCompose(
                            hold -> {
                                if (hold == null
                                        || hold.errorCode() != FuguErrorCode.OK
                                        || hold.operationId().isEmpty()) {
                                    return CompletableFuture.completedFuture(false);
                                }
                                OperationId opId = hold.operationId().get();
                                return captureWithReleaseFallback(currency, ctx, opId, logger);
                            });
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "holdFundsAsync threw synchronously idem=" + safeIdem, ex);
            }
            return CompletableFuture.completedFuture(false);
        }
    }

    private static CompletableFuture<Boolean> captureWithReleaseFallback(
            CurrencyService currency, ControlContext ctx, OperationId opId, Logger logger) {
        CompletableFuture<CurrencyService.PostingResult> captureFuture;
        try {
            captureFuture =
                    currency.captureHoldAsync(
                            new CurrencyService.CaptureRequest(
                                    new IdempotencyKey("cap-" + opId.value()), opId, ctx));
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "captureHoldAsync threw synchronously op=" + opId.value(), ex);
            }
            return releaseHoldSafe(currency, ctx, opId, logger).thenApply(ignored -> false);
        }
        if (captureFuture == null) {
            return releaseHoldSafe(currency, ctx, opId, logger).thenApply(ignored -> false);
        }
        return captureFuture
                .handle(
                        (cap, capErr) ->
                                capErr == null && cap != null && cap.errorCode() == FuguErrorCode.OK)
                .thenCompose(
                        captured -> {
                            if (Boolean.TRUE.equals(captured)) {
                                return CompletableFuture.completedFuture(true);
                            }
                            return releaseHoldSafe(currency, ctx, opId, logger).thenApply(ignored -> false);
                        });
    }

    private static CompletableFuture<Boolean> releaseHoldSafe(
            CurrencyService currency, ControlContext ctx, OperationId opId, Logger logger) {
        try {
            CompletableFuture<CurrencyService.PostingResult> relFuture =
                    currency.releaseHoldAsync(
                            new CurrencyService.ReleaseRequest(
                                    new IdempotencyKey("rel-" + opId.value()), opId, ctx));
            if (relFuture == null) {
                if (logger != null) {
                    logger.warning("releaseHoldAsync returned null op=" + opId.value());
                }
                return CompletableFuture.completedFuture(false);
            }
            return relFuture.handle(
                    (rel, relErr) -> {
                        boolean ok = relErr == null && rel != null && rel.errorCode() == FuguErrorCode.OK;
                        if (!ok && logger != null) {
                            logger.log(
                                    Level.WARNING,
                                    "releaseHoldAsync failed op="
                                            + opId.value()
                                            + " code="
                                            + (rel == null ? "null" : rel.errorCode()),
                                    relErr);
                        }
                        return ok;
                    });
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "releaseHoldAsync threw synchronously op=" + opId.value(), ex);
            }
            return CompletableFuture.completedFuture(false);
        }
    }

    static String buildIdemKey(String reason, UUID playerId, String suffix) {
        String r = sanitizeSegment(reason, "ux");
        String p = playerId == null ? "unknown" : playerId.toString();
        String s = sanitizeSegment(suffix, String.valueOf(System.nanoTime()));
        return r + "-" + p + "-" + s;
    }

    private static String sanitizeSegment(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    /**
     * Active Core control context (same gate as {@link #activeEconomy()}: CurrencyService and
     * ControlPlaneService registered, status OK + ACTIVE + adopted context present). Exposed
     * for the B-239 onboarding reward, which submits through OperationService with this context.
     */
    public Optional<ControlContext> activeControlContext() {
        return activeEconomy().map(ActiveEco::ctx);
    }

    private Optional<ActiveEco> activeEconomy() {
        if (Bukkit.getServer() == null) {
            return Optional.empty();
        }
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            return Optional.empty();
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new ActiveEco(currencyRsp.getProvider(), status.adoptedContext().get()));
    }

    private record ActiveEco(CurrencyService currency, ControlContext ctx) {}
}
