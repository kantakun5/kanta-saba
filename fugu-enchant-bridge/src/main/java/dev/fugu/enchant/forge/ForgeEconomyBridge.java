package dev.fugu.enchant.forge;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 100% SINK currency bridge for Enchant Forge using {@link CurrencyService#postSinkChargeAsync}.
 * Issues an automatic {@link CurrencyService#postSourceRewardAsync} full refund if the forge
 * cannot complete cleanly after charge (item mismatch, disconnect before lock, or plugin disable).
 */
public final class ForgeEconomyBridge {
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    private static final String DEFAULT_CURRENCY = "fugu_coin";

    public enum ChargeOutcome {
        CHARGED,
        INSUFFICIENT_FUNDS,
        CORE_INACTIVE,
        FAILED
    }

    public record BalanceSnapshot(long balanceMinor, int scale, boolean available) {
        public static final BalanceSnapshot UNAVAILABLE = new BalanceSnapshot(0L, 2, false);
    }

    private final JavaPlugin plugin;
    private final CurrencyId currencyId;
    private volatile int lastKnownScale = 2;
    private final Set<PendingDelivery> pendingDeliveries = ConcurrentHashMap.newKeySet();

    private record PendingDelivery(
            ActiveEco active,
            UUID payer,
            long minor,
            int scale,
            String refundIdem,
            AtomicBoolean claimed) {}

    public ForgeEconomyBridge(JavaPlugin plugin) {
        this(plugin, DEFAULT_CURRENCY);
    }

    public ForgeEconomyBridge(JavaPlugin plugin, String currencyIdRaw) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        String id = (currencyIdRaw == null || currencyIdRaw.isBlank()) ? DEFAULT_CURRENCY : currencyIdRaw.trim();
        this.currencyId = new CurrencyId(id);
    }

    public int lastKnownScale() {
        return lastKnownScale;
    }

    /** Runs balance lookup off the server main thread and calls {@code onMainThread} with the result. */
    public void queryBalanceAsync(UUID playerId, Consumer<BalanceSnapshot> onMainThread) {
        if (!plugin.isEnabled() || playerId == null || onMainThread == null) {
            return;
        }
        Optional<ActiveEco> eco = activeEconomy();
        if (eco.isEmpty()) {
            runSync(() -> onMainThread.accept(BalanceSnapshot.UNAVAILABLE));
            return;
        }
        ActiveEco active = eco.get();
        Bukkit.getScheduler()
                .runTaskAsynchronously(
                        plugin,
                        () -> {
                            BalanceSnapshot snap = queryBalanceSyncInternal(active, playerId);
                            runSync(() -> onMainThread.accept(snap));
                        });
    }

    private BalanceSnapshot queryBalanceSyncInternal(ActiveEco active, UUID playerId) {
        try {
            CurrencyService.BalanceResult res =
                    active.currency()
                            .getBalance(
                                    new CurrencyService.BalanceRequest(
                                            new PlayerId(playerId.toString()),
                                            currencyId,
                                            active.ctx()));
            if (res == null || res.errorCode() != FuguErrorCode.OK || res.balance().isEmpty()) {
                return BalanceSnapshot.UNAVAILABLE;
            }
            Money m = res.balance().get();
            int scale = this.lastKnownScale;
            return new BalanceSnapshot(m.amountMinor(), scale, true);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Forge balance lookup failed player=" + playerId, ex);
            return BalanceSnapshot.UNAVAILABLE;
        }
    }

    public void chargeSinkAsync(
            UUID payer,
            long minor,
            int scale,
            String idemSuffix,
            Consumer<ChargeOutcome> onMainThread) {
        if (!plugin.isEnabled()) {
            return;
        }
        if (payer == null || minor <= 0L) {
            runSync(() -> onMainThread.accept(ChargeOutcome.FAILED));
            return;
        }
        Optional<ActiveEco> eco = activeEconomy();
        if (eco.isEmpty()) {
            runSync(() -> onMainThread.accept(ChargeOutcome.CORE_INACTIVE));
            return;
        }
        ActiveEco active = eco.get();
        int safeScale = Math.max(0, Math.min(4, scale));
        String idem = "enchant-forge:" + payer + ":" + idemSuffix;
        CurrencyService.PostingRequest req =
                new CurrencyService.PostingRequest(
                        new IdempotencyKey(idem),
                        new PlayerId(payer.toString()),
                        UNUSED_SINK,
                        Money.ofMinor(currencyId, minor),
                        active.ctx(),
                        "enchant_forge_sink");
        CompletableFuture<CurrencyService.PostingResult> fut;
        try {
            fut = active.currency().postSinkChargeAsync(req);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Forge sink charge launch failed", ex);
            runSync(() -> onMainThread.accept(ChargeOutcome.FAILED));
            return;
        }
        if (fut == null) {
            runSync(() -> onMainThread.accept(ChargeOutcome.FAILED));
            return;
        }
        fut.whenComplete(
                (res, err) -> {
                    ChargeOutcome outcome = classifyCharge(res, err);
                    String shutdownRefundKey = "shutdown-" + idem;
                    if (!plugin.isEnabled()) {
                        if (outcome == ChargeOutcome.CHARGED) {
                            issueRefundImmediate(active, payer, minor, safeScale, shutdownRefundKey);
                        }
                        return;
                    }
                    PendingDelivery delivery =
                            outcome == ChargeOutcome.CHARGED
                                    ? new PendingDelivery(
                                            active, payer, minor, safeScale, shutdownRefundKey, new AtomicBoolean(false))
                                    : null;
                    if (delivery != null) {
                        pendingDeliveries.add(delivery);
                    }
                    try {
                        Bukkit.getScheduler()
                                .runTask(
                                        plugin,
                                        () -> {
                                            if (delivery != null) {
                                                pendingDeliveries.remove(delivery);
                                                if (!delivery.claimed().compareAndSet(false, true)) {
                                                    return;
                                                }
                                            }
                                            onMainThread.accept(outcome);
                                        });
                    } catch (IllegalPluginAccessException ex) {
                        if (delivery != null) {
                            pendingDeliveries.remove(delivery);
                            if (delivery.claimed().compareAndSet(false, true)) {
                                issueRefundImmediate(active, payer, minor, safeScale, shutdownRefundKey);
                            }
                        }
                    }
                });
    }

    /** Refunds any already-charged callbacks still sitting in the Bukkit task queue on shutdown. */
    public void shutdown() {
        List<PendingDelivery> stranded = new ArrayList<>(pendingDeliveries);
        pendingDeliveries.clear();
        for (PendingDelivery d : stranded) {
            if (d.claimed().compareAndSet(false, true)) {
                issueRefundImmediate(d.active(), d.payer(), d.minor(), d.scale(), d.refundIdem());
            }
        }
    }

    public void refundAsync(UUID payer, long minor, int scale, String idemSuffix) {
        if (payer == null || minor <= 0L) {
            return;
        }
        Optional<ActiveEco> eco = activeEconomy();
        if (eco.isEmpty()) {
            plugin.getLogger()
                    .warning("Forge refund skipped: Core inactive player=" + payer + " minor=" + minor);
            return;
        }
        int safeScale = Math.max(0, Math.min(4, scale));
        issueRefundImmediate(eco.get(), payer, minor, safeScale, "enchant-forge-refund:" + payer + ":" + idemSuffix);
    }

    private void issueRefundImmediate(
            ActiveEco active, UUID payer, long minor, int scale, String idemKey) {
        try {
            CurrencyService.PostingRequest req =
                    new CurrencyService.PostingRequest(
                            new IdempotencyKey(idemKey),
                            new PlayerId(payer.toString()),
                            UNUSED_SINK,
                            Money.ofMinor(currencyId, minor),
                            active.ctx(),
                            "enchant_forge_refund");
            active.currency()
                    .postSourceRewardAsync(req)
                    .whenComplete(
                            (res, err) -> {
                                if (err != null || res == null || res.errorCode() != FuguErrorCode.OK) {
                                    plugin.getLogger()
                                            .warning(
                                                    "Forge refund failed player="
                                                            + payer
                                                            + " minor="
                                                            + minor
                                                            + " err="
                                                            + (err != null ? err.getMessage() : res));
                                }
                            });
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Forge refund launch failed player=" + payer, ex);
        }
    }

    private static ChargeOutcome classifyCharge(CurrencyService.PostingResult res, Throwable err) {
        if (err != null || res == null) {
            return ChargeOutcome.FAILED;
        }
        if (res.errorCode() == FuguErrorCode.OK) {
            return res.replay() ? ChargeOutcome.FAILED : ChargeOutcome.CHARGED;
        }
        if (res.errorCode() == FuguErrorCode.VALIDATION_FAILED) {
            return ChargeOutcome.INSUFFICIENT_FUNDS;
        }
        if (res.errorCode() == FuguErrorCode.MAINTENANCE_REQUIRED
                || res.errorCode() == FuguErrorCode.STALE_CONTROL_EPOCH
                || res.errorCode() == FuguErrorCode.ADMISSION_REJECTED) {
            return ChargeOutcome.CORE_INACTIVE;
        }
        return ChargeOutcome.FAILED;
    }

    private Optional<ActiveEco> activeEconomy() {
        if (Bukkit.getServer() == null) {
            return Optional.empty();
        }
        RegisteredServiceProvider<CurrencyService> curReg =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> ctrlReg =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (curReg == null || ctrlReg == null) {
            return Optional.empty();
        }
        ControlPlaneService ctrl = ctrlReg.getProvider();
        CurrencyService cur = curReg.getProvider();
        if (ctrl == null || cur == null) {
            return Optional.empty();
        }
        ControlPlaneService.StatusResult status = ctrl.status();
        if (status == null
                || status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new ActiveEco(cur, status.adoptedContext().get()));
    }

    private void runSync(Runnable r) {
        if (!plugin.isEnabled()) {
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, r);
        } catch (IllegalPluginAccessException ignored) {
            // plugin disabling
        }
    }

    private record ActiveEco(CurrencyService currency, ControlContext ctx) {}
}
