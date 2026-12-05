package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class GachaTicketUpgradeTest {
    @Test
    void ladder_dirtToMorimori() {
        GachaTicketItems.Rarity[] expected = {
            GachaTicketItems.Rarity.DIRT,
            GachaTicketItems.Rarity.POTETO,
            GachaTicketItems.Rarity.COMMON,
            GachaTicketItems.Rarity.UNCOMMON,
            GachaTicketItems.Rarity.RARE,
            GachaTicketItems.Rarity.EPIC,
            GachaTicketItems.Rarity.ULTIMATE,
            GachaTicketItems.Rarity.LEGENDARY,
            GachaTicketItems.Rarity.GODLIKE,
            GachaTicketItems.Rarity.MORIMORI,
            GachaTicketItems.Rarity.GOKUJO
        };
        for (int i = 0; i < expected.length - 1; i++) {
            Optional<GachaTicketItems.Rarity> next = GachaTicketUpgrade.next(expected[i]);
            assertEquals(expected[i + 1], next.orElseThrow());
            Optional<GachaTicketItems.Rarity> prev = GachaTicketUpgrade.previous(expected[i + 1]);
            assertEquals(expected[i], prev.orElseThrow());
        }
        assertTrue(GachaTicketUpgrade.next(GachaTicketItems.Rarity.GOKUJO).isEmpty());
        assertTrue(GachaTicketUpgrade.previous(GachaTicketItems.Rarity.DIRT).isEmpty());
    }

    @Test
    void next_nullIsEmpty() {
        assertTrue(GachaTicketUpgrade.next(null).isEmpty());
        assertTrue(GachaTicketUpgrade.previous(null).isEmpty());
    }

    @Test
    void previous_epicToRare() {
        assertEquals(
                GachaTicketItems.Rarity.RARE,
                GachaTicketUpgrade.previous(GachaTicketItems.Rarity.EPIC).orElseThrow());
    }

    @Test
    void shiftCraftCountsAreBoundedByMatrixAndInventoryCapacity() {
        assertEquals(5, GachaTicketUpgrade.maxUniformCrafts(new int[] {5, 8, 9, 64, 5, 6, 7, 10, 12}));
        assertEquals(0, GachaTicketUpgrade.maxUniformCrafts(new int[] {5, 0, 5, 5, 5, 5, 5, 5, 5}));

        // Upgrade (output 1 per craft): 16 matrix crafts, 10 free space -> 10 crafted
        assertEquals(10, GachaTicketUpgrade.actualCraftCount(16, 1, 10, true, false));
        // Zero space on shift-click -> 0 crafted (prevents fake chat/fanfare)
        assertEquals(0, GachaTicketUpgrade.actualCraftCount(16, 1, 0, true, true));

        // Downgrade (output 9 per craft): 8 input, 15 capacity -> only 1 craft (9 items)
        assertEquals(1, GachaTicketUpgrade.actualCraftCount(8, 9, 15, true, false));
        assertEquals(2, GachaTicketUpgrade.actualCraftCount(8, 9, 18, true, false));
        assertEquals(0, GachaTicketUpgrade.actualCraftCount(8, 9, 8, true, true));

        // Single click respects canSingleOutput
        assertEquals(1, GachaTicketUpgrade.actualCraftCount(8, 9, 0, false, true));
        assertEquals(0, GachaTicketUpgrade.actualCraftCount(8, 9, 64, false, false));
    }

    @Test
    void inventoryCapacityCountsEmptyAndMatchingPartialSlotsOnly() {
        int[] amounts = {0, 55, 64, 10}; // empty(64) + matching partial(9) + unrelated full(0) + unrelated partial(0)
        int capacity =
                InventoryFit.computeOutputCapacity(
                        amounts.length,
                        i -> amounts[i],
                        i -> amounts[i] == 0,
                        i -> i == 1,
                        64);
        assertEquals(73, capacity);
    }
}
