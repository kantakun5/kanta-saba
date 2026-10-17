package dev.fugu.servershop;

import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Enchant level totals for buyback. Reads vanilla / stored-book maps, then EnchantBridge true
 * levels ({@code fugu:enchant_true_*}) when present so gacha rolls above 255 still count.
 */
final class ShopEnchantments {
    private static final NamespacedKey TRUE_LEVEL = NamespacedKey.fromString("fugu:enchant_true_level");
    private static final NamespacedKey TRUE_KEY = NamespacedKey.fromString("fugu:enchant_true_key");

    private ShopEnchantments() {}

    static int[] levels(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return new int[0];
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return new int[0];
        }
        Map<Enchantment, Integer> levels = new LinkedHashMap<>();
        levels.putAll(meta.getEnchants());
        if (meta instanceof EnchantmentStorageMeta storage) {
            for (Map.Entry<Enchantment, Integer> e : storage.getStoredEnchants().entrySet()) {
                levels.merge(e.getKey(), e.getValue(), Math::max);
            }
        }
        applyTrueLevel(meta, levels);
        int[] out = new int[levels.size()];
        int n = 0;
        for (int lv : levels.values()) {
            if (lv > 0) {
                out[n++] = lv;
            }
        }
        if (n == out.length) {
            return out;
        }
        int[] trimmed = new int[n];
        System.arraycopy(out, 0, trimmed, 0, n);
        return trimmed;
    }

    static int totalLevels(ItemStack stack) {
        int sum = 0;
        for (int lv : levels(stack)) {
            sum = Math.addExact(sum, lv);
        }
        return sum;
    }

    static boolean isNonEmptyContainer(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof BundleMeta bundle) {
            return bundle.hasItems();
        }
        if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
            if (blockMeta.getBlockState() instanceof Container container) {
                return hasAnyItem(container);
            }
            if (blockMeta.getBlockState() instanceof InventoryHolder holder) {
                return hasAnyItem(holder);
            }
        }
        return false;
    }

    private static boolean hasAnyItem(InventoryHolder holder) {
        for (ItemStack inner : holder.getInventory().getContents()) {
            if (inner != null && !inner.getType().isAir() && inner.getAmount() > 0) {
                return true;
            }
        }
        return false;
    }

    private static void applyTrueLevel(ItemMeta meta, Map<Enchantment, Integer> levels) {
        if (TRUE_LEVEL == null || TRUE_KEY == null) {
            return;
        }
        Integer trueLevel = meta.getPersistentDataContainer().get(TRUE_LEVEL, PersistentDataType.INTEGER);
        String storedKey = meta.getPersistentDataContainer().get(TRUE_KEY, PersistentDataType.STRING);
        if (trueLevel == null || trueLevel <= 0 || storedKey == null || storedKey.isBlank()) {
            return;
        }
        for (Enchantment enchantment : levels.keySet()) {
            if (matches(enchantment, storedKey)) {
                levels.merge(enchantment, trueLevel, Math::max);
                return;
            }
        }
        Enchantment resolved = resolve(storedKey);
        if (resolved != null) {
            levels.merge(resolved, trueLevel, Math::max);
        }
    }

    private static Enchantment resolve(String storedKey) {
        NamespacedKey key =
                storedKey.contains(":")
                        ? NamespacedKey.fromString(storedKey)
                        : NamespacedKey.minecraft(storedKey);
        if (key == null) {
            return null;
        }
        return Enchantment.getByKey(key);
    }

    private static boolean matches(Enchantment enchantment, String storedKey) {
        if (enchantment == null || storedKey == null || storedKey.isBlank()) {
            return false;
        }
        String full = enchantment.getKey().toString();
        if (full.equalsIgnoreCase(storedKey)) {
            return true;
        }
        return enchantment.getKey().getKey().equalsIgnoreCase(storedKey);
    }
}
