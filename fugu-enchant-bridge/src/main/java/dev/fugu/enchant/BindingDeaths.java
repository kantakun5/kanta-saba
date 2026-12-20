package dev.fugu.enchant;

import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Binding stickiness: need {@code max(1, soft/2)} deaths before the curse lifts (0.5×soft).
 * PDC tracks remaining deaths; missing PDC is treated as freshly bound.
 */
public final class BindingDeaths {
    public static final String PDC_KEY = "binding_deaths_left";

    private BindingDeaths() {}

    /** Deaths required before Binding releases: {@code max(1, soft/2)}. */
    public static int deathsRequired(int softLevel) {
        if (softLevel <= 0) {
            return 0;
        }
        return Math.max(1, softLevel / 2);
    }

    /**
     * Writes remaining-death PDC when Binding is present but counter is missing/invalid. Safe to call
     * often (lore refresh, death keep).
     */
    public static void ensureInitialized(ItemStack stack, int softLevel, JavaPlugin plugin) {
        if (stack == null
                || plugin == null
                || softLevel <= 0
                || EnchantLevels.level(stack, Enchantment.BINDING_CURSE) <= 0) {
            return;
        }
        int required = deathsRequired(softLevel);
        if (required <= 0) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        Integer v = meta.getPersistentDataContainer().get(key(plugin), PersistentDataType.INTEGER);
        if (v == null || v <= 0 || v > required) {
            setRemaining(stack, required, plugin);
        }
    }

    /**
     * No-write remaining-deaths read (B-243a): never initializes PDC. {@code stack==null ||
     * plugin==null || softLevel<=0} returns 0; missing/{@code <=0}/{@code >required} returns
     * {@code required}; otherwise the raw stored value.
     */
    public static int remainingReadOnly(ItemStack stack, int softLevel, JavaPlugin plugin) {
        if (stack == null || plugin == null || softLevel <= 0) {
            return 0;
        }
        int required = deathsRequired(softLevel);
        if (required <= 0) {
            return 0;
        }
        if (!stack.hasItemMeta()) {
            return required;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return required;
        }
        Integer v = meta.getPersistentDataContainer().get(key(plugin), PersistentDataType.INTEGER);
        if (v == null || v <= 0 || v > required) {
            return required;
        }
        return v;
    }

    public static int remaining(ItemStack stack, int softLevel, JavaPlugin plugin) {
        if (stack == null || plugin == null || softLevel <= 0) {
            return 0;
        }
        ensureInitialized(stack, softLevel, plugin);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return deathsRequired(softLevel);
        }
        Integer v = meta.getPersistentDataContainer().get(key(plugin), PersistentDataType.INTEGER);
        if (v == null || v <= 0) {
            return deathsRequired(softLevel);
        }
        return v;
    }

    /**
     * Consume one death charge. Returns remaining after consume. When 0, Binding is stripped from
     * the stack.
     */
    public static int consumeDeath(ItemStack stack, int softLevel, JavaPlugin plugin) {
        if (stack == null || plugin == null || softLevel <= 0) {
            return 0;
        }
        ensureInitialized(stack, softLevel, plugin);
        int before = remaining(stack, softLevel, plugin);
        int left = before - 1;
        if (left > 0) {
            setRemaining(stack, left, plugin);
            return left;
        }
        clearRemaining(stack, plugin);
        stripBinding(stack);
        return 0;
    }

    public static void setRemaining(ItemStack stack, int left, JavaPlugin plugin) {
        if (stack == null || plugin == null) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.getPersistentDataContainer()
                .set(key(plugin), PersistentDataType.INTEGER, Math.max(0, left));
        stack.setItemMeta(meta);
    }

    public static void clearRemaining(ItemStack stack, JavaPlugin plugin) {
        if (stack == null || plugin == null || !stack.hasItemMeta()) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.getPersistentDataContainer().remove(key(plugin));
        stack.setItemMeta(meta);
    }

    static void stripBinding(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return;
        }
        stack.removeEnchantment(Enchantment.BINDING_CURSE);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        boolean changed = false;
        // B-109c keeps one true-level key per enchantment; remove it too or the stripped curse
        // would still be read by EnchantLevels.
        NamespacedKey perEnchant = EnchantTrueLevels.keyFor(Enchantment.BINDING_CURSE);
        if (perEnchant != null
                && meta.getPersistentDataContainer()
                        .has(perEnchant, PersistentDataType.INTEGER)) {
            meta.getPersistentDataContainer().remove(perEnchant);
            changed = true;
        }
        if (EnchantTrueLevels.TRUE_KEY != null && EnchantTrueLevels.TRUE_LEVEL != null) {
            String storedKey =
                    meta.getPersistentDataContainer()
                            .get(EnchantTrueLevels.TRUE_KEY, PersistentDataType.STRING);
            if (storedKey != null
                    && EnchantTrueLevels.matches(Enchantment.BINDING_CURSE, storedKey)) {
                meta.getPersistentDataContainer().remove(EnchantTrueLevels.TRUE_KEY);
                meta.getPersistentDataContainer().remove(EnchantTrueLevels.TRUE_LEVEL);
                changed = true;
            }
        }
        if (changed) {
            stack.setItemMeta(meta);
        }
    }

    static NamespacedKey key(JavaPlugin plugin) {
        return new NamespacedKey(plugin, PDC_KEY);
    }
}
