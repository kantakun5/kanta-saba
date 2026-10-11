package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GearKindTest {
    @Test
    void craftedToolsArmorAndWeaponsAreTargets() {
        assertEquals(GearKind.SWORD, GearKind.fromMaterialName("IRON_SWORD"));
        assertEquals(GearKind.AXE, GearKind.fromMaterialName("minecraft:wooden_axe"));
        assertEquals(GearKind.PICKAXE, GearKind.fromMaterialName("DIAMOND_PICKAXE"));
        assertEquals(GearKind.SHOVEL, GearKind.fromMaterialName("STONE_SHOVEL"));
        assertEquals(GearKind.HOE, GearKind.fromMaterialName("COPPER_HOE"));
        assertEquals(GearKind.MACE, GearKind.fromMaterialName("MACE"));
        assertEquals(GearKind.SPEAR, GearKind.fromMaterialName("COPPER_SPEAR"));
        assertEquals(GearKind.SPEAR, GearKind.fromMaterialName("NETHERITE_SPEAR"));
        assertEquals(GearKind.BOW, GearKind.fromMaterialName("BOW"));
        assertEquals(GearKind.CROSSBOW, GearKind.fromMaterialName("CROSSBOW"));
        assertEquals(GearKind.HELMET, GearKind.fromMaterialName("TURTLE_HELMET"));
        assertEquals(GearKind.CHESTPLATE, GearKind.fromMaterialName("IRON_CHESTPLATE"));
        assertEquals(GearKind.LEGGINGS, GearKind.fromMaterialName("LEATHER_LEGGINGS"));
        assertEquals(GearKind.BOOTS, GearKind.fromMaterialName("NETHERITE_BOOTS"));
        assertTrue(GearKind.fromMaterialName("IRON_SWORD").craftTarget());
    }

    @Test
    void bowlsLegacyAndOtherItemsAreNotTargets() {
        assertEquals(GearKind.OTHER, GearKind.fromMaterialName("BOWL"));
        assertEquals(GearKind.OTHER, GearKind.fromMaterialName("STICK"));
        assertEquals(GearKind.OTHER, GearKind.fromMaterialName("LEGACY_IRON_SWORD"));
        assertEquals(GearKind.OTHER, GearKind.fromMaterialName("TRIDENT"));
        assertEquals(GearKind.OTHER, GearKind.fromMaterialName("SHIELD"));
        assertEquals(GearKind.OTHER, GearKind.fromMaterialName(null));
        assertFalse(GearKind.OTHER.craftTarget());
    }

    @Test
    void onlyPlayerCraftingGridsRollAffixes() {
        assertTrue(CraftSource.grantsAffix("WORKBENCH"));
        assertTrue(CraftSource.grantsAffix("CRAFTING"));
        assertFalse(CraftSource.grantsAffix("CRAFTER"));
        assertFalse(CraftSource.grantsAffix("ANVIL"));
        assertFalse(CraftSource.grantsAffix("SMITHING"));
        assertFalse(CraftSource.grantsAffix(null));
    }
}
