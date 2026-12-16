package dev.fugu.life.skill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class WandGhostModelTest {

    private static final WandGhostModel.Cell ORIGIN = new WandGhostModel.Cell(10, 64, -5);

    @Test
    void lineFrameHasRequestedLengthAlongUnitAxis() {
        List<WandGhostModel.Cell> cells = WandGhostModel.lineCells(ORIGIN, 1, 0, 0, 5);
        assertEquals(5, cells.size());
        assertEquals(new WandGhostModel.Cell(10, 64, -5), cells.get(0));
        assertEquals(new WandGhostModel.Cell(14, 64, -5), cells.get(4));
        assertEquals(3, WandGhostModel.lineCells(ORIGIN, 0, -1, 0, 3).size());
        assertEquals(9, WandGhostModel.lineCells(ORIGIN, 0, 0, 1, 9).size());
    }

    @Test
    void lineRejectsBadLengthAndDirection() {
        assertThrows(IllegalArgumentException.class, () -> WandGhostModel.lineCells(ORIGIN, 1, 0, 0, 2));
        assertThrows(IllegalArgumentException.class, () -> WandGhostModel.lineCells(ORIGIN, 1, 0, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> WandGhostModel.lineCells(ORIGIN, 1, 1, 0, 3));
        assertThrows(IllegalArgumentException.class, () -> WandGhostModel.lineCells(ORIGIN, 2, 0, 0, 3));
        assertThrows(IllegalArgumentException.class, () -> WandGhostModel.lineCells(ORIGIN, 0, 0, 0, 3));
    }

    @Test
    void planeFrameIsNineCellsAtConstantHeight() {
        List<WandGhostModel.Cell> cells = WandGhostModel.planeCells(ORIGIN);
        assertEquals(9, cells.size());
        assertTrue(cells.contains(new WandGhostModel.Cell(9, 64, -6)));
        assertTrue(cells.contains(new WandGhostModel.Cell(11, 64, -4)));
        assertTrue(cells.stream().allMatch(cell -> cell.y() == 64));
    }

    @Test
    void replaceRequiresDistinctBoundedCells() {
        assertEquals(2, WandGhostModel.replaceCells(List.of(
            new WandGhostModel.Cell(0, 0, 0), new WandGhostModel.Cell(1, 0, 0))).size());
        assertThrows(IllegalArgumentException.class, () -> WandGhostModel.replaceCells(List.of(
            new WandGhostModel.Cell(0, 0, 0), new WandGhostModel.Cell(0, 0, 0))));
        assertThrows(IllegalArgumentException.class, () -> WandGhostModel.replaceCells(List.of()));
    }

    @Test
    void protectionDenialStillComputesCellsButNeverAllows() {
        List<WandGhostModel.Cell> cells = WandGhostModel.planeCells(ORIGIN);
        WandGhostModel.GhostFrame denied = WandGhostModel.frame(
            WandGhostModel.Mode.PLANE_3X3, cells, ProtectionQueryResult.denied(1L));
        assertFalse(denied.allowed());
        assertEquals("DENIED_PROTECTION", denied.reasonCode());
        assertEquals(9, denied.cells().size());

        WandGhostModel.GhostFrame missing = WandGhostModel.frame(
            WandGhostModel.Mode.LINE, cells, ProtectionQueryResult.notRegistered());
        assertFalse(missing.allowed());
        assertEquals("DENIED_PROTECTION_PROVIDER_MISSING", missing.reasonCode());

        WandGhostModel.GhostFrame allowed = WandGhostModel.frame(
            WandGhostModel.Mode.PLANE_3X3, cells, ProtectionQueryResult.allowed(1L));
        assertTrue(allowed.allowed());
        assertEquals(1, allowed.mode().wire());
    }
}
