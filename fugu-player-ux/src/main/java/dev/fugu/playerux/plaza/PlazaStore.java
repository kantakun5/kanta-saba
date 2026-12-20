package dev.fugu.playerux.plaza;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Durable plaza store ({@code plaza.yml}, schema-version 1) — B-304 §3.5/§3.8, B-271 regime.
 *
 * <p>Original-preservation load: any single invalid field (syntax, schema/config
 * generation, player UUID, unknown {@link KitClaimState}, missing opId on
 * PENDING/CLAIMED/UNKNOWN_HALTED, practice count out of 0..3, non-finite/null return-pos)
 * leaves {@code plaza.yml} byte-for-byte in place, copies it to
 * {@code .corrupt-<epochMs>.bak} and creates the {@code plaza.yml.halted} latch, so the
 * corrupt original plus the latch survive restarts and the store is never re-initialized
 * empty. A pre-existing {@code .halted} alone also keeps the store unhealthy forever.
 *
 * <p>All writes run on the single daemon writer thread {@code fugu-plaza-store}: candidate
 * snapshots are serialized to a same-directory {@code .tmp}, {@code FileChannel.force(true)},
 * moved with {@code ATOMIC_MOVE} only (no non-atomic fallback, no main-thread fallback ever),
 * then strictly re-read and {@code write-seq}-checked before the candidate is committed in
 * memory and its future completes. Failure marks the store unhealthy, latches
 * {@code .halted} and refuses every later mutation/side effect.
 */
public final class PlazaStore implements AutoCloseable {

    public enum KitClaimState { NONE, PENDING, CLAIMED, CERTAIN_UNDELIVERED, UNKNOWN_HALTED }

    public record KitClaimRecord(KitClaimState state, String opId, int generation, long updatedAtMs) {
        public KitClaimRecord {
            Objects.requireNonNull(state, "state");
            opId = opId == null ? "" : opId;
        }
    }

    public record ReturnPos(
            UUID worldUid, String worldName, double x, double y, double z,
            float yaw, float pitch, String opId, int generation, long savedAtMs) {
        public ReturnPos {
            worldName = worldName == null ? "" : worldName;
            opId = opId == null ? "" : opId;
        }
    }

    public record PracticeRecord(int usedCount, String lastOpId, int generation, long updatedAtMs) {
        public PracticeRecord {
            lastOpId = lastOpId == null ? "" : lastOpId;
        }
    }

    public static final int SCHEMA_VERSION = 1;
    public static final int CONFIG_GENERATION = 1;
    /** Hard practice cap: usedCount above this would fail strict load, so writes cap here. */
    public static final int MAX_PRACTICE_ATTEMPTS = 3;

    private static final KitClaimRecord NONE_RECORD =
            new KitClaimRecord(KitClaimState.NONE, "", 0, 0L);
    private static final PracticeRecord EMPTY_PRACTICE = new PracticeRecord(0, "", 0, 0L);

    private record SnapshotData(
            Map<UUID, KitClaimRecord> kits,
            Map<UUID, ReturnPos> returns,
            Map<UUID, PracticeRecord> practices,
            long writeSeq) {}

    private record Outcome<T>(T value, boolean changed) {}

    private interface Mutator<T> {
        Outcome<T> apply(MutableState state);
    }

    private static final class MutableState {
        final Map<UUID, KitClaimRecord> kits;
        final Map<UUID, ReturnPos> returns;
        final Map<UUID, PracticeRecord> practices;

        MutableState(SnapshotData base) {
            this.kits = new HashMap<>(base.kits());
            this.returns = new HashMap<>(base.returns());
            this.practices = new HashMap<>(base.practices());
        }

        SnapshotData toSnapshot(long seq) {
            return new SnapshotData(Map.copyOf(kits), Map.copyOf(returns),
                    Map.copyOf(practices), seq);
        }
    }

    private final Path storePath;
    private final Path haltedPath;
    private final Logger logger;
    private final ExecutorService writer;
    private final AtomicBoolean intakeClosed = new AtomicBoolean(false);
    private final Object stateLock = new Object();
    private volatile SnapshotData current = emptySnapshot();
    private volatile boolean healthy = true;
    private volatile Runnable unhealthyCallback;
    private final AtomicBoolean unhealthyNotified = new AtomicBoolean(false);

    public PlazaStore(JavaPlugin plugin) {
        this(plugin, true);
    }

    public PlazaStore(JavaPlugin plugin, boolean loadNow) {
        this(plugin.getDataFolder().toPath().resolve("plaza.yml"), plugin.getLogger(), loadNow);
    }

    public PlazaStore(Path storePath) {
        this(storePath, Logger.getLogger(PlazaStore.class.getName()), true);
    }

    public PlazaStore(Path storePath, boolean loadNow) {
        this(storePath, Logger.getLogger(PlazaStore.class.getName()), loadNow);
    }

    public PlazaStore(Path storePath, Logger logger) {
        this(storePath, logger, true);
    }

    public PlazaStore(Path storePath, Logger logger, boolean loadNow) {
        this.storePath = storePath;
        this.haltedPath = storePath.resolveSibling(storePath.getFileName() + ".halted");
        this.logger = logger;
        ThreadFactory factory = runnable -> {
            Thread t = new Thread(runnable, "fugu-plaza-store");
            t.setDaemon(true);
            return t;
        };
        this.writer = Executors.newSingleThreadExecutor(factory);
        if (loadNow) {
            load();
        } else {
            // OFF時はディスク上の plaza.yml に一切触れない（.bak/.halted を新規生成しない）。
            healthy = false;
            synchronized (stateLock) {
                current = emptySnapshot();
            }
        }
    }

    private static SnapshotData emptySnapshot() {
        return new SnapshotData(Map.of(), Map.of(), Map.of(), 0L);
    }

    public Path storePath() {
        return storePath;
    }

    public Path haltedPath() {
        return haltedPath;
    }

    public boolean isHealthy() {
        return healthy;
    }

    public void setOnUnhealthyCallback(Runnable callback) {
        this.unhealthyCallback = callback;
    }

    /** 稼働中に不健全化へ遷移した際、登録済みコールバックを一度だけ例外安全に呼ぶ。 */
    private void markUnhealthy() {
        healthy = false;
        Runnable callback = unhealthyCallback;
        if (callback == null || !unhealthyNotified.compareAndSet(false, true)) {
            return;
        }
        try {
            callback.run();
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "plaza store unhealthy callback failed", ex);
        }
    }

    public boolean isIntakeClosed() {
        return intakeClosed.get();
    }

    // ------------------------------------------------------------------ load

    /**
     * Strict load with original preservation. Calling it again after construction is
     * idempotent for healthy files and keeps a halted store halted for corrupt ones.
     */
    public void load() {
        if (Files.exists(haltedPath)) {
            // 初回破損時に .corrupt-*.bak は作成済み。再ロードでバックアップを増殖させない
            // （PlazaOwnershipStore と同じ挙動）。原本は保持したまま停止する。
            markUnhealthy();
            synchronized (stateLock) {
                current = emptySnapshot();
            }
            logger.warning("plaza.yml.halted latch present; plaza store halted (original preserved)");
            return;
        }
        if (!Files.exists(storePath)) {
            healthy = true;
            unhealthyNotified.set(false);
            synchronized (stateLock) {
                current = emptySnapshot();
            }
            return;
        }
        SnapshotData parsed;
        try {
            parsed = parseStrict(Files.readString(storePath, StandardCharsets.UTF_8));
        } catch (Exception ex) {
            logger.log(Level.WARNING, "Corrupt plaza.yml; preserving original and halting", ex);
            backupCorruptCopy();
            latchHalted("corrupt plaza.yml");
            markUnhealthy();
            synchronized (stateLock) {
                current = emptySnapshot();
            }
            return;
        }
        healthy = true;
        unhealthyNotified.set(false);
        synchronized (stateLock) {
            current = parsed;
        }
    }

    // ------------------------------------------------------------------ kit state machine

    public KitClaimRecord kitRecord(UUID playerId) {
        if (playerId == null) {
            return NONE_RECORD;
        }
        KitClaimRecord record = current.kits().get(playerId);
        return record != null ? record : NONE_RECORD;
    }

    /** New claims may start only from NONE or CERTAIN_UNDELIVERED on a healthy, open store. */
    public boolean canStartKitClaim(UUID playerId) {
        if (playerId == null || !healthy || intakeClosed.get()) {
            return false;
        }
        KitClaimState state = kitRecord(playerId).state();
        return state == KitClaimState.NONE || state == KitClaimState.CERTAIN_UNDELIVERED;
    }

    public CompletableFuture<Boolean> beginKitClaimPending(UUID playerId, String opId, int generation) {
        if (!validOp(playerId, opId, generation)) {
            return CompletableFuture.completedFuture(false);
        }
        return submit(Boolean.FALSE, state -> {
            KitClaimRecord cur = state.kits.getOrDefault(playerId, NONE_RECORD);
            if (cur.state() != KitClaimState.NONE && cur.state() != KitClaimState.CERTAIN_UNDELIVERED) {
                return new Outcome<>(false, false);
            }
            state.kits.put(playerId, new KitClaimRecord(
                    KitClaimState.PENDING, opId, generation, System.currentTimeMillis()));
            return new Outcome<>(true, true);
        });
    }

    public CompletableFuture<Boolean> completeKitClaimed(UUID playerId, String opId, int generation) {
        return kitTransition(playerId, opId, generation, KitClaimState.CLAIMED);
    }

    public CompletableFuture<Boolean> abortKitCertainlyUndelivered(
            UUID playerId, String opId, int generation) {
        return kitTransition(playerId, opId, generation, KitClaimState.CERTAIN_UNDELIVERED);
    }

    public CompletableFuture<Boolean> markKitUnknownHalted(UUID playerId, String opId, int generation) {
        return kitTransition(playerId, opId, generation, KitClaimState.UNKNOWN_HALTED);
    }

    private CompletableFuture<Boolean> kitTransition(
            UUID playerId, String opId, int generation, KitClaimState target) {
        if (!validOp(playerId, opId, generation)) {
            return CompletableFuture.completedFuture(false);
        }
        return submit(Boolean.FALSE, state -> {
            KitClaimRecord cur = state.kits.getOrDefault(playerId, NONE_RECORD);
            if (cur.state() != KitClaimState.PENDING
                    || !cur.opId().equals(opId) || cur.generation() != generation) {
                return new Outcome<>(false, false);
            }
            state.kits.put(playerId, new KitClaimRecord(
                    target, opId, generation, System.currentTimeMillis()));
            return new Outcome<>(true, true);
        });
    }

    private static boolean validOp(UUID playerId, String opId, int generation) {
        return playerId != null && opId != null && !opId.isBlank() && generation >= 0;
    }

    // ------------------------------------------------------------------ return pos

    public Optional<ReturnPos> returnPos(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(current.returns().get(playerId));
    }

    public CompletableFuture<Boolean> saveReturnPos(UUID playerId, ReturnPos pos) {
        if (playerId == null || !isValidReturnPos(pos)) {
            return CompletableFuture.completedFuture(false);
        }
        return submit(Boolean.FALSE, state -> {
            state.returns.put(playerId, pos);
            return new Outcome<>(true, true);
        });
    }

    public CompletableFuture<Boolean> clearReturnPos(UUID playerId, String opId) {
        if (playerId == null || opId == null || opId.isBlank()) {
            return CompletableFuture.completedFuture(false);
        }
        return submit(Boolean.FALSE, state -> {
            ReturnPos cur = state.returns.get(playerId);
            if (cur == null) {
                return new Outcome<>(true, false);
            }
            if (!cur.opId().equals(opId)) {
                return new Outcome<>(false, false);
            }
            state.returns.remove(playerId);
            return new Outcome<>(true, true);
        });
    }

    static boolean isValidReturnPos(ReturnPos pos) {
        return pos != null && pos.worldUid() != null && !pos.worldName().isBlank()
                && Double.isFinite(pos.x()) && Double.isFinite(pos.y()) && Double.isFinite(pos.z())
                && Float.isFinite(pos.yaw()) && Float.isFinite(pos.pitch())
                && !pos.opId().isBlank() && pos.generation() >= 0 && pos.savedAtMs() >= 0;
    }

    // ------------------------------------------------------------------ practice

    public int practiceAttemptsUsed(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        PracticeRecord record = current.practices().get(playerId);
        return record != null ? record.usedCount() : 0;
    }

    /**
     * Atomically reserves one practice attempt. On success returns the new count
     * ({@code 1..maxAttempts}, capped at {@link #MAX_PRACTICE_ATTEMPTS}); at the cap, on
     * invalid input, or on an unhealthy/closed store returns {@code -1} without writing.
     */
    public CompletableFuture<Integer> reservePracticeAttempt(
            UUID playerId, String opId, int generation, int maxAttempts) {
        if (!validOp(playerId, opId, generation) || maxAttempts <= 0) {
            return CompletableFuture.completedFuture(-1);
        }
        int effectiveMax = Math.min(maxAttempts, MAX_PRACTICE_ATTEMPTS);
        return submit(-1, state -> {
            PracticeRecord cur = state.practices.getOrDefault(playerId, EMPTY_PRACTICE);
            if (cur.usedCount() >= effectiveMax) {
                return new Outcome<>(-1, false);
            }
            int next = cur.usedCount() + 1;
            state.practices.put(playerId, new PracticeRecord(
                    next, opId, generation, System.currentTimeMillis()));
            return new Outcome<>(next, true);
        });
    }

    // ------------------------------------------------------------------ writer core

    private <T> CompletableFuture<T> submit(T failureValue, Mutator<T> mutator) {
        if (!healthy || intakeClosed.get()) {
            return CompletableFuture.completedFuture(failureValue);
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        Runnable task = () -> {
            if (!healthy) {
                future.complete(failureValue);
                return;
            }
            Outcome<T> outcome;
            SnapshotData base;
            MutableState candidateState;
            synchronized (stateLock) {
                base = current;
                candidateState = new MutableState(base);
            }
            try {
                outcome = mutator.apply(candidateState);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "plaza store mutation rejected", ex);
                future.complete(failureValue);
                return;
            }
            if (outcome == null) {
                future.complete(failureValue);
                return;
            }
            if (!outcome.changed()) {
                future.complete(outcome.value());
                return;
            }
            SnapshotData candidate = candidateState.toSnapshot(base.writeSeq() + 1);
            if (!persistAndVerify(candidate)) {
                latchHalted("plaza.yml write failed");
                markUnhealthy();
                future.complete(failureValue);
                return;
            }
            synchronized (stateLock) {
                current = candidate;
            }
            future.complete(outcome.value());
        };
        try {
            writer.execute(task);
        } catch (RejectedExecutionException ex) {
            // Writer already shut down. Never fall back to a caller-thread write; only a
            // shutdown that bypassed closeIntakeAndShutdown counts as a health failure.
            if (!intakeClosed.get()) {
                latchHalted("plaza writer shut down unexpectedly");
                markUnhealthy();
            }
            future.complete(failureValue);
        }
        return future;
    }

    /**
     * Closes intake first, then waits only for already-queued writes to finish.
     * On timeout the writer keeps running as a daemon; the calling thread never
     * overwrites the file itself.
     */
    public void closeIntakeAndShutdown(long awaitTimeoutMs) {
        intakeClosed.set(true);
        writer.shutdown();
        if (awaitTimeoutMs <= 0) {
            return;
        }
        try {
            writer.awaitTermination(awaitTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        closeIntakeAndShutdown(5000L);
    }

    private boolean persistAndVerify(SnapshotData candidate) {
        String content = buildYaml(candidate);
        Path parent = storePath.getParent();
        try {
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
        } catch (IOException ex) {
            logger.log(Level.SEVERE, "Failed to create plaza store directory", ex);
            return false;
        }
        Path tmp = storePath.resolveSibling(storePath.getFileName() + ".tmp");
        try {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream fos = new FileOutputStream(tmp.toFile());
                    FileChannel channel = fos.getChannel()) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            Files.move(tmp, storePath,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            // No non-atomic fallback, ever.
            logger.log(Level.SEVERE, "ATOMIC_MOVE not supported for plaza.yml", ex);
            deleteQuietly(tmp);
            return false;
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.SEVERE, "Failed to write plaza.yml atomically", ex);
            deleteQuietly(tmp);
            return false;
        }
        SnapshotData readBack;
        try {
            readBack = parseStrict(Files.readString(storePath, StandardCharsets.UTF_8));
        } catch (Exception ex) {
            logger.log(Level.SEVERE, "plaza.yml read-back verification failed", ex);
            return false;
        }
        if (readBack.writeSeq() != candidate.writeSeq()) {
            logger.severe("plaza.yml read-back write-seq mismatch: expected "
                    + candidate.writeSeq() + " but read " + readBack.writeSeq());
            return false;
        }
        return true;
    }

    private static void deleteQuietly(Path tmp) {
        try {
            Files.deleteIfExists(tmp);
        } catch (IOException ignored) {
            // Best-effort temp cleanup; the failure outcome is already latched by the caller.
        }
    }

    // ------------------------------------------------------------------ (de)serialization

    private static String buildYaml(SnapshotData snapshot) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("schema-version", SCHEMA_VERSION);
        yaml.set("config-generation", CONFIG_GENERATION);
        yaml.set("write-seq", snapshot.writeSeq());
        Set<UUID> ids = new TreeSet<>(Comparator.comparing(UUID::toString));
        ids.addAll(snapshot.kits().keySet());
        ids.addAll(snapshot.returns().keySet());
        ids.addAll(snapshot.practices().keySet());
        for (UUID id : ids) {
            String base = "players." + id;
            KitClaimRecord kit = snapshot.kits().getOrDefault(id, NONE_RECORD);
            yaml.set(base + ".kit-state", kit.state().name());
            yaml.set(base + ".kit-op-id", kit.opId());
            yaml.set(base + ".kit-generation", kit.generation());
            yaml.set(base + ".kit-updated-at", kit.updatedAtMs());
            PracticeRecord practice = snapshot.practices().getOrDefault(id, EMPTY_PRACTICE);
            yaml.set(base + ".practice-used", practice.usedCount());
            yaml.set(base + ".practice-last-op-id", practice.lastOpId());
            yaml.set(base + ".practice-generation", practice.generation());
            yaml.set(base + ".practice-updated-at", practice.updatedAtMs());
            ReturnPos ret = snapshot.returns().get(id);
            if (ret != null) {
                yaml.set(base + ".return-pos.world-uid", ret.worldUid().toString());
                yaml.set(base + ".return-pos.world-name", ret.worldName());
                yaml.set(base + ".return-pos.x", ret.x());
                yaml.set(base + ".return-pos.y", ret.y());
                yaml.set(base + ".return-pos.z", ret.z());
                yaml.set(base + ".return-pos.yaw", (double) ret.yaw());
                yaml.set(base + ".return-pos.pitch", (double) ret.pitch());
                yaml.set(base + ".return-pos.op-id", ret.opId());
                yaml.set(base + ".return-pos.generation", ret.generation());
                yaml.set(base + ".return-pos.saved-at", ret.savedAtMs());
            }
        }
        return yaml.saveToString();
    }

    private static SnapshotData parseStrict(String content) {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(content);
        } catch (Exception ex) {
            throw new IllegalArgumentException("unparseable plaza.yml", ex);
        }
        if (requireIntegral(yaml, "schema-version") != SCHEMA_VERSION) {
            throw new IllegalArgumentException("plaza.yml schema-version != 1");
        }
        if (requireIntegral(yaml, "config-generation") != CONFIG_GENERATION) {
            throw new IllegalArgumentException("plaza.yml config-generation != 1");
        }
        long seq = 0L;
        if (yaml.isSet("write-seq")) {
            seq = requireIntegral(yaml, "write-seq");
            if (seq < 0) {
                throw new IllegalArgumentException("plaza.yml write-seq < 0: " + seq);
            }
        }
        Map<UUID, KitClaimRecord> kits = new HashMap<>();
        Map<UUID, ReturnPos> returns = new HashMap<>();
        Map<UUID, PracticeRecord> practices = new HashMap<>();
        if (!yaml.isSet("players")) {
            return new SnapshotData(Map.copyOf(kits), Map.copyOf(returns),
                    Map.copyOf(practices), seq);
        }
        ConfigurationSection players = yaml.getConfigurationSection("players");
        if (players == null) {
            throw new IllegalArgumentException("plaza.yml players is not a section");
        }
        for (String key : players.getKeys(false)) {
            UUID playerId = PlazaOwnershipStore.parseCanonicalUuidOrNull(key);
            if (playerId == null) {
                throw new IllegalArgumentException("plaza.yml player key is not a UUID: " + key);
            }
            ConfigurationSection sec = players.getConfigurationSection(key);
            if (sec == null) {
                throw new IllegalArgumentException("plaza.yml player entry is not a section: " + key);
            }
            kits.put(playerId, parseKit(sec));
            practices.put(playerId, parsePractice(sec));
            ReturnPos ret = parseReturnPos(sec);
            if (ret != null) {
                returns.put(playerId, ret);
            }
        }
        return new SnapshotData(Map.copyOf(kits), Map.copyOf(returns),
                Map.copyOf(practices), seq);
    }

    private static KitClaimRecord parseKit(ConfigurationSection sec) {
        KitClaimState state = KitClaimState.NONE;
        if (sec.isSet("kit-state")) {
            Object raw = sec.get("kit-state");
            if (!(raw instanceof String text)) {
                throw new IllegalArgumentException("kit-state is not a string: " + raw);
            }
            try {
                state = KitClaimState.valueOf(text);
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("unknown kit-state: " + text, ex);
            }
        }
        String opId = optionalString(sec, "kit-op-id");
        int generation = optionalNonNegativeInt(sec, "kit-generation");
        long updatedAt = optionalNonNegativeLong(sec, "kit-updated-at");
        if ((state == KitClaimState.PENDING || state == KitClaimState.CLAIMED
                || state == KitClaimState.UNKNOWN_HALTED) && opId.isBlank()) {
            throw new IllegalArgumentException("kit-state " + state + " requires a non-empty opId");
        }
        return new KitClaimRecord(state, opId, generation, updatedAt);
    }

    private static PracticeRecord parsePractice(ConfigurationSection sec) {
        int used = 0;
        if (sec.isSet("practice-used")) {
            long value = requireIntegral(sec, "practice-used");
            if (value < 0 || value > MAX_PRACTICE_ATTEMPTS) {
                throw new IllegalArgumentException("practice-used out of range 0..3: " + value);
            }
            used = (int) value;
        }
        return new PracticeRecord(used, optionalString(sec, "practice-last-op-id"),
                optionalNonNegativeInt(sec, "practice-generation"),
                optionalNonNegativeLong(sec, "practice-updated-at"));
    }

    private static ReturnPos parseReturnPos(ConfigurationSection sec) {
        if (!sec.isSet("return-pos")) {
            return null;
        }
        ConfigurationSection ret = sec.getConfigurationSection("return-pos");
        if (ret == null) {
            throw new IllegalArgumentException("return-pos is not a section");
        }
        UUID worldUid = PlazaOwnershipStore.requireCanonicalUuid(
                ret.get("world-uid"), "return-pos.world-uid");
        Object nameValue = ret.get("world-name");
        if (!(nameValue instanceof String worldName) || worldName.isBlank()) {
            throw new IllegalArgumentException("return-pos.world-name missing/invalid");
        }
        double x = requireFiniteDouble(ret, "x");
        double y = requireFiniteDouble(ret, "y");
        double z = requireFiniteDouble(ret, "z");
        double yaw = requireFiniteDouble(ret, "yaw");
        double pitch = requireFiniteDouble(ret, "pitch");
        return new ReturnPos(worldUid, worldName, x, y, z, (float) yaw, (float) pitch,
                optionalString(ret, "op-id"),
                optionalNonNegativeInt(ret, "generation"),
                optionalNonNegativeLong(ret, "saved-at"));
    }

    private static String optionalString(ConfigurationSection sec, String path) {
        if (!sec.isSet(path)) {
            return "";
        }
        Object raw = sec.get(path);
        if (!(raw instanceof String text)) {
            throw new IllegalArgumentException(path + " is not a string: " + raw);
        }
        return text;
    }

    private static int optionalNonNegativeInt(ConfigurationSection sec, String path) {
        if (!sec.isSet(path)) {
            return 0;
        }
        long value = requireIntegral(sec, path);
        if (value < 0 || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(path + " out of range: " + value);
        }
        return (int) value;
    }

    private static long optionalNonNegativeLong(ConfigurationSection sec, String path) {
        if (!sec.isSet(path)) {
            return 0L;
        }
        long value = requireIntegral(sec, path);
        if (value < 0) {
            throw new IllegalArgumentException(path + " < 0: " + value);
        }
        return value;
    }

    private static double requireFiniteDouble(ConfigurationSection sec, String path) {
        Object raw = sec.get(path);
        if (!(raw instanceof Number number)) {
            throw new IllegalArgumentException(path + " missing or not a number: " + raw);
        }
        double value = number.doubleValue();
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(path + " is not finite: " + value);
        }
        return value;
    }

    private static long requireIntegral(ConfigurationSection sec, String path) {
        Object value = sec.get(path);
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException(path + " missing or not a number: " + value);
        }
        return PlazaOwnershipStore.integralValue(number, path);
    }

    // ------------------------------------------------------------------ halt handling

    private void backupCorruptCopy() {
        if (!Files.exists(storePath)) {
            return;
        }
        Path backup = storePath.resolveSibling(
                storePath.getFileName() + ".corrupt-" + System.currentTimeMillis() + ".bak");
        try {
            Files.copy(storePath, backup, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "Failed to back up corrupt plaza.yml", ex);
        }
    }

    private void latchHalted(String reason) {
        try {
            Path parent = haltedPath.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            Files.writeString(haltedPath,
                    reason + "\n" + System.currentTimeMillis() + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
        } catch (IOException ex) {
            logger.log(Level.SEVERE, "Failed to write plaza.yml.halted latch", ex);
        }
    }
}
