package dev.fugu.chatai.data;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Read-only FuguCombat YAML reader ({@code players.yml}); saved at most every 20 seconds.
 *
 * <p>File shape source: {@code PlayerCombatStore} (fugu-combat) — top-level {@code players},
 * per-UUID rows with {@code job} (id string), {@code combat-xp}, {@code life-xp},
 * {@code migrated-lifetime-xp}, {@code job-xp.<jobId>} (only positive values are saved),
 * {@code loadout}/{@code loadout-uids} (never read here: raw skill ids/UIDs are not model
 * input) and {@code skills.<uid>.skill-id} (counted only). SP values are recomputed with the
 * same formulas as {@code CombatXpCurve}: {@code jobPoolTotalSp} for the current job,
 * {@code combatSp} (capped) for combat XP and {@code lifetimeSp} for migrated lifetime XP.
 * Because the file is flushed at most every 20 seconds, values can lag live state; the
 * rendered snapshot carries that note.
 */
public final class CombatDataReader {

    /** Combat job display names by YAML id (mirrors {@code CombatJob} id/display pairs). */
    static final Map<String, String> JOB_DISPLAY_NAMES =
            Map.of(
                    "hunter", "ハンター",
                    "warrior", "ウォーリアー",
                    "mage", "メイジ",
                    "assassin", "アサシン",
                    "priest", "プリースト",
                    "necromancer", "ネクロマンサー");

    private static final long[] JOB_THRESHOLDS = {
        150L, 450L, 900L, 1_600L, 2_600L, 4_000L, 6_000L, 8_500L, 11_500L, 15_000L
    };
    private static final long[] COMBAT_THRESHOLDS = {
        200L, 600L, 1_200L, 2_200L, 3_500L, 5_500L, 8_000L, 11_000L, 15_000L, 20_000L
    };
    private static final long[] LIFETIME_THRESHOLDS = {
        500L, 2_000L, 5_000L, 12_000L, 25_000L, 50_000L, 100_000L
    };
    private static final int[] LIFETIME_GRANTS = {1, 1, 1, 2, 2, 3, 3};

    private final Path playersYml;

    public CombatDataReader(Path playersYml) {
        this.playersYml = playersYml;
    }

    public Optional<PlayerDataSnapshot.CombatSummary> readCombat(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        ConfigurationSection row = readRow(playerId);
        if (row == null) {
            return Optional.empty();
        }
        String jobKey = normalizeJobKey(row.getString("job", ""));
        String jobDisplay = jobKey == null ? "" : JOB_DISPLAY_NAMES.getOrDefault(jobKey, "");
        Map<String, Long> jobXpByName = new LinkedHashMap<>();
        ConfigurationSection jobXpSection = row.getConfigurationSection("job-xp");
        if (jobXpSection != null) {
            for (String key : jobXpSection.getKeys(false)) {
                String normalized = normalizeJobKey(key);
                if (normalized == null) {
                    continue;
                }
                String display = JOB_DISPLAY_NAMES.get(normalized);
                if (display == null) {
                    continue;
                }
                long xp = Math.max(0L, jobXpSection.getLong(key, 0L));
                jobXpByName.put(display, xp);
            }
        }
        long combatXp = Math.max(0L, row.getLong("combat-xp", 0L));
        long lifeXp = Math.max(0L, row.getLong("life-xp", 0L));
        long migratedLifetimeXp = Math.max(0L, row.getLong("migrated-lifetime-xp", 0L));
        long currentJobXp = 0L;
        if (jobKey != null && jobXpSection != null) {
            for (String key : jobXpSection.getKeys(false)) {
                if (jobKey.equals(normalizeJobKey(key))) {
                    currentJobXp = Math.max(0L, jobXpSection.getLong(key, 0L));
                    break;
                }
            }
        }
        long jobSp = jobKey == null ? 0L : jobPoolTotalSp(currentJobXp);
        int unlockedSkills = 0;
        ConfigurationSection skills = row.getConfigurationSection("skills");
        if (skills != null) {
            for (String uid : skills.getKeys(false)) {
                ConfigurationSection skillRow = skills.getConfigurationSection(uid);
                if (skillRow != null) {
                    String skillId = skillRow.getString("skill-id", "");
                    if (skillId != null && !skillId.isBlank()) {
                        unlockedSkills++;
                    }
                }
            }
        }
        return Optional.of(
                new PlayerDataSnapshot.CombatSummary(
                        jobDisplay,
                        Map.copyOf(jobXpByName),
                        combatXp,
                        lifeXp,
                        jobSp,
                        combatSp(combatXp),
                        lifetimeSp(migratedLifetimeXp),
                        unlockedSkills));
    }

    /**
     * Combat hunter ({@code job-xp.hunter}); empty when the job/plugin data is unavailable.
     * Level is the {@code 0} sentinel (combat jobs have no level curve); remaining XP is
     * {@code null} (unconfirmed), never an asserted zero.
     */
    public Optional<PlayerDataSnapshot.JobLevel> readHunter(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        ConfigurationSection row = readRow(playerId);
        if (row == null) {
            return Optional.empty();
        }
        ConfigurationSection jobXpSection = row.getConfigurationSection("job-xp");
        if (jobXpSection == null) {
            return Optional.empty();
        }
        for (String key : jobXpSection.getKeys(false)) {
            if ("hunter".equals(normalizeJobKey(key))) {
                long xp = Math.max(0L, jobXpSection.getLong(key, 0L));
                return Optional.of(
                        new PlayerDataSnapshot.JobLevel("ハンター", 0L, xp, null));
            }
        }
        return Optional.empty();
    }

    public Path playersYml() {
        return playersYml;
    }

    private ConfigurationSection readRow(UUID playerId) {
        if (playersYml == null || !Files.isRegularFile(playersYml)) {
            return null;
        }
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(playersYml.toFile());
            ConfigurationSection players = yaml.getConfigurationSection("players");
            if (players == null) {
                return null;
            }
            return players.getConfigurationSection(playerId.toString());
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /** Lower-cased known job key, or {@code null} for blank/unknown ids (never guessed). */
    static String normalizeJobKey(String raw) {
        if (raw == null) {
            return null;
        }
        String key = raw.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty()) {
            return null;
        }
        for (String known : JOB_DISPLAY_NAMES.keySet()) {
            if (known.equals(key) || known.equalsIgnoreCase(key)) {
                return known;
            }
        }
        // Enum-name spellings (HUNTER/WARRIOR/...) lowercase to the same ids.
        return JOB_DISPLAY_NAMES.containsKey(key) ? key : null;
    }

    /** Mirrors {@code CombatXpCurve.jobPoolTotalSp}. */
    static long jobPoolTotalSp(long jobXp) {
        long xp = Math.max(0L, jobXp);
        int sp = 5;
        for (long threshold : JOB_THRESHOLDS) {
            if (xp >= threshold) {
                sp++;
            }
        }
        long tailStart = JOB_THRESHOLDS[JOB_THRESHOLDS.length - 1];
        if (xp > tailStart) {
            long extra = (xp - tailStart) / 4_000L;
            if (extra > 60L) {
                return 60L;
            }
            sp += (int) extra;
        }
        return Math.min(60, sp);
    }

    /** Mirrors {@code CombatXpCurve.combatSp} (capped at 40). */
    static long combatSp(long combatXp) {
        long xp = Math.max(0L, combatXp);
        int sp = 0;
        for (long threshold : COMBAT_THRESHOLDS) {
            if (xp >= threshold) {
                sp++;
            }
        }
        if (xp > 20_000L) {
            sp += (int) ((xp - 20_000L) / 5_000L);
        }
        return Math.min(40, sp);
    }

    /** Mirrors {@code CombatXpCurve.lifetimeSp}. */
    static long lifetimeSp(long lifetimeXp) {
        long xp = Math.max(0L, lifetimeXp);
        int sp = 0;
        for (int i = 0; i < LIFETIME_THRESHOLDS.length; i++) {
            if (xp >= LIFETIME_THRESHOLDS[i]) {
                sp += LIFETIME_GRANTS[i];
            }
        }
        if (xp > 100_000L) {
            sp += (int) ((xp - 100_000L) / 50_000L) * 2;
        }
        return sp;
    }
}
