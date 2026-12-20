package dev.fugu.rpg;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * D-065 attack spoke ATK01–11 unlocks.
 *
 * <p>B-243a strict YAML contract (section 1.4): absent file or the canonical empty form ({@code
 * players: {}}) loads successfully
 * with an incremented {@code loadGeneration}. A 0-byte / blank file, duplicate YAML keys,
 * unknown top-level keys, non-UUID player keys, non-string list elements, and any node id
 * outside {@code ATK01..ATK11} fail the whole load: the running map is left untouched (fully
 * staged first), {@code loadedSuccessfully=false} and {@code loadGeneration=0}, and while
 * degraded {@code save()} is suppressed and {@code tryUnlock} refuses. Successful loads swap
 * the staged map in atomically under synchronization and bump {@code loadGeneration}; saves
 * write the canonical empty form and replace the file atomically via a {@code .tmp} file.
 * Recovery: repair or move aside the corrupt YAML and reload/restart until {@code
 * loadedSuccessfully=true} and {@code loadGeneration > 0}.
 *
 * <p>{@code loadedSuccessfully} starts {@code false} (generation {@code 0}); the first
 * mutating entry point ({@code tryUnlock}/{@code save}) lazily attempts one {@code load()} so
 * bootstrap/test usage that never called {@code load()} still works, after which the strict
 * success/failure state above applies. {@code save()} reports IO failure by returning {@code
 * false} (and logging), never by silently pretending success; {@code tryUnlock} then rolls
 * back its in-memory change and returns a failure message.
 */
public final class AttackTreeService {
    public record Node(String id, String name, String effect, int costSp, String requires) {}

    public static final List<Node> NODES =
            List.of(
                    new Node("ATK01", "鋭利", "与ダメ+35%", 1, null),
                    new Node("ATK02", "切れ込み", "与ダメ+50%", 1, "ATK01"),
                    new Node("ATK03", "伸ばす一打", "リーチ+0.25", 2, "ATK02"),
                    new Node("ATK04", "さらに届く", "リーチ追加", 2, "ATK03"),
                    new Node("ATK05", "剣気", "剣リーチ延長", 2, "ATK04"),
                    new Node("ATK06", "突き", "前方リーチ", 3, "ATK05"),
                    new Node("ATK07", "薙ぎ", "薄い横幅", 3, "ATK05"),
                    new Node("ATK08", "重撃", "クリダメ+5%", 2, "ATK03"),
                    new Node("ATK09", "狩人の瞳", "ボス与ダメ+5%", 2, "ATK08"),
                    new Node("ATK10", "夜刃", "夜与ダメ+5〜10%", 3, "ATK09"),
                    new Node("ATK11", "アンデッド特効", "アンデッド+10%", 3, "ATK09"));

    private static final Set<String> VALID_NODE_IDS =
            Set.of(
                    "ATK01", "ATK02", "ATK03", "ATK04", "ATK05", "ATK06",
                    "ATK07", "ATK08", "ATK09", "ATK10", "ATK11");

    private final Path file;
    private final Logger logger;
    /** Guarded by {@code synchronized} methods; swapped atomically on successful load. */
    private Map<UUID, Set<String>> unlocked = new LinkedHashMap<>();
    private volatile boolean loadedSuccessfully = false;
    private volatile long loadGeneration = 0L;
    private volatile boolean loadAttempted = false;

    public AttackTreeService(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    public synchronized boolean isLoadedSuccessfully() {
        return loadedSuccessfully;
    }

    public synchronized long loadGeneration() {
        return loadGeneration;
    }

    public synchronized boolean isDegraded() {
        return loadAttempted && !loadedSuccessfully;
    }

    /**
     * Fail-closed transition to protection mode: subsequent mutations/saves are suppressed until
     * an explicit successful {@code load()}.
     */
    public synchronized void markDegraded(String reason) {
        loadedSuccessfully = false;
        loadGeneration = 0L;
        loadAttempted = true;
        if (logger != null) {
            logger.severe("attack-tree.yml marked degraded (protection mode): " + reason);
        }
    }

    static boolean isAbsentNoFollow(Path path) {
        return path != null
                && !Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(path);
    }

    static boolean isRegularFileNoFollow(Path path) {
        return path != null && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
    }

    public synchronized boolean ensureHealthy() {
        ensureLoaded();
        return loadedSuccessfully;
    }

    /** One-time lazy load for entry points used before an explicit {@code load()}. */
    private void ensureLoaded() {
        if (!loadAttempted) {
            load();
        }
    }

    public synchronized void load() {
        loadAttempted = true;
        Map<UUID, Set<String>> staging = new LinkedHashMap<>();
        try {
            if (isAbsentNoFollow(file)) {
                unlocked = staging;
                loadedSuccessfully = true;
                loadGeneration++;
                return;
            }
            if (!isRegularFileNoFollow(file)) {
                throw new IllegalArgumentException(
                        "attack-tree.yml is not a regular file (directory/symlink rejected)");
            }
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            if (raw.isEmpty() || raw.isBlank()) {
                throw new IllegalArgumentException("attack-tree.yml is empty or blank");
            }
            Object parsed = strictYamlLoad(raw);
            if (parsed == null) {
                throw new IllegalArgumentException("attack-tree.yml root is empty");
            }
            if (!(parsed instanceof Map<?, ?> rootRaw)) {
                throw new IllegalArgumentException("attack-tree.yml root must be a mapping");
            }
            Map<String, Object> root = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : rootRaw.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw new IllegalArgumentException("top-level key must be a string: " + entry.getKey());
                }
                root.put(key, entry.getValue());
            }
            for (String key : root.keySet()) {
                if (!"players".equals(key)) {
                    throw new IllegalArgumentException("unknown top-level key: " + key);
                }
            }
            if (root.isEmpty()) {
                throw new IllegalArgumentException("attack-tree.yml root {} is not the canonical empty form");
            }
            {
                Object playersObj = root.get("players");
                if (playersObj == null) {
                    throw new IllegalArgumentException("players value is null");
                }
                if (!(playersObj instanceof Map<?, ?> playersRaw)) {
                    throw new IllegalArgumentException("players must be a mapping");
                }
                for (Map.Entry<?, ?> entry : playersRaw.entrySet()) {
                    if (!(entry.getKey() instanceof String key)) {
                        throw new IllegalArgumentException("players key must be a string: " + entry.getKey());
                    }
                    UUID id;
                    try {
                        id = UUID.fromString(key);
                    } catch (IllegalArgumentException ex) {
                        throw new IllegalArgumentException("invalid player uuid key: " + key, ex);
                    }
                    if (!(entry.getValue() instanceof List<?> nodesRaw)) {
                        throw new IllegalArgumentException("players." + key + " must be a list");
                    }
                    Set<String> nodes = new LinkedHashSet<>();
                    for (Object element : nodesRaw) {
                        if (!(element instanceof String nodeId)) {
                            throw new IllegalArgumentException("players." + key + " elements must be strings");
                        }
                        if (!VALID_NODE_IDS.contains(nodeId)) {
                            throw new IllegalArgumentException("invalid node id: " + nodeId);
                        }
                        nodes.add(nodeId);
                    }
                    if (staging.containsKey(id)) {
                        throw new IllegalArgumentException(
                                "duplicate player uuid key (case-insensitive): " + key);
                    }
                    staging.put(id, nodes);
                }
            }
        } catch (Exception ex) {
            loadedSuccessfully = false;
            loadGeneration = 0L;
            if (logger != null) {
                logger.log(
                        Level.WARNING,
                        "attack-tree.yml strict load failed (store degraded, writes suppressed): "
                                + ex.getMessage());
            }
            preserveCorruptCopy();
            return;
        }
        unlocked = staging;
        loadedSuccessfully = true;
        loadGeneration++;
    }

    private static Object strictYamlLoad(String raw) {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        try {
            return new Yaml(options).load(raw);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException(
                    "YAML parse failed (duplicate keys rejected): " + ex.getMessage(), ex);
        }
    }

    /**
     * B-305 non-overwriting preservation copy of an existing regular file. The original is never
     * moved or modified, and no copy is made for a directory/symlink/other non-regular path.
     */
    private void preserveCorruptCopy() {
        preserveCorruptCopy(System.currentTimeMillis());
    }

    void preserveCorruptCopy(long epochMillis) {
        try {
            if (file == null || !isRegularFileNoFollow(file)) {
                return;
            }
            byte[] original = Files.readAllBytes(file);
            String baseName = file.getFileName().toString() + ".corrupt-" + epochMillis;
            Path candidate = file.resolveSibling(baseName);
            int suffix = 0;
            while (true) {
                try (FileChannel channel =
                        FileChannel.open(
                                candidate,
                                StandardOpenOption.CREATE_NEW,
                                StandardOpenOption.WRITE)) {
                    ByteBuffer buffer = ByteBuffer.wrap(original);
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                    channel.force(true);
                } catch (FileAlreadyExistsException exists) {
                    suffix++;
                    candidate = file.resolveSibling(baseName + "-" + suffix);
                    continue;
                }
                break;
            }
            byte[] readBack = Files.readAllBytes(candidate);
            if (!Arrays.equals(original, readBack)) {
                if (logger != null) {
                    logger.warning(
                            "attack-tree.yml preservation copy verification mismatch: " + candidate);
                }
            }
        } catch (IOException | RuntimeException ex) {
            if (logger != null) {
                logger.log(
                        Level.WARNING,
                        "attack-tree.yml preservation copy failed (store remains degraded): "
                                + ex.getMessage());
            }
        }
    }

    /**
     * Persists atomically via {@code .tmp}. Returns {@code false} (with a warning log) when the
     * store is degraded or the IO fails; callers that mutate first must roll back on {@code
     * false} instead of pretending the change was saved.
     */
    public synchronized boolean save() {
        ensureLoaded();
        if (!loadedSuccessfully || loadGeneration <= 0L) {
            if (logger != null) {
                logger.warning("attack-tree.yml save suppressed: store degraded (strict load failed)");
            }
            return false;
        }
        long expectedGen = loadGeneration;
        byte[] bytes;
        if (unlocked.isEmpty()) {
            bytes = "players: {}\n".getBytes(StandardCharsets.UTF_8);
        } else {
            YamlConfiguration yaml = new YamlConfiguration();
            for (Map.Entry<UUID, Set<String>> e : unlocked.entrySet()) {
                yaml.set("players." + e.getKey(), List.copyOf(e.getValue()));
            }
            String text = yaml.saveToString();
            if (text == null || text.isBlank()) {
                if (logger != null) {
                    logger.warning("attack-tree.yml save failed: serialized output is empty");
                }
                return false;
            }
            bytes = text.getBytes(StandardCharsets.UTF_8);
        }
        if (bytes.length == 0) {
            if (logger != null) {
                logger.warning("attack-tree.yml save failed: serialized output is empty");
            }
            return false;
        }
        Path tmp = null;
        boolean tmpCreated = false;
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            String tmpName =
                    file.getFileName().toString()
                            + "."
                            + UUID.randomUUID().toString().substring(0, 8)
                            + ".tmp";
            tmp = file.resolveSibling(tmpName);
            try (FileChannel channel =
                    FileChannel.open(
                            tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                tmpCreated = true;
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            if (!loadedSuccessfully || loadGeneration != expectedGen) {
                if (logger != null) {
                    logger.warning(
                            "attack-tree.yml save aborted: load generation changed during save");
                }
                return false;
            }
            Files.move(
                    tmp,
                    file,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
            byte[] readBack = Files.readAllBytes(file);
            if (!Arrays.equals(readBack, bytes)) {
                markDegraded("attack-tree.yml save failed: read-back verification mismatch");
                return false;
            }
            return true;
        } catch (IOException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "attack tree save failed", ex);
            }
            return false;
        } finally {
            if (tmpCreated) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // best-effort cleanup
                }
            }
        }
    }

    public synchronized Set<String> unlocked(UUID playerId) {
        return Collections.unmodifiableSet(unlocked.getOrDefault(playerId, Set.of()));
    }

    /** Pure read (B-243a QoL bridge): whether the player owns the directional-reach nodes. */
    public synchronized boolean hasDirectionalReach(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        Set<String> have = unlocked.getOrDefault(playerId, Set.of());
        return have.contains("ATK06") || have.contains("ATK07");
    }

    /**
     * PvE outgoing damage multiplier.
     * ATK01/02 always; ATK08 on critical; ATK09–11 when context matches.
     */
    public synchronized double outgoingDamageMultiplier(
            UUID playerId,
            boolean undeadVictim,
            boolean bossVictim,
            boolean night,
            boolean critical) {
        return damageMultiplierFor(
                unlocked(playerId), undeadVictim, bossVictim, night, critical);
    }

    /** Pure helper for unit tests / baseline (no contextual bonuses). */
    public static double damageMultiplierFor(Set<String> unlockedNodes) {
        return damageMultiplierFor(unlockedNodes, false, false, false, false);
    }

    public static double damageMultiplierFor(
            Set<String> unlockedNodes,
            boolean undeadVictim,
            boolean bossVictim,
            boolean night) {
        return damageMultiplierFor(unlockedNodes, undeadVictim, bossVictim, night, false);
    }

    /**
     * Pure helper.
     *
     * @param critical ATK08 crit-damage +5% (vanilla crit already in event damage)
     */
    public static double damageMultiplierFor(
            Set<String> unlockedNodes,
            boolean undeadVictim,
            boolean bossVictim,
            boolean night,
            boolean critical) {
        double m = 1.0d;
        if (unlockedNodes.contains("ATK01")) {
            m *= 1.35d;
        }
        if (unlockedNodes.contains("ATK02")) {
            m *= 1.50d;
        }
        if (unlockedNodes.contains("ATK08") && critical) {
            m *= 1.05d;
        }
        if (unlockedNodes.contains("ATK09") && bossVictim) {
            m *= 1.05d;
        }
        if (unlockedNodes.contains("ATK10") && night) {
            // Design: +5〜10% → mid 7.5% until final % is locked (D-065 残件)
            m *= 1.075d;
        }
        if (unlockedNodes.contains("ATK11") && undeadVictim) {
            m *= 1.10d;
        }
        return m;
    }

    public synchronized int spentSp(UUID playerId) {
        int spent = 0;
        Set<String> have = unlocked.getOrDefault(playerId, Set.of());
        for (Node node : NODES) {
            if (have.contains(node.id())) {
                spent += node.costSp();
            }
        }
        return spent;
    }

    public synchronized String tryUnlock(UUID playerId, String nodeId, SkillPointService sp) {
        ensureLoaded();
        if (!loadedSuccessfully) {
            return "ストア破損縮退中のため解放できません";
        }
        if (sp != null && (sp.isBackingStoreDegraded() || !sp.ensureBackingStoreHealthy())) {
            return "生涯XPストア破損縮退中のため解放できません";
        }
        Node node =
                NODES.stream().filter(n -> n.id().equalsIgnoreCase(nodeId)).findFirst().orElse(null);
        if (node == null) {
            return "不明なノード";
        }
        boolean existed = unlocked.containsKey(playerId);
        Set<String> have = unlocked.computeIfAbsent(playerId, id -> new LinkedHashSet<>());
        if (have.contains(node.id())) {
            return "既に解放済み";
        }
        if (node.requires() != null && !have.contains(node.requires())) {
            return "前提 " + node.requires() + " が必要";
        }
        int available = sp.availableSp(playerId, spentSp(playerId));
        if (available < node.costSp()) {
            return "SP不足 (have=" + available + " need=" + node.costSp() + ")";
        }
        have.add(node.id());
        if (!save()) {
            have.remove(node.id());
            if (!existed && have.isEmpty()) {
                unlocked.remove(playerId);
            }
            return "保存に失敗したため解放を取り消しました";
        }
        return "OK:" + node.id();
    }
}
