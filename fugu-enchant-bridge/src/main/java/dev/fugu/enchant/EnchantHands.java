package dev.fugu.enchant;

import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Main/off and armor combining. Attack/tools often use {@link #mainOffProduct}; protection-family
 * uses {@link #mainOffSum} / {@link #gearPowerSum} so defense stays additive.
 */
public final class EnchantHands {
    private EnchantHands() {}

    /**
     * Product of main × off when both have the enchant; otherwise the non-zero hand. B-131: the
     * product is intentionally <b>not</b> clamped to {@code softCap} (2048×2048 = 4,194,304 stays).
     * Each effect exit applies its own cap.
     */
    public static int mainOffProduct(Player player, Enchantment enchantment, int softCap) {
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
        return addConsumed(player, enchantment, softCap, productOf(main, off, softCap));
    }

    /**
     * Two-hand product without the B-131 "softCap clamp" (the user rejected it: 2048×2048 must
     * stay 4,194,304). Only the long→int overflow is guarded so abnormal config cannot flip the
     * sign; effect exits apply their own caps.
     */
    static int productOf(int mainSoft, int offSoft, int softCap) {
        int main = Math.max(0, mainSoft);
        int off = Math.max(0, offSoft);
        if (main <= 0 || off <= 0) {
            return Math.max(main, off);
        }
        long prod = (long) main * (long) off;
        long max = softCap <= 0 ? Long.MAX_VALUE : (long) softCap * (long) softCap;
        return (int) Math.min(Integer.MAX_VALUE, Math.min(max, prod));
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
        long sum = (long) main + (long) off;
        return addConsumed(player, enchantment, softCap, (int) Math.min(Integer.MAX_VALUE, sum));
    }

    /**
     * Soft true-level for Bridge effects. When {@code vanillaSlot} and vanilla can apply this
     * enchant on the item, subtract the vanilla-stored soft level so Bridge only adds headroom
     * (true Lv on real armor/boots). Blocks and non-enchantable targets always use full true soft.
     */
    public static int effectSoft(
            ItemStack stack, Enchantment enchantment, int softCap, boolean vanillaSlot) {
        if (stack == null || enchantment == null || stack.getType().isAir()) {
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

    /**
     * Armor sum + main/off product. If both armor and hands contribute, those two groups also
     * multiply (chaos stacking). Prefer {@link #gearPowerSum} for protection-family.
     */
    public static int gearPower(Player player, Enchantment enchantment, int softCap) {
        int armor = armorSum(player, enchantment, softCap);
        int hands = mainOffProduct(player, enchantment, softCap);
        if (armor > 0 && hands > 0) {
            long prod = (long) armor * (long) hands;
            long max = softCap <= 0 ? Long.MAX_VALUE : (long) softCap * (long) softCap;
            return (int) Math.min(Integer.MAX_VALUE, Math.min(max, prod));
        }
        return Math.max(armor, hands);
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
        long sum = (long) Math.max(0, current) + consumed(player, enchantment, softCap);
        return (int) Math.min(Integer.MAX_VALUE, sum);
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
