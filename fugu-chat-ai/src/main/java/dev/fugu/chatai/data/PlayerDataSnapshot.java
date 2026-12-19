package dev.fugu.chatai.data;

import dev.fugu.chatai.consent.ConsentPolicy;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The asking player's projected data for one accepted request (design section 4.6,
 * additional-design section 2.1). Every section is {@link Section#available} or explicitly
 * unavailable; an unavailable/unknown value is never rendered as {@code 0}. This snapshot
 * holds no name, UUID, coordinates or free-form metadata, and history/persona are not part
 * of it.
 */
public record PlayerDataSnapshot(
        String dayKey,
        long capturedAtMs,
        Section<Long> balanceMinor,
        Section<List<JobLevel>> lifeJobs,
        Section<LifeQuestSet> lifeQuests,
        Section<CombatSummary> combat,
        Section<JobLevel> combatHunter,
        Section<List<JobLevel>> jobsJobs,
        Section<RpgSummary> rpg,
        Section<AdvancementSummary> advancements,
        Section<FishingSummary> fishing,
        Section<CookingSummary> cooking,
        Section<RaidSummary> raid,
        Section<HuntSummary> hunt,
        Section<List<MaterialCount>> inventoryMaterials) {

    /** Availability wrapper: {@code value} is meaningful only when {@code available}. */
    public record Section<T>(boolean available, T value) {
        public static <T> Section<T> available(T value) {
            return new Section<>(true, value);
        }

        public static <T> Section<T> unavailable() {
            return new Section<>(false, null);
        }
    }

    public record JobLevel(String catalogName, long level, long xpInLevel, Long xpToNext) {}

    public enum LifeQuestStatus {
        ACTIVE,
        COMPLETED,
        CLAIMING,
        CLAIMED,
        UNKNOWN_PENDING,
        QUARANTINED,
        UNCONFIRMED
    }

    public record LifeQuestSlot(
            String jobCatalogName,
            String tierCatalogName,
            String templateCatalogName,
            long progress,
            long goal,
            long rewardMinor,
            long rewardXp,
            LifeQuestStatus status) {}

    /** Acceptance-day set (Tokyo 02:00). A quarantined whole set must never invite a claim. */
    public record LifeQuestSet(String dayKey, List<LifeQuestSlot> slots, boolean wholeSetQuarantined) {}

    public record CombatSummary(
            String jobCatalogName,
            Map<String, Long> jobXpByCatalogName,
            long combatXp,
            long lifeXp,
            long jobSp,
            long combatSp,
            long lifetimeSp,
            int unlockedSkillCount) {}

    public record RpgSummary(long lifetimeXp, long skillPoints, int unlockedAttackNodes) {}

    public record AdvancementSummary(int doneCount, List<String> titleCatalogNames) {}

    public record FishingSummary(
            int dexOwned,
            int dexTotal,
            Map<String, Integer> rarityCatalogCounts,
            double bestSizeCm,
            double bestWeightKg,
            int tournamentWins) {}

    public record CookingSummary(
            int dexOwned,
            int dexTotal,
            long profileXp,
            int chefRankLevel,
            int threeStarCooks,
            long feastGuestsServed) {}

    public record RaidSummary(
            long runsStarted,
            long extractions,
            long deaths,
            long bossKills,
            long totalLootCoins,
            long bestRunCoins,
            Long fastestClearMs) {}

    public record HuntSummary(long residueCollected, String catalogDetail) {}

    public record MaterialCount(String materialCatalogName, long amount) {}

    /** All-unavailable snapshot for an acceptance day; used when collection cannot run. */
    public static PlayerDataSnapshot empty(String dayKey, long capturedAtMs) {
        return new PlayerDataSnapshot(
                dayKey,
                capturedAtMs,
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable());
    }

    /** Typed allow-listed fields for this snapshot before scope filtering. L3 implements. */
    public List<FieldAllowList.AllowedField> allowedFields() {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Model-facing text for one scope (at most {@link FieldAllowList#MAX_SNAPSHOT_CHARS}). */
    public String formatForModel(
            ConsentPolicy.Scope scope,
            Set<ConsentPolicy.Category> approvedExternalCategories,
            Set<ConsentPolicy.Category> neededCategories) {
        throw new UnsupportedOperationException("L0 skeleton");
    }
}
