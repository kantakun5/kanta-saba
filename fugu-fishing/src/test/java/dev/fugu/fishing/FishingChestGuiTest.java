package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * B-255: the 7 dex milestone chips (10/20/30/35/45/56/67) must fit inside the
 * 54-slot chest GUI control row without colliding with the dex filter button.
 * The original six chips keep their slots (38-43); the new 67 chip uses the
 * previously free slot 44, and slot 37 remains filler.
 */
class FishingChestGuiTest {

    @Test
    void sevenMilestoneChipsFitInControlRowWithoutCollidingWithDexFilter() {
        assertArrayEquals(new int[] {10, 20, 30, 35, 45, 56, 67}, FishingChestGui.MILESTONE_COUNTS);
        assertArrayEquals(new int[] {38, 39, 40, 41, 42, 43, 44}, FishingChestGui.MILESTONE_SLOTS);
        assertEquals(
                FishingChestGui.MILESTONE_COUNTS.length, FishingChestGui.MILESTONE_SLOTS.length);

        // Exact count -> slot correspondence: 10->38, 20->39, 30->40, 35->41, 45->42, 56->43, 67->44.
        for (int i = 0; i < FishingChestGui.MILESTONE_COUNTS.length; i++) {
            assertEquals(38 + i, FishingChestGui.MILESTONE_SLOTS[i], "count " + FishingChestGui.MILESTONE_COUNTS[i]);
        }

        Set<Integer> slots = new HashSet<>();
        for (int slot : FishingChestGui.MILESTONE_SLOTS) {
            assertTrue(slot >= 0 && slot < FishingChestGui.SIZE, "slot out of 54-slot GUI: " + slot);
            // Control row is slots 36..44; the dex filter owns slot 36 and slot 37 stays filler.
            assertTrue(slot > 36 && slot <= 44, "milestone slot outside control row: " + slot);
            assertTrue(slot != 37, "slot 37 must remain filler: " + slot);
            assertTrue(slots.add(slot), "duplicate milestone slot: " + slot);
        }
        assertEquals(FishingChestGui.SLOT_DEX_FILTER, 36);
        assertTrue(!slots.contains(FishingChestGui.SLOT_DEX_FILTER));
        assertTrue(!slots.contains(37));
    }

    @Test
    void milestoneChipsMatchDefaultMilestoneCountsAndTotalSpecies() {
        assertEquals(
                FishingConfig.defaultMilestones().keySet(),
                java.util.Set.of(
                        FishingChestGui.MILESTONE_COUNTS[0],
                        FishingChestGui.MILESTONE_COUNTS[1],
                        FishingChestGui.MILESTONE_COUNTS[2],
                        FishingChestGui.MILESTONE_COUNTS[3],
                        FishingChestGui.MILESTONE_COUNTS[4],
                        FishingChestGui.MILESTONE_COUNTS[5],
                        FishingChestGui.MILESTONE_COUNTS[6]));
        assertEquals(
                FishCatalog.TOTAL_SPECIES,
                FishingChestGui.MILESTONE_COUNTS[FishingChestGui.MILESTONE_COUNTS.length - 1]);
        assertEquals(100_000L, FishingConfig.defaultMilestones().get(67));
    }
}
