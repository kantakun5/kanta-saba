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
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            PluginTasks.runSync(plugin, () -> onMainThread.accept(false));
            return;
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            PluginTasks.runSync(plugin, () -> onMainThread.accept(false));
            return;
        }
        ControlContext ctx = status.adoptedContext().get();
        CurrencyService currency = currencyRsp.getProvider();
        String idem = reason + "-" + payer + "-" + idemSuffix;
        currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(payer.toString()),
                                new PlayerId(treasury.toString()),
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                reason,
                                Optional.empty()))
                .thenCompose(
                        hold -> {
                            if (hold == null
                                    || hold.errorCode() != FuguErrorCode.OK
                                    || hold.operationId().isEmpty()) {
                                return CompletableFuture.completedFuture(false);
                            }
                            String capKey = "cap-" + hold.operationId().get().value();
                            return currency
                                    .captureHoldAsync(
                                            new CurrencyService.CaptureRequest(
                                                    new IdempotencyKey(capKey),
                                                    hold.operationId().get(),
                                                    ctx))
                                    .thenApply(
                                            cap ->
                                                    cap != null
                                                            && cap.errorCode() == FuguErrorCode.OK);
                        })
                .whenComplete(
                        (ok, err) ->
                                PluginTasks.runSync(
                                        plugin,
                                        () ->
                                                onMainThread.accept(
                                                        err == null && Boolean.TRUE.equals(ok))));
    }
}
