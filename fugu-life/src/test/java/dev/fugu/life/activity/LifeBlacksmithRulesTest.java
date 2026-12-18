package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * B-245b Slice 3: equipment/tool classification, tiers, and the normal /
 * shift-click credited-count clamps (max 16).
 */
class LifeBlacksmithRulesTest {

    @Test
    void equipmentSuffixesAndSpecialsAreRewardable() {
        for (String equipment : new String[] {
                "WOODEN_SWORD", "STONE_AXE", "IRON_PICKAXE", "GOLDEN_SHOVEL",
                "DIAMOND_HOE", "LEATHER_HELMET", "CHAINMAIL_CHESTPLATE",
                "IRON_LEGGINGS", "NETHERITE_BOOTS", "DIAMOND_SWORD"}) {
            assertTrue(LifeBlacksmithRules.isEquipment(equipment), equipment);
        }
        for (String special : new String[] {
                "SHIELD", "BOW", "CROSSBOW", "FISHING_ROD", "SHEARS",
                "FLINT_AND_STEEL", "CARROT_ON_A_STICK", "WARPED_FUNGUS_ON_A_STICK",
                "MACE", "TURTLE_HELMET"}) {
            assertTrue(LifeBlacksmithRules.isEquipment(special), special);
            assertTrue(LifeBlacksmithRules.actionKeyFor(special) != null, special);
        }
    }

    @Test
    void tiersFollowMaterialPrefixes() {
        // HIGH: diamond / netherite.
        assertEquals(LifeBlacksmithRules.Tier.HIGH, LifeBlacksmithRules.tierFor("DIAMOND_SWORD"));
        assertEquals(LifeBlacksmithRules.Tier.HIGH, LifeBlacksmithRules.tierFor("NETHERITE_CHESTPLATE"));
        assertEquals("craft_equipment_high", LifeBlacksmithRules.actionKeyFor("DIAMOND_PICKAXE"));
        assertEquals("craft_equipment_high", LifeBlacksmithRules.actionKeyFor("NETHERITE_AXE"));
        // MID: copper / iron / golden / chainmail.
        assertEquals(LifeBlacksmithRules.Tier.MID, LifeBlacksmithRules.tierFor("IRON_PICKAXE"));
        assertEquals(LifeBlacksmithRules.Tier.MID, LifeBlacksmithRules.tierFor("COPPER_AXE"));
        assertEquals(LifeBlacksmithRules.Tier.MID, LifeBlacksmithRules.tierFor("GOLDEN_HELMET"));
        assertEquals(LifeBlacksmithRules.Tier.MID, LifeBlacksmithRules.tierFor("CHAINMAIL_BOOTS"));
        assertEquals("craft_equipment_mid", LifeBlacksmithRules.actionKeyFor("IRON_SWORD"));
        // BASIC: wooden / stone / leather / unprefixed specials.
        assertEquals(LifeBlacksmithRules.Tier.BASIC, LifeBlacksmithRules.tierFor("WOODEN_HOE"));
        assertEquals(LifeBlacksmithRules.Tier.BASIC, LifeBlacksmithRules.tierFor("STONE_SHOVEL"));
        assertEquals(LifeBlacksmithRules.Tier.BASIC, LifeBlacksmithRules.tierFor("LEATHER_CHESTPLATE"));
        assertEquals(LifeBlacksmithRules.Tier.BASIC, LifeBlacksmithRules.tierFor("SHIELD"));
        assertEquals(LifeBlacksmithRules.Tier.BASIC, LifeBlacksmithRules.tierFor("BOW"));
        assertEquals(LifeBlacksmithRules.Tier.BASIC, LifeBlacksmithRules.tierFor("TURTLE_HELMET"));
        assertEquals(LifeBlacksmithRules.Tier.BASIC, LifeBlacksmithRules.tierFor("MACE"));
        assertEquals("craft_equipment_basic", LifeBlacksmithRules.actionKeyFor("WOODEN_SWORD"));
        // Normalisation applies before tiering.
        assertEquals("craft_equipment_high", LifeBlacksmithRules.actionKeyFor(" diamond_sword "));
    }

    @Test
    void nonEquipmentResultsAreNeverRewardable() {
        for (String notEquipment : new String[] {
                "IRON_INGOT", "IRON_BLOCK", "GOLD_BLOCK", "DIAMOND", "COPPER_INGOT",
                "STICK", "CRAFTING_TABLE", "OAK_PLANKS", "COMPASS", "STRING",
                "LEATHER", "IRON_NUGGET", "ANVIL", "FURNACE", ""}) {
            assertFalse(LifeBlacksmithRules.isEquipment(notEquipment), notEquipment);
            assertNull(LifeBlacksmithRules.actionKeyFor(notEquipment), notEquipment);
            assertNull(LifeBlacksmithRules.tierFor(notEquipment), notEquipment);
        }
        assertFalse(LifeBlacksmithRules.isEquipment(null));
        assertNull(LifeBlacksmithRules.actionKeyFor(null));
        assertNull(LifeBlacksmithRules.tierFor(null));
    }

    @Test
    void normalCraftCountClampsToZeroThroughSixteen() {
        assertEquals(16, LifeBlacksmithRules.MAX_CRAFT_COUNT);
        assertEquals(0, LifeBlacksmithRules.normalCraftCount(0));
        assertEquals(0, LifeBlacksmithRules.normalCraftCount(-5));
        assertEquals(1, LifeBlacksmithRules.normalCraftCount(1));
        assertEquals(4, LifeBlacksmithRules.normalCraftCount(4));
        assertEquals(16, LifeBlacksmithRules.normalCraftCount(16));
        assertEquals(16, LifeBlacksmithRules.normalCraftCount(17));
        assertEquals(16, LifeBlacksmithRules.normalCraftCount(64));
    }

    @Test
    void shiftCraftCountUsesSmallestStackTimesResultCappedAtSixteen() {
        // Generous free capacity (64 items) unless a case says otherwise.
        assertEquals(0, LifeBlacksmithRules.shiftCraftCount(null, 1, 64));
        assertEquals(0, LifeBlacksmithRules.shiftCraftCount(new int[0], 1, 64));
        assertEquals(0, LifeBlacksmithRules.shiftCraftCount(new int[] {0, 0}, 1, 64));
        assertEquals(0, LifeBlacksmithRules.shiftCraftCount(new int[] {64, 64}, 0, 64));
        assertEquals(0, LifeBlacksmithRules.shiftCraftCount(new int[] {64}, -1, 64));
        assertEquals(1, LifeBlacksmithRules.shiftCraftCount(new int[] {1}, 1, 64));
        assertEquals(4, LifeBlacksmithRules.shiftCraftCount(new int[] {64, 32, 1}, 4, 64));
        assertEquals(6, LifeBlacksmithRules.shiftCraftCount(new int[] {3, 5}, 2, 64));
        assertEquals(16, LifeBlacksmithRules.shiftCraftCount(new int[] {16}, 1, 64));
        assertEquals(16, LifeBlacksmithRules.shiftCraftCount(new int[] {1}, 16, 64));
        assertEquals(16, LifeBlacksmithRules.shiftCraftCount(new int[] {64, 64}, 1, 64),
                "large matrices are capped at 16");
        assertEquals(16, LifeBlacksmithRules.shiftCraftCount(new int[] {2, 64}, 16, 64),
                "2 x 16 clamps to 16");
        // Matrix amounts are non-empty stacks only: any non-positive amount credits 0.
        assertEquals(0, LifeBlacksmithRules.shiftCraftCount(new int[] {0, 4}, 2, 64));
        assertEquals(0, LifeBlacksmithRules.shiftCraftCount(new int[] {-1, 4}, 2, 64));
    }

    @Test
    void shiftCraftCountIsBoundedByFreeCapacity() {
        // minStack 16, result 1: only 3 items fit -> 3 actions.
        assertEquals(3, LifeBlacksmithRules.shiftCraftCount(new int[] {16}, 1, 3));
        assertEquals(0, LifeBlacksmithRules.shiftCraftCount(new int[] {16}, 1, 0));
        assertEquals(0, LifeBlacksmithRules.shiftCraftCount(new int[] {16}, 1, -5));
        // Result 2: actions = min(minStack, free / 2), floored.
        assertEquals(4, LifeBlacksmithRules.shiftCraftCount(new int[] {64}, 2, 5));
        assertEquals(4, LifeBlacksmithRules.shiftCraftCount(new int[] {64}, 2, 4));
        assertEquals(2, LifeBlacksmithRules.shiftCraftCount(new int[] {64}, 2, 3));
        assertEquals(0, LifeBlacksmithRules.shiftCraftCount(new int[] {64}, 2, 1));
        // Matrix bound still wins when capacity is larger.
        assertEquals(8, LifeBlacksmithRules.shiftCraftCount(new int[] {4}, 2, 64));
        // Capacity bound wins over the matrix when it is smaller (floor).
        assertEquals(8, LifeBlacksmithRules.shiftCraftCount(new int[] {4}, 4, 8));
        assertEquals(4, LifeBlacksmithRules.shiftCraftCount(new int[] {4}, 4, 7));
        // The 16 clamp still applies after the capacity bound.
        assertEquals(16, LifeBlacksmithRules.shiftCraftCount(new int[] {16, 16}, 1, 100));
        assertEquals(16, LifeBlacksmithRules.shiftCraftCount(new int[] {64}, 4, 64),
                "4 actions x 4 results clamps to 16");
    }
}
