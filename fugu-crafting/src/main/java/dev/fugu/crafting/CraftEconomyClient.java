package dev.fugu.crafting;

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
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Currency bridge for FuguCrafting rerolls.
 *
 * <p>All reroll charges burn 100% into {@code system:sink} via {@link
 * CurrencyService#postSinkChargeAsync}. Post-charge delivery failures or concurrent plugin disables
 * issue a full {@link CurrencyService#postSourceRewardAsync} refund.
 */
public final class CraftEconomyClient implements CraftEconomy {
    static final AccountId UNUSED_SINK = new AccountId("unused:sink");

    public enum ChargeOutcome {
        CHARGED,
        INSUFFICIENT_FUNDS,
        CORE_INACTIVE,
        FAILED
    }

    private final JavaPlugin plugin;
    private final CurrencyId currencyId;

    public CraftEconomyClient(JavaPlugin plugin, RerollConfig config) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        RerollConfig effectiveConfig = config == null ? RerollConfig.defaults() : config;
        this.currencyId = new CurrencyId(effectiveConfig.currencyId());
    }

    @Override
    public boolean isAvailable() {
        return activeEconomy().isPresent();
    }

    @Override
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
            if (result == null || result.errorCode() != FuguErrorCode.OK || result.balance().isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(result.balance().get().amountMinor());
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Crafting balance lookup failed player=" + playerId, ex);
            return Optional.empty();
        }
    }

    /**
     * Charges {@code minor} from {@code payer} to {@code system:sink} (100% burn) and invokes
     * {@code onMainThread} on the server primary thread.
     */
    @Override
    public void chargeSinkAsync(
            UUID payer,
            long minor,
            String reason,
            String idemSuffix,
            Consumer<ChargeOutcome> onMainThread) {
        if (!plugin.isEnabled()) {
            return;
        }
        if (payer == null || minor <= 0L) {
            if (onMainThread != null) {
                runSync(plugin, () -> onMainThread.accept(ChargeOutcome.FAILED));
            }
            return;
        }
        Optional<ActiveEco> eco = activeEconomy();
        if (eco.isEmpty()) {
            if (onMainThread != null) {
                runSync(plugin, () -> onMainThread.accept(ChargeOutcome.CORE_INACTIVE));
            }
            return;
        }
        ActiveEco active = eco.get();
        String idem = buildIdemKey(reason, payer, idemSuffix);
        Runnable shutdownRefund =
                () -> {
                    plugin.getLogger()
                            .warning(
                                    "Crafting sink charge completed while plugin disabled; issuing shutdown refund player="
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
                };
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
                        (outcome, err) -> {
                            ChargeOutcome effective =
                                    (err != null || outcome == null) ? ChargeOutcome.FAILED : outcome;
                            handleChargeCompletion(
                                    plugin.isEnabled(),
                                    effective,
                                    () -> {
                                        if (onMainThread == null) {
                                            return;
                                        }
                                        boolean delivered =
                                                runSync(plugin, () -> onMainThread.accept(effective));
                                        if (!delivered && effective == ChargeOutcome.CHARGED) {
                                            shutdownRefund.run();
                                        }
                                    },
                                    shutdownRefund);
                        });
    }

    /** Issues a full SOURCE refund after a SINK charge succeeded but item delivery failed. */
    @Override
    public CompletableFuture<Boolean> refundSinkAsync(
            UUID playerId, long minor, String reason, String idemSuffix) {
        if (playerId == null || minor <= 0L) {
            return CompletableFuture.completedFuture(false);
        }
        Optional<ActiveEco> eco = activeEconomy();
        if (eco.isEmpty()) {
            plugin.getLogger()
                    .warning(
                            "Crafting refund skipped (economy unavailable/inactive) player="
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

    static ChargeOutcome classifyResult(CurrencyService.PostingResult res) {
        if (res == null || res.errorCode() == null) {
            return ChargeOutcome.FAILED;
        }
        return switch (res.errorCode()) {
            case OK -> ChargeOutcome.CHARGED;
            case VALIDATION_FAILED -> ChargeOutcome.INSUFFICIENT_FUNDS;
            case MAINTENANCE_REQUIRED, STALE_CONTROL_EPOCH, ADMISSION_REJECTED ->
                    ChargeOutcome.CORE_INACTIVE;
            default -> ChargeOutcome.FAILED;
        };
    }

    static CompletableFuture<ChargeOutcome> postSinkCharge(
            CurrencyService currency,
            ControlContext ctx,
            CurrencyId currencyId,
            UUID payer,
            long minor,
            String reason,
            String idemKey,
            Logger logger) {
        if (currency == null || ctx == null || currencyId == null || payer == null || minor <= 0L) {
            return CompletableFuture.completedFuture(ChargeOutcome.FAILED);
        }
        String safeReason = sanitizeSegment(reason, "craft_reroll");
        String safeIdem = sanitizeSegment(idemKey, safeReason + "-" + payer + "-" + UUID.randomUUID());
        try {
            CompletableFuture<CurrencyService.PostingResult> future =
                    currency.postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(safeIdem),
                                    new PlayerId(payer.toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, minor),
                                    ctx,
                                    safeReason));
            if (future == null) {
                return CompletableFuture.completedFuture(ChargeOutcome.FAILED);
            }
            return future.handle(
                    (res, err) -> {
                        if (err != null) {
                            if (logger != null) {
                                logger.log(
                                        Level.WARNING,
                                        "Crafting sink charge failed player="
                                                + payer
                                                + " minor="
                                                + minor
                                                + " reason="
                                                + safeReason,
                                        err);
                            }
                            return ChargeOutcome.FAILED;
                        }
                        return classifyResult(res);
                    });
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(
                        Level.WARNING,
                        "Crafting sink charge threw synchronously player="
                                + payer
                                + " minor="
                                + minor
                                + " reason="
                                + safeReason,
                        ex);
            }
            return CompletableFuture.completedFuture(ChargeOutcome.FAILED);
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
                        "Crafting refund rejected due to invalid state/args player="
                                + playerId
                                + " minor="
                                + minor
                                + " reason="
                                + reason);
            }
            return CompletableFuture.completedFuture(false);
        }
        String safeReason = sanitizeSegment(reason, "craft_reroll_refund");
        String safeIdem = sanitizeSegment(idemKey, safeReason + "-" + playerId + "-" + UUID.randomUUID());
        try {
            CompletableFuture<CurrencyService.PostingResult> future =
                    currency.postSourceRewardAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(safeIdem),
                                    new PlayerId(playerId.toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, minor),
                                    ctx,
                                    safeReason));
            if (future == null) {
                return CompletableFuture.completedFuture(false);
            }
            return future.handle(
                    (res, err) -> {
                        if (err != null) {
                            if (logger != null) {
                                logger.log(
                                        Level.WARNING,
                                        "Crafting refund failed player="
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
                                        "Crafting refund rejected player="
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
                        "Crafting refund threw synchronously player="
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

    static void handleChargeCompletion(
            boolean pluginEnabled,
            ChargeOutcome outcome,
            Runnable syncDelivery,
            Runnable shutdownRefund) {
        if (pluginEnabled) {
            if (syncDelivery != null) {
                syncDelivery.run();
            }
            return;
        }
        if (outcome == ChargeOutcome.CHARGED && shutdownRefund != null) {
            shutdownRefund.run();
        }
    }

    static String buildIdemKey(String reason, UUID playerId, String suffix) {
        String r = sanitizeSegment(reason, "craft_reroll");
        String p = playerId == null ? "unknown" : playerId.toString();
        String s = sanitizeSegment(suffix, String.valueOf(System.nanoTime()));
        return r + "-" + p + "-" + s;
    }

    private static String sanitizeSegment(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String cleaned = value.trim().replaceAll("[^a-zA-Z0-9._-]", "_");
        return cleaned.isBlank() ? fallback : cleaned;
    }

    private static boolean runSync(JavaPlugin plugin, Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return true;
        }
        if (!plugin.isEnabled()) {
            return false;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
            return true;
        } catch (IllegalPluginAccessException ex) {
            return false;
        }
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
        if (status == null
                || status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new ActiveEco(currencyRsp.getProvider(), status.adoptedContext().get()));
    }

    private record ActiveEco(CurrencyService currency, ControlContext ctx) {}
}
