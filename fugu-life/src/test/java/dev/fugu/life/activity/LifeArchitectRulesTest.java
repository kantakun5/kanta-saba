package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * B-245b Slice 3: architect building-block allow/deny scope (building and
 * decorative families allowed; logs, ores/resource blocks, loose soil,
 * food/plants and functional/storage/redstone blocks excluded).
 */
class LifeArchitectRulesTest {

    @Test
    void buildingFamiliesAreAllowed() {
        String[] allowed = {
                // Stone / deepslate / tuff / blackstone / basalt variants.
                "STONE", "COBBLESTONE", "MOSSY_COBBLESTONE", "STONE_BRICKS",
                "CRACKED_STONE_BRICKS", "CHISELED_STONE_BRICKS", "SMOOTH_STONE",
                "ANDESITE", "POLISHED_ANDESITE", "DIORITE", "POLISHED_DIORITE",
                "GRANITE", "POLISHED_GRANITE", "DEEPSLATE", "COBBLED_DEEPSLATE",
                "POLISHED_DEEPSLATE", "DEEPSLATE_BRICKS", "DEEPSLATE_TILES",
                "CHISELED_DEEPSLATE", "TUFF", "POLISHED_TUFF", "TUFF_BRICKS",
                "BLACKSTONE", "POLISHED_BLACKSTONE", "CHISELED_BLACKSTONE",
                "BASALT", "POLISHED_BASALT", "CALCITE", "END_STONE",
                "END_STONE_BRICKS",
                // Bricks (incl. crafted mud/resin bricks).
                "BRICKS", "NETHER_BRICKS", "RED_NETHER_BRICKS", "MUD_BRICKS",
                "RESIN_BRICKS",
                // Prismarine / quartz / purpur / sandstone variants.
                "PRISMARINE", "PRISMARINE_BRICKS", "DARK_PRISMARINE",
                "SEA_LANTERN", "QUARTZ_BLOCK", "QUARTZ_BRICKS", "QUARTZ_PILLAR",
                "CHISELED_QUARTZ_BLOCK", "SMOOTH_QUARTZ", "PURPUR_BLOCK",
                "PURPUR_PILLAR", "SANDSTONE", "CUT_SANDSTONE",
                "SMOOTH_RED_SANDSTONE", "SANDSTONE_STAIRS",
                // Processed wood and building suffix families.
                "OAK_PLANKS", "BAMBOO_PLANKS", "OAK_STAIRS", "STONE_BRICK_STAIRS",
                "OAK_SLAB", "SMOOTH_STONE_SLAB", "COBBLESTONE_WALL",
                "MOSSY_COBBLESTONE_WALL", "BRICK_WALL", "OAK_FENCE",
                "NETHER_BRICK_FENCE", "OAK_FENCE_GATE", "SPRUCE_FENCE_GATE",
                "OAK_DOOR", "IRON_DOOR", "COPPER_DOOR", "OAK_TRAPDOOR",
                "IRON_TRAPDOOR", "OAK_PRESSURE_PLATE", "STONE_PRESSURE_PLATE",
                "OAK_BUTTON", "STONE_BUTTON",
                "OAK_SIGN", "OAK_WALL_SIGN", "OAK_HANGING_SIGN",
                // Glass / concrete / terracotta / wool / carpet.
                "GLASS", "WHITE_STAINED_GLASS", "GLASS_PANE",
                "WHITE_STAINED_GLASS_PANE", "TINTED_GLASS", "WHITE_CONCRETE",
                "BLACK_CONCRETE", "WHITE_CONCRETE_POWDER", "TERRACOTTA",
                "WHITE_TERRACOTTA", "RED_GLAZED_TERRACOTTA", "WHITE_WOOL",
                "BLACK_WOOL", "WHITE_CARPET", "RED_CARPET",
                // Copper building family.
                "COPPER_BLOCK", "CUT_COPPER", "EXPOSED_COPPER",
                "WEATHERED_CUT_COPPER", "OXIDIZED_CUT_COPPER_STAIRS",
                "COPPER_GRATE", "EXPOSED_COPPER_GRATE", "CHISELED_COPPER"};
        for (String material : allowed) {
            assertTrue(LifeArchitectRules.isBuildingBlock(material), material);
        }
        assertTrue(LifeArchitectRules.isBuildingBlock(" oak_planks "));
        assertTrue(LifeArchitectRules.isBuildingBlock("white_concrete"));
    }

    @Test
    void logsOresResourcesAndSoilAreExcluded() {
        String[] denied = {
                "AIR", "WATER", "LAVA", "CAVE_AIR", "VOID_AIR",
                // Logs / wood / stems / hyphae / bamboo block.
                "OAK_LOG", "STRIPPED_OAK_LOG", "OAK_WOOD", "STRIPPED_OAK_WOOD",
                "CRIMSON_STEM", "WARPED_HYPHAE", "MUSHROOM_STEM", "BAMBOO_BLOCK",
                "BAMBOO",
                // Ores, raw forms and metal/gem resource blocks/items.
                "IRON_ORE", "DEEPSLATE_DIAMOND_ORE", "NETHER_GOLD_ORE",
                "ANCIENT_DEBRIS", "RAW_IRON", "RAW_GOLD_BLOCK",
                "RAW_COPPER_BLOCK", "IRON_BLOCK", "GOLD_BLOCK",
                "DIAMOND_BLOCK", "COAL_BLOCK", "REDSTONE_BLOCK",
                "LAPIS_BLOCK", "EMERALD_BLOCK", "NETHERITE_BLOCK",
                "IRON_INGOT", "GOLD_INGOT", "DIAMOND", "COPPER_INGOT",
                "COPPER_ORE",
                // Loose soil / sand / gravel / clay / mud and nature ground.
                "DIRT", "GRASS_BLOCK", "COARSE_DIRT", "ROOTED_DIRT",
                "MYCELIUM", "PODZOL", "DIRT_PATH", "FARMLAND", "SAND",
                "RED_SAND", "GRAVEL", "CLAY", "MUD", "PACKED_MUD",
                "SOUL_SAND", "SOUL_SOIL", "SNOW_BLOCK", "POWDER_SNOW",
                "MOSS_BLOCK", "MOSS_CARPET", "NETHERRACK"};
        for (String material : denied) {
            assertFalse(LifeArchitectRules.isBuildingBlock(material), material);
        }
    }

    @Test
    void foodPlantsAndFunctionalBlocksAreExcluded() {
        String[] denied = {
                // Food / crops / leaves / plants.
                "WHEAT", "CARROTS", "OAK_LEAVES", "OAK_SAPLING",
                "SWEET_BERRY_BUSH", "CACTUS", "SUGAR_CANE", "VINE", "APPLE",
                "BREAD", "PUMPKIN",
                // Storage / functional / redstone devices.
                "CHEST", "TRAPPED_CHEST", "BARREL", "ENDER_CHEST",
                "WHITE_SHULKER_BOX", "CRAFTING_TABLE", "FURNACE",
                "BLAST_FURNACE", "SMOKER", "BREWING_STAND",
                "ENCHANTING_TABLE", "BEACON", "SPAWNER", "ANVIL",
                "REDSTONE_TORCH", "REDSTONE_WIRE", "REPEATER", "COMPARATOR",
                // Weighted pressure plates are redstone devices (ordinary
                // wooden/stone pressure plates stay allowed above).
                "LIGHT_WEIGHTED_PRESSURE_PLATE", "HEAVY_WEIGHTED_PRESSURE_PLATE",
                "DISPENSER", "DROPPER", "PISTON", "OBSERVER", "NOTE_BLOCK",
                "JUKEBOX", "LECTERN", "LOOM", "GRINDSTONE", "STONECUTTER",
                // Unknown / empty names fail closed.
                "", "  ", "UNKNOWN_BLOCK_XYZ"};
        for (String material : denied) {
            assertFalse(LifeArchitectRules.isBuildingBlock(material), material);
        }
        assertFalse(LifeArchitectRules.isBuildingBlock(null));
    }
}
