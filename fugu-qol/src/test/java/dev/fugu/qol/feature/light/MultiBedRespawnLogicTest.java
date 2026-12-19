package dev.fugu.qol.feature.light;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class MultiBedRespawnLogicTest {

    private static MultiBedRespawnFeature.PreliminaryInput base() {
        return new MultiBedRespawnFeature.PreliminaryInput(
                true, // deathReason
                true, // playerWorldKnown
                false, // playerWorldExcluded
                true, // deathWorldKnown
                false, // deathWorldExcluded
                false, // bedSpawn
                false, // anchorSpawn
                true, // respawnUnchangedSinceLowest
                true, // defaultWorldUsable
                true, // respawnInDefaultWorld
                true); // withinSpawnRadius
    }

    private static MultiBedRespawnFeature.PreliminaryInput flip(int index) {
        var b = base();
        boolean[] v = {
            b.deathReason(), b.playerWorldKnown(), b.playerWorldExcluded(), b.deathWorldKnown(),
            b.deathWorldExcluded(), b.bedSpawn(), b.anchorSpawn(), b.respawnUnchangedSinceLowest(),
            b.defaultWorldUsable(), b.respawnInDefaultWorld(), b.withinSpawnRadius()
        };
        v[index] = !v[index];
        return new MultiBedRespawnFeature.PreliminaryInput(
                v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8], v[9], v[10]);
    }

    @Test
    void preliminaryPassesOnlyWhenAllConditionsHold() {
        assertTrue(MultiBedRespawnFeature.preliminaryPasses(base()));
        assertFalse(MultiBedRespawnFeature.preliminaryPasses(null));
        for (int i = 0; i < 11; i++) {
            assertFalse(
                    MultiBedRespawnFeature.preliminaryPasses(flip(i)),
                    "flipping condition index " + i + " must fail the preliminary gate");
        }
    }

    @Test
    void landingCandidatesAreDeterministicElevenInFixedOrder() {
        // HEAD (10,10), FOOT (10,11).
        List<int[]> candidates = MultiBedRespawnFeature.landingCandidates(10, 10, 10, 11);
        assertEquals(11, candidates.size());
        int[][] expected = {
            {10, 9}, {11, 10}, {10, 11}, {9, 10}, // HEAD: N E S W
            {11, 11}, {10, 12}, {9, 11}, // FOOT remaining (HEAD cell skipped): E S W
            {11, 9}, {9, 9}, {11, 11}, {9, 11} // HEAD diagonals NE NW SE SW
        };
        for (int i = 0; i < expected.length; i++) {
            assertArrayEquals(expected[i], candidates.get(i), "candidate " + i);
        }
    }

    @Test
    void headOffsetFollowsFacing() {
        assertArrayEquals(new int[] {0, 0}, MultiBedRespawnFeature.headOffset("HEAD", "NORTH"));
        assertArrayEquals(new int[] {0, -1}, MultiBedRespawnFeature.headOffset("FOOT", "NORTH"));
        assertArrayEquals(new int[] {0, 1}, MultiBedRespawnFeature.headOffset("FOOT", "SOUTH"));
        assertArrayEquals(new int[] {1, 0}, MultiBedRespawnFeature.headOffset("FOOT", "EAST"));
        assertArrayEquals(new int[] {-1, 0}, MultiBedRespawnFeature.headOffset("FOOT", "WEST"));
        assertEquals(null, MultiBedRespawnFeature.headOffset("FOOT", entityFace()));
        assertEquals(null, MultiBedRespawnFeature.headOffset("OTHER", "NORTH"));
    }

    private static String entityFace() {
        return "SELF";
    }

    @Test
    void safeLandingRejectsDangerousMaterialsAndMissingSupport() {
        assertTrue(
                MultiBedRespawnFeature.isSafeLanding(
                        true, false, "STONE", true, "AIR", true, "AIR", true));
        // Dangerous floor.
        assertFalse(
                MultiBedRespawnFeature.isSafeLanding(
                        true, false, "MAGMA_BLOCK", true, "AIR", true, "AIR", true));
        assertFalse(
                MultiBedRespawnFeature.isSafeLanding(
                        true, false, "CAMPFIRE", true, "AIR", true, "AIR", true));
        // Non-solid / passable support.
        assertFalse(
                MultiBedRespawnFeature.isSafeLanding(
                        false, false, "STONE", true, "AIR", true, "AIR", true));
        assertFalse(
                MultiBedRespawnFeature.isSafeLanding(
                        true, true, "SHORT_GRASS", true, "AIR", true, "AIR", true));
        // Dangerous feet/head cells.
        assertFalse(
                MultiBedRespawnFeature.isSafeLanding(
                        true, false, "STONE", true, "LAVA", true, "AIR", true));
        assertFalse(
                MultiBedRespawnFeature.isSafeLanding(
                        true, false, "STONE", false, "STONE", true, "AIR", true));
        assertFalse(
                MultiBedRespawnFeature.isSafeLanding(
                        true, false, "STONE", true, "AIR", true, "COBWEB", true));
        // Outside the world border.
        assertFalse(
                MultiBedRespawnFeature.isSafeLanding(
                        true, false, "STONE", true, "AIR", true, "AIR", false));
    }

    @Test
    void dangerousMaterialSetsMatchSpec() {
        assertTrue(MultiBedRespawnFeature.isDangerousCellMaterial("LAVA"));
        assertTrue(MultiBedRespawnFeature.isDangerousCellMaterial("END_GATEWAY"));
        assertTrue(MultiBedRespawnFeature.isDangerousCellMaterial("POWDER_SNOW"));
        assertFalse(MultiBedRespawnFeature.isDangerousCellMaterial("STONE"));
        assertTrue(MultiBedRespawnFeature.isDangerousFloorMaterial("POINTED_DRIPSTONE"));
        assertTrue(MultiBedRespawnFeature.isDangerousFloorMaterial("CACTUS"));
        assertFalse(MultiBedRespawnFeature.isDangerousFloorMaterial("LAVA"));
        assertFalse(MultiBedRespawnFeature.isDangerousCellMaterial(null));
    }

    @Test
    void bedProbeCellsAreArithmeticClosureWithoutBlockRefs() {
        // HEAD (10,64,10), FOOT (10,64,11): pair + 6-face neighbours, unique.
        var cells = MultiBedRespawnFeature.bedProbeCells(10, 64, 10, 10, 64, 11);
        assertEquals(12, cells.size());
        assertTrue(cells.stream().anyMatch(c -> c[0] == 10 && c[1] == 63 && c[2] == 10), "below HEAD");
        assertTrue(cells.stream().anyMatch(c -> c[0] == 10 && c[1] == 65 && c[2] == 11), "above FOOT");
        assertTrue(cells.stream().anyMatch(c -> c[0] == 9 && c[1] == 64 && c[2] == 11), "west of FOOT");
        // Chunk closure: border-straddling cells require both chunk columns loaded.
        int[][] border = {{15, 64, 0}, {16, 64, 0}};
        assertTrue(MultiBedRespawnFeature.allChunksLoadedForCells(border, (cx, cz) -> true));
        assertFalse(MultiBedRespawnFeature.allChunksLoadedForCells(border, (cx, cz) -> cx == 0));
        assertFalse(
                MultiBedRespawnFeature.allChunksLoadedForCells(
                        border,
                        (cx, cz) -> {
                            throw new IllegalStateException("boom");
                        }));
    }

    @Test
    void spawnRadiusUsesPlusOneAllowancePerAxis() {
        assertTrue(MultiBedRespawnFeature.withinSpawnRadius(11.0, 0.0, 10));
        assertTrue(MultiBedRespawnFeature.withinSpawnRadius(-11.0, 11.0, 10));
        assertFalse(MultiBedRespawnFeature.withinSpawnRadius(12.0, 0.0, 10));
        assertFalse(MultiBedRespawnFeature.withinSpawnRadius(0.0, 12.0, 10));
        assertTrue(MultiBedRespawnFeature.withinSpawnRadius(1.0, 0.0, 0));
        assertFalse(MultiBedRespawnFeature.withinSpawnRadius(2.0, 0.0, 0));
    }
}
