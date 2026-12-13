package dev.fugu.gacha;

import dev.fugu.api.pack.UnifiedResourcePackService;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/** Push self-hosted ticket textures on join. */
public final class GachaResourcePackListener implements Listener {
    private final GachaResourcePackService resourcePackService;

    public GachaResourcePackListener(GachaResourcePackService resourcePackService) {
        this.resourcePackService = resourcePackService;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UnifiedResourcePackService unified = null;
        try { unified = Bukkit.getServicesManager().load(UnifiedResourcePackService.class); } catch (Throwable ignored) {}
        if (unified == null || !unified.isActive()) {
            resourcePackService.sendTo(player);
        }
    }
}
