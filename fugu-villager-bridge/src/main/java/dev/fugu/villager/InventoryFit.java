package dev.fugu.villager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

final class InventoryFit {
    private InventoryFit() {}

    static boolean canFit(Inventory inventory, ItemStack item) {
        return canFit(inventory, item, 1);
    }

    static boolean canFit(Inventory inventory, ItemStack item, int copies) {
        if (copies <= 0 || item == null || item.getType().isAir() || item.getAmount() <= 0) {
            return true;
        }
        int max = Math.max(1, item.getMaxStackSize());
        long remaining = (long) item.getAmount() * (long) copies;
        for (ItemStack slot : inventory.getStorageContents()) {
            if (slot == null || slot.getType().isAir()) {
                remaining -= max;
            } else if (slot.isSimilar(item)) {
                remaining -= Math.max(0, max - slot.getAmount());
            }
            if (remaining <= 0L) {
                return true;
            }
        }
        return remaining <= 0L;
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

    static List<ItemStack> restoreToSlot(PlayerInventory inventory, int slot, ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return List.of();
        }
        if (inventory == null) {
            return List.of(stack.clone());
        }
        if (slot >= 0) {
            ItemStack current = inventory.getItem(slot);
            if (current == null || current.getType().isAir()) {
                inventory.setItem(slot, stack.clone());
                return List.of();
            }
            if (current.isSimilar(stack)) {
                int room = current.getMaxStackSize() - current.getAmount();
                if (room > 0) {
                    int add = Math.min(room, stack.getAmount());
                    current.setAmount(current.getAmount() + add);
                    inventory.setItem(slot, current);
                    if (add >= stack.getAmount()) {
                        return List.of();
                    }
                    ItemStack leftover = stack.clone();
                    leftover.setAmount(stack.getAmount() - add);
                    return addAndCollectLeftover(inventory, leftover);
                }
            }
        }
        return addAndCollectLeftover(inventory, stack.clone());
    }

    private static List<ItemStack> addAndCollectLeftover(
            PlayerInventory inventory, ItemStack stack) {
        Map<Integer, ItemStack> leftover = inventory.addItem(stack);
        if (leftover == null || leftover.isEmpty()) {
            return List.of();
        }
        List<ItemStack> out = new ArrayList<>(leftover.size());
        for (ItemStack extra : leftover.values()) {
            if (extra != null && !extra.getType().isAir() && extra.getAmount() > 0) {
                out.add(extra.clone());
            }
        }
        return List.copyOf(out);
    }
}
