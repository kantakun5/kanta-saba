package dev.fugu.enchant;

import java.util.Set;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;

/**
 * Whitelist for Infinity block-place refunds (ECO-C04).
 * Only safe common building blocks without TileEntity/BlockState metadata may be refunded.
 */
final class InfinityPlacementRules {
    private static final Set<String> SAFE_EXACT_MATERIALS =
            Set.of(
                    "STONE",
                    "COBBLESTONE",
                    "MOSSY_COBBLESTONE",
                    "SMOOTH_STONE",
                    "STONE_BRICKS",
                    "MOSSY_STONE_BRICKS",
                    "CRACKED_STONE_BRICKS",
                    "CHISELED_STONE_BRICKS",
                    "GRANITE",
                    "POLISHED_GRANITE",
                    "DIORITE",
                    "POLISHED_DIORITE",
                    "ANDESITE",
                    "POLISHED_ANDESITE",
                    "DEEPSLATE",
                    "COBBLED_DEEPSLATE",
                    "POLISHED_DEEPSLATE",
                    "CHISELED_DEEPSLATE",
                    "DEEPSLATE_BRICKS",
                    "CRACKED_DEEPSLATE_BRICKS",
                    "DEEPSLATE_TILES",
                    "CRACKED_DEEPSLATE_TILES",
                    "TUFF",
                    "POLISHED_TUFF",
                    "CHISELED_TUFF",
                    "TUFF_BRICKS",
                    "CHISELED_TUFF_BRICKS",
                    "CALCITE",
                    "BASALT",
                    "POLISHED_BASALT",
                    "SMOOTH_BASALT",
                    "BLACKSTONE",
                    "POLISHED_BLACKSTONE",
                    "CHISELED_POLISHED_BLACKSTONE",
                    "POLISHED_BLACKSTONE_BRICKS",
                    "CRACKED_POLISHED_BLACKSTONE_BRICKS",
                    "SANDSTONE",
                    "CHISELED_SANDSTONE",
                    "CUT_SANDSTONE",
                    "SMOOTH_SANDSTONE",
                    "RED_SANDSTONE",
                    "CHISELED_RED_SANDSTONE",
                    "CUT_RED_SANDSTONE",
                    "SMOOTH_RED_SANDSTONE",
                    "NETHERRACK",
                    "NETHER_BRICKS",
                    "CRACKED_NETHER_BRICKS",
                    "CHISELED_NETHER_BRICKS",
                    "RED_NETHER_BRICKS",
                    "END_STONE",
                    "END_STONE_BRICKS",
                    "PURPUR_BLOCK",
                    "PURPUR_PILLAR",
                    "PRISMARINE",
                    "PRISMARINE_BRICKS",
                    "DARK_PRISMARINE",
                    "BRICKS",
                    "PACKED_MUD",
                    "MUD_BRICKS",
                    "RESIN_BRICKS",
                    "CHISELED_RESIN_BRICKS",
                    "TERRACOTTA",
                    "DIRT",
                    "COARSE_DIRT",
                    "ROOTED_DIRT",
                    "GRASS_BLOCK",
                    "PODZOL",
                    "MYCELIUM",
                    "MUD",
                    "MUDDY_MANGROVE_ROOTS",
                    "CLAY",
                    "SAND",
                    "RED_SAND",
                    "GRAVEL",
                    "SOUL_SAND",
                    "SOUL_SOIL",
                    "MOSS_BLOCK",
                    "PALE_MOSS_BLOCK",
                    "SNOW_BLOCK",
                    "GLASS",
                    "GLASS_PANE",
                    "TINTED_GLASS",
                    "BAMBOO_BLOCK",
                    "STRIPPED_BAMBOO_BLOCK",
                    "BAMBOO_MOSAIC");

    private static final Set<String> SAFE_WOOD_SPECIES =
            Set.of(
                    "OAK",
                    "SPRUCE",
                    "BIRCH",
                    "JUNGLE",
                    "ACACIA",
                    "DARK_OAK",
                    "MANGROVE",
                    "CHERRY",
                    "PALE_OAK",
                    "BAMBOO",
                    "CRIMSON",
                    "WARPED");

    private static final Set<String> SAFE_COLORS =
            Set.of(
                    "WHITE",
                    "ORANGE",
                    "MAGENTA",
                    "LIGHT_BLUE",
                    "YELLOW",
                    "LIME",
                    "PINK",
                    "GRAY",
                    "LIGHT_GRAY",
                    "CYAN",
                    "PURPLE",
                    "BLUE",
                    "BROWN",
                    "GREEN",
                    "RED",
                    "BLACK");

    private static final Set<String> SAFE_SHAPED_FAMILIES =
            Set.of(
                    "STONE",
                    "COBBLESTONE",
                    "MOSSY_COBBLESTONE",
                    "SMOOTH_STONE",
                    "STONE_BRICK",
                    "MOSSY_STONE_BRICK",
                    "GRANITE",
                    "POLISHED_GRANITE",
                    "DIORITE",
                    "POLISHED_DIORITE",
                    "ANDESITE",
                    "POLISHED_ANDESITE",
                    "COBBLED_DEEPSLATE",
                    "POLISHED_DEEPSLATE",
                    "DEEPSLATE_BRICK",
                    "DEEPSLATE_TILE",
                    "TUFF",
                    "POLISHED_TUFF",
                    "TUFF_BRICK",
                    "BLACKSTONE",
                    "POLISHED_BLACKSTONE",
                    "POLISHED_BLACKSTONE_BRICK",
                    "SANDSTONE",
                    "SMOOTH_SANDSTONE",
                    "CUT_SANDSTONE",
                    "RED_SANDSTONE",
                    "SMOOTH_RED_SANDSTONE",
                    "CUT_RED_SANDSTONE",
                    "BRICK",
                    "NETHER_BRICK",
                    "RED_NETHER_BRICK",
                    "END_STONE_BRICK",
                    "MUD_BRICK",
                    "RESIN_BRICK",
                    "PRISMARINE",
                    "PRISMARINE_BRICK",
                    "DARK_PRISMARINE",
                    "PURPUR",
                    "BAMBOO_MOSAIC");

    private InfinityPlacementRules() {}

    static boolean isSafeBuildingBlock(Material material, ItemStack stack) {
        if (material == null || !isSafeBuildingBlockMaterial(material)) {
            return false;
        }
        if (stack == null) {
            return true;
        }
        if (stack.getType() != material) {
            return false;
        }
        if (stack.hasItemMeta() && stack.getItemMeta() instanceof BlockStateMeta) {
            return false;
        }
        return true;
    }

    static boolean isSafeBuildingBlockMaterial(Material material) {
        if (material == null) {
            return false;
        }
        String name = material.name();
        if ("AIR".equals(name) || "CAVE_AIR".equals(name) || "VOID_AIR".equals(name)) {
            return false;
        }
        if (name.startsWith("INFESTED_")
                || name.startsWith("SUSPICIOUS_")
                || "PETRIFIED_OAK_SLAB".equals(name)) {
            return false;
        }
        if (SAFE_EXACT_MATERIALS.contains(name)) {
            return true;
        }
        if (isWoodBuildingBlock(name)) {
            return true;
        }
        if (isColoredBuildingBlock(name)) {
            return true;
        }
        return isShapedBuildingBlock(name);
    }

    private static boolean isWoodBuildingBlock(String name) {
        String bare = name.startsWith("STRIPPED_") ? name.substring("STRIPPED_".length()) : name;
        for (String species : SAFE_WOOD_SPECIES) {
            if (!bare.startsWith(species + "_")) {
                continue;
            }
            String suffix = bare.substring(species.length());
            if (name.startsWith("STRIPPED_")) {
                if (suffix.equals("_LOG")
                        || suffix.equals("_WOOD")
                        || suffix.equals("_STEM")
                        || suffix.equals("_HYPHAE")) {
                    return true;
                }
                continue;
            }
            if (suffix.equals("_PLANKS")
                    || suffix.equals("_LOG")
                    || suffix.equals("_WOOD")
                    || suffix.equals("_STEM")
                    || suffix.equals("_HYPHAE")
                    || suffix.equals("_STAIRS")
                    || suffix.equals("_SLAB")
                    || suffix.equals("_FENCE")
                    || suffix.equals("_FENCE_GATE")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isColoredBuildingBlock(String name) {
        for (String color : SAFE_COLORS) {
            if (!name.startsWith(color + "_")) {
                continue;
            }
            String suffix = name.substring(color.length());
            if (suffix.equals("_TERRACOTTA")
                    || suffix.equals("_GLAZED_TERRACOTTA")
                    || suffix.equals("_CONCRETE")
                    || suffix.equals("_CONCRETE_POWDER")
                    || suffix.equals("_STAINED_GLASS")
                    || suffix.equals("_STAINED_GLASS_PANE")
                    || suffix.equals("_WOOL")
                    || suffix.equals("_CARPET")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isShapedBuildingBlock(String name) {
        String family = null;
        if (name.endsWith("_STAIRS")) {
            family = name.substring(0, name.length() - "_STAIRS".length());
        } else if (name.endsWith("_SLAB")) {
            family = name.substring(0, name.length() - "_SLAB".length());
        } else if (name.endsWith("_WALL")) {
            family = name.substring(0, name.length() - "_WALL".length());
        }
        return family != null && SAFE_SHAPED_FAMILIES.contains(family);
    }
}
