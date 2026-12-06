package dev.fugu.raid;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Crash-safe atomic YAML persistence for player lifetime raid stats, best records, rankings, and
 * tier entry cooldowns ({@code plugins/FuguRaid/raid-stats.yml}).
 */
public final class RaidStatsStore {
    public static final class PlayerStats {
        private final UUID playerId;
        private String lastName = "";
        private int runsStarted;
        private int extractions;
        private int deaths;
        private int timeouts;
        private int bossKills;
        private long totalLootCoins;
        private long bestRunCoins;
        private int fastestClearSecT1;
        private int fastestClearSecT2;
        private int fastestClearSecT3;
        private int fastestClearSecT4;
        private long cooldownUntilEpochMsT1;
        private long cooldownUntilEpochMsT2;
        private long cooldownUntilEpochMsT3;
        private long cooldownUntilEpochMsT4;

        public PlayerStats(UUID playerId) {
            this.playerId = Objects.requireNonNull(playerId, "playerId");
        }

        public UUID playerId() { return playerId; }
        public String lastName() { return lastName; }
        public int runsStarted() { return runsStarted; }
        public int extractions() { return extractions; }
        public int deaths() { return deaths; }
        public int timeouts() { return timeouts; }
        public int bossKills() { return bossKills; }
        public long totalLootCoins() { return totalLootCoins; }
        public long bestRunCoins() { return bestRunCoins; }
        public int fastestClearSec(RaidTier tier) {
            if (tier == null) return 0;
            return switch (tier) {
                case TIER_1 -> fastestClearSecT1;
                case TIER_2 -> fastestClearSecT2;
                case TIER_3 -> fastestClearSecT3;
                case TIER_4 -> fastestClearSecT4;
            };
        }
        public long cooldownUntilEpochMs(RaidTier tier) {
            if (tier == null) return 0L;
            return switch (tier) {
                case TIER_1 -> cooldownUntilEpochMsT1;
                case TIER_2 -> cooldownUntilEpochMsT2;
                case TIER_3 -> cooldownUntilEpochMsT3;
                case TIER_4 -> cooldownUntilEpochMsT4;
            };
        }
        public RaidRank rank() {
            return RaidRank.evaluate(extractions, bossKills, totalLootCoins);
        }

        private PlayerStats copy() {
            PlayerStats c = new PlayerStats(playerId);
            c.lastName = this.lastName;
            c.runsStarted = this.runsStarted;
            c.extractions = this.extractions;
            c.deaths = this.deaths;
            c.timeouts = this.timeouts;
            c.bossKills = this.bossKills;
            c.totalLootCoins = this.totalLootCoins;
            c.bestRunCoins = this.bestRunCoins;
            c.fastestClearSecT1 = this.fastestClearSecT1;
            c.fastestClearSecT2 = this.fastestClearSecT2;
            c.fastestClearSecT3 = this.fastestClearSecT3;
            c.fastestClearSecT4 = this.fastestClearSecT4;
            c.cooldownUntilEpochMsT1 = this.cooldownUntilEpochMsT1;
            c.cooldownUntilEpochMsT2 = this.cooldownUntilEpochMsT2;
            c.cooldownUntilEpochMsT3 = this.cooldownUntilEpochMsT3;
            c.cooldownUntilEpochMsT4 = this.cooldownUntilEpochMsT4;
            return c;
        }
    }

    public record RankingEntry(UUID playerId, String name, long score, RaidRank rank) {}

    private final Path storeFile;
    private final Logger logger;
    private final Map<UUID, PlayerStats> statsByPlayer = new LinkedHashMap<>();
    private volatile boolean readOnlyDegraded;
    private volatile Path lastQuarantinedPath;

    public RaidStatsStore(Path storeFile, Logger logger) {
        this.storeFile = Objects.requireNonNull(storeFile, "storeFile");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    public Path storeFile() {
        return storeFile;
    }

    public synchronized boolean isDegraded() {
        return readOnlyDegraded;
    }

    public synchronized Path lastQuarantinedPath() {
        return lastQuarantinedPath;
    }

    public synchronized void load() {
        statsByPlayer.clear();
        if (!Files.exists(storeFile)) {
            readOnlyDegraded = false;
            return;
        }
        try {
            String content = Files.readString(storeFile, StandardCharsets.UTF_8);
            if (content == null || content.isBlank()) {
                readOnlyDegraded = false;
                return;
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(content);
            if (yaml.contains("version") && (!yaml.isInt("version") || yaml.getInt("version") != 1)) {
                throw new IllegalStateException("Unsupported raid-stats.yml version");
            }
            ConfigurationSection playersSec = yaml.getConfigurationSection("players");
            if (playersSec == null) {
                if (yaml.contains("players")) {
                    throw new IllegalStateException("Invalid players section in raid-stats.yml");
                }
                readOnlyDegraded = false;
                return;
            }
            for (String key : playersSec.getKeys(false)) {
                UUID uuid = UUID.fromString(key);
                ConfigurationSection s = playersSec.getConfigurationSection(key);
                if (s == null) {
                    throw new IllegalStateException("Invalid entry for player " + key);
                }
                PlayerStats ps = new PlayerStats(uuid);
                ps.lastName = s.getString("name", "");
                ps.runsStarted = Math.max(0, s.getInt("runsStarted", 0));
                ps.extractions = Math.max(0, s.getInt("extractions", 0));
                ps.deaths = Math.max(0, s.getInt("deaths", 0));
                ps.timeouts = Math.max(0, s.getInt("timeouts", 0));
                ps.bossKills = Math.max(0, s.getInt("bossKills", 0));
                ps.totalLootCoins = Math.max(0L, s.getLong("totalLootCoins", 0L));
                ps.bestRunCoins = Math.max(0L, s.getLong("bestRunCoins", 0L));
                ps.fastestClearSecT1 = Math.max(0, s.getInt("fastestClearSecT1", 0));
                ps.fastestClearSecT2 = Math.max(0, s.getInt("fastestClearSecT2", 0));
                ps.fastestClearSecT3 = Math.max(0, s.getInt("fastestClearSecT3", 0));
                ps.fastestClearSecT4 = Math.max(0, s.getInt("fastestClearSecT4", 0));
                ps.cooldownUntilEpochMsT1 = Math.max(0L, s.getLong("cooldownUntilEpochMsT1", 0L));
                ps.cooldownUntilEpochMsT2 = Math.max(0L, s.getLong("cooldownUntilEpochMsT2", 0L));
                ps.cooldownUntilEpochMsT3 = Math.max(0L, s.getLong("cooldownUntilEpochMsT3", 0L));
                ps.cooldownUntilEpochMsT4 = Math.max(0L, s.getLong("cooldownUntilEpochMsT4", 0L));
                statsByPlayer.put(uuid, ps);
            }
            readOnlyDegraded = false;
        } catch (Exception ex) {
            statsByPlayer.clear();
            quarantineCorruptStore(ex);
        }
    }

    public synchronized boolean save() {
        if (readOnlyDegraded) {
            logger.severe("Refusing to save raid-stats.yml while readOnlyDegraded: " + storeFile);
            return false;
        }
        Path tmpFile = storeFile.resolveSibling(storeFile.getFileName().toString() + ".tmp");
        try {
            Path parent = storeFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("version", 1);
            yaml.createSection("players");
            for (Map.Entry<UUID, PlayerStats> e : statsByPlayer.entrySet()) {
                PlayerStats ps = e.getValue();
                String base = "players." + e.getKey();
                yaml.set(base + ".name", ps.lastName);
                yaml.set(base + ".runsStarted", ps.runsStarted);
                yaml.set(base + ".extractions", ps.extractions);
                yaml.set(base + ".deaths", ps.deaths);
                yaml.set(base + ".timeouts", ps.timeouts);
                yaml.set(base + ".bossKills", ps.bossKills);
                yaml.set(base + ".totalLootCoins", ps.totalLootCoins);
                yaml.set(base + ".bestRunCoins", ps.bestRunCoins);
                yaml.set(base + ".fastestClearSecT1", ps.fastestClearSecT1);
                yaml.set(base + ".fastestClearSecT2", ps.fastestClearSecT2);
                yaml.set(base + ".fastestClearSecT3", ps.fastestClearSecT3);
                yaml.set(base + ".fastestClearSecT4", ps.fastestClearSecT4);
                yaml.set(base + ".cooldownUntilEpochMsT1", ps.cooldownUntilEpochMsT1);
                yaml.set(base + ".cooldownUntilEpochMsT2", ps.cooldownUntilEpochMsT2);
                yaml.set(base + ".cooldownUntilEpochMsT3", ps.cooldownUntilEpochMsT3);
                yaml.set(base + ".cooldownUntilEpochMsT4", ps.cooldownUntilEpochMsT4);
            }
            Files.writeString(tmpFile, yaml.saveToString(), StandardCharsets.UTF_8);
            moveAtomicOrReplace(tmpFile, storeFile);
            return true;
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.SEVERE, "Failed saving raid-stats.yml to " + storeFile, ex);
            return false;
        }
    }

    public synchronized PlayerStats snapshot(UUID playerId) {
        if (playerId == null) {
            return null;
        }
        PlayerStats ps = statsByPlayer.get(playerId);
        return ps == null ? new PlayerStats(playerId) : ps.copy();
    }

    public synchronized void recordRunStarted(UUID playerId, String playerName) {
        if (playerId == null) return;
        PlayerStats ps = ensureStats(playerId, playerName);
        ps.runsStarted++;
        save();
    }

    public synchronized void recordExtraction(
            UUID playerId, String playerName, RaidTier tier, int clearSec, long lootCoins) {
        if (playerId == null) return;
        PlayerStats ps = ensureStats(playerId, playerName);
        ps.extractions++;
        long positiveCoins = Math.max(0L, lootCoins);
        ps.totalLootCoins = saturatingAdd(ps.totalLootCoins, positiveCoins);
        if (positiveCoins > ps.bestRunCoins) {
            ps.bestRunCoins = positiveCoins;
        }
        if (clearSec > 0 && tier != null) {
            switch (tier) {
                case TIER_1 -> ps.fastestClearSecT1 = minPositive(ps.fastestClearSecT1, clearSec);
                case TIER_2 -> ps.fastestClearSecT2 = minPositive(ps.fastestClearSecT2, clearSec);
                case TIER_3 -> ps.fastestClearSecT3 = minPositive(ps.fastestClearSecT3, clearSec);
                case TIER_4 -> ps.fastestClearSecT4 = minPositive(ps.fastestClearSecT4, clearSec);
            }
        }
        save();
    }

    public synchronized void recordDeath(UUID playerId, String playerName) {
        if (playerId == null) return;
        PlayerStats ps = ensureStats(playerId, playerName);
        ps.deaths++;
        save();
    }

    public synchronized void recordTimeout(UUID playerId, String playerName, long keptLootCoins) {
        if (playerId == null) return;
        PlayerStats ps = ensureStats(playerId, playerName);
        ps.timeouts++;
        long positiveCoins = Math.max(0L, keptLootCoins);
        ps.totalLootCoins = saturatingAdd(ps.totalLootCoins, positiveCoins);
        if (positiveCoins > ps.bestRunCoins) {
            ps.bestRunCoins = positiveCoins;
        }
        save();
    }

    public synchronized void recordBossKill(UUID playerId, String playerName) {
        if (playerId == null) return;
        PlayerStats ps = ensureStats(playerId, playerName);
        ps.bossKills++;
        save();
    }

    public synchronized long cooldownRemainingSeconds(UUID playerId, RaidTier tier, long nowEpochMs) {
        if (playerId == null || tier == null) return 0L;
        PlayerStats ps = statsByPlayer.get(playerId);
        if (ps == null) return 0L;
        long until = ps.cooldownUntilEpochMs(tier);
        long remMs = until - nowEpochMs;
        if (remMs <= 0L) return 0L;
        return (remMs + 999L) / 1000L;
    }

    public synchronized void recordEntryCooldown(UUID playerId, String playerName, RaidTier tier, long nowEpochMs) {
        if (playerId == null || tier == null) return;
        PlayerStats ps = ensureStats(playerId, playerName);
        applyCooldownInternal(ps, tier, nowEpochMs);
        save();
    }

    /** Updates cooldowns (if enabled) and runsStarted for all entered players in a single disk save. */
    public synchronized void recordEnteredBatch(
            Map<UUID, String> namesByPlayer, RaidTier tier, long nowEpochMs, boolean recordCooldown) {
        if (namesByPlayer == null || namesByPlayer.isEmpty()) return;
        for (Map.Entry<UUID, String> entry : namesByPlayer.entrySet()) {
            UUID id = entry.getKey();
            if (id == null) continue;
            PlayerStats ps = ensureStats(id, entry.getValue());
            if (recordCooldown && tier != null) {
                applyCooldownInternal(ps, tier, nowEpochMs);
            }
            ps.runsStarted++;
        }
        save();
    }

    public synchronized void recordRunStartedWithCooldown(
            UUID playerId, String playerName, RaidTier tier, long nowEpochMs, boolean recordCooldown) {
        if (playerId == null) return;
        PlayerStats ps = ensureStats(playerId, playerName);
        if (recordCooldown && tier != null) {
            applyCooldownInternal(ps, tier, nowEpochMs);
        }
        ps.runsStarted++;
        save();
    }

    private static void applyCooldownInternal(PlayerStats ps, RaidTier tier, long nowEpochMs) {
        long until = nowEpochMs + tier.cooldownSeconds() * 1000L;
        switch (tier) {
            case TIER_1 -> ps.cooldownUntilEpochMsT1 = until;
            case TIER_2 -> ps.cooldownUntilEpochMsT2 = until;
            case TIER_3 -> ps.cooldownUntilEpochMsT3 = until;
            case TIER_4 -> ps.cooldownUntilEpochMsT4 = until;
        }
    }

    public synchronized boolean clearCooldowns(UUID playerId) {
        if (playerId == null) return false;
        PlayerStats ps = statsByPlayer.get(playerId);
        if (ps == null) {
            return false;
        }
        ps.cooldownUntilEpochMsT1 = 0L;
        ps.cooldownUntilEpochMsT2 = 0L;
        ps.cooldownUntilEpochMsT3 = 0L;
        ps.cooldownUntilEpochMsT4 = 0L;
        save();
        return true;
    }

    public synchronized UUID findUuidByLastName(String playerName) {
        if (playerName == null || playerName.isBlank()) {
            return null;
        }
        String target = playerName.trim();
        for (PlayerStats ps : statsByPlayer.values()) {
            if (target.equalsIgnoreCase(ps.lastName)) {
                return ps.playerId;
            }
        }
        return null;
    }

    public synchronized List<RankingEntry> topByExtractions(int limit) {
        return topBy(limit, ps -> (long) ps.extractions);
    }

    public synchronized List<RankingEntry> topByBestRunCoins(int limit) {
        return topBy(limit, ps -> ps.bestRunCoins);
    }

    public synchronized List<RankingEntry> topByBossKills(int limit) {
        return topBy(limit, ps -> (long) ps.bossKills);
    }

    private List<RankingEntry> topBy(int limit, java.util.function.ToLongFunction<PlayerStats> metric) {
        int cap = Math.max(1, limit);
        List<PlayerStats> candidates = new ArrayList<>();
        for (PlayerStats ps : statsByPlayer.values()) {
            if (metric.applyAsLong(ps) > 0L) {
                candidates.add(ps);
            }
        }
        candidates.sort(
                Comparator.comparingLong(metric)
                        .reversed()
                        .thenComparing(ps -> ps.playerId.toString()));
        List<RankingEntry> out = new ArrayList<>(Math.min(cap, candidates.size()));
        for (int i = 0; i < candidates.size() && i < cap; i++) {
            PlayerStats ps = candidates.get(i);
            String name = (ps.lastName == null || ps.lastName.isBlank())
                    ? ps.playerId.toString().substring(0, 8)
                    : ps.lastName;
            out.add(new RankingEntry(ps.playerId, name, metric.applyAsLong(ps), ps.rank()));
        }
        return List.copyOf(out);
    }

    private PlayerStats ensureStats(UUID playerId, String playerName) {
        PlayerStats ps = statsByPlayer.computeIfAbsent(playerId, PlayerStats::new);
        if (playerName != null && !playerName.isBlank()) {
            ps.lastName = playerName;
        }
        return ps;
    }

    private static int minPositive(int current, int candidate) {
        if (candidate <= 0) return current;
        return (current <= 0 || candidate < current) ? candidate : current;
    }

    private static long saturatingAdd(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    private void quarantineCorruptStore(Exception cause) {
        String baseName = storeFile.getFileName().toString() + ".corrupt-" + System.currentTimeMillis();
        Path quarantine = storeFile.resolveSibling(baseName);
        int seq = 1;
        while (Files.exists(quarantine)) {
            quarantine = storeFile.resolveSibling(baseName + "-" + seq++);
        }
        try {
            moveAtomicOrReplace(storeFile, quarantine);
            lastQuarantinedPath = quarantine;
            logger.log(
                    Level.SEVERE,
                    "Corrupt raid-stats.yml quarantined from " + storeFile + " to " + quarantine,
                    cause);
        } catch (Exception qEx) {
            readOnlyDegraded = true;
            logger.log(Level.SEVERE, "Failed to quarantine raid-stats.yml; entering readOnlyDegraded", qEx);
            logger.log(Level.SEVERE, "Original raid-stats.yml failure", cause);
        }
    }

    private static void moveAtomicOrReplace(Path source, Path target) throws IOException {
        try {
            Files.move(
                    source,
                    target,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
