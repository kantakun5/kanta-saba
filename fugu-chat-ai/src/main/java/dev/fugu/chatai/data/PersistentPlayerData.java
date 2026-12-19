package dev.fugu.chatai.data;

import java.util.List;

/**
 * File-backed sections read asynchronously from the existing plugins' stores (read-only).
 * Missing files or version mismatches yield unavailable sections, never guesses.
 */
public final class PersistentPlayerData {

    private final PlayerDataSnapshot.Section<List<PlayerDataSnapshot.JobLevel>> lifeJobs;
    private final PlayerDataSnapshot.Section<PlayerDataSnapshot.LifeQuestSet> lifeQuests;
    private final PlayerDataSnapshot.Section<List<PlayerDataSnapshot.LifeHistoryEntry>> lifeHistory;
    private final PlayerDataSnapshot.Section<PlayerDataSnapshot.CombatSummary> combat;
    private final PlayerDataSnapshot.Section<PlayerDataSnapshot.JobLevel> combatHunter;
    private final PlayerDataSnapshot.Section<PlayerDataSnapshot.RpgSummary> rpg;
    private final PlayerDataSnapshot.Section<PlayerDataSnapshot.FishingSummary> fishing;
    private final PlayerDataSnapshot.Section<PlayerDataSnapshot.CookingSummary> cooking;
    private final PlayerDataSnapshot.Section<PlayerDataSnapshot.RaidSummary> raid;
    private final PlayerDataSnapshot.Section<PlayerDataSnapshot.HuntSummary> hunt;

    public PersistentPlayerData(
            PlayerDataSnapshot.Section<List<PlayerDataSnapshot.JobLevel>> lifeJobs,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.LifeQuestSet> lifeQuests,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.CombatSummary> combat,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.JobLevel> combatHunter,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.RpgSummary> rpg,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.FishingSummary> fishing,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.CookingSummary> cooking,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.RaidSummary> raid,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.HuntSummary> hunt) {
        this(
                lifeJobs,
                lifeQuests,
                PlayerDataSnapshot.Section.unavailable(),
                combat,
                combatHunter,
                rpg,
                fishing,
                cooking,
                raid,
                hunt);
    }

    public PersistentPlayerData(
            PlayerDataSnapshot.Section<List<PlayerDataSnapshot.JobLevel>> lifeJobs,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.LifeQuestSet> lifeQuests,
            PlayerDataSnapshot.Section<List<PlayerDataSnapshot.LifeHistoryEntry>> lifeHistory,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.CombatSummary> combat,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.JobLevel> combatHunter,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.RpgSummary> rpg,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.FishingSummary> fishing,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.CookingSummary> cooking,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.RaidSummary> raid,
            PlayerDataSnapshot.Section<PlayerDataSnapshot.HuntSummary> hunt) {
        this.lifeJobs = lifeJobs;
        this.lifeQuests = lifeQuests;
        this.lifeHistory = lifeHistory;
        this.combat = combat;
        this.combatHunter = combatHunter;
        this.rpg = rpg;
        this.fishing = fishing;
        this.cooking = cooking;
        this.raid = raid;
        this.hunt = hunt;
    }

    /** Every section unavailable; the collector's fail-closed result. */
    public static PersistentPlayerData empty() {
        return new PersistentPlayerData(
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable(),
                PlayerDataSnapshot.Section.unavailable());
    }

    public PlayerDataSnapshot.Section<List<PlayerDataSnapshot.JobLevel>> lifeJobs() {
        return lifeJobs;
    }

    public PlayerDataSnapshot.Section<PlayerDataSnapshot.LifeQuestSet> lifeQuests() {
        return lifeQuests;
    }

    public PlayerDataSnapshot.Section<List<PlayerDataSnapshot.LifeHistoryEntry>> lifeHistory() {
        return lifeHistory;
    }

    public PlayerDataSnapshot.Section<PlayerDataSnapshot.CombatSummary> combat() {
        return combat;
    }

    public PlayerDataSnapshot.Section<PlayerDataSnapshot.JobLevel> combatHunter() {
        return combatHunter;
    }

    public PlayerDataSnapshot.Section<PlayerDataSnapshot.RpgSummary> rpg() {
        return rpg;
    }

    public PlayerDataSnapshot.Section<PlayerDataSnapshot.FishingSummary> fishing() {
        return fishing;
    }

    public PlayerDataSnapshot.Section<PlayerDataSnapshot.CookingSummary> cooking() {
        return cooking;
    }

    public PlayerDataSnapshot.Section<PlayerDataSnapshot.RaidSummary> raid() {
        return raid;
    }

    public PlayerDataSnapshot.Section<PlayerDataSnapshot.HuntSummary> hunt() {
        return hunt;
    }
}
