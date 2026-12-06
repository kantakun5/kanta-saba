package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

class PreserveChoiceTest {
    private final AffixRecord left =
            new AffixRecord(Rarity.RARE, java.util.List.of(new RolledAffix(AffixKind.ATTACK, 4)));
    private final AffixRecord right =
            new AffixRecord(Rarity.COMMON, java.util.List.of(new RolledAffix(AffixKind.DURABILITY, 5)));

    @Test
    void anvilAndSmithingKeepThePrimaryItemOnly() {
        assertSame(left, PreserveChoice.kept(PreserveStation.ANVIL, left, right));
        assertNull(PreserveChoice.kept(PreserveStation.ANVIL, null, right));
        assertSame(left, PreserveChoice.kept(PreserveStation.SMITHING, left, null));
        assertNull(PreserveChoice.kept(PreserveStation.SMITHING, null, right));

        assertEquals(3, PreserveChoice.keptRerolls(PreserveStation.ANVIL, left, 3, right, 7));
        assertEquals(0, PreserveChoice.keptRerolls(PreserveStation.ANVIL, null, 3, right, 7));
        assertEquals(5, PreserveChoice.keptRerolls(PreserveStation.SMITHING, left, 5, null, 2));
        assertEquals(0, PreserveChoice.keptRerolls(PreserveStation.SMITHING, null, 5, right, 2));
    }

    @Test
    void grindstoneKeepsTheUpperItemAndFallsBackToTheLowerSlot() {
        assertSame(left, PreserveChoice.kept(PreserveStation.GRINDSTONE, left, right));
        assertSame(right, PreserveChoice.kept(PreserveStation.GRINDSTONE, null, right));
        assertNull(PreserveChoice.kept(PreserveStation.GRINDSTONE, null, null));

        assertEquals(2, PreserveChoice.keptRerolls(PreserveStation.GRINDSTONE, left, 2, right, 9));
        assertEquals(9, PreserveChoice.keptRerolls(PreserveStation.GRINDSTONE, null, 2, right, 9));
        assertEquals(0, PreserveChoice.keptRerolls(PreserveStation.GRINDSTONE, null, 2, null, 9));
    }

    @Test
    void craftingRepairKeepsHigherRarityAndMaxRerollsWithoutResetting() {
        assertSame(left, PreserveChoice.bestForRepair(left, right));
        assertSame(left, PreserveChoice.bestForRepair(right, left));
        assertSame(right, PreserveChoice.bestForRepair(null, right));
        assertNull(PreserveChoice.bestForRepair(null, null));

        assertEquals(7, PreserveChoice.rerollsForRepair(left, 2, right, 7));
        assertEquals(7, PreserveChoice.rerollsForRepair(left, 7, right, 2));
        assertEquals(4, PreserveChoice.rerollsForRepair(null, 9, right, 4));
        assertEquals(5, PreserveChoice.rerollsForRepair(left, 5, null, 9));
        assertEquals(0, PreserveChoice.rerollsForRepair(null, 5, null, 9));
    }
}
