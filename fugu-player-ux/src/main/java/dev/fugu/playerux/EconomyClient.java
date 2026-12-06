package dev.fugu.playerux;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/** Charge player → treasury via hold+capture. */
public final class EconomyClient {
    /** Tri-state charge result so callers never treat unknown/ambiguous outcomes as uncharged. */
    public enum ChargeOutcome {
        CHARGED,
        DEFINITELY_REJECTED,
        OUTCOME_UNKNOWN
    }

    private final JavaPlugin plugin;
    private final CurrencyId currencyId;

    public EconomyClient(JavaPlugin plugin) {
        this.plugin = plugin;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
    }

    public Optional<Long> balanceMinor(UUID playerId) {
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
        CurrencyService.BalanceResult result =
                currencyRsp
                        .getProvider()
                        .getBalance(
                                new CurrencyService.BalanceRequest(
                                        new PlayerId(playerId.toString()),
                                        currencyId,
                                        status.adoptedContext().get()));
        if (result.errorCode() != FuguErrorCode.OK || result.balance().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(result.balance().get().amountMinor());
    }

    public void chargeAsync(
            UUID payer,
            UUID treasury,
            long minor,
            String reason,
            String idemSuffix,
            Consumer<Boolean> onMainThread) {
        chargeWithOutcomeAsync(
                payer,
                treasury,
                minor,
                reason,
                idemSuffix,
                outcome -> {
                    if (onMainThread != null) {
                        onMainThread.accept(outcome == ChargeOutcome.CHARGED);
                    }
                });
    }

    /**
     * Executes hold+capture and classifies the result into {@link ChargeOutcome} fail-closed:
     * only explicit pre-hold rejections yield {@link ChargeOutcome#DEFINITELY_REJECTED}, whereas
     * Core unavailability, exceptions, timeouts, and any post-hold non-OK capture outcome yield
     * {@link ChargeOutcome#OUTCOME_UNKNOWN}.
     */
    public void chargeWithOutcomeAsync(
            UUID playerId,
            UUID toUuid,
            long minor,
            String reason,
            String idem,
            Consumer<ChargeOutcome> callback) {
        if (playerId == null || toUuid == null || minor <= 0L || idem == null || idem.isBlank()) {
            if (callback != null) {
                PluginTasks.runSync(plugin, () -> callback.accept(ChargeOutcome.DEFINITELY_REJECTED));
            }
            return;
        }
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            if (callback != null) {
                PluginTasks.runSync(plugin, () -> callback.accept(ChargeOutcome.OUTCOME_UNKNOWN));
            }
            return;
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            if (callback != null) {
                PluginTasks.runSync(plugin, () -> callback.accept(ChargeOutcome.OUTCOME_UNKNOWN));
            }
            return;
        }
        ControlContext ctx = status.adoptedContext().get();
        CurrencyService currency = currencyRsp.getProvider();
        String fullIdem = reason + "-" + playerId + "-" + idem;
        try {
            currency
                    .holdFundsAsync(
                            new CurrencyService.HoldRequest(
                                    new IdempotencyKey(fullIdem),
                                    new PlayerId(playerId.toString()),
                                    new PlayerId(toUuid.toString()),
                                    Money.ofMinor(currencyId, minor),
                                    ctx,
                                    reason,
                                    Optional.empty()))
                    .thenCompose(
                            hold -> {
                                if (hold == null) {
                                    return CompletableFuture.completedFuture(ChargeOutcome.OUTCOME_UNKNOWN);
                                }
                                if (hold.errorCode() != FuguErrorCode.OK || hold.operationId().isEmpty()) {
                                    return CompletableFuture.completedFuture(
                                            isDefiniteHoldRejection(hold.errorCode())
                                                    ? ChargeOutcome.DEFINITELY_REJECTED
                                                    : ChargeOutcome.OUTCOME_UNKNOWN);
                                }
                                String capKey = "cap-" + hold.operationId().get().value();
                                return currency
                                        .captureHoldAsync(
                                                new CurrencyService.CaptureRequest(
                                                        new IdempotencyKey(capKey),
                                                        hold.operationId().get(),
                                                        ctx))
                                        .handle(
                                                (cap, capErr) ->
                                                        capErr == null
                                                                        && cap != null
                                                                        && cap.errorCode() == FuguErrorCode.OK
                                                                ? ChargeOutcome.CHARGED
                                                                : ChargeOutcome.OUTCOME_UNKNOWN);
                            })
                    .whenComplete(
                            (outcome, err) -> {
                                ChargeOutcome resolved =
                                        (err != null || outcome == null)
                                                ? ChargeOutcome.OUTCOME_UNKNOWN
                                                : outcome;
                                if (callback != null) {
                                    PluginTasks.runSync(plugin, () -> callback.accept(resolved));
                                }
                            });
        } catch (RuntimeException ex) {
            if (callback != null) {
                PluginTasks.runSync(plugin, () -> callback.accept(ChargeOutcome.OUTCOME_UNKNOWN));
            }
        }
    }

    private static boolean isDefiniteHoldRejection(FuguErrorCode code) {
        return code == FuguErrorCode.VALIDATION_FAILED
                || code == FuguErrorCode.INVALID_ARGUMENT
                || code == FuguErrorCode.UNAUTHENTICATED
                || code == FuguErrorCode.PERMISSION_DENIED
                || code == FuguErrorCode.NOT_FOUND
                || code == FuguErrorCode.IDEMPOTENCY_CONFLICT
                || code == FuguErrorCode.PREFLIGHT_FAILED;
    }

    /** Best-effort idempotent refund treasury -> recipient when a paid action is aborted/cancelled. */
    public void refundAsync(
            UUID recipient, UUID treasury, long minor, String reason, String idemSuffix) {
        refundAsync(recipient, treasury, minor, reason, idemSuffix, null);
    }

    /**
     * Idempotent refund treasury -> recipient with completion callback on the main thread
     * ({@code true} only when Core returned {@link FuguErrorCode#OK}).
     */
    public void refundAsync(
            UUID recipient,
            UUID treasury,
            long minor,
            String reason,
            String idemSuffix,
            Consumer<Boolean> onMainThread) {
        refundWithOutcomeAsync(recipient, treasury, minor, reason, idemSuffix, onMainThread);
    }

    /**
     * Executes an idempotent refund {@code treasury -> playerId} and delivers {@code true} to
     * {@code callback} on the main thread ONLY when Core confirmed {@link FuguErrorCode#OK}.
     */
    public void refundWithOutcomeAsync(
            UUID playerId,
            UUID treasuryUuid,
            long amountMinor,
            String reason,
            String idem,
            Consumer<Boolean> callback) {
        if (playerId == null || treasuryUuid == null || idem == null || idem.isBlank()) {
            if (callback != null) {
                PluginTasks.runSync(plugin, () -> callback.accept(false));
            }
            return;
        }
        if (amountMinor <= 0L) {
            if (callback != null) {
                PluginTasks.runSync(plugin, () -> callback.accept(true));
            }
            return;
        }
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            plugin.getLogger()
                    .warning("refund skipped (core unavailable): " + reason + " player=" + playerId);
            if (callback != null) {
                PluginTasks.runSync(plugin, () -> callback.accept(false));
            }
            return;
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            plugin.getLogger()
                    .warning("refund skipped (core inactive): " + reason + " player=" + playerId);
            if (callback != null) {
                PluginTasks.runSync(plugin, () -> callback.accept(false));
            }
            return;
        }
        ControlContext ctx = status.adoptedContext().get();
        CurrencyService currency = currencyRsp.getProvider();
        String fullIdem = "refund-" + reason + "-" + playerId + "-" + idem;
        try {
            currency
                    .transferAsync(
                            new CurrencyService.TransferRequest(
                                    new IdempotencyKey(fullIdem),
                                    new PlayerId(treasuryUuid.toString()),
                                    new PlayerId(playerId.toString()),
                                    Money.ofMinor(currencyId, amountMinor),
                                    ctx,
                                    reason + "_refund"))
                    .whenComplete(
                            (res, err) -> {
                                boolean ok =
                                        err == null
                                                && res != null
                                                && res.errorCode() == FuguErrorCode.OK;
                                if (!ok) {
                                    plugin.getLogger()
                                            .warning(
                                                    "refund failed: "
                                                            + fullIdem
                                                            + " err="
                                                            + (err != null
                                                                    ? err.getMessage()
                                                                    : res == null
                                                                            ? "null"
                                                                            : res.errorCode()));
                                }
                                if (callback != null) {
                                    PluginTasks.runSync(plugin, () -> callback.accept(ok));
                                }
                            });
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("refund exception: " + fullIdem + " err=" + ex.getMessage());
            if (callback != null) {
                PluginTasks.runSync(plugin, () -> callback.accept(false));
            }
        }
    }
}
