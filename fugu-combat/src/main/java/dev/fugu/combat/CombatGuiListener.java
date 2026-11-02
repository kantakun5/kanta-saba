package dev.fugu.combat;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;

/** Delegates chest-GUI clicks. */
public final class CombatGuiListener implements Listener {
    private final CombatGui gui;

    public CombatGuiListener(CombatGui gui) {
        this.gui = gui;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        gui.handleClick(event);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof CombatGuiHolder) {
            event.setCancelled(true);
        }
    }
}
