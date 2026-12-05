package dev.fugu.raid;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** Immutable output of asynchronous raid synthesis ready for main-thread batching. */
public record RaidBuildPlan(
        RaidLayout layout,
        RaidBuildBounds moduleBounds,
        RaidBuildBounds clearBounds,
        List<RaidBuildBounds> moduleRegions,
        List<RaidBuildBounds> floorClearRegions,
        List<RaidBuildBounds> clearRegions,
        List<RaidBlockEdit> edits,
        List<RaidChestSpec> chests,
        List<RaidElevatorLinkSpec> elevatorLinks,
        List<RaidExtractPoint> extractPoints,
        List<RaidMobSpec> mobSpawns,
        Set<String> uniqueTemplateIds,
        RaidCell bossArenaCell,
        RaidBossSpawn bossSpawn,
        int workerThreads,
        long layoutNanos,
        long synthNanos) {
    public RaidBuildPlan {
        Objects.requireNonNull(layout, "layout");
        Objects.requireNonNull(moduleBounds, "moduleBounds");
        Objects.requireNonNull(clearBounds, "clearBounds");
        moduleRegions =
                moduleRegions == null ? List.of(moduleBounds) : List.copyOf(moduleRegions);
        floorClearRegions =
                floorClearRegions == null
                        ? List.of(clearBounds)
                        : List.copyOf(floorClearRegions);
        clearRegions = clearRegions == null ? List.of(clearBounds) : List.copyOf(clearRegions);
        edits = List.copyOf(edits);
        chests = List.copyOf(chests);
        elevatorLinks = elevatorLinks == null ? List.of() : List.copyOf(elevatorLinks);
        extractPoints = extractPoints == null ? List.of() : List.copyOf(extractPoints);
        mobSpawns = mobSpawns == null ? List.of() : List.copyOf(mobSpawns);
        if (uniqueTemplateIds == null || uniqueTemplateIds.isEmpty()) {
            uniqueTemplateIds = Set.of();
        } else {
            TreeSet<String> sorted = new TreeSet<>();
            for (String templateId : uniqueTemplateIds) {
                sorted.add(Objects.requireNonNull(templateId, "templateId"));
            }
            uniqueTemplateIds = Collections.unmodifiableSet(sorted);
        }
    }

    /** P5 constructor without explicit BOSS_ARENA fields. */
    public RaidBuildPlan(
            RaidLayout layout,
            RaidBuildBounds moduleBounds,
            RaidBuildBounds clearBounds,
            List<RaidBuildBounds> moduleRegions,
            List<RaidBuildBounds> floorClearRegions,
            List<RaidBuildBounds> clearRegions,
            List<RaidBlockEdit> edits,
            List<RaidChestSpec> chests,
            List<RaidElevatorLinkSpec> elevatorLinks,
            List<RaidExtractPoint> extractPoints,
            List<RaidMobSpec> mobSpawns,
            Set<String> uniqueTemplateIds,
            int workerThreads,
            long layoutNanos,
            long synthNanos) {
        this(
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
                null,
                null,
                workerThreads,
                layoutNanos,
                synthNanos);
    }

    /** P4 constructor without P5 mob spawns or unique template IDs. */
    public RaidBuildPlan(
            RaidLayout layout,
            RaidBuildBounds moduleBounds,
            RaidBuildBounds clearBounds,
            List<RaidBuildBounds> moduleRegions,
            List<RaidBuildBounds> floorClearRegions,
            List<RaidBuildBounds> clearRegions,
            List<RaidBlockEdit> edits,
            List<RaidChestSpec> chests,
            List<RaidElevatorLinkSpec> elevatorLinks,
            List<RaidExtractPoint> extractPoints,
            int workerThreads,
            long layoutNanos,
            long synthNanos) {
        this(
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
                List.of(),
                Set.of(),
                null,
                null,
                workerThreads,
                layoutNanos,
                synthNanos);
    }

    /** P3 constructor without explicit extract points. */
    public RaidBuildPlan(
            RaidLayout layout,
            RaidBuildBounds moduleBounds,
            RaidBuildBounds clearBounds,
            List<RaidBuildBounds> moduleRegions,
            List<RaidBuildBounds> floorClearRegions,
            List<RaidBuildBounds> clearRegions,
            List<RaidBlockEdit> edits,
            List<RaidChestSpec> chests,
            List<RaidElevatorLinkSpec> elevatorLinks,
            int workerThreads,
            long layoutNanos,
            long synthNanos) {
        this(
                layout,
                moduleBounds,
                clearBounds,
                moduleRegions,
                floorClearRegions,
                clearRegions,
                edits,
                chests,
                elevatorLinks,
                List.of(),
                List.of(),
                Set.of(),
                workerThreads,
                layoutNanos,
                synthNanos);
    }

    /** Legacy P2 constructor for single-region plans. */
    public RaidBuildPlan(
            RaidLayout layout,
            RaidBuildBounds moduleBounds,
            RaidBuildBounds clearBounds,
            List<RaidBlockEdit> edits,
            List<RaidChestSpec> chests,
            int workerThreads,
            long layoutNanos,
            long synthNanos) {
        this(
                layout,
                moduleBounds,
                clearBounds,
                List.of(moduleBounds),
                List.of(clearBounds),
                List.of(clearBounds),
                edits,
                chests,
                List.of(),
                List.of(),
                List.of(),
                Set.of(),
                workerThreads,
                layoutNanos,
                synthNanos);
    }

    /**
     * Analytical expected total loot value prorated to this plan's actual generated chest
     * composition (distinct from any fixed 24-chest reference composition) (P2-04).
     */
    public double expectedLootValue(double rollsMultiplier) {
        return RaidTreasureGenerator.expectedLootValue(chests, rollsMultiplier);
    }
}
