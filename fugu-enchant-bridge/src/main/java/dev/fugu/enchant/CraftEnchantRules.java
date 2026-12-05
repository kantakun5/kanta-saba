package dev.fugu.enchant;

import java.util.Set;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * Eligibility rules for craft enchant inheritance (ECO-C02).
 * Blocks multi-output recipes, compression/decompression recipes, and stackable items.
 */
final class CraftEnchantRules {
    private static final Set<String> EXCLUDED_MATERIALS =
            Set.of(
                    "IRON_BLOCK",
                    "GOLD_BLOCK",
                    "DIAMOND_BLOCK",
                    "EMERALD_BLOCK",
                    "NETHERITE_BLOCK",
                    "COAL_BLOCK",
                    "COPPER_BLOCK",
                    "EXPOSED_COPPER",
                    "WEATHERED_COPPER",
                    "OXIDIZED_COPPER",
                    "WAXED_COPPER_BLOCK",
                    "WAXED_EXPOSED_COPPER",
                    "WAXED_WEATHERED_COPPER",
                    "WAXED_OXIDIZED_COPPER",
                    "REDSTONE_BLOCK",
                    "LAPIS_BLOCK",
                    "QUARTZ_BLOCK",
                    "AMETHYST_BLOCK",
                    "RAW_IRON_BLOCK",
                    "RAW_GOLD_BLOCK",
                    "RAW_COPPER_BLOCK",
                    "IRON_INGOT",
                    "GOLD_INGOT",
                    "COPPER_INGOT",
                    "NETHERITE_INGOT",
                    "IRON_NUGGET",
                    "GOLD_NUGGET",
                    "WHEAT",
                    "HAY_BLOCK",
                    "BONE_BLOCK",
                    "BONE_MEAL",
                    "SLIME_BLOCK",
                    "SLIME_BALL",
                    "HONEY_BLOCK",
                    "DRIED_KELP_BLOCK",
                    "RESIN_BLOCK",
                    "COAL",
                    "DIAMOND",
                    "EMERALD",
                    "REDSTONE",
                    "LAPIS_LAZULI",
                    "RAW_IRON",
                    "RAW_GOLD",
                    "RAW_COPPER",
                    "GLOWSTONE",
                    "SNOW_BLOCK",
                    "PACKED_ICE",
                    "BLUE_ICE",
                    "DRIPSTONE_BLOCK",
                    "BAMBOO_BLOCK",
                    "STRIPPED_BAMBOO_BLOCK",
                    "MELON",
                    "MAGMA_BLOCK",
                    "NETHER_WART_BLOCK",
                    "WARPED_WART_BLOCK");

    private static final Set<String> SINGLE_STACK_EXACT =
            Set.of(
                    "BOW",
                    "CROSSBOW",
                    "TRIDENT",
                    "MACE",
                    "SHIELD",
                    "ELYTRA",
                    "FISHING_ROD",
                    "SHEARS",
                    "FLINT_AND_STEEL",
                    "BRUSH",
                    "SPYGLASS",
                    "CARROT_ON_A_STICK",
                    "WARPED_FUNGUS_ON_A_STICK",
                    "SHULKER_BOX",
                    "TURTLE_HELMET",
                    "WOLF_ARMOR",
                    "ENCHANTED_BOOK",
                    "WRITABLE_BOOK",
                    "WRITTEN_BOOK",
                    "POTION",
                    "SPLASH_POTION",
                    "LINGERING_POTION",
                    "MILK_BUCKET",
                    "WATER_BUCKET",
                    "LAVA_BUCKET",
                    "POWDER_SNOW_BUCKET",
                    "MINECART",
                    "CHEST_MINECART",
                    "FURNACE_MINECART",
                    "TNT_MINECART",
                    "HOPPER_MINECART",
                    "COMMAND_BLOCK_MINECART",
                    "SADDLE",
                    "TOTEM_OF_UNDYING");

    private static final Set<String> SINGLE_STACK_SUFFIXES =
            Set.of(
                    "_SWORD",
                    "_SPEAR",
                    "_PICKAXE",
                    "_AXE",
                    "_SHOVEL",
                    "_HOE",
                    "_HELMET",
                    "_CHESTPLATE",
                    "_LEGGINGS",
                    "_BOOTS",
                    "_HORSE_ARMOR",
                    "_SHULKER_BOX",
                    "_BOAT",
                    "_CHEST_BOAT",
                    "_RAFT",
                    "_CHEST_RAFT",
                    "_BED",
                    "_BANNER_PATTERN",
                    "_MUSIC_DISC");

    private CraftEnchantRules() {}

    static boolean isTransferable(ItemStack result) {
        if (result == null || result.getType().isAir()) {
            return false;
        }
        return isTransferable(result.getType(), result.getAmount(), safeMaxStackSize(result));
    }

    static boolean isTransferable(Material material, int amount) {
        return isTransferable(material, amount, safeMaxStackSize(material));
    }

    static boolean isTransferable(Material material, int amount, int maxStackSize) {
        if (material == null || amount != 1) {
            return false;
        }
        String name = material.name();
        if ("AIR".equals(name) || "CAVE_AIR".equals(name) || "VOID_AIR".equals(name)) {
            return false;
        }
        if (isExcludedMaterial(name)) {
            return false;
        }
        if (maxStackSize > 0) {
            return maxStackSize == 1;
        }
        return isSingleStackByName(name);
    }

    static boolean isExcludedMaterial(Material material) {
        return material != null && isExcludedMaterial(material.name());
    }

    private static boolean isExcludedMaterial(String name) {
        if (EXCLUDED_MATERIALS.contains(name)) {
            return true;
        }
        return name.endsWith("_COPPER_BLOCK")
                || name.endsWith("_RAW_BLOCK")
                || (name.startsWith("RAW_") && name.endsWith("_BLOCK"));
    }

    /** Offline-safe max stack size lookup by material name (returns 1 for single-stack gear/spears). */
    static int maxStackSizeOf(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return 64;
        }
        String normalized = materialName.trim().toUpperCase(java.util.Locale.ROOT);
        if (isSingleStackByName(normalized)) {
            return 1;
        }
        Material material = Material.matchMaterial(normalized);
        if (material != null) {
            int max = safeMaxStackSize(material);
            if (max > 0) {
                return max;
            }
        }
        return 64;
    }

    private static boolean isSingleStackByName(String name) {
        if (SINGLE_STACK_EXACT.contains(name)) {
            return true;
        }
        for (String suffix : SINGLE_STACK_SUFFIXES) {
            if (name.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    private static int safeMaxStackSize(ItemStack stack) {
        try {
            return stack.getMaxStackSize();
        } catch (Throwable ignored) {
            return safeMaxStackSize(stack.getType());
        }
    }

    private static int safeMaxStackSize(Material material) {
        if (material == null) {
            return -1;
        }
        try {
            return material.getMaxStackSize();
        } catch (Throwable ignored) {
            return -1;
        }
    }
}
