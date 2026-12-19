package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.World;
import org.junit.jupiter.api.Test;

/**
 * B-257 (G5-M21-03 / B222-D118): crazy packs must never spawn in raid / colosseum / lounge
 * worlds, on liquid surfaces, on the Nether bedrock ceiling, or on lit (spawn-suppressed)
 * ground; an ordinary dark solid spot keeps the existing behaviour. Spot classification
 * (solid floor / air feet+head) is passed to the pure predicate as booleans.
 */
class CrazyPackSpawnerBoundaryTest {

    private static final boolean SOLID_FLOOR = true;
    private static final boolean AIR = true;

    @Test
    void excludedWorldNamesCoverRaidColosseumLoungeAndCasino() {
        assertTrue(CrazyPackSpawner.isExcludedWorldName("fugu_raid"));
        assertTrue(CrazyPackSpawner.isExcludedWorldName("FUGU_RAID_session_1"));
        assertTrue(CrazyPackSpawner.isExcludedWorldName("fugu_hunt_arena"));
        assertTrue(CrazyPackSpawner.isExcludedWorldName("custom_colosseum"));
        assertTrue(CrazyPackSpawner.isExcludedWorldName("fugu_lounge"));
        assertTrue(CrazyPackSpawner.isExcludedWorldName("casino_world"));
        assertFalse(CrazyPackSpawner.isExcludedWorldName("world"));
        assertFalse(CrazyPackSpawner.isExcludedWorldName("world_nether"));
        assertFalse(CrazyPackSpawner.isExcludedWorldName("world_the_end"));
    }

    @Test
    void unknownWorldNameIsExcludedFailClosed() {
        assertTrue(CrazyPackSpawner.isExcludedWorldName(null));
        assertTrue(CrazyPackSpawner.isExcludedWorldName(""));
        assertTrue(CrazyPackSpawner.isExcludedWorldName("   "));
        assertTrue(CrazyPackSpawner.isExcludedWorld(null));
    }

    @Test
    void ordinaryDarkSolidSpotIsAllowed() {
        assertTrue(allowed("world", World.Environment.NORMAL, 64, SOLID_FLOOR, AIR, AIR, 0));
        assertTrue(
                allowed("world_nether", World.Environment.NETHER, 40, SOLID_FLOOR, AIR, AIR, 0));
    }

    @Test
    void liquidSurfacesAreRejected() {
        // Feet/head in liquid (not air) and a liquid/non-solid floor are all denied.
        assertFalse(allowed("world", World.Environment.NORMAL, 64, SOLID_FLOOR, false, AIR, 0));
        assertFalse(allowed("world", World.Environment.NORMAL, 64, SOLID_FLOOR, AIR, false, 0));
        assertFalse(allowed("world", World.Environment.NORMAL, 64, false, AIR, AIR, 0));
    }

    @Test
    void netherBedrockCeilingIsRejected() {
        assertFalse(
                allowed("world_nether", World.Environment.NETHER, 128, SOLID_FLOOR, AIR, AIR, 0));
        assertFalse(
                allowed("world_nether", World.Environment.NETHER, 200, SOLID_FLOOR, AIR, AIR, 0));
    }

    @Test
    void litSpawnSuppressedGroundIsRejected() {
        assertFalse(
                allowed("world", World.Environment.NORMAL, 64, SOLID_FLOOR, AIR, AIR, 14),
                "block light > 0 means the spot is spawn-suppressed (protected/lit base)");
    }

    @Test
    void nonSolidFloorAndBlockedHeadroomAreRejected() {
        assertFalse(allowed("world", World.Environment.NORMAL, 64, false, AIR, AIR, 0));
        assertFalse(allowed("world", World.Environment.NORMAL, 64, SOLID_FLOOR, false, AIR, 0));
        assertFalse(allowed("world", World.Environment.NORMAL, 64, SOLID_FLOOR, AIR, false, 0));
    }

    @Test
    void excludedWorldsRejectEvenOtherwiseValidSpots() {
        assertFalse(allowed("fugu_raid", World.Environment.NORMAL, 64, SOLID_FLOOR, AIR, AIR, 0));
        assertFalse(
                allowed("fugu_hunt_arena", World.Environment.NORMAL, 64, SOLID_FLOOR, AIR, AIR, 0));
        assertFalse(
                allowed("fugu_lounge", World.Environment.NORMAL, 64, SOLID_FLOOR, AIR, AIR, 0));
    }

    @Test
    void nullInputsAreDeniedFailClosed() {
        assertFalse(allowed(null, World.Environment.NORMAL, 64, SOLID_FLOOR, AIR, AIR, 0));
        assertFalse(allowed("world", null, 64, SOLID_FLOOR, AIR, AIR, 0));
        assertFalse(allowed("", World.Environment.NORMAL, 64, SOLID_FLOOR, AIR, AIR, 0));
    }

    private static boolean allowed(
            String worldName,
            World.Environment environment,
            int spotY,
            boolean floorSolidNonLiquid,
            boolean feetAir,
            boolean headAir,
            int blockLight) {
        return CrazyPackSpawner.isAllowedSpawnSpot(
                worldName, environment, spotY, floorSolidNonLiquid, feetAir, headAir, blockLight);
    }
}
