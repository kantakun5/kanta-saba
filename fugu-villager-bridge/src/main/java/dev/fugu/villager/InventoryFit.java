package dev.fugu.villager;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

final class InventoryFit {
    private InventoryFit() {}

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
