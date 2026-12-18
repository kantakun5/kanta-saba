package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Layout tests for legacy P2 single-floor use and B-130 P3 multi-floor layouts (2..4). */
final class RaidLayoutGeneratorTest {
    private static final int WIDTH = 3;
    private static final int DEPTH = 4;
    private static final long[] SEEDS = {1L, 2L, 3L, 7L, 42L, 99L, 12345L, 54321L};
    private static final int[] FLOOR_COUNTS = {2, 3, 4};

    @Test
    void generatesTwelveConnectedCells() {
        RaidLayout layout = RaidLayoutGenerator.generate(WIDTH, DEPTH, 12345L);
        assertEquals(12, layout.cells().size());
        assertEquals(new RaidCell(0, 0), layout.entrance());
        assertEquals(new RaidCell(2, 3), layout.exit());

        Set<RaidCell> reached = new HashSet<>();
        Deque<RaidCell> queue = new ArrayDeque<>();
        queue.add(layout.entrance());
        reached.add(layout.entrance());
        while (!queue.isEmpty()) {
            RaidCell current = queue.poll();
            for (RaidDirection direction : layout.connections(current)) {
                RaidCell next = current.plus(direction);
                if (reached.add(next)) {
                    queue.add(next);
                }
            }
        }
        assertEquals(layout.cells().size(), reached.size());
        assertTrue(reached.contains(layout.exit()));
    }

    @Test
    void connectionsAreSymmetricAndInBounds() {
        RaidLayout layout = RaidLayoutGenerator.generate(WIDTH, DEPTH, 7L);
        for (RaidCell cell : layout.cells()) {
            for (RaidDirection direction : layout.connections(cell)) {
                RaidCell next = cell.plus(direction);
                assertTrue(next.x() >= 0 && next.x() < WIDTH);
                assertTrue(next.z() >= 0 && next.z() < DEPTH);
                assertTrue(layout.connected(next, direction.opposite()));
            }
        }
    }

    @Test
    void seedIsReproducible() {
        RaidLayout a = RaidLayoutGenerator.generate(WIDTH, DEPTH, 99L);
        RaidLayout b = RaidLayoutGenerator.generate(WIDTH, DEPTH, 99L);
        for (RaidCell cell : a.cells()) {
            assertEquals(a.connections(cell), b.connections(cell));
            assertEquals(a.type(cell), b.type(cell));
        }
    }

    @Test
    void typesMatchDegree() {
        RaidLayout layout = RaidLayoutGenerator.generate(WIDTH, DEPTH, 3L);
        assertEquals(RaidModuleType.ENTRANCE, layout.type(layout.entrance()));
        assertEquals(RaidModuleType.EXIT, layout.type(layout.exit()));
        for (RaidCell cell : layout.cells()) {
            if (cell.equals(layout.entrance()) || cell.equals(layout.exit())) {
                continue;
            }
            int degree = layout.degree(cell);
            if (degree <= 1) {
                assertEquals(RaidModuleType.LOOT, layout.type(cell));
            } else if (degree == 2) {
                assertFalse(layout.type(cell) == RaidModuleType.LOOT);
            } else {
                assertEquals(RaidModuleType.JUNCTION, layout.type(cell));
            }
        }
    }

    // ------------------------------------------------------------ P3 multi-floor

    @Test
    void legacySingleFloorKeepsFixedSizeAndNoElevator() {
        RaidLayout layout = RaidLayoutGenerator.generate(WIDTH, DEPTH, 12345L);
        assertEquals(1, layout.floorCount());
        assertEquals(16, layout.minRoomSize());
        assertEquals(16, layout.maxRoomSize());
        assertEquals(16, layout.cellStride());
        assertEquals(Math.max(128, WIDTH * 16 + 32), layout.floorSeparationX());
        assertTrue(layout.elevatorCells().isEmpty());
        assertEquals(Map.of(), elevatorCellsByFloor(layout), "legacy layouts have no elevator");
        for (RaidCell cell : layout.cells()) {
            assertEquals(new RaidRoomSize(16, 16), layout.roomSize(cell));
            assertEquals(0, cell.floor());
        }
        assertEquals(new RaidCell(0, 0, 0), layout.entrance());
        assertEquals(new RaidCell(0, WIDTH - 1, DEPTH - 1), layout.exit());
    }

    @Test
    void multiFloorLayoutReachesEveryCellAndTopExit() {
        for (int floors : FLOOR_COUNTS) {
            for (long seed : SEEDS) {
                RaidLayout layout =
                        RaidLayoutGenerator.generate(WIDTH, DEPTH, floors, 8, 25, 256, seed);
                String label = "floors=" + floors + " seed=" + seed;
                assertEquals(floors * WIDTH * DEPTH, layout.cells().size(), label);
                assertEquals(new RaidCell(0, 0, 0), layout.entrance(), label);
                assertEquals(
                        new RaidCell(floors - 1, WIDTH - 1, DEPTH - 1), layout.exit(), label);

                Set<RaidCell> reached = reachableThroughElevators(layout);
                assertEquals(layout.cells().size(), reached.size(), label + ": unreachable cells");
                assertTrue(reached.contains(layout.exit()), label + ": exit not reachable");
                assertTrue(reached.contains(layout.entrance()), label);
                for (RaidCell cell : layout.cells()) {
                    assertTrue(reached.contains(cell), label + ": missing " + cell);
                }
            }
        }
    }

    @Test
    void tierAwareGenerationExcludesTier4EliteVaultForT1T2AcrossSeeds() {
        // B-230 invariant: T1 (2F) and T2 (3F) layouts never contain a TIER_4_ELITE_VAULT
        // template (nor its elite guard) on any cell, for any seed.
        for (RaidTier tier : new RaidTier[] {RaidTier.TIER_1, RaidTier.TIER_2}) {
            int floors = tier.floors();
            for (long seed = 0; seed < 64; seed++) {
                RaidLayout layout =
                        RaidLayoutGenerator.generate(WIDTH, DEPTH, floors, 8, 25, 256, seed, tier);
                String label = tier + " seed=" + seed;
                assertEquals(floors, layout.floorCount(), label);
                for (RaidCell cell : layout.cells()) {
                    RaidRoomTemplate template = RaidRoomCatalog.requireById(cell.templateId());
                    assertTrue(
                            RaidRoomCatalog.isEligibleForTier(template, tier),
                            label + ": ineligible template " + template.id() + " at " + cell);
                    assertTrue(
                            template.lootTier() != RaidLootTier.TIER_4_ELITE_VAULT,
                            label + ": T4 elite template leaked at " + cell);
                    assertFalse(template.elite(), label + ": elite template leaked " + template.id());
                    for (RaidMobArchetype mob : template.mobArchetypes()) {
                        assertFalse(
                                mob.elite(),
                                label + ": elite mob " + mob + " leaked via " + template.id());
                    }
                }
            }
        }
    }

    @Test
    void tierAwareGenerationKeepsT3T4LayoutsIdenticalToLegacy() {
        // B-230 compat: T3 (3F) and T4 (4F) tier-aware generation equals the legacy
        // tier-unspecified generation for the same seed/floor count.
        for (RaidTier tier : new RaidTier[] {RaidTier.TIER_3, RaidTier.TIER_4}) {
            int floors = tier.floors();
            for (long seed : SEEDS) {
                RaidLayout legacy =
                        RaidLayoutGenerator.generate(WIDTH, DEPTH, floors, 8, 25, 256, seed);
                RaidLayout aware =
                        RaidLayoutGenerator.generate(WIDTH, DEPTH, floors, 8, 25, 256, seed, tier);
                String label = tier + " seed=" + seed;
                assertEquals(legacy.cells(), aware.cells(), label + ": cells");
                assertEquals(legacy.types(), aware.types(), label + ": types");
                assertEquals(legacy.connections(), aware.connections(), label + ": connections");
                assertEquals(legacy.roomSizes(), aware.roomSizes(), label + ": roomSizes");
            }
        }
        // And the T4 elite pool remains reachable in generated T4 layouts over many seeds.
        boolean sawEliteVault = false;
        for (long seed = 0; seed < 64 && !sawEliteVault; seed++) {
            RaidLayout layout =
                    RaidLayoutGenerator.generate(
                            WIDTH, DEPTH, 4, 8, 25, 256, seed, RaidTier.TIER_4);
            for (RaidCell cell : layout.cells()) {
                if (RaidRoomCatalog.requireById(cell.templateId()).lootTier()
                        == RaidLootTier.TIER_4_ELITE_VAULT) {
                    sawEliteVault = true;
                    break;
                }
            }
        }
        assertTrue(sawEliteVault, "T4 layouts must still be able to draw TIER_4_ELITE_VAULT rooms");
    }

    @Test
    void minimumTwoByTwoByTwoLayoutIsFullyReachable() {
        RaidLayout layout = RaidLayoutGenerator.generate(2, 2, 2, 8, 8, 128, 1L);
        assertEquals(2, layout.floorCount());
        assertEquals(8, layout.cells().size());
        assertEquals(8, layout.cellStride());
        assertEquals(new RaidCell(0, 0, 0), layout.entrance());
        assertEquals(new RaidCell(1, 1, 1), layout.exit());
        assertEquals(2, layout.elevatorCells().size(), "one shaft per floor");

        Set<RaidCell> reached = reachableThroughElevators(layout);
        assertEquals(8, reached.size());
        assertTrue(reached.contains(layout.exit()));

        for (RaidCell cell : layout.cells()) {
            RaidDirection[] neighbours = RaidDirection.values();
            for (RaidDirection direction : neighbours) {
                RaidCell next = cell.plus(direction);
                if (layout.cellAt(next.floor(), next.x(), next.z()) == null) {
                    continue;
                }
                assertEquals(
                        layout.connected(next, direction.opposite()),
                        layout.connected(cell, direction),
                        "asymmetric connection " + cell + " " + direction);
            }
        }
    }

    @Test
    void elevatorShaftSpansEveryFloorAndAvoidsCorners() {
        for (int floors : FLOOR_COUNTS) {
            for (long seed : SEEDS) {
                RaidLayout layout =
                        RaidLayoutGenerator.generate(WIDTH, DEPTH, floors, 10, 25, 256, seed);
                List<RaidCell> shaft = layout.elevatorCells();
                String label = "floors=" + floors + " seed=" + seed;
                assertEquals(floors, shaft.size(), label);
                RaidCell first = shaft.get(0);
                for (int floor = 0; floor < floors; floor++) {
                    RaidCell cell = shaft.get(floor);
                    assertEquals(floor, cell.floor(), label);
                    assertEquals(first.x(), cell.x(), label);
                    assertEquals(first.z(), cell.z(), label);
                    assertFalse(
                            cell.x() == 0 && cell.z() == 0,
                            label + ": shaft must not sit on the entrance");
                    assertFalse(
                            cell.x() == WIDTH - 1 && cell.z() == DEPTH - 1,
                            label + ": shaft must not sit on the exit");
                    assertEquals(RaidModuleType.ELEVATOR, layout.type(cell), label);
                }
            }
        }
        // A single floor never needs a shaft.
        assertTrue(RaidLayoutGenerator.generate(3, 4, 1, 8, 25, 256, 5L).elevatorCells().isEmpty());
    }

    @Test
    void everyLayoutHasAtLeastOneLootRoom() {
        for (int floors : FLOOR_COUNTS) {
            for (long seed : SEEDS) {
                RaidLayout layout =
                        RaidLayoutGenerator.generate(WIDTH, DEPTH, floors, 8, 25, 256, seed);
                int loot = 0;
                for (RaidCell cell : layout.cells()) {
                    if (layout.type(cell) == RaidModuleType.LOOT) {
                        loot++;
                    }
                }
                assertTrue(loot >= 1, "floors=" + floors + " seed=" + seed + ": no LOOT room");
            }
        }
    }

    @Test
    void roomSizesStayInsideEachTypeRange() {
        for (int floors : FLOOR_COUNTS) {
            for (long seed : SEEDS) {
                RaidLayout layout =
                        RaidLayoutGenerator.generate(WIDTH, DEPTH, floors, 8, 25, 256, seed);
                String label = "floors=" + floors + " seed=" + seed;
                for (RaidCell cell : layout.cells()) {
                    RaidModuleType type = layout.type(cell);
                    RaidRoomSize size = layout.roomSize(cell);
                    int[] range = recommendedRange(type);
                    int lo = Math.max(8, Math.min(25, range[0]));
                    int hi = Math.max(8, Math.min(25, range[1]));
                    assertTrue(
                            size.width() >= lo && size.width() <= hi,
                            label + " " + type + " width=" + size.width() + " range=" + lo + ".." + hi);
                    assertTrue(
                            size.depth() >= lo && size.depth() <= hi,
                            label + " " + type + " depth=" + size.depth() + " range=" + lo + ".." + hi);
                    assertTrue(size.width() >= RaidRoomSize.MIN_SIZE);
                    assertTrue(size.width() <= RaidRoomSize.MAX_SIZE);
                    assertTrue(size.depth() >= RaidRoomSize.MIN_SIZE);
                    assertTrue(size.depth() <= RaidRoomSize.MAX_SIZE);
                }
            }
        }
    }

    @Test
    void fixedRoomSizeBoundsCollapseToSingleValue() {
        RaidLayout minimum = RaidLayoutGenerator.generate(WIDTH, DEPTH, 3, 8, 8, 256, 7L);
        assertEquals(8, minimum.cellStride());
        for (RaidCell cell : minimum.cells()) {
            assertEquals(new RaidRoomSize(8, 8), minimum.roomSize(cell));
        }
        assertTrue(
                minimum.roomSizes().values().stream().allMatch(size -> size.width() == 8),
                "min=max=8 must produce only 8x8 rooms");
        assertTrue(
                minimum.roomSizes().values().stream().allMatch(size -> size.depth() == 8),
                "min=max=8 must produce only 8x8 rooms");

        RaidLayout maximum = RaidLayoutGenerator.generate(WIDTH, DEPTH, 3, 25, 25, 256, 7L);
        assertEquals(25, maximum.cellStride());
        for (RaidCell cell : maximum.cells()) {
            assertEquals(new RaidRoomSize(25, 25), maximum.roomSize(cell));
        }
    }

    @Test
    void narrowRangeClampsEveryTypeIntoConfiguredBounds() {
        RaidLayout layout = RaidLayoutGenerator.generate(WIDTH, DEPTH, 3, 8, 11, 256, 12345L);
        for (RaidCell cell : layout.cells()) {
            RaidRoomSize size = layout.roomSize(cell);
            assertTrue(size.width() >= 8 && size.width() <= 11, "width " + size);
            assertTrue(size.depth() >= 8 && size.depth() <= 11, "depth " + size);
            int[] range = recommendedRange(layout.type(cell));
            int expectedLo = Math.max(8, Math.min(11, range[0]));
            int expectedHi = Math.max(8, Math.min(11, range[1]));
            assertTrue(size.width() >= expectedLo && size.width() <= expectedHi, cell + " " + size);
            assertTrue(size.depth() >= expectedLo && size.depth() <= expectedHi, cell + " " + size);
        }
        // The entrance/exit and junction windows collapse completely at max=11.
        for (RaidCell cell : layout.cells()) {
            RaidModuleType type = layout.type(cell);
            if (type == RaidModuleType.ENTRANCE || type == RaidModuleType.EXIT
                    || type == RaidModuleType.JUNCTION) {
                assertEquals(new RaidRoomSize(11, 11), layout.roomSize(cell), cell + " " + type);
            }
        }
    }

    @Test
    void multiSeedLayoutsAreReproducible() {
        for (int floors : FLOOR_COUNTS) {
            for (long seed : SEEDS) {
                RaidLayout a = RaidLayoutGenerator.generate(WIDTH, DEPTH, floors, 8, 25, 256, seed);
                RaidLayout b = RaidLayoutGenerator.generate(WIDTH, DEPTH, floors, 8, 25, 256, seed);
                assertEquals(a, b, "floors=" + floors + " seed=" + seed);
                assertEquals(a.roomSizes(), b.roomSizes());
                assertEquals(a.elevatorCells(), b.elevatorCells());
                assertEquals(a.cellStride(), b.cellStride());
                for (int floor = 0; floor < floors; floor++) {
                    assertEquals(floor * 256, a.floorOriginX(floor));
                }
            }
        }
    }

    @Test
    void invalidGeneratorArgumentsAreRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidLayoutGenerator.generate(1, 4, 3, 8, 25, 256, 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidLayoutGenerator.generate(3, 1, 3, 8, 25, 256, 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidLayoutGenerator.generate(3, 4, 0, 8, 25, 256, 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidLayoutGenerator.generate(3, 4, 3, 7, 25, 256, 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidLayoutGenerator.generate(3, 4, 3, 8, 26, 256, 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidLayoutGenerator.generate(3, 4, 3, 20, 10, 256, 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidLayoutGenerator.generate(3, 4, 3, 8, 25, 3 * 25 - 1, 1L));
    }

    // ------------------------------------------------------------ P4 secondary extraction

    @Test
    void secondaryExitSitsOnTheFloorBelowTheTopAndAvoidsFixedAnchors() {
        for (int floors : FLOOR_COUNTS) {
            int expectedFloor = Math.max(0, floors - 2);
            for (long seed : SEEDS) {
                RaidLayout layout =
                        RaidLayoutGenerator.generate(WIDTH, DEPTH, floors, 8, 25, 256, seed);
                String label = "floors=" + floors + " seed=" + seed;
                List<RaidCell> secondary = layout.secondaryExits();
                assertEquals(1, secondary.size(), label + ": exactly one secondary exit");
                RaidCell cell = secondary.get(0);
                assertEquals(expectedFloor, cell.floor(), label);
                assertEquals(RaidModuleType.SECONDARY_EXIT, layout.type(cell), label);
                assertEquals(cell, layout.secondaryExit(), label);
                assertNotEquals(layout.entrance(), cell, label + ": must not reuse the entrance");
                assertNotEquals(layout.exit(), cell, label + ": must not reuse the primary exit");
                assertFalse(layout.elevatorCells().contains(cell), label + ": must not reuse an elevator");
                assertEquals(
                        new RaidCell(floors - 1, WIDTH - 1, DEPTH - 1),
                        layout.exit(),
                        label + ": primary exit must stay on the top floor");
                long loot = layout.types().values().stream()
                        .filter(type -> type == RaidModuleType.LOOT)
                        .count();
                assertTrue(loot >= 1, label + ": at least one LOOT room must remain");
            }
        }
    }

    @Test
    void secondaryExitSelectionIsDeterministic() {
        for (int floors : FLOOR_COUNTS) {
            for (long seed : SEEDS) {
                RaidLayout a =
                        RaidLayoutGenerator.generate(WIDTH, DEPTH, floors, 8, 25, 256, seed);
                RaidLayout b =
                        RaidLayoutGenerator.generate(WIDTH, DEPTH, floors, 8, 25, 256, seed);
                assertEquals(a.secondaryExit(), b.secondaryExit(), "floors=" + floors);
                assertEquals(a.types(), b.types(), "floors=" + floors);
            }
        }
    }

    @Test
    void disabledSecondaryExtractLeavesOnlyThePrimaryExit() {
        for (int floors : FLOOR_COUNTS) {
            for (long seed : SEEDS) {
                RaidLayout layout =
                        RaidLayoutGenerator.generate(
                                WIDTH, DEPTH, floors, 8, 25, 256, seed, false);
                String label = "floors=" + floors + " seed=" + seed;
                assertNull(layout.secondaryExit(), label);
                assertTrue(layout.secondaryExits().isEmpty(), label);
                assertFalse(
                        layout.types().containsValue(RaidModuleType.SECONDARY_EXIT), label);
            }
        }
    }

    @Test
    void singleFloorSecondaryExitUsesFloorZero() {
        RaidLayout layout = RaidLayoutGenerator.generate(WIDTH, DEPTH, 1, 8, 25, 256, 42L, true);
        RaidCell secondary = layout.secondaryExit();
        assertNotNull(secondary);
        assertEquals(0, secondary.floor());
        assertNotEquals(layout.exit(), secondary);
        assertNotEquals(layout.entrance(), secondary);
    }

    @Test
    void determineRoomSizeAlwaysHonoursTheConfiguredBounds() {
        int[][] ranges = {
            {8, 8}, {8, 10}, {12, 16}, {20, 25}, {25, 25},
        };
        for (int[] range : ranges) {
            int min = range[0];
            int max = range[1];
            int separation = Math.max(256, WIDTH * max + 32);
            for (int floors : FLOOR_COUNTS) {
                for (long seed : SEEDS) {
                    RaidLayout layout =
                            RaidLayoutGenerator.generate(
                                    WIDTH, DEPTH, floors, min, max, separation, seed);
                    String label = "min=" + min + " max=" + max + " floors=" + floors;
                    assertEquals(max, layout.cellStride(), label);
                    for (RaidCell cell : layout.cells()) {
                        RaidRoomSize size = layout.roomSize(cell);
                        assertTrue(
                                size.width() >= min && size.width() <= max,
                                label + " " + layout.type(cell) + " width=" + size.width());
                        assertTrue(
                                size.depth() >= min && size.depth() <= max,
                                label + " " + layout.type(cell) + " depth=" + size.depth());
                    }
                }
            }
        }
    }

    /**
     * The candidate-shortage branch is unreachable through the public generator for the minimum
     * 2x2 grid (the entrance and elevator always leave two candidate cells), so the private
     * selection helper is invoked directly with an impossible floor.
     */
    @Test
    void missingSecondaryCandidatesFailFast() throws Exception {
        Method placeSecondaryExit =
                RaidLayoutGenerator.class.getDeclaredMethod(
                        "placeSecondaryExit",
                        List.class,
                        Map.class,
                        int.class,
                        int.class,
                        long.class);
        placeSecondaryExit.setAccessible(true);

        List<RaidCell> cells =
                List.of(new RaidCell(0, 0, 0), new RaidCell(0, 1, 0), new RaidCell(1, 0, 0));
        Map<RaidCell, RaidModuleType> types = new LinkedHashMap<>();
        types.put(cells.get(0), RaidModuleType.ENTRANCE);
        types.put(cells.get(1), RaidModuleType.ELEVATOR);
        types.put(cells.get(2), RaidModuleType.EXIT);

        InvocationTargetException error =
                assertThrows(
                        InvocationTargetException.class,
                        () -> placeSecondaryExit.invoke(null, cells, types, 2, 1, 7L));
        assertTrue(error.getCause() instanceof IllegalStateException, error.toString());
        assertTrue(
                error.getCause().getMessage().contains("No candidate cell for SECONDARY_EXIT"),
                error.getCause().getMessage());
    }

    // ------------------------------------------------------------ helpers

    /** BFS that treats the elevator shaft as a vertical edge between adjacent floors. */
    private static Set<RaidCell> reachableThroughElevators(RaidLayout layout) {
        Set<RaidCell> elevators = new HashSet<>(layout.elevatorCells());
        Set<RaidCell> reached = new HashSet<>();
        Deque<RaidCell> queue = new ArrayDeque<>();
        RaidCell start = layout.entrance();
        queue.add(start);
        reached.add(start);
        while (!queue.isEmpty()) {
            RaidCell current = queue.poll();
            for (RaidDirection direction : layout.connections(current)) {
                RaidCell next = current.plus(direction);
                if (layout.cellAt(next.floor(), next.x(), next.z()) != null && reached.add(next)) {
                    queue.add(next);
                }
            }
            if (elevators.contains(current)) {
                for (int delta = -1; delta <= 1; delta += 2) {
                    int floor = current.floor() + delta;
                    if (floor < 0 || floor >= layout.floorCount()) {
                        continue;
                    }
                    RaidCell next = new RaidCell(floor, current.x(), current.z());
                    if (reached.add(next)) {
                        queue.add(next);
                    }
                }
            }
        }
        return reached;
    }

    private static Map<Integer, RaidCell> elevatorCellsByFloor(RaidLayout layout) {
        Map<Integer, RaidCell> byFloor = new java.util.HashMap<>();
        for (RaidCell cell : layout.elevatorCells()) {
            assertNull(byFloor.put(cell.floor(), cell), "duplicate elevator floor " + cell);
        }
        return byFloor;
    }

    private static int[] recommendedRange(RaidModuleType type) {
        return switch (type) {
            case CORRIDOR -> new int[] {8, 12};
            case ELEVATOR -> new int[] {10, 14};
            case LOOT -> new int[] {10, 15};
            case ENTRANCE, EXIT -> new int[] {14, 18};
            case SECONDARY_EXIT -> new int[] {12, 16};
            case JUNCTION -> new int[] {16, 25};
            case BOSS_ARENA -> new int[] {20, 25};
        };
    }

    @Test
    void entranceAndExitAreUniqueAndTyped() {
        for (int floors : FLOOR_COUNTS) {
            RaidLayout layout = RaidLayoutGenerator.generate(WIDTH, DEPTH, floors, 8, 25, 256, 42L);
            assertEquals(RaidModuleType.ENTRANCE, layout.type(layout.entrance()));
            assertEquals(RaidModuleType.EXIT, layout.type(layout.exit()));
            assertNotNull(layout.cellAt(0, 0, 0));
            assertNotNull(layout.cellAt(floors - 1, WIDTH - 1, DEPTH - 1));
            assertNull(layout.cellAt(floors, 0, 0), "no cell beyond the top floor");
            int exits = 0;
            for (RaidCell cell : layout.cells()) {
                if (layout.type(cell) == RaidModuleType.EXIT) {
                    exits++;
                }
            }
            assertEquals(1, exits, "exactly one exit per raid");
        }
    }
}
