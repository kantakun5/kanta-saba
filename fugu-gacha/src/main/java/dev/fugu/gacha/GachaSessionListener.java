package dev.fugu.gacha;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/** Join reminders for durable gacha session / pending prizes. */
public final class GachaSessionListener implements Listener {
    private final GachaPullService pullService;
    private final SlotService slotService;

    public GachaSessionListener(GachaPullService pullService, SlotService slotService) {
        this.pullService = pullService;
        this.slotService = slotService;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        pullService.remindIfNeeded(player);
        if (slotService != null) {
            slotService.recoverOrphanHolds(player);
        }
    }
}
