package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

final class InfinityPlacementRulesTest {
    @Test
    void allowsCommonBuildingBlocks() {
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.STONE));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.COBBLESTONE));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.DEEPSLATE));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.DIRT));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.SAND));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.GRAVEL));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.OAK_LOG));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.STRIPPED_OAK_LOG));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.SPRUCE_PLANKS));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.BRICKS));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.WHITE_TERRACOTTA));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.BLACK_CONCRETE));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.GLASS));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.BLUE_STAINED_GLASS));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.WHITE_WOOL));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.NETHERRACK));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.END_STONE));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.STONE_BRICK_STAIRS));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.OAK_SLAB));
        assertTrue(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.COBBLESTONE_WALL));
    }

    @Test
    void rejectsContainersOresValuablesAndSpecialBlocks() {
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(null));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.AIR));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.SHULKER_BOX));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.RED_SHULKER_BOX));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.CHEST));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.BARREL));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.FURNACE));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.HOPPER));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.BEACON));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.SPAWNER));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.DIAMOND_ORE));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.DEEPSLATE_EMERALD_ORE));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.DIAMOND_BLOCK));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.NETHERITE_BLOCK));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.ANCIENT_DEBRIS));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.COPPER_BLOCK));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.CONDUIT));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.DRAGON_EGG));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.SPONGE));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.TNT));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.ENDER_CHEST));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.RED_BED));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.RESPAWN_ANCHOR));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.ENCHANTING_TABLE));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.ANVIL));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.LODESTONE));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.INFESTED_STONE));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlockMaterial(Material.PETRIFIED_OAK_SLAB));
        assertFalse(InfinityPlacementRules.isSafeBuildingBlock(Material.DIAMOND_BLOCK, null));
    }
}
