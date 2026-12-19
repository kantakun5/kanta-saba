package dev.fugu.chatai.data;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Read-only cooperative-hunt residue reader (FuguRpg hunt/residue files).
 *
 * <p>Reads {@code hunt-residue.yml} under the FuguRpg data folder, whose layout is owned
 * by {@code fugu-rpg HuntResidueStore}:
 * {@code players.<uuid>.{day, granted.<bossId>, awarded.<dayKey>[], awarded_encounters[],
 * pending[]}}. The store keeps no lifetime residue total: {@code granted} is a per-day
 * grant counter that resets at the Asia/Tokyo 02:00 boundary, and the idempotency keys
 * under {@code awarded} are pruned to the current and previous day. This reader therefore
 * reports, within that retained scope only:
 *
 * <ul>
 *   <li>{@code residueCollected} — the number of retained award records (one record per
 *       granted residue slot, flat legacy list plus per-day buckets);</li>
 *   <li>{@code catalogDetail} — a fixed-template counts-only line with today's granted
 *       total (zero when the stored day is no longer today, mirroring the store reset)
 *       and the number of pending (undelivered) entries.</li>
 * </ul>
 *
 * <p>Boss ids, encounter keys and the base64-encoded pending items are never copied into
 * the summary. {@code hunt-state.yml} holds only arena/vote state (no per-player
 * achievements) and is intentionally not read here; lifetime XP and the attack tree are
 * the RPG reader's scope. A parseable file with no entry for the asking player yields a
 * zero summary. A missing/unparseable file or a malformed {@code players} / player
 * section yields {@link Optional#empty()}. The file is only read.
 */
public final class HuntDataReader {

    private final Path fuguRpgDir;

    public HuntDataReader(Path fuguRpgDir) {
        this.fuguRpgDir = fuguRpgDir;
    }

    public Optional<PlayerDataSnapshot.HuntSummary> read(UUID playerId) {
        if (playerId == null || fuguRpgDir == null) {
            return Optional.empty();
        }
        try {
            Path file = fuguRpgDir.resolve("hunt-residue.yml");
            if (!Files.isRegularFile(file)) {
                return Optional.empty();
            }
            String content = Files.readString(file, StandardCharsets.UTF_8);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(content);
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
            ConfigurationSection player = players.getConfigurationSection(key);
            if (player == null) {
                return Optional.empty();
            }
            String base = "players." + key;
            long awarded = yaml.getStringList(base + ".awarded_encounters").size();
            ConfigurationSection awardedSection = yaml.getConfigurationSection(base + ".awarded");
            if (awardedSection != null) {
                for (String day : awardedSection.getKeys(false)) {
                    awarded += yaml.getStringList(base + ".awarded." + day).size();
                }
            }
            long grantedToday = 0L;
            String storedDay = yaml.getString(base + ".day");
            if (currentDayKey().equals(storedDay)) {
                ConfigurationSection granted = yaml.getConfigurationSection(base + ".granted");
                if (granted != null) {
                    for (String bossId : granted.getKeys(false)) {
                        int count = Math.max(0, granted.getInt(bossId, 0));
                        grantedToday = saturatingAdd(grantedToday, count);
                    }
                }
            }
            long pending = yaml.getStringList(base + ".pending").size();
            String detail = "本日の付与 " + grantedToday + " 件・保留中の残滓 " + pending + " 件";
            return Optional.of(new PlayerDataSnapshot.HuntSummary(awarded, detail));
        } catch (Throwable ex) {
            return Optional.empty();
        }
    }

    private static PlayerDataSnapshot.HuntSummary zeroSummary() {
        return new PlayerDataSnapshot.HuntSummary(
                0L, "本日の付与 0 件・保留中の残滓 0 件");
    }

    private static long saturatingAdd(long left, long right) {
        long result = left + right;
        return result < 0L ? Long.MAX_VALUE : result;
    }

    /** Asia/Tokyo 02:00 day key, mirroring {@code fugu-rpg HuntResidueDayKey}. */
    static String currentDayKey() {
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Tokyo"));
        LocalDate date = now.toLocalDate();
        if (now.toLocalTime().isBefore(LocalTime.of(2, 0))) {
            date = date.minusDays(1);
        }
        return date.toString();
    }

    public Path fuguRpgDir() {
        return fuguRpgDir;
    }
}
