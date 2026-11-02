package dev.fugu.media.bridge;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * Sends the public gateway origin to the joining Companion after play starts.
 * The first send can arrive before the client's own JOIN event, so repeat it
 * while the client finishes loading. Accepting the same value again is harmless.
 */
public final class MediaConfigListener implements Listener {
    private static final long[] RETRY_DELAYS_TICKS = {1L, 40L, 100L, 200L};

    private final FuguMediaBridgePlugin plugin;

    public MediaConfigListener(FuguMediaBridgePlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        for (long delay : RETRY_DELAYS_TICKS) {
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(plugin, () -> plugin.sendMediaConfig(player), delay);
        }
    }
}
