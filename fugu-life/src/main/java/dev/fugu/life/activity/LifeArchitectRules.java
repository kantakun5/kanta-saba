package dev.fugu.life.activity;

import java.util.Locale;
import java.util.Set;

/**
 * Pure building-block classification for architect placement rewards
 * (B-245b Slice 3, user-confirmed scope): stone/brick variants, processed
 * wood (planks, stairs, slabs, fences, gates, doors, trapdoors, ordinary
 * pressure plates, buttons, signs), glass/panes, concrete, terracotta/glazed
 * terracotta, wool/carpets and copper/quartz/purpur/prismarine/blackstone/
 * deepslate/tuff/sandstone building variants.
 *
 * <p>Implemented as an explicit deny-first layer (logs/wood/stems/hyphae,
 * ores, raw/resource blocks, loose soil, functional/storage blocks and
 * air/fluids) plus an explicit allow set and building-family suffix
 * patterns. Anything unlisted defaults to {@code false}.
 */
public final class LifeArchitectRules {

    private static final String[] DENIED_SUFFIXES = {
            "_LOG", "_WOOD", "_STEM", "_HYPHAE", "_ORE", "_LEAVES", "_SHULKER_BOX"
    };

    private static final String[] ALLOWED_SUFFIXES = {
            "_PLANKS", "_STAIRS", "_SLAB", "_WALL", "_FENCE", "_FENCE_GATE",
            "_DOOR", "_TRAPDOOR", "_PRESSURE_PLATE", "_BUTTON", "_SIGN",
            "_GLASS", "_GLASS_PANE", "_CONCRETE_POWDER", "_CONCRETE",
            "_TERRACOTTA", "_WOOL", "_CARPET", "_BRICKS", "_PILLAR"
    };

    private static final Set<String> DENIED_EXACT = Set.of(
            "AIR", "WATER", "LAVA", "CAVE_AIR", "VOID_AIR",
            "BAMBOO_BLOCK", "MUSHROOM_STEM",
            "IRON_BLOCK", "GOLD_BLOCK", "DIAMOND_BLOCK", "COAL_BLOCK",
            "REDSTONE_BLOCK", "LAPIS_BLOCK", "EMERALD_BLOCK", "NETHERITE_BLOCK",
            "RAW_IRON_BLOCK", "RAW_GOLD_BLOCK", "RAW_COPPER_BLOCK",
            "ANCIENT_DEBRIS",
            "DIRT", "GRASS_BLOCK", "COARSE_DIRT", "ROOTED_DIRT", "DIRT_PATH",
            "FARMLAND", "SAND", "RED_SAND", "GRAVEL", "CLAY", "MUD",
            "PACKED_MUD", "MUDDY_MANGROVE_ROOTS", "MYCELIUM", "PODZOL",
            "SOUL_SAND", "SOUL_SOIL", "SNOW", "SNOW_BLOCK", "POWDER_SNOW",
            "MOSS_BLOCK", "PALE_MOSS_BLOCK", "MOSS_CARPET", "PALE_MOSS_CARPET",
            "NETHERRACK", "MAGMA_BLOCK",
            "CHEST", "TRAPPED_CHEST", "BARREL", "ENDER_CHEST",
            "CRAFTING_TABLE", "FURNACE", "BLAST_FURNACE", "SMOKER",
            "BREWING_STAND", "ENCHANTING_TABLE", "BEACON", "SPAWNER",
            // Weighted pressure plates are redstone devices, unlike the
            // ordinary wooden/stone pressure plates allowed by suffix below.
            "LIGHT_WEIGHTED_PRESSURE_PLATE", "HEAVY_WEIGHTED_PRESSURE_PLATE");

    private static final Set<String> ALLOWED_EXACT = Set.of(
            // Stone / deepslate / tuff / blackstone / basalt families.
            "STONE", "COBBLESTONE", "MOSSY_COBBLESTONE", "STONE_BRICKS",
            "MOSSY_STONE_BRICKS", "CRACKED_STONE_BRICKS", "CHISELED_STONE_BRICKS",
            "SMOOTH_STONE", "ANDESITE", "POLISHED_ANDESITE", "DIORITE",
            "POLISHED_DIORITE", "GRANITE", "POLISHED_GRANITE", "DEEPSLATE",
            "COBBLED_DEEPSLATE", "POLISHED_DEEPSLATE", "DEEPSLATE_BRICKS",
            "CRACKED_DEEPSLATE_BRICKS", "DEEPSLATE_TILES",
            "CRACKED_DEEPSLATE_TILES", "CHISELED_DEEPSLATE", "TUFF",
            "POLISHED_TUFF", "TUFF_BRICKS", "CHISELED_TUFF", "BLACKSTONE",
            "POLISHED_BLACKSTONE", "POLISHED_BLACKSTONE_BRICKS",
            "CHISELED_BLACKSTONE", "CRACKED_POLISHED_BLACKSTONE_BRICKS",
            "BASALT", "POLISHED_BASALT", "SMOOTH_BASALT", "CALCITE",
            "DRIPSTONE_BLOCK", "END_STONE", "END_STONE_BRICKS",
            // Brick families (mud/resin bricks are crafted building blocks,
            // distinct from the denied loose MUD soil above).
            "BRICKS", "NETHER_BRICKS", "RED_NETHER_BRICKS",
            "CRACKED_NETHER_BRICKS", "CHISELED_NETHER_BRICKS",
            "MUD_BRICKS", "RESIN_BRICKS",
            // Prismarine / quartz / purpur families.
            "PRISMARINE", "PRISMARINE_BRICKS", "DARK_PRISMARINE",
            "SEA_LANTERN", "QUARTZ_BLOCK", "QUARTZ_BRICKS", "QUARTZ_PILLAR",
            "CHISELED_QUARTZ_BLOCK", "SMOOTH_QUARTZ", "PURPUR_BLOCK",
            "PURPUR_PILLAR", "CHISELED_PURPUR",
            // Sandstone families (the loose SAND/RED_SAND soils stay denied).
            "SANDSTONE", "CUT_SANDSTONE", "CHISELED_SANDSTONE",
            "SMOOTH_SANDSTONE", "RED_SANDSTONE", "CUT_RED_SANDSTONE",
            "CHISELED_RED_SANDSTONE", "SMOOTH_RED_SANDSTONE",
            // Plain glass / terracotta bases without a family suffix.
            "GLASS", "GLASS_PANE", "TERRACOTTA",
            // Copper building family (copper ore / ingots stay denied).
            "COPPER_BLOCK", "CUT_COPPER", "EXPOSED_CUT_COPPER",
            "WEATHERED_CUT_COPPER", "OXIDIZED_CUT_COPPER", "EXPOSED_COPPER",
            "WEATHERED_COPPER", "OXIDIZED_COPPER", "CHISELED_COPPER",
            "EXPOSED_CHISELED_COPPER", "WEATHERED_CHISELED_COPPER",
            "OXIDIZED_CHISELED_COPPER", "COPPER_GRATE",
            "EXPOSED_COPPER_GRATE", "WEATHERED_COPPER_GRATE",
            "OXIDIZED_COPPER_GRATE");

    private LifeArchitectRules() {
    }

    private static String normalize(String value) {
        return value == null ? null : value.trim().toUpperCase(Locale.ROOT);
    }

    /** Whether {@code materialName} is a rewardable building/decorative block. */
    public static boolean isBuildingBlock(String materialName) {
        String normalized = normalize(materialName);
        if (normalized == null || normalized.isEmpty()) {
            return false;
        }
        if (DENIED_EXACT.contains(normalized) || normalized.startsWith("RAW_")) {
            return false;
        }
        for (String suffix : DENIED_SUFFIXES) {
            if (normalized.endsWith(suffix)) {
                return false;
            }
        }
        if (ALLOWED_EXACT.contains(normalized)) {
            return true;
        }
        for (String suffix : ALLOWED_SUFFIXES) {
            if (normalized.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }
}
