package dev.fugu.raid;

import java.util.Locale;

/** Immutable performance and placement metrics for a completed raid build. */
public record RaidBuildMetrics(
        long generationId,
        long seed,
        int floorCount,
        int moduleCount,
        int workerThreads,
        long worldPrepareMs,
        long layoutMs,
        long synthMs,
        long batchMs,
        long totalMs,
        int ticks,
        double maxTickMs,
        double avgTickMs,
        double budgetMs,
        int overBudgetTicks,
        int totalEdits,
        int blocksChanged,
        int blocksSkipped,
        int chestsPlaced,
        int elevatorCount,
        int extractCount,
        int uniqueTemplateCount,
        int mobSpawnCount,
        double p50TickMs,
        double p95TickMs,
        double expectedLootValue) {

    /** P5 base constructor without per-tick percentiles or prorated expected loot value. */
    public RaidBuildMetrics(
            long generationId,
            long seed,
            int floorCount,
            int moduleCount,
            int workerThreads,
            long worldPrepareMs,
            long layoutMs,
            long synthMs,
            long batchMs,
            long totalMs,
            int ticks,
            double maxTickMs,
            double avgTickMs,
            double budgetMs,
            int overBudgetTicks,
            int totalEdits,
            int blocksChanged,
            int blocksSkipped,
            int chestsPlaced,
            int elevatorCount,
            int extractCount,
            int uniqueTemplateCount,
            int mobSpawnCount) {
        this(
                generationId,
                seed,
                floorCount,
                moduleCount,
                workerThreads,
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
                totalEdits,
                blocksChanged,
                blocksSkipped,
                chestsPlaced,
                elevatorCount,
                extractCount,
                uniqueTemplateCount,
                mobSpawnCount,
                0.0,
                0.0,
                0.0);
    }

    /** P4 constructor without P5 unique template count or mob spawn count. */
    public RaidBuildMetrics(
            long generationId,
            long seed,
            int floorCount,
            int moduleCount,
            int workerThreads,
            long worldPrepareMs,
            long layoutMs,
            long synthMs,
            long batchMs,
            long totalMs,
            int ticks,
            double maxTickMs,
            double avgTickMs,
            double budgetMs,
            int overBudgetTicks,
            int totalEdits,
            int blocksChanged,
            int blocksSkipped,
            int chestsPlaced,
            int elevatorCount,
            int extractCount) {
        this(
                generationId,
                seed,
                floorCount,
                moduleCount,
                workerThreads,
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
                totalEdits,
                blocksChanged,
                blocksSkipped,
                chestsPlaced,
                elevatorCount,
                extractCount,
                0,
                0);
    }

    /** P3 constructor without explicit extract count. */
    public RaidBuildMetrics(
            long generationId,
            long seed,
            int floorCount,
            int moduleCount,
            int workerThreads,
            long worldPrepareMs,
            long layoutMs,
            long synthMs,
            long batchMs,
            long totalMs,
            int ticks,
            double maxTickMs,
            double avgTickMs,
            double budgetMs,
            int overBudgetTicks,
            int totalEdits,
            int blocksChanged,
            int blocksSkipped,
            int chestsPlaced,
            int elevatorCount) {
        this(
                generationId,
                seed,
                floorCount,
                moduleCount,
                workerThreads,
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
                totalEdits,
                blocksChanged,
                blocksSkipped,
                chestsPlaced,
                elevatorCount,
                0,
                0,
                0);
    }

    /** Legacy P2 constructor for single-floor metrics without elevators. */
    public RaidBuildMetrics(
            long generationId,
            long seed,
            int moduleCount,
            int workerThreads,
            long worldPrepareMs,
            long layoutMs,
            long synthMs,
            long batchMs,
            long totalMs,
            int ticks,
            double maxTickMs,
            double avgTickMs,
            double budgetMs,
            int overBudgetTicks,
            int totalEdits,
            int blocksChanged,
            int blocksSkipped,
            int chestsPlaced) {
        this(
                generationId,
                seed,
                1,
                moduleCount,
                workerThreads,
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
                totalEdits,
                blocksChanged,
                blocksSkipped,
                chestsPlaced,
                0,
                0,
                0,
                0);
    }

    /**
     * P5 structured completion log line preserving all original {@code B-130-P5-DESIGN.md}
     * section 5 tokens plus per-tick latency percentiles (P2-01) and actual-run prorated expected
     * loot value (P2-04, distinct from any fixed 24-chest reference composition).
     */
    public String formatLog() {
        return String.format(
                Locale.ROOT,
                "Raid P5 built gen=%d seed=%d floors=%d cells=%d edits=%d applied=%d"
                        + " chests=%d elevators=%d extracts=%d templates=%d mobSpawns=%d"
                        + " synthMs=%d applyMs=%d ticks=%d maxTickMs=%.2f"
                        + " p50TickMs=%.2f p95TickMs=%.2f overBudgetTicks=%d"
                        + " expectedLootValue=%.2f",
                generationId,
                seed,
                floorCount,
                moduleCount,
                totalEdits,
                blocksChanged,
                chestsPlaced,
                elevatorCount,
                extractCount,
                uniqueTemplateCount,
                mobSpawnCount,
                synthMs,
                batchMs,
                ticks,
                maxTickMs,
                p50TickMs,
                p95TickMs,
                overBudgetTicks,
                expectedLootValue);
    }

    /** Legacy P4 log format preserved for non-regression compatibility. */
    public String toLogLine() {
        return String.format(
                Locale.ROOT,
                "Raid P4 built gen=%d seed=%d floors=%d modules=%d workers=%d"
                        + " worldPrepareMs=%d layoutMs=%d synthMs=%d batchMs=%d totalMs=%d"
                        + " ticks=%d maxTickMs=%.2f avgTickMs=%.2f budgetMs=%.2f"
                        + " overBudgetTicks=%d edits=%d changed=%d skipped=%d chests=%d"
                        + " elevators=%d extracts=%d",
                generationId,
                seed,
                floorCount,
                moduleCount,
                workerThreads,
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
                totalEdits,
                blocksChanged,
                blocksSkipped,
                chestsPlaced,
                elevatorCount,
                extractCount);
    }

    public String toStatusFragment() {
        return String.format(
                Locale.ROOT,
                "ticks=%d synthMs=%d batchMs=%d maxTickMs=%.2f budgetMs=%.2f"
                        + " overBudgetTicks=%d workers=%d",
                ticks,
                synthMs,
                batchMs,
                maxTickMs,
                budgetMs,
                overBudgetTicks,
                workerThreads);
    }
}
