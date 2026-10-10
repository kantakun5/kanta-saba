package dev.fugu.holdings;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkUnloadEvent;

final class HoldingsListener implements Listener {
    private final FuguHoldingsPlugin plugin;

    HoldingsListener(FuguHoldingsPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        plugin.countPlayerNow(event.getPlayer());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        plugin.scheduleJoinCount(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onUnload(ChunkUnloadEvent event) {
        plugin.countUnloading(event.getChunk());
    }
}
