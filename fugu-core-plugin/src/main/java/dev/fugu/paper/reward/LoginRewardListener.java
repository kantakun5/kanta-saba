package dev.fugu.paper.reward;

import java.util.Objects;
import java.util.logging.Logger;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * Join hint only (D-032): does not auto-grant. Players claim via /loginreward.
 */
public final class LoginRewardListener implements Listener {
    private final Logger logger;
    private final boolean enabled;
    private final LoginRewardService service;

    public LoginRewardListener(Logger logger, boolean enabled, LoginRewardService service) {
        this.logger = Objects.requireNonNull(logger);
        this.enabled = enabled;
        this.service = Objects.requireNonNull(service);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        if (!enabled) {
            return;
        }
        var player = event.getPlayer();
        var playerId = new dev.fugu.contracts.ids.PlayerId(player.getUniqueId().toString());
        service.openCurrentPeriod(playerId);
        var status = service.status(playerId);
        int pending = status.unclaimed().size();
        if (pending <= 0) {
            logger.info(
                    "login-reward hint player="
                            + playerId.value()
                            + " period="
                            + status.currentPeriod()
                            + " pending=0");
            return;
        }
        player.sendMessage(
                "§aログイン報酬§r 未受取が "
                        + pending
                        + "日分あります。§e/loginreward§r でお知らせを開いて受け取り（Tokyo 02:00区切り）");
        logger.info(
                "login-reward hint player="
                        + playerId.value()
                        + " period="
                        + status.currentPeriod()
                        + " pending="
                        + pending);
    }
}
