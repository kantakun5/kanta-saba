package dev.fugu.mob.koma;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** Checks whether an ItemStack fits into player main storage slots (0..35) without dropping. */
public final class KomaInventoryFit {
    private KomaInventoryFit() {}

    public static boolean canFit(Inventory inventory, ItemStack stack) {
        if (inventory == null || stack == null || stack.getType().isAir()) {
            return false;
        }
        int remaining = stack.getAmount();
        int maxStack = Math.max(1, stack.getMaxStackSize());
        ItemStack[] contents = inventory.getStorageContents();
        for (ItemStack slot : contents) {
            if (slot == null || slot.getType().isAir()) {
                remaining -= maxStack;
            } else if (slot.isSimilar(stack)) {
                int free = Math.max(0, maxStack - slot.getAmount());
                remaining -= free;
            }
            if (remaining <= 0) {
                return true;
            }
        }
        return false;
    }
}
