package dev.fugu.combat;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;

/** Delegates chest-GUI clicks. */
public final class CombatGuiListener implements Listener {
    private final CombatGui gui;
    private final SkillForgeGui forge;

    public CombatGuiListener(CombatGui gui, SkillForgeGui forge) {
        this.gui = gui;
        this.forge = forge;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (event.getInventory().getHolder() instanceof SkillForgeHolder holder) {
            forge.handleClick(event, holder);
            return;
        }
        gui.handleClick(event);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof CombatGuiHolder
                || event.getInventory().getHolder() instanceof SkillForgeHolder) {
            event.setCancelled(true);
        }
    }
}
