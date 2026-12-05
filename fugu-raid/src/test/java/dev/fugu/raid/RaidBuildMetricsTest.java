package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** Strict format tests for P4 raid build metrics plus multi-floor bounds value semantics. */
final class RaidBuildMetricsTest {
    /** "Raid P4 built" plus the 21 key=value tokens from P4 design section 6. */
    private static final int LOG_TOKEN_COUNT = 24;

    private static RaidBuildMetrics sample() {
        return new RaidBuildMetrics(
                7L, // generationId
                42L, // seed
                3, // floorCount
                12, // moduleCount
                4, // workerThreads
                3L, // worldPrepareMs
                4L, // layoutMs
                55L, // synthMs
                12L, // batchMs
                70L, // totalMs
                5, // ticks
                1.234, // maxTickMs
                0.5, // avgTickMs
                3.0, // budgetMs
                2, // overBudgetTicks
                1000, // totalEdits
                900, // blocksChanged
                100, // blocksSkipped
                2, // chestsPlaced
                3, // elevatorCount
                2); // extractCount
    }

    @Test
    void logLineMatchesDesignSection6Format() {
        String line = sample().toLogLine();
        assertEquals(
                "Raid P4 built gen=7 seed=42 floors=3 modules=12 workers=4 worldPrepareMs=3"
                        + " layoutMs=4 synthMs=55 batchMs=12 totalMs=70 ticks=5 maxTickMs=1.23"
                        + " avgTickMs=0.50 budgetMs=3.00 overBudgetTicks=2 edits=1000"
                        + " changed=900 skipped=100 chests=2 elevators=3 extracts=2",
                line);
    }

    @Test
    void logLineFollowsStrictTokenOrder() {
        String line = sample().toLogLine();
        assertTrue(line.startsWith("Raid P4 built gen="));
        String[] tokens = {
            "gen=", "seed=", "floors=", "modules=", "workers=", "worldPrepareMs=", "layoutMs=",
            "synthMs=", "batchMs=", "totalMs=", "ticks=", "maxTickMs=", "avgTickMs=", "budgetMs=",
            "overBudgetTicks=", "edits=", "changed=", "skipped=", "chests=", "elevators=",
            "extracts="
        };
        int cursor = -1;
        for (String token : tokens) {
            int index = line.indexOf(token);
            assertTrue(index > cursor, "token out of order or missing: " + token);
            cursor = index;
        }
        assertTrue(
                line.matches(
                        "Raid P4 built gen=-?\\d+ seed=-?\\d+ floors=\\d+ modules=\\d+ workers=\\d+"
                                + " worldPrepareMs=\\d+ layoutMs=\\d+ synthMs=\\d+ batchMs=\\d+"
                                + " totalMs=\\d+ ticks=\\d+ maxTickMs=\\d+\\.\\d{2}"
                                + " avgTickMs=\\d+\\.\\d{2} budgetMs=\\d+\\.\\d{2}"
                                + " overBudgetTicks=\\d+ edits=\\d+ changed=\\d+ skipped=\\d+"
                                + " chests=\\d+ elevators=\\d+ extracts=\\d+"),
                line);
        assertEquals(LOG_TOKEN_COUNT, line.split(" ").length, "unexpected extra tokens");
    }

    @Test
    void logLineUsesRootLocaleDecimalPoint() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            String line = sample().toLogLine();
            assertTrue(line.contains("maxTickMs=1.23"), line);
            assertTrue(line.contains("avgTickMs=0.50"), line);
            assertTrue(line.contains("budgetMs=3.00"), line);
            assertFalse(line.contains(","), "Locale.ROOT must not emit decimal commas: " + line);
        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    void logLineFormatsNegativeSeedAndIntegralDecimals() {
        RaidBuildMetrics metrics =
                new RaidBuildMetrics(
                        -1L, // generationId
                        -987654321L, // seed
                        2, // floorCount
                        1, // moduleCount
                        1, // workerThreads
                        0L,
                        0L,
                        0L,
                        0L,
                        0L,
                        0, // ticks
                        0.0,
                        0.0,
                        0.5,
                        0, // overBudgetTicks
                        0, // totalEdits
                        0,
                        0,
                        0,
                        2); // elevatorCount
        assertEquals(
                "Raid P4 built gen=-1 seed=-987654321 floors=2 modules=1 workers=1 worldPrepareMs=0"
                        + " layoutMs=0 synthMs=0 batchMs=0 totalMs=0 ticks=0 maxTickMs=0.00"
                        + " avgTickMs=0.00 budgetMs=0.50 overBudgetTicks=0 edits=0 changed=0"
                        + " skipped=0 chests=0 elevators=2 extracts=0",
                metrics.toLogLine());
    }

    @Test
    void legacyConstructorDefaultsToSingleFloorWithoutElevators() {
        RaidBuildMetrics legacy =
                new RaidBuildMetrics(
                        -1L, -987654321L, 12, 4, 3L, 4L, 55L, 12L, 70L, 5, 1.234, 0.5, 3.0, 2,
                        1000, 900, 100, 2);
        assertEquals(1, legacy.floorCount(), "legacy metrics describe a single floor");
        assertEquals(0, legacy.elevatorCount(), "legacy metrics have no elevator sensors");
        assertEquals(0, legacy.extractCount(), "legacy metrics have no extraction points");
        String line = legacy.toLogLine();
        assertTrue(line.contains(" floors=1 "), line);
        assertTrue(line.contains(" elevators=0"), line);
        assertTrue(line.contains(" extracts=0"), line);
        assertTrue(line.startsWith("Raid P4 built gen=-1 seed=-987654321"), line);
    }

    @Test
    void p4ConstructorReportsExtractCountAtTheEndOfTheLogLine() {
        RaidBuildMetrics metrics =
                new RaidBuildMetrics(
                        3L, 5L, 2, 8, 2, 0L, 0L, 0L, 0L, 0L, 0, 0.0, 0.0, 0.0, 0, 0, 0, 0, 0, 2, 3);
        assertEquals(2, metrics.elevatorCount());
        assertEquals(3, metrics.extractCount());
        assertEquals(0, metrics.uniqueTemplateCount());
        assertEquals(0, metrics.mobSpawnCount());
        String line = metrics.toLogLine();
        assertTrue(line.startsWith("Raid P4 built "), line);
        assertTrue(line.endsWith(" elevators=2 extracts=3"), line);
    }

    @Test
    void p5FormatLogMatchesStructuredSchemaAndRootLocale() {
        RaidBuildMetrics legacyP5 =
                new RaidBuildMetrics(
                        7L, // generationId
                        42L, // seed
                        3, // floorCount
                        36, // moduleCount
                        4, // workerThreads
                        3L, // worldPrepareMs
                        4L, // layoutMs
                        55L, // synthMs
                        12L, // batchMs
                        70L, // totalMs
                        5, // ticks
                        1.234, // maxTickMs
                        0.5, // avgTickMs
                        3.0, // budgetMs
                        2, // overBudgetTicks
                        1000, // totalEdits
                        900, // blocksChanged
                        100, // blocksSkipped
                        8, // chestsPlaced
                        3, // elevatorCount
                        2, // extractCount
                        19, // uniqueTemplateCount
                        34); // mobSpawnCount
        assertEquals(0.0, legacyP5.p50TickMs(), 1e-9);
        assertEquals(0.0, legacyP5.p95TickMs(), 1e-9);
        assertEquals(0.0, legacyP5.expectedLootValue(), 1e-9);

        RaidBuildMetrics metrics =
                new RaidBuildMetrics(
                        7L, // generationId
                        42L, // seed
                        3, // floorCount
                        36, // moduleCount
                        4, // workerThreads
                        3L, // worldPrepareMs
                        4L, // layoutMs
                        55L, // synthMs
                        12L, // batchMs
                        70L, // totalMs
                        5, // ticks
                        1.234, // maxTickMs
                        0.5, // avgTickMs
                        3.0, // budgetMs
                        2, // overBudgetTicks
                        1000, // totalEdits
                        900, // blocksChanged
                        100, // blocksSkipped
                        8, // chestsPlaced
                        3, // elevatorCount
                        2, // extractCount
                        19, // uniqueTemplateCount
                        34, // mobSpawnCount
                        0.678, // p50TickMs
                        1.111, // p95TickMs
                        18425.75); // expectedLootValue
        assertEquals(19, metrics.uniqueTemplateCount());
        assertEquals(34, metrics.mobSpawnCount());
        assertEquals(0.678, metrics.p50TickMs(), 1e-9);
        assertEquals(1.111, metrics.p95TickMs(), 1e-9);
        assertEquals(18425.75, metrics.expectedLootValue(), 1e-9);

        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            String line = metrics.formatLog();
            assertEquals(
                    "Raid P5 built gen=7 seed=42 floors=3 cells=36 edits=1000 applied=900"
                            + " chests=8 elevators=3 extracts=2 templates=19 mobSpawns=34"
                            + " synthMs=55 applyMs=12 ticks=5 maxTickMs=1.23"
                            + " p50TickMs=0.68 p95TickMs=1.11 overBudgetTicks=2"
                            + " expectedLootValue=18425.75",
                    line);
            assertEquals(22, line.split(" ").length, "unexpected extra tokens in P5 log line");
            assertFalse(line.contains(","), "Locale.ROOT must not emit decimal commas: " + line);
        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    void statusFragmentContainsAllRequiredKeys() {
        String fragment = sample().toStatusFragment();
        assertEquals(
                "ticks=5 synthMs=55 batchMs=12 maxTickMs=1.23 budgetMs=3.00 overBudgetTicks=2"
                        + " workers=4",
                fragment);
        for (String key :
                new String[] {
                    "ticks=",
                    "synthMs=",
                    "batchMs=",
                    "maxTickMs=",
                    "budgetMs=",
                    "overBudgetTicks=",
                    "workers="
                }) {
            assertTrue(fragment.contains(key), "status fragment missing " + key);
        }
    }

    @Test
    void statusFragmentUsesRootLocale() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.FRANCE);
            String fragment = sample().toStatusFragment();
            assertTrue(fragment.contains("maxTickMs=1.23"), fragment);
            assertFalse(fragment.contains(","), fragment);
        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    void forLayoutComputesInclusiveBounds() {
        RaidBuildBounds bounds = RaidBuildBounds.forLayout(3, 4, 16, 63, 4);
        assertEquals(new RaidBuildBounds(0, 47, 63, 68, 0, 63), bounds);
        assertEquals(0, bounds.minX());
        assertEquals(3 * 16 - 1, bounds.maxX());
        assertEquals(63, bounds.minY());
        assertEquals(63 + 4 + 1, bounds.maxY());
        assertEquals(0, bounds.minZ());
        assertEquals(4 * 16 - 1, bounds.maxZ());
    }

    @Test
    void forFloorOffsetsTheModuleRegion() {
        assertEquals(
                new RaidBuildBounds(0, 74, 63, 68, 0, 99),
                RaidBuildBounds.forFloor(0, 3, 4, 25, 63, 4));
        assertEquals(
                new RaidBuildBounds(256, 330, 63, 68, 0, 99),
                RaidBuildBounds.forFloor(256, 3, 4, 25, 63, 4));
        assertEquals(
                new RaidBuildBounds(768, 842, 63, 68, 0, 99),
                RaidBuildBounds.forFloor(768, 3, 4, 25, 63, 4));
        RaidBuildBounds negative = RaidBuildBounds.forFloor(-256, 2, 2, 8, 10, 3);
        assertEquals(new RaidBuildBounds(-256, -241, 10, 14, 0, 15), negative);
        assertEquals(RaidBuildBounds.forFloor(0, 2, 2, 8, 10, 3),
                RaidBuildBounds.forLayout(2, 2, 8, 10, 3));
    }

    @Test
    void forLayoutHandlesMinimumDimensions() {
        assertEquals(
                new RaidBuildBounds(0, 0, 10, 11, 0, 0),
                RaidBuildBounds.forLayout(1, 1, 1, 10, 0));
        assertThrows(IllegalArgumentException.class, () -> RaidBuildBounds.forLayout(0, 1, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> RaidBuildBounds.forLayout(1, 1, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> RaidBuildBounds.forLayout(1, 1, 1, 0, -1));
    }

    @Test
    void floorClearBoundsAddsMarginsPerFloor() {
        assertEquals(
                new RaidBuildBounds(-4, 79, 59, 72, -4, 104),
                RaidBuildBounds.floorClearBounds(0, 3, 4, 25, 63, 4, -64, 319));
        assertEquals(
                new RaidBuildBounds(252, 335, 59, 72, -4, 104),
                RaidBuildBounds.floorClearBounds(256, 3, 4, 25, 63, 4, -64, 319));
        assertEquals(
                new RaidBuildBounds(764, 847, 59, 72, -4, 104),
                RaidBuildBounds.floorClearBounds(768, 3, 4, 25, 63, 4, -64, 319));
        RaidBuildBounds floor0 = RaidBuildBounds.floorClearBounds(0, 3, 4, 25, 63, 4, -64, 319);
        RaidBuildBounds floor3 = RaidBuildBounds.floorClearBounds(768, 3, 4, 25, 63, 4, -64, 319);
        assertTrue(floor3.minX() > floor0.maxX(), "floors must stay horizontally separated");
        assertEquals(84, floor3.maxX() - floor3.minX() + 1);
        assertEquals(84, floor0.maxX() - floor0.minX() + 1);
    }

    @Test
    void floorClearBoundsMatchP1MarginsForTheLegacyLayout() {
        RaidBuildBounds bounds = RaidBuildBounds.floorClearBounds(0, 3, 4, 16, 63, 4, -64, 319);
        assertEquals(new RaidBuildBounds(-4, 52, 59, 72, -4, 68), bounds);
        assertEquals(bounds, RaidBuildBounds.initialClearBounds(3, 4, 16, 63, 4, -64, 319));
        assertEquals(58_254L, volume(bounds), "P1 clearArea() iterated 58,254 inclusive blocks");
    }

    @Test
    void initialClearBoundsEndpointsAreInclusive() {
        RaidBuildBounds bounds = RaidBuildBounds.initialClearBounds(3, 4, 16, 63, 4, -64, 319);
        assertTrue(bounds.contains(-4, 59, -4), "min corner must be included");
        assertTrue(bounds.contains(52, 72, 68), "max corner must be included");
        assertTrue(bounds.contains(-4, 72, -4));
        assertTrue(bounds.contains(52, 59, 68));
        assertFalse(bounds.contains(-5, 65, 0));
        assertFalse(bounds.contains(53, 65, 0));
        assertFalse(bounds.contains(0, 58, 0));
        assertFalse(bounds.contains(0, 73, 0));
        assertFalse(bounds.contains(0, 65, -5));
        assertFalse(bounds.contains(0, 65, 69));
    }

    @Test
    void initialClearBoundsClampsToWorldHeight() {
        // World height bounds inside the P1 margin clamp both ends.
        assertEquals(
                new RaidBuildBounds(-4, 36, 60, 71, -4, 36),
                RaidBuildBounds.initialClearBounds(2, 2, 16, 63, 4, 60, 71));
        // A floor near the world bottom keeps the 4-block margin without going under minY.
        assertEquals(
                new RaidBuildBounds(-4, 36, -64, -51, -4, 36),
                RaidBuildBounds.initialClearBounds(2, 2, 16, -60, 4, -64, 319));
        // Wider world bounds never widen the P1 margin.
        assertEquals(
                new RaidBuildBounds(-4, 36, 59, 72, -4, 36),
                RaidBuildBounds.initialClearBounds(2, 2, 16, 63, 4, -100, 400));
    }

    @Test
    void initialClearBoundsRejectsInvalidArguments() {
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidBuildBounds.initialClearBounds(0, 1, 16, 63, 4, -64, 319));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidBuildBounds.initialClearBounds(1, 0, 16, 63, 4, -64, 319));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidBuildBounds.initialClearBounds(1, 1, 0, 63, 4, -64, 319));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidBuildBounds.initialClearBounds(1, 1, 16, 63, -1, -64, 319));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidBuildBounds.initialClearBounds(1, 1, 16, 63, 4, 10, 5));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidBuildBounds.forFloor(0, 0, 1, 16, 63, 4));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidBuildBounds.forFloor(0, 1, 1, 0, 63, 4));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidBuildBounds.floorClearBounds(0, 1, 1, 16, 63, 4, 10, 5));
    }

    @Test
    void unionWithNullReturnsSameInstance() {
        RaidBuildBounds bounds = RaidBuildBounds.forLayout(2, 2, 16, 64, 4);
        assertSame(bounds, bounds.union(null));
    }

    @Test
    void unionExpandsToCoverBothRegions() {
        RaidBuildBounds base = new RaidBuildBounds(0, 15, 64, 70, 0, 15);
        RaidBuildBounds larger = new RaidBuildBounds(-4, 22, 60, 75, -2, 19);
        assertEquals(larger, base.union(larger));
        assertEquals(larger, larger.union(base));
        assertEquals(
                new RaidBuildBounds(-10, 40, 50, 90, -20, 30),
                base.union(larger).union(new RaidBuildBounds(-10, 40, 50, 90, -20, 30)));
    }

    @Test
    void unionAllSpansEveryFloor() {
        List<RaidBuildBounds> floors =
                List.of(
                        RaidBuildBounds.floorClearBounds(0, 3, 4, 25, 63, 4, -64, 319),
                        RaidBuildBounds.floorClearBounds(256, 3, 4, 25, 63, 4, -64, 319),
                        RaidBuildBounds.floorClearBounds(512, 3, 4, 25, 63, 4, -64, 319),
                        RaidBuildBounds.floorClearBounds(768, 3, 4, 25, 63, 4, -64, 319));
        assertEquals(new RaidBuildBounds(-4, 847, 59, 72, -4, 104), RaidBuildBounds.unionAll(floors));
        assertThrows(IllegalArgumentException.class, () -> RaidBuildBounds.unionAll(List.of()));
    }

    @Test
    void containsIsInclusiveOnEveryBoundary() {
        RaidBuildBounds bounds = new RaidBuildBounds(0, 10, 60, 70, -5, 5);
        assertTrue(bounds.contains(0, 60, -5));
        assertTrue(bounds.contains(10, 70, 5));
        assertTrue(bounds.contains(0, 70, 5));
        assertTrue(bounds.contains(5, 65, 0));
        assertFalse(bounds.contains(-1, 65, 0));
        assertFalse(bounds.contains(11, 65, 0));
        assertFalse(bounds.contains(5, 59, 0));
        assertFalse(bounds.contains(5, 71, 0));
        assertFalse(bounds.contains(5, 65, -6));
        assertFalse(bounds.contains(5, 65, 6));
    }

    @Test
    void rejectsInvertedBounds() {
        assertThrows(IllegalArgumentException.class, () -> new RaidBuildBounds(2, 1, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new RaidBuildBounds(0, 1, 5, 4, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new RaidBuildBounds(0, 1, 0, 1, 3, 2));
    }

    private static long volume(RaidBuildBounds bounds) {
        return (long) (bounds.maxX() - bounds.minX() + 1)
                * (bounds.maxY() - bounds.minY() + 1)
                * (bounds.maxZ() - bounds.minZ() + 1);
    }
}
