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
 *
 * <p>B-230 §3.3 load classification: {@link LoadStatus#EMPTY_NORMAL} (missing/blank/empty file),
 * {@link LoadStatus#OK}, {@link LoadStatus#PARTIAL_REJECTED} (valid rows kept; the original file
 * is copy-preserved to a {@code .corrupt-*} sibling first, and only then may a later save replace
 * it), {@link LoadStatus#ALL_REJECTED_DEGRADED} and {@link LoadStatus#UNREADABLE_DEGRADED}
 * (original file left untouched, {@link #isDegraded()} stays true so auto-save is refused).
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

    /** B-230 load outcome classification; see class javadoc. */
    public enum LoadStatus {
        EMPTY_NORMAL,
        OK,
        PARTIAL_REJECTED,
        ALL_REJECTED_DEGRADED,
        UNREADABLE_DEGRADED
    }

    /** Summary of the most recent {@link #load()} call. */
    public record LoadReport(
            LoadStatus status, int acceptedCount, int rejectedCount, Path quarantinedPathOrNull) {
        public LoadReport {
            Objects.requireNonNull(status, "status");
        }

        public boolean degraded() {
            return status == LoadStatus.ALL_REJECTED_DEGRADED
                    || status == LoadStatus.UNREADABLE_DEGRADED
                    || (status == LoadStatus.PARTIAL_REJECTED && quarantinedPathOrNull == null);
        }
    }

    interface FileOps {
        boolean exists(Path path);

        String readString(Path path) throws IOException;

        void writeString(Path path, String content) throws IOException;

        void moveAtomicOrReplace(Path source, Path target) throws IOException;

        void createDirectories(Path dir) throws IOException;

        default void copy(Path source, Path target) throws IOException {
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static final FileOps DEFAULT_FILE_OPS =
            new FileOps() {
                @Override
                public boolean exists(Path path) {
                    return Files.exists(path);
                }

                @Override
                public String readString(Path path) throws IOException {
                    return Files.readString(path, StandardCharsets.UTF_8);
                }

                @Override
                public void writeString(Path path, String content) throws IOException {
                    Files.writeString(path, content, StandardCharsets.UTF_8);
                }

                @Override
                public void moveAtomicOrReplace(Path source, Path target) throws IOException {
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

                @Override
                public void createDirectories(Path dir) throws IOException {
                    Files.createDirectories(dir);
                }
            };

    private final Path storeFile;
    private final Logger logger;
    private final FileOps fileOps;
    private final Map<UUID, PlayerStats> statsByPlayer = new LinkedHashMap<>();
    private volatile boolean readOnlyDegraded;
    private volatile Path lastQuarantinedPath;
    private volatile LoadReport lastLoadReport =
            new LoadReport(LoadStatus.EMPTY_NORMAL, 0, 0, null);

    public RaidStatsStore(Path storeFile, Logger logger) {
        this(storeFile, logger, DEFAULT_FILE_OPS);
    }

    RaidStatsStore(Path storeFile, Logger logger, FileOps fileOps) {
        this.storeFile = Objects.requireNonNull(storeFile, "storeFile");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.fileOps = Objects.requireNonNull(fileOps, "fileOps");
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

    /** Classification of the most recent load; {@code EMPTY_NORMAL} before any load. */
    public synchronized LoadReport lastLoadReport() {
        return lastLoadReport;
    }

    public synchronized void load() {
        statsByPlayer.clear();
        lastQuarantinedPath = null;
        if (!fileOps.exists(storeFile)) {
            readOnlyDegraded = false;
            lastLoadReport = new LoadReport(LoadStatus.EMPTY_NORMAL, 0, 0, null);
            return;
        }
        String content;
        try {
            content = fileOps.readString(storeFile);
        } catch (Exception ex) {
            unreadableDegraded(ex, "read failure");
            return;
        }
        if (content == null || content.isBlank()) {
            readOnlyDegraded = false;
            lastLoadReport = new LoadReport(LoadStatus.EMPTY_NORMAL, 0, 0, null);
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(content);
            if (yaml.contains("version") && (!yaml.isInt("version") || yaml.getInt("version") != 1)) {
                throw new IllegalStateException("Unsupported raid-stats.yml version");
            }
        } catch (Exception ex) {
            unreadableDegraded(ex, "parse failure");
            return;
        }
        if (!yaml.contains("players")) {
            readOnlyDegraded = false;
            lastLoadReport = new LoadReport(LoadStatus.EMPTY_NORMAL, 0, 0, null);
            return;
        }
        ConfigurationSection playersSec = yaml.getConfigurationSection("players");
        if (playersSec == null) {
            unreadableDegraded(
                    new IllegalStateException("Invalid players section in raid-stats.yml"),
                    "invalid root schema");
            return;
        }
        if (playersSec.getKeys(false).isEmpty()) {
            readOnlyDegraded = false;
            lastLoadReport = new LoadReport(LoadStatus.EMPTY_NORMAL, 0, 0, null);
            return;
        }

        int rejected = 0;
        for (String key : playersSec.getKeys(false)) {
            UUID uuid;
            try {
                uuid = UUID.fromString(key);
            } catch (IllegalArgumentException ex) {
                rejected++;
                logger.warning("Skipping raid-stats entry with invalid UUID key: " + key);
                continue;
            }
            ConfigurationSection s = playersSec.getConfigurationSection(key);
            if (s == null || !isValidStatsSection(s)) {
                rejected++;
                logger.warning("Skipping malformed raid-stats entry: " + key);
                continue;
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

        if (rejected == 0) {
            readOnlyDegraded = false;
            lastLoadReport = new LoadReport(LoadStatus.OK, statsByPlayer.size(), 0, null);
            return;
        }
        if (statsByPlayer.isEmpty()) {
            readOnlyDegraded = true;
            lastLoadReport =
                    new LoadReport(LoadStatus.ALL_REJECTED_DEGRADED, 0, rejected, null);
            logger.log(
                    Level.SEVERE,
                    "All "
                            + rejected
                            + " raid-stats.yml entries were rejected; leaving the original file"
                            + " untouched and entering readOnlyDegraded mode at "
                            + storeFile);
            return;
        }
        // Partial rejection: preserve the original bytes first (copy, original stays in place).
        Path quarantine = nextQuarantinePath();
        try {
            fileOps.copy(storeFile, quarantine);
            lastQuarantinedPath = quarantine;
            readOnlyDegraded = false;
            lastLoadReport =
                    new LoadReport(
                            LoadStatus.PARTIAL_REJECTED, statsByPlayer.size(), rejected, quarantine);
            logger.log(
                    Level.WARNING,
                    "Rejected "
                            + rejected
                            + " invalid raid-stats.yml row(s); kept "
                            + statsByPlayer.size()
                            + " valid entries. Original preserved at "
                            + quarantine);
        } catch (Exception quarantineEx) {
            readOnlyDegraded = true;
            lastLoadReport =
                    new LoadReport(
                            LoadStatus.PARTIAL_REJECTED, statsByPlayer.size(), rejected, null);
            logger.log(
                    Level.SEVERE,
                    "Rejected "
                            + rejected
                            + " raid-stats.yml row(s) but failed to preserve the original at "
                            + quarantine
                            + "; entering readOnlyDegraded mode (refusing saves)",
                    quarantineEx);
        }
    }

    private static boolean isValidStatsSection(ConfigurationSection s) {
        if (s.contains("name") && !s.isString("name")) {
            return false;
        }
        String[] intFields = {
            "runsStarted",
            "extractions",
            "deaths",
            "timeouts",
            "bossKills",
            "fastestClearSecT1",
            "fastestClearSecT2",
            "fastestClearSecT3",
            "fastestClearSecT4"
        };
        for (String field : intFields) {
            if (s.contains(field) && !s.isInt(field)) {
                return false;
            }
        }
        String[] longFields = {
            "totalLootCoins",
            "bestRunCoins",
            "cooldownUntilEpochMsT1",
            "cooldownUntilEpochMsT2",
            "cooldownUntilEpochMsT3",
            "cooldownUntilEpochMsT4"
        };
        for (String field : longFields) {
            if (s.contains(field) && !s.isLong(field) && !s.isInt(field)) {
                return false;
            }
        }
        return true;
    }

    private void unreadableDegraded(Exception cause, String phase) {
        statsByPlayer.clear();
        readOnlyDegraded = true;
        lastLoadReport = new LoadReport(LoadStatus.UNREADABLE_DEGRADED, 0, 0, null);
        logger.log(
                Level.SEVERE,
                "raid-stats.yml unreadable ("
                        + phase
                        + ") at "
                        + storeFile
                        + "; leaving the original file untouched and entering readOnlyDegraded"
                        + " mode (refusing saves, including shutdown auto-save)",
                cause);
    }

    private Path nextQuarantinePath() {
        String baseName = storeFile.getFileName().toString() + ".corrupt-" + System.currentTimeMillis();
        Path quarantine = storeFile.resolveSibling(baseName);
        int seq = 1;
        while (fileOps.exists(quarantine)) {
            quarantine = storeFile.resolveSibling(baseName + "-" + seq++);
        }
        return quarantine;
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
                fileOps.createDirectories(parent);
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
            fileOps.writeString(tmpFile, yaml.saveToString());
            fileOps.moveAtomicOrReplace(tmpFile, storeFile);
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

}
