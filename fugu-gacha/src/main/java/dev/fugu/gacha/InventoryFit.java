package dev.fugu.gacha;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

final class InventoryFit {
    private InventoryFit() {}

    /** True if storage has at least one empty slot (required before opening a ticket). */
    static boolean hasEmptyStorageSlot(PlayerInventory inventory) {
        if (inventory == null) {
            return false;
        }
        for (ItemStack slot : inventory.getStorageContents()) {
            if (slot == null || slot.getType().isAir()) {
                return true;
            }
        }
        return false;
    }

    static boolean canFit(Inventory inventory, ItemStack item) {
        if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
            return true;
        }
        int remaining = item.getAmount();
        int max = item.getMaxStackSize();
        for (ItemStack slot : inventory.getStorageContents()) {
            if (slot == null || slot.getType().isAir()) {
                remaining -= max;
            } else if (slot.isSimilar(item)) {
                remaining -= (max - slot.getAmount());
            }
            if (remaining <= 0) {
                return true;
            }
        }
        return remaining <= 0;
    }
}
