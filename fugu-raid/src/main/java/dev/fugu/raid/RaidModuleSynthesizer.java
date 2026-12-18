package dev.fugu.raid;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.bukkit.Material;

/**
 * Pure-Java, thread-safe parallel synthesizer producing deterministic multi-floor edits, chests,
 * elevator links, extract points, and capped P5 mob spawn specifications.
 */
public final class RaidModuleSynthesizer {
    public static final int DEFAULT_WORLD_MIN_Y = -64;
    public static final int DEFAULT_WORLD_MAX_Y = 319;
    public static final int DEFAULT_MAX_MOBS_PER_FLOOR = 12;
    public static final int MIN_MOBS_PER_FLOOR = 0;
    public static final int MAX_MOBS_PER_FLOOR = 32;
    public static final int MAX_RESERVED_ELITES_PER_FLOOR = 2;

    private RaidModuleSynthesizer() {}

    /** Clamps the configured per-floor mob cap into {@code [0, 32]}. */
    public static int clampMaxMobsPerFloor(int maxPerFloor) {
        return Math.max(MIN_MOBS_PER_FLOOR, Math.min(MAX_MOBS_PER_FLOOR, maxPerFloor));
    }

    public static RaidSynthesisTask startAsync(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            int floorY,
            int interiorHeight,
            long seed,
            List<RaidBuildBounds> previousRegions,
            ExecutorService executor,
            int workerThreads,
            BooleanSupplier cancelled) {
        return startAsync(
                width,
                depth,
                floorCount,
                minRoomSize,
                maxRoomSize,
                floorSeparationX,
                floorY,
                interiorHeight,
                seed,
                previousRegions,
                DEFAULT_WORLD_MIN_Y,
                DEFAULT_WORLD_MAX_Y,
                executor,
                workerThreads,
                cancelled);
    }

    public static RaidSynthesisTask startAsync(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            int floorY,
            int interiorHeight,
            long seed,
            List<RaidBuildBounds> previousRegions,
            int worldMinY,
            int worldMaxY,
            ExecutorService executor,
            int workerThreads,
            BooleanSupplier cancelled) {
        return startAsync(
                width,
                depth,
                floorCount,
                minRoomSize,
                maxRoomSize,
                floorSeparationX,
                floorY,
                interiorHeight,
                seed,
                previousRegions,
                worldMinY,
                worldMaxY,
                true,
                executor,
                workerThreads,
                cancelled);
    }

    public static RaidSynthesisTask startAsync(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            int floorY,
            int interiorHeight,
            long seed,
            List<RaidBuildBounds> previousRegions,
            int worldMinY,
            int worldMaxY,
            boolean secondaryExtract,
            ExecutorService executor,
            int workerThreads,
            BooleanSupplier cancelled) {
        return startAsync(
                width,
                depth,
                floorCount,
                minRoomSize,
                maxRoomSize,
                floorSeparationX,
                floorY,
                interiorHeight,
                seed,
                previousRegions,
                worldMinY,
                worldMaxY,
                secondaryExtract,
                DEFAULT_MAX_MOBS_PER_FLOOR,
                executor,
                workerThreads,
                cancelled);
    }

    public static RaidSynthesisTask startAsync(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            int floorY,
            int interiorHeight,
            long seed,
            List<RaidBuildBounds> previousRegions,
            int worldMinY,
            int worldMaxY,
            boolean secondaryExtract,
            int maxPerFloor,
            ExecutorService executor,
            int workerThreads,
            BooleanSupplier cancelled) {
        return startAsync(
                width, depth, floorCount, minRoomSize, maxRoomSize, floorSeparationX, floorY,
                interiorHeight, seed, previousRegions, worldMinY, worldMaxY, secondaryExtract,
                maxPerFloor, null, executor, workerThreads, cancelled);
    }

    /**
     * Tier-aware async synthesis (B-230): {@code tier} is forwarded to layout generation so
     * T1/T2 runs exclude {@code TIER_4_ELITE_VAULT} templates. {@code null} keeps legacy
     * behaviour; T3/T4 are unchanged.
     */
    public static RaidSynthesisTask startAsync(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            int floorY,
            int interiorHeight,
            long seed,
            List<RaidBuildBounds> previousRegions,
            int worldMinY,
            int worldMaxY,
            boolean secondaryExtract,
            int maxPerFloor,
            RaidTier tier,
            ExecutorService executor,
            int workerThreads,
            BooleanSupplier cancelled) {
        if (minRoomSize < RaidRoomSize.MIN_SIZE
                || maxRoomSize > RaidRoomSize.MAX_SIZE
                || minRoomSize > maxRoomSize) {
            throw new IllegalArgumentException(
                    "minRoomSize/maxRoomSize must be within 8..25 and min <= max");
        }
        if (floorCount < 1) {
            throw new IllegalArgumentException("floorCount must be >= 1");
        }
        if (floorSeparationX < width * maxRoomSize) {
            throw new IllegalArgumentException(
                    "floorSeparationX must be >= width * maxRoomSize");
        }
        return startAsyncInternal(
                width,
                depth,
                floorCount,
                minRoomSize,
                maxRoomSize,
                floorSeparationX,
                floorY,
                interiorHeight,
                seed,
                previousRegions,
                worldMinY,
                worldMaxY,
                executor,
                workerThreads,
                cancelled,
                false,
                secondaryExtract,
                clampMaxMobsPerFloor(maxPerFloor),
                tier);
    }

    public static RaidSynthesisTask startAsync(
            int width,
            int depth,
            int moduleSize,
            int floorY,
            int interiorHeight,
            long seed,
            RaidBuildBounds previousBounds,
            ExecutorService executor,
            int workerThreads,
            BooleanSupplier cancelled) {
        return startAsync(
                width,
                depth,
                moduleSize,
                floorY,
                interiorHeight,
                seed,
                previousBounds,
                DEFAULT_WORLD_MIN_Y,
                DEFAULT_WORLD_MAX_Y,
                executor,
                workerThreads,
                cancelled);
    }

    public static RaidSynthesisTask startAsync(
            int width,
            int depth,
            int moduleSize,
            int floorY,
            int interiorHeight,
            long seed,
            RaidBuildBounds previousBounds,
            int worldMinY,
            int worldMaxY,
            ExecutorService executor,
            int workerThreads,
            BooleanSupplier cancelled) {
        if (moduleSize < 6) {
            throw new IllegalArgumentException("Invalid raid synthesis dimensions");
        }
        List<RaidBuildBounds> previous =
                previousBounds == null ? List.of() : List.of(previousBounds);
        return startAsyncInternal(
                width,
                depth,
                1,
                moduleSize,
                moduleSize,
                Math.max(128, width * moduleSize + 32),
                floorY,
                interiorHeight,
                seed,
                previous,
                worldMinY,
                worldMaxY,
                executor,
                workerThreads,
                cancelled,
                true,
                false,
                0,
                null);
    }

    private static RaidSynthesisTask startAsyncInternal(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            int floorY,
            int interiorHeight,
            long seed,
            List<RaidBuildBounds> previousRegions,
            int worldMinY,
            int worldMaxY,
            ExecutorService executor,
            int workerThreads,
            BooleanSupplier cancelled,
            boolean legacySingleFloor,
            boolean secondaryExtract,
            int maxPerFloor,
            RaidTier tier) {
        Objects.requireNonNull(executor, "executor");
        Objects.requireNonNull(cancelled, "cancelled");
        if (width < 2 || depth < 2 || maxRoomSize < 6 || interiorHeight < 3) {
            throw new IllegalArgumentException("Invalid raid synthesis dimensions");
        }
        if (worldMinY > worldMaxY) {
            throw new IllegalArgumentException("worldMinY must be <= worldMaxY");
        }
        List<RaidBuildBounds> previousSnapshot =
                previousRegions == null ? List.of() : List.copyOf(previousRegions);
        int effectiveWorkers = Math.max(1, workerThreads);
        AtomicBoolean localCancelled = new AtomicBoolean(false);
        BooleanSupplier checkCancelled =
                () ->
                        localCancelled.get()
                                || cancelled.getAsBoolean()
                                || Thread.currentThread().isInterrupted();
        Object cellLock = new Object();
        List<CompletableFuture<CellSynthesis>> cellFutures =
                new ArrayList<>(floorCount * width * depth);
        AtomicReference<CompletableFuture<RaidBuildPlan>> planFutureRef = new AtomicReference<>();

        CompletableFuture<LayoutResult> layoutFuture =
                CompletableFuture.supplyAsync(
                        () -> {
                            checkAbort(checkCancelled);
                            long t0 = System.nanoTime();
                            RaidLayout layout =
                                    legacySingleFloor
                                            ? RaidLayoutGenerator.generate(width, depth, seed)
                                            : RaidLayoutGenerator.generate(
                                                    width,
                                                    depth,
                                                    floorCount,
                                                    minRoomSize,
                                                    maxRoomSize,
                                                    floorSeparationX,
                                                    seed,
                                                    secondaryExtract,
                                                    tier);
                            long layoutNanos = System.nanoTime() - t0;
                            checkAbort(checkCancelled);
                            return new LayoutResult(layout, layoutNanos);
                        },
                        executor);

        CompletableFuture<RaidBuildPlan> planFuture =
                layoutFuture.thenComposeAsync(
                        layoutResult -> {
                            checkAbort(checkCancelled);
                            long synthStart = System.nanoTime();
                            RaidLayout layout = layoutResult.layout();
                            List<RaidCell> cells = layout.cells();
                            List<CompletableFuture<CellSynthesis>> spawned =
                                    new ArrayList<>(cells.size());
                            synchronized (cellLock) {
                                checkAbort(checkCancelled);
                                for (RaidCell cell : cells) {
                                    CompletableFuture<CellSynthesis> cellFuture =
                                            CompletableFuture.supplyAsync(
                                                    () ->
                                                            synthesizeCell(
                                                                    layout,
                                                                    cell,
                                                                    floorY,
                                                                    interiorHeight,
                                                                    seed,
                                                                    legacySingleFloor,
                                                                    checkCancelled),
                                                    executor);
                                    cellFutures.add(cellFuture);
                                    spawned.add(cellFuture);
                                }
                            }
                            return CompletableFuture.allOf(
                                            spawned.toArray(CompletableFuture[]::new))
                                    .thenApplyAsync(
                                            ignored ->
                                                    mergePlan(
                                                            layoutResult,
                                                            spawned,
                                                            floorY,
                                                            interiorHeight,
                                                            previousSnapshot,
                                                            worldMinY,
                                                            worldMaxY,
                                                            effectiveWorkers,
                                                            synthStart,
                                                            legacySingleFloor,
                                                            maxPerFloor,
                                                            checkCancelled),
                                            executor);
                        },
                        executor);
        planFutureRef.set(planFuture);

        Runnable cancelAction =
                () -> {
                    localCancelled.set(true);
                    layoutFuture.cancel(true);
                    List<CompletableFuture<CellSynthesis>> snapshot;
                    synchronized (cellLock) {
                        snapshot = List.copyOf(cellFutures);
                    }
                    for (CompletableFuture<CellSynthesis> cellFuture : snapshot) {
                        cellFuture.cancel(true);
                    }
                    CompletableFuture<RaidBuildPlan> root = planFutureRef.get();
                    if (root != null) {
                        root.cancel(true);
                    }
                };
        return new RaidSynthesisTask(planFuture, cancelAction);
    }

    public static CompletableFuture<RaidBuildPlan> synthesizeAsync(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            int floorY,
            int interiorHeight,
            long seed,
            List<RaidBuildBounds> previousRegions,
            int worldMinY,
            int worldMaxY,
            ExecutorService executor,
            int workerThreads) {
        return synthesizeAsync(
                width,
                depth,
                floorCount,
                minRoomSize,
                maxRoomSize,
                floorSeparationX,
                floorY,
                interiorHeight,
                seed,
                previousRegions,
                worldMinY,
                worldMaxY,
                true,
                DEFAULT_MAX_MOBS_PER_FLOOR,
                executor,
                workerThreads);
    }

    public static CompletableFuture<RaidBuildPlan> synthesizeAsync(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            int floorY,
            int interiorHeight,
            long seed,
            List<RaidBuildBounds> previousRegions,
            int worldMinY,
            int worldMaxY,
            boolean secondaryExtract,
            int maxPerFloor,
            ExecutorService executor,
            int workerThreads) {
        return startAsync(
                        width,
                        depth,
                        floorCount,
                        minRoomSize,
                        maxRoomSize,
                        floorSeparationX,
                        floorY,
                        interiorHeight,
                        seed,
                        previousRegions,
                        worldMinY,
                        worldMaxY,
                        secondaryExtract,
                        maxPerFloor,
                        executor,
                        workerThreads,
                        () -> false)
                .planFuture();
    }

    /** Tier-aware async synthesis (B-230); see {@link #startAsync} tier overload. */
    public static CompletableFuture<RaidBuildPlan> synthesizeAsync(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            int floorY,
            int interiorHeight,
            long seed,
            List<RaidBuildBounds> previousRegions,
            int worldMinY,
            int worldMaxY,
            boolean secondaryExtract,
            int maxPerFloor,
            RaidTier tier,
            ExecutorService executor,
            int workerThreads) {
        return startAsync(
                        width,
                        depth,
                        floorCount,
                        minRoomSize,
                        maxRoomSize,
                        floorSeparationX,
                        floorY,
                        interiorHeight,
                        seed,
                        previousRegions,
                        worldMinY,
                        worldMaxY,
                        secondaryExtract,
                        maxPerFloor,
                        tier,
                        executor,
                        workerThreads,
                        () -> false)
                .planFuture();
    }

    public static RaidBuildPlan synthesize(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            int floorY,
            int interiorHeight,
            long seed,
            List<RaidBuildBounds> previousRegions,
            int worldMinY,
            int worldMaxY,
            boolean secondaryExtract,
            int maxPerFloor,
            int workerThreads) {
        int effectiveWorkers = Math.max(1, workerThreads);
        ExecutorService executor = Executors.newFixedThreadPool(effectiveWorkers);
        try {
            return synthesizeAsync(
                            width,
                            depth,
                            floorCount,
                            minRoomSize,
                            maxRoomSize,
                            floorSeparationX,
                            floorY,
                            interiorHeight,
                            seed,
                            previousRegions,
                            worldMinY,
                            worldMaxY,
                            secondaryExtract,
                            maxPerFloor,
                            executor,
                            effectiveWorkers)
                    .join();
        } finally {
            executor.shutdownNow();
        }
    }

    /** Tier-aware synchronous synthesis (B-230); see {@link #startAsync} tier overload. */
    public static RaidBuildPlan synthesize(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            int floorY,
            int interiorHeight,
            long seed,
            List<RaidBuildBounds> previousRegions,
            int worldMinY,
            int worldMaxY,
            boolean secondaryExtract,
            int maxPerFloor,
            int workerThreads,
            RaidTier tier) {
        int effectiveWorkers = Math.max(1, workerThreads);
        ExecutorService executor = Executors.newFixedThreadPool(effectiveWorkers);
        try {
            return synthesizeAsync(
                            width,
                            depth,
                            floorCount,
                            minRoomSize,
                            maxRoomSize,
                            floorSeparationX,
                            floorY,
                            interiorHeight,
                            seed,
                            previousRegions,
                            worldMinY,
                            worldMaxY,
                            secondaryExtract,
                            maxPerFloor,
                            tier,
                            executor,
                            effectiveWorkers)
                    .join();
        } finally {
            executor.shutdownNow();
        }
    }

    public static RaidBuildPlan synthesize(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            int floorY,
            int interiorHeight,
            long seed,
            List<RaidBuildBounds> previousRegions,
            int worldMinY,
            int worldMaxY,
            int workerThreads) {
        return synthesize(
                width,
                depth,
                floorCount,
                minRoomSize,
                maxRoomSize,
                floorSeparationX,
                floorY,
                interiorHeight,
                seed,
                previousRegions,
                worldMinY,
                worldMaxY,
                true,
                DEFAULT_MAX_MOBS_PER_FLOOR,
                workerThreads);
    }

    public static RaidBuildPlan synthesize(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            int floorY,
            int interiorHeight,
            long seed,
            List<RaidBuildBounds> previousRegions,
            int maxPerFloor,
            int workerThreads) {
        return synthesize(
                width,
                depth,
                floorCount,
                minRoomSize,
                maxRoomSize,
                floorSeparationX,
                floorY,
                interiorHeight,
                seed,
                previousRegions,
                DEFAULT_WORLD_MIN_Y,
                DEFAULT_WORLD_MAX_Y,
                true,
                maxPerFloor,
                workerThreads);
    }

    public static RaidBuildPlan synthesize(
            int width,
            int depth,
            int floorCount,
            int minRoomSize,
            int maxRoomSize,
            int floorSeparationX,
            int floorY,
            int interiorHeight,
            long seed,
            List<RaidBuildBounds> previousRegions,
            int workerThreads) {
        return synthesize(
                width,
                depth,
                floorCount,
                minRoomSize,
                maxRoomSize,
                floorSeparationX,
                floorY,
                interiorHeight,
                seed,
                previousRegions,
                DEFAULT_WORLD_MIN_Y,
                DEFAULT_WORLD_MAX_Y,
                true,
                DEFAULT_MAX_MOBS_PER_FLOOR,
                workerThreads);
    }

    public static CompletableFuture<RaidBuildPlan> synthesizeAsync(
            int width,
            int depth,
            int moduleSize,
            int floorY,
            int interiorHeight,
            long seed,
            RaidBuildBounds previousBounds,
            ExecutorService executor,
            int workerThreads) {
        return synthesizeAsync(
                width,
                depth,
                moduleSize,
                floorY,
                interiorHeight,
                seed,
                previousBounds,
                DEFAULT_WORLD_MIN_Y,
                DEFAULT_WORLD_MAX_Y,
                executor,
                workerThreads);
    }

    public static CompletableFuture<RaidBuildPlan> synthesizeAsync(
            int width,
            int depth,
            int moduleSize,
            int floorY,
            int interiorHeight,
            long seed,
            RaidBuildBounds previousBounds,
            int worldMinY,
            int worldMaxY,
            ExecutorService executor,
            int workerThreads) {
        return startAsync(
                        width,
                        depth,
                        moduleSize,
                        floorY,
                        interiorHeight,
                        seed,
                        previousBounds,
                        worldMinY,
                        worldMaxY,
                        executor,
                        workerThreads,
                        () -> false)
                .planFuture();
    }

    public static RaidBuildPlan synthesize(
            int width,
            int depth,
            int moduleSize,
            int floorY,
            int interiorHeight,
            long seed,
            RaidBuildBounds previousBounds,
            ExecutorService executor,
            int workerThreads) {
        return synthesizeAsync(
                        width,
                        depth,
                        moduleSize,
                        floorY,
                        interiorHeight,
                        seed,
                        previousBounds,
                        executor,
                        workerThreads)
                .join();
    }

    public static RaidBuildPlan synthesize(
            int width,
            int depth,
            int moduleSize,
            int floorY,
            int interiorHeight,
            long seed,
            RaidBuildBounds previousBounds,
            int worldMinY,
            int worldMaxY,
            ExecutorService executor,
            int workerThreads) {
        return synthesizeAsync(
                        width,
                        depth,
                        moduleSize,
                        floorY,
                        interiorHeight,
                        seed,
                        previousBounds,
                        worldMinY,
                        worldMaxY,
                        executor,
                        workerThreads)
                .join();
    }

    public static RaidBuildPlan synthesize(
            int width,
            int depth,
            int moduleSize,
            int floorY,
            int interiorHeight,
            long seed,
            RaidBuildBounds previousBounds,
            int workerThreads) {
        return synthesize(
                width,
                depth,
                moduleSize,
                floorY,
                interiorHeight,
                seed,
                previousBounds,
                DEFAULT_WORLD_MIN_Y,
                DEFAULT_WORLD_MAX_Y,
                workerThreads);
    }

    public static RaidBuildPlan synthesize(
            int width,
            int depth,
            int moduleSize,
            int floorY,
            int interiorHeight,
            long seed,
            RaidBuildBounds previousBounds,
            int worldMinY,
            int worldMaxY,
            int workerThreads) {
        int effectiveWorkers = Math.max(1, workerThreads);
        ExecutorService executor = Executors.newFixedThreadPool(effectiveWorkers);
        try {
            return synthesize(
                    width,
                    depth,
                    moduleSize,
                    floorY,
                    interiorHeight,
                    seed,
                    previousBounds,
                    worldMinY,
                    worldMaxY,
                    executor,
                    effectiveWorkers);
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * Applies the {@code max-per-floor} mob cap with B-230 fair allocation.
     *
     * <p>Per floor: Stage 1 keeps the Patrol P1-05 elite reserve — mandatory Elites
     * ({@code slotIndex == 0} and {@code archetype.elite()}) inside
     * {@link RaidLootTier#TIER_4_ELITE_VAULT} rooms in ascending {@code (cellZ, cellX)} order up
     * to {@code min(cap, 2)}. Stage 2 then fills the remaining budget by deterministic
     * round-robin over cells: cell order is shuffled by a seed-derived {@link java.util.Random}
     * derived from {@code layout.seed()} (see the seed overload), the first cycle serves only
     * cells not already covered by the elite reserve, each visited cell contributes
     * its next unchosen spec in slot order, and cycles repeat until the cap is filled or all
     * candidates are exhausted. This replaces the old canonical-order truncation (which
     * systematically starved south-east cells): with the same seed the result is identical
     * regardless of input order, and when the remaining budget can cover every candidate cell
     * each cell receives at least one spec before any cell receives its second. Returned specs
     * are in canonical {@code (floor, cellZ, cellX, slotIndex)} order.
     */
    public static List<RaidMobSpec> applyPerFloorMobCap(
            RaidLayout layout, List<RaidMobSpec> planned, int maxPerFloor) {
        Objects.requireNonNull(layout, "layout");
        return applyPerFloorMobCap(layout, planned, maxPerFloor, layout.seed());
    }

    /**
     * Seed-explicit variant of {@link #applyPerFloorMobCap(RaidLayout, List, int)} (B-230):
     * {@code distributionSeed} drives the per-floor round-robin cell shuffle. Production
     * synthesis delegates with {@code layout.seed()}, so a layout is reproducible end to end.
     */
    public static List<RaidMobSpec> applyPerFloorMobCap(
            RaidLayout layout, List<RaidMobSpec> planned, int maxPerFloor, long distributionSeed) {
        Objects.requireNonNull(layout, "layout");
        int cap = clampMaxMobsPerFloor(maxPerFloor);
        if (cap <= 0 || planned == null || planned.isEmpty()) {
            return List.of();
        }
        Comparator<RaidMobSpec> canonicalOrder =
                Comparator.comparingInt(RaidMobSpec::floor)
                        .thenComparingInt(RaidMobSpec::cellZ)
                        .thenComparingInt(RaidMobSpec::cellX)
                        .thenComparingInt(RaidMobSpec::slotIndex);
        TreeMap<Integer, List<RaidMobSpec>> byFloor = new TreeMap<>();
        for (RaidMobSpec spec : planned) {
            Objects.requireNonNull(spec, "mobSpec");
            byFloor.computeIfAbsent(spec.floor(), ignored -> new ArrayList<>()).add(spec);
        }

        List<RaidMobSpec> kept = new ArrayList<>();
        for (Map.Entry<Integer, List<RaidMobSpec>> floorEntry : byFloor.entrySet()) {
            int floor = floorEntry.getKey();
            List<RaidMobSpec> floorCandidates = floorEntry.getValue();
            floorCandidates.sort(canonicalOrder);
            int count = floorCandidates.size();
            boolean[] chosen = new boolean[count];
            int selectedCount = 0;
            int elitesReserved = 0;

            int eliteReserveLimit = Math.min(cap, MAX_RESERVED_ELITES_PER_FLOOR);
            for (int i = 0; i < count && elitesReserved < eliteReserveLimit; i++) {
                RaidMobSpec spec = floorCandidates.get(i);
                if (spec.slotIndex() == 0
                        && spec.archetype().elite()
                        && isEliteVaultCell(layout, spec.floor(), spec.cellX(), spec.cellZ())) {
                    chosen[i] = true;
                    selectedCount++;
                    elitesReserved++;
                }
            }

            // B-230 Stage 2: seeded round-robin over cells instead of canonical truncation.
            // Group candidate indices by cell (canonical cell order first), shuffle the cell
            // order deterministically from the distribution seed, then take at most one new
            // spec per cell per cycle so every candidate cell is served before any cell is
            // served twice (when the budget allows).
            java.util.LinkedHashMap<Long, List<Integer>> indicesByCell =
                    new java.util.LinkedHashMap<>();
            for (int i = 0; i < count; i++) {
                RaidMobSpec spec = floorCandidates.get(i);
                long cellKey =
                        (((long) spec.cellX()) << 32) | (spec.cellZ() & 0xFFFF_FFFFL);
                indicesByCell.computeIfAbsent(cellKey, ignored -> new ArrayList<>()).add(i);
            }
            List<List<Integer>> cellsInOrder = new ArrayList<>(indicesByCell.values());
            long floorSeed =
                    distributionSeed
                            ^ (floor * 0x9E3779B97F4A7C15L)
                            ^ 0x52_41_4D_4F_42_31_30L;
            floorSeed ^= floorSeed >>> 33;
            floorSeed *= 0xFF51AFD7ED558CCDL;
            floorSeed ^= floorSeed >>> 33;
            java.util.Collections.shuffle(cellsInOrder, new java.util.Random(floorSeed));
            int[] cursorByCell = new int[cellsInOrder.size()];

            // B-230 patrol P2: the first Stage-2 cycle prioritizes cells with no chosen spec
            // yet. Cells already covered by the Stage-1 elite reserve are deferred to the
            // regular cycles below, so with cap == candidate cell count every candidate
            // cell receives a spec instead of an elite cell's escort starving a plain cell.
            boolean[] cellHasReserved = new boolean[cellsInOrder.size()];
            for (int c = 0; c < cellsInOrder.size(); c++) {
                for (int index : cellsInOrder.get(c)) {
                    if (chosen[index]) {
                        cellHasReserved[c] = true;
                        break;
                    }
                }
            }
            for (int c = 0; c < cellsInOrder.size() && selectedCount < cap; c++) {
                if (cellHasReserved[c]) {
                    continue;
                }
                List<Integer> cellIndices = cellsInOrder.get(c);
                int cursor = cursorByCell[c];
                while (cursor < cellIndices.size() && chosen[cellIndices.get(cursor)]) {
                    cursor++;
                }
                if (cursor < cellIndices.size()) {
                    chosen[cellIndices.get(cursor)] = true;
                    cursor++;
                    selectedCount++;
                }
                cursorByCell[c] = cursor;
            }

            while (selectedCount < cap) {
                boolean progressed = false;
                for (int c = 0; c < cellsInOrder.size() && selectedCount < cap; c++) {
                    List<Integer> cellIndices = cellsInOrder.get(c);
                    int cursor = cursorByCell[c];
                    while (cursor < cellIndices.size() && chosen[cellIndices.get(cursor)]) {
                        cursor++;
                    }
                    if (cursor < cellIndices.size()) {
                        chosen[cellIndices.get(cursor)] = true;
                        cursor++;
                        selectedCount++;
                        progressed = true;
                    }
                    cursorByCell[c] = cursor;
                }
                if (!progressed) {
                    break;
                }
            }

            for (int i = 0; i < count; i++) {
                if (chosen[i]) {
                    kept.add(floorCandidates.get(i));
                }
            }
        }
        return List.copyOf(kept);
    }

    private static boolean isEliteVaultCell(
            RaidLayout layout, int floor, int cellX, int cellZ) {
        RaidCell cell = layout.cellAt(floor, cellX, cellZ);
        if (cell == null || cell.templateId() == null) {
            return false;
        }
        RaidRoomTemplate template = RaidRoomCatalog.byId(cell.templateId());
        return template != null && template.lootTier() == RaidLootTier.TIER_4_ELITE_VAULT;
    }

    private static void checkAbort(BooleanSupplier checkCancelled) {
        if (checkCancelled.getAsBoolean()) {
            throw new CancellationException("Raid synthesis cancelled");
        }
    }

    private static CellSynthesis synthesizeCell(
            RaidLayout layout,
            RaidCell cell,
            int floorY,
            int interiorHeight,
            long seed,
            boolean legacySingleFloor,
            BooleanSupplier checkCancelled) {
        checkAbort(checkCancelled);
        int cellStride = layout.cellStride();
        int originX =
                RaidCoordinates.slotOriginX(
                        cell.floor(), cell.x(), cellStride, layout.floorSeparationX());
        int originZ = RaidCoordinates.slotOriginZ(cell.z(), cellStride);

        int effectiveInteriorHeight =
                RaidRoomHeight.interiorHeightForCell(
                        layout, cell, interiorHeight, legacySingleFloor);
        if (!legacySingleFloor && cell.templateId() != null) {
            RaidRoomTemplate template = RaidRoomCatalog.requireById(cell.templateId());
            if (cell.theme() != null && cell.theme() != template.theme()) {
                throw new IllegalStateException(
                        "Cell theme mismatch for " + cell + " vs template " + template.id());
            }
            RaidRoomSize roomSize = layout.roomSize(cell);
            RaidRoomTemplate.SynthesisResult result =
                    template.synthesize(
                            cell,
                            cellStride,
                            roomSize.width(),
                            roomSize.depth(),
                            originX,
                            floorY,
                            originZ,
                            effectiveInteriorHeight,
                            layout.connections(cell),
                            seed,
                            checkCancelled);
            return new CellSynthesis(result.edits(), result.chests(), result.mobs(), template.id());
        }

        int ySpan = interiorHeight + 2;
        Material[] grid = new Material[ySpan * cellStride * cellStride];
        Arrays.fill(grid, Material.AIR);

        RaidRoomSize roomSize = layout.roomSize(cell);
        int roomW = legacySingleFloor ? cellStride : roomSize.width();
        int roomD = legacySingleFloor ? cellStride : roomSize.depth();
        int rx0 = (cellStride - roomW) / 2;
        int rx1 = rx0 + roomW - 1;
        int rz0 = (cellStride - roomD) / 2;
        int rz1 = rz0 + roomD - 1;
        int mid = cellStride / 2;

        // 1. Room body: floor (ly = 0), ceiling (ly = interiorHeight + 1), perimeter walls, interior AIR
        for (int lx = rx0; lx <= rx1; lx++) {
            for (int lz = rz0; lz <= rz1; lz++) {
                setLocal(grid, cellStride, lx, 0, lz, Material.DEEPSLATE_TILES);
                setLocal(
                        grid,
                        cellStride,
                        lx,
                        interiorHeight + 1,
                        lz,
                        Material.POLISHED_DEEPSLATE);
            }
        }
        for (int ly = 1; ly <= interiorHeight; ly++) {
            checkAbort(checkCancelled);
            for (int lx = rx0; lx <= rx1; lx++) {
                setLocal(grid, cellStride, lx, ly, rz0, Material.STONE_BRICKS);
                setLocal(grid, cellStride, lx, ly, rz1, Material.STONE_BRICKS);
            }
            for (int lz = rz0; lz <= rz1; lz++) {
                setLocal(grid, cellStride, rx0, ly, lz, Material.STONE_BRICKS);
                setLocal(grid, cellStride, rx1, ly, lz, Material.STONE_BRICKS);
            }
        }

        // 2. Width-5 corridor stubs (3x3 interior passage + lintel) connecting to slot boundary
        int doorTop = Math.min(3, interiorHeight);
        for (RaidDirection direction : layout.connections(cell)) {
            switch (direction) {
                case NORTH -> carveZStub(
                        grid, cellStride, interiorHeight, doorTop, mid, 0, rz0);
                case SOUTH -> carveZStub(
                        grid, cellStride, interiorHeight, doorTop, mid, rz1, cellStride - 1);
                case WEST -> carveXStub(
                        grid, cellStride, interiorHeight, doorTop, mid, 0, rx0);
                case EAST -> carveXStub(
                        grid, cellStride, interiorHeight, doorTop, mid, rx1, cellStride - 1);
            }
        }

        // 3. Ceiling corner lanterns (plus center lantern for wide rooms >= 16)
        for (int lx : new int[] {rx0 + 2, rx1 - 2}) {
            for (int lz : new int[] {rz0 + 2, rz1 - 2}) {
                setLocal(grid, cellStride, lx, interiorHeight, lz, Material.SEA_LANTERN);
            }
        }
        if (!legacySingleFloor && (roomW >= 16 || roomD >= 16)) {
            setLocal(grid, cellStride, mid, interiorHeight, mid, Material.SEA_LANTERN);
        }

        // 4. Room type gimmicks
        List<RaidChestSpec> chests = List.of();
        RaidModuleType type = layout.type(cell);
        if (type == RaidModuleType.EXIT) {
            setLocal(grid, cellStride, mid, 1, mid, Material.LODESTONE);
            if (legacySingleFloor) {
                setLocal(grid, cellStride, mid, 2, mid, Material.SEA_LANTERN);
            } else {
                setLocal(grid, cellStride, mid - 1, 0, mid, Material.SEA_LANTERN);
                setLocal(grid, cellStride, mid + 1, 0, mid, Material.SEA_LANTERN);
                setLocal(grid, cellStride, mid, 0, mid - 1, Material.SEA_LANTERN);
                setLocal(grid, cellStride, mid, 0, mid + 1, Material.SEA_LANTERN);
                setLocal(grid, cellStride, mid, interiorHeight + 1, mid, Material.SEA_LANTERN);
                setLocal(grid, cellStride, mid, 2, mid, Material.AIR);
                setLocal(grid, cellStride, mid, 3, mid, Material.AIR);
                setLocal(grid, cellStride, mid, interiorHeight, mid, Material.AIR);
            }
        } else if (type == RaidModuleType.SECONDARY_EXIT) {
            setLocal(grid, cellStride, mid, 1, mid, Material.LODESTONE);
            setLocal(grid, cellStride, mid - 1, 0, mid, Material.EMERALD_BLOCK);
            setLocal(grid, cellStride, mid + 1, 0, mid, Material.EMERALD_BLOCK);
            setLocal(grid, cellStride, mid, 0, mid - 1, Material.EMERALD_BLOCK);
            setLocal(grid, cellStride, mid, 0, mid + 1, Material.EMERALD_BLOCK);
            setLocal(grid, cellStride, mid, interiorHeight + 1, mid, Material.EMERALD_BLOCK);
            setLocal(grid, cellStride, mid, 2, mid, Material.AIR);
            setLocal(grid, cellStride, mid, 3, mid, Material.AIR);
            setLocal(grid, cellStride, mid, interiorHeight, mid, Material.AIR);
        } else if (type == RaidModuleType.ELEVATOR) {
            setLocal(grid, cellStride, mid, 0, mid, Material.COPPER_BLOCK);
            setLocal(grid, cellStride, mid - 1, 0, mid, Material.SEA_LANTERN);
            setLocal(grid, cellStride, mid + 1, 0, mid, Material.SEA_LANTERN);
            setLocal(grid, cellStride, mid, 0, mid - 1, Material.SEA_LANTERN);
            setLocal(grid, cellStride, mid, 0, mid + 1, Material.SEA_LANTERN);
            setLocal(grid, cellStride, mid, 1, mid, Material.POLISHED_BLACKSTONE_BUTTON);
        } else if (type == RaidModuleType.LOOT) {
            int firstX = legacySingleFloor ? cellStride / 4 : rx0 + 2;
            int firstZ = legacySingleFloor ? cellStride / 4 : rz0 + 2;
            int secondX = legacySingleFloor ? cellStride * 3 / 4 : rx1 - 2;
            int secondZ = legacySingleFloor ? cellStride * 3 / 4 : rz1 - 2;
            setLocal(grid, cellStride, firstX, 1, firstZ, Material.AIR);
            setLocal(grid, cellStride, secondX, 1, secondZ, Material.AIR);
            chests =
                    List.of(
                            new RaidChestSpec(
                                    originX + firstX,
                                    floorY + 1,
                                    originZ + firstZ,
                                    lootSeed(seed, cell, 0),
                                    cell,
                                    0),
                            new RaidChestSpec(
                                    originX + secondX,
                                    floorY + 1,
                                    originZ + secondZ,
                                    lootSeed(seed, cell, 1),
                                    cell,
                                    1));
        }

        List<RaidBlockEdit> edits = new ArrayList<>(grid.length);
        for (int ly = 0; ly < ySpan; ly++) {
            checkAbort(checkCancelled);
            int worldY = floorY + ly;
            for (int lx = 0; lx < cellStride; lx++) {
                int worldX = originX + lx;
                for (int lz = 0; lz < cellStride; lz++) {
                    Material material = grid[(ly * cellStride + lx) * cellStride + lz];
                    edits.add(new RaidBlockEdit(worldX, worldY, originZ + lz, material));
                }
            }
        }
        checkAbort(checkCancelled);
        return new CellSynthesis(edits, chests, List.of(), null);
    }

    private static void carveZStub(
            Material[] grid,
            int stride,
            int interiorHeight,
            int doorTop,
            int mid,
            int zStart,
            int zEnd) {
        for (int lz = zStart; lz <= zEnd; lz++) {
            for (int offset = -2; offset <= 2; offset++) {
                int lx = mid + offset;
                setLocal(grid, stride, lx, 0, lz, Material.DEEPSLATE_TILES);
                setLocal(grid, stride, lx, interiorHeight + 1, lz, Material.POLISHED_DEEPSLATE);
                boolean sideWall = offset == -2 || offset == 2;
                for (int ly = 1; ly <= interiorHeight; ly++) {
                    Material wallOrAir =
                            sideWall || ly > doorTop ? Material.STONE_BRICKS : Material.AIR;
                    setLocal(grid, stride, lx, ly, lz, wallOrAir);
                }
            }
        }
    }

    private static void carveXStub(
            Material[] grid,
            int stride,
            int interiorHeight,
            int doorTop,
            int mid,
            int xStart,
            int xEnd) {
        for (int lx = xStart; lx <= xEnd; lx++) {
            for (int offset = -2; offset <= 2; offset++) {
                int lz = mid + offset;
                setLocal(grid, stride, lx, 0, lz, Material.DEEPSLATE_TILES);
                setLocal(grid, stride, lx, interiorHeight + 1, lz, Material.POLISHED_DEEPSLATE);
                boolean sideWall = offset == -2 || offset == 2;
                for (int ly = 1; ly <= interiorHeight; ly++) {
                    Material wallOrAir =
                            sideWall || ly > doorTop ? Material.STONE_BRICKS : Material.AIR;
                    setLocal(grid, stride, lx, ly, lz, wallOrAir);
                }
            }
        }
    }

    private static void setLocal(
            Material[] grid, int size, int lx, int ly, int lz, Material material) {
        grid[(ly * size + lx) * size + lz] = material;
    }

    private static long lootSeed(long seed, RaidCell cell, int index) {
        return seed
                ^ (cell.floor() * 918_155_313_137L)
                ^ (cell.x() * 341_873_128_712L)
                ^ (cell.z() * 132_897_987_541L)
                ^ (index * 2_654_435_761L);
    }

    private static RaidBuildPlan mergePlan(
            LayoutResult layoutResult,
            List<CompletableFuture<CellSynthesis>> cellFutures,
            int floorY,
            int interiorHeight,
            List<RaidBuildBounds> previousRegions,
            int worldMinY,
            int worldMaxY,
            int workerThreads,
            long synthStart,
            boolean legacySingleFloor,
            int maxPerFloor,
            BooleanSupplier checkCancelled) {
        checkAbort(checkCancelled);
        RaidLayout layout = layoutResult.layout();
        int cellStride = layout.cellStride();
        int floorCount = layout.floorCount();

        int floorMaxHeight =
                legacySingleFloor
                        ? interiorHeight
                        : Math.max(interiorHeight, RaidRoomHeight.MAX_INTERIOR_HEIGHT);
        List<RaidBuildBounds> moduleRegions = new ArrayList<>(floorCount);
        List<RaidBuildBounds> floorClearRegions = new ArrayList<>(floorCount);
        for (int floor = 0; floor < floorCount; floor++) {
            int originX = layout.floorOriginX(floor);
            moduleRegions.add(
                    RaidBuildBounds.forFloor(
                            originX,
                            layout.width(),
                            layout.depth(),
                            cellStride,
                            floorY,
                            floorMaxHeight));
            floorClearRegions.add(
                    RaidBuildBounds.floorClearBounds(
                            originX,
                            layout.width(),
                            layout.depth(),
                            cellStride,
                            floorY,
                            floorMaxHeight,
                            worldMinY,
                            worldMaxY));
        }

        List<RaidBuildBounds> clearRegions;
        if (legacySingleFloor) {
            RaidBuildBounds singleModule = moduleRegions.get(0);
            RaidBuildBounds baseClear = singleModule.union(floorClearRegions.get(0));
            RaidBuildBounds combined = baseClear;
            for (RaidBuildBounds prev : previousRegions) {
                combined = combined.union(prev);
            }
            clearRegions = List.of(combined);
        } else {
            List<RaidBuildBounds> raw =
                    new ArrayList<>(floorClearRegions.size() + previousRegions.size());
            raw.addAll(floorClearRegions);
            raw.addAll(previousRegions);
            clearRegions = mergeOverlappingRegions(raw);
        }

        RaidBuildBounds moduleBounds = RaidBuildBounds.unionAll(moduleRegions);
        RaidBuildBounds clearBounds = RaidBuildBounds.unionAll(clearRegions);

        int perCellEdits = cellStride * cellStride * (interiorHeight + 2);
        List<RaidBlockEdit> edits = new ArrayList<>(cellFutures.size() * perCellEdits);
        List<RaidChestSpec> chests = new ArrayList<>();
        List<RaidMobSpec> rawMobs = new ArrayList<>();
        Set<String> uniqueTemplateIds = new TreeSet<>();
        for (CompletableFuture<CellSynthesis> future : cellFutures) {
            checkAbort(checkCancelled);
            CellSynthesis synthesis = future.join();
            edits.addAll(synthesis.edits());
            chests.addAll(synthesis.chests());
            rawMobs.addAll(synthesis.mobs());
            if (synthesis.templateId() != null) {
                uniqueTemplateIds.add(synthesis.templateId());
            }
        }

        List<RaidBuildBounds> emittedCellBounds;
        if (legacySingleFloor) {
            emittedCellBounds = moduleRegions;
        } else {
            emittedCellBounds = new ArrayList<>(layout.cells().size());
            int sepX = layout.floorSeparationX();
            for (RaidCell cell : layout.cells()) {
                int cellHeight =
                        RaidRoomHeight.interiorHeightForCell(
                                layout, cell, interiorHeight, false);
                int ox = RaidCoordinates.slotOriginX(cell.floor(), cell.x(), cellStride, sepX);
                int oz = RaidCoordinates.slotOriginZ(cell.z(), cellStride);
                emittedCellBounds.add(
                        new RaidBuildBounds(
                                ox,
                                ox + cellStride - 1,
                                floorY,
                                floorY + cellHeight + 1,
                                oz,
                                oz + cellStride - 1));
            }
        }
        appendSparseClearEdits(edits, clearRegions, emittedCellBounds, checkCancelled);

        List<RaidElevatorLinkSpec> elevatorLinks = buildElevatorLinks(layout, floorY);
        List<RaidExtractPoint> extractPoints =
                legacySingleFloor ? List.of() : buildExtractPoints(layout, floorY);
        List<RaidMobSpec> mobSpawns =
                legacySingleFloor
                        ? List.of()
                        : applyPerFloorMobCap(layout, rawMobs, maxPerFloor);
        RaidCell bossArenaCell = legacySingleFloor ? null : layout.bossArenaCell();
        RaidBossSpawn bossSpawn =
                bossArenaCell == null
                        ? null
                        : new RaidBossSpawn(
                                bossArenaCell.floor(),
                                RaidCoordinates.detectorX(
                                        bossArenaCell, cellStride, layout.floorSeparationX()),
                                RaidCoordinates.detectorY(floorY),
                                RaidCoordinates.detectorZ(bossArenaCell, cellStride),
                                bossArenaCell);

        checkAbort(checkCancelled);
        long synthNanos = System.nanoTime() - synthStart;
        return new RaidBuildPlan(
                layout,
                moduleBounds,
                clearBounds,
                moduleRegions,
                floorClearRegions,
                clearRegions,
                edits,
                chests,
                elevatorLinks,
                extractPoints,
                mobSpawns,
                uniqueTemplateIds,
                bossArenaCell,
                bossSpawn,
                workerThreads,
                layoutResult.layoutNanos(),
                synthNanos);
    }

    private static List<RaidExtractPoint> buildExtractPoints(RaidLayout layout, int floorY) {
        int stride = layout.cellStride();
        int sepX = layout.floorSeparationX();
        int y = RaidCoordinates.detectorY(floorY);
        List<RaidExtractPoint> points = new ArrayList<>(2);
        RaidCell exit = layout.exit();
        points.add(
                new RaidExtractPoint(
                        RaidExtractPoint.PRIMARY_ID,
                        exit.floor(),
                        RaidCoordinates.detectorX(exit, stride, sepX),
                        y,
                        RaidCoordinates.detectorZ(exit, stride),
                        exit));
        RaidCell secondary = layout.secondaryExit();
        if (secondary != null) {
            points.add(
                    new RaidExtractPoint(
                            RaidExtractPoint.SECONDARY_ID,
                            secondary.floor(),
                            RaidCoordinates.detectorX(secondary, stride, sepX),
                            y,
                            RaidCoordinates.detectorZ(secondary, stride),
                            secondary));
        }
        return List.copyOf(points);
    }

    private static List<RaidBuildBounds> mergeOverlappingRegions(List<RaidBuildBounds> input) {
        List<RaidBuildBounds> merged = new ArrayList<>(input.size());
        for (RaidBuildBounds candidate : input) {
            if (candidate == null) {
                continue;
            }
            RaidBuildBounds current = candidate;
            boolean changed = true;
            while (changed) {
                changed = false;
                for (int i = 0; i < merged.size(); i++) {
                    RaidBuildBounds existing = merged.get(i);
                    if (current.intersects(existing)) {
                        current = current.union(existing);
                        merged.remove(i);
                        changed = true;
                        break;
                    }
                }
            }
            merged.add(current);
        }
        merged.sort(
                Comparator.comparingInt(RaidBuildBounds::minX)
                        .thenComparingInt(RaidBuildBounds::minZ)
                        .thenComparingInt(RaidBuildBounds::minY));
        return List.copyOf(merged);
    }

    private static void appendSparseClearEdits(
            List<RaidBlockEdit> edits,
            List<RaidBuildBounds> clearRegions,
            List<RaidBuildBounds> moduleRegions,
            BooleanSupplier checkCancelled) {
        Set<ChunkCoord> chunkSet = new HashSet<>();
        for (RaidBuildBounds region : clearRegions) {
            int minCx = Math.floorDiv(region.minX(), 16);
            int maxCx = Math.floorDiv(region.maxX(), 16);
            int minCz = Math.floorDiv(region.minZ(), 16);
            int maxCz = Math.floorDiv(region.maxZ(), 16);
            for (int cx = minCx; cx <= maxCx; cx++) {
                for (int cz = minCz; cz <= maxCz; cz++) {
                    chunkSet.add(new ChunkCoord(cx, cz));
                }
            }
        }
        List<ChunkCoord> sortedChunks = new ArrayList<>(chunkSet);
        sortedChunks.sort(Comparator.comparingInt(ChunkCoord::cx).thenComparingInt(ChunkCoord::cz));

        List<RaidBuildBounds> chunkClearBoxes = new ArrayList<>(clearRegions.size());
        for (ChunkCoord chunk : sortedChunks) {
            checkAbort(checkCancelled);
            int cxStart = chunk.cx() * 16;
            int cxEnd = cxStart + 15;
            int czStart = chunk.cz() * 16;
            int czEnd = czStart + 15;
            chunkClearBoxes.clear();
            int minY = Integer.MAX_VALUE;
            int maxY = Integer.MIN_VALUE;
            int minX = cxEnd;
            int maxX = cxStart;
            int minZ = czEnd;
            int maxZ = czStart;
            for (RaidBuildBounds region : clearRegions) {
                if (region.maxX() >= cxStart
                        && region.minX() <= cxEnd
                        && region.maxZ() >= czStart
                        && region.minZ() <= czEnd) {
                    chunkClearBoxes.add(region);
                    minY = Math.min(minY, region.minY());
                    maxY = Math.max(maxY, region.maxY());
                    minX = Math.min(minX, Math.max(cxStart, region.minX()));
                    maxX = Math.max(maxX, Math.min(cxEnd, region.maxX()));
                    minZ = Math.min(minZ, Math.max(czStart, region.minZ()));
                    maxZ = Math.max(maxZ, Math.min(czEnd, region.maxZ()));
                }
            }
            if (chunkClearBoxes.isEmpty()) {
                continue;
            }
            for (int y = minY; y <= maxY; y++) {
                checkAbort(checkCancelled);
                for (int x = minX; x <= maxX; x++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        if (containsAny(chunkClearBoxes, x, y, z)
                                && !containsAny(moduleRegions, x, y, z)) {
                            edits.add(new RaidBlockEdit(x, y, z, Material.AIR));
                        }
                    }
                }
            }
        }
    }

    private static boolean containsAny(
            List<RaidBuildBounds> regions, int x, int y, int z) {
        for (int i = 0; i < regions.size(); i++) {
            if (regions.get(i).contains(x, y, z)) {
                return true;
            }
        }
        return false;
    }

    private static List<RaidElevatorLinkSpec> buildElevatorLinks(RaidLayout layout, int floorY) {
        List<RaidCell> elevatorCells = layout.elevatorCells();
        if (elevatorCells.size() < 2) {
            return List.of();
        }
        List<RaidCell> ordered = new ArrayList<>(elevatorCells);
        ordered.sort(Comparator.comparingInt(RaidCell::floor));
        int stride = layout.cellStride();
        int sepX = layout.floorSeparationX();
        int sensorY = RaidCoordinates.detectorY(floorY);
        List<RaidElevatorLinkSpec> links = new ArrayList<>(ordered.size() - 1);
        for (int i = 0; i < ordered.size() - 1; i++) {
            RaidCell lower = ordered.get(i);
            RaidCell upper = ordered.get(i + 1);
            if (upper.floor() != lower.floor() + 1) {
                continue;
            }
            int lowerX = RaidCoordinates.detectorX(lower, stride, sepX);
            int lowerZ = RaidCoordinates.detectorZ(lower, stride);
            int upperX = RaidCoordinates.detectorX(upper, stride, sepX);
            int upperZ = RaidCoordinates.detectorZ(upper, stride);
            links.add(
                    new RaidElevatorLinkSpec(
                            lower.floor(),
                            lowerX,
                            sensorY,
                            lowerZ,
                            upper.floor(),
                            upperX,
                            sensorY,
                            upperZ));
        }
        return List.copyOf(links);
    }

    private record ChunkCoord(int cx, int cz) {}

    private record LayoutResult(RaidLayout layout, long layoutNanos) {}

    private record CellSynthesis(
            List<RaidBlockEdit> edits,
            List<RaidChestSpec> chests,
            List<RaidMobSpec> mobs,
            String templateId) {}
}
