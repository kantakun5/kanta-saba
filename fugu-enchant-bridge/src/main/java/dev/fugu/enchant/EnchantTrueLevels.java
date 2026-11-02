package dev.fugu.enchant;

import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Vanilla/Paper clamps {@code ItemMeta#addEnchant} to 255. Gacha stores the real rolled level in
 * PDC ({@code fugu:enchant_true_*}); Bridge effects and lore read that first.
 *
 * <p>B-109c writes one key per enchantment so multiple enchants can keep true levels above 255.
 * The old single {@code fugu:enchant_true_level}/{@code true_key} pair is still read.
 */
public final class EnchantTrueLevels {
    public static final NamespacedKey TRUE_LEVEL =
            NamespacedKey.fromString("fugu:enchant_true_level");
    public static final NamespacedKey TRUE_KEY = NamespacedKey.fromString("fugu:enchant_true_key");
    public static final int VANILLA_STORE_CAP = 255;

    private EnchantTrueLevels() {}

    public static void write(ItemMeta meta, Enchantment enchantment, int trueLevel) {
        if (meta == null || enchantment == null || TRUE_LEVEL == null || TRUE_KEY == null) {
            return;
        }
        int level = Math.max(1, trueLevel);
        NamespacedKey key = keyFor(enchantment);
        if (key != null) {
            meta.getPersistentDataContainer().set(key, PersistentDataType.INTEGER, level);
        }
        // Legacy single pair: old items keep working, and a single-enchant item still has the
        // human-readable pair that older builds wrote.
        meta.getPersistentDataContainer().set(TRUE_LEVEL, PersistentDataType.INTEGER, level);
        meta.getPersistentDataContainer()
                .set(TRUE_KEY, PersistentDataType.STRING, enchantment.getKey().toString());
    }

    public static int level(ItemStack stack, Enchantment enchantment) {
        if (stack == null || enchantment == null || !stack.hasItemMeta()) {
            return 0;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || TRUE_LEVEL == null || TRUE_KEY == null) {
            return 0;
        }
        NamespacedKey key = keyFor(enchantment);
        if (key != null) {
            Integer perEnchant = meta.getPersistentDataContainer().get(key, PersistentDataType.INTEGER);
            if (perEnchant != null && perEnchant > 0) {
                return perEnchant;
            }
        }
        String legacyKey = meta.getPersistentDataContainer().get(TRUE_KEY, PersistentDataType.STRING);
        Integer trueLevel =
                meta.getPersistentDataContainer().get(TRUE_LEVEL, PersistentDataType.INTEGER);
        if (legacyKey == null || trueLevel == null || trueLevel <= 0) {
            return 0;
        }
        if (!matches(enchantment, legacyKey)) {
            return 0;
        }
        return trueLevel;
    }

    static NamespacedKey keyFor(Enchantment enchantment) {
        if (enchantment == null || enchantment.getKey() == null) {
            return null;
        }
        String name = enchantment.getKey().getKey().toLowerCase(java.util.Locale.ROOT);
        StringBuilder safe = new StringBuilder("enchant_true_");
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            safe.append(Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == '-' ? c : '_');
        }
        return NamespacedKey.fromString("fugu:" + safe);
    }

    public static boolean matches(Enchantment enchantment, String storedKey) {
        if (enchantment == null || storedKey == null || storedKey.isBlank()) {
            return false;
        }
        String full = enchantment.getKey().toString();
        if (full.equalsIgnoreCase(storedKey)) {
            return true;
        }
        return enchantment.getKey().getKey().equalsIgnoreCase(storedKey);
    }

    public static int clampForVanillaStore(int trueLevel) {
        return Math.max(1, Math.min(VANILLA_STORE_CAP, trueLevel));
    }
}
