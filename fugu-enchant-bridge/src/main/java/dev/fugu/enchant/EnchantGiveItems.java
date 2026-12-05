package dev.fugu.enchant;

import java.util.Locale;
import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

/** Builds admin-given enchant items with Bridge PDC + lore. */
public final class EnchantGiveItems {
    private EnchantGiveItems() {}

    public static ItemStack build(
            Material material,
            Enchantment enchant,
            int level,
            EnchantBridgeConfig config,
            JavaPlugin plugin,
            EnchantLoreService loreService) {
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(enchant, "enchant");
        int safeLevel = Math.max(1, level);
        ItemStack stack = new ItemStack(material, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }
        int storeLevel = EnchantTrueLevels.clampForVanillaStore(safeLevel);
        boolean isStorageBook = meta instanceof EnchantmentStorageMeta;
        if (meta instanceof EnchantmentStorageMeta storage) {
            storage.addStoredEnchant(enchant, storeLevel, true);
        } else {
            meta.addEnchant(enchant, storeLevel, true);
        }
        if (safeLevel > EnchantTrueLevels.VANILLA_STORE_CAP) {
            EnchantTrueLevels.write(meta, enchant, safeLevel);
        }
        stack.setItemMeta(meta);

        int soft = EnchantHands.soft(safeLevel, config.softCap(enchant));
        if (!isStorageBook && enchant.equals(Enchantment.BINDING_CURSE)) {
            BindingDeaths.ensureInitialized(stack, soft, plugin);
        }
        if (loreService != null) {
            loreService.refresh(stack);
        }
        return stack;
    }

    public static Material resolveMaterial(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        Material material = Material.matchMaterial(trimmed);
        if (material == null && !trimmed.contains(":")) {
            material = Material.matchMaterial(trimmed.toUpperCase(Locale.ROOT));
        }
        if (material == null || !allowedMaterial(material)) {
            return null;
        }
        return material;
    }

    public static Enchantment resolveEnchantment(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        NamespacedKey key =
                NamespacedKey.fromString(
                        trimmed.contains(":") ? trimmed : "minecraft:" + trimmed.toLowerCase(Locale.ROOT));
        if (key != null) {
            Enchantment byKey = Registry.ENCHANTMENT.get(key);
            if (byKey != null) {
                return byKey;
            }
        }
        for (Enchantment enchantment : Registry.ENCHANTMENT) {
            if (enchantment.getKey().getKey().equalsIgnoreCase(trimmed)
                    || enchantment.getKey().asString().equalsIgnoreCase(trimmed)) {
                return enchantment;
            }
        }
        return null;
    }

    public static boolean allowedMaterial(Material material) {
        Objects.requireNonNull(material, "material");
        String name = material.name();
        if ("AIR".equals(name) || "CAVE_AIR".equals(name) || "VOID_AIR".equals(name)) {
            return false;
        }
        if (name.endsWith("_SPAWN_EGG")) {
            return false;
        }
        boolean excluded =
                switch (name) {
                    case "BARRIER",
                            "LIGHT",
                            "STRUCTURE_VOID",
                            "STRUCTURE_BLOCK",
                            "JIGSAW",
                            "COMMAND_BLOCK",
                            "CHAIN_COMMAND_BLOCK",
                            "REPEATING_COMMAND_BLOCK",
                            "COMMAND_BLOCK_MINECART",
                            "DEBUG_STICK",
                            "KNOWLEDGE_BOOK",
                            "BEDROCK",
                            "END_PORTAL_FRAME",
                            "PETRIFIED_OAK_SLAB" -> true;
                    default -> false;
                };
        if (excluded) {
            return false;
        }
        try {
            return material.isItem();
        } catch (ExceptionInInitializerError | NoClassDefFoundError | IllegalStateException ex) {
            return true;
        }
    }
}
