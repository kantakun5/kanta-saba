package dev.fugu.enchant;

import io.papermc.paper.datacomponent.DataComponentTypes;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Unbreaking as real max-durability multiplier: {@code targetMax = baseMax × (1 + soft)}. Stores
 * vanilla/base max in PDC so re-application does not compound.
 */
public final class UnbreakingDurability {
    public static final String PDC_KEY = "unbreaking_base_max";
    public static final String PDC_RESIZED_V2 = "unbreaking_resized_v2";

    private UnbreakingDurability() {}

    /** Multiplier applied to base max durability. */
    public static int multiplier(int soft) {
        if (soft <= 0) {
            return 1;
        }
        return soft + 1;
    }

    public static int targetMax(int baseMax, int soft) {
        if (baseMax <= 0 || soft <= 0) {
            return Math.max(1, baseMax);
        }
        long v = (long) baseMax * (long) multiplier(soft);
        return (int) Math.min(Integer.MAX_VALUE, Math.max(1L, v));
    }

    /**
     * Ensures the stack's max damage matches soft Unbreaking. Returns true if meta changed.
     */
    public static boolean apply(ItemStack stack, int soft, JavaPlugin plugin) {
        if (stack == null || stack.getType().isAir() || plugin == null) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof Damageable damageable)) {
            return false;
        }
        int base = resolveBaseMax(stack, damageable, plugin);
        if (base <= 0) {
            return false;
        }
        int target = soft <= 0 ? base : targetMax(base, soft);
        int oldMax =
                damageable.hasMaxDamage()
                        ? damageable.getMaxDamage()
                        : materialDefaultMax(stack.getType());
        if (oldMax <= 0) {
            oldMax = base;
        }
        int oldDamage = damageable.hasDamage() ? damageable.getDamage() : 0;
        var pdc = meta.getPersistentDataContainer();
        boolean hasBase = pdc.has(baseKey(plugin), PersistentDataType.INTEGER);
        boolean migrated = pdc.has(resizedKey(plugin), PersistentDataType.BYTE);
        if (oldMax == target && damageable.hasMaxDamage() && hasBase && migrated) {
            return false;
        }
        boolean allowLegacyRepair = hasBase && !migrated;
        int newDamage = damageAfterResize(oldMax, oldDamage, base, target, allowLegacyRepair);
        damageable.setMaxDamage(target);
        damageable.setDamage(newDamage);
        pdc.set(baseKey(plugin), PersistentDataType.INTEGER, base);
        pdc.set(resizedKey(plugin), PersistentDataType.BYTE, (byte) 1);
        stack.setItemMeta(meta);
        return true;
    }

    /**
     * Maps wear to damage under an expanded max pool. Preserves the durability fraction when
     * resizing; never repairs an already-migrated pool.
     */
    static int damageAfterResize(int oldMax, int oldDamage, int base, int target) {
        return damageAfterResize(oldMax, oldDamage, base, target, true);
    }

    static int damageAfterResize(
            int oldMax, int oldDamage, int base, int target, boolean allowLegacyRepair) {
        if (target <= 0) {
            return 0;
        }
        oldMax = Math.max(1, oldMax);
        oldDamage = Math.max(0, oldDamage);
        base = Math.max(1, base);
        int remaining = Math.max(0, oldMax - oldDamage);
        double fraction;
        if (allowLegacyRepair && oldMax > base && oldMax == target && remaining <= base) {
            fraction = Math.min(1.0, (double) remaining / base);
        } else {
            fraction = Math.min(1.0, (double) remaining / oldMax);
        }
        int newRemaining = (int) Math.round(fraction * target);
        newRemaining = Math.max(0, Math.min(target, newRemaining));
        return target - newRemaining;
    }

    static NamespacedKey baseKey(JavaPlugin plugin) {
        return new NamespacedKey(plugin, PDC_KEY);
    }

    static NamespacedKey resizedKey(JavaPlugin plugin) {
        return new NamespacedKey(plugin, PDC_RESIZED_V2);
    }

    static int resolveBaseMax(ItemStack stack, Damageable damageable, JavaPlugin plugin) {
        Integer stored =
                damageable
                        .getPersistentDataContainer()
                        .get(baseKey(plugin), PersistentDataType.INTEGER);
        if (stored != null && stored > 0) {
            return stored;
        }
        int mat = materialDefaultMax(stack.getType());
        if (mat > 0) {
            return mat;
        }
        if (damageable.hasMaxDamage()) {
            return Math.max(1, damageable.getMaxDamage());
        }
        return 0;
    }

    static int materialDefaultMax(Material type) {
        if (type == null) {
            return 0;
        }
        try {
            Integer max = type.getDefaultData(DataComponentTypes.MAX_DAMAGE);
            return max == null ? 0 : Math.max(0, max);
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
