package dev.fugu.paper.reward;

import dev.fugu.paper.menu.MenuItems;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemStack;

/** Clicks inside {@link OnlineBonusGui}. */
public final class OnlineBonusGuiListener implements Listener {
    private final OnlineBonusGui gui;
    private final OnlineBonusCommand commands;

    public OnlineBonusGuiListener(OnlineBonusGui gui, OnlineBonusCommand commands) {
        this.gui = gui;
        this.commands = commands;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof OnlineBonusGui.Holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        ItemStack current = event.getCurrentItem();
        String action = gui.readAction(current);
        if (action == null) {
            return;
        }
        switch (action) {
            case OnlineBonusGui.ACTION_CLOSE -> MenuItems.closeToHub(gui.plugin(), player);
            case OnlineBonusGui.ACTION_CLAIM -> {
                commands.claimFromGui(player);
                gui.refresh(player);
            }
            default -> {}
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof OnlineBonusGui.Holder) {
            event.setCancelled(true);
        }
    }
}
