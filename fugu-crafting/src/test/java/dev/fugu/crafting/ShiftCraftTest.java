package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ShiftCraftTest {
    @Test
    void possibleCraftsAreLimitedByTheSmallestIngredient() {
        assertEquals(1, ShiftCraft.craftsPossible(new int[] {3, 1, 2}));
        assertEquals(64, ShiftCraft.craftsPossible(new int[] {64, 64}));
        assertEquals(3, ShiftCraft.craftsPossible(new int[] {3}));
        assertEquals(0, ShiftCraft.craftsPossible(new int[] {}));
        assertEquals(0, ShiftCraft.craftsPossible(new int[] {0, 5}));
        assertEquals(0, ShiftCraft.craftsPossible(null));
    }

    @Test
    void actionsStopWhenTheInventoryCannotHoldAnotherYield() {
        assertEquals(3, ShiftCraft.actionsThatFit(10, 1, 3));
        assertEquals(2, ShiftCraft.actionsThatFit(2, 1, 10));
        assertEquals(2, ShiftCraft.actionsThatFit(5, 2, 5));
        assertEquals(0, ShiftCraft.actionsThatFit(0, 1, 4));
        assertEquals(0, ShiftCraft.actionsThatFit(4, 1, 0));
        assertEquals(0, ShiftCraft.actionsThatFit(4, 0, 4));
    }
}
