package dev.fugu.villager;

import java.util.Locale;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;

/** One fixed offer in a trader's line-up. */
public record TraderItem(
        Material material,
        int amount,
        int stock,
        Long priceMinor,
        String potionType,
        String enchantment,
        int enchantmentLevel,
        int minTier) {

    public ItemStack createStack() {
        ItemStack stack = ItemStack.of(material, Math.max(1, amount));
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }
        if (potionType != null && meta instanceof PotionMeta potion) {
            try {
                potion.setBasePotionType(
                        PotionType.valueOf(potionType.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ex) {
                // Leave the default potion type; catalog loading logs the bad value.
            }
        }
        if (enchantment != null) {
            Enchantment ench =
                    Registry.ENCHANTMENT.get(
                            NamespacedKey.minecraft(
                                    enchantment.trim().toLowerCase(Locale.ROOT)));
            if (ench != null) {
                meta.addEnchant(ench, Math.max(1, enchantmentLevel), true);
            }
        }
        stack.setItemMeta(meta);
        return stack;
    }

    /** Matches the recipe result, including potion type and enchantment when configured. */
    public boolean matches(ItemStack result) {
        if (result == null || result.getType() != material) {
            return false;
        }
        if (result.getAmount() != Math.max(1, amount)) {
            return false;
        }
        ItemMeta meta = result.getItemMeta();
        if (potionType != null) {
            if (!(meta instanceof PotionMeta potion)) {
                return false;
            }
            PotionType expected;
            try {
                expected = PotionType.valueOf(potionType.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return false;
            }
            return potion.getBasePotionType() == expected;
        }
        if (enchantment != null) {
            if (meta == null) {
                return false;
            }
            Map<Enchantment, Integer> enchants = meta.getEnchants();
            for (Map.Entry<Enchantment, Integer> entry : enchants.entrySet()) {
                if (entry.getKey().getKey().getKey().equalsIgnoreCase(enchantment.trim())
                        && entry.getValue() >= Math.max(1, enchantmentLevel)) {
                    return true;
                }
            }
            return false;
        }
        return meta == null || meta.getEnchants().isEmpty();
    }

    public String targetId() {
        return material.getKey().toString();
    }

    /** Stable key for the per-player daily purchase counter. */
    public String key() {
        StringBuilder key = new StringBuilder(material.name());
        key.append(':').append(Math.max(1, amount));
        if (potionType != null) {
            key.append(":potion=").append(potionType.trim().toUpperCase(Locale.ROOT));
        }
        if (enchantment != null) {
            key.append(":enchant=")
                    .append(enchantment.trim().toLowerCase(Locale.ROOT))
                    .append(':')
                    .append(Math.max(1, enchantmentLevel));
        }
        return key.toString();
    }
}
