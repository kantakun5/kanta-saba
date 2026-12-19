package dev.fugu.bags;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

final class PlayerFit {
    private PlayerFit() {}

    static int countRoom(Inventory inventory, ItemStack template) {
        if (inventory == null || template == null || BagCurseRules.isAir(template.getType())) {
            return 0;
        }
        int max = BagMath.vanillaStackSize(template.getMaxStackSize());
        int room = 0;
        for (ItemStack slot : inventory.getStorageContents()) {
            if (slot == null || BagCurseRules.isAir(slot.getType())) {
                room += max;
            } else if (slot.isSimilar(template)) {
                room += Math.max(0, max - slot.getAmount());
            }
        }
        return room;
    }

    /**
     * Adds {@code stack} to the player inventory and returns whatever did not fit.
     *
     * <p>Never drops at the player's feet (B-257 {@code G6-M29-03}): callers must keep the
     * returned leftover with the player or put it back into the bag, so ownership is preserved
     * even when the inventory is full or the player is inside the raid boundary.
     */
    static java.util.List<ItemStack> give(org.bukkit.entity.Player player, ItemStack stack) {
        if (player == null || stack == null || BagCurseRules.isAir(stack.getType()) || stack.getAmount() <= 0) {
            return java.util.List.of();
        }
        var leftover = player.getInventory().addItem(stack);
        return new java.util.ArrayList<>(leftover.values());
    }

    /** Cosmetic pickup feedback only: a sound failure must never abort an item transfer. */
    static void playPickupSound(org.bukkit.entity.Player player, float volume, float pitch) {
        try {
            player.playSound(
                    player.getLocation(), org.bukkit.Sound.ENTITY_ITEM_PICKUP, volume, pitch);
        } catch (RuntimeException | LinkageError ignored) {
            // Sound registries can be unavailable outside a live server; items already moved.
        }
    }

    static ItemStack takeClicked(PlayerInventory inventory, int slot, int amount) {
        if (inventory == null || amount < 1) {
            return null;
        }
        ItemStack current = inventory.getItem(slot);
        if (current == null || BagCurseRules.isAir(current.getType())) {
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
        if (inventory == null || stack == null || BagCurseRules.isAir(stack.getType())) {
            return;
        }
        ItemStack current = slot >= 0 ? inventory.getItem(slot) : null;
        if (current == null || BagCurseRules.isAir(current.getType())) {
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
