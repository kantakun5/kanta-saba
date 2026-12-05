package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/** Unit tests for variable per-room interior heights and clear region coverage. */
final class RaidRoomHeightTest {
    @Test
    void roomHeightsMatchPerTypeSpecification() {
        assertEquals(5, RaidRoomHeight.interiorHeight(RaidModuleType.CORRIDOR));
        assertEquals(6, RaidRoomHeight.interiorHeight(RaidModuleType.ENTRANCE));
        assertEquals(6, RaidRoomHeight.interiorHeight(RaidModuleType.ELEVATOR));
        assertEquals(6, RaidRoomHeight.interiorHeight(RaidModuleType.LOOT));
        assertEquals(6, RaidRoomHeight.interiorHeight(RaidModuleType.SECONDARY_EXIT));
        assertEquals(6, RaidRoomHeight.interiorHeight(RaidModuleType.EXIT));
        assertEquals(7, RaidRoomHeight.interiorHeight(RaidModuleType.JUNCTION));
        assertEquals(9, RaidRoomHeight.interiorHeight(RaidModuleType.BOSS_ARENA));
        assertEquals(9, RaidRoomHeight.MAX_INTERIOR_HEIGHT);
        assertThrows(NullPointerException.class, () -> RaidRoomHeight.interiorHeight(null));
    }

    @Test
    void legacySingleFloorKeepsFallbackWhileMultiFloorUsesVariableHeights() {
        RaidLayout single = RaidLayoutGenerator.generate(3, 4, 42L);
        assertEquals(
                4,
                RaidRoomHeight.interiorHeightForCell(single, single.entrance(), 4, true));
        assertEquals(
                4,
                RaidRoomHeight.interiorHeightForCell(single, single.entrance(), 4, false));

        RaidLayout multi = RaidLayoutGenerator.generate(3, 4, 3, 8, 25, 256, 42L);
        for (RaidCell cell : multi.cells()) {
            int expected = RaidRoomHeight.interiorHeight(multi.type(cell));
            assertEquals(
                    expected,
                    RaidRoomHeight.interiorHeightForCell(multi, cell, 4, false));
        }
    }

    @Test
    void synthesizedMultiFloorPlanEmitsPerRoomCeilingHeightAndClearsUpToHeightNine() {
        int floorY = 63;
        RaidBuildPlan plan =
                RaidModuleSynthesizer.synthesize(
                        3, 4, 3, 8, 25, 256, floorY, 6, 42L, null, 12, 2);

        Map<String, Material> byPos = new HashMap<>(plan.edits().size() * 2);
        for (RaidBlockEdit edit : plan.edits()) {
            byPos.put(edit.x() + "," + edit.y() + "," + edit.z(), edit.material());
        }

        RaidLayout layout = plan.layout();
        int stride = layout.cellStride();
        int mid = stride / 2;
        int sepX = layout.floorSeparationX();

        for (RaidCell cell : layout.cells()) {
            RaidModuleType type = layout.type(cell);
            int expectedHeight = RaidRoomHeight.interiorHeight(type);
            int cx = RaidCoordinates.detectorX(cell, stride, sepX);
            int cz = RaidCoordinates.detectorZ(cell, stride);

            // Ceiling sits at floorY + expectedHeight + 1.
            Material ceilingMat = byPos.get(cx + "," + (floorY + expectedHeight + 1) + "," + cz);
            assertTrue(
                    ceilingMat != null && ceilingMat != Material.AIR,
                    type + " ceiling missing at height " + expectedHeight);

            // Every voxel above a shorter room up to max height 9 + margin must be cleared to AIR.
            for (int ly = expectedHeight + 2; ly <= RaidRoomHeight.MAX_INTERIOR_HEIGHT + 5; ly++) {
                assertEquals(
                        Material.AIR,
                        byPos.get(cx + "," + (floorY + ly) + "," + cz),
                        type + " uncleared air above ceiling at ly=" + ly);
            }

            // Room center headroom above floor is AIR up to expectedHeight (at least ly=2..expectedHeight).
            for (int ly = 2; ly <= expectedHeight; ly++) {
                assertEquals(
                        Material.AIR,
                        byPos.get(cx + "," + (floorY + ly) + "," + cz),
                        type + " headroom obstructed at ly=" + ly);
            }
        }

        for (RaidBuildBounds floorClear : plan.floorClearRegions()) {
            assertEquals(floorY - 4, floorClear.minY());
            assertEquals(floorY + RaidRoomHeight.MAX_INTERIOR_HEIGHT + 5, floorClear.maxY());
        }
        assertEquals(floorY + RaidRoomHeight.MAX_INTERIOR_HEIGHT + 1, plan.moduleBounds().maxY());
    }
}
