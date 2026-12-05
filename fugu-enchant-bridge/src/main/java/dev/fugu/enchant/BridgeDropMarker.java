package dev.fugu.enchant;

import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/** Tags ground items so Bridge enchants (incl. true-level PDC) survive pickup. */
public final class BridgeDropMarker {
    public static final NamespacedKey SNAPSHOT =
            NamespacedKey.fromString("fugu:bridge_drop_snapshot");

    private BridgeDropMarker() {}

    /** Bridge-enchanted drops (including enchanted books); silk-touch-only tools are ignored. */
    public static boolean qualifies(ItemStack stack) {
        if (!EnchantLevels.hasAny(stack)) {
            return false;
        }
        return qualifiesEnchants(EnchantStatLore.enchantsOf(stack));
    }

    static boolean qualifiesEnchants(java.util.Map<Enchantment, Integer> enchants) {
        if (enchants == null || enchants.isEmpty()) {
            return false;
        }
        return !(enchants.size() == 1 && enchants.containsKey(Enchantment.SILK_TOUCH));
    }

    public static void mark(org.bukkit.entity.Item entity, ItemStack stack) {
        if (SNAPSHOT == null || entity == null || stack == null) {
            return;
        }
        entity.getPersistentDataContainer()
                .set(SNAPSHOT, PersistentDataType.BYTE_ARRAY, stack.serializeAsBytes());
        entity.setUnlimitedLifetime(true);
    }

    public static boolean isMarked(org.bukkit.entity.Item entity) {
        return entity != null
                && SNAPSHOT != null
                && entity.getPersistentDataContainer().has(SNAPSHOT, PersistentDataType.BYTE_ARRAY);
    }

    public static ItemStack restore(org.bukkit.entity.Item entity) {
        if (entity == null || SNAPSHOT == null) {
            return null;
        }
        byte[] bytes =
                entity.getPersistentDataContainer().get(SNAPSHOT, PersistentDataType.BYTE_ARRAY);
        if (bytes == null || bytes.length == 0) {
            return entity.getItemStack();
        }
        return ItemStack.deserializeBytes(bytes);
    }

    public static void clear(org.bukkit.entity.Item entity) {
        if (entity == null || SNAPSHOT == null) {
            return;
        }
        entity.getPersistentDataContainer().remove(SNAPSHOT);
    }
}
