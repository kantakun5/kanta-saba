package dev.fugu.enchant;

import io.papermc.paper.datacomponent.DataComponentTypes;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Unbreaking as real max-durability multiplier: {@code targetMax = baseMax × (1 + soft)}. Stores
 * vanilla/base max in PDC so re-application does not compound.
 */
public final class UnbreakingDurability {
    public static final String PDC_KEY = "unbreaking_base_max";

    private UnbreakingDurability() {}

    /** No-mutation durability projection (B-243a section 2.1 item 6): mirrors {@link #apply}. */
    public record DurabilityInspection(
            boolean damageable,
            int rawDamage,
            int rawMaxDamage,
            int projectedDamage,
            int projectedMaxDamage,
            boolean needsNormalization) {}

    /**
     * Computes the {@link #apply} outcome without touching the stack. {@code soft <= 0} fixes
     * {@code needsNormalization=false} and projected==raw; otherwise the valid stored base max (if
     * any) drives {@code targetMax = baseMax * (soft + 1)} and the projected damage is the
     * resized wear under the new pool.
     */
    public static DurabilityInspection inspectReadOnly(ItemStack stack, int soft, JavaPlugin plugin) {
        DurabilityInspection notDamageable = new DurabilityInspection(false, 0, 0, 0, 0, false);
        if (stack == null || stack.getType().isAir() || plugin == null) {
            return notDamageable;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof Damageable damageable)) {
            return notDamageable;
        }
        int base = materialDefaultMax(stack.getType());
        if (base <= 0) {
            return notDamageable;
        }
        int rawDamage = damageable.hasDamage() ? damageable.getDamage() : 0;
        int rawMax = damageable.hasMaxDamage() ? damageable.getMaxDamage() : base;
        if (soft <= 0) {
            return new DurabilityInspection(true, rawDamage, rawMax, rawDamage, rawMax, false);
        }
        Integer storedBase =
                meta.getPersistentDataContainer().get(baseKey(plugin), PersistentDataType.INTEGER);
        boolean hasValidBase = storedBase != null && storedBase > 0;
        int baseMax = hasValidBase ? storedBase : rawMax;
        int targetMax = targetMax(baseMax, soft);
        int projectedDamage =
                rawMax == targetMax
                        ? rawDamage
                        : damageAfterResize(rawMax, rawDamage, baseMax, targetMax);
        boolean needsNormalization =
                !damageable.hasMaxDamage()
                        || rawMax != targetMax
                        || !hasValidBase
                        || projectedDamage != rawDamage;
        return new DurabilityInspection(
                true, rawDamage, rawMax, projectedDamage, targetMax, needsNormalization);
    }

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
        if (oldMax == target
                && damageable.hasMaxDamage()
                && meta.getPersistentDataContainer()
                        .has(baseKey(plugin), PersistentDataType.INTEGER)) {
            int corrected = damageAfterResize(oldMax, oldDamage, base, target);
            if (corrected == oldDamage) {
                return false;
            }
        }
        int newDamage = damageAfterResize(oldMax, oldDamage, base, target);
        damageable.setMaxDamage(target);
        damageable.setDamage(newDamage);
        damageable
                .getPersistentDataContainer()
                .set(baseKey(plugin), PersistentDataType.INTEGER, base);
        stack.setItemMeta(meta);
        return true;
    }

    /**
     * Restores an item's max durability back to its base max when Unbreaking is removed (e.g.
     * grindstone), scaling remaining durability proportionally and clearing {@code
     * unbreaking_base_max}.
     */
    public static boolean resetToBase(ItemStack stack, JavaPlugin plugin) {
        if (stack == null || stack.getType().isAir() || plugin == null || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof Damageable damageable)) {
            return false;
        }
        if (!resetToBaseMeta(damageable, materialDefaultMax(stack.getType()), baseKey(plugin))) {
            return false;
        }
        stack.setItemMeta(meta);
        return true;
    }

    static boolean resetToBaseMeta(
            Damageable damageable, int matDefault, NamespacedKey baseKey) {
        if (damageable == null || baseKey == null) {
            return false;
        }
        PersistentDataContainer pdc = damageable.getPersistentDataContainer();
        if (!pdc.has(baseKey, PersistentDataType.INTEGER)) {
            return false;
        }
        Integer storedBase = pdc.get(baseKey, PersistentDataType.INTEGER);
        if (storedBase == null) {
            return false;
        }
        if (storedBase <= 0) {
            pdc.remove(baseKey);
            return true;
        }
        int base = matDefault > 0 ? matDefault : storedBase;
        if (base <= 0) {
            return false;
        }
        int oldMax = damageable.hasMaxDamage() ? damageable.getMaxDamage() : base;
        int oldDamage = damageable.hasDamage() ? damageable.getDamage() : 0;
        int newDamage = damageAfterResize(oldMax, oldDamage, base, base);
        if (matDefault > 0) {
            damageable.setMaxDamage(null);
        } else {
            damageable.setMaxDamage(base);
        }
        damageable.setDamage(newDamage);
        pdc.remove(baseKey);
        return true;
    }

    /**
     * Maps wear to damage under an expanded (or restored) max pool, preserving durability fraction
     * {@code remaining / oldMax}.
     */
    static int damageAfterResize(int oldMax, int oldDamage, int base, int target) {
        if (target <= 0) {
            return 0;
        }
        oldMax = Math.max(1, oldMax);
        oldDamage = Math.max(0, oldDamage);
        int remaining = Math.max(0, oldMax - oldDamage);
        double fraction = Math.min(1.0, (double) remaining / oldMax);
        int newRemaining = (int) Math.round(fraction * target);
        newRemaining = Math.max(0, Math.min(target, newRemaining));
        return target - newRemaining;
    }

    static NamespacedKey baseKey(JavaPlugin plugin) {
        return new NamespacedKey(plugin, PDC_KEY);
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
