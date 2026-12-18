package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Contract tests for the single coordinate conversion point (P1-02), the effective horizontal
 * separation (P1-03), the inclusive world border (P2-06), and the directed multi-floor elevator
 * graph (P2-03).
 */
final class RaidCoordinatesAndElevatorTest {
    private static final int[] STRIDES = {8, 16, 25};
    private static final int SEP = 256;

    // ------------------------------------------------------------ slot coordinates

    @Test
    void slotOriginsOffsetByFloorAndCell() {
        for (int stride : STRIDES) {
            for (int floor = 0; floor <= 3; floor++) {
                for (int cellX = 0; cellX <= 2; cellX++) {
                    assertEquals(
                            floor * SEP + cellX * stride,
                            RaidCoordinates.slotOriginX(floor, cellX, stride, SEP));
                    assertEquals(floor * SEP, RaidCoordinates.floorOriginX(floor, SEP));
                }
                for (int cellZ = 0; cellZ <= 3; cellZ++) {
                    assertEquals(cellZ * stride, RaidCoordinates.slotOriginZ(cellZ, stride));
                }
            }
        }
        assertEquals(537, RaidCoordinates.slotOriginX(2, 1, 25, SEP));
        assertEquals(784, RaidCoordinates.slotOriginX(3, 2, 8, SEP));
        assertEquals(50, RaidCoordinates.slotOriginZ(2, 25));
        assertEquals(24, RaidCoordinates.slotOriginZ(3, 8));
        assertEquals(0, RaidCoordinates.slotOriginX(0, 0, 25, SEP));
        assertEquals(512, RaidCoordinates.floorOriginX(2, SEP));
    }

    @Test
    void cellCentersUseHalfBlockOffsets() {
        for (int stride : STRIDES) {
            RaidCell cell = new RaidCell(1, 2, 3);
            int originX = RaidCoordinates.slotOriginX(1, 2, stride, SEP);
            int originZ = RaidCoordinates.slotOriginZ(3, stride);
            assertEquals(
                    originX + stride / 2 + 0.5, RaidCoordinates.cellCenterX(cell, stride, SEP));
            assertEquals(
                    originZ + stride / 2 + 0.5, RaidCoordinates.cellCenterZ(cell, stride));
        }
        assertEquals(318.5, RaidCoordinates.cellCenterX(new RaidCell(1, 2, 3), 25, SEP), 1e-9);
        assertEquals(87.5, RaidCoordinates.cellCenterZ(new RaidCell(1, 2, 3), 25), 1e-9);
        assertEquals(12.5, RaidCoordinates.cellCenterX(new RaidCell(0, 0, 0), 25, SEP), 1e-9);
        assertEquals(4.5, RaidCoordinates.cellCenterX(new RaidCell(0, 0, 0), 8, SEP), 1e-9);
        assertEquals(12.5, RaidCoordinates.cellCenterZ(new RaidCell(0, 0, 0), 25), 1e-9);
        assertThrows(
                NullPointerException.class, () -> RaidCoordinates.cellCenterX(null, 25, SEP));
        assertThrows(NullPointerException.class, () -> RaidCoordinates.cellCenterZ(null, 25));
    }

    @Test
    void detectorCoordinatesAndSingleFeetConversion() {
        for (int stride : STRIDES) {
            RaidCell cell = new RaidCell(2, 1, 2);
            int originX = RaidCoordinates.slotOriginX(2, 1, stride, SEP);
            int originZ = RaidCoordinates.slotOriginZ(2, stride);
            assertEquals(originX + stride / 2, RaidCoordinates.detectorX(cell, stride, SEP));
            assertEquals(
                    originX + stride / 2,
                    RaidCoordinates.detectorX(cell.floor(), cell.x(), stride, SEP));
            assertEquals(originZ + stride / 2, RaidCoordinates.detectorZ(cell, stride));
            assertEquals(originZ + stride / 2, RaidCoordinates.detectorZ(cell.z(), stride));
            assertEquals(64, RaidCoordinates.detectorY(63));
            assertEquals(
                    RaidCoordinates.detectorY(63) + 1.0,
                    RaidCoordinates.feetYFromDetectorY(RaidCoordinates.detectorY(63)));
        }
        assertEquals(549, RaidCoordinates.detectorX(2, 1, 25, SEP));
        assertEquals(318, RaidCoordinates.detectorX(new RaidCell(1, 2, 3), 25, SEP));
        assertEquals(87, RaidCoordinates.detectorZ(new RaidCell(1, 2, 3), 25));
        // B-230 floor contract: floor block at floorY (63), chest/detector blocks at
        // floorY+1 (64). Standing on the floor surface therefore means feet at floorY+1=64,
        // the same Y as planned mob spawns (RaidRoomTemplate emits floorY+1) and one block
        // below the top of the detector block.
        assertEquals(64.0, RaidCoordinates.playerFeetY(63), 1e-9);
        assertEquals(
                RaidCoordinates.playerFeetY(63),
                RaidCoordinates.detectorY(63),
                1e-9,
                "feet on the floor surface share the Y row above the floor block");
        assertEquals(65.0, RaidCoordinates.feetYFromDetectorY(64), 1e-9);
        assertEquals(1.0, RaidCoordinates.feetYFromDetectorY(0), 1e-9);
        // Standing ON TOP of the detector block is one block above standing on the floor;
        // extraction/elevator destinations use that conversion, ordinary floor spawns do not.
        assertEquals(
                RaidCoordinates.playerFeetY(63) + 1.0,
                RaidCoordinates.feetYFromDetectorY(RaidCoordinates.detectorY(63)),
                1e-9);
        assertThrows(
                NullPointerException.class, () -> RaidCoordinates.detectorX(null, 25, SEP));
        assertThrows(NullPointerException.class, () -> RaidCoordinates.detectorZ(null, 25));
    }

    @Test
    void floorSpawnsSharePlayerFeetYAndChestDetectorContract() {
        // B-230: planned mobs spawn at feet level on the floor surface (floorY+1), chests and
        // extract detector blocks sit on the floor at floorY+1, and entrance/center spawns
        // derived from playerFeetY therefore land on the walking surface without falling.
        RaidBuildPlan plan =
                RaidModuleSynthesizer.synthesize(
                        3, 4, 2, 8, 25, 256, 63, 4, 4242L, null, 12, 1);
        double feetY = RaidCoordinates.playerFeetY(63);
        assertEquals(64.0, feetY, 1e-9);
        assertFalse(plan.mobSpawns().isEmpty(), "fixture must contain planned mobs");
        for (RaidMobSpec mob : plan.mobSpawns()) {
            assertEquals(feetY, mob.y(), 1e-9, "planned mob must spawn at floor feet Y: " + mob);
        }
        assertFalse(plan.chests().isEmpty(), "fixture must contain chests");
        for (RaidChestSpec chest : plan.chests()) {
            assertEquals(
                    RaidCoordinates.detectorY(63),
                    chest.y(),
                    "chest block sits on the floor at floorY+1: " + chest);
        }
        assertFalse(plan.extractPoints().isEmpty(), "fixture must contain extract points");
        for (RaidExtractPoint point : plan.extractPoints()) {
            assertEquals(RaidCoordinates.detectorY(63), point.detectorY());
            assertEquals(
                    RaidCoordinates.feetYFromDetectorY(point.detectorY()),
                    point.centerY(),
                    1e-9,
                    "standing on the lodestone detector is one block above the floor");
        }
    }

    @Test
    void testBuildTierDefaultsToTier1Equivalent() {
        // B-230: /raid test with no tier is T1-equivalent (2F / 900s), explicit tiers unchanged.
        assertEquals(RaidTier.TIER_1, RaidWorldService.effectiveTierForBuild(null));
        assertEquals(2, RaidWorldService.floorCountForBuild(null));
        assertEquals(900, RaidWorldService.effectiveTierForBuild(null).durationSeconds());
        assertEquals(RaidTier.TIER_3, RaidWorldService.effectiveTierForBuild(RaidTier.TIER_3));
        assertEquals(3, RaidWorldService.floorCountForBuild(RaidTier.TIER_3));
        assertEquals(4, RaidWorldService.floorCountForBuild(RaidTier.TIER_4));
    }

    // ------------------------------------------------------------ effective separation (P1-03)

    @Test
    void effectiveSeparationKeepsDefault256ForStandardLayouts() {
        assertEquals(256, RaidCoordinates.effectiveFloorSeparationX(256, 75, 10));
        assertEquals(256, RaidCoordinates.effectiveFloorSeparationX(256, 75, 9));
        assertEquals(256, RaidCoordinates.effectiveFloorSeparationX(256, 75, 2));
        assertEquals(256, RaidCoordinates.effectiveFloorSeparationX(256, 0, 10));
        // A configured value above the minimum is kept.
        assertEquals(300, RaidCoordinates.effectiveFloorSeparationX(300, 75, 10));
        assertEquals(500, RaidCoordinates.effectiveFloorSeparationX(500, 200, 10));
    }

    @Test
    void effectiveSeparationRaisesForWideLayouts() {
        // width=8, maxSize=25 -> floorSpanX=200, view=10 -> minGap=176 -> 376.
        assertEquals(376, RaidCoordinates.effectiveFloorSeparationX(256, 200, 10));
        assertEquals(376, RaidCoordinates.effectiveFloorSeparationX(376, 200, 10));
        assertEquals(376, RaidCoordinates.effectiveFloorSeparationX(200, 200, 10));
        // width=8 with a 25 maximum and max-size 8 -> floorSpanX=64 -> raised to 240.
        assertEquals(240, RaidCoordinates.effectiveFloorSeparationX(128, 64, 10));
    }

    @Test
    void effectiveSeparationHonoursViewDistanceAndUpperCap() {
        // view-distance 11 -> minGap=192 -> 267.
        assertEquals(267, RaidCoordinates.effectiveFloorSeparationX(256, 75, 11));
        // view-distance 12 -> minGap=208 -> 283.
        assertEquals(283, RaidCoordinates.effectiveFloorSeparationX(256, 75, 12));
        // view-distance 20 -> minGap=336 -> 411.
        assertEquals(411, RaidCoordinates.effectiveFloorSeparationX(256, 75, 20));
        // View distances below 2 clamp to the 128 minimum gap; a small configured
        // separation is raised to span + gap instead of being kept.
        assertEquals(203, RaidCoordinates.effectiveFloorSeparationX(128, 75, 0));
        assertEquals(203, RaidCoordinates.effectiveFloorSeparationX(128, 75, 1));
        assertEquals(203, RaidCoordinates.effectiveFloorSeparationX(128, 75, -5));
        // Default 3x4 layout keeps X+256 even at view-distance 11? 75+192=267 > 256, raise.
        assertEquals(267, RaidCoordinates.effectiveFloorSeparationX(256, 75, 11));
        // Upper cap = max(1024, minSep + 64).
        assertEquals(1024, RaidCoordinates.effectiveFloorSeparationX(2048, 75, 10));
        assertEquals(1024, RaidCoordinates.effectiveFloorSeparationX(1024, 75, 10));
        // floorSpanX=1000, view=10 -> minSep=1176, maxSep=1240.
        assertEquals(1240, RaidCoordinates.effectiveFloorSeparationX(2000, 1000, 10));
        assertEquals(1200, RaidCoordinates.effectiveFloorSeparationX(1200, 1000, 10));
        assertEquals(1176, RaidCoordinates.effectiveFloorSeparationX(1000, 1000, 10));
    }

    @Test
    void effectiveSeparationAlwaysCoversSpanPlusMinimumGap() {
        for (int viewDistance = 0; viewDistance <= 16; viewDistance++) {
            for (int span : new int[] {0, 64, 75, 200, 400}) {
                for (int configured : new int[] {0, 128, 256, 512, 2048}) {
                    int effective =
                            RaidCoordinates.effectiveFloorSeparationX(
                                    configured, span, viewDistance);
                    int minGap = Math.max(128, Math.max(2, viewDistance) * 16 + 16);
                    assertTrue(
                            effective >= span + minGap,
                            "separation must keep the gap: span="
                                    + span
                                    + " view="
                                    + viewDistance
                                    + " -> "
                                    + effective);
                    assertTrue(
                            effective <= Math.max(1024, span + minGap + 64),
                            "separation must respect the upper cap");
                }
            }
        }
    }

    // ------------------------------------------------------------ world border (P2-06)

    @Test
    void worldBorderIncludesNegativeMarginsThroughTheTopFloor() {
        List<RaidBuildBounds> regions =
                List.of(
                        RaidBuildBounds.floorClearBounds(0, 3, 4, 25, 63, 4, -64, 319),
                        RaidBuildBounds.floorClearBounds(256, 3, 4, 25, 63, 4, -64, 319),
                        RaidBuildBounds.floorClearBounds(512, 3, 4, 25, 63, 4, -64, 319),
                        RaidBuildBounds.floorClearBounds(768, 3, 4, 25, 63, 4, -64, 319));
        RaidCoordinates.WorldBorderSpec spec = RaidCoordinates.worldBorderFor(regions);

        RaidBuildBounds union = RaidBuildBounds.unionAll(regions);
        assertEquals(-4, union.minX());
        assertEquals(847, union.maxX());
        assertEquals(-4, union.minZ());
        assertEquals(104, union.maxZ());

        assertEquals((double) (union.minX() + union.maxX() + 1) / 2.0, spec.centerX(), 1e-9);
        assertEquals((double) (union.minZ() + union.maxZ() + 1) / 2.0, spec.centerZ(), 1e-9);
        assertEquals(422.0, spec.centerX(), 1e-9);
        assertEquals(50.5, spec.centerZ(), 1e-9);
        double spanX = union.maxX() - union.minX() + 1;
        double spanZ = union.maxZ() - union.minZ() + 1;
        assertEquals(980.0, spec.size(), 1e-9);
        assertEquals(Math.max(512.0, Math.max(spanX, spanZ) + 128.0), spec.size(), 1e-9);

        double half = spec.size() / 2.0;
        for (RaidBuildBounds region : regions) {
            for (int x : new int[] {region.minX(), region.maxX()}) {
                for (int z : new int[] {region.minZ(), region.maxZ()}) {
                    assertTrue(
                            x >= spec.centerX() - half && x <= spec.centerX() + half,
                            "region corner X outside border: " + region);
                    assertTrue(
                            z >= spec.centerZ() - half && z <= spec.centerZ() + half,
                            "region corner Z outside border: " + region);
                }
            }
        }
        // The top-floor far edge (847) and the floor-0 negative margin (-4) both fit.
        assertTrue(spec.centerX() + half >= 847.0);
        assertTrue(spec.centerX() - half <= -4.0);
        assertTrue(spec.centerZ() + half >= 104.0);
        assertTrue(spec.centerZ() - half <= -4.0);
    }

    @Test
    void worldBorderUsesInclusiveCentersAndMinimumSize() {
        RaidCoordinates.WorldBorderSpec single =
                RaidCoordinates.worldBorderFor(
                        List.of(new RaidBuildBounds(0, 15, 63, 68, 0, 15)));
        assertEquals(8.0, single.centerX(), 1e-9);
        assertEquals(8.0, single.centerZ(), 1e-9);
        assertEquals(512.0, single.size(), 1e-9);

        RaidCoordinates.WorldBorderSpec odd =
                RaidCoordinates.worldBorderFor(
                        List.of(new RaidBuildBounds(0, 10, 63, 68, 0, 20)));
        assertEquals(5.5, odd.centerX(), 1e-9, "(0+10+1)/2 keeps the inclusive center");
        assertEquals(10.5, odd.centerZ(), 1e-9);
        assertEquals(512.0, odd.size(), 1e-9);

        // A negative-only floor 0 region stays fully inside a 512 minimum border.
        RaidBuildBounds negative = RaidBuildBounds.floorClearBounds(-256, 2, 2, 8, 63, 4, -64, 319);
        RaidCoordinates.WorldBorderSpec negativeSpec =
                RaidCoordinates.worldBorderFor(List.of(negative));
        assertEquals(
                (double) (negative.minX() + negative.maxX() + 1) / 2.0,
                negativeSpec.centerX(),
                1e-9);
        double half = negativeSpec.size() / 2.0;
        assertTrue(negative.minX() >= negativeSpec.centerX() - half);
        assertTrue(negative.maxX() <= negativeSpec.centerX() + half);
        assertTrue(negative.minZ() >= negativeSpec.centerZ() - half);
        assertTrue(negative.maxZ() <= negativeSpec.centerZ() + half);
    }

    @Test
    void worldBorderRejectsEmptyRegions() {
        assertThrows(IllegalArgumentException.class, () -> RaidCoordinates.worldBorderFor(null));
        assertThrows(IllegalArgumentException.class, () -> RaidCoordinates.worldBorderFor(List.of()));
    }

    // ------------------------------------------------------------ elevator graph (P2-03)

    private static final RaidElevatorGraph.BlockKey F0 = new RaidElevatorGraph.BlockKey(12, 64, 12);
    private static final RaidElevatorGraph.BlockKey F1 =
            new RaidElevatorGraph.BlockKey(268, 64, 12);
    private static final RaidElevatorGraph.BlockKey F2 =
            new RaidElevatorGraph.BlockKey(524, 64, 12);
    private static final RaidElevatorGraph.BlockKey F3 =
            new RaidElevatorGraph.BlockKey(780, 64, 12);

    @Test
    void threeFloorElevatorRoutesEachDirection() {
        RaidElevatorGraph graph = new RaidElevatorGraph();
        graph.link(F0, 0, F1, 1);
        graph.link(F1, 1, F2, 2);

        assertEquals(new RaidElevatorGraph.FloorTarget(268, 64, 12, 1), graph.resolve(F0, true));
        assertNull(graph.resolve(F0, false), "1F has nothing below it");

        assertEquals(new RaidElevatorGraph.FloorTarget(524, 64, 12, 2), graph.resolve(F1, true));
        assertEquals(new RaidElevatorGraph.FloorTarget(12, 64, 12, 0), graph.resolve(F1, false));

        assertNull(graph.resolve(F2, true), "top floor has nothing above it");
        assertEquals(new RaidElevatorGraph.FloorTarget(268, 64, 12, 1), graph.resolve(F2, false));

        assertTrue(graph.hasUp(F0));
        assertTrue(graph.hasUp(F1));
        assertFalse(graph.hasUp(F2));
        assertFalse(graph.hasDown(F0));
        assertTrue(graph.hasDown(F1));
        assertTrue(graph.hasDown(F2));

        assertEquals(3, graph.sensorCount());
        assertEquals(2, graph.linkCount());
    }

    @Test
    void fourFloorChainCoversEveryDirection() {
        RaidElevatorGraph graph = new RaidElevatorGraph();
        graph.link(F0, 0, F1, 1);
        graph.link(F1, 1, F2, 2);
        graph.link(
                new RaidElevatorLinkSpec(2, 524, 64, 12, 3, 780, 64, 12));

        assertEquals(4, graph.sensorCount());
        assertEquals(3, graph.linkCount());
        for (int floor = 0; floor < 4; floor++) {
            RaidElevatorGraph.BlockKey key =
                    switch (floor) {
                        case 0 -> F0;
                        case 1 -> F1;
                        case 2 -> F2;
                        default -> F3;
                    };
            RaidElevatorGraph.FloorTarget up = graph.resolve(key, true);
            RaidElevatorGraph.FloorTarget down = graph.resolve(key, false);
            if (floor < 3) {
                assertEquals(floor + 1, up.targetFloor());
                assertTrue(graph.hasUp(key));
            } else {
                assertNull(up);
                assertFalse(graph.hasUp(key));
            }
            if (floor > 0) {
                assertEquals(floor - 1, down.targetFloor());
                assertTrue(graph.hasDown(key));
            } else {
                assertNull(down);
                assertFalse(graph.hasDown(key));
            }
        }
        assertEquals(new RaidElevatorGraph.FloorTarget(780, 64, 12, 3), graph.resolve(F2, true));
        assertEquals(new RaidElevatorGraph.FloorTarget(524, 64, 12, 2), graph.resolve(F3, false));
    }

    @Test
    void graphRejectsInvalidOrNullLinks() {
        RaidElevatorGraph graph = new RaidElevatorGraph();
        assertThrows(IllegalArgumentException.class, () -> graph.link(F1, 1, F0, 1));
        assertThrows(IllegalArgumentException.class, () -> graph.link(F2, 2, F1, 1));
        assertThrows(IllegalArgumentException.class, () -> graph.link(F0, -1, F1, 1));
        assertThrows(NullPointerException.class, () -> graph.link(null, 0, F1, 1));
        assertThrows(NullPointerException.class, () -> graph.link(F0, 0, null, 1));
        assertThrows(NullPointerException.class, () -> graph.link((RaidElevatorLinkSpec) null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new RaidElevatorLinkSpec(1, 0, 0, 0, 1, 1, 1, 1));
        assertEquals(0, graph.sensorCount());
        assertEquals(0, graph.linkCount());
    }

    @Test
    void graphClearRemovesEverySensorAndLink() {
        RaidElevatorGraph graph = new RaidElevatorGraph();
        graph.link(F0, 0, F1, 1);
        graph.link(F1, 1, F2, 2);
        assertEquals(3, graph.sensorCount());

        graph.clear();

        assertEquals(0, graph.sensorCount());
        assertEquals(0, graph.linkCount());
        for (RaidElevatorGraph.BlockKey key : List.of(F0, F1, F2)) {
            assertFalse(graph.hasUp(key));
            assertFalse(graph.hasDown(key));
            assertNull(graph.resolve(key, true));
            assertNull(graph.resolve(key, false));
        }
    }

    @Test
    void graphHandlesNullKeysSafely() {
        RaidElevatorGraph graph = new RaidElevatorGraph();
        graph.link(F0, 0, F1, 1);

        assertNull(graph.resolve(null, true));
        assertNull(graph.resolve(null, false));
        assertFalse(graph.hasUp(null));
        assertFalse(graph.hasDown(null));

        RaidElevatorGraph.BlockKey unknown = new RaidElevatorGraph.BlockKey(999, 64, 999);
        assertNull(graph.resolve(unknown, true));
        assertNull(graph.resolve(unknown, false));
        assertEquals(2, graph.sensorCount(), "unknown lookups must not register sensors");
    }
}
