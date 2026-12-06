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
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.java.JavaPlugin;
import io.papermc.paper.event.player.AsyncChatEvent;

/**
 * Jobs and DiscordSRV listen to the legacy chat event, so Paper delivers player
 * chat there and does not call {@link AsyncChatEvent}. Both are handled, and a
 * short bucket keeps one typed line from being applied twice.
 */
final class AuctionListener implements Listener {
    private final JavaPlugin plugin;
    private final AuctionService service;
    private final AuctionHouseService houseService;
    private volatile String recentTake = "";

    AuctionListener(JavaPlugin plugin, AuctionService service) {
        this(plugin, service, null);
    }

    AuctionListener(JavaPlugin plugin, AuctionService service, AuctionHouseService houseService) {
        this.plugin = plugin;
        this.service = service;
        this.houseService = houseService;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        service.onJoin(event.getPlayer());
        if (houseService != null) {
            houseService.onJoin(event.getPlayer());
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        service.onRespawn(event.getPlayer());
        if (houseService != null) {
            houseService.onRespawn(event.getPlayer());
        }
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
        if (player == null) {
            return false;
        }
        AuctionService.ChatTake take = service.inspectChat(player.getUniqueId(), text);
        if (take == AuctionService.ChatTake.HINT) {
            if (service.claimOutsiderHint(player.getUniqueId())) {
                UUID playerId = player.getUniqueId();
                plugin.getServer().getScheduler().runTask(plugin, () -> service.tellOutsiderHint(playerId));
            }
            return false;
        }
        if (take != AuctionService.ChatTake.TAKE) {
            return false;
        }
        if (!markOnce(player.getUniqueId(), text)) {
            return true;
        }
        plugin.getLogger().info("auction chat take player=" + player.getName());
        UUID playerId = player.getUniqueId();
        String name = player.getName();
        plugin.getServer().getScheduler().runTask(plugin, () -> service.acceptChatBid(playerId, name, text));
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
