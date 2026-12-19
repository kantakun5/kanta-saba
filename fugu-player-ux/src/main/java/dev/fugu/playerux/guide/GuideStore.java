package dev.fugu.playerux.guide;

import dev.fugu.api.guide.AdventureGuideSteps;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Durable atomic YAML store ({@code plugins/FuguPlayerUx/guide.yml}, schema-version 1).
 *
 * <p>Single-writer discipline mirrors {@code OnboardingStore}: all writes run on one daemon
 * writer thread and are sequence-guarded ({@link #writeTextIfNewer}) so an older snapshot can
 * never overwrite a newer one — temp-file + {@code ATOMIC_MOVE}, corrupt-file backup before
 * reinitializing empty. {@link #saveAsync()} never touches the calling (main) thread;
 * {@link #flushSync()} waits for the queued write and is used from {@code onDisable}.
 * Unknown step/chapter ids on load are dropped (forward-compatible cleanup).
 */
public final class GuideStore implements AutoCloseable {

    public static final int SCHEMA_VERSION = 1;

    private final Path storePath;
    private final Logger logger;
    private final ConcurrentHashMap<UUID, GuideState> players = new ConcurrentHashMap<>();
    private final ExecutorService writer;
    private final AtomicLong saveSeq = new AtomicLong(0L);
    private final long[] lastWrittenSeq = {0L};
    private final Object writeLock = new Object();
    private volatile boolean closed;

    public GuideStore(JavaPlugin plugin) {
        this(plugin.getDataFolder().toPath().resolve("guide.yml"), plugin.getLogger());
    }

    public GuideStore(Path storePath) {
        this(storePath, Logger.getLogger(GuideStore.class.getName()));
    }

    public GuideStore(Path storePath, Logger logger) {
        this.storePath = storePath;
        this.logger = logger;
        ThreadFactory factory =
                runnable -> {
                    Thread t = new Thread(runnable, "fugu-guide-store");
                    t.setDaemon(true);
                    return t;
                };
        this.writer = Executors.newSingleThreadExecutor(factory);
        load();
    }

    public Path storePath() {
        return storePath;
    }

    public Optional<GuideState> get(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(players.get(playerId));
    }

    public boolean contains(UUID playerId) {
        return playerId != null && players.containsKey(playerId);
    }

    /** Returns the existing entry or creates an empty one (putIfAbsent で並行呼び出しでも同一インスタンス）。 */
    public GuideState getOrCreate(UUID playerId) {
        if (playerId == null) {
            throw new NullPointerException("playerId");
        }
        GuideState existing = players.get(playerId);
        if (existing != null) {
            return existing;
        }
        GuideState created = new GuideState(playerId);
        GuideState raced = players.putIfAbsent(playerId, created);
        return raced != null ? raced : created;
    }

    /** Live state objects (callers must use their synchronized accessors). */
    public List<GuideState> states() {
        return new ArrayList<>(players.values());
    }

    /** Queues a snapshot write on the single writer thread. Returns when that write finished. */
    public CompletableFuture<Void> saveAsync() {
        long seq = saveSeq.incrementAndGet();
        List<GuideState.Snapshot> snapshot = snapshot();
        if (closed) {
            writeSnapshotQuietly(seq, snapshot);
            return CompletableFuture.completedFuture(null);
        }
        try {
            return CompletableFuture.runAsync(() -> writeSnapshotQuietly(seq, snapshot), writer);
        } catch (RuntimeException ex) {
            // Writer already shut down (shutdown race): write inline on the caller.
            writeSnapshotQuietly(seq, snapshot);
            return CompletableFuture.completedFuture(null);
        }
    }

    /**
     * Writes the current snapshot and waits for completion of that exact queued write. Must not
     * be called from the store writer thread itself (no production caller does).
     */
    public void flushSync() {
        long seq = saveSeq.incrementAndGet();
        List<GuideState.Snapshot> snapshot = snapshot();
        if (closed) {
            writeSnapshotQuietly(seq, snapshot);
            return;
        }
        try {
            writer.submit(() -> writeSnapshotQuietly(seq, snapshot)).get(15L, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            writeSnapshotQuietly(seq, snapshot);
        } catch (ExecutionException | RuntimeException ex) {
            logger.log(Level.WARNING, "Failed to flush guide store", ex);
        } catch (Exception ex) {
            logger.log(Level.WARNING, "Timed out flushing guide store", ex);
            writeSnapshotQuietly(seq, snapshot);
        }
    }

    /** Alias kept for the onDisable call site readability. */
    public void saveSync() {
        flushSync();
    }

    /** Test/shutdown helper: waits until all previously queued writes have run. */
    public boolean awaitIdle(long timeoutMs) {
        if (closed) {
            return true;
        }
        try {
            writer.submit(() -> {}).get(timeoutMs, TimeUnit.MILLISECONDS);
            return true;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        try {
            flushSync();
        } finally {
            closed = true;
            writer.shutdown();
            try {
                writer.awaitTermination(5L, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private List<GuideState.Snapshot> snapshot() {
        List<GuideState.Snapshot> out = new ArrayList<>(players.size());
        for (GuideState state : players.values()) {
            out.add(state.snapshot());
        }
        out.sort(Comparator.comparing(s -> s.playerId().toString()));
        return List.copyOf(out);
    }

    private void writeSnapshotQuietly(long seq, List<GuideState.Snapshot> snapshot) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("schema-version", SCHEMA_VERSION);
        for (GuideState.Snapshot s : snapshot) {
            String base = "players." + s.playerId();
            yaml.set(base + ".done-steps", new ArrayList<>(s.doneSteps()));
            yaml.set(base + ".announced-goals", new ArrayList<>(s.announcedGoals()));
            yaml.set(base + ".all-announced", s.allAnnounced());
        }
        try {
            writeTextIfNewer(storePath, seq, lastWrittenSeq, writeLock, yaml.saveToString());
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.WARNING, "Failed to save guide store", ex);
        }
    }

    /** Same temp-file + ATOMIC_MOVE algorithm as {@code OnboardingStore.writeTextIfNewer}. */
    static boolean writeTextIfNewer(
            Path target, long seq, long[] lastWrittenSeq, Object writeLock, String content)
            throws IOException {
        synchronized (writeLock) {
            if (seq <= lastWrittenSeq[0]) {
                return false;
            }
            Path parent = target.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            try {
                Files.move(
                        tmp,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            lastWrittenSeq[0] = seq;
            return true;
        }
    }

    public void load() {
        players.clear();
        if (!Files.exists(storePath)) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(Files.readString(storePath, StandardCharsets.UTF_8));
        } catch (IOException | org.bukkit.configuration.InvalidConfigurationException ex) {
            logger.log(Level.WARNING, "Corrupt guide.yml detected; backing up before continuing", ex);
            backupCorruptFile();
            return;
        }
        if (!hasSupportedSchema(yaml.getInt("schema-version", -1), yaml.isSet("schema-version"))) {
            logger.warning(
                    "Unsupported guide.yml schema-version (expected "
                            + SCHEMA_VERSION
                            + "); backing up and reinitializing safely");
            backupCorruptFile();
            return;
        }
        ConfigurationSection root = yaml.getConfigurationSection("players");
        if (root == null) {
            return;
        }
        for (String uuidStr : root.getKeys(false)) {
            try {
                UUID playerId = UUID.fromString(uuidStr);
                ConfigurationSection sec = root.getConfigurationSection(uuidStr);
                if (sec == null) {
                    continue;
                }
                List<String> doneSteps = new ArrayList<>();
                for (String stepId : sec.getStringList("done-steps")) {
                    if (AdventureGuideSteps.isKnownStep(stepId) && !doneSteps.contains(stepId)) {
                        doneSteps.add(stepId);
                    }
                }
                List<String> announcedGoals = new ArrayList<>();
                for (String chapterId : sec.getStringList("announced-goals")) {
                    if (AdventureGuideSteps.isKnownChapter(chapterId)
                            && !announcedGoals.contains(chapterId)) {
                        announcedGoals.add(chapterId);
                    }
                }
                // 章が完了しているのに通知済みフラグだけ欠けた部分保存にはしない:
                // フラグはステップ達成と同一スナップショットで保存されるため、欠落時は
                // チャット再送を避ける側（＝完了済みとして扱う）に寄せて二重通知を防ぐ。
                for (String chapterId : AdventureGuideSteps.CHAPTER_IDS) {
                    List<String> chapterSteps = AdventureGuideSteps.stepsOfChapter(chapterId);
                    if (!chapterSteps.isEmpty()
                            && doneSteps.containsAll(chapterSteps)
                            && !announcedGoals.contains(chapterId)) {
                        announcedGoals.add(chapterId);
                    }
                }
                boolean allAnnounced = sec.getBoolean("all-announced", false);
                if (!allAnnounced
                        && doneSteps.size() >= AdventureGuideSteps.ALL_STEPS.size()
                        && doneSteps.containsAll(AdventureGuideSteps.ALL_STEPS)) {
                    allAnnounced = true;
                }
                GuideState.Snapshot snapshot =
                        new GuideState.Snapshot(
                                playerId,
                                List.copyOf(doneSteps),
                                List.copyOf(announcedGoals),
                                allAnnounced);
                players.put(playerId, GuideState.fromSnapshot(snapshot));
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "Skipping corrupt guide entry " + uuidStr, ex);
            }
        }
    }

    static boolean hasSupportedSchema(int schemaVersion, boolean present) {
        return present && schemaVersion == SCHEMA_VERSION;
    }

    private void backupCorruptFile() {
        try {
            Path backup =
                    storePath.resolveSibling(
                            storePath.getFileName() + ".corrupt-" + System.currentTimeMillis());
            Files.copy(storePath, backup, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException backupEx) {
            logger.log(Level.WARNING, "Failed to back up corrupt guide.yml", backupEx);
        }
    }
}
