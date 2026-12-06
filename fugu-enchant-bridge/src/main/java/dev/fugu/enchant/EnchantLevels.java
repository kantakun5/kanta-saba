package dev.fugu.enchant;

import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Reads enchant levels from any ItemStack (including non-vanilla targets). */
public final class EnchantLevels {
    private EnchantLevels() {}

    public static int level(ItemStack stack, Enchantment enchantment) {
        if (stack == null || GachaPrizeTag.isAir(stack.getType()) || enchantment == null) {
            return 0;
        }
        int trueLevel = EnchantTrueLevels.level(stack, enchantment);
        if (trueLevel > 0) {
            return trueLevel;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack.getEnchantmentLevel(enchantment);
        }
        Integer stored = meta.getEnchants().get(enchantment);
        if (stored != null && stored > 0) {
            return stored;
        }
        return stack.getEnchantmentLevel(enchantment);
    }

    public static boolean hasAny(ItemStack stack) {
        if (stack == null || GachaPrizeTag.isAir(stack.getType())) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && !meta.getEnchants().isEmpty();
    }
}
