package dev.fugu.potions.alchemy;

import dev.fugu.potions.PotionKind;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * Persistent store for player alchemy XP, ranks, dex discoveries, and completion reward flags.
 *
 * <p>B-308 strict-load contract: a truly absent file or the canonical empty form
 * ({@code players: {}}) loads successfully with an incremented load generation. A
 * non-regular/symlink path, invalid UTF-8, a 0-byte/blank/comment-only file, duplicate
 * keys, unknown keys, or any present field with a wrong type or out-of-range value fails
 * the whole load: the running map is left untouched and every save is suppressed while
 * degraded. Existing regular files are preserved via a non-overwriting
 * {@code .corrupt-<epochMillis>} copy (sync + byte verification); the original is never
 * moved or modified. Saves are single-direction ({@code ioLock -> lock}) generation-fenced
 * atomic replaces with read-back verification. コンプリート判定は従来 23 種ベースのまま
 * （王殺し霊薬は解禁ゲート配下で図鑑完了条件に含めない）。
 */
public final class AlchemyProgressStore {
    public static final int XP_FUGU_BREW = 25;
    public static final int XP_NEW_DISCOVERY_BONUS = 50;
    public static final int XP_CONCENTRATED_BONUS = 15;
    public static final int XP_PERFECT_STIR_BONUS = 10;
    public static final int XP_VANILLA_BREW = 15;
    public static final int XP_VANILLA_PERFECT_BONUS = 15;

    private static final Set<String> ROW_KEYS =
            Set.of(
                    "xp",
                    "rank-level",
                    "total-brews",
                    "concentrated-brews",
                    "minigame-enabled",
                    "master-title-unlocked",
                    "completion-reward-claimed",
                    "discovered");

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

    private enum AtomicWriteResult {
        SUCCESS,
        STALE,
        FAILED
    }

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
    private volatile boolean loadedSuccessfully = false;
    private volatile long loadGeneration = 0L;
    private long generationCounter = 0L;
    private volatile boolean loadAttempted = false;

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

    /** Pure query: never triggers a lazy load. */
    public boolean isLoadedSuccessfully() {
        return loadedSuccessfully;
    }

    /** Pure query: never triggers a lazy load. */
    public long loadGeneration() {
        return loadGeneration;
    }

    /** Pure query: true only after an attempted load left the store degraded. */
    public boolean isDegraded() {
        return loadAttempted && !loadedSuccessfully;
    }

    /** Fail-closed transition to protection mode until an explicit successful {@code load()}. */
    public void markDegraded(String reason) {
        synchronized (lock) {
            loadedSuccessfully = false;
            loadGeneration = 0L;
            loadAttempted = true;
        }
        logger.log(Level.SEVERE, "alchemy-progress.yml marked degraded (protection mode): " + reason);
    }

    /** Lazily loads once (ioLock -> lock), then reports whether the store is healthy. */
    public boolean ensureHealthy() {
        synchronized (ioLock) {
            boolean attempted;
            synchronized (lock) {
                attempted = loadAttempted;
            }
            if (!attempted) {
                loadLocked();
            }
            synchronized (lock) {
                return loadedSuccessfully && loadGeneration > 0L;
            }
        }
    }

    public void load() {
        synchronized (ioLock) {
            loadLocked();
        }
    }

    /** Caller must hold {@code ioLock}. Staging is fully validated before any swap. */
    private void loadLocked() {
        synchronized (lock) {
            loadAttempted = true;
        }
        Map<UUID, MutableProgress> staging = new HashMap<>();
        try {
            if (isAbsentNoFollow(file)) {
                synchronized (lock) {
                    players.clear();
                    loadedSuccessfully = true;
                    loadGeneration = ++generationCounter;
                    pendingSeq = 0L;
                    writtenSeq = 0L;
                }
                return;
            }
            if (!isRegularFileNoFollow(file)) {
                throw new IllegalArgumentException(
                        "alchemy-progress.yml is not a regular file (directory/symlink rejected)");
            }
            String raw = readStrictUtf8(file);
            if (raw.isEmpty() || raw.isBlank()) {
                throw new IllegalArgumentException("alchemy-progress.yml is empty or blank");
            }
            Object parsed = strictYamlLoad(raw);
            if (parsed == null) {
                throw new IllegalArgumentException("alchemy-progress.yml root is empty");
            }
            Map<String, Object> root = asStringKeyedMap(parsed, "root");
            for (String key : root.keySet()) {
                if (!"players".equals(key)) {
                    throw new IllegalArgumentException("unknown top-level key: " + key);
                }
            }
            if (root.isEmpty()) {
                throw new IllegalArgumentException(
                        "alchemy-progress.yml root {} is not the canonical empty form");
            }
            Object playersObj = root.get("players");
            if (playersObj == null) {
                throw new IllegalArgumentException("players value is null");
            }
            Map<String, Object> playersMap = asStringKeyedMap(playersObj, "players");
            for (Map.Entry<String, Object> entry : playersMap.entrySet()) {
                String key = entry.getKey();
                UUID uuid = parseCanonicalUuid(key, "players key");
                if (staging.containsKey(uuid)) {
                    throw new IllegalArgumentException(
                            "duplicate player uuid key (case-insensitive): " + key);
                }
                Map<String, Object> row = asStringKeyedMap(entry.getValue(), "players." + key);
                if (row.isEmpty()) {
                    throw new IllegalArgumentException("players." + key + " row must not be empty");
                }
                for (String rowKey : row.keySet()) {
                    if (!ROW_KEYS.contains(rowKey)) {
                        throw new IllegalArgumentException("unknown player row key: " + rowKey);
                    }
                }
                MutableProgress p = new MutableProgress();
                if (row.containsKey("xp")) {
                    p.xp = strictIntRange(row.get("xp"), 0, Integer.MAX_VALUE, "xp");
                }
                if (row.containsKey("rank-level")) {
                    // Validated for range only; the effective level is derived from xp.
                    strictIntRange(row.get("rank-level"), 1, AlchemyRank.MAX_LEVEL, "rank-level");
                }
                if (row.containsKey("total-brews")) {
                    p.totalBrews = strictIntRange(row.get("total-brews"), 0, Integer.MAX_VALUE, "total-brews");
                }
                if (row.containsKey("concentrated-brews")) {
                    p.concentratedBrews =
                            strictIntRange(row.get("concentrated-brews"), 0, Integer.MAX_VALUE, "concentrated-brews");
                }
                if (row.containsKey("minigame-enabled")) {
                    p.minigameEnabled = strictBoolean(row.get("minigame-enabled"), "minigame-enabled");
                }
                if (row.containsKey("master-title-unlocked")) {
                    p.masterTitleUnlocked = strictBoolean(row.get("master-title-unlocked"), "master-title-unlocked");
                }
                if (row.containsKey("completion-reward-claimed")) {
                    p.completionRewardClaimed =
                            strictBoolean(row.get("completion-reward-claimed"), "completion-reward-claimed");
                }
                if (row.containsKey("discovered")) {
                    Map<String, Object> discovered = asStringKeyedMap(row.get("discovered"), "discovered");
                    for (Map.Entry<String, Object> disc : discovered.entrySet()) {
                        String kindId = disc.getKey();
                        PotionKind kind = PotionKind.byId(kindId);
                        if (kind == null || !kind.id().equals(kindId)) {
                            throw new IllegalArgumentException("invalid discovered potion kind: " + kindId);
                        }
                        int cnt = strictIntRange(disc.getValue(), 1, Integer.MAX_VALUE, "discovered." + kindId);
                        p.discovered.put(kindId, cnt);
                    }
                }
                if (legacyDiscoveredCount(p.discovered) >= PotionKind.legacyCount()) {
                    p.masterTitleUnlocked = true;
                }
                staging.put(uuid, p);
            }
        } catch (Exception ex) {
            synchronized (lock) {
                loadedSuccessfully = false;
                loadGeneration = 0L;
            }
            logger.log(
                    Level.WARNING,
                    "alchemy-progress.yml strict load failed (store degraded, writes suppressed): "
                            + ex.getMessage());
            preserveCorruptOriginal(file, logger);
            return;
        }
        synchronized (lock) {
            players.clear();
            players.putAll(staging);
            loadedSuccessfully = true;
            loadGeneration = ++generationCounter;
            pendingSeq = 0L;
            writtenSeq = 0L;
        }
    }

    static boolean isAbsentNoFollow(Path path) {
        return path != null && !Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path);
    }

    static boolean isRegularFileNoFollow(Path path) {
        return path != null && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
    }

    static String readStrictUtf8(Path path) throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException ex) {
            throw ex;
        }
    }

    static Object strictYamlLoad(String raw) {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        try {
            return new Yaml(options).load(raw);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("YAML parse failed (duplicate keys rejected): " + ex.getMessage(), ex);
        }
    }

    /**
     * Non-overwriting preservation copy of an existing regular file. The original is never
     * moved or modified, and no copy is made for a directory/symlink/other non-regular path.
     */
    static void preserveCorruptOriginal(Path target, Logger logger) {
        preserveCorruptOriginal(target, logger, System.currentTimeMillis());
    }

    static void preserveCorruptOriginal(Path target, Logger logger, long epochMillis) {
        Logger log = logger == null ? Logger.getLogger(AlchemyProgressStore.class.getName()) : logger;
        try {
            if (target == null || target.getFileName() == null || !isRegularFileNoFollow(target)) {
                return;
            }
            byte[] original = Files.readAllBytes(target);
            Path parent = target.toAbsolutePath().getParent();
            if (parent == null) {
                return;
            }
            String baseName = target.getFileName().toString() + ".corrupt-" + epochMillis;
            Path candidate = parent.resolve(baseName);
            int suffix = 0;
            while (true) {
                try (FileChannel channel =
                        FileChannel.open(candidate, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    ByteBuffer buffer = ByteBuffer.wrap(original);
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                    channel.force(true);
                } catch (FileAlreadyExistsException exists) {
                    suffix++;
                    candidate = parent.resolve(baseName + "-" + suffix);
                    continue;
                }
                break;
            }
            if (!Arrays.equals(Files.readAllBytes(candidate), original)) {
                log.warning("alchemy-progress.yml preservation copy verification mismatch: " + candidate);
                try {
                    Files.deleteIfExists(candidate);
                } catch (IOException ignored) {
                    // Best effort removal of the incomplete preservation copy.
                }
            }
        } catch (IOException | RuntimeException ex) {
            log.log(
                    Level.WARNING,
                    "alchemy-progress.yml preservation copy failed (store remains degraded): " + ex.getMessage());
        }
    }

    private static Map<String, Object> asStringKeyedMap(Object value, String field) {
        if (!(value instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException(field + " must be a mapping");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new IllegalArgumentException(field + " key must be a string: " + entry.getKey());
            }
            out.put(key, entry.getValue());
        }
        return out;
    }

    private static int strictIntRange(Object value, int min, int max, String field) {
        if (!(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException(field + " must be an integer number");
        }
        long v = ((Number) value).longValue();
        if (v < min || v > max) {
            throw new IllegalArgumentException(field + " out of range [" + min + ", " + max + "]: " + v);
        }
        return (int) v;
    }

    private static boolean strictBoolean(Object value, String field) {
        if (!(value instanceof Boolean bool)) {
            throw new IllegalArgumentException(field + " must be a boolean");
        }
        return bool;
    }

    private static UUID parseCanonicalUuid(String key, String field) {
        if (key == null || key.length() != 36) {
            throw new IllegalArgumentException(field + " must be a canonical 36-char uuid: " + key);
        }
        UUID uuid;
        try {
            uuid = UUID.fromString(key);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(field + " must be a canonical 36-char uuid: " + key, ex);
        }
        if (!uuid.toString().equalsIgnoreCase(key)) {
            throw new IllegalArgumentException(field + " must be a canonical 36-char uuid: " + key);
        }
        return uuid;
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
        if (!ensureHealthy()) {
            return new BrewProgressResult(false, 0, 1, 1, 0, false);
        }
        BrewProgressResult result;
        long seq;
        long gen;
        byte[] bytes;
        synchronized (lock) {
            if (!loadedSuccessfully || loadGeneration <= 0L) {
                return new BrewProgressResult(false, 0, 1, 1, 0, false);
            }
            MutableProgress p = players.computeIfAbsent(playerId, ignored -> new MutableProgress());
            int oldLevel = AlchemyRank.levelForXp(p.xp);
            boolean isNew = !p.discovered.containsKey(kind.id());
            int discoveredCount = p.discovered.getOrDefault(kind.id(), 0);
            p.discovered.put(kind.id(), discoveredCount >= Integer.MAX_VALUE ? Integer.MAX_VALUE : discoveredCount + 1);
            p.totalBrews = saturatingIncrement(p.totalBrews);
            if (concentrated) {
                p.concentratedBrews = saturatingIncrement(p.concentratedBrews);
            }
            int gained = XP_FUGU_BREW
                    + (isNew ? XP_NEW_DISCOVERY_BONUS : 0)
                    + (concentrated ? XP_CONCENTRATED_BONUS : 0)
                    + (perfectStir ? XP_PERFECT_STIR_BONUS : 0);
            p.xp = saturatingAdd(p.xp, gained);
            int newLevel = AlchemyRank.levelForXp(p.xp);
            boolean justCompleted = false;
            if (!p.masterTitleUnlocked && legacyDiscoveredCount(p.discovered) >= PotionKind.legacyCount()) {
                p.masterTitleUnlocked = true;
                justCompleted = true;
            }
            result = new BrewProgressResult(
                    isNew, gained, oldLevel, newLevel, legacyDiscoveredCount(p.discovered), justCompleted);
            seq = ++pendingSeq;
            gen = loadGeneration;
            bytes = serializeLocked().getBytes(StandardCharsets.UTF_8);
        }
        scheduleSave(seq, gen, bytes);
        return result;
    }

    public BrewProgressResult recordVanillaBrew(UUID playerId, boolean perfectStir) {
        Objects.requireNonNull(playerId, "playerId");
        if (!ensureHealthy()) {
            return new BrewProgressResult(false, 0, 1, 1, 0, false);
        }
        BrewProgressResult result;
        long seq;
        long gen;
        byte[] bytes;
        synchronized (lock) {
            if (!loadedSuccessfully || loadGeneration <= 0L) {
                return new BrewProgressResult(false, 0, 1, 1, 0, false);
            }
            MutableProgress p = players.computeIfAbsent(playerId, ignored -> new MutableProgress());
            int oldLevel = AlchemyRank.levelForXp(p.xp);
            p.totalBrews = saturatingIncrement(p.totalBrews);
            int gained = XP_VANILLA_BREW + (perfectStir ? XP_VANILLA_PERFECT_BONUS : 0);
            p.xp = saturatingAdd(p.xp, gained);
            int newLevel = AlchemyRank.levelForXp(p.xp);
            result = new BrewProgressResult(
                    false, gained, oldLevel, newLevel, legacyDiscoveredCount(p.discovered), false);
            seq = ++pendingSeq;
            gen = loadGeneration;
            bytes = serializeLocked().getBytes(StandardCharsets.UTF_8);
        }
        scheduleSave(seq, gen, bytes);
        return result;
    }

    /**
     * Toggles {@code minigame-enabled} with a synchronous atomic save. Returns the new value
     * on success, or {@code null} (with the toggle fully rolled back) while degraded or when
     * the save fails.
     */
    public Boolean tryToggleMinigame(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        synchronized (ioLock) {
            boolean attempted;
            synchronized (lock) {
                attempted = loadAttempted;
            }
            if (!attempted) {
                loadLocked();
            }
            synchronized (lock) {
                if (!loadedSuccessfully || loadGeneration <= 0L) {
                    return null;
                }
                MutableProgress existing = players.get(playerId);
                boolean existed = existing != null;
                boolean previous = existed ? existing.minigameEnabled : true;
                MutableProgress p = existed ? existing : players.computeIfAbsent(playerId, ignored -> new MutableProgress());
                p.minigameEnabled = !previous;
                Boolean next = p.minigameEnabled;
                long seq = ++pendingSeq;
                long gen = loadGeneration;
                try {
                    byte[] bytes = serializeLocked().getBytes(StandardCharsets.UTF_8);
                    if (writeAtomically(bytes, gen) == AtomicWriteResult.SUCCESS) {
                        writtenSeq = seq;
                        return next;
                    }
                } catch (RuntimeException ex) {
                    logger.log(Level.WARNING, "Failed to save alchemy-progress.yml (toggle rollback)", ex);
                }
                if (existed) {
                    p.minigameEnabled = previous;
                } else {
                    players.remove(playerId);
                }
                return null;
            }
        }
    }

    public boolean toggleMinigame(UUID playerId) {
        Boolean next = tryToggleMinigame(playerId);
        if (next != null) {
            return next;
        }
        return snapshot(playerId).minigameEnabled();
    }

    public boolean needsCompletionReward(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        synchronized (lock) {
            if (!loadedSuccessfully) {
                return false;
            }
            MutableProgress p = players.get(playerId);
            if (p == null) {
                return false;
            }
            return legacyDiscoveredCount(p.discovered) >= PotionKind.legacyCount()
                    && !p.completionRewardClaimed;
        }
    }

    /**
     * Marks the completion reward claimed with a synchronous atomic save. Returns {@code
     * true} only when the flag changed and was persisted; on any failure the in-memory flag
     * (and a newly created row) is rolled back and {@code false} is returned.
     */
    public boolean markCompletionRewardClaimed(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        synchronized (ioLock) {
            boolean attempted;
            synchronized (lock) {
                attempted = loadAttempted;
            }
            if (!attempted) {
                loadLocked();
            }
            synchronized (lock) {
                if (!loadedSuccessfully || loadGeneration <= 0L) {
                    return false;
                }
                MutableProgress existing = players.get(playerId);
                boolean existed = existing != null;
                MutableProgress p = existed ? existing : players.computeIfAbsent(playerId, ignored -> new MutableProgress());
                if (p.completionRewardClaimed) {
                    if (!existed) {
                        players.remove(playerId);
                    }
                    return false;
                }
                p.completionRewardClaimed = true;
                long seq = ++pendingSeq;
                long gen = loadGeneration;
                try {
                    byte[] bytes = serializeLocked().getBytes(StandardCharsets.UTF_8);
                    if (writeAtomically(bytes, gen) == AtomicWriteResult.SUCCESS) {
                        writtenSeq = seq;
                        return true;
                    }
                } catch (RuntimeException ex) {
                    logger.log(Level.WARNING, "Failed to save alchemy-progress.yml (completion-claim rollback)", ex);
                }
                if (existed) {
                    p.completionRewardClaimed = false;
                } else {
                    players.remove(playerId);
                }
                return false;
            }
        }
    }

    public boolean trySaveSync() {
        synchronized (ioLock) {
            boolean attempted;
            synchronized (lock) {
                attempted = loadAttempted;
            }
            if (!attempted) {
                loadLocked();
            }
            return trySaveSyncLocked();
        }
    }

    /** Caller must hold {@code ioLock}. */
    private boolean trySaveSyncLocked() {
        synchronized (lock) {
            if (!loadedSuccessfully || loadGeneration <= 0L) {
                logger.warning("alchemy-progress.yml save suppressed: store degraded (strict load failed)");
                return false;
            }
            long seq = ++pendingSeq;
            long gen = loadGeneration;
            byte[] bytes = serializeLocked().getBytes(StandardCharsets.UTF_8);
            if (writeAtomically(bytes, gen) == AtomicWriteResult.SUCCESS) {
                writtenSeq = seq;
                return true;
            }
            return false;
        }
    }

    public void saveSync() {
        trySaveSync();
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
            writeExecutor.awaitTermination(10L, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        synchronized (ioLock) {
            boolean needFinalSave;
            synchronized (lock) {
                needFinalSave = loadAttempted
                        && loadedSuccessfully
                        && loadGeneration > 0L
                        && writtenSeq < pendingSeq;
            }
            if (needFinalSave) {
                trySaveSyncLocked();
            }
        }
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

    private static int saturatingIncrement(int value) {
        return value >= Integer.MAX_VALUE ? Integer.MAX_VALUE : value + 1;
    }

    private static int saturatingAdd(int value, int delta) {
        long sum = (long) value + delta;
        return sum >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
    }

    private void scheduleSave(long seq, long gen, byte[] bytes) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            try {
                writeExecutor.execute(() -> writeIfLatest(seq, gen, bytes));
            } catch (RejectedExecutionException ex) {
                logger.log(Level.WARNING, "alchemy-progress.yml async save rejected", ex);
            }
        }
    }

    private void writeIfLatest(long seq, long gen, byte[] bytes) {
        synchronized (ioLock) {
            synchronized (lock) {
                if (seq <= writtenSeq) {
                    return;
                }
            }
            AtomicWriteResult result = writeAtomically(bytes, gen);
            if (result == AtomicWriteResult.SUCCESS) {
                synchronized (lock) {
                    if (seq > writtenSeq) {
                        writtenSeq = seq;
                    }
                }
            } else if (result == AtomicWriteResult.FAILED) {
                // Fail closed without advancing writtenSeq (read-back mismatches already degraded).
                markDegraded("async save failed");
            }
            // STALE: the load generation moved on; drop the stale snapshot silently.
        }
    }

    /**
     * Atomic replace via a unique {@code .tmp} file (CREATE_NEW + fsync), generation fence,
     * non-fallback ATOMIC_MOVE with Windows retry, and byte-exact read-back verification.
     * Caller must hold {@code ioLock}.
     */
    private AtomicWriteResult writeAtomically(byte[] bytes, long expectedGen) {
        Path abs = file.toAbsolutePath();
        Path parent = abs.getParent();
        Path tmp = null;
        boolean tmpCreated = false;
        boolean moved = false;
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            while (true) {
                tmp = abs.resolveSibling(abs.getFileName() + "." + UUID.randomUUID().toString().substring(0, 8) + ".tmp");
                tmpCreated = false;
                try (FileChannel channel =
                        FileChannel.open(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    tmpCreated = true;
                    ByteBuffer buffer = ByteBuffer.wrap(bytes);
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                    channel.force(true);
                } catch (FileAlreadyExistsException collision) {
                    continue;
                }
                break;
            }
            synchronized (lock) {
                if (!loadedSuccessfully || loadGeneration <= 0L || loadGeneration != expectedGen) {
                    return AtomicWriteResult.STALE;
                }
            }
            moveWithWindowsRetry(tmp, abs);
            moved = true;
            if (!Arrays.equals(Files.readAllBytes(abs), bytes)) {
                markDegraded("read-back mismatch");
                return AtomicWriteResult.FAILED;
            }
            return AtomicWriteResult.SUCCESS;
        } catch (IOException ex) {
            if (moved) {
                markDegraded("read-back failed after atomic move: " + ex.getMessage());
                return AtomicWriteResult.FAILED;
            }
            logger.log(Level.WARNING, "Failed to save " + abs.getFileName(), ex);
            return AtomicWriteResult.FAILED;
        } finally {
            if (!moved && tmp != null && tmpCreated) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Best effort temp cleanup.
                }
            }
        }
    }

    private static void moveWithWindowsRetry(Path tmp, Path target) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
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

    private String serializeLocked() {
        if (players.isEmpty()) {
            return "players: {}\n";
        }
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
        String text = yaml.saveToString();
        return text == null || text.isBlank() ? "players: {}\n" : text;
    }
}
