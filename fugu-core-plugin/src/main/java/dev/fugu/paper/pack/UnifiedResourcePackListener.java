package dev.fugu.paper.pack;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;

public final class UnifiedResourcePackListener implements Listener {
    private final UnifiedResourcePackHost resourcePackService;

    public UnifiedResourcePackListener(UnifiedResourcePackHost resourcePackService) {
        this.resourcePackService = resourcePackService;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        resourcePackService.sendTo(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPackStatus(PlayerResourcePackStatusEvent event) {
        resourcePackService.handlePackStatus(event.getPlayer(), event.getID(), event.getStatus());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        resourcePackService.clearPlayerState(event.getPlayer().getUniqueId());
    }
}