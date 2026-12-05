package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the tick-budgeted main-thread block batcher.
 *
 * <p>P3 (P2-04) splits the legacy combined operation counter into {@code scansThisTick} (every
 * edit visited) and {@code writesThisTick} (only edits that actually changed a block, plus
 * placed chests). The tests below pin both caps, their interaction, the guaranteed first
 * operation, the time budget, and cancel/chest failure handling.
 */
final class RaidBlockBatcherTest {
    private static final long NANOS_PER_MS = 1_000_000L;

    /** Deterministic fake clock: every read returns the current value then advances by a fixed step. */
    private static final class StepClock implements LongSupplier {
        private long now;
        private final long step;

        private StepClock(long start, long step) {
            this.now = start;
            this.step = step;
        }

        @Override
        public long getAsLong() {
            long value = now;
            now += step;
            return value;
        }
    }

    /** Fake clock advanced explicitly by the applier, modelling per-operation cost. */
    private static final class VirtualClock implements LongSupplier {
        private long now;

        @Override
        public long getAsLong() {
            return now;
        }

        private void advance(long nanos) {
            now += nanos;
        }
    }

    private enum Mode {
        ALL_TRUE,
        ALL_FALSE,
        SKIP_EVERY_THIRD,
        ONE_WRITE_IN_TEN
    }

    private static final class RecordingApplier implements RaidBlockApplier {
        private final VirtualClock clock;
        private final long costNanos;
        private final Mode mode;
        private final boolean failChests;
        private final boolean throwOnBlock;
        private int blockCalls;
        private int chestCalls;
        private int blocksAtFirstChest = -1;
        private final List<RaidChestSpec> placedChests = new ArrayList<>();

        private RecordingApplier(
                VirtualClock clock,
                long costNanos,
                Mode mode,
                boolean failChests,
                boolean throwOnBlock) {
            this.clock = clock;
            this.costNanos = costNanos;
            this.mode = mode;
            this.failChests = failChests;
            this.throwOnBlock = throwOnBlock;
        }

        private static RecordingApplier plain() {
            return new RecordingApplier(null, 0L, Mode.SKIP_EVERY_THIRD, false, false);
        }

        private static RecordingApplier alwaysApply() {
            return new RecordingApplier(null, 0L, Mode.ALL_TRUE, false, false);
        }

        private static RecordingApplier alwaysSkip() {
            return new RecordingApplier(null, 0L, Mode.ALL_FALSE, false, false);
        }

        private static RecordingApplier oneWriteInTen() {
            return new RecordingApplier(null, 0L, Mode.ONE_WRITE_IN_TEN, false, false);
        }

        private static RecordingApplier highCost(VirtualClock clock, long costNanos) {
            return new RecordingApplier(clock, costNanos, Mode.SKIP_EVERY_THIRD, false, false);
        }

        private static RecordingApplier failingChest() {
            return new RecordingApplier(null, 0L, Mode.ALL_TRUE, true, false);
        }

        private static RecordingApplier throwingBlock() {
            return new RecordingApplier(null, 0L, Mode.ALL_TRUE, false, true);
        }

        @Override
        public boolean applyBlock(int x, int y, int z, Material material) {
            blockCalls++;
            if (clock != null) {
                clock.advance(costNanos);
            }
            if (throwOnBlock) {
                throw new IllegalStateException("simulated applyBlock failure");
            }
            return switch (mode) {
                case ALL_TRUE -> true;
                case ALL_FALSE -> false;
                case SKIP_EVERY_THIRD -> blockCalls % 3 != 0;
                case ONE_WRITE_IN_TEN -> blockCalls % 10 == 0;
            };
        }

        @Override
        public boolean applyChest(RaidChestSpec chest) {
            chestCalls++;
            if (blocksAtFirstChest < 0) {
                blocksAtFirstChest = blockCalls;
            }
            placedChests.add(chest);
            if (clock != null) {
                clock.advance(costNanos);
            }
            return !failChests;
        }
    }

    /** Succeeds on the first chest and fails on every later one (P2-07 false path). */
    private static final class FailSecondChestApplier implements RaidBlockApplier {
        private int chestCalls;

        @Override
        public boolean applyBlock(int x, int y, int z, Material material) {
            return true;
        }

        @Override
        public boolean applyChest(RaidChestSpec chest) {
            chestCalls++;
            return chestCalls <= 1;
        }
    }

    private static RaidBuildPlan plan(int editCount, int chestCount) {
        RaidLayout layout = RaidLayoutGenerator.generate(2, 2, 7L);
        return buildPlan(layout, editCount, chestCount);
    }

    private static RaidBuildPlan multiFloorPlan(int floors, int editCount, int chestCount) {
        RaidLayout layout =
                RaidLayoutGenerator.generate(2, 2, floors, 8, 8, 256, 12345L);
        return buildPlan(layout, editCount, chestCount);
    }

    private static RaidBuildPlan buildPlan(RaidLayout layout, int editCount, int chestCount) {
        List<RaidBlockEdit> edits = new ArrayList<>(editCount);
        for (int i = 0; i < editCount; i++) {
            edits.add(
                    new RaidBlockEdit(
                            i % 8,
                            64 + (i / 64) % 2,
                            (i / 8) % 8,
                            Material.STONE_BRICKS));
        }
        List<RaidChestSpec> chests = new ArrayList<>(chestCount);
        for (int i = 0; i < chestCount; i++) {
            chests.add(new RaidChestSpec(1 + i, 65, 1 + i, 1000L + i, new RaidCell(0, 0), i));
        }
        RaidBuildBounds bounds = RaidBuildBounds.forLayout(2, 2, 16, 64, 4);
        return new RaidBuildPlan(
                layout, bounds, bounds, edits, chests, 2, 10L * NANOS_PER_MS, 20L * NANOS_PER_MS);
    }

    private static void runToCompletion(RaidBlockBatcher batcher, int maxTicks) {
        int guard = 0;
        while (!batcher.stepTick()) {
            assertTrue(++guard < maxTicks, "batcher did not finish within " + maxTicks + " ticks");
        }
    }

    @Test
    void splitsWorkAcrossTicksWithinBudget() {
        RaidBuildPlan plan = plan(40, 2);
        RecordingApplier applier = RecordingApplier.plain();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(plan, applier, 1000L, 4096, new StepClock(0L, 1000L));

        runToCompletion(batcher, 500);

        assertTrue(batcher.isComplete());
        assertTrue(batcher.ticks() > 1, "budget must force more than one tick");
        assertEquals(40, applier.blockCalls);
        assertEquals(2, applier.chestCalls);
        assertEquals(40, batcher.blocksChanged() + batcher.blocksSkipped());
        assertEquals(2, batcher.chestsPlaced());
        assertEquals(42, batcher.ticks(), "one operation per tick when each op costs the budget");
    }

    @Test
    void perOperationBudgetCheckStopsSecondOperation() {
        RaidBuildPlan plan = plan(10, 0);
        RecordingApplier applier = RecordingApplier.plain();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(plan, applier, 0L, 4096, new StepClock(0L, NANOS_PER_MS));

        assertFalse(batcher.stepTick());
        assertEquals(1, applier.blockCalls, "first op already exceeded budget: stop within the tick");
        assertEquals(1, batcher.ticks());

        assertFalse(batcher.stepTick());
        assertEquals(2, applier.blockCalls, "next tick advances exactly one operation");
        assertEquals(2, batcher.ticks());
    }

    @Test
    void highCostApplierCompletesWithOverBudgetTicks() {
        VirtualClock clock = new VirtualClock();
        long costNanos = 10L * NANOS_PER_MS;
        RecordingApplier applier = RecordingApplier.highCost(clock, costNanos);
        RaidBuildPlan plan = plan(5, 1);
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(plan, applier, 500_000L, 4096, clock);

        int guard = 0;
        while (!batcher.stepTick()) {
            assertTrue(++guard < 100, "high-cost batcher livelocked");
        }

        assertEquals(5, applier.blockCalls);
        assertEquals(1, applier.chestCalls);
        assertEquals(6, batcher.ticks(), "each tick can afford only one 10ms operation");
        assertTrue(batcher.overBudgetTicks() > 0, "over-budget ticks must be recorded");
        assertEquals(batcher.ticks(), batcher.overBudgetTicks());
        assertEquals(10.0, batcher.maxTickNanos() / (double) NANOS_PER_MS, 1e-9);

        RaidBuildMetrics metrics = batcher.buildMetrics(1L, 0L, 3_000_000L, 0.5);
        assertTrue(metrics.overBudgetTicks() > 0);
        assertTrue(metrics.maxTickMs() >= 10.0, "maxTickMs must expose the 10ms spike");
        assertEquals(0.5, metrics.budgetMs(), 1e-9);
    }

    @Test
    void failingChestThrowsInsteadOfCompleting() {
        RaidBuildPlan plan = plan(0, 1);
        RecordingApplier applier = RecordingApplier.failingChest();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(plan, applier, Long.MAX_VALUE / 2L, 4096, new StepClock(0L, 0L));

        IllegalStateException error = assertThrows(IllegalStateException.class, batcher::stepTick);

        assertTrue(error.getMessage().contains("Chest placement failed"), error.getMessage());
        assertEquals(1, applier.chestCalls);
        assertEquals(0, batcher.chestsPlaced(), "failed chest must not be counted as placed");
        assertFalse(batcher.isComplete(), "failed chest must not silently complete the build");
    }

    @Test
    void failingSecondChestNeverCountsOrCompletes() {
        RaidBuildPlan plan = plan(0, 2);
        FailSecondChestApplier applier = new FailSecondChestApplier();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(
                        plan, applier, Long.MAX_VALUE / 2L, 4096, new StepClock(0L, 0L));

        IllegalStateException first =
                assertThrows(IllegalStateException.class, batcher::stepTick);
        assertTrue(first.getMessage().contains("Chest placement failed"), first.getMessage());
        assertEquals(2, applier.chestCalls);
        assertEquals(1, batcher.chestsPlaced(), "only the successful chest may be counted");
        assertFalse(batcher.isComplete(), "a false applyChest must not reach READY");

        // The failing chest index is not advanced, so a retry fails again instead of completing.
        IllegalStateException second =
                assertThrows(IllegalStateException.class, batcher::stepTick);
        assertTrue(second.getMessage().contains("Chest placement failed"), second.getMessage());
        assertEquals(3, applier.chestCalls);
        assertEquals(1, batcher.chestsPlaced(), "retry must not double-count the first chest");
        assertFalse(batcher.isComplete());
    }

    @Test
    void applyBlockExceptionPropagatesFromStepTick() {
        RaidBuildPlan plan = plan(2, 0);
        RecordingApplier applier = RecordingApplier.throwingBlock();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(plan, applier, Long.MAX_VALUE / 2L, 4096, new StepClock(0L, 0L));

        IllegalStateException error = assertThrows(IllegalStateException.class, batcher::stepTick);

        assertEquals("simulated applyBlock failure", error.getMessage());
        assertEquals(0, batcher.ticks(), "failed tick is not counted as a completed tick");
        assertFalse(batcher.isComplete());
    }

    @Test
    void guaranteesForwardProgressWithZeroBudget() {
        RaidBuildPlan plan = plan(100, 1);
        RecordingApplier applier = RecordingApplier.plain();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(plan, applier, 0L, 4096, new StepClock(0L, 5L * NANOS_PER_MS));

        int guard = 0;
        int previousOps = 0;
        while (!batcher.stepTick()) {
            int ops = applier.blockCalls + applier.chestCalls;
            assertEquals(previousOps + 1, ops, "zero budget must still advance one operation");
            previousOps = ops;
            assertTrue(++guard < 1000, "batcher livelocked");
        }
        assertEquals(101, applier.blockCalls + applier.chestCalls);
        assertEquals(100, applier.blockCalls);
        assertEquals(1, applier.chestCalls);
    }

    @Test
    void zeroBudgetSingleOperationLimitStillCompletes() {
        RaidBuildPlan plan = plan(20, 1);
        RecordingApplier applier = RecordingApplier.plain();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(plan, applier, 0L, 1, new StepClock(0L, NANOS_PER_MS));

        runToCompletion(batcher, 100);

        assertEquals(20, applier.blockCalls);
        assertEquals(1, applier.chestCalls);
        assertEquals(21, batcher.ticks());
    }

    // ------------------------------------------------------------ P2-04 scan/write split

    @Test
    void unchangedEditsAdvanceUpToScanCap() {
        RaidBuildPlan plan = plan(100, 0);
        RecordingApplier applier = RecordingApplier.alwaysSkip();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(
                        plan, applier, Long.MAX_VALUE / 2L, 10, new StepClock(0L, 0L));

        assertEquals(8L * 10L, batcher.maxScansPerTick());
        assertFalse(batcher.stepTick(), "100 unchanged edits cannot finish in one 80-scan tick");
        assertEquals(80, applier.blockCalls, "all-skip ticks must read up to the scan cap");
        assertEquals(80, batcher.blocksSkipped());
        assertEquals(0, batcher.blocksChanged(), "no writes were needed");
        assertEquals(1, batcher.ticks());

        assertTrue(batcher.stepTick());
        assertEquals(100, applier.blockCalls);
        assertEquals(100, batcher.blocksSkipped());
        assertEquals(0, batcher.blocksChanged());
        assertEquals(2, batcher.ticks());
    }

    @Test
    void changedEditsStopAtWriteCap() {
        RaidBuildPlan plan = plan(100, 0);
        RecordingApplier applier = RecordingApplier.alwaysApply();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(
                        plan, applier, Long.MAX_VALUE / 2L, 10, new StepClock(0L, 0L));

        int guard = 0;
        int previous = 0;
        while (!batcher.stepTick()) {
            int applied = applier.blockCalls - previous;
            assertEquals(10, applied, "every tick must stop exactly at maxBlocksPerTick writes");
            previous = applier.blockCalls;
            assertTrue(++guard < 100, "batcher livelocked");
        }
        assertEquals(100, applier.blockCalls);
        assertEquals(100, batcher.blocksChanged());
        assertEquals(0, batcher.blocksSkipped());
        assertEquals(10, batcher.ticks());
    }

    @Test
    void mixedChangesRespectBothCaps() {
        RaidBuildPlan plan = plan(100, 0);
        RecordingApplier applier = RecordingApplier.plain();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(
                        plan, applier, Long.MAX_VALUE / 2L, 10, new StepClock(0L, 0L));

        int guard = 0;
        int previousOps = 0;
        while (!batcher.stepTick()) {
            int scans = applier.blockCalls - previousOps;
            assertTrue(scans <= 80, "scans exceeded maxScansPerTick: " + scans);
            assertTrue(scans >= 1, "tick must make progress");
            previousOps = applier.blockCalls;
            assertTrue(++guard < 100, "batcher livelocked");
        }
        assertEquals(100, applier.blockCalls);
        assertEquals(100, batcher.blocksChanged() + batcher.blocksSkipped());
        assertEquals(33, batcher.blocksSkipped(), "every third edit is unchanged");
        assertEquals(67, batcher.blocksChanged());
        assertTrue(batcher.ticks() >= 7, "10 writes per tick forces at least 7 ticks");
    }

    @Test
    void scanCapCanBindBeforeWriteCap() {
        RaidBuildPlan plan = plan(100, 0);
        RecordingApplier applier = RecordingApplier.oneWriteInTen();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(
                        plan, applier, Long.MAX_VALUE / 2L, 10, new StepClock(0L, 0L));

        assertFalse(batcher.stepTick());
        assertEquals(80, applier.blockCalls, "scan cap must stop a mostly-unchanged tick");
        assertEquals(8, batcher.blocksChanged(), "only one in ten edits is a real write");
        assertTrue(batcher.blocksChanged() < batcher.maxBlocksPerTick());

        assertTrue(batcher.stepTick());
        assertEquals(100, applier.blockCalls);
        assertEquals(10, batcher.blocksChanged());
        assertEquals(90, batcher.blocksSkipped());
    }

    @Test
    void chestOnlyTickRunsAfterEditsExhausted() {
        RaidBuildPlan plan = plan(10, 1);
        RecordingApplier applier = RecordingApplier.alwaysApply();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(
                        plan, applier, Long.MAX_VALUE / 2L, 10, new StepClock(0L, 0L));

        assertFalse(batcher.stepTick());
        assertEquals(10, applier.blockCalls);
        assertEquals(0, applier.chestCalls, "write cap already reached before the chest");

        assertTrue(batcher.stepTick());
        assertEquals(10, applier.blockCalls, "chest-only tick must not re-scan blocks");
        assertEquals(1, applier.chestCalls);
        assertEquals(2, batcher.ticks());
    }

    @Test
    void chestWritesShareTheSameTickCap() {
        RaidBuildPlan plan = plan(5, 3);
        RecordingApplier applier = RecordingApplier.alwaysApply();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(
                        plan, applier, Long.MAX_VALUE / 2L, 3, new StepClock(0L, 0L));

        assertFalse(batcher.stepTick());
        assertEquals(3, applier.blockCalls);
        assertEquals(0, applier.chestCalls, "write cap exhausted by blocks");

        assertFalse(batcher.stepTick());
        assertEquals(5, applier.blockCalls);
        assertEquals(1, applier.chestCalls, "remaining write slot goes to the first chest");

        assertTrue(batcher.stepTick());
        assertEquals(5, applier.blockCalls);
        assertEquals(3, applier.chestCalls, "chest-only tick may place several chests");
        assertEquals(3, batcher.ticks());
    }

    @Test
    void zeroBudgetSkipOnlyStillAdvancesAndCountsOverBudget() {
        RaidBuildPlan plan = plan(100, 0);
        RecordingApplier applier = RecordingApplier.alwaysSkip();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(plan, applier, 0L, 4096, new StepClock(0L, NANOS_PER_MS));

        int guard = 0;
        int previous = 0;
        while (!batcher.stepTick()) {
            assertEquals(previous + 1, applier.blockCalls, "zero budget must scan one edit");
            previous = applier.blockCalls;
            assertTrue(++guard < 1000, "batcher livelocked");
        }
        assertEquals(100, applier.blockCalls);
        assertEquals(100, batcher.ticks());
        assertEquals(100, batcher.overBudgetTicks(), "each 1ms tick exceeds a zero budget");
        // StepClock advances on the final elapsed read as well, so the spike is 2ms.
        assertEquals(2.0, batcher.maxTickNanos() / (double) NANOS_PER_MS, 1e-9);
    }

    @Test
    void cancelStopsFurtherApplies() {
        RaidBuildPlan plan = plan(100, 2);
        RecordingApplier applier = RecordingApplier.alwaysApply();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(plan, applier, Long.MAX_VALUE / 2L, 5, new StepClock(0L, 0L));

        assertFalse(batcher.stepTick());
        assertEquals(5, applier.blockCalls);
        assertEquals(0, applier.chestCalls);

        batcher.cancel();
        assertTrue(batcher.isCancelled());

        boolean completed = batcher.stepTick();
        batcher.stepTick();

        assertFalse(completed);
        assertFalse(batcher.isComplete());
        assertEquals(5, applier.blockCalls, "cancelled batcher must not apply more blocks");
        assertEquals(0, applier.chestCalls, "cancelled batcher must not apply chests");
        assertEquals(1, batcher.ticks());
    }

    @Test
    void cancelBeforeFirstTickPreventsChestOnlyTick() {
        RaidBuildPlan plan = plan(0, 2);
        RecordingApplier applier = RecordingApplier.alwaysApply();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(plan, applier, Long.MAX_VALUE / 2L, 5, new StepClock(0L, 0L));

        batcher.cancel();

        assertFalse(batcher.stepTick());
        assertEquals(0, applier.blockCalls);
        assertEquals(0, applier.chestCalls);
        assertEquals(0, batcher.ticks());
        assertFalse(batcher.isComplete());
    }

    @Test
    void appliesAllBlocksBeforeAnyChest() {
        RaidBuildPlan plan = plan(50, 3);
        RecordingApplier applier = RecordingApplier.plain();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(plan, applier, 0L, 4096, new StepClock(0L, 2L * NANOS_PER_MS));

        runToCompletion(batcher, 500);

        assertEquals(3, applier.chestCalls);
        assertEquals(
                plan.edits().size(),
                applier.blocksAtFirstChest,
                "chests must not be applied until every edit is done");
        assertEquals(plan.chests(), applier.placedChests);
    }

    @Test
    void countsChangedSkippedAndChestsConsistently() {
        RaidBuildPlan plan = plan(90, 2);
        RecordingApplier applier = RecordingApplier.plain();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(plan, applier, Long.MAX_VALUE / 2L, 4096, new StepClock(0L, 0L));

        runToCompletion(batcher, 500);

        assertEquals(plan.edits().size(), applier.blockCalls);
        assertEquals(plan.edits().size(), batcher.blocksChanged() + batcher.blocksSkipped());
        assertEquals(30, batcher.blocksSkipped(), "every third block is skipped by the fake applier");
        assertEquals(60, batcher.blocksChanged());
        assertEquals(plan.chests().size(), batcher.chestsPlaced());
        assertTrue(batcher.isComplete());
    }

    @Test
    void buildMetricsReportsTickTotals() {
        RaidBuildPlan plan = plan(40, 2);
        RecordingApplier applier = RecordingApplier.plain();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(plan, applier, 1000L, 4096, new StepClock(0L, 1000L));

        runToCompletion(batcher, 500);

        RaidBuildMetrics metrics = batcher.buildMetrics(9L, 3L * NANOS_PER_MS, 5L * NANOS_PER_MS, 3.0);

        assertEquals(9L, metrics.generationId());
        assertEquals(plan.layout().seed(), metrics.seed());
        assertEquals(1, metrics.floorCount());
        assertEquals(plan.layout().cells().size(), metrics.moduleCount());
        assertEquals(plan.workerThreads(), metrics.workerThreads());
        assertEquals(3L, metrics.worldPrepareMs());
        assertEquals(10L, metrics.layoutMs());
        assertEquals(20L, metrics.synthMs());
        assertEquals(5L, metrics.totalMs());
        assertEquals(batcher.ticks(), metrics.ticks());
        assertEquals(batcher.overBudgetTicks(), metrics.overBudgetTicks());
        assertEquals(
                batcher.maxTickNanos() / (double) NANOS_PER_MS,
                metrics.maxTickMs(),
                1e-9);
        assertEquals(
                batcher.ticks() == 0
                        ? 0.0
                        : batcher.totalBatchNanos() / (double) NANOS_PER_MS / batcher.ticks(),
                metrics.avgTickMs(),
                1e-9);
        assertEquals(batcher.totalBatchNanos() / NANOS_PER_MS, metrics.batchMs());
        assertEquals(3.0, metrics.budgetMs(), 1e-9);
        assertEquals(plan.edits().size(), metrics.totalEdits());
        assertEquals(batcher.blocksChanged(), metrics.blocksChanged());
        assertEquals(batcher.blocksSkipped(), metrics.blocksSkipped());
        assertEquals(batcher.chestsPlaced(), metrics.chestsPlaced());
        assertEquals(40, metrics.blocksChanged() + metrics.blocksSkipped());
        assertEquals(0, metrics.elevatorCount(), "legacy single-floor plan has no elevator sensors");
        assertEquals(0, metrics.extractCount(), "legacy single-floor plan has no extraction points");

        RaidBuildMetrics legacy = batcher.buildMetrics(9L, 5L * NANOS_PER_MS, 3.0);
        assertEquals(0L, legacy.worldPrepareMs(), "3-arg overload reports no world prep time");
        assertEquals(metrics.ticks(), legacy.ticks());
    }

    @Test
    void buildMetricsCountsEveryElevenSensorPad() {
        RaidBuildPlan plan = multiFloorPlan(3, 12, 2);
        assertEquals(3, plan.layout().elevatorCells().size());
        RecordingApplier applier = RecordingApplier.alwaysApply();
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(plan, applier, Long.MAX_VALUE / 2L, 4096, new StepClock(0L, 0L));

        runToCompletion(batcher, 100);

        RaidBuildMetrics metrics = batcher.buildMetrics(11L, 0L, 1L, 3.0);
        assertEquals(3, metrics.floorCount());
        assertEquals(3, metrics.elevatorCount(), "elevators= reports sensor pads, not links");
        assertEquals(12, metrics.moduleCount());
        assertEquals(11L, metrics.generationId());
    }

    @Test
    void buildMetricsCountsExtractionPoints() {
        RaidLayout layout = RaidLayoutGenerator.generate(2, 2, 3, 8, 8, 256, 12345L);
        RaidExtractPoint primary =
                new RaidExtractPoint("primary", 2, 1, 64, 1, new RaidCell(2, 1, 1));
        RaidExtractPoint secondary =
                new RaidExtractPoint("secondary", 1, 257, 64, 1, new RaidCell(1, 1, 1));
        RaidBuildBounds bounds = RaidBuildBounds.forLayout(2, 2, 16, 64, 4);
        RaidBuildPlan plan =
                new RaidBuildPlan(
                        layout,
                        bounds,
                        bounds,
                        List.of(bounds),
                        List.of(bounds),
                        List.of(bounds),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(primary, secondary),
                        2,
                        0L,
                        0L);
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(
                        plan,
                        RecordingApplier.alwaysApply(),
                        Long.MAX_VALUE / 2L,
                        4096,
                        new StepClock(0L, 0L));

        assertTrue(batcher.stepTick());

        assertEquals(2, batcher.buildMetrics(1L, 0L, 0L, 3.0).extractCount());
    }

    // ------------------------------------------------------------ P2-01 per-tick percentiles & P2-04 actual-plan EV

    @Test
    void recordsPerTickDurationsPercentilesAndOverBudgetTicks() {
        // 20 edits with maxBlocksPerTick=1 and custom per-tick cost: 1..20 ms (shuffled order)
        // budget = 15.0 ms -> ticks costing 16, 17, 18, 19, 20 ms exceed budget (5 over-budget ticks).
        long[] tickCostsMs = {
            20, 1, 15, 2, 19, 3, 14, 4, 18, 5,
            13, 6, 17, 7, 12, 8, 16, 9, 11, 10
        };
        VirtualClock clock = new VirtualClock();
        RaidBlockApplier variableCostApplier =
                new RaidBlockApplier() {
                    private int call;

                    @Override
                    public boolean applyBlock(int x, int y, int z, Material material) {
                        clock.advance(tickCostsMs[call++] * NANOS_PER_MS);
                        return true;
                    }

                    @Override
                    public boolean applyChest(RaidChestSpec chest) {
                        return true;
                    }
                };
        RaidBuildPlan plan = plan(20, 0);
        RaidBlockBatcher batcher =
                new RaidBlockBatcher(plan, variableCostApplier, 15L * NANOS_PER_MS, 1, clock);

        runToCompletion(batcher, 50);

        assertEquals(20, batcher.ticks());
        assertEquals(20, batcher.tickDurationsMs().size());
        for (int i = 0; i < tickCostsMs.length; i++) {
            assertEquals((double) tickCostsMs[i], batcher.tickDurationsMs().get(i), 1e-9);
        }
        // Sorted samples are [1, 2, ..., 20]: p50 = rank ceil(0.50*20)=10 -> 10.0ms,
        // p95 = rank ceil(0.95*20)=19 -> 19.0ms, max = 20.0ms, overBudgetTicks(>15ms) = 5.
        assertEquals(10.0, batcher.p50TickMs(), 1e-9);
        assertEquals(19.0, batcher.p95TickMs(), 1e-9);
        assertEquals(20.0, batcher.maxTickMs(), 1e-9);
        assertEquals(5, batcher.overBudgetTicks());
        assertTrue(batcher.p50TickMs() <= batcher.p95TickMs());
        assertTrue(batcher.p95TickMs() <= batcher.maxTickMs());

        RaidBuildMetrics metrics = batcher.buildMetrics(12L, 0L, 210L * NANOS_PER_MS, 15.0);
        assertEquals(10.0, metrics.p50TickMs(), 1e-9);
        assertEquals(19.0, metrics.p95TickMs(), 1e-9);
        assertEquals(20.0, metrics.maxTickMs(), 1e-9);
        assertEquals(5, metrics.overBudgetTicks());
        String log = metrics.formatLog();
        assertTrue(log.contains("maxTickMs=20.00"), log);
        assertTrue(log.contains("p50TickMs=10.00"), log);
        assertTrue(log.contains("p95TickMs=19.00"), log);
        assertTrue(log.contains("overBudgetTicks=5"), log);
    }

    @Test
    void buildMetricsComputesActualPlanProratedExpectedLootValueAcrossMixedTiersAndMultiplier() {
        // P2-04: actual chest composition (8 mixed chests: 2xT1, 3xT2, 1xT3, 2xT4 — distinct from
        // any fixed 24-chest reference) scaled by clamped rollsMultiplier.
        RaidLayout layout = RaidLayoutGenerator.generate(2, 2, 3, 8, 8, 256, 555L);
        RaidBuildBounds bounds = RaidBuildBounds.forLayout(2, 2, 16, 64, 4);
        RaidCell cell = new RaidCell(0, 0, 0);
        List<RaidChestSpec> chests =
                List.of(
                        new RaidChestSpec(1, 64, 1, 1L, cell, 0, RaidLootTier.TIER_1_FACILITY),
                        new RaidChestSpec(2, 64, 1, 2L, cell, 1, RaidLootTier.TIER_1_FACILITY),
                        new RaidChestSpec(3, 64, 1, 3L, cell, 2, RaidLootTier.TIER_2_ARCHIVE),
                        new RaidChestSpec(4, 64, 1, 4L, cell, 3, RaidLootTier.TIER_2_ARCHIVE),
                        new RaidChestSpec(5, 64, 1, 5L, cell, 4, RaidLootTier.TIER_2_ARCHIVE),
                        new RaidChestSpec(6, 64, 1, 6L, cell, 5, RaidLootTier.TIER_3_VAULT),
                        new RaidChestSpec(7, 64, 1, 7L, cell, 6, RaidLootTier.TIER_4_ELITE_VAULT),
                        new RaidChestSpec(8, 64, 1, 8L, cell, 7, RaidLootTier.TIER_4_ELITE_VAULT));
        RaidBuildPlan plan =
                new RaidBuildPlan(
                        layout,
                        bounds,
                        bounds,
                        List.of(bounds),
                        List.of(bounds),
                        List.of(bounds),
                        List.of(),
                        chests,
                        List.of(),
                        List.of(),
                        List.of(),
                        java.util.Set.of("FACILITY_ENTRANCE_DOCK"),
                        2,
                        0L,
                        0L);

        double expectedBase =
                2.0 * RaidTreasureGenerator.expectedChestValue(RaidLootTier.TIER_1_FACILITY)
                        + 3.0 * RaidTreasureGenerator.expectedChestValue(RaidLootTier.TIER_2_ARCHIVE)
                        + 1.0 * RaidTreasureGenerator.expectedChestValue(RaidLootTier.TIER_3_VAULT)
                        + 2.0 * RaidTreasureGenerator.expectedChestValue(RaidLootTier.TIER_4_ELITE_VAULT);
        assertEquals(expectedBase, plan.expectedLootValue(1.0), 1e-6);
        assertEquals(expectedBase * 1.5, plan.expectedLootValue(1.5), 1e-6);
        assertEquals(
                expectedBase * RaidTreasureGenerator.MAX_ROLLS_MULTIPLIER,
                plan.expectedLootValue(9.0),
                1e-6,
                "rollsMultiplier above 3.0 must clamp to 3.0");
        assertEquals(
                expectedBase * RaidTreasureGenerator.MIN_ROLLS_MULTIPLIER,
                plan.expectedLootValue(0.05),
                1e-6,
                "rollsMultiplier below 0.25 must clamp to 0.25");

        RaidBlockBatcher batcher =
                new RaidBlockBatcher(
                        plan,
                        RecordingApplier.alwaysApply(),
                        Long.MAX_VALUE / 2L,
                        4096,
                        new StepClock(0L, 0L),
                        true,
                        1.5);
        assertTrue(batcher.stepTick());
        RaidBuildMetrics metrics = batcher.buildMetrics(21L, 0L, 0L, 3.0);
        assertEquals(expectedBase * 1.5, metrics.expectedLootValue(), 1e-6);
        String expectedToken =
                String.format(java.util.Locale.ROOT, "expectedLootValue=%.2f", expectedBase * 1.5);
        assertTrue(metrics.formatLog().contains(expectedToken), metrics.formatLog());

        // When customTreasure=false, P5 custom expectedLootValue reports 0.0.
        RaidBlockBatcher disabledBatcher =
                new RaidBlockBatcher(
                        plan,
                        RecordingApplier.alwaysApply(),
                        Long.MAX_VALUE / 2L,
                        4096,
                        new StepClock(0L, 0L),
                        false,
                        1.5);
        assertTrue(disabledBatcher.stepTick());
        assertEquals(0.0, disabledBatcher.buildMetrics(22L, 0L, 0L, 3.0).expectedLootValue(), 1e-9);
    }
}
