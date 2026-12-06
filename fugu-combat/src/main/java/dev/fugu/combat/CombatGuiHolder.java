package dev.fugu.combat;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Identifies FuguCombat GUIs. */
public final class CombatGuiHolder implements InventoryHolder {
    public enum Type {
        CLASS,
        LOADOUT,
        PASSIVES,
        ELITE
    }

    private final Type type;
    private Inventory inventory;
    private int targetSlot = -1;
    private int page = 0;

    public CombatGuiHolder(Type type) {
        this.type = type;
    }

    public Type type() {
        return type;
    }

    public int targetSlot() {
        return targetSlot;
    }

    public void targetSlot(int targetSlot) {
        this.targetSlot = targetSlot;
    }

    public int page() {
        return page;
    }

    public void page(int page) {
        this.page = Math.max(0, page);
    }

    public void inventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
