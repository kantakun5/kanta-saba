package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

final class CraftEnchantRulesTest {
    @Test
    void rejectsMultiOutputRecipes() {
        assertFalse(CraftEnchantRules.isTransferable(Material.IRON_NUGGET, 9, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.OAK_PLANKS, 4, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.STICK, 4, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.DIAMOND_SWORD, 2, 1));
        assertFalse(CraftEnchantRules.isTransferable(Material.DIAMOND_SWORD, 0, 1));
    }

    @Test
    void rejectsCompressionAndMaterialRecipesEvenAtAmountOne() {
        assertFalse(CraftEnchantRules.isTransferable(Material.IRON_BLOCK, 1, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.GOLD_BLOCK, 1, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.DIAMOND_BLOCK, 1, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.EMERALD_BLOCK, 1, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.NETHERITE_BLOCK, 1, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.RAW_IRON_BLOCK, 1, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.IRON_INGOT, 1, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.GOLD_INGOT, 1, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.NETHERITE_INGOT, 1, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.HAY_BLOCK, 1, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.BONE_BLOCK, 1, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.SLIME_BLOCK, 1, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.HONEY_BLOCK, 1, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.WHEAT, 1, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.STONE, 1, 64));
        assertFalse(CraftEnchantRules.isTransferable(Material.BUCKET, 1, 16));
    }

    @Test
    void allowsSingleStackGearToolsWeaponsAndShulkersAtAmountOne() {
        assertTrue(CraftEnchantRules.isTransferable(Material.DIAMOND_SWORD, 1, 1));
        assertTrue(CraftEnchantRules.isTransferable(Material.NETHERITE_PICKAXE, 1, 1));
        assertTrue(CraftEnchantRules.isTransferable(Material.LEATHER_CHESTPLATE, 1, 1));
        assertTrue(CraftEnchantRules.isTransferable(Material.BOW, 1, 1));
        assertTrue(CraftEnchantRules.isTransferable(Material.SHIELD, 1, 1));
        assertTrue(CraftEnchantRules.isTransferable(Material.RED_SHULKER_BOX, 1, 1));
        // Also verify fallback path when maxStackSize is unavailable (-1)
        assertTrue(CraftEnchantRules.isTransferable(Material.DIAMOND_SWORD, 1, -1));
        assertFalse(CraftEnchantRules.isTransferable(Material.IRON_BLOCK, 1, -1));
        assertFalse(CraftEnchantRules.isTransferable(Material.OAK_PLANKS, 1, -1));
    }
}
