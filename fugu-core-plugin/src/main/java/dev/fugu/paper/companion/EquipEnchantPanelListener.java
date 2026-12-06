package dev.fugu.paper.companion;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.plugin.java.JavaPlugin;

/** Pushes equipped-enchant summary when the player inventory GUI opens or changes. */
public final class EquipEnchantPanelListener implements Listener {
    private final JavaPlugin plugin;
    private final CompanionHudPublisher hud;

    public EquipEnchantPanelListener(JavaPlugin plugin, CompanionHudPublisher hud) {
        this.plugin = plugin;
        this.hud = hud;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player) || !player.isOnline()) {
            return;
        }
        if (!isPlayerInventory(event.getInventory().getType())) {
            return;
        }
        hud.sendEquipPanel(player, true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!isPlayerInventory(event.getView().getTopInventory().getType())) {
            return;
        }
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (player.isOnline()) {
                                hud.sendEquipPanel(player);
                            }
                        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!isPlayerInventory(event.getView().getTopInventory().getType())) {
            return;
        }
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (player.isOnline()) {
                                hud.sendEquipPanel(player);
                            }
                        });
    }

    static boolean isPlayerInventory(InventoryType type) {
        return type == InventoryType.CRAFTING || type == InventoryType.CREATIVE;
    }
}
