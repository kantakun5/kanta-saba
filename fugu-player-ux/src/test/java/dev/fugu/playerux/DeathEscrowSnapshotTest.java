package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

/** Regression tests for BUG-001 (immutable selection snapshot during DeathKeep payment). */
class DeathEscrowSnapshotTest {
    private static final class StubStack extends ItemStack {
        private final Material material;
        private final int amount;

        StubStack(Material material, int amount) {
            this.material = material;
            this.amount = amount;
        }

        @Override
        public Material getType() {
            return material;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public ItemStack clone() {
            return new StubStack(material, amount);
        }
    }

    @Test
    void togglingSelectionAfterSnapshotCannotDuplicateOrLoseItems() {
        DeathEscrow escrow =
                new DeathEscrow(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "world",
                        0,
                        64,
                        0,
                        System.currentTimeMillis(),
                        System.currentTimeMillis() + 60_000L,
                        List.of(
                                new StubStack(Material.DIAMOND, 1),
                                new StubStack(Material.GOLD_INGOT, 2),
                                new StubStack(Material.IRON_INGOT, 3)),
                        DeathEscrow.Status.OPEN);

        // Select index 0 (diamond) before payment begins.
        assertTrue(escrow.toggleSelected(0));
        Set<Integer> paidIndices = escrow.selectedIndicesSnapshot();
        List<ItemStack> paidItems = escrow.itemsAt(paidIndices);

        // Simulate malicious mid-payment toggles: deselect 0, select 1.
        escrow.clearSelection();
        assertTrue(escrow.toggleSelected(1));

        // Remaining drops computed from immutable paidIndices must be exact complement {1, 2}.
        List<ItemStack> droppedItems = escrow.unselectedItems(paidIndices);
        assertEquals(1, paidItems.size());
        assertEquals(Material.DIAMOND, paidItems.get(0).getType());
        assertEquals(2, droppedItems.size());
        assertEquals(Material.GOLD_INGOT, droppedItems.get(0).getType());
        assertEquals(Material.IRON_INGOT, droppedItems.get(1).getType());
    }
}
