package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import org.junit.jupiter.api.Test;

class CraftRulesTest {
    private final AffixRecord rare = new AffixRecord(Rarity.RARE, List.of(new RolledAffix(AffixKind.MOVE, 6)));
    private final AffixRecord common = new AffixRecord(Rarity.COMMON, List.of(new RolledAffix(AffixKind.DURABILITY, 5)));

    @Test
    void classifiesLeatherDyeAndPreservesOriginalAffixAndRerolls() {
        CraftRules.SpecialDecision decision =
                CraftRules.classifyRecipe(
                        "LEATHER_BOOTS",
                        List.of(
                                new CraftRules.MatrixInput("LEATHER_BOOTS", rare, 3),
                                new CraftRules.MatrixInput("RED_DYE", null),
                                new CraftRules.MatrixInput("BLUE_DYE", null)));
        assertEquals(CraftRules.SpecialRecipe.LEATHER_DYE, decision.kind());
        assertSame(rare, decision.preservedAffix());
        assertEquals(3, decision.preservedRerolls());

        CraftRules.SpecialDecision plainDye =
                CraftRules.classifyRecipe(
                        "LEATHER_HELMET",
                        List.of(
                                new CraftRules.MatrixInput("LEATHER_HELMET", null, 4),
                                new CraftRules.MatrixInput("YELLOW_DYE", null)));
        assertEquals(CraftRules.SpecialRecipe.LEATHER_DYE, plainDye.kind());
        assertNull(plainDye.preservedAffix());
        assertEquals(0, plainDye.preservedRerolls());
    }

    @Test
    void classifiesCraftingRepairAndPreservesMaxRerolls() {
        CraftRules.SpecialDecision oneAffixed =
                CraftRules.classifyRecipe(
                        "IRON_SWORD",
                        List.of(
                                new CraftRules.MatrixInput("IRON_SWORD", null, 9),
                                new CraftRules.MatrixInput("IRON_SWORD", common, 2)));
        assertEquals(CraftRules.SpecialRecipe.REPAIR, oneAffixed.kind());
        assertSame(common, oneAffixed.preservedAffix());
        assertEquals(2, oneAffixed.preservedRerolls());

        CraftRules.SpecialDecision bothAffixed =
                CraftRules.classifyRecipe(
                        "LEATHER_BOOTS",
                        List.of(
                                new CraftRules.MatrixInput("LEATHER_BOOTS", common, 5),
                                new CraftRules.MatrixInput("LEATHER_BOOTS", rare, 1)));
        assertEquals(CraftRules.SpecialRecipe.REPAIR, bothAffixed.kind());
        assertSame(rare, bothAffixed.preservedAffix());
        assertEquals(5, bothAffixed.preservedRerolls());

        CraftRules.SpecialDecision bothPlain =
                CraftRules.classifyRecipe(
                        "DIAMOND_PICKAXE",
                        List.of(
                                new CraftRules.MatrixInput("DIAMOND_PICKAXE", null),
                                new CraftRules.MatrixInput("DIAMOND_PICKAXE", null)));
        assertEquals(CraftRules.SpecialRecipe.REPAIR, bothPlain.kind());
        assertNull(bothPlain.preservedAffix());
        assertEquals(0, bothPlain.preservedRerolls());
    }

    @Test
    void normalLeatherArmorCraftIsNotMisclassifiedAsDye() {
        CraftRules.SpecialDecision normal =
                CraftRules.classifyRecipe(
                        "LEATHER_HELMET",
                        List.of(
                                new CraftRules.MatrixInput("LEATHER", null),
                                new CraftRules.MatrixInput("LEATHER", null),
                                new CraftRules.MatrixInput("LEATHER", null),
                                new CraftRules.MatrixInput("LEATHER", null),
                                new CraftRules.MatrixInput("LEATHER", null)));
        assertEquals(CraftRules.SpecialRecipe.NONE, normal.kind());
    }

    @Test
    void blocksCursorOccupiedAndFullInventorySpamCrafts() {
        CraftRules.SlotState empty = new CraftRules.SlotState("", 0);
        CraftRules.SlotState fullCursor = new CraftRules.SlotState("DIRT", 64);
        CraftRules.SlotState sameGearCursor = new CraftRules.SlotState("IRON_SWORD", 1);

        assertEquals(
                0,
                CraftRules.craftedCount(
                        false, "LEFT", "PICKUP_ALL", "IRON_SWORD", 1, 1, fullCursor, null, 10, 5));
        assertEquals(
                0,
                CraftRules.craftedCount(
                        false, "RIGHT", "PICKUP_HALF", "IRON_SWORD", 1, 1, sameGearCursor, null, 10, 5));
        assertEquals(
                0,
                CraftRules.craftedCount(
                        false, "SHIFT_LEFT", "MOVE_TO_OTHER_INVENTORY", "IRON_SWORD", 1, 1, empty, null, 0, 5));
        assertEquals(
                0,
                CraftRules.craftedCount(
                        false, "NUMBER_KEY", "HOTBAR_SWAP", "IRON_SWORD", 1, 1, empty, fullCursor, 10, 5));
        assertEquals(
                0,
                CraftRules.craftedCount(
                        false, "SWAP_OFFHAND", "HOTBAR_SWAP", "IRON_SWORD", 1, 1, empty, fullCursor, 10, 5));
        assertEquals(
                0,
                CraftRules.craftedCount(
                        false, "DROP", "DROP_ONE_SLOT", "IRON_SWORD", 1, 1, fullCursor, null, 10, 5));
        assertEquals(
                0,
                CraftRules.craftedCount(
                        true, "LEFT", "PICKUP_ALL", "IRON_SWORD", 1, 1, empty, null, 10, 5));
        assertEquals(
                0,
                CraftRules.craftedCount(
                        false, "LEFT", "NOTHING", "IRON_SWORD", 1, 1, empty, null, 10, 5));
        assertEquals(
                0,
                CraftRules.craftedCount(
                        false, "DOUBLE_CLICK", "COLLECT_TO_CURSOR", "IRON_SWORD", 1, 64, empty, null, 10, 5));
        assertEquals(
                0,
                CraftRules.craftedCount(
                        false, "LEFT", "COLLECT_TO_CURSOR", "IRON_SWORD", 1, 64, empty, null, 10, 5));

        assertEquals(
                1,
                CraftRules.craftedCount(
                        false, "LEFT", "PICKUP_ALL", "IRON_SWORD", 1, 1, empty, null, 10, 5));
        assertEquals(
                1,
                CraftRules.craftedCount(
                        false, "NUMBER_KEY", "HOTBAR_SWAP", "IRON_SWORD", 1, 1, empty, empty, 10, 5));
        assertEquals(
                3,
                CraftRules.craftedCount(
                        false, "SHIFT_LEFT", "MOVE_TO_OTHER_INVENTORY", "IRON_SWORD", 1, 1, empty, null, 3, 5));
    }
}
