package dev.fugu.gacha;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** Join reminders, quit settle, and orphan hold recovery across gacha and casino games. */
public final class GachaSessionListener implements Listener {
    private final GachaPullService pullService;
    private final SlotService slotService;
    private final BlackjackService blackjackService;
    private final CoinflipService coinflipService;

    public GachaSessionListener(GachaPullService pullService, SlotService slotService) {
        this(pullService, slotService, null, null);
    }

    public GachaSessionListener(
            GachaPullService pullService,
            SlotService slotService,
            BlackjackService blackjackService,
            CoinflipService coinflipService) {
        this.pullService = pullService;
        this.slotService = slotService;
        this.blackjackService = blackjackService;
        this.coinflipService = coinflipService;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        pullService.remindIfNeeded(player);
        if (slotService != null) {
            slotService.recoverOrphanHolds(player);
        }
        if (blackjackService != null) {
            blackjackService.recoverOrphanHolds(player);
        }
        if (coinflipService != null) {
            coinflipService.recoverOrphanHolds(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        if (blackjackService != null) {
            blackjackService.onQuit(event.getPlayer());
        }
    }
}
