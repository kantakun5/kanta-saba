package dev.fugu.playerux;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

public final class DeathKeepGuiListener implements Listener {
    private final DeathEscrowStore store;
    private final DeathKeepGui gui;
    private final DeathKeepService service;

    public DeathKeepGuiListener(
            FuguPlayerUxPlugin plugin,
            DeathEscrowStore store,
            DeathKeepGui gui,
            DeathKeepService service) {
        this.store = store;
        this.gui = gui;
        this.service = service;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof DeathKeepGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        DeathEscrow escrow = holder.escrow();
        if (!escrow.isOpen()) {
            player.closeInventory();
            return;
        }
        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || clicked.getType().isAir()) {
            return;
        }
        String action = gui.readAction(clicked);
        if ("noop".equals(action) || "info".equals(action)) {
            return;
        }
        if (action != null) {
            if ("pay".equals(action)) {
                if (escrow.selectedItems().isEmpty()) {
                    player.sendMessage(Component.text("取り戻したいアイテムを先に選んでください", NamedTextColor.RED));
                    return;
                }
                service.beginPay(player, escrow);
                return;
            }
            if ("select_all".equals(action)) {
                if (service.isPaying(player.getUniqueId())) {
                    player.sendMessage(Component.text("決済中です", NamedTextColor.RED));
                    return;
                }
                escrow.selectAll();
                gui.refresh(player, escrow, top);
                return;
            }
            if ("clear".equals(action)) {
                if (service.isPaying(player.getUniqueId())) {
                    player.sendMessage(Component.text("決済中です", NamedTextColor.RED));
                    return;
                }
                escrow.clearSelection();
                gui.refresh(player, escrow, top);
                return;
            }
            if ("later".equals(action)) {
                player.closeInventory();
                player.sendMessage(Component.text(
                        "保管したまま閉じました — /deathkeep で再開できます", NamedTextColor.AQUA));
                return;
            }
            if ("close".equals(action)) {
                if (service.isPaying(player.getUniqueId())) {
                    player.sendMessage(Component.text("決済中です", NamedTextColor.RED));
                    return;
                }
                store.dropAllAndClose(escrow);
                player.closeInventory();
                player.sendMessage(Component.text("全アイテムを死亡地点へドロップしました", NamedTextColor.YELLOW));
                return;
            }
            return;
        }
        if (service.isPaying(player.getUniqueId())) {
            player.sendMessage(Component.text("決済中です", NamedTextColor.RED));
            return;
        }
        // Escrow items carry slot index only (no action key).
        int raw = event.getRawSlot();
        if (raw < 0 || raw >= DeathKeepGui.MAX_ITEMS) {
            return;
        }
        Integer slot = gui.readSlot(clicked);
        if (slot == null) {
            slot = raw;
        }
        if (!escrow.toggleSelected(slot)) {
            return;
        }
        gui.refresh(player, escrow, top);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (!(event.getInventory().getHolder() instanceof DeathKeepGui.Holder holder)) {
            return;
        }
        DeathEscrow escrow = holder.escrow();
        if (escrow.status() != DeathEscrow.Status.OPEN) {
            return;
        }
        if (service.isPaying(player.getUniqueId())) {
            return;
        }
        player.sendMessage(Component.text(
                "アイテムは保管中です — /deathkeep で再開 /deathcoords で座標",
                NamedTextColor.GOLD));
    }
}
