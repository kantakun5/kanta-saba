package dev.fugu.paper.reward;

import java.util.Objects;
import java.util.logging.Level;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Session start/stop + periodic credit for online bonus. */
public final class OnlineBonusListener implements Listener {
    private final OnlineBonusService service;
    private BukkitTask task;

    public OnlineBonusListener(OnlineBonusService service) {
        this.service = Objects.requireNonNull(service);
    }

    public void startTicker(JavaPlugin plugin) {
        task =
                plugin.getServer()
                        .getScheduler()
                        .runTaskTimer(
                                plugin,
                                () -> {
                                    for (var player : plugin.getServer().getOnlinePlayers()) {
                                        try {
                                            service.tick(player);
                                        } catch (NoClassDefFoundError ex) {
                                            plugin.getLogger()
                                                    .log(
                                                            Level.SEVERE,
                                                            "online-bonus class missing — replace FuguCore.jar then fully restart Paper (do not overwrite the jar while running)",
                                                            ex);
                                            stopTicker();
                                            return;
                                        } catch (RuntimeException ex) {
                                            plugin.getLogger()
                                                    .log(
                                                            Level.WARNING,
                                                            "online-bonus tick failed player="
                                                                    + player.getName(),
                                                            ex);
                                        }
                                    }
                                },
                                20L * 20L,
                                20L * 20L);
    }

    public void stopTicker() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        service.onJoin(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onQuit(PlayerQuitEvent event) {
        service.onQuit(event.getPlayer());
    }
}
