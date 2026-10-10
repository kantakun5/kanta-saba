package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.block.BlockFace;
import org.junit.jupiter.api.Test;

class SlotMachineLayoutTest {
    @Test
    void yawBuckets() {
        assertEquals(BlockFace.SOUTH, SlotMachineLayout.horizontalYaw(0f));
        assertEquals(BlockFace.WEST, SlotMachineLayout.horizontalYaw(90f));
        assertEquals(BlockFace.NORTH, SlotMachineLayout.horizontalYaw(180f));
        assertEquals(BlockFace.EAST, SlotMachineLayout.horizontalYaw(270f));
        assertEquals(BlockFace.SOUTH, SlotMachineLayout.horizontalYaw(-10f));
    }

    @Test
    void southLeftReelIsEast() {
        SlotMachineLayout.Vec left =
                SlotMachineLayout.worldOffset(BlockFace.SOUTH, SlotMachineLayout.reelRight(0), 0, 0);
        SlotMachineLayout.Vec right =
                SlotMachineLayout.worldOffset(BlockFace.SOUTH, SlotMachineLayout.reelRight(2), 0, 0);
        assertTrue(left.x() > right.x());
    }

    @Test
    void eastForwardIsPlusX() {
        SlotMachineLayout.Vec forward = SlotMachineLayout.worldOffset(BlockFace.EAST, 0, 0, 1);
        assertEquals(1.0, forward.x(), 1e-9);
        assertEquals(0.0, forward.z(), 1e-9);
    }

    @Test
    void leftOfSouthIsEast() {
        assertEquals(BlockFace.EAST, SlotMachineLayout.leftOf(BlockFace.SOUTH));
        assertEquals(BlockFace.WEST, SlotMachineLayout.leftOf(BlockFace.NORTH));
    }

    @Test
    void seatFacesPlayerNotCabinet() {
        assertEquals(BlockFace.NORTH, SlotMachineLayout.seatFacing(BlockFace.SOUTH));
        assertEquals(BlockFace.SOUTH, SlotMachineLayout.seatFacing(BlockFace.NORTH));
        assertEquals(BlockFace.WEST, SlotMachineLayout.seatFacing(BlockFace.EAST));
    }
}
