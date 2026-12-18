package dev.fugu.playerux.onboarding;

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
import java.util.OptionalLong;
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
 * Durable atomic YAML store ({@code plugins/FuguPlayerUx/onboarding.yml}, schema-version 1).
 *
 * <p>Single-writer discipline: all writes run on one daemon writer thread and are additionally
 * sequence-guarded ({@link #writeTextIfNewer}) so an older snapshot can never overwrite a newer
 * one — the same temp-file + {@code ATOMIC_MOVE} pattern as {@code PetRegistryStore} /
 * {@code DeathEscrowStore}. {@link #saveAsync()} never touches the calling (main) thread;
 * {@link #flushSync()} waits for the queued write and is used from {@code onDisable} and before
 * the Core reward call. A corrupt file is backed up to {@code onboarding.yml.corrupt-<ts>} and
 * the store starts empty (the Core idempotency key prevents any double grant).
 */
public final class OnboardingStore implements AutoCloseable {

    public static final int SCHEMA_VERSION = 1;

    private final Path storePath;
    private final Logger logger;
    private final ConcurrentHashMap<UUID, OnboardingState> players = new ConcurrentHashMap<>();
    private final ExecutorService writer;
    private final AtomicLong saveSeq = new AtomicLong(0L);
    private final long[] lastWrittenSeq = {0L};
    private final Object writeLock = new Object();
    private volatile boolean closed;

    public OnboardingStore(JavaPlugin plugin) {
        this(plugin.getDataFolder().toPath().resolve("onboarding.yml"), plugin.getLogger());
    }

    public OnboardingStore(Path storePath) {
        this(storePath, Logger.getLogger(OnboardingStore.class.getName()));
    }

    public OnboardingStore(Path storePath, Logger logger) {
        this.storePath = storePath;
        this.logger = logger;
        ThreadFactory factory =
                runnable -> {
                    Thread t = new Thread(runnable, "fugu-onboarding-store");
                    t.setDaemon(true);
                    return t;
                };
        this.writer = Executors.newSingleThreadExecutor(factory);
        load();
    }

    public Path storePath() {
        return storePath;
    }

    public Optional<OnboardingState> get(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(players.get(playerId));
    }

    public boolean contains(UUID playerId) {
        return playerId != null && players.containsKey(playerId);
    }

    /**
     * Returns the existing entry or creates one: 新規 ({@code hasPlayedBefore == false}) は
     * {@code OFFER_PENDING}、既存者は {@code SKIPPED_EXISTING}（ようこそ画面は強制しない）。
     * 報酬資格は新規・既存とも同一（生涯 1 回）。
     */
    public OnboardingState getOrCreate(UUID playerId, boolean hasPlayedBefore) {
        OnboardingState existing = players.get(playerId);
        if (existing != null) {
            return existing;
        }
        OnboardingState created =
                new OnboardingState(
                        playerId,
                        hasPlayedBefore
                                ? OnboardingState.WelcomeState.SKIPPED_EXISTING
                                : OnboardingState.WelcomeState.OFFER_PENDING);
        OnboardingState raced = players.putIfAbsent(playerId, created);
        return raced != null ? raced : created;
    }

    /** Live state objects (callers must use their synchronized accessors). */
    public List<OnboardingState> states() {
        return new ArrayList<>(players.values());
    }

    public OptionalLong lastQuitAt(UUID playerId) {
        OnboardingState state = playerId == null ? null : players.get(playerId);
        if (state == null) {
            return OptionalLong.empty();
        }
        long value = state.lastQuitAt();
        return value > 0L ? OptionalLong.of(value) : OptionalLong.empty();
    }

    /** Queues a snapshot write on the single writer thread. Returns when that write finished. */
    public CompletableFuture<Void> saveAsync() {
        long seq = saveSeq.incrementAndGet();
        List<OnboardingState.Snapshot> snapshot = snapshot();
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
        List<OnboardingState.Snapshot> snapshot = snapshot();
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
            logger.log(Level.WARNING, "Failed to flush onboarding store", ex);
        } catch (Exception ex) {
            logger.log(Level.WARNING, "Timed out flushing onboarding store", ex);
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

    private List<OnboardingState.Snapshot> snapshot() {
        List<OnboardingState.Snapshot> out = new ArrayList<>(players.size());
        for (OnboardingState state : players.values()) {
            out.add(state.snapshot());
        }
        out.sort(Comparator.comparing(s -> s.playerId().toString()));
        return List.copyOf(out);
    }

    private void writeSnapshotQuietly(long seq, List<OnboardingState.Snapshot> snapshot) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("schema-version", SCHEMA_VERSION);
        for (OnboardingState.Snapshot s : snapshot) {
            String base = "players." + s.playerId();
            yaml.set(base + ".welcome-state", s.welcomeState().name());
            yaml.set(base + ".step-menu", s.stepMenu());
            yaml.set(base + ".step-trader", s.stepTrader());
            yaml.set(base + ".step-combat", s.stepCombat());
            yaml.set(base + ".hud-hidden", s.hudHidden());
            yaml.set(base + ".reward-state", s.rewardState().name());
            if (!s.rewardIdemKey().isEmpty()) {
                yaml.set(base + ".reward-idem-key", s.rewardIdemKey());
            }
            if (!s.rewardPayload().isEmpty()) {
                yaml.set(base + ".reward-payload", s.rewardPayload());
            }
            if (!s.rewardCurrencyId().isEmpty()) {
                yaml.set(base + ".reward-currency-id", s.rewardCurrencyId());
            }
            yaml.set(base + ".reward-updated-at", s.rewardUpdatedAt());
            yaml.set(base + ".toast-mask", s.toastMask());
            yaml.set(base + ".pending-toast", s.pendingToast());
            yaml.set(base + ".pending-toast-at", s.pendingToastAt());
            yaml.set(base + ".celebrate-sent", s.celebrateSent());
            yaml.set(base + ".celebrate-chat-sent", s.celebrateChatSent());
            yaml.set(base + ".reward-announced", s.rewardAnnounced());
            yaml.set(base + ".last-quit-at", s.lastQuitAt());
            yaml.set(base + ".welcome-shown-at", s.welcomeShownAt());
            yaml.set(base + ".completed-at", s.completedAt());
        }
        try {
            writeTextIfNewer(storePath, seq, lastWrittenSeq, writeLock, yaml.saveToString());
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.WARNING, "Failed to save onboarding store", ex);
        }
    }

    /** Same temp-file + ATOMIC_MOVE algorithm as {@code DeathEscrowStore.writeTextIfNewer}. */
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
            logger.log(Level.WARNING, "Corrupt onboarding.yml detected; backing up before continuing", ex);
            backupCorruptFile();
            return;
        }
        if (!hasSupportedSchema(yaml.getInt("schema-version", -1), yaml.isSet("schema-version"))) {
            logger.warning(
                    "Unsupported onboarding.yml schema-version (expected "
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
                OnboardingState.WelcomeState welcome =
                        parseEnum(
                                OnboardingState.WelcomeState.class,
                                sec.getString("welcome-state"),
                                OnboardingState.WelcomeState.SKIPPED_EXISTING);
                OnboardingState.RewardState reward =
                        parseEnum(
                                OnboardingState.RewardState.class,
                                sec.getString("reward-state"),
                                OnboardingState.RewardState.NONE);
                int toastMask = Math.max(0, Math.min(0x3F, sec.getInt("toast-mask", 0)));
                int pending = sec.getInt("pending-toast", -1);
                if (pending < -1 || pending > 5) {
                    pending = -1;
                }
                OnboardingState.Snapshot snapshot =
                        new OnboardingState.Snapshot(
                                playerId,
                                welcome,
                                sec.getBoolean("step-menu", false),
                                sec.getBoolean("step-trader", false),
                                sec.getBoolean("step-combat", false),
                                sec.getBoolean("hud-hidden", false),
                                reward,
                                sec.getString("reward-idem-key", ""),
                                sec.getString("reward-payload", ""),
                                sec.getLong("reward-updated-at", 0L),
                                toastMask,
                                pending,
                                sec.getLong("pending-toast-at", 0L),
                                sec.getBoolean("celebrate-sent", false),
                                // Legacy files have no chat flag; an old celebrate-sent=true
                                // also meant the chat was delivered back then, so don't resend.
                                sec.getBoolean(
                                        "celebrate-chat-sent", sec.getBoolean("celebrate-sent", false)),
                                sec.getBoolean("reward-announced", false),
                                sec.getString("reward-currency-id", ""),
                                sec.getLong("last-quit-at", 0L),
                                sec.getLong("welcome-shown-at", 0L),
                                sec.getLong("completed-at", 0L));
                players.put(playerId, OnboardingState.fromSnapshot(snapshot));
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "Skipping corrupt onboarding entry " + uuidStr, ex);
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
            logger.log(Level.WARNING, "Failed to back up corrupt onboarding.yml", backupEx);
        }
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String raw, E fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(type, raw.trim());
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }
}
