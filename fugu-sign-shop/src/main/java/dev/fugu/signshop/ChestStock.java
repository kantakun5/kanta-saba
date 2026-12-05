package dev.fugu.signshop;

import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

public final class ChestStock {
    private ChestStock() {}    

    public static boolean isAllowedShopContainer(BlockState state) {
        return state instanceof Chest || state instanceof Barrel;
    }

    static boolean isAllowedStorageMaterialName(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return false;
        }
        return "CHEST".equals(materialName)
                || "TRAPPED_CHEST".equals(materialName)
                || "BARREL".equals(materialName);
    }

    public static Inventory inventoryOf(Block chestBlock) {
        if (chestBlock == null) {
            return null;
        }
        BlockState state = chestBlock.getState();
        if (!isAllowedShopContainer(state) || !(state instanceof Container container)) {
            return null;
        }
        return container.getInventory();
    }

    public static int countSimilar(Inventory inv, ItemStack template) {
        if (inv == null || template == null) {
            return 0;
        }
        ItemStack[] contents = inv.getContents();
        if (contents == null) {
            return 0;
        }
        int total = 0;
        for (ItemStack stack : contents) {
            if (stack != null && stack.isSimilar(template)) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    /** Removes up to {@code amount} similar items. Returns how many were removed. */
    public static int removeSimilar(Inventory inv, ItemStack template, int amount) {
        if (inv == null || template == null || amount <= 0) {
            return 0;
        }
        int remaining = amount;
        ItemStack[] contents = inv.getContents();
        if (contents == null) {
            return 0;
        }
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack stack = contents[i];
            if (stack == null || !stack.isSimilar(template)) {
                continue;
            }
            int take = Math.min(remaining, stack.getAmount());
            int left = stack.getAmount() - take;
            if (left <= 0) {
                inv.setItem(i, null);
            } else {
                stack.setAmount(left);
                inv.setItem(i, stack);
            }
            remaining -= take;
        }
        return amount - remaining;
    }

    /** Non-destructive check whether one unit of {@code template} fits in {@code inv}. */
    public static boolean canAddOne(Inventory inv, ItemStack template) {
        return freeSpaceFor(inv, template) >= 1;
    }

    public static boolean addOne(Inventory inv, ItemStack template) {
        if (inv == null || template == null) {
            return false;
        }
        ItemStack one = template.clone();
        one.setAmount(1);
        return inv.addItem(one).isEmpty();
    }

    /** How many more of {@code template} fit in the inventory without mutating it. */
    public static int freeSpaceFor(Inventory inv, ItemStack template) {
        if (inv == null || template == null) {
            return 0;
        }
        int max = Math.max(1, template.getMaxStackSize());
        ItemStack[] contents = inv.getStorageContents();
        if (contents == null) {
            contents = inv.getContents();
        }
        if (contents == null) {
            return 0;
        }
        int free = 0;
        for (ItemStack stack : contents) {
            if (stack == null || stack.getType().isAir()) {
                free += max;
            } else if (stack.isSimilar(template)) {
                free += Math.max(0, max - stack.getAmount());
            }
        }
        return free;
    }

    /** Pure capacity calculation helper for unit tests without Bukkit ItemStack initialization. */
    static int freeSpaceUnits(
            int maxStackSize, int[] amounts, boolean[] empty, boolean[] similar) {
        if (amounts == null || empty == null || similar == null) {
            return 0;
        }
        int max = Math.max(1, maxStackSize);
        int n = Math.min(amounts.length, Math.min(empty.length, similar.length));
        int free = 0;
        for (int i = 0; i < n; i++) {
            if (empty[i]) {
                free += max;
            } else if (similar[i]) {
                free += Math.max(0, max - amounts[i]);
            }
        }
        return free;
    }
}
