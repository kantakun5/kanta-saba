package dev.fugu.potions.alchemy;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Optional bridge to FuguCore for the one-time 5,000-coin 23-kind completion reward.
 * Uses a constant-pool-isolated inner class so FuguPotions never throws LinkageError when FuguCore is absent.
 */
public final class AlchemyEconomyBridge {
    private static final String IDEMPOTENCY_PREFIX = "b187_alchemy_complete:";
    private static final long REWARD_COINS = AlchemyRank.COMPLETION_REWARD_COINS;
    private static final long REWARD_MINOR = REWARD_COINS * 100L;
    private static final Set<UUID> IN_FLIGHT = ConcurrentHashMap.newKeySet();

    private AlchemyEconomyBridge() {}

    public static boolean isInFlight(UUID playerId) {
        return playerId != null && IN_FLIGHT.contains(playerId);
    }

    public static boolean grantCompletionReward(
            JavaPlugin plugin,
            UUID playerId,
            String playerName,
            Consumer<Boolean> onConfirmedAnyThread,
            Consumer<Boolean> onGrantedMain,
            Runnable onFailedMain) {
        if (plugin == null || playerId == null) {
            if (onFailedMain != null) {
                onFailedMain.run();
            }
            return false;
        }
        if (!IN_FLIGHT.add(playerId)) {
            return false;
        }
        try {
            return CoreAccessor.grant(
                    plugin, playerId, playerName, onConfirmedAnyThread, onGrantedMain, onFailedMain);
        } catch (LinkageError ex) {
            IN_FLIGHT.remove(playerId);
            plugin.getLogger().log(Level.FINE, "FuguCore unavailable; alchemy completion reward skipped", ex);
            if (onFailedMain != null) {
                onFailedMain.run();
            }
            return false;
        } catch (RuntimeException ex) {
            IN_FLIGHT.remove(playerId);
            plugin.getLogger().log(Level.WARNING, "Alchemy completion reward failed unexpectedly", ex);
            if (onFailedMain != null) {
                onFailedMain.run();
            }
            return false;
        }
    }

    private static final class CoreAccessor {
        private static final dev.fugu.contracts.ids.AccountId UNUSED_SINK =
                new dev.fugu.contracts.ids.AccountId("unused:sink");
        private static final dev.fugu.contracts.ids.CurrencyId FUGU_COIN =
                new dev.fugu.contracts.ids.CurrencyId("fugu_coin");

        private CoreAccessor() {}

        static boolean grant(
                JavaPlugin plugin,
                UUID playerId,
                String playerName,
                Consumer<Boolean> onConfirmedAnyThread,
                Consumer<Boolean> onGrantedMain,
                Runnable onFailedMain) {
            dev.fugu.api.control.ControlPlaneService control = service(dev.fugu.api.control.ControlPlaneService.class);
            dev.fugu.api.currency.CurrencyService currency = service(dev.fugu.api.currency.CurrencyService.class);
            if (control == null || currency == null) {
                IN_FLIGHT.remove(playerId);
                plugin.getLogger().warning("Alchemy completion reward skipped: FuguCore services missing");
                runSafe(onFailedMain);
                return false;
            }
            dev.fugu.api.control.ControlPlaneService.StatusResult status = control.status();
            if (status == null
                    || status.localState() != dev.fugu.contracts.state.CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                IN_FLIGHT.remove(playerId);
                plugin.getLogger().warning("Alchemy completion reward skipped: FuguCore not ACTIVE");
                runSafe(onFailedMain);
                return false;
            }
            dev.fugu.contracts.control.ControlContext ctx = status.adoptedContext().get();
            dev.fugu.contracts.ids.IdempotencyKey key =
                    new dev.fugu.contracts.ids.IdempotencyKey(IDEMPOTENCY_PREFIX + playerId);
            dev.fugu.api.currency.CurrencyService.PostingRequest req =
                    new dev.fugu.api.currency.CurrencyService.PostingRequest(
                            key,
                            new dev.fugu.contracts.ids.PlayerId(playerId.toString()),
                            UNUSED_SINK,
                            dev.fugu.contracts.money.Money.ofMinor(FUGU_COIN, REWARD_MINOR),
                            ctx,
                            "b187_alchemy_complete");
            currency.postSourceRewardAsync(req).whenComplete((result, err) -> {
                try {
                    boolean ok = err == null
                            && result != null
                            && result.errorCode() == dev.fugu.contracts.error.FuguErrorCode.OK;
                    if (!ok) {
                        plugin.getLogger().warning(
                                "Alchemy completion reward failed player="
                                        + playerName
                                        + " code="
                                        + (result == null ? "null" : result.errorCode())
                                        + (err == null ? "" : " err=" + err.getMessage()));
                        dispatchMain(plugin, onFailedMain);
                        return;
                    }
                    boolean replay = result.replay();
                    if (onConfirmedAnyThread != null) {
                        onConfirmedAnyThread.accept(replay);
                    }
                    if (onGrantedMain != null) {
                        dispatchMain(plugin, () -> onGrantedMain.accept(replay));
                    }
                } finally {
                    IN_FLIGHT.remove(playerId);
                }
            });
            return true;
        }

        private static <T> T service(Class<T> type) {
            RegisteredServiceProvider<T> reg = Bukkit.getServicesManager().getRegistration(type);
            return reg == null ? null : reg.getProvider();
        }

        private static void dispatchMain(JavaPlugin plugin, Runnable task) {
            if (task == null) {
                return;
            }
            if (Bukkit.isPrimaryThread()) {
                task.run();
            } else if (plugin.isEnabled()) {
                plugin.getServer().getScheduler().runTask(plugin, task);
            }
        }

        private static void runSafe(Runnable task) {
            if (task != null) {
                task.run();
            }
        }
    }
}
