package dev.fugu.crafting;

import java.util.Objects;
import java.util.logging.Level;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Pushes crafting bench progression and rarity odds snapshots over {@code fugu:craft_wb_s2c} to
 * Companion clients when the channel registers, when a Crafting Table opens, and after every
 * eligible craft commit. Zero {@code FuguCore} dependencies.
 */
final class WorkbenchCompanionSync implements Listener {
    private final JavaPlugin plugin;
    private final CraftTables tables;
    private final PlayerCraftProgress progress;

    WorkbenchCompanionSync(JavaPlugin plugin, CraftTables tables, PlayerCraftProgress progress) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.tables = Objects.requireNonNull(tables, "tables");
        this.progress = Objects.requireNonNull(progress, "progress");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChannelRegistered(PlayerRegisterChannelEvent event) {
        if (event == null || !WorkbenchSyncProtocol.CHANNEL.equalsIgnoreCase(event.getChannel())) {
            return;
        }
        sendSnapshot(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorkbenchOpen(InventoryOpenEvent event) {
        if (event == null || !(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (!WorkbenchLevelDisplay.isWorkbenchType(event.getInventory().getType().name())) {
            return;
        }
        sendSnapshot(player);
    }

    void sendSnapshot(Player player) {
        if (player == null) {
            return;
        }
        sendSnapshot(player, progress.count(player));
    }

    void sendSnapshot(Player player, int count) {
        if (player == null || !player.isOnline() || !plugin.isEnabled()) {
            return;
        }
        if (!isChannelListening(player.getListeningPluginChannels())) {
            return;
        }
        try {
            byte[] payload = WorkbenchSyncProtocol.encodeSnapshot(count, tables);
            player.sendPluginMessage(plugin, WorkbenchSyncProtocol.CHANNEL, payload);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "craft_wb_s2c send skipped", ex);
        }
    }

    static boolean isChannelListening(Iterable<String> listeningChannels) {
        if (listeningChannels == null) {
            return false;
        }
        for (String channel : listeningChannels) {
            if (WorkbenchSyncProtocol.CHANNEL.equalsIgnoreCase(channel)) {
                return true;
            }
        }
        return false;
    }
}
