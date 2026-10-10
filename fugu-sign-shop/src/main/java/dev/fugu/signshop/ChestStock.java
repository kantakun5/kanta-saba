package dev.fugu.signshop;

import java.util.Map;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

public final class ChestStock {
    private ChestStock() {}

    public static Inventory inventoryOf(Block chestBlock) {
        if (chestBlock == null) {
            return null;
        }
        BlockState state = chestBlock.getState();
        if (!(state instanceof Container container)) {
            return null;
        }
        return container.getInventory();
    }

    public static int countSimilar(Inventory inv, ItemStack template) {
        if (inv == null || template == null) {
            return 0;
        }
        int total = 0;
        for (ItemStack stack : inv.getContents()) {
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

    public static boolean canAddOne(Inventory inv, ItemStack template) {
        if (inv == null || template == null) {
            return false;
        }
        ItemStack one = template.clone();
        one.setAmount(1);
        Map<Integer, ItemStack> leftover = inv.addItem(one);
        if (!leftover.isEmpty()) {
            return false;
        }
        removeSimilar(inv, template, 1);
        return true;
    }

    public static boolean addOne(Inventory inv, ItemStack template) {
        if (inv == null || template == null) {
            return false;
        }
        ItemStack one = template.clone();
        one.setAmount(1);
        return inv.addItem(one).isEmpty();
    }

    /** How many more of {@code template} fit in the inventory. */
    public static int freeSpaceFor(Inventory inv, ItemStack template) {
        if (inv == null || template == null) {
            return 0;
        }
        int max = Math.max(1, template.getMaxStackSize());
        int free = 0;
        ItemStack[] contents = inv.getStorageContents();
        if (contents == null) {
            contents = inv.getContents();
        }
        for (ItemStack stack : contents) {
            if (stack == null || stack.getType().isAir()) {
                free += max;
            } else if (stack.isSimilar(template)) {
                free += Math.max(0, max - stack.getAmount());
            }
        }
        return free;
    }
}
