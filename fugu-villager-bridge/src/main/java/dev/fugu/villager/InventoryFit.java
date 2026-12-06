package dev.fugu.villager;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;

final class InventoryFit {
    private static final NamespacedKey STAT_LORE_SIG_KEY =
            new NamespacedKey(
                    EnchantBridgeContract.BRIDGE_NAMESPACE,
                    EnchantBridgeContract.STAT_LORE_SIG_KEY);

    private InventoryFit() {}

    static boolean canFit(Inventory inventory, ItemStack item) {
        return canFit(inventory, item, 1);
    }

    static boolean isAir(Material material) {
        return material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
    }

    static boolean canFit(Inventory inventory, ItemStack item, int copies) {
        if (copies <= 0 || item == null || isAir(item.getType()) || item.getAmount() <= 0) {
            return true;
        }
        int max = Math.max(1, item.getMaxStackSize());
        long remaining = (long) item.getAmount() * (long) copies;
        for (ItemStack slot : inventory.getStorageContents()) {
            if (slot == null || isAir(slot.getType())) {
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
        if (current == null || isAir(current.getType())) {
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
        if (stack == null || isAir(stack.getType()) || stack.getAmount() <= 0) {
            return List.of();
        }
        if (inventory == null) {
            return List.of(stack.clone());
        }
        if (slot >= 0) {
            ItemStack current = inventory.getItem(slot);
            if (current == null || isAir(current.getType())) {
                inventory.setItem(slot, stack.clone());
                return List.of();
            }
            if (current.isSimilar(stack) || similarIgnoringBridgeStatLore(current, stack)) {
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
            if (extra != null && !isAir(extra.getType()) && extra.getAmount() > 0) {
                out.add(extra.clone());
            }
        }
        return List.copyOf(out);
    }

    static boolean similarIgnoringBridgeStatLore(ItemStack a, ItemStack b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null || isAir(a.getType()) || isAir(b.getType())) {
            return false;
        }
        if (a.isSimilar(b)) {
            return true;
        }
        return stripBridgeStatLore(a).isSimilar(stripBridgeStatLore(b));
    }

    static ItemStack stripBridgeStatLore(ItemStack stack) {
        ItemStack copy = stack.clone();
        if (!copy.hasItemMeta()) {
            return copy;
        }
        ItemMeta meta = copy.getItemMeta();
        if (meta == null) {
            return copy;
        }
        meta.getPersistentDataContainer().remove(STAT_LORE_SIG_KEY);
        if (meta.hasLore()) {
            List<Component> lore = meta.lore();
            if (lore != null && !lore.isEmpty()) {
                List<Component> kept = new ArrayList<>(lore.size());
                for (Component line : lore) {
                    if (line == null
                            || !EnchantBridgeContract.isBridgeLoreInsertion(line.insertion())) {
                        kept.add(line);
                    }
                }
                meta.lore(kept.isEmpty() ? null : kept);
            }
        }
        meta.removeItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_STORED_ENCHANTS);
        copy.setItemMeta(meta);
        return copy;
    }
}
