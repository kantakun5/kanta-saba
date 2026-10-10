package dev.fugu.auction;

import java.util.UUID;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import io.papermc.paper.event.player.AsyncChatEvent;

/**
 * Jobs and DiscordSRV listen to the legacy chat event, so Paper delivers player
 * chat there and does not call {@link AsyncChatEvent}. Both are handled.
 */
final class AuctionListener implements Listener {
    private final JavaPlugin plugin;
    private final AuctionService service;
    private volatile String recentTake = "";

    AuctionListener(JavaPlugin plugin, AuctionService service) {
        this.plugin = plugin;
        this.service = service;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        service.onJoin(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        service.onQuit(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        String text = PlainTextComponentSerializer.plainText().serialize(event.message());
        if (consider(event.getPlayer(), text)) {
            event.setCancelled(true);
        }
    }

    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.LOWEST)
    public void onLegacyChat(AsyncPlayerChatEvent event) {
        if (consider(event.getPlayer(), event.getMessage())) {
            event.setCancelled(true);
        }
    }

    private boolean consider(Player player, String text) {
        AuctionService.Snapshot snap = service.snapshot();
        boolean seller = snap.seller() != null && snap.seller().equals(player.getUniqueId());
        boolean participant = snap.participants().contains(player.getUniqueId());
        if (!AuctionLogic.consumeChat(snap.bidding(), participant, seller, text)) {
            if (AuctionLogic.parseMajor(text) != null) {
                plugin.getLogger()
                        .info(
                                "auction chat skip player="
                                        + player.getName()
                                        + " bidding="
                                        + snap.bidding()
                                        + " participant="
                                        + participant
                                        + " seller="
                                        + seller);
            }
            return false;
        }
        if (!markOnce(player.getUniqueId(), text)) {
            return true;
        }
        plugin.getLogger().info("auction chat take player=" + player.getName());
        UUID playerId = player.getUniqueId();
        String name = player.getName();
        plugin.getServer().getScheduler().runTask(plugin, () -> service.handleBid(playerId, name, text));
        return true;
    }

    private boolean markOnce(UUID playerId, String text) {
        String key = playerId + "|" + text + "|" + (System.currentTimeMillis() / 200L);
        if (key.equals(recentTake)) {
            return false;
        }
        recentTake = key;
        return true;
    }
}
