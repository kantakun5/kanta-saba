package dev.fugu.combat;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Identifies FuguCombat GUIs. */
public final class CombatGuiHolder implements InventoryHolder {
    public enum Type {
        HUB,
        CLASS,
        LOADOUT,
        PASSIVES,
        ELITE,
        MACRO
    }

    private final Type type;
    private Inventory inventory;

    public CombatGuiHolder(Type type) {
        this.type = type;
    }

    public Type type() {
        return type;
    }

    public void inventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
