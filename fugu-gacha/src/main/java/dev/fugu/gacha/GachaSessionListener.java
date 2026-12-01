package dev.fugu.gacha;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/** Join reminders for durable gacha session / pending prizes and casino orphan hold recovery. */
public final class GachaSessionListener implements Listener {
    private final GachaPullService pullService;
    private final SlotService slotService;
    private final CasinoHoldRecovery holdRecovery;

    public GachaSessionListener(GachaPullService pullService, SlotService slotService) {
        this(pullService, slotService, null);
    }

    GachaSessionListener(
            GachaPullService pullService,
            SlotService slotService,
            CasinoHoldRecovery holdRecovery) {
        this.pullService = pullService;
        this.slotService = slotService;
        this.holdRecovery = holdRecovery;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        pullService.remindIfNeeded(player);
        if (holdRecovery != null) {
            holdRecovery.scanPlayerAsync(player.getUniqueId());
        } else if (slotService != null) {
            slotService.recoverOrphanHolds(player);
        }
    }
}
