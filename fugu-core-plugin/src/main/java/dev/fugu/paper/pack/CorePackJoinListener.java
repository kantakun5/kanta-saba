package dev.fugu.paper.pack;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Hands the registered resource packs to a player 40 ticks after join and drops the per-player
 * "already sent" memory on quit (B-134).
 */
public final class CorePackJoinListener implements Listener {
    /** B-134: wait until the client finished the join screen before offering packs. */
    static final long APPLY_DELAY_TICKS = 40L;

    private final JavaPlugin plugin;
    private final CoreResourcePackCoordinator coordinator;

    public CorePackJoinListener(JavaPlugin plugin, CoreResourcePackCoordinator coordinator) {
        this.plugin = plugin;
        this.coordinator = coordinator;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        plugin.getServer()
                .getScheduler()
                .runTaskLater(plugin, () -> coordinator.applyTo(player), APPLY_DELAY_TICKS);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        coordinator.forget(event.getPlayer().getUniqueId());
    }
}
