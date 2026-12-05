package dev.fugu.combat;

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
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/** Grants combat coins asynchronously through Core, including offline participants. */
public final class CombatRewards {
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    private final JavaPlugin plugin;
    private final Logger logger;
    private final CombatConfig config;

    public CombatRewards(Logger logger, CombatConfig config) {
        this(null, logger, config);
    }

    public CombatRewards(JavaPlugin plugin, Logger logger, CombatConfig config) {
        this.plugin = plugin;
        this.logger = logger == null ? Logger.getLogger(CombatRewards.class.getName()) : logger;
        this.config = config;
    }

    public boolean grantCoins(Player player, int coins, String idempotencyKey) {
        if (player == null) {
            return false;
        }
        return grantCoins(player.getUniqueId(), coins, idempotencyKey);
    }

    public boolean grantCoins(UUID playerId, int coins, String idempotencyKey) {
        if (playerId == null || coins <= 0) {
            return false;
        }
        CurrencyService currency = service(CurrencyService.class);
        ControlContext context = activeContext();
        if (currency == null || context == null) {
            logger.warning("combat coin grant failed (Core inactive) player=" + playerId);
            message(playerId, coreInactiveMessage(coins));
            return false;
        }
        long minor = (long) coins * pow10();
        CurrencyService.PostingRequest request =
                new CurrencyService.PostingRequest(
                        new IdempotencyKey(idempotencyKey),
                        new PlayerId(playerId.toString()),
                        UNUSED_SINK,
                        Money.ofMinor(new CurrencyId(config.currencyId()), minor),
                        context,
                        "combat_reward");
        currency.postSourceRewardAsync(request)
                .whenComplete(
                        (result, error) -> {
                            if (error != null) {
                                logger.log(Level.WARNING, "combat coin grant async failed player=" + playerId, error);
                                runMain(() -> message(playerId, failureMessage(null, error)));
                                return;
                            }
                            if (result == null || result.errorCode() != FuguErrorCode.OK) {
                                FuguErrorCode code = result == null ? null : result.errorCode();
                                logger.warning(
                                        "combat coin grant failed player=" + playerId + " code=" + code);
                                runMain(() -> message(playerId, failureMessage(code, null)));
                            }
                        });
        return true;
    }

    static String coreInactiveMessage(int coins) {
        return "§c現在経済システム停止中のためコイン報酬（" + coins + "）を付与できませんでした（管理者に連絡してください）";
    }

    static String failureMessage(FuguErrorCode code, Throwable error) {
        if (error != null) {
            return "§cコイン付与失敗: 内部エラー";
        }
        return "§cコイン付与失敗: " + code;
    }

    static boolean dispatchOnMain(
            boolean primaryThread,
            boolean pluginEnabled,
            Runnable scheduleMain,
            Runnable runDirect,
            Runnable onSkipped) {
        if (primaryThread) {
            if (runDirect != null) {
                runDirect.run();
            }
            return true;
        }
        if (pluginEnabled && scheduleMain != null) {
            scheduleMain.run();
            return true;
        }
        if (onSkipped != null) {
            onSkipped.run();
        }
        return false;
    }

    private void runMain(Runnable task) {
        if (task == null) {
            return;
        }
        dispatchOnMain(
                Bukkit.getServer() != null && Bukkit.isPrimaryThread(),
                plugin != null && plugin.isEnabled(),
                () -> plugin.getServer().getScheduler().runTask(plugin, task),
                task,
                () -> logger.warning("combat reward notification skipped off-main (plugin inactive)"));
    }

    private ControlContext activeContext() {
        ControlPlaneService plane = service(ControlPlaneService.class);
        if (plane == null || plane.status().localState() != CoreLocalState.ACTIVE) {
            return null;
        }
        return plane.status().adoptedContext().orElse(null);
    }

    private <T> T service(Class<T> type) {
        RegisteredServiceProvider<T> registration =
                Bukkit.getServicesManager().getRegistration(type);
        return registration == null ? null : registration.getProvider();
    }

    private long pow10() {
        long value = 1L;
        for (int i = 0; i < config.currencyScale(); i++) {
            value *= 10L;
        }
        return value;
    }

    private static void message(UUID playerId, String text) {
        Player player = Bukkit.getPlayer(playerId);
        if (player != null && player.isOnline()) {
            player.sendMessage(text);
        }
    }
}
