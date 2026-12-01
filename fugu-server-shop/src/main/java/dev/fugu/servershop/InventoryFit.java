package dev.fugu.servershop;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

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

    static int count(PlayerInventory inventory, ItemStack template) {
        if (inventory == null || template == null) {
            return 0;
        }
        int n = 0;
        for (ItemStack slot : inventory.getStorageContents()) {
            if (slot != null && slot.isSimilar(template)) {
                n += slot.getAmount();
            }
        }
        return n;
    }

    static int remove(PlayerInventory inventory, ItemStack template, int amount) {
        if (inventory == null || template == null || amount < 1) {
            return 0;
        }
        int left = amount;
        ItemStack[] contents = inventory.getStorageContents();
        for (int i = 0; i < contents.length && left > 0; i++) {
            ItemStack slot = contents[i];
            if (slot == null || !slot.isSimilar(template)) {
                continue;
            }
            int take = Math.min(left, slot.getAmount());
            int remain = slot.getAmount() - take;
            if (remain <= 0) {
                contents[i] = null;
            } else {
                slot.setAmount(remain);
                contents[i] = slot;
            }
            left -= take;
        }
        inventory.setStorageContents(contents);
        return amount - left;
    }

    static ItemStack takeFromSlot(PlayerInventory inventory, int slot, int amount) {
        if (inventory == null || amount < 1) {
            return null;
        }
        ItemStack current = inventory.getItem(slot);
        if (current == null || current.getType().isAir()) {
            return null;
        }
        int take = Math.min(amount, current.getAmount());
        ItemStack removed = current.clone();
        removed.setAmount(take);
        int remain = current.getAmount() - take;
        if (remain <= 0) {
            inventory.setItem(slot, null);
        } else {
            current.setAmount(remain);
            inventory.setItem(slot, current);
        }
        return removed;
    }

    static void restoreToSlot(PlayerInventory inventory, int slot, ItemStack stack) {
        restoreToSlotWithLeftover(inventory, slot, stack);
    }

    /**
     * Restores {@code stack} back to {@code slot} (or remaining inventory) and returns any stacks
     * that could not fit so callers can persist/drop them instead of silently deleting items.
     */
    static java.util.List<ItemStack> restoreToSlotWithLeftover(
            PlayerInventory inventory, int slot, ItemStack stack) {
        if (inventory == null || stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return java.util.List.of();
        }
        if (slot >= 0) {
            ItemStack current = inventory.getItem(slot);
            if (current == null || current.getType().isAir()) {
                inventory.setItem(slot, stack);
                return java.util.List.of();
            }
            if (current.isSimilar(stack)) {
                int room = current.getMaxStackSize() - current.getAmount();
                if (room > 0) {
                    int add = Math.min(room, stack.getAmount());
                    current.setAmount(current.getAmount() + add);
                    inventory.setItem(slot, current);
                    if (add >= stack.getAmount()) {
                        return java.util.List.of();
                    }
                    ItemStack leftover = stack.clone();
                    leftover.setAmount(stack.getAmount() - add);
                    return new java.util.ArrayList<>(inventory.addItem(leftover).values());
                }
            }
        }
        return new java.util.ArrayList<>(inventory.addItem(stack).values());
    }
}
