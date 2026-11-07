package dev.fugu.combat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Identifies skill-forge GUIs and stores the selected inventory slot. */
public final class SkillForgeHolder implements InventoryHolder {
    public enum Type {
        LIST,
        DETAIL,
        CONFIRM
    }

    private final Type type;
    private final int inventorySlot;
    private final Map<Integer, Integer> guiSlots = new LinkedHashMap<>();
    private Inventory inventory;

    public SkillForgeHolder(Type type) {
        this(type, -1);
    }

    public SkillForgeHolder(Type type, int inventorySlot) {
        this.type = type;
        this.inventorySlot = inventorySlot;
    }

    public Type type() {
        return type;
    }

    public int inventorySlot() {
        return inventorySlot;
    }

    public void map(int guiSlot, int inventorySlot) {
        guiSlots.put(guiSlot, inventorySlot);
    }

    public int inventorySlotFor(int guiSlot) {
        return guiSlots.getOrDefault(guiSlot, -1);
    }

    public void inventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
