package dev.fugu.villager;

import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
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
        int minTier,
        boolean basic,
        String special,
        String bagRarity) {

    public TraderItem(
            Material material,
            int amount,
            int stock,
            Long priceMinor,
            String potionType,
            String enchantment,
            int enchantmentLevel,
            int minTier) {
        this(
                material,
                amount,
                stock,
                priceMinor,
                potionType,
                enchantment,
                enchantmentLevel,
                minTier,
                false,
                null,
                null);
    }

    public boolean isBag() {
        return "bag".equalsIgnoreCase(special) && bagRarity != null && !bagRarity.isBlank();
    }

    public String normalizedBagRarity() {
        return bagRarity == null ? null : bagRarity.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * Creates the item stack to grant on purchase (non-bag) or a placeholder for recipe display.
     * Bag purchases must allocate real instances via {@link BagSoftDep#createEmptyBag(String)} only
     * after payment succeeds.
     */
    public ItemStack createStack() {
        if (isBag()) {
            return ItemStack.of(Material.BUNDLE, 1);
        }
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
            applyEnchantment(meta, ench, enchantmentLevel);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    static void applyEnchantment(ItemMeta meta, Enchantment ench, int level) {
        if (meta == null || ench == null) {
            return;
        }
        routeEnchantment(
                meta instanceof EnchantmentStorageMeta,
                ench,
                level,
                (e, lv) -> ((EnchantmentStorageMeta) meta).addStoredEnchant(e, lv, true),
                (e, lv) -> meta.addEnchant(e, lv, true));
    }

    static <E> void routeEnchantment(
            boolean isStorageBook,
            E enchantment,
            int level,
            BiConsumer<E, Integer> storedAdder,
            BiConsumer<E, Integer> directAdder) {
        if (enchantment == null) {
            return;
        }
        int lv = Math.max(1, level);
        if (isStorageBook) {
            storedAdder.accept(enchantment, lv);
        } else {
            directAdder.accept(enchantment, lv);
        }
    }

    /** Matches the recipe result, including potion type and enchantment when configured. */
    public boolean matches(ItemStack result) {
        if (isBag()) {
            return false;
        }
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
        return matchesEnchantmentMeta(meta, enchantment, enchantmentLevel);
    }

    static boolean matchesEnchantmentMeta(
            ItemMeta meta, String expectedEnchant, int minLevel) {
        if (expectedEnchant != null) {
            if (meta == null) {
                return false;
            }
            Map<Enchantment, Integer> enchants =
                    meta instanceof EnchantmentStorageMeta storage
                            ? storage.getStoredEnchants()
                            : meta.getEnchants();
            for (Map.Entry<Enchantment, Integer> entry : enchants.entrySet()) {
                if (entry.getKey().getKey().getKey().equalsIgnoreCase(expectedEnchant.trim())
                        && entry.getValue() >= Math.max(1, minLevel)) {
                    return true;
                }
            }
            return false;
        }
        if (meta == null) {
            return true;
        }
        boolean hasStored =
                meta instanceof EnchantmentStorageMeta storage
                        && !storage.getStoredEnchants().isEmpty();
        return meta.getEnchants().isEmpty() && !hasStored;
    }

    static boolean matchesEnchantNameMap(
            boolean isStorageBook,
            Map<String, Integer> directEnchants,
            Map<String, Integer> storedEnchants,
            String expectedEnchant,
            int minLevel) {
        if (expectedEnchant != null) {
            Map<String, Integer> target = isStorageBook ? storedEnchants : directEnchants;
            if (target == null) {
                return false;
            }
            for (Map.Entry<String, Integer> e : target.entrySet()) {
                if (e.getKey() != null
                        && e.getKey().equalsIgnoreCase(expectedEnchant.trim())
                        && e.getValue() != null
                        && e.getValue() >= Math.max(1, minLevel)) {
                    return true;
                }
            }
            return false;
        }
        boolean noDirect = directEnchants == null || directEnchants.isEmpty();
        boolean noStored = storedEnchants == null || storedEnchants.isEmpty();
        return noDirect && noStored;
    }

    public String targetId() {
        if (isBag()) {
            return "fugu:bag_" + bagRarity.trim().toLowerCase(Locale.ROOT);
        }
        return material.getKey().toString();
    }

    /** Stable key for the per-player daily purchase counter and global stock counter. */
    public String key() {
        StringBuilder key = new StringBuilder(material.name());
        key.append(':').append(Math.max(1, amount));
        if (isBag()) {
            key.append(":bag=").append(normalizedBagRarity());
        }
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
