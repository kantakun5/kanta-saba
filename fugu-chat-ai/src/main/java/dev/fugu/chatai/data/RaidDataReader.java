package dev.fugu.chatai.data;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Read-only FuguRaid YAML reader ({@code raid-stats.yml}).
 *
 * <p>Mirrors the on-disk layout written by {@code fugu-raid RaidStatsStore}
 * ({@code version: 1}, {@code players.<uuid>.*}): lifetime runs started, extractions,
 * deaths and boss kills, total and best loot coins, and the per-tier fastest clear
 * seconds (0 means "no record" in the store). The fastest clear reported here is the
 * minimum positive per-tier record converted to milliseconds, or {@code null} when no
 * tier has a record. The stored player name and cooldown timestamps are never read.
 * Negative stored values are clamped to zero exactly like the store's own loader.
 *
 * <p>A parseable file with no entry for the asking player yields an all-zero summary
 * (a player who has never entered a raid), matching the store's empty-file semantics.
 * A missing/unparseable file, an unsupported {@code version}, or a malformed
 * {@code players} / player section yields {@link Optional#empty()} so the collector
 * renders the section unavailable instead of inventing zeros. The file is only read.
 */
public final class RaidDataReader {

    private final Path raidStatsYml;

    public RaidDataReader(Path raidStatsYml) {
        this.raidStatsYml = raidStatsYml;
    }

    public Optional<PlayerDataSnapshot.RaidSummary> read(UUID playerId) {
        if (playerId == null || raidStatsYml == null) {
            return Optional.empty();
        }
        try {
            if (!Files.isRegularFile(raidStatsYml)) {
                return Optional.empty();
            }
            String content = Files.readString(raidStatsYml, StandardCharsets.UTF_8);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(content);
            if (yaml.contains("version") && (!yaml.isInt("version") || yaml.getInt("version") != 1)) {
                return Optional.empty();
            }
            if (yaml.contains("players") && !yaml.isConfigurationSection("players")) {
                return Optional.empty();
            }
            ConfigurationSection players = yaml.getConfigurationSection("players");
            if (players == null) {
                return Optional.of(zeroSummary());
            }
            String key = playerId.toString();
            if (!players.contains(key)) {
                return Optional.of(zeroSummary());
            }
            ConfigurationSection stats = players.getConfigurationSection(key);
            if (stats == null) {
                return Optional.empty();
            }
            long fastestClearMs = -1L;
            String[] fastestKeys = {
                    "fastestClearSecT1", "fastestClearSecT2", "fastestClearSecT3", "fastestClearSecT4"};
            for (String fastestKey : fastestKeys) {
                int sec = Math.max(0, stats.getInt(fastestKey, 0));
                if (sec > 0 && (fastestClearMs < 0L || sec * 1000L < fastestClearMs)) {
                    fastestClearMs = sec * 1000L;
                }
            }
            return Optional.of(new PlayerDataSnapshot.RaidSummary(
                    Math.max(0, stats.getInt("runsStarted", 0)),
                    Math.max(0, stats.getInt("extractions", 0)),
                    Math.max(0, stats.getInt("deaths", 0)),
                    Math.max(0, stats.getInt("bossKills", 0)),
                    Math.max(0L, stats.getLong("totalLootCoins", 0L)),
                    Math.max(0L, stats.getLong("bestRunCoins", 0L)),
                    fastestClearMs < 0L ? null : fastestClearMs));
        } catch (Throwable ex) {
            return Optional.empty();
        }
    }

    private static PlayerDataSnapshot.RaidSummary zeroSummary() {
        return new PlayerDataSnapshot.RaidSummary(0L, 0L, 0L, 0L, 0L, 0L, null);
    }

    public Path raidStatsYml() {
        return raidStatsYml;
    }
}
