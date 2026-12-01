package dev.fugu.raid;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

/** Tick-budgeted main-thread applier for a synthesized RaidBuildPlan. */
public final class RaidBlockBatcher {
    private final RaidBuildPlan plan;
    private final RaidBlockApplier applier;
    private final long budgetNanos;
    private final int maxBlocksPerTick;
    private final long maxScansPerTick;
    private final LongSupplier nanoClock;
    private final boolean customTreasure;
    private final double rollsMultiplier;

    private static final int PREFLIGHT_CHUNK_SIZE = 256;

    private boolean preflightCompleted;
    private int preflightIndex;
    private int editIndex;
    private int chestIndex;
    private boolean cancelled;
    private int ticks;
    private int overBudgetTicks;
    private int blocksChanged;
    private int blocksSkipped;
    private int chestsPlaced;
    private long maxTickNanos;
    private long totalBatchNanos;
    private final List<Long> tickDurationNanos = new ArrayList<>();

    public RaidBlockBatcher(
            RaidBuildPlan plan,
            RaidBlockApplier applier,
            long budgetNanos,
            int maxBlocksPerTick,
            LongSupplier nanoClock) {
        this(plan, applier, budgetNanos, maxBlocksPerTick, nanoClock, true, 1.0);
    }

    public RaidBlockBatcher(
            RaidBuildPlan plan,
            RaidBlockApplier applier,
            long budgetNanos,
            int maxBlocksPerTick,
            LongSupplier nanoClock,
            boolean customTreasure,
            double rollsMultiplier) {
        this.plan = Objects.requireNonNull(plan, "plan");
        this.applier = Objects.requireNonNull(applier, "applier");
        this.budgetNanos = Math.max(0L, budgetNanos);
        this.maxBlocksPerTick = Math.max(1, maxBlocksPerTick);
        this.maxScansPerTick = (long) this.maxBlocksPerTick * 8L;
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
        this.customTreasure = customTreasure;
        this.rollsMultiplier =
                RaidTreasureGenerator.clampRollsMultiplier(
                        Double.isFinite(rollsMultiplier) ? rollsMultiplier : 1.0);
    }

    /**
     * Executes up to one tick's worth of edits/chests within time budget, actual-write cap,
     * and scan cap.
     *
     * @return {@code true} if all edits and chests have been applied.
     */
    public boolean stepTick() {
        if (cancelled || isComplete()) {
            return isComplete();
        }
        long tickStart = nanoClock.getAsLong();
        int writesThisTick = 0;
        long scansThisTick = 0L;

        List<RaidBlockEdit> edits = plan.edits();
        int editCount = edits.size();
        if (!preflightCompleted) {
            int preflightChunksThisTick = 0;
            while (preflightIndex < editCount) {
                if (preflightChunksThisTick > 0
                        && budgetNanos > 0L
                        && nanoClock.getAsLong() - tickStart >= budgetNanos) {
                    long tickElapsed = Math.max(0L, nanoClock.getAsLong() - tickStart);
                    ticks++;
                    tickDurationNanos.add(tickElapsed);
                    totalBatchNanos += tickElapsed;
                    if (tickElapsed > maxTickNanos) {
                        maxTickNanos = tickElapsed;
                    }
                    if (tickElapsed > budgetNanos) {
                        overBudgetTicks++;
                    }
                    return false;
                }
                int end = Math.min(editCount, preflightIndex + PREFLIGHT_CHUNK_SIZE);
                applier.preflightBlockData(edits.subList(preflightIndex, end));
                preflightIndex = end;
                preflightChunksThisTick++;
            }
            preflightCompleted = true;
        }
        while (editIndex < editCount) {
            boolean firstOp = scansThisTick == 0L && writesThisTick == 0;
            if (!firstOp
                    && (scansThisTick >= maxScansPerTick
                            || writesThisTick >= maxBlocksPerTick
                            || nanoClock.getAsLong() - tickStart >= budgetNanos)) {
                break;
            }
            RaidBlockEdit edit = edits.get(editIndex);
            if (applier.applyBlock(
                    edit.x(), edit.y(), edit.z(), edit.material(), edit.blockDataSpec())) {
                blocksChanged++;
                writesThisTick++;
            } else {
                blocksSkipped++;
            }
            editIndex++;
            scansThisTick++;
        }

        List<RaidChestSpec> chests = plan.chests();
        int chestCount = chests.size();
        while (editIndex >= editCount && chestIndex < chestCount) {
            boolean firstOp = scansThisTick == 0L && writesThisTick == 0;
            if (!firstOp
                    && (scansThisTick >= maxScansPerTick
                            || writesThisTick >= maxBlocksPerTick
                            || nanoClock.getAsLong() - tickStart >= budgetNanos)) {
                break;
            }
            RaidChestSpec chest = chests.get(chestIndex);
            if (!applier.applyChest(chest, customTreasure, rollsMultiplier)) {
                throw new IllegalStateException(
                        "Chest placement failed at "
                                + chest.x()
                                + ","
                                + chest.y()
                                + ","
                                + chest.z());
            }
            chestsPlaced++;
            chestIndex++;
            writesThisTick++;
        }

        long tickElapsed = Math.max(0L, nanoClock.getAsLong() - tickStart);
        ticks++;
        tickDurationNanos.add(tickElapsed);
        totalBatchNanos += tickElapsed;
        if (tickElapsed > maxTickNanos) {
            maxTickNanos = tickElapsed;
        }
        if (tickElapsed > budgetNanos) {
            overBudgetTicks++;
        }
        return isComplete();
    }

    public boolean isComplete() {
        return !cancelled
                && editIndex >= plan.edits().size()
                && chestIndex >= plan.chests().size();
    }

    public void cancel() {
        cancelled = true;
    }

    public boolean isCancelled() {
        return cancelled;
    }

    public int maxBlocksPerTick() {
        return maxBlocksPerTick;
    }

    public long maxScansPerTick() {
        return maxScansPerTick;
    }

    public int ticks() {
        return ticks;
    }

    public int overBudgetTicks() {
        return overBudgetTicks;
    }

    public int blocksChanged() {
        return blocksChanged;
    }

    public int blocksSkipped() {
        return blocksSkipped;
    }

    public int chestsPlaced() {
        return chestsPlaced;
    }

    public long maxTickNanos() {
        return maxTickNanos;
    }

    public double maxTickMs() {
        return maxTickNanos / 1_000_000.0;
    }

    public double p50TickMs() {
        return percentileMs(tickDurationNanos, 0.50);
    }

    public double p95TickMs() {
        return percentileMs(tickDurationNanos, 0.95);
    }

    /** Returns an immutable snapshot of each completed tick's elapsed duration in milliseconds. */
    public List<Double> tickDurationsMs() {
        if (tickDurationNanos.isEmpty()) {
            return List.of();
        }
        List<Double> out = new ArrayList<>(tickDurationNanos.size());
        for (Long nanos : tickDurationNanos) {
            out.add(nanos / 1_000_000.0);
        }
        return List.copyOf(out);
    }

    public long totalBatchNanos() {
        return totalBatchNanos;
    }

    static double percentileMs(List<Long> samplesNanos, double quantile) {
        if (samplesNanos == null || samplesNanos.isEmpty()) {
            return 0.0;
        }
        int n = samplesNanos.size();
        long[] sorted = new long[n];
        for (int i = 0; i < n; i++) {
            sorted[i] = samplesNanos.get(i);
        }
        Arrays.sort(sorted);
        int rankIndex = Math.min(n - 1, Math.max(0, (int) Math.ceil(quantile * n) - 1));
        return sorted[rankIndex] / 1_000_000.0;
    }

    public RaidBuildMetrics buildMetrics(
            long generationId, long totalWallNanos, double budgetMs) {
        return buildMetrics(generationId, 0L, totalWallNanos, budgetMs);
    }

    public RaidBuildMetrics buildMetrics(
            long generationId,
            long worldPrepareNanos,
            long totalWallNanos,
            double budgetMs) {
        long worldPrepareMs = Math.max(0L, worldPrepareNanos / 1_000_000L);
        long layoutMs = Math.max(0L, plan.layoutNanos() / 1_000_000L);
        long synthMs = Math.max(0L, plan.synthNanos() / 1_000_000L);
        long batchMs = Math.max(0L, totalBatchNanos / 1_000_000L);
        long totalMs = Math.max(0L, totalWallNanos / 1_000_000L);
        double maxTickMs = maxTickMs();
        double avgTickMs = ticks == 0 ? 0.0 : (totalBatchNanos / 1_000_000.0) / ticks;
        double p50TickMs = p50TickMs();
        double p95TickMs = p95TickMs();
        // Actual-run prorated EV over plan.chests() (distinct from fixed 24-chest reference, P2-04).
        double expectedLootValue = customTreasure ? plan.expectedLootValue(rollsMultiplier) : 0.0;
        return new RaidBuildMetrics(
                generationId,
                plan.layout().seed(),
                plan.layout().floorCount(),
                plan.layout().cells().size(),
                plan.workerThreads(),
                worldPrepareMs,
                layoutMs,
                synthMs,
                batchMs,
                totalMs,
                ticks,
                maxTickMs,
                avgTickMs,
                budgetMs,
                overBudgetTicks,
                plan.edits().size(),
                blocksChanged,
                blocksSkipped,
                chestsPlaced,
                plan.layout().elevatorCells().size(),
                plan.extractPoints().size(),
                plan.uniqueTemplateIds().size(),
                plan.mobSpawns().size(),
                p50TickMs,
                p95TickMs,
                expectedLootValue);
    }
}
