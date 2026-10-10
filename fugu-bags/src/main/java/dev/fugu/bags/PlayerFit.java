package dev.fugu.bags;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

final class PlayerFit {
    private PlayerFit() {}

    static int countRoom(Inventory inventory, ItemStack template) {
        if (inventory == null || template == null || template.getType().isAir()) {
            return 0;
        }
        int max = BagMath.vanillaStackSize(template.getMaxStackSize());
        int room = 0;
        for (ItemStack slot : inventory.getStorageContents()) {
            if (slot == null || slot.getType().isAir()) {
                room += max;
            } else if (slot.isSimilar(template)) {
                room += Math.max(0, max - slot.getAmount());
            }
        }
        return room;
    }

    static void giveOrDrop(org.bukkit.entity.Player player, ItemStack stack) {
        if (player == null || stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return;
        }
        var leftover = player.getInventory().addItem(stack);
        for (ItemStack rest : leftover.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), rest);
        }
    }

    static ItemStack takeClicked(PlayerInventory inventory, int slot, int amount) {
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

    static void restore(PlayerInventory inventory, int slot, ItemStack stack) {
        if (inventory == null || stack == null || stack.getType().isAir()) {
            return;
        }
        ItemStack current = slot >= 0 ? inventory.getItem(slot) : null;
        if (current == null || current.getType().isAir()) {
            if (slot >= 0) {
                inventory.setItem(slot, stack);
                return;
            }
        } else if (current.isSimilar(stack)) {
            int room = current.getMaxStackSize() - current.getAmount();
            if (room > 0) {
                int add = Math.min(room, stack.getAmount());
                current.setAmount(current.getAmount() + add);
                inventory.setItem(slot, current);
                if (add >= stack.getAmount()) {
                    return;
                }
                ItemStack leftover = stack.clone();
                leftover.setAmount(stack.getAmount() - add);
                inventory.addItem(leftover);
                return;
            }
        }
        inventory.addItem(stack);
    }
}
