package dev.fugu.gacha;

import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;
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
                remaining -= Math.max(0, max - slot.getAmount());
            }
            if (remaining <= 0) {
                return true;
            }
        }
        return remaining <= 0;
    }

    /** Maximum total count of {@code template} items that can still fit in {@code inventory}. */
    static int availableOutputCapacity(Inventory inventory, ItemStack template) {
        if (inventory == null) {
            return 0;
        }
        return availableOutputCapacity(inventory.getStorageContents(), template);
    }

    static int availableOutputCapacity(ItemStack[] storageContents, ItemStack template) {
        if (storageContents == null || template == null || template.getType().isAir()) {
            return 0;
        }
        int maxStack = Math.max(1, template.getMaxStackSize());
        return computeOutputCapacity(
                storageContents.length,
                i -> storageContents[i] == null ? 0 : storageContents[i].getAmount(),
                i -> storageContents[i] == null || storageContents[i].getType().isAir(),
                i -> storageContents[i] != null && storageContents[i].isSimilar(template),
                maxStack);
    }

    static int computeOutputCapacity(
            int slotCount,
            IntUnaryOperator amountAt,
            IntPredicate isEmpty,
            IntPredicate isSimilar,
            int maxStackSize) {
        if (slotCount <= 0 || maxStackSize <= 0) {
            return 0;
        }
        long total = 0L;
        for (int i = 0; i < slotCount; i++) {
            if (isEmpty.test(i)) {
                total += maxStackSize;
            } else if (isSimilar.test(i)) {
                total += Math.max(0, maxStackSize - amountAt.applyAsInt(i));
            }
        }
        return (int) Math.min(Integer.MAX_VALUE, total);
    }
}
