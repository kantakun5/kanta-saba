package dev.fugu.paper.reward;

import dev.fugu.paper.menu.MenuItems;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemStack;

/** Clicks inside {@link LoginRewardGui}. */
public final class LoginRewardGuiListener implements Listener {
    private final LoginRewardGui gui;
    private final LoginRewardCommand commands;

    public LoginRewardGuiListener(LoginRewardGui gui, LoginRewardCommand commands) {
        this.gui = gui;
        this.commands = commands;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof LoginRewardGui.Holder)) {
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
            case LoginRewardGui.ACTION_CLOSE -> MenuItems.closeToHub(gui.plugin(), player);
            case LoginRewardGui.ACTION_MAILBOX -> gui.triggerMailbox(player);
            case LoginRewardGui.ACTION_CLAIM -> {
                commands.claimOneFromGui(player, false);
                gui.refresh(player);
            }
            case LoginRewardGui.ACTION_CLAIM_ALL -> {
                commands.claimAllFromGui(player);
                gui.refresh(player);
            }
            default -> {}
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof LoginRewardGui.Holder) {
            event.setCancelled(true);
        }
    }
}
