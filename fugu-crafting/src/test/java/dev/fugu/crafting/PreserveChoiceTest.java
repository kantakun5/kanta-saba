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
    }

    @Test
    void grindstoneKeepsTheUpperItemAndFallsBackToTheLowerSlot() {
        assertSame(left, PreserveChoice.kept(PreserveStation.GRINDSTONE, left, right));
        assertSame(right, PreserveChoice.kept(PreserveStation.GRINDSTONE, null, right));
        assertNull(PreserveChoice.kept(PreserveStation.GRINDSTONE, null, null));
    }

    @Test
    void craftingRepairKeepsHigherRarityWithoutRerolling() {
        assertSame(left, PreserveChoice.bestForRepair(left, right));
        assertSame(left, PreserveChoice.bestForRepair(right, left));
        assertSame(right, PreserveChoice.bestForRepair(null, right));
        assertNull(PreserveChoice.bestForRepair(null, null));
    }
}
