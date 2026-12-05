package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for pure-Java, deterministic parallel module synthesis.
 *
 * <p>Covers the P2 single-floor contract as regression plus the P3 multi-floor contract: 2..4
 * floors, variable room sizes (8..25), the X+256 horizontal separation, dual-sided 3x3 corridor
 * boundaries, elevator sensors, loot chests, and the P1-01 retired-floor clear history.
 */
final class RaidModuleSynthesizerTest {
    // P1 default geometry: 3x4 modules, 16 blocks each, floor 63, interior 4.
    private static final int WIDTH = 3;
    private static final int DEPTH = 4;
    private static final int SIZE = 16;
    private static final int FLOOR_Y = 63;
    private static final int HEIGHT = 4;
    private static final long[] SEEDS = {12345L, 54321L, 7L, 99L};

    private record Pos(int x, int y, int z) {}

    private static RaidBuildBounds moduleBounds() {
        return RaidBuildBounds.forLayout(WIDTH, DEPTH, SIZE, FLOOR_Y, HEIGHT);
    }

    /** P1 clearArea() equivalent for the default 3x4x16 layout at floor 63 / height 4. */
    private static final RaidBuildBounds P1_CLEAR =
            new RaidBuildBounds(-4, 52, 59, 72, -4, 68);

    private static RaidBuildPlan synthesize(long seed, int workers, RaidBuildBounds previous) {
        return RaidModuleSynthesizer.synthesize(
                WIDTH, DEPTH, SIZE, FLOOR_Y, HEIGHT, seed, previous, workers);
    }

    private static RaidBuildPlan synthesize(long seed) {
        return synthesize(seed, 2, moduleBounds());
    }

    private static Map<Pos, Material> index(List<RaidBlockEdit> edits) {
        Map<Pos, Material> byPos = new HashMap<>(edits.size() * 2);
        for (RaidBlockEdit edit : edits) {
            byPos.put(new Pos(edit.x(), edit.y(), edit.z()), edit.material());
        }
        return byPos;
    }

    private static long volume(RaidBuildBounds bounds) {
        return (long) (bounds.maxX() - bounds.minX() + 1)
                * (bounds.maxY() - bounds.minY() + 1)
                * (bounds.maxZ() - bounds.minZ() + 1);
    }

    @Test
    void p1DefaultGeometryAcrossSeeds() {
        int lootCellsTotal = 0;
        for (long seed : SEEDS) {
            RaidBuildPlan plan = synthesize(seed);
            RaidLayout layout = plan.layout();
            assertEquals(seed, layout.seed());
            assertEquals(WIDTH * DEPTH, layout.cells().size());

            Map<Pos, Material> blocks = index(plan.edits());
            Map<Pos, RaidChestSpec> chestsByPos = new HashMap<>();
            for (RaidChestSpec chest : plan.chests()) {
                assertNull(
                        chestsByPos.put(new Pos(chest.x(), chest.y(), chest.z()), chest),
                        "seed " + seed + ": duplicate chest coordinate");
            }
            assertEquals(
                    plan.edits().size(),
                    blocks.size(),
                    "seed " + seed + ": edits contain duplicate coordinates");

            int lootCells = 0;
            int exitCells = 0;
            for (RaidCell cell : layout.cells()) {
                RaidModuleType type = layout.type(cell);
                int originX = cell.x() * SIZE;
                int originZ = cell.z() * SIZE;
                if (type == RaidModuleType.LOOT) {
                    lootCells++;
                } else if (type == RaidModuleType.EXIT) {
                    exitCells++;
                }

                Set<Pos> doorAir = doorAirPositions(layout, cell);
                assertEquals(layout.connections(cell).size() * 3 * 3, doorAir.size());

                for (int ly = 0; ly <= HEIGHT + 1; ly++) {
                    for (int lx = 0; lx < SIZE; lx++) {
                        for (int lz = 0; lz < SIZE; lz++) {
                            assertEquals(
                                    expectedMaterial(layout, cell, lx, ly, lz, doorAir),
                                    blocks.get(new Pos(originX + lx, FLOOR_Y + ly, originZ + lz)),
                                    "seed="
                                            + seed
                                            + " cell="
                                            + cell
                                            + " type="
                                            + type
                                            + " local=("
                                            + lx
                                            + ","
                                            + ly
                                            + ","
                                            + lz
                                            + ")");
                        }
                    }
                }

                if (type == RaidModuleType.EXIT) {
                    int mid = SIZE / 2;
                    assertEquals(
                            Material.LODESTONE,
                            blocks.get(new Pos(originX + mid, FLOOR_Y + 1, originZ + mid)));
                    assertEquals(
                            Material.SEA_LANTERN,
                            blocks.get(new Pos(originX + mid, FLOOR_Y + 2, originZ + mid)));
                }

                if (type == RaidModuleType.LOOT) {
                    int first = SIZE / 4;
                    int second = SIZE * 3 / 4;
                    assertLootChest(
                            plan, cell, blocks, chestsByPos, originX, originZ, first, first, 0);
                    assertLootChest(
                            plan, cell, blocks, chestsByPos, originX, originZ, second, second, 1);
                }
            }

            assertEquals(1, exitCells, "seed " + seed + ": exactly one EXIT module");
            assertEquals(lootCells * 2, plan.chests().size(), "seed " + seed);
            lootCellsTotal += lootCells;
        }
        assertTrue(lootCellsTotal > 0, "expected at least one LOOT module across the seeds");
    }

    @Test
    void parallelSynthesisIsDeterministicAcrossSeeds() {
        for (long seed : SEEDS) {
            RaidBuildPlan single = synthesize(seed, 1, moduleBounds());
            RaidBuildPlan quad = synthesize(seed, 4, moduleBounds());
            assertEquals(single.edits(), quad.edits(), "seed " + seed + ": edits must match");
            assertEquals(single.chests(), quad.chests(), "seed " + seed + ": chests must match");
            assertEquals(single.moduleBounds(), quad.moduleBounds());
            assertEquals(single.clearBounds(), quad.clearBounds());
            assertEquals(1, single.workerThreads());
            assertEquals(4, quad.workerThreads());
            assertTrue(single.layoutNanos() >= 0L);
            assertTrue(single.synthNanos() >= 0L);
        }
    }

    @Test
    void singleThreadPoolAsyncDoesNotDeadlock() {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            CompletableFuture<RaidBuildPlan> future =
                    RaidModuleSynthesizer.synthesizeAsync(
                            WIDTH,
                            DEPTH,
                            SIZE,
                            FLOOR_Y,
                            HEIGHT,
                            SEEDS[0],
                            moduleBounds(),
                            executor,
                            1);
            RaidBuildPlan plan = future.get(15, TimeUnit.SECONDS);
            assertNotNull(plan);
            assertEquals(
                    58_254L,
                    (long) plan.edits().size(),
                    "module fill plus P1 margin AIR for a 3x4x16 layout");
        } catch (Exception ex) {
            fail("single-thread synthesis failed: " + ex, ex);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void initialSynthesisClearsP1Margins() {
        RaidBuildPlan plan = synthesize(SEEDS[0], 2, null);

        assertEquals(moduleBounds(), plan.moduleBounds());
        assertClearPlan(plan, P1_CLEAR);
        assertEquals(58_254L, volume(plan.clearBounds()), "P1 clearArea() applied 58,254 AIR edits");

        Map<Pos, Material> blocks = index(plan.edits());
        int midX = WIDTH * SIZE / 2;
        int midZ = DEPTH * SIZE / 2;
        Pos[] marginSamples = {
            new Pos(-4, 59, -4), // corner min
            new Pos(52, 72, 68), // corner max
            new Pos(-4, FLOOR_Y + 1, midZ), // west margin
            new Pos(52, FLOOR_Y + 1, midZ), // east margin
            new Pos(midX, FLOOR_Y + 1, -4), // north margin
            new Pos(midX, FLOOR_Y + 1, 68), // south margin
            new Pos(midX, 59, midZ), // below floor
            new Pos(midX, 72, midZ) // above ceiling
        };
        assertAirOutsideModule(plan, blocks, marginSamples);
    }

    @Test
    void subsequentRebuildWithModulePreviousBoundsStillClearsP1Margins() {
        // Successful builds store dirtyBounds = moduleBounds, so the second rebuild passes it in.
        RaidBuildPlan plan = synthesize(SEEDS[1], 2, moduleBounds());

        assertEquals(moduleBounds(), plan.moduleBounds());
        assertClearPlan(plan, P1_CLEAR);
        assertEquals(
                58_254L,
                volume(plan.clearBounds()),
                "subsequent rebuilds must keep clearing the P1 area, not just moduleBounds");

        Map<Pos, Material> blocks = index(plan.edits());
        Pos[] marginSamples = {
            new Pos(-4, 63, 8), new Pos(52, 63, 8), new Pos(8, 59, 8), new Pos(8, 72, 8)
        };
        assertAirOutsideModule(plan, blocks, marginSamples);
    }

    @Test
    void expandedPreviousBoundsCleanupIsOrdered() {
        RaidBuildBounds previous = new RaidBuildBounds(-10, 60, 63, 68, 10, 20);
        RaidBuildPlan plan = synthesize(SEEDS[2], 2, previous);

        // moduleBounds | initialClearBounds | previousBounds
        RaidBuildBounds expectedClear = new RaidBuildBounds(-10, 60, 59, 72, -4, 68);
        assertClearPlan(plan, expectedClear);

        Map<Pos, Material> blocks = index(plan.edits());
        Pos[] outsideSamples = {
            new Pos(-10, 63, 30), // beyond initialClearBounds on -X
            new Pos(60, 63, 30), // beyond initialClearBounds on +X
            new Pos(50, 63, 15), // previousBounds only, east of moduleBounds
            new Pos(-6, 59, 30) // previous X band plus below-floor margin
        };
        assertAirOutsideModule(plan, blocks, outsideSamples);
    }

    @Test
    void shrunkenPreviousBoundsInsideModuleStillClearsP1Margins() {
        RaidBuildPlan plan = synthesize(SEEDS[3], 2, new RaidBuildBounds(8, 16, 64, 66, 8, 16));

        assertEquals(P1_CLEAR, plan.clearBounds());
        assertClearPlan(plan, P1_CLEAR);
    }

    @Test
    void partiallyOverlappingPreviousBoundsStillClearsP1Margins() {
        RaidBuildPlan plan = synthesize(SEEDS[0], 2, new RaidBuildBounds(-8, 4, 63, 65, 10, 20));
        RaidBuildBounds expectedClear = new RaidBuildBounds(-8, 52, 59, 72, -4, 68);

        assertClearPlan(plan, expectedClear);

        Map<Pos, Material> blocks = index(plan.edits());
        Pos[] marginSamples = {
            new Pos(-8, 63, 30), // previous extends past initialClearBounds
            new Pos(-5, 63, 30), // margin between previous and initialClearBounds
            new Pos(52, 63, 8), // east P1 margin
            new Pos(8, 72, 8) // above-ceiling P1 margin
        };
        assertAirOutsideModule(plan, blocks, marginSamples);
    }

    /** Asserts clear bounds, one edit per clear coordinate, AIR surplus and chunk order. */
    private static List<RaidBlockEdit> assertClearPlan(
            RaidBuildPlan plan, RaidBuildBounds expectedClear) {
        RaidBuildBounds module = plan.moduleBounds();
        assertEquals(expectedClear, plan.clearBounds());
        assertEquals(
                volume(expectedClear),
                (long) plan.edits().size(),
                "module fill plus surplus AIR, one edit per clear coordinate");

        Set<Pos> seen = new HashSet<>();
        List<RaidBlockEdit> extras = new ArrayList<>();
        int firstExtra = -1;
        for (int i = 0; i < plan.edits().size(); i++) {
            RaidBlockEdit edit = plan.edits().get(i);
            assertTrue(
                    seen.add(new Pos(edit.x(), edit.y(), edit.z())),
                    "duplicate edit coordinate " + edit);
            if (!module.contains(edit.x(), edit.y(), edit.z())) {
                if (firstExtra < 0) {
                    firstExtra = i;
                }
                extras.add(edit);
                assertEquals(Material.AIR, edit.material(), "surplus clear edit must be AIR");
                assertTrue(
                        expectedClear.contains(edit.x(), edit.y(), edit.z()),
                        "surplus edit outside clearBounds: " + edit);
            }
        }
        assertEquals(
                plan.edits().size() - extras.size(),
                firstExtra,
                "extras must be appended after the module edits");
        assertEquals(volume(expectedClear) - volume(module), extras.size());
        assertChunkOrder(extras);
        return extras;
    }

    private static void assertAirOutsideModule(
            RaidBuildPlan plan, Map<Pos, Material> blocks, Pos[] samples) {
        RaidBuildBounds module = plan.moduleBounds();
        for (Pos sample : samples) {
            assertFalse(
                    module.contains(sample.x(), sample.y(), sample.z()),
                    "margin sample must be outside moduleBounds: " + sample);
            assertTrue(
                    plan.clearBounds().contains(sample.x(), sample.y(), sample.z()),
                    "margin sample must be inside clearBounds: " + sample);
            assertEquals(
                    Material.AIR,
                    blocks.get(sample),
                    "missing AIR clear edit at margin " + sample);
        }
    }

    @Test
    void cancelledSupplierAbortsSynthesis() {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            AtomicBoolean cancelled = new AtomicBoolean(true);
            RaidSynthesisTask task =
                    RaidModuleSynthesizer.startAsync(
                            WIDTH,
                            DEPTH,
                            SIZE,
                            FLOOR_Y,
                            HEIGHT,
                            SEEDS[0],
                            null,
                            executor,
                            2,
                            cancelled::get);
            assertCancelledOrAborted(task.planFuture());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void taskCancelStopsQueuedSynthesis() {
        ExecutorService single = Executors.newSingleThreadExecutor();
        CountDownLatch gate = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        try {
            single.submit(
                    () -> {
                        started.countDown();
                        try {
                            gate.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                        return null;
                    });
            assertTrue(started.await(5, TimeUnit.SECONDS), "executor did not start");

            RaidSynthesisTask task =
                    RaidModuleSynthesizer.startAsync(
                            WIDTH,
                            DEPTH,
                            SIZE,
                            FLOOR_Y,
                            HEIGHT,
                            SEEDS[1],
                            null,
                            single,
                            1,
                            () -> false);
            task.cancel();
            gate.countDown();

            assertCancelledOrAborted(task.planFuture());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            fail("interrupted while preparing cancel test", ex);
        } finally {
            gate.countDown();
            single.shutdownNow();
        }
    }

    @Test
    void invalidDimensionsAndWorldRangeAreRejected() {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            RaidModuleSynthesizer.startAsync(
                                    1, DEPTH, SIZE, FLOOR_Y, HEIGHT, 1L, null, executor, 1, () -> false));
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            RaidModuleSynthesizer.startAsync(
                                    WIDTH,
                                    DEPTH,
                                    4,
                                    FLOOR_Y,
                                    HEIGHT,
                                    1L,
                                    null,
                                    executor,
                                    1,
                                    () -> false));
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            RaidModuleSynthesizer.startAsync(
                                    WIDTH,
                                    DEPTH,
                                    SIZE,
                                    FLOOR_Y,
                                    HEIGHT,
                                    1L,
                                    null,
                                    100,
                                    50,
                                    executor,
                                    1,
                                    () -> false));
        } finally {
            executor.shutdownNow();
        }
    }

    private static void assertCancelledOrAborted(CompletableFuture<RaidBuildPlan> future) {
        try {
            RaidBuildPlan plan = future.get(15, TimeUnit.SECONDS);
            fail("expected cancellation but synthesis completed with " + plan);
        } catch (CancellationException expected) {
            // Direct CompletableFuture#cancel path.
        } catch (ExecutionException ex) {
            Throwable cause = ex;
            boolean found = false;
            while (cause != null) {
                if (cause instanceof CancellationException) {
                    found = true;
                    break;
                }
                cause = cause.getCause();
            }
            assertTrue(found, "expected CancellationException in cause chain: " + ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            fail("interrupted while awaiting cancellation", ex);
        } catch (TimeoutException ex) {
            fail("synthesis did not finish after cancellation", ex);
        }
    }

    private static void assertChunkOrder(List<RaidBlockEdit> extras) {
        int[] previousKey = null;
        for (RaidBlockEdit extra : extras) {
            int[] key = {
                Math.floorDiv(extra.x(), 16),
                Math.floorDiv(extra.z(), 16),
                extra.y(),
                extra.x(),
                extra.z()
            };
            if (previousKey != null) {
                assertTrue(
                        compareKeys(previousKey, key) <= 0,
                        "extra clear edits must follow chunk order (chunkX, chunkZ, y, x, z)");
            }
            previousKey = key;
        }
    }

    private static int compareKeys(int[] left, int[] right) {
        for (int i = 0; i < left.length; i++) {
            int cmp = Integer.compare(left[i], right[i]);
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    private static Set<Pos> doorAirPositions(RaidLayout layout, RaidCell cell) {
        Set<Pos> doors = new HashSet<>();
        int doorTop = Math.min(3, HEIGHT);
        for (RaidDirection direction : layout.connections(cell)) {
            for (int offset = -1; offset <= 1; offset++) {
                for (int ly = 1; ly <= doorTop; ly++) {
                    int lx = SIZE / 2 + offset;
                    int lz = SIZE / 2 + offset;
                    switch (direction) {
                        case NORTH -> doors.add(new Pos(lx, ly, 0));
                        case SOUTH -> doors.add(new Pos(lx, ly, SIZE - 1));
                        case WEST -> doors.add(new Pos(0, ly, lz));
                        case EAST -> doors.add(new Pos(SIZE - 1, ly, lz));
                    }
                }
            }
        }
        return doors;
    }

    private static Material expectedMaterial(
            RaidLayout layout,
            RaidCell cell,
            int lx,
            int ly,
            int lz,
            Set<Pos> doorAir) {
        Pos local = new Pos(lx, ly, lz);
        if (ly == 0) {
            return Material.DEEPSLATE_TILES;
        }
        if (ly == HEIGHT + 1) {
            return Material.POLISHED_DEEPSLATE;
        }
        boolean border = lx == 0 || lx == SIZE - 1 || lz == 0 || lz == SIZE - 1;
        if (border) {
            return doorAir.contains(local) ? Material.AIR : Material.STONE_BRICKS;
        }
        if (ly == HEIGHT && (lx == 2 || lx == SIZE - 3) && (lz == 2 || lz == SIZE - 3)) {
            return Material.SEA_LANTERN;
        }
        int mid = SIZE / 2;
        if (layout.type(cell) == RaidModuleType.EXIT && lx == mid && lz == mid) {
            if (ly == 1) {
                return Material.LODESTONE;
            }
            if (ly == 2) {
                return Material.SEA_LANTERN;
            }
        }
        if (layout.type(cell) == RaidModuleType.LOOT && ly == 1) {
            int first = SIZE / 4;
            int second = SIZE * 3 / 4;
            if ((lx == first && lz == first) || (lx == second && lz == second)) {
                return Material.AIR;
            }
        }
        return Material.AIR;
    }

    private static void assertLootChest(
            RaidBuildPlan plan,
            RaidCell cell,
            Map<Pos, Material> blocks,
            Map<Pos, RaidChestSpec> chestsByPos,
            int originX,
            int originZ,
            int localX,
            int localZ,
            int index) {
        Pos pos = new Pos(originX + localX, FLOOR_Y + 1, originZ + localZ);
        assertEquals(Material.AIR, blocks.get(pos), "LOOT chest coordinate must be AIR in edits");
        RaidChestSpec chest = chestsByPos.get(pos);
        assertNotNull(chest, "missing chest spec at " + pos);
        assertEquals(cell, chest.cell());
        assertEquals(index, chest.index());
        assertEquals(FLOOR_Y + 1, chest.y());
        long expectedSeed =
                plan.layout().seed()
                        ^ (cell.x() * 341_873_128_712L)
                        ^ (cell.z() * 132_897_987_541L)
                        ^ (index * 2_654_435_761L);
        assertEquals(expectedSeed, chest.lootSeed());
    }

    // ============================================================ P3 multi-floor

    private static RaidBuildPlan multiFloor(
            int width,
            int depth,
            int floors,
            int minRoomSize,
            int maxRoomSize,
            int separationX,
            long seed,
            List<RaidBuildBounds> previous,
            int workers) {
        return RaidModuleSynthesizer.synthesize(
                width,
                depth,
                floors,
                minRoomSize,
                maxRoomSize,
                separationX,
                FLOOR_Y,
                HEIGHT,
                seed,
                previous,
                workers);
    }

    @Test
    void multiFloorParallelSynthesisIsDeterministic() {
        for (int floors = 2; floors <= 4; floors++) {
            for (long seed : new long[] {1L, 7L, 12345L}) {
                RaidBuildPlan single = multiFloor(2, 2, floors, 8, 8, 256, seed, null, 1);
                RaidBuildPlan quad = multiFloor(2, 2, floors, 8, 8, 256, seed, null, 4);
                String label = "floors=" + floors + " seed=" + seed;
                assertEquals(single.edits(), quad.edits(), label + ": edits");
                assertEquals(single.chests(), quad.chests(), label + ": chests");
                assertEquals(single.elevatorLinks(), quad.elevatorLinks(), label + ": links");
                assertEquals(single.moduleRegions(), quad.moduleRegions(), label + ": modules");
                assertEquals(
                        single.floorClearRegions(), quad.floorClearRegions(), label + ": floor clear");
                assertEquals(single.clearRegions(), quad.clearRegions(), label + ": clear");
                assertEquals(single.extractPoints(), quad.extractPoints(), label + ": extracts");
                assertEquals(1, single.workerThreads());
                assertEquals(4, quad.workerThreads());
                assertEquals(floors, single.layout().floorCount(), label);
                assertEquals(floors * 4, single.layout().cells().size(), label);
                assertEquals(floors, single.moduleRegions().size(), label);
                assertEquals(floors, single.floorClearRegions().size(), label);
            }
        }
    }

    @Test
    void multiFloorEditsHaveUniqueWorldCoordinates() {
        record Case(
                int width,
                int depth,
                int floors,
                int min,
                int max,
                long seed,
                List<RaidBuildBounds> previous) {}
        List<Case> cases =
                List.of(
                        new Case(
                                2,
                                2,
                                4,
                                8,
                                8,
                                4242L,
                                List.of(new RaidBuildBounds(-10, 40, 59, 72, 30, 42))),
                        new Case(3, 3, 3, 16, 16, 7L, null),
                        new Case(3, 4, 2, 8, 25, 12345L, null));
        for (Case testCase : cases) {
            RaidBuildPlan plan =
                    multiFloor(
                            testCase.width(),
                            testCase.depth(),
                            testCase.floors(),
                            testCase.min(),
                            testCase.max(),
                            256,
                            testCase.seed(),
                            testCase.previous(),
                            2);
            String label = testCase.toString();
            Set<Pos> seen = new HashSet<>(plan.edits().size() * 2);
            Map<Pos, Material> blocks = index(plan.edits());
            int moduleEdits = 0;
            int extras = 0;
            int stride = plan.layout().cellStride();
            List<RaidBuildBounds> cellBounds = new ArrayList<>(plan.layout().cells().size());
            int expectedCellEdits = 0;
            for (RaidCell cell : plan.layout().cells()) {
                int ch = RaidRoomHeight.interiorHeight(plan.layout().type(cell));
                int ox =
                        RaidCoordinates.slotOriginX(
                                cell.floor(),
                                cell.x(),
                                stride,
                                plan.layout().floorSeparationX());
                int oz = RaidCoordinates.slotOriginZ(cell.z(), stride);
                cellBounds.add(
                        new RaidBuildBounds(
                                ox, ox + stride - 1, FLOOR_Y, FLOOR_Y + ch + 1, oz, oz + stride - 1));
                expectedCellEdits += stride * stride * (ch + 2);
            }
            for (RaidBlockEdit edit : plan.edits()) {
                assertTrue(
                        seen.add(new Pos(edit.x(), edit.y(), edit.z())),
                        label + ": duplicate world coordinate " + edit);
                assertTrue(
                        plan.clearBounds().contains(edit.x(), edit.y(), edit.z()),
                        label + ": edit outside clearBounds " + edit);
                if (containsAny(cellBounds, edit.x(), edit.y(), edit.z())) {
                    moduleEdits++;
                } else {
                    extras++;
                    assertEquals(
                            Material.AIR, edit.material(), label + ": surplus edit must be AIR");
                    assertTrue(
                            containsAny(plan.clearRegions(), edit.x(), edit.y(), edit.z()),
                            label + ": surplus edit outside clearRegions " + edit);
                }
            }
            assertEquals(plan.edits().size(), seen.size(), label + ": coordinate collisions");
            assertEquals(
                    expectedCellEdits,
                    moduleEdits,
                    label + ": every module voxel must be emitted exactly once");
            assertTrue(extras > 0, label + ": expected margin clear edits");
            for (RaidChestSpec chest : plan.chests()) {
                assertEquals(
                        Material.AIR,
                        blocks.get(new Pos(chest.x(), chest.y(), chest.z())),
                        label + ": chest coordinate must be an AIR placeholder");
            }
        }
    }

    @Test
    void corridorBoundariesMatchOnBothSides() {
        record Config(int width, int depth, int floors, int min, int max, long seed) {}
        List<Config> configs =
                List.of(
                        new Config(2, 2, 3, 8, 8, 1L),
                        new Config(2, 2, 3, 8, 8, 7L),
                        new Config(2, 2, 3, 8, 8, 12345L),
                        new Config(3, 3, 3, 16, 16, 1L),
                        new Config(3, 3, 3, 16, 16, 7L),
                        new Config(3, 4, 3, 8, 25, 1L),
                        new Config(3, 4, 3, 8, 25, 12345L));
        for (Config config : configs) {
            RaidBuildPlan plan =
                    multiFloor(
                            config.width(),
                            config.depth(),
                            config.floors(),
                            config.min(),
                            config.max(),
                            256,
                            config.seed(),
                            null,
                            2);
            assertCorridorBoundaries(plan, config.toString());
        }
    }

    /** Verifies both slots of every connection share the same 3x3 AIR doorway cross-section. */
    private static void assertCorridorBoundaries(RaidBuildPlan plan, String label) {
        RaidLayout layout = plan.layout();
        Map<Pos, Material> blocks = index(plan.edits());
        int stride = layout.cellStride();
        int mid = stride / 2;
        int sepX = layout.floorSeparationX();
        int checkedPairs = 0;
        int checkedVoxels = 0;
        for (RaidCell cell : layout.cells()) {
            for (RaidDirection direction : layout.connections(cell)) {
                RaidCell other = cell.plus(direction);
                RaidCell partner = layout.cellAt(other.floor(), other.x(), other.z());
                assertNotNull(
                        partner, label + ": connection leaves the grid " + cell + " " + direction);
                assertTrue(
                        layout.connected(partner, direction.opposite()),
                        label + ": asymmetric connection " + cell + " " + direction);
                int originAx =
                        RaidCoordinates.slotOriginX(
                                cell.floor(), cell.x(), stride, sepX);
                int originAz = RaidCoordinates.slotOriginZ(cell.z(), stride);
                int originBx =
                        RaidCoordinates.slotOriginX(
                                partner.floor(), partner.x(), stride, sepX);
                int originBz = RaidCoordinates.slotOriginZ(partner.z(), stride);
                for (int offset = -2; offset <= 2; offset++) {
                    int ax;
                    int az;
                    int bx;
                    int bz;
                    switch (direction) {
                        case EAST -> {
                            ax = originAx + stride - 1;
                            az = originAz + mid + offset;
                            bx = originBx;
                            bz = originBz + mid + offset;
                        }
                        case WEST -> {
                            ax = originAx;
                            az = originAz + mid + offset;
                            bx = originBx + stride - 1;
                            bz = originBz + mid + offset;
                        }
                        case SOUTH -> {
                            ax = originAx + mid + offset;
                            az = originAz + stride - 1;
                            bx = originBx + mid + offset;
                            bz = originBz;
                        }
                        default -> {
                            ax = originAx + mid + offset;
                            az = originAz;
                            bx = originBx + mid + offset;
                            bz = originBz + stride - 1;
                        }
                    }
                    int hA = RaidRoomHeight.interiorHeight(layout.type(cell));
                    int hB = RaidRoomHeight.interiorHeight(layout.type(partner));
                    boolean wallAtBoundaryA = isBoundaryRoomWall(layout, cell, direction);
                    boolean wallAtBoundaryB =
                            isBoundaryRoomWall(layout, partner, direction.opposite());
                    for (int ly = 0; ly <= RaidRoomHeight.STUB_CEILING_LY; ly++) {
                        Material expectedA =
                                expectedCorridorMaterial(cell, hA, wallAtBoundaryA, offset, ly);
                        Material expectedB =
                                expectedCorridorMaterial(partner, hB, wallAtBoundaryB, offset, ly);
                        Material a = blocks.get(new Pos(ax, FLOOR_Y + ly, az));
                        Material b = blocks.get(new Pos(bx, FLOOR_Y + ly, bz));
                        String where =
                                label
                                        + ": "
                                        + cell
                                        + " "
                                        + direction
                                        + " offset="
                                        + offset
                                        + " ly="
                                        + ly
                                        + " a="
                                        + a
                                        + " b="
                                        + b;
                        assertEquals(expectedA, a, where);
                        assertEquals(expectedB, b, where);
                        if (Math.abs(offset) <= 1 && ly >= 1 && ly <= 3) {
                            assertEquals(Material.AIR, a, where + " (3x3 doorway must be AIR)");
                            assertEquals(a, b, where + " (both sides must share AIR doorway)");
                        }
                        checkedVoxels++;
                    }
                }
                checkedPairs++;
            }
        }
        assertTrue(checkedPairs > 0, label + ": no connections were verified");
        assertEquals(
                layout.cells().stream().mapToInt(cell -> layout.connections(cell).size()).sum(),
                checkedPairs,
                label + ": every directed connection must be verified");
        assertTrue(checkedVoxels > 0, label);
    }

    private static boolean isBoundaryRoomWall(
            RaidLayout layout, RaidCell cell, RaidDirection direction) {
        int stride = layout.cellStride();
        RaidRoomSize size = layout.roomSize(cell);
        int rx0 = (stride - size.width()) / 2;
        int rx1 = rx0 + size.width() - 1;
        int rz0 = (stride - size.depth()) / 2;
        int rz1 = rz0 + size.depth() - 1;
        return switch (direction) {
            case NORTH -> rz0 == 0;
            case SOUTH -> rz1 == stride - 1;
            case WEST -> rx0 == 0;
            case EAST -> rx1 == stride - 1;
        };
    }

    private static Material expectedCorridorMaterial(
            RaidCell cell, int cellHeight, boolean wallAtBoundary, int offset, int ly) {
        boolean sideWall = Math.abs(offset) == 2;
        if (cell.templateId() == null) {
            if (ly == 0) {
                return Material.DEEPSLATE_TILES;
            }
            if (ly == HEIGHT + 1) {
                return Material.POLISHED_DEEPSLATE;
            }
            return (sideWall || ly > 3) ? Material.STONE_BRICKS : Material.AIR;
        }
        RaidRoomTemplate.RoomStyle style = RaidRoomCatalog.requireById(cell.templateId()).style();
        if (ly == 0) {
            return sideWall ? style.floorBase() : style.floorPath();
        }
        if (ly == RaidRoomHeight.STUB_CEILING_LY) {
            return wallAtBoundary ? style.wall() : style.ceiling();
        }
        return (sideWall || ly > 3) ? style.wall() : Material.AIR;
    }

    @Test
    void shrinkingFromFourFloorsClearsEveryRetiredRegion() {
        RaidBuildPlan plan4 = multiFloor(2, 2, 4, 8, 8, 256, 4242L, null, 2);
        assertEquals(4, plan4.floorClearRegions().size());

        RaidBuildPlan plan2 =
                multiFloor(2, 2, 2, 8, 8, 256, 4242L, plan4.floorClearRegions(), 2);

        // 1st shrink: the new plan must scan all four old floor clear regions.
        assertEquals(4, plan2.clearRegions().size(), "old 3F/4F clear regions must be retained");
        for (RaidBuildBounds retired : plan4.floorClearRegions()) {
            assertTrue(
                    plan2.clearRegions().contains(retired),
                    "missing retired clear region " + retired);
        }
        assertEquals(
                RaidBuildBounds.unionAll(plan4.floorClearRegions()),
                plan2.clearBounds(),
                "clearBounds must span every retired region");

        Map<Pos, Material> blocks = index(plan2.edits());
        Set<Pos> seen = new HashSet<>(plan2.edits().size() * 2);
        for (RaidBlockEdit edit : plan2.edits()) {
            assertTrue(seen.add(new Pos(edit.x(), edit.y(), edit.z())), "duplicate " + edit);
        }
        assertEquals(plan2.edits().size(), seen.size());

        for (int floor = 2; floor <= 3; floor++) {
            RaidBuildBounds retired = plan4.floorClearRegions().get(floor);
            RaidBuildBounds module = plan4.moduleRegions().get(floor);
            assertTrue(retired.contains(module.minX(), module.minY(), module.minZ()));
            for (int x = retired.minX(); x <= retired.maxX(); x++) {
                for (int z = retired.minZ(); z <= retired.maxZ(); z++) {
                    for (int y = retired.minY(); y <= retired.maxY(); y++) {
                        assertEquals(
                                Material.AIR,
                                blocks.get(new Pos(x, y, z)),
                                "retired floor " + floor + " must be AIR at " + x + "," + y + "," + z);
                    }
                }
            }
            // Spot check the explicit margins and vertical band covering max interior height 9.
            assertEquals(retired.minY(), FLOOR_Y - 4, "floor below margin");
            assertEquals(
                    retired.maxY(),
                    FLOOR_Y + RaidRoomHeight.MAX_INTERIOR_HEIGHT + 5,
                    "ceiling above margin");
            assertEquals(retired.minX(), module.minX() - 4, "west margin");
            // The +4 clear margin is applied to the exclusive end, so it reaches max+5.
            assertEquals(retired.maxX(), module.maxX() + 5, "east margin");
            assertEquals(retired.minZ(), -4, "north margin");
            assertEquals(retired.maxZ(), 2 * 8 + 4, "south margin");
            Pos[] samples = {
                new Pos(module.minX() - 4, FLOOR_Y, 8),
                new Pos(module.maxX() + 4, FLOOR_Y, 8),
                new Pos(module.minX() + 1, FLOOR_Y - 4, 8),
                new Pos(module.minX() + 1, FLOOR_Y + RaidRoomHeight.MAX_INTERIOR_HEIGHT + 5, 8),
                new Pos(module.minX() + 1, FLOOR_Y + 1, -4),
                new Pos(module.minX() + 1, FLOOR_Y + 1, 2 * 8 + 4)
            };
            for (Pos sample : samples) {
                assertEquals(
                        Material.AIR,
                        blocks.get(sample),
                        "retired floor " + floor + " margin must be AIR at " + sample);
            }
        }

        // 2nd shrink: converging on the two active floor clear regions only.
        RaidBuildPlan plan2b =
                multiFloor(2, 2, 2, 8, 8, 256, 4242L, plan2.floorClearRegions(), 2);
        assertEquals(
                plan2.floorClearRegions(),
                plan2b.floorClearRegions(),
                "active floor clear regions must be stable");
        assertEquals(
                plan2.floorClearRegions(),
                plan2b.clearRegions(),
                "2nd shrink must converge to the two active floor clear regions");
        assertEquals(
                RaidBuildBounds.unionAll(plan2.floorClearRegions()), plan2b.clearBounds());
        assertTrue(
                plan2b.clearBounds().maxX() < 508,
                "the retired 3F/4F X band must no longer be scanned: " + plan2b.clearBounds());
        RaidLayout layout2b = plan2b.layout();
        int stride = layout2b.cellStride();
        int sepX = layout2b.floorSeparationX();
        for (RaidCell cell : layout2b.cells()) {
            int detectorX = RaidCoordinates.detectorX(cell, stride, sepX);
            assertTrue(
                    plan2b.clearBounds().contains(
                            detectorX, FLOOR_Y + 1, RaidCoordinates.detectorZ(cell, stride)),
                    "active elevation sensor must stay inside the border: " + cell);
        }
        for (RaidBlockEdit edit : plan2b.edits()) {
            assertTrue(
                    edit.x() >= plan2b.clearBounds().minX()
                            && edit.x() <= plan2b.clearBounds().maxX(),
                    "2nd shrink must not emit edits in the retired X band: " + edit);
        }
    }

    @Test
    void elevatorRoomsPlaceDetectorLanternsAndDirectedLinks() {
        RaidBuildPlan plan = multiFloor(2, 2, 3, 8, 8, 256, 12345L, null, 2);
        RaidLayout layout = plan.layout();
        Map<Pos, Material> blocks = index(plan.edits());
        int stride = layout.cellStride();
        int mid = stride / 2;
        List<RaidCell> elevators = layout.elevatorCells();
        assertEquals(3, elevators.size());

        for (RaidCell cell : elevators) {
            int originX =
                    RaidCoordinates.slotOriginX(
                            cell.floor(), cell.x(), stride, layout.floorSeparationX());
            int originZ = RaidCoordinates.slotOriginZ(cell.z(), stride);
            assertEquals(
                    Material.COPPER_BLOCK,
                    blocks.get(new Pos(originX + mid, FLOOR_Y, originZ + mid)),
                    "elevator copper base " + cell);
            assertEquals(
                    Material.POLISHED_BLACKSTONE_BUTTON,
                    blocks.get(new Pos(originX + mid, FLOOR_Y + 1, originZ + mid)),
                    "elevator button " + cell);
            Pos[] lanterns = {
                new Pos(originX + mid - 1, FLOOR_Y, originZ + mid),
                new Pos(originX + mid + 1, FLOOR_Y, originZ + mid),
                new Pos(originX + mid, FLOOR_Y, originZ + mid - 1),
                new Pos(originX + mid, FLOOR_Y, originZ + mid + 1)
            };
            for (Pos lantern : lanterns) {
                assertEquals(Material.SEA_LANTERN, blocks.get(lantern), "elevator lantern " + lantern);
            }
        }

        List<RaidElevatorLinkSpec> links = plan.elevatorLinks();
        assertEquals(2, links.size(), "3 floors require 2 links");
        for (int i = 0; i < links.size(); i++) {
            RaidElevatorLinkSpec link = links.get(i);
            assertEquals(i, link.lowerFloor());
            assertEquals(i + 1, link.upperFloor());
            RaidCell lower = elevators.get(i);
            RaidCell upper = elevators.get(i + 1);
            assertEquals(
                    RaidCoordinates.detectorX(lower, stride, layout.floorSeparationX()),
                    link.lowerX());
            assertEquals(RaidCoordinates.detectorY(FLOOR_Y), link.lowerY());
            assertEquals(RaidCoordinates.detectorZ(lower, stride), link.lowerZ());
            assertEquals(
                    RaidCoordinates.detectorX(upper, stride, layout.floorSeparationX()),
                    link.upperX());
            assertEquals(RaidCoordinates.detectorY(FLOOR_Y), link.upperY());
            assertEquals(RaidCoordinates.detectorZ(upper, stride), link.upperZ());
            // Feet conversion happens at exactly one place: detector + 1.0.
            assertEquals(FLOOR_Y + 2.0, RaidCoordinates.feetYFromDetectorY(link.lowerY()));
        }

        RaidElevatorGraph graph = new RaidElevatorGraph();
        for (RaidElevatorLinkSpec link : links) {
            graph.link(link);
        }
        assertEquals(3, graph.sensorCount());
        assertEquals(2, graph.linkCount());
        for (int floor = 0; floor < 3; floor++) {
            RaidCell cell = elevators.get(floor);
            RaidElevatorGraph.BlockKey key =
                    new RaidElevatorGraph.BlockKey(
                            RaidCoordinates.detectorX(cell, stride, layout.floorSeparationX()),
                            RaidCoordinates.detectorY(FLOOR_Y),
                            RaidCoordinates.detectorZ(cell, stride));
            RaidElevatorGraph.FloorTarget up = graph.resolve(key, true);
            RaidElevatorGraph.FloorTarget down = graph.resolve(key, false);
            if (floor == 2) {
                assertNull(up, "top floor must not go further up");
            } else {
                assertNotNull(up, "floor " + floor + " must go up");
                assertEquals(floor + 1, up.targetFloor());
            }
            if (floor == 0) {
                assertNull(down, "bottom floor must not go further down");
            } else {
                assertNotNull(down, "floor " + floor + " must go down");
                assertEquals(floor - 1, down.targetFloor());
            }
            assertEquals(floor > 0, graph.hasDown(key));
            assertEquals(floor < 2, graph.hasUp(key));
        }
    }

    @Test
    void lootRoomsPlaceTwoChestsInsideTheRoom() {
        RaidBuildPlan plan = multiFloor(3, 4, 2, 8, 25, 256, 7L, null, 2);
        RaidLayout layout = plan.layout();
        Map<Pos, Material> blocks = index(plan.edits());
        int stride = layout.cellStride();
        int lootCells = 0;
        int expectedChests = 0;
        Set<Pos> chestPositions = new HashSet<>();
        for (RaidCell cell : layout.cells()) {
            if (layout.type(cell) != RaidModuleType.LOOT) {
                continue;
            }
            lootCells++;
            RaidRoomSize room = layout.roomSize(cell);
            int rx0 = (stride - room.width()) / 2;
            int rx1 = rx0 + room.width() - 1;
            int rz0 = (stride - room.depth()) / 2;
            int rz1 = rz0 + room.depth() - 1;
            int originX =
                    RaidCoordinates.slotOriginX(
                            cell.floor(), cell.x(), stride, layout.floorSeparationX());
            int originZ = RaidCoordinates.slotOriginZ(cell.z(), stride);
            RaidRoomTemplate template = RaidRoomCatalog.requireById(cell.templateId());
            int chestCount = template.chestCount();
            assertTrue(chestCount >= 1 && chestCount <= 3, template.id());
            Pos[] positions = {
                new Pos(originX + rx0 + 1, FLOOR_Y + 1, originZ + rz0 + 1),
                new Pos(originX + rx1 - 1, FLOOR_Y + 1, originZ + rz0 + 1),
                new Pos(originX + rx0 + 1, FLOOR_Y + 1, originZ + rz1 - 1)
            };
            for (int index = 0; index < chestCount; index++) {
                final int chestIndex = index;
                Pos pos = positions[index];
                assertTrue(chestPositions.add(pos), "duplicate chest coordinate " + pos);
                assertEquals(
                        Material.AIR,
                        blocks.get(pos),
                        "chest placeholder must be AIR in edits at " + pos);
                assertEquals(
                        Material.AIR,
                        blocks.get(new Pos(pos.x(), pos.y() + 1, pos.z())),
                        "chest headroom must be AIR at " + pos);
                RaidChestSpec chest =
                        plan.chests().stream()
                                .filter(spec -> spec.cell().equals(cell) && spec.index() == chestIndex)
                                .findFirst()
                                .orElseThrow(() -> new AssertionError("missing chest " + cell + "#" + chestIndex));
                assertEquals(pos.x(), chest.x());
                assertEquals(pos.y(), chest.y());
                assertEquals(pos.z(), chest.z());
                assertEquals(template.lootTier(), chest.lootTier(), template.id());
                assertEquals(
                        expectedLootSeed(layout.seed(), cell, index),
                        chest.lootSeed(),
                        "loot seed must mix the floor");
                expectedChests++;
            }
        }
        assertTrue(lootCells > 0, "seed 7 must produce LOOT rooms");
        assertEquals(expectedChests, plan.chests().size());
        assertEquals(expectedChests, chestPositions.size());
    }

    private static long expectedLootSeed(long seed, RaidCell cell, int index) {
        return seed
                ^ (cell.floor() * 918_155_313_137L)
                ^ (cell.x() * 341_873_128_712L)
                ^ (cell.z() * 132_897_987_541L)
                ^ (index * 2_654_435_761L);
    }

    @Test
    void onlyTheTopFloorCarriesTheExitAnchor() {
        for (int floors = 2; floors <= 4; floors++) {
            RaidBuildPlan plan = multiFloor(2, 2, floors, 8, 8, 256, 4242L, null, 2);
            RaidLayout layout = plan.layout();
            Map<Pos, Material> blocks = index(plan.edits());
            int exitCells = 0;
            RaidCell exit = null;
            for (RaidCell cell : layout.cells()) {
                if (layout.type(cell) == RaidModuleType.EXIT) {
                    exitCells++;
                    exit = cell;
                }
            }
            String label = "floors=" + floors;
            assertEquals(1, exitCells, label + ": exactly one exit");
            assertEquals(new RaidCell(floors - 1, 1, 1), exit, label);
            assertEquals(exit, layout.exit(), label);
            int stride = layout.cellStride();
            int mid = stride / 2;
            int originX =
                    RaidCoordinates.slotOriginX(
                            exit.floor(), exit.x(), stride, layout.floorSeparationX());
            int originZ = RaidCoordinates.slotOriginZ(exit.z(), stride);
            assertEquals(
                    Material.LODESTONE,
                    blocks.get(new Pos(originX + mid, FLOOR_Y + 1, originZ + mid)),
                    label + ": lodestone anchor");
            // P4 marker geometry keeps feet (floorY+2) and head (floorY+3) passable.
            assertEquals(
                    Material.AIR,
                    blocks.get(new Pos(originX + mid, FLOOR_Y + 2, originZ + mid)),
                    label + ": feet must be AIR");
            assertEquals(
                    Material.AIR,
                    blocks.get(new Pos(originX + mid, FLOOR_Y + 3, originZ + mid)),
                    label + ": head must be AIR");
            assertEquals(
                    Material.SEA_LANTERN,
                    blocks.get(new Pos(originX + mid, FLOOR_Y, originZ + mid - 1)),
                    label + ": rim lamp");
            int exitHeight = RaidRoomHeight.interiorHeight(RaidModuleType.EXIT);
            assertEquals(
                    Material.SEA_LANTERN,
                    blocks.get(new Pos(originX + mid, FLOOR_Y + exitHeight + 1, originZ + mid)),
                    label + ": ceiling lamp");
            for (RaidCell cell : layout.cells()) {
                if (cell.floor() < floors - 1) {
                    assertFalse(layout.type(cell) == RaidModuleType.EXIT, label + ": lower EXIT");
                }
            }
        }
    }

    @Test
    void extractPointsMatchTheSuccessGenerationCoordinates() {
        for (int floors = 2; floors <= 4; floors++) {
            for (long seed : new long[] {1L, 7L, 4242L}) {
                RaidBuildPlan plan = multiFloor(3, 4, floors, 8, 25, 512, seed, null, 2);
                RaidLayout layout = plan.layout();
                String label = "floors=" + floors + " seed=" + seed;
                assertEquals(2, plan.extractPoints().size(), label);

                RaidExtractPoint primary = extractPoint(plan, RaidExtractPoint.PRIMARY_ID);
                RaidExtractPoint secondary = extractPoint(plan, RaidExtractPoint.SECONDARY_ID);
                assertPointMatches(primary, layout.exit(), layout, label);
                assertPointMatches(secondary, layout.secondaryExit(), layout, label);
                assertEquals(floors - 1, primary.floor(), label);
                assertEquals(Math.max(0, floors - 2), secondary.floor(), label);
                assertTrue(primary.isPrimary(), label);
                assertTrue(secondary.isSecondary(), label);
                assertEquals(primary.x() + 0.5, primary.centerX(), 0.0);
                assertEquals(FLOOR_Y + 2.0, primary.centerY(), 0.0);
                assertEquals(primary.z() + 0.5, primary.centerZ(), 0.0);

                List<RaidExtractPoint> snapshot = plan.extractPoints();
                assertEquals(snapshot, plan.extractPoints(), label + ": stable snapshot");
                assertThrows(
                        UnsupportedOperationException.class,
                        () -> snapshot.add(primary),
                        label + ": extractPoints must be immutable");
            }
        }
    }

    private static RaidExtractPoint extractPoint(RaidBuildPlan plan, String id) {
        return plan.extractPoints().stream()
                .filter(point -> id.equals(point.id()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("missing extract point " + id));
    }

    private static void assertPointMatches(
            RaidExtractPoint point, RaidCell cell, RaidLayout layout, String label) {
        assertNotNull(cell, label + ": missing layout cell");
        assertEquals(cell, point.cell(), label);
        assertEquals(cell.floor(), point.floor(), label);
        assertEquals(
                RaidCoordinates.detectorX(cell, layout.cellStride(), layout.floorSeparationX()),
                point.x(),
                label + ": detector X");
        assertEquals(FLOOR_Y + 1, point.y(), label + ": detector Y");
        assertEquals(
                RaidCoordinates.detectorZ(cell, layout.cellStride()),
                point.z(),
                label + ": detector Z");
    }

    @Test
    void extractionMarkersKeepFeetAndHeadPassable() {
        record Config(int width, int depth, int floors, int min, int max, long seed) {}
        List<Config> configs =
                List.of(
                        new Config(3, 4, 2, 8, 25, 4242L),
                        new Config(3, 4, 3, 8, 25, 4242L),
                        new Config(3, 4, 4, 8, 25, 4242L),
                        new Config(2, 2, 3, 8, 8, 7L),
                        new Config(3, 3, 4, 20, 25, 99L));
        for (Config config : configs) {
            int separation = Math.max(256, config.width() * config.max() + 32);
            RaidBuildPlan plan =
                    multiFloor(
                            config.width(),
                            config.depth(),
                            config.floors(),
                            config.min(),
                            config.max(),
                            separation,
                            config.seed(),
                            null,
                            2);
            Map<Pos, Material> blocks = index(plan.edits());
            String label = config.toString();
            assertEquals(2, plan.extractPoints().size(), label);
            for (RaidExtractPoint point : plan.extractPoints()) {
                String marker = label + " " + point.id();
                assertEquals(
                        Material.LODESTONE,
                        blocks.get(new Pos(point.x(), FLOOR_Y + 1, point.z())),
                        marker + ": lodestone");
                assertEquals(
                        Material.AIR,
                        blocks.get(new Pos(point.x(), FLOOR_Y + 2, point.z())),
                        marker + ": feet must be AIR");
                assertEquals(
                        Material.AIR,
                        blocks.get(new Pos(point.x(), FLOOR_Y + 3, point.z())),
                        marker + ": head must be AIR");
                Material rim = point.isPrimary() ? Material.SEA_LANTERN : Material.EMERALD_BLOCK;
                int[][] offsets = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
                for (int[] offset : offsets) {
                    assertEquals(
                            rim,
                            blocks.get(
                                    new Pos(point.x() + offset[0], FLOOR_Y, point.z() + offset[1])),
                            marker + ": rim block " + offset[0] + "," + offset[1]);
                }
                int markerHeight = RaidRoomHeight.interiorHeight(plan.layout().type(point.cell()));
                assertEquals(
                        rim,
                        blocks.get(new Pos(point.x(), FLOOR_Y + markerHeight + 1, point.z())),
                        marker + ": ceiling block");
                assertFalse(
                        plan.chests().stream()
                                .anyMatch(
                                        chest ->
                                                chest.x() == point.x()
                                                        && chest.y() == point.y()
                                                        && chest.z() == point.z()),
                        marker + ": extract anchor must not overlap a loot chest");
                assertFalse(
                        plan.layout().elevatorCells().contains(point.cell()),
                        marker + ": extract anchor must not overlap an elevator");
            }
        }
    }

    @Test
    void extractPointsAndEditsStayUniqueAcrossEveryFloorAndRoomSize() {
        int[][] ranges = {{8, 8}, {8, 25}, {12, 16}, {20, 25}, {25, 25}};
        for (int floors = 2; floors <= 4; floors++) {
            for (int[] range : ranges) {
                int separation = Math.max(256, 3 * range[1] + 32);
                RaidBuildPlan plan =
                        multiFloor(3, 4, floors, range[0], range[1], separation, 4242L, null, 2);
                String label =
                        "floors=" + floors + " range=" + range[0] + ".." + range[1];
                assertEquals(2, plan.extractPoints().size(), label);

                Set<Pos> seenEdits = new HashSet<>(plan.edits().size() * 2);
                for (RaidBlockEdit edit : plan.edits()) {
                    assertTrue(
                            seenEdits.add(new Pos(edit.x(), edit.y(), edit.z())),
                            label + ": duplicate edit " + edit);
                }
                Set<Pos> seenChests = new HashSet<>();
                for (RaidChestSpec chest : plan.chests()) {
                    assertTrue(
                            seenChests.add(new Pos(chest.x(), chest.y(), chest.z())),
                            label + ": duplicate chest " + chest);
                }
                Set<Pos> seenPoints = new HashSet<>();
                for (RaidExtractPoint point : plan.extractPoints()) {
                    assertTrue(
                            seenPoints.add(new Pos(point.x(), point.y(), point.z())),
                            label + ": duplicate extract point " + point);
                    assertTrue(
                            point.floor() >= 0 && point.floor() < floors,
                            label + ": extract floor out of range " + point);
                }
                assertEquals(2, seenPoints.size(), label);
            }
        }
    }

    @Test
    void shrinkingFromFourFloorsClearsRetiredExtractionMarkers() {
        RaidBuildPlan plan4 = multiFloor(2, 2, 4, 8, 8, 256, 4242L, null, 2);
        RaidBuildPlan plan2 =
                multiFloor(2, 2, 2, 8, 8, 256, 4242L, plan4.floorClearRegions(), 2);
        Map<Pos, Material> blocks2 = index(plan2.edits());

        int retired = 0;
        for (RaidExtractPoint point : plan4.extractPoints()) {
            if (point.floor() < 2) {
                continue;
            }
            retired++;
            // Both the lodestone marker and the whole floor/ceiling band must be AIR.
            for (int ly = 1; ly <= HEIGHT + 2; ly++) {
                assertEquals(
                        Material.AIR,
                        blocks2.get(new Pos(point.x(), FLOOR_Y + ly, point.z())),
                        "retired " + point + " ly=" + ly + " must be AIR");
            }
        }
        assertEquals(2, retired, "3F secondary and 4F primary markers must both retire");
        assertTrue(
                plan2.extractPoints().stream().allMatch(point -> point.floor() < 2),
                "2F plan must not keep retired extraction points");
        assertEquals(0, plan2.layout().secondaryExit().floor(), "2F secondary sits on 1F");
        assertEquals(1, extractPoint(plan2, RaidExtractPoint.PRIMARY_ID).floor());
    }

    @Test
    void cancelledMultiFloorSupplierAbortsSynthesis() {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            AtomicBoolean cancelled = new AtomicBoolean(true);
            RaidSynthesisTask task =
                    RaidModuleSynthesizer.startAsync(
                            2,
                            2,
                            4,
                            8,
                            8,
                            256,
                            FLOOR_Y,
                            HEIGHT,
                            1L,
                            null,
                            executor,
                            2,
                            cancelled::get);
            assertCancelledOrAborted(task.planFuture());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void multiFloorTaskCancelStopsQueuedSynthesis() {
        ExecutorService single = Executors.newSingleThreadExecutor();
        CountDownLatch gate = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        try {
            single.submit(
                    () -> {
                        started.countDown();
                        try {
                            gate.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                        return null;
                    });
            assertTrue(started.await(5, TimeUnit.SECONDS), "executor did not start");

            RaidSynthesisTask task =
                    RaidModuleSynthesizer.startAsync(
                            2,
                            2,
                            4,
                            8,
                            8,
                            256,
                            FLOOR_Y,
                            HEIGHT,
                            7L,
                            null,
                            single,
                            1,
                            () -> false);
            task.cancel();
            gate.countDown();

            assertCancelledOrAborted(task.planFuture());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            fail("interrupted while preparing cancel test", ex);
        } finally {
            gate.countDown();
            single.shutdownNow();
        }
    }

    @Test
    void invalidMultiFloorArgumentsAreRejected() {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            RaidModuleSynthesizer.startAsync(
                                    2,
                                    2,
                                    0,
                                    8,
                                    8,
                                    256,
                                    FLOOR_Y,
                                    HEIGHT,
                                    1L,
                                    null,
                                    executor,
                                    1,
                                    () -> false),
                    "floorCount must be >= 1");
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            RaidModuleSynthesizer.startAsync(
                                    2,
                                    2,
                                    3,
                                    7,
                                    8,
                                    256,
                                    FLOOR_Y,
                                    HEIGHT,
                                    1L,
                                    null,
                                    executor,
                                    1,
                                    () -> false),
                    "minRoomSize below 8");
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            RaidModuleSynthesizer.startAsync(
                                    2,
                                    2,
                                    3,
                                    8,
                                    26,
                                    256,
                                    FLOOR_Y,
                                    HEIGHT,
                                    1L,
                                    null,
                                    executor,
                                    1,
                                    () -> false),
                    "maxRoomSize above 25");
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            RaidModuleSynthesizer.startAsync(
                                    2,
                                    2,
                                    3,
                                    20,
                                    10,
                                    256,
                                    FLOOR_Y,
                                    HEIGHT,
                                    1L,
                                    null,
                                    executor,
                                    1,
                                    () -> false),
                    "minRoomSize above maxRoomSize");
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            RaidModuleSynthesizer.startAsync(
                                    3,
                                    4,
                                    3,
                                    8,
                                    25,
                                    3 * 25 - 1,
                                    FLOOR_Y,
                                    HEIGHT,
                                    1L,
                                    null,
                                    executor,
                                    1,
                                    () -> false),
                    "floorSeparationX below width * maxRoomSize");
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            RaidModuleSynthesizer.startAsync(
                                    2,
                                    2,
                                    3,
                                    8,
                                    8,
                                    256,
                                    FLOOR_Y,
                                    HEIGHT,
                                    1L,
                                    null,
                                    100,
                                    50,
                                    executor,
                                    1,
                                    () -> false),
                    "worldMinY above worldMaxY");
        } finally {
            executor.shutdownNow();
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> multiFloor(1, 4, 3, 8, 8, 256, 1L, null, 1));
        assertThrows(
                IllegalArgumentException.class,
                () -> multiFloor(3, 4, 3, 8, 25, 74, 1L, null, 1));
    }

    private static boolean containsAny(
            List<RaidBuildBounds> regions, int x, int y, int z) {
        for (RaidBuildBounds region : regions) {
            if (region.contains(x, y, z)) {
                return true;
            }
        }
        return false;
    }
}
