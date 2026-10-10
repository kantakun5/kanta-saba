package dev.fugu.enchant;

import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Infinity free-use budget on non-bow stacks: max = soft × usesPerSoft. */
public final class InfinityUses {
    public static final String PDC_USED = "infinity_uses_used";

    private InfinityUses() {}

    public static int budget(int soft, int usesPerSoft) {
        if (soft <= 0 || usesPerSoft <= 0) {
            return 0;
        }
        long v = (long) soft * (long) usesPerSoft;
        return (int) Math.min(Integer.MAX_VALUE, v);
    }

    public static int used(ItemStack stack, JavaPlugin plugin) {
        if (stack == null || plugin == null) {
            return 0;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return 0;
        }
        Integer v = meta.getPersistentDataContainer().get(key(plugin), PersistentDataType.INTEGER);
        return v == null ? 0 : Math.max(0, v);
    }

    public static int remaining(ItemStack stack, int soft, int usesPerSoft, JavaPlugin plugin) {
        return Math.max(0, budget(soft, usesPerSoft) - used(stack, plugin));
    }

    /**
     * Spends one free use if budget remains. Mutates stack PDC. Returns false if no budget (caller
     * should let vanilla consume).
     */
    public static boolean trySpend(ItemStack stack, int soft, int usesPerSoft, JavaPlugin plugin) {
        int max = budget(soft, usesPerSoft);
        if (max <= 0 || stack == null || plugin == null) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        int already = used(stack, plugin);
        if (already >= max) {
            return false;
        }
        meta.getPersistentDataContainer().set(key(plugin), PersistentDataType.INTEGER, already + 1);
        stack.setItemMeta(meta);
        return true;
    }

    static NamespacedKey key(JavaPlugin plugin) {
        return new NamespacedKey(plugin, PDC_USED);
    }

    /**
     * True when placing this stack will refund via Infinity (free budget left). Such placements must
     * not use placed-enchant snapshots or break restores a duplicate.
     */
    public static boolean hasFreePlace(
            ItemStack stack, int soft, int usesPerSoft, JavaPlugin plugin) {
        if (stack == null || stack.getType().isAir() || plugin == null || soft <= 0) {
            return false;
        }
        return remaining(stack, soft, usesPerSoft, plugin) > 0;
    }
}
