package dev.fugu.potions.alchemy;

import dev.fugu.potions.PotionKind;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Persistent store for player alchemy XP, ranks, dex discoveries, and completion reward flags.
 * コンプリート判定は従来 23 種ベースのまま（王殺し霊薬は解禁ゲート配下で図鑑完了条件に含めない）。
 * Saves atomically via temp file + move with Windows retry.
 */
public final class AlchemyProgressStore {
    public static final int XP_FUGU_BREW = 25;
    public static final int XP_NEW_DISCOVERY_BONUS = 50;
    public static final int XP_CONCENTRATED_BONUS = 15;
    public static final int XP_PERFECT_STIR_BONUS = 10;
    public static final int XP_VANILLA_BREW = 15;
    public static final int XP_VANILLA_PERFECT_BONUS = 15;

    public record ProgressSnapshot(
            int xp,
            int rankLevel,
            String rankTitleJa,
            int nextRankXp,
            int concentrateChancePct,
            Map<String, Integer> discoveredCounts,
            int discoveredCount,
            int totalBrews,
            int concentratedBrews,
            boolean minigameEnabled,
            boolean masterTitleUnlocked,
            boolean completionRewardClaimed) {}

    public record BrewProgressResult(
            boolean newDiscovery,
            int xpGained,
            int oldLevel,
            int newLevel,
            int discoveredCount,
            boolean justCompletedAll) {}

    private static final class MutableProgress {
        int xp;
        final Map<String, Integer> discovered = new LinkedHashMap<>();
        int totalBrews;
        int concentratedBrews;
        boolean minigameEnabled = true;
        boolean masterTitleUnlocked;
        boolean completionRewardClaimed;

        ProgressSnapshot toSnapshot() {
            AlchemyRank.RankTier tier = AlchemyRank.tierForXp(xp);
            return new ProgressSnapshot(
                    xp,
                    tier.level(),
                    tier.titleJa(),
                    AlchemyRank.nextRankXp(tier.level()),
                    tier.baseConcentratePct(),
                    Collections.unmodifiableMap(new LinkedHashMap<>(discovered)),
                    legacyDiscoveredCount(discovered),
                    totalBrews,
                    concentratedBrews,
                    minigameEnabled,
                    masterTitleUnlocked,
                    completionRewardClaimed);
        }
    }

    private final Path file;
    private final Logger logger;
    private final Object lock = new Object();
    private final Object ioLock = new Object();
    private final Map<UUID, MutableProgress> players = new HashMap<>();
    private final ExecutorService writeExecutor;
    private long pendingSeq;
    private long writtenSeq;
    private boolean closed;

    public AlchemyProgressStore(JavaPlugin plugin) {
        this(plugin.getDataFolder().toPath().resolve("alchemy-progress.yml"), plugin.getLogger());
    }

    public AlchemyProgressStore(Path file, Logger logger) {
        this.file = Objects.requireNonNull(file, "file");
        this.logger = logger == null ? Logger.getLogger(AlchemyProgressStore.class.getName()) : logger;
        this.writeExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "fugu-alchemy-progress-io");
            t.setDaemon(true);
            return t;
        });
    }

    public void load() {
        synchronized (lock) {
            players.clear();
            if (!Files.exists(file)) {
                return;
            }
            try {
                String raw = Files.readString(file, StandardCharsets.UTF_8);
                YamlConfiguration yaml = new YamlConfiguration();
                yaml.loadFromString(raw);
                ConfigurationSection root = yaml.getConfigurationSection("players");
                if (root == null) {
                    return;
                }
                for (String key : root.getKeys(false)) {
                    UUID uuid;
                    try {
                        uuid = UUID.fromString(key);
                    } catch (IllegalArgumentException ex) {
                        continue;
                    }
                    ConfigurationSection sec = root.getConfigurationSection(key);
                    if (sec == null) {
                        continue;
                    }
                    MutableProgress p = new MutableProgress();
                    p.xp = Math.max(0, sec.getInt("xp", 0));
                    p.totalBrews = Math.max(0, sec.getInt("total-brews", 0));
                    p.concentratedBrews = Math.max(0, sec.getInt("concentrated-brews", 0));
                    p.minigameEnabled = sec.getBoolean("minigame-enabled", true);
                    p.masterTitleUnlocked = sec.getBoolean("master-title-unlocked", false);
                    p.completionRewardClaimed = sec.getBoolean("completion-reward-claimed", false);
                    ConfigurationSection disc = sec.getConfigurationSection("discovered");
                    if (disc != null) {
                        for (String kindId : disc.getKeys(false)) {
                            if (PotionKind.byId(kindId) == null) {
                                continue;
                            }
                            int cnt = Math.max(1, disc.getInt(kindId, 1));
                            p.discovered.put(kindId, cnt);
                        }
                    }
                    if (legacyDiscoveredCount(p.discovered) >= PotionKind.legacyCount()) {
                        p.masterTitleUnlocked = true;
                    }
                    players.put(uuid, p);
                }
            } catch (Exception ex) {
                logger.log(Level.WARNING, "Failed to load alchemy-progress.yml; backing up corrupt file", ex);
                backupCorruptFile(file, logger);
            }
        }
    }

    public ProgressSnapshot snapshot(UUID playerId) {
        synchronized (lock) {
            MutableProgress p = players.get(playerId);
            if (p == null) {
                return new MutableProgress().toSnapshot();
            }
            return p.toSnapshot();
        }
    }

    public BrewProgressResult recordFuguBrew(
            UUID playerId, PotionKind kind, boolean concentrated, boolean perfectStir) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(kind, "kind");
        BrewProgressResult result;
        long seq;
        String yamlText;
        synchronized (lock) {
            MutableProgress p = players.computeIfAbsent(playerId, ignored -> new MutableProgress());
            int oldLevel = AlchemyRank.levelForXp(p.xp);
            boolean isNew = !p.discovered.containsKey(kind.id());
            p.discovered.merge(kind.id(), 1, Integer::sum);
            p.totalBrews++;
            if (concentrated) {
                p.concentratedBrews++;
            }
            int gained = XP_FUGU_BREW
                    + (isNew ? XP_NEW_DISCOVERY_BONUS : 0)
                    + (concentrated ? XP_CONCENTRATED_BONUS : 0)
                    + (perfectStir ? XP_PERFECT_STIR_BONUS : 0);
            p.xp += gained;
            int newLevel = AlchemyRank.levelForXp(p.xp);
            boolean justCompleted = false;
            if (!p.masterTitleUnlocked && legacyDiscoveredCount(p.discovered) >= PotionKind.legacyCount()) {
                p.masterTitleUnlocked = true;
                justCompleted = true;
            }
            result = new BrewProgressResult(
                    isNew, gained, oldLevel, newLevel, legacyDiscoveredCount(p.discovered), justCompleted);
            seq = ++pendingSeq;
            yamlText = serializeLocked();
        }
        scheduleSave(seq, yamlText);
        return result;
    }

    public BrewProgressResult recordVanillaBrew(UUID playerId, boolean perfectStir) {
        Objects.requireNonNull(playerId, "playerId");
        BrewProgressResult result;
        long seq;
        String yamlText;
        synchronized (lock) {
            MutableProgress p = players.computeIfAbsent(playerId, ignored -> new MutableProgress());
            int oldLevel = AlchemyRank.levelForXp(p.xp);
            p.totalBrews++;
            int gained = XP_VANILLA_BREW + (perfectStir ? XP_VANILLA_PERFECT_BONUS : 0);
            p.xp += gained;
            int newLevel = AlchemyRank.levelForXp(p.xp);
            result = new BrewProgressResult(
                    false, gained, oldLevel, newLevel, legacyDiscoveredCount(p.discovered), false);
            seq = ++pendingSeq;
            yamlText = serializeLocked();
        }
        scheduleSave(seq, yamlText);
        return result;
    }

    public boolean toggleMinigame(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        boolean next;
        long seq;
        String yamlText;
        synchronized (lock) {
            MutableProgress p = players.computeIfAbsent(playerId, ignored -> new MutableProgress());
            p.minigameEnabled = !p.minigameEnabled;
            next = p.minigameEnabled;
            seq = ++pendingSeq;
            yamlText = serializeLocked();
        }
        scheduleSave(seq, yamlText);
        return next;
    }

    public boolean needsCompletionReward(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        synchronized (lock) {
            MutableProgress p = players.get(playerId);
            if (p == null) {
                return false;
            }
            return legacyDiscoveredCount(p.discovered) >= PotionKind.legacyCount()
                    && !p.completionRewardClaimed;
        }
    }

    public boolean markCompletionRewardClaimed(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        boolean changed;
        long seq;
        String yamlText;
        synchronized (lock) {
            MutableProgress p = players.computeIfAbsent(playerId, ignored -> new MutableProgress());
            if (p.completionRewardClaimed) {
                return false;
            }
            p.completionRewardClaimed = true;
            changed = true;
            seq = ++pendingSeq;
            yamlText = serializeLocked();
        }
        if (changed) {
            scheduleSave(seq, yamlText);
        }
        return true;
    }

    public void saveSync() {
        long seq;
        String yamlText;
        synchronized (lock) {
            seq = ++pendingSeq;
            yamlText = serializeLocked();
        }
        writeIfLatest(seq, yamlText);
    }

    public void shutdown() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
        }
        writeExecutor.shutdown();
        try {
            writeExecutor.awaitTermination(3L, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        saveSync();
    }

    /** 図鑑完了カウント（従来 23 種のみ。王殺し霊薬の発見は完了条件に影響しない）。 */
    private static int legacyDiscoveredCount(Map<String, Integer> discovered) {
        int count = 0;
        for (String kindId : discovered.keySet()) {
            PotionKind kind = PotionKind.byId(kindId);
            if (kind != null && !kind.isBossPrep()) {
                count++;
            }
        }
        return count;
    }

    private void scheduleSave(long seq, String yamlText) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            writeExecutor.execute(() -> writeIfLatest(seq, yamlText));
        }
    }

    private void writeIfLatest(long seq, String yamlText) {
        synchronized (ioLock) {
            if (seq <= writtenSeq) {
                return;
            }
            writeAtomically(file, yamlText, logger);
            writtenSeq = seq;
        }
    }

    private String serializeLocked() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, MutableProgress> entry : players.entrySet()) {
            String base = "players." + entry.getKey();
            MutableProgress p = entry.getValue();
            yaml.set(base + ".xp", p.xp);
            yaml.set(base + ".rank-level", AlchemyRank.levelForXp(p.xp));
            yaml.set(base + ".total-brews", p.totalBrews);
            yaml.set(base + ".concentrated-brews", p.concentratedBrews);
            yaml.set(base + ".minigame-enabled", p.minigameEnabled);
            yaml.set(base + ".master-title-unlocked", p.masterTitleUnlocked);
            yaml.set(base + ".completion-reward-claimed", p.completionRewardClaimed);
            for (Map.Entry<String, Integer> disc : p.discovered.entrySet()) {
                yaml.set(base + ".discovered." + disc.getKey(), disc.getValue());
            }
        }
        return yaml.saveToString();
    }

    static void backupCorruptFile(Path target, Logger logger) {
        try {
            if (Files.exists(target)) {
                Path abs = target.toAbsolutePath();
                Path bak = abs.resolveSibling(abs.getFileName() + ".corrupt-" + System.currentTimeMillis() + ".bak");
                Files.move(abs, bak, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "Failed to back up corrupt file " + target.getFileName(), ex);
            }
        }
    }

    static void writeAtomically(Path target, String content, Logger logger) {
        Path abs = target.toAbsolutePath();
        Path parent = abs.getParent();
        Path tmp = abs.resolveSibling(abs.getFileName() + "." + UUID.randomUUID().toString().substring(0, 8) + ".tmp");
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            moveWithWindowsRetry(tmp, abs);
        } catch (IOException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "Failed to save " + abs.getFileName(), ex);
            }
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // Best effort temp cleanup
            }
        }
    }

    private static void moveWithWindowsRetry(Path tmp, Path target) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                try {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (IOException ex) {
                last = ex;
                try {
                    Thread.sleep(15L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw ex;
                }
            }
        }
        throw last;
    }
}
