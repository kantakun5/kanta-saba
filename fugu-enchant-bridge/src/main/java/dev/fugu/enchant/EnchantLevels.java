package dev.fugu.enchant;

import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;

/**
 * Reads enchant levels from any ItemStack (including non-vanilla targets). Active effect readers
 * use {@link #level(ItemStack, Enchantment)}, which strictly ignores unapplied {@code ENCHANTED_BOOK}
 * storage; anvil/grindstone/craft/lore/drop-protection use {@link #storedOrAppliedLevel}.
 */
public final class EnchantLevels {
    private EnchantLevels() {}

    /**
     * Active applied enchant level only. Unapplied {@link Material#ENCHANTED_BOOK} items and
     * {@link EnchantmentStorageMeta} always return {@code 0} so held books never grant combat,
     * mining, movement, armor, or fishing effects.
     */
    public static int level(ItemStack stack, Enchantment enchantment) {
        if (stack == null
                || stack.getType().isAir()
                || enchantment == null
                || stack.getType() == Material.ENCHANTED_BOOK) {
            return 0;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return Math.max(0, stack.getEnchantmentLevel(enchantment));
        }
        return activeLevel(stack.getType(), meta, enchantment, stack.getEnchantmentLevel(enchantment));
    }

    static int activeLevel(
            Material type, ItemMeta meta, Enchantment enchantment, int stackFallbackLevel) {
        if (type == null || type.isAir() || type == Material.ENCHANTED_BOOK || enchantment == null) {
            return 0;
        }
        if (meta == null) {
            return Math.max(0, stackFallbackLevel);
        }
        if (meta instanceof EnchantmentStorageMeta || !meta.hasEnchant(enchantment)) {
            return 0;
        }
        String key = enchantment.getKey() == null ? "" : enchantment.getKey().toString();
        return activeLevelFromMaps(
                false,
                meta.getPersistentDataContainer(),
                toKeyMap(meta.getEnchants()),
                key,
                stackFallbackLevel);
    }

    static int activeLevelFromMaps(
            boolean isBook,
            PersistentDataContainer pdc,
            Map<String, Integer> directEnchants,
            String enchantKey,
            int stackFallbackLevel) {
        if (isBook || enchantKey == null || enchantKey.isBlank()) {
            return 0;
        }
        int directLv = lookupEnchantLevel(directEnchants, enchantKey);
        if (directLv <= 0) {
            return 0;
        }
        int trueLv = EnchantTrueLevels.level(pdc, enchantKey);
        return Math.max(trueLv, Math.max(directLv, Math.max(0, stackFallbackLevel)));
    }

    /**
     * Reads both applied enchants ({@link ItemMeta#getEnchants()}) and stored book enchants
     * ({@link EnchantmentStorageMeta#getStoredEnchants()}), respecting {@code fugu:enchant_true_*}.
     */
    public static int storedOrAppliedLevel(ItemStack stack, Enchantment enchantment) {
        if (stack == null || stack.getType().isAir() || enchantment == null) {
            return 0;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack.getType() == Material.ENCHANTED_BOOK
                    ? 0
                    : Math.max(0, stack.getEnchantmentLevel(enchantment));
        }
        int fromMeta = storedOrAppliedLevel(meta, enchantment);
        if (fromMeta > 0) {
            return fromMeta;
        }
        return stack.getType() == Material.ENCHANTED_BOOK
                ? 0
                : Math.max(0, stack.getEnchantmentLevel(enchantment));
    }

    static int storedOrAppliedLevel(ItemMeta meta, Enchantment enchantment) {
        if (meta == null || enchantment == null || enchantment.getKey() == null) {
            return 0;
        }
        Map<String, Integer> direct = toKeyMap(meta.getEnchants());
        Map<String, Integer> stored =
                meta instanceof EnchantmentStorageMeta storage
                        ? toKeyMap(storage.getStoredEnchants())
                        : Map.of();
        return storedOrAppliedLevelFromMaps(
                meta.getPersistentDataContainer(), direct, stored, enchantment.getKey().toString());
    }

    static int storedOrAppliedLevelFromMaps(
            PersistentDataContainer pdc,
            Map<String, Integer> directEnchants,
            Map<String, Integer> storedEnchants,
            String enchantKey) {
        if (enchantKey == null || enchantKey.isBlank()) {
            return 0;
        }
        int directLv = lookupEnchantLevel(directEnchants, enchantKey);
        int storedLv = lookupEnchantLevel(storedEnchants, enchantKey);
        if (directLv <= 0 && storedLv <= 0) {
            return 0;
        }
        int trueLv = EnchantTrueLevels.level(pdc, enchantKey);
        return Math.max(trueLv, Math.max(directLv, storedLv));
    }

    private static Map<String, Integer> toKeyMap(Map<Enchantment, Integer> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<Enchantment, Integer> e : source.entrySet()) {
            if (e.getKey() != null && e.getKey().getKey() != null && e.getValue() != null) {
                out.put(e.getKey().getKey().toString(), e.getValue());
            }
        }
        return out;
    }

    private static int lookupEnchantLevel(Map<String, Integer> enchants, String enchantKey) {
        if (enchants == null || enchants.isEmpty()) {
            return 0;
        }
        int best = 0;
        for (Map.Entry<String, Integer> entry : enchants.entrySet()) {
            if (entry.getValue() != null
                    && EnchantTrueLevels.matchesKey(enchantKey, entry.getKey())) {
                best = Math.max(best, entry.getValue());
            }
        }
        return best;
    }

    public static boolean hasAny(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        return hasAny(stack.getItemMeta());
    }

    static boolean hasAny(ItemMeta meta) {
        if (meta == null) {
            return false;
        }
        if (meta.hasEnchants() || !meta.getEnchants().isEmpty()) {
            return true;
        }
        return meta instanceof EnchantmentStorageMeta storage
                && (storage.hasStoredEnchants() || !storage.getStoredEnchants().isEmpty());
    }
}
