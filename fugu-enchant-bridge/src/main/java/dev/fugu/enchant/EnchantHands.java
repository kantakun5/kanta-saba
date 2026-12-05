package dev.fugu.enchant;

import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;

/**
 * Main/off and armor combining. All families combine additively ({@link #mainOffSum} / {@link
 * #gearPowerSum}) using {@code long} arithmetic clamped to {@link Integer#MAX_VALUE}.
 */
public final class EnchantHands {
    private EnchantHands() {}

    /**
     * Compatibility alias for {@link #mainOffSum(Player, Enchantment, int)} (additive main + off
     * + consumed, zero multiplication).
     */
    public static int mainOffProduct(Player player, Enchantment enchantment, int softCap) {
        return mainOffSum(player, enchantment, softCap);
    }

    /** Higher of main/off soft levels, capped at {@code softCap} (no product). */
    public static int mainOffMax(Player player, Enchantment enchantment, int softCap) {
        if (player == null || enchantment == null) {
            return 0;
        }
        int main =
                soft(
                        EnchantLevels.level(player.getInventory().getItemInMainHand(), enchantment),
                        softCap);
        int off =
                soft(
                        EnchantLevels.level(player.getInventory().getItemInOffHand(), enchantment),
                        softCap);
        int best = Math.max(main, off);
        if (softCap <= 0 || softCap == Integer.MAX_VALUE) {
            return addConsumed(player, enchantment, softCap, best);
        }
        return addConsumed(player, enchantment, softCap, Math.min(softCap, best));
    }

    /** Soft-capped sum of main + off (defense-safe stacking). */
    public static int mainOffSum(Player player, Enchantment enchantment, int softCap) {
        if (player == null || enchantment == null) {
            return 0;
        }
        int main =
                soft(
                        EnchantLevels.level(player.getInventory().getItemInMainHand(), enchantment),
                        softCap);
        int off =
                soft(
                        EnchantLevels.level(player.getInventory().getItemInOffHand(), enchantment),
                        softCap);
        return sumWithConsumed(main, off, consumed(player, enchantment, softCap));
    }

    static int sumHandsLevels(int mainRaw, int offRaw, int consumedRaw, int softCap) {
        return sumWithConsumed(soft(mainRaw, softCap), soft(offRaw, softCap), soft(consumedRaw, softCap));
    }

    private static int sumWithConsumed(int mainSoft, int offSoft, int consumedSoft) {
        long sum = (long) Math.max(0, mainSoft) + (long) Math.max(0, offSoft) + (long) Math.max(0, consumedSoft);
        return (int) Math.min(Integer.MAX_VALUE, sum);
    }

    /**
     * Soft true-level for Bridge effects. When {@code vanillaSlot} and vanilla can apply this
     * enchant on the item, subtract the vanilla-stored soft level so Bridge only adds headroom
     * (true Lv on real armor/boots). Blocks and non-enchantable targets always use full true soft.
     */
    public static int effectSoft(
            ItemStack stack, Enchantment enchantment, int softCap, boolean vanillaSlot) {
        if (stack == null
                || enchantment == null
                || stack.getType().isAir()
                || isUnappliedBook(stack)) {
            return 0;
        }
        int trueSoft = soft(EnchantLevels.level(stack, enchantment), softCap);
        if (trueSoft <= 0) {
            return 0;
        }
        if (!vanillaSlot || stack.getType().isBlock()) {
            return trueSoft;
        }
        try {
            if (!enchantment.canEnchantItem(stack)) {
                return trueSoft;
            }
        } catch (Throwable ignored) {
            return trueSoft;
        }
        int vanillaSoft = soft(stack.getEnchantmentLevel(enchantment), softCap);
        return extraAboveVanilla(trueSoft, vanillaSoft);
    }

    /** {@code max(0, trueSoft - vanillaSoft)} — Bridge headroom above vanilla-applied level. */
    public static int extraAboveVanilla(int trueSoft, int vanillaSoft) {
        return Math.max(0, trueSoft - Math.max(0, vanillaSoft));
    }

    /** Sum of Bridge headroom on worn armor (true Lv − vanilla store when vanilla applies). */
    public static int armorSum(Player player, Enchantment enchantment, int softCap) {
        if (player == null || enchantment == null) {
            return 0;
        }
        long sum = 0;
        for (ItemStack armor : player.getInventory().getArmorContents()) {
            sum += effectSoft(armor, enchantment, softCap, true);
        }
        return (int) Math.min(Integer.MAX_VALUE, sum);
    }

    /** Compatibility alias for {@link #gearPowerSum(Player, Enchantment, int)} (additive). */
    public static int gearPower(Player player, Enchantment enchantment, int softCap) {
        return gearPowerSum(player, enchantment, softCap);
    }

    /** Armor (true−vanilla headroom) + hands, all additive. */
    public static int gearPowerSum(Player player, Enchantment enchantment, int softCap) {
        if (player == null || enchantment == null) {
            return 0;
        }
        long sum = armorSum(player, enchantment, softCap);
        sum += mainOffSum(player, enchantment, softCap);
        return (int) Math.min(Integer.MAX_VALUE, sum);
    }

    /** Consumed food/potion enchant, soft-capped so one meal cannot exceed the gear cap. */
    static int consumed(Player player, Enchantment enchantment, int softCap) {
        if (player == null || enchantment == null) {
            return 0;
        }
        return soft(ConsumedEnchantStore.level(player, enchantment), softCap);
    }

    private static int addConsumed(
            Player player, Enchantment enchantment, int softCap, int current) {
        long sum = (long) Math.max(0, current) + (long) consumed(player, enchantment, softCap);
        return (int) Math.min(Integer.MAX_VALUE, sum);
    }

    private static boolean isUnappliedBook(ItemStack stack) {
        if (stack.getType() == Material.ENCHANTED_BOOK) {
            return true;
        }
        return stack.hasItemMeta() && stack.getItemMeta() instanceof EnchantmentStorageMeta;
    }

    public static int soft(int level, int softCap) {
        if (level <= 0) {
            return 0;
        }
        if (softCap <= 0 || softCap == Integer.MAX_VALUE) {
            return level;
        }
        return Math.min(softCap, level);
    }
}
