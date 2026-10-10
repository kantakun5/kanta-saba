package dev.fugu.hub;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;

public final class HubGuiListener implements Listener {
    private final HubGui gui;

    public HubGuiListener(HubGui gui) {
        this.gui = gui;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof HubGui.Holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        String action = gui.readAction(event.getCurrentItem());
        if (action == null || action.isBlank() || "noop".equals(action)) {
            return;
        }
        GuiUtil.clickSound(player);
        if ("close".equals(action)) {
            player.closeInventory();
            return;
        }
        if ("fugu claim".equals(action)
                || "fugu mailbox".equals(action)
                || "fugu balance".equals(action)
                || "fugushop list".equals(action)
                || "progress".equals(action)
                || "slot odds".equals(action)
                || "chatsound".equals(action)
                || "fuguvillager prices".equals(action)) {
            player.performCommand(action);
            gui.refresh(player);
            return;
        }
        GuiUtil.runCommand(gui.plugin(), player, action);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof HubGui.Holder) {
            event.setCancelled(true);
        }
    }
}
