package dev.fugu.chatai.data;

import dev.fugu.chatai.consent.ConsentPolicy;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Assembles one {@link PlayerDataSnapshot} for an accepted request: merges the main-thread
 * {@link LivePlayerData} with the file-backed sections this question actually needs, reading
 * only the asking player's rows. Core-dependent items (balance) are obtained only through a
 * verified optional adapter; when Core is absent/old, that section is unavailable and
 * collection continues without it.
 *
 * <p>Every section read is isolated: a failure (missing file, L3b reader not yet linked,
 * corrupt store) marks only that section unavailable. Categories outside
 * {@code neededCategories} are never read. The death-location store is deliberately not read
 * here: exact coordinates have no allow-list category (additional-design section 2.1).
 * Recent Life quest history (last 7 days) is collected into its own snapshot section
 * whenever {@code LIFE_QUESTS} is needed; the projection gate drops it for every
 * non-LOCAL_VERIFIED send, so collecting it here can never leak it externally.
 */
public final class PlayerDataCollector {

    private final Path pluginsDir;
    private final CoreCurrencyAdapter currencyAdapter;

    public PlayerDataCollector(Path pluginsDir) {
        this(pluginsDir, new CoreCurrencyAdapter());
    }

    public PlayerDataCollector(Path pluginsDir, CoreCurrencyAdapter currencyAdapter) {
        this.pluginsDir = pluginsDir;
        this.currencyAdapter =
                currencyAdapter == null ? new CoreCurrencyAdapter() : currencyAdapter;
    }

    /**
     * Collects the snapshot for {@code dayKey} (acceptance day, Tokyo 02:00). Only
     * {@code neededCategories} sections are read. L3 implements.
     */
    public PlayerDataSnapshot collect(
            UUID playerId,
            LivePlayerData live,
            String dayKey,
            Set<ConsentPolicy.Category> neededCategories) {
        long capturedAtMs = live == null ? System.currentTimeMillis() : live.capturedAtMs();
        if (playerId == null) {
            return PlayerDataSnapshot.empty(dayKey, capturedAtMs);
        }
        Set<ConsentPolicy.Category> needed =
                neededCategories == null ? Set.of() : neededCategories;

        PlayerDataSnapshot.Section<Long> balance = PlayerDataSnapshot.Section.unavailable();
        if (needed.contains(ConsentPolicy.Category.BALANCE)) {
            balance =
                    safe(
                            () ->
                                    currencyAdapter
                                            .balanceMinor(playerId)
                                            .map(PlayerDataSnapshot.Section::available),
                            PlayerDataSnapshot.Section.unavailable());
        }

        PlayerDataSnapshot.Section<List<PlayerDataSnapshot.JobLevel>> lifeJobs =
                PlayerDataSnapshot.Section.unavailable();
        PlayerDataSnapshot.Section<PlayerDataSnapshot.LifeQuestSet> lifeQuests =
                PlayerDataSnapshot.Section.unavailable();
        PlayerDataSnapshot.Section<List<PlayerDataSnapshot.LifeHistoryEntry>> lifeHistory =
                PlayerDataSnapshot.Section.unavailable();
        PlayerDataSnapshot.Section<PlayerDataSnapshot.CombatSummary> combat =
                PlayerDataSnapshot.Section.unavailable();
        PlayerDataSnapshot.Section<PlayerDataSnapshot.JobLevel> combatHunter =
                PlayerDataSnapshot.Section.unavailable();
        PlayerDataSnapshot.Section<PlayerDataSnapshot.RpgSummary> rpg =
                PlayerDataSnapshot.Section.unavailable();
        PlayerDataSnapshot.Section<PlayerDataSnapshot.FishingSummary> fishing =
                PlayerDataSnapshot.Section.unavailable();
        PlayerDataSnapshot.Section<PlayerDataSnapshot.CookingSummary> cooking =
                PlayerDataSnapshot.Section.unavailable();
        PlayerDataSnapshot.Section<PlayerDataSnapshot.RaidSummary> raid =
                PlayerDataSnapshot.Section.unavailable();
        PlayerDataSnapshot.Section<PlayerDataSnapshot.HuntSummary> hunt =
                PlayerDataSnapshot.Section.unavailable();

        if (pluginsDir != null) {
            LifeDataReader lifeReader =
                    (needed.contains(ConsentPolicy.Category.LIFE_JOBS)
                                    || needed.contains(ConsentPolicy.Category.LIFE_QUESTS))
                            ? new LifeDataReader(pluginsDir.resolve("FuguLife").resolve("life.db"))
                            : null;
            if (lifeReader != null && needed.contains(ConsentPolicy.Category.LIFE_JOBS)) {
                final LifeDataReader jobsReader = lifeReader;
                lifeJobs =
                        safeSection(
                                () -> {
                                    List<PlayerDataSnapshot.JobLevel> jobs =
                                            jobsReader.readJobs(playerId);
                                    return jobs.isEmpty() ? null : jobs;
                                });
            }
            if (lifeReader != null && needed.contains(ConsentPolicy.Category.LIFE_QUESTS)) {
                lifeQuests =
                        safe(
                                () -> lifeReader.readDailyQuests(playerId, dayKey)
                                        .map(PlayerDataSnapshot.Section::available),
                                PlayerDataSnapshot.Section.unavailable());
                // Recent history is collected into the snapshot whenever LIFE_QUESTS is
                // needed, but the projection gate in FieldAllowList/formatForModel drops
                // it for every non-LOCAL_VERIFIED send, so it can never leave via the
                // external route. Collection here has no scope knowledge by design.
                lifeHistory =
                        safe(
                                () -> lifeReader.readRecentHistoryEntries(playerId, dayKey)
                                        .map(PlayerDataSnapshot.Section::available),
                                PlayerDataSnapshot.Section.unavailable());
            }
            if (needed.contains(ConsentPolicy.Category.COMBAT)) {
                CombatDataReader combatReader = new CombatDataReader(
                        pluginsDir.resolve("FuguCombat").resolve("players.yml"));
                combat =
                        safe(
                                () -> combatReader.readCombat(playerId)
                                        .map(PlayerDataSnapshot.Section::available),
                                PlayerDataSnapshot.Section.unavailable());
                combatHunter =
                        safe(
                                () -> combatReader.readHunter(playerId)
                                        .map(PlayerDataSnapshot.Section::available),
                                PlayerDataSnapshot.Section.unavailable());
            }
            if (needed.contains(ConsentPolicy.Category.RPG)) {
                RpgDataReader rpgReader =
                        new RpgDataReader(pluginsDir.resolve("FuguRpg"));
                rpg =
                        safe(
                                () -> rpgReader.read(playerId)
                                        .map(PlayerDataSnapshot.Section::available),
                                PlayerDataSnapshot.Section.unavailable());
            }
            if (needed.contains(ConsentPolicy.Category.FISHING)) {
                FishingDataReader fishingReader = new FishingDataReader(
                        pluginsDir.resolve("FuguFishing").resolve("fishing.db"));
                fishing =
                        safe(
                                () -> fishingReader.read(playerId)
                                        .map(PlayerDataSnapshot.Section::available),
                                PlayerDataSnapshot.Section.unavailable());
            }
            if (needed.contains(ConsentPolicy.Category.COOKING)) {
                CookingDataReader cookingReader = new CookingDataReader(
                        pluginsDir.resolve("FuguCooking").resolve("cooking.db"));
                cooking =
                        safe(
                                () -> cookingReader.read(playerId)
                                        .map(PlayerDataSnapshot.Section::available),
                                PlayerDataSnapshot.Section.unavailable());
            }
            if (needed.contains(ConsentPolicy.Category.RAID)) {
                RaidDataReader raidReader = new RaidDataReader(
                        pluginsDir.resolve("FuguRaid").resolve("raid-stats.yml"));
                raid =
                        safe(
                                () -> raidReader.read(playerId)
                                        .map(PlayerDataSnapshot.Section::available),
                                PlayerDataSnapshot.Section.unavailable());
            }
            if (needed.contains(ConsentPolicy.Category.HUNT)) {
                HuntDataReader huntReader =
                        new HuntDataReader(pluginsDir.resolve("FuguRpg"));
                hunt =
                        safe(
                                () -> huntReader.read(playerId)
                                        .map(PlayerDataSnapshot.Section::available),
                                PlayerDataSnapshot.Section.unavailable());
            }
        }

        PlayerDataSnapshot.Section<List<PlayerDataSnapshot.JobLevel>> jobsJobs =
                PlayerDataSnapshot.Section.unavailable();
        PlayerDataSnapshot.Section<PlayerDataSnapshot.AdvancementSummary> advancements =
                PlayerDataSnapshot.Section.unavailable();
        PlayerDataSnapshot.Section<List<PlayerDataSnapshot.MaterialCount>> inventoryMaterials =
                PlayerDataSnapshot.Section.unavailable();
        if (live != null) {
            if (needed.contains(ConsentPolicy.Category.JOBS) && live.jobsJobs() != null) {
                jobsJobs = PlayerDataSnapshot.Section.available(List.copyOf(live.jobsJobs()));
            }
            if (needed.contains(ConsentPolicy.Category.ADVANCEMENTS)
                    && live.advancements() != null) {
                advancements = PlayerDataSnapshot.Section.available(live.advancements());
            }
            if (needed.contains(ConsentPolicy.Category.INVENTORY)
                    && live.inventoryMaterials() != null) {
                inventoryMaterials =
                        PlayerDataSnapshot.Section.available(List.copyOf(live.inventoryMaterials()));
            }
        }

        return new PlayerDataSnapshot(
                dayKey,
                capturedAtMs,
                balance,
                lifeJobs,
                lifeQuests,
                combat,
                combatHunter,
                jobsJobs,
                rpg,
                advancements,
                fishing,
                cooking,
                raid,
                hunt,
                inventoryMaterials,
                lifeHistory);
    }

    public Path pluginsDir() {
        return pluginsDir;
    }

    public CoreCurrencyAdapter currencyAdapter() {
        return currencyAdapter;
    }

    private interface SectionSupplier<T> {
        Optional<PlayerDataSnapshot.Section<T>> get();
    }

    private static <T> PlayerDataSnapshot.Section<T> safe(
            SectionSupplier<T> supplier, PlayerDataSnapshot.Section<T> fallback) {
        try {
            Optional<PlayerDataSnapshot.Section<T>> result = supplier.get();
            return result == null || result.isEmpty() ? fallback : result.get();
        } catch (RuntimeException | LinkageError ex) {
            return fallback;
        }
    }

    private static <T> PlayerDataSnapshot.Section<T> safeSection(java.util.function.Supplier<T> supplier) {
        try {
            T value = supplier.get();
            return value == null
                    ? PlayerDataSnapshot.Section.unavailable()
                    : PlayerDataSnapshot.Section.available(value);
        } catch (RuntimeException | LinkageError ex) {
            return PlayerDataSnapshot.Section.unavailable();
        }
    }
}
