package dev.fugu.playerux;

import java.nio.file.FileAlreadyExistsException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Deque;
import java.util.HashSet;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Durable atomic YAML store ({@code plugins/FuguPlayerUx/pets.yml}) for pets, Soul Sanctuary, and UI prefs. */
public final class PetRegistryStore {
    private record OwnerPrefs(boolean hudEnabled, boolean classicPreferred) {
        static final OwnerPrefs DEFAULT = new OwnerPrefs(true, false);
    }

    private static final Set<String> KNOWN_ROOT_KEYS = Set.of("owners", "pets");
    private static final Set<String> KNOWN_OWNER_KEYS =
            Set.of("hud-enabled", "classic-preferred");
    private static final Set<String> KNOWN_PET_KEYS =
            Set.of(
                    "owner",
                    "species",
                    "name",
                    "bond-level",
                    "bond-xp",
                    "behavior",
                    "in-soul",
                    "sitting",
                    "backpack",
                    "last-hp",
                    "last-max-hp",
                    "last-world",
                    "last-x",
                    "last-y",
                    "last-z",
                    "last-treat-at-ms",
                    "died-at-ms",
                    "created-at-ms",
                    "appearance",
                    "soul-gear",
                    "awakening-stars",
                    "personality",
                    "build-path",
                    "selected-nodes",
                    "owned-accessories",
                    "equipped-accessories",
                    "happy-until-ms",
                    "last-petted-at-ms",
                    "archived");

    private final JavaPlugin plugin;
    private final Path storePath;
    private final Logger logger;
    private final Object writeLock = new Object();
    private final AtomicLong saveSeq = new AtomicLong(0L);
    private final long[] lastWrittenSeq = {0L};
    private final ConcurrentHashMap<UUID, PetRecord> byPetId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, OwnerPrefs> ownerPrefs = new ConcurrentHashMap<>();
    private volatile boolean loadBlocked;
    private volatile String loadIssue;
    private volatile Path lastPreservedCopy;
    private final AtomicLong loadGeneration = new AtomicLong(0L);
    private final PetOperationJournal operationJournal;
    private volatile boolean loadFinished;
    private volatile boolean writeHeld;

    /** Package-private seam for tests: must use ATOMIC_MOVE and never fall back. */
    @FunctionalInterface
    interface AtomicMover {
        void move(Path tmp, Path target) throws IOException;
    }

    static volatile AtomicMover atomicMover =
            (tmp, target) ->
                    Files.move(
                            tmp,
                            target,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);

    public PetRegistryStore(JavaPlugin plugin) {
        this(plugin, plugin.getDataFolder().toPath().resolve("pets.yml"), plugin.getLogger());
    }

    public PetRegistryStore(Path storePath) {
        this(null, storePath, Logger.getLogger(PetRegistryStore.class.getName()));
    }

    private PetRegistryStore(JavaPlugin plugin, Path storePath, Logger logger) {
        this.plugin = plugin;
        this.storePath = storePath;
        this.logger = logger;
        this.operationJournal =
                new PetOperationJournal(storePath.resolveSibling("pet-ops.tsv"), logger);
        load();
    }

    /**
     * True before the initial load finished, after an incomplete load, when the operation
     * journal is degraded, or while the store is write-held (unresolved UNKNOWN operation or
     * a failed save). Read-only queries remain available in all of these states.
     */
    public boolean isWriteBlocked() {
        return !loadFinished
                || loadBlocked
                || isOpsDegraded()
                || writeHeld
                || (operationJournal != null && operationJournal.hasHeldUnknown());
    }

    /** True only when the initial load completed cleanly and no hold/degradation is active. */
    public boolean isInitialized() {
        return loadFinished && !loadBlocked && !isOpsDegraded() && !isWriteHeld();
    }

    public boolean isOpsDegraded() {
        return operationJournal != null && operationJournal.isOpsDegraded();
    }

    /** True while an unresolved UNKNOWN operation or a failed save holds all ledger writes. */
    public boolean isWriteHeld() {
        return writeHeld || (operationJournal != null && operationJournal.hasHeldUnknown());
    }

    /** Holds every subsequent ledger write (persisted only via a verified manual repair + restart). */
    void holdWrites(String fixedReason) {
        // Serialized on the shared dispatch boundary (Dot audit 6856449a): setting the write
        // hold invalidates every in-flight pet gate read, so it must not interleave with gate
        // evaluation + post start. Lock order: DISPATCH_BOUNDARY outermost (never acquired
        // while holding this store's writeLock or the journal lock — call sites invoke this
        // only after their journal/store operations have returned).
        synchronized (EconomyClient.DISPATCH_BOUNDARY) {
            if (!writeHeld) {
                writeHeld = true;
                logger.log(
                        Level.WARNING,
                        "Holding pets registry writes (" + fixedReason + "); ledger-dependent changes are refused");
            }
        }
    }

    public long currentGeneration() {
        return loadGeneration.get();
    }

    public PetOperationJournal operationJournal() {
        return operationJournal;
    }

    public String loadIssue() {
        return loadIssue;
    }

    /** True when the in-memory ledger may be mutated and persisted (initialized, not blocked/held). */
    public boolean isLedgerWritable() {
        return !isWriteBlocked();
    }

    /** Verified non-overwriting preservation copy created by this instance, if any. */
    public Path lastPreservedCopy() {
        return lastPreservedCopy;
    }

    private boolean refuseMutation(String operation) {
        if (!isWriteBlocked()) {
            return false;
        }
        logger.log(
                Level.WARNING,
                "Refusing to mutate pets registry (" + operation + "); ledger is not writable: "
                        + loadIssue);
        return true;
    }

    public PetRecord getPet(UUID petId) {
        if (petId == null) {
            return null;
        }
        return byPetId.get(petId);
    }

    public List<PetRecord> petsOf(UUID ownerId) {
        if (ownerId == null) {
            return List.of();
        }
        List<PetRecord> out = new ArrayList<>();
        for (PetRecord record : byPetId.values()) {
            if (ownerId.equals(record.ownerId())) {
                out.add(record);
            }
        }
        out.sort(
                Comparator.comparing(PetRecord::inSoul)
                        .thenComparingLong(PetRecord::createdAtMs)
                        .thenComparing(r -> r.petId().toString()));
        return out;
    }

    public int totalCount(UUID ownerId) {
        if (ownerId == null) {
            return 0;
        }
        int count = 0;
        for (PetRecord record : byPetId.values()) {
            if (ownerId.equals(record.ownerId())) {
                count++;
            }
        }
        return count;
    }

    public int aliveCount(UUID ownerId) {
        if (ownerId == null) {
            return 0;
        }
        int count = 0;
        for (PetRecord record : byPetId.values()) {
            if (ownerId.equals(record.ownerId()) && !record.inSoul() && !record.archived()) {
                count++;
            }
        }
        return count;
    }

    /** Count of non-archived registered pets (counts against {@code max-pets-per-player}). */
    public int activeRegisteredCount(UUID ownerId) {
        if (ownerId == null) {
            return 0;
        }
        int count = 0;
        for (PetRecord record : byPetId.values()) {
            if (ownerId.equals(record.ownerId()) && !record.archived()) {
                count++;
            }
        }
        return count;
    }

    /** Count of archived (hidden from list) pets. */
    public int archivedCount(UUID ownerId) {
        if (ownerId == null) {
            return 0;
        }
        int count = 0;
        for (PetRecord record : byPetId.values()) {
            if (ownerId.equals(record.ownerId()) && record.archived()) {
                count++;
            }
        }
        return count;
    }

    /** No-op (state unchanged) when the ledger is load-blocked. */
    public void putPet(PetRecord record) {
        if (record == null || refuseMutation("putPet")) {
            return;
        }
        byPetId.put(record.petId(), record);
    }

    /** Returns null without mutating when the ledger is load-blocked. */
    public PetRecord removePet(UUID petId) {
        if (petId == null || refuseMutation("removePet")) {
            return null;
        }
        return byPetId.remove(petId);
    }

    /** Returns null without mutating when the ledger is load-blocked. */
    public PetRecord replacePetId(UUID oldPetId, UUID newPetId) {
        if (oldPetId == null || newPetId == null || refuseMutation("replacePetId")) {
            return null;
        }
        if (oldPetId.equals(newPetId)) {
            return byPetId.get(oldPetId);
        }
        PetRecord existing = byPetId.remove(oldPetId);
        if (existing == null) {
            return null;
        }
        existing.setPetId(newPetId);
        byPetId.put(newPetId, existing);
        return existing;
    }

    public boolean isHudEnabled(UUID ownerId) {
        if (ownerId == null) {
            return true;
        }
        return ownerPrefs.getOrDefault(ownerId, OwnerPrefs.DEFAULT).hudEnabled();
    }

    /**
     * Legacy HUD preference setter kept with its original {@code boolean} signature (§8.5 L413
     * public-compatibility rule). Approved effect callers must use
     * {@link #setHudEnabledWithResult} and treat only its confirmed-save result as success; this
     * legacy entry point delegates to that result boundary.
     */
    public boolean setHudEnabled(UUID ownerId, boolean enabled) {
        return setHudEnabledWithResult(ownerId, enabled);
    }

    /**
     * Applies and confirmed-saves the HUD preference. Returns {@code true} only when the requested
     * value was actually applied and saved (§8.5: the result must be explicit — a fetched current
     * value or a queued intent is never success). When the ledger is not writable, or the save
     * fails (in-memory change reverted), returns {@code false} regardless of the current value.
     */
    public boolean setHudEnabledWithResult(UUID ownerId, boolean enabled) {
        if (ownerId == null) {
            return false;
        }
        if (refuseMutation("setHudEnabled")) {
            return false;
        }
        OwnerPrefs previous = ownerPrefs.get(ownerId);
        ownerPrefs.compute(ownerId, (id, cur) -> {
            OwnerPrefs base = cur == null ? OwnerPrefs.DEFAULT : cur;
            return new OwnerPrefs(enabled, base.classicPreferred());
        });
        if (!saveSyncWithResult()) {
            if (previous == null) {
                ownerPrefs.remove(ownerId);
            } else {
                ownerPrefs.put(ownerId, previous);
            }
            return false;
        }
        return true;
    }

    public boolean isClassicPreferred(UUID ownerId) {
        if (ownerId == null) {
            return false;
        }
        return ownerPrefs.getOrDefault(ownerId, OwnerPrefs.DEFAULT).classicPreferred();
    }

    /**
     * Legacy classic-mode preference setter restored to its original {@code void} signature
     * (§8.5 L413: the public {@code void} form is kept for compatibility and discards the result;
     * it must never be read as success). Approved effect callers must use
     * {@link #setClassicPreferredWithResult} instead.
     */
    public void setClassicPreferred(UUID ownerId, boolean classicPreferred) {
        setClassicPreferredWithResult(ownerId, classicPreferred);
    }

    /**
     * Applies and confirmed-saves the classic-mode preference, returning {@code true} only when
     * applied and saved (§8.5 explicit-result rule, same as {@link #setHudEnabledWithResult}).
     * No-op (state unchanged, {@code false} returned) when the ledger is not writable; on a
     * confirmed-save failure the in-memory change is reverted and {@code false} is returned.
     */
    public boolean setClassicPreferredWithResult(UUID ownerId, boolean classicPreferred) {
        if (ownerId == null || refuseMutation("setClassicPreferred")) {
            return false;
        }
        OwnerPrefs previous = ownerPrefs.get(ownerId);
        ownerPrefs.compute(ownerId, (id, cur) -> {
            OwnerPrefs base = cur == null ? OwnerPrefs.DEFAULT : cur;
            return new OwnerPrefs(base.hudEnabled(), classicPreferred);
        });
        if (!saveSyncWithResult()) {
            if (previous == null) {
                ownerPrefs.remove(ownerId);
            } else {
                ownerPrefs.put(ownerId, previous);
            }
            return false;
        }
        return true;
    }

    private boolean refuseSave(long generation) {
        if (isWriteBlocked() || generation != loadGeneration.get()) {
            logger.log(
                    Level.WARNING,
                    "Refusing to save pets registry; ledger is not writable: " + loadIssue);
            return true;
        }
        return false;
    }

    /**
     * Legacy asynchronous save restored to its original {@code void} signature (§8.5 L413).
     * The result is discarded here, so queueing a save through this entry point is never
     * success evidence; approved effect callers must use {@link #saveAsyncWithResult} and
     * confirm only after its future completes {@code true}.
     */
    public void saveAsync() {
        saveAsyncWithResult();
    }

    /**
     * Queues an asynchronous save and returns a future that completes only with the actual
     * write result. A failed write holds subsequent ledger writes instead of being swallowed.
     */
    public CompletableFuture<Boolean> saveAsyncWithResult() {
        if (isWriteBlocked()) {
            logger.log(
                    Level.WARNING,
                    "Refusing to save pets registry; ledger is not writable: " + loadIssue);
            return CompletableFuture.completedFuture(false);
        }
        long seq = saveSeq.incrementAndGet();
        long generation = loadGeneration.get();
        if (refuseSave(generation)) {
            return CompletableFuture.completedFuture(false);
        }
        Snapshot snapshot = snapshot(generation);
        if (refuseSave(generation)) {
            return CompletableFuture.completedFuture(false);
        }
        if (plugin == null) {
            return CompletableFuture.completedFuture(writeSnapshot(seq, snapshot));
        }
        if (!plugin.isEnabled()) {
            return CompletableFuture.completedFuture(false);
        }
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        PluginTasks.runAsync(
                plugin,
                () -> {
                    boolean ok;
                    try {
                        ok = writeSnapshot(seq, snapshot);
                    } catch (RuntimeException ex) {
                        ok = false;
                    }
                    future.complete(ok);
                });
        return future;
    }

    /**
     * Legacy synchronous save restored to its original {@code void} signature (§8.5 L413). The
     * result is discarded here; approved effect callers must use {@link #saveSyncWithResult} so a
     * failed or refused write is never mistaken for a confirmed save.
     */
    public void saveSync() {
        saveSyncWithResult();
    }

    /**
     * Synchronous confirmed save. Returns {@code true} only when the atomic replace succeeded
     * (or a newer snapshot already superseded this one); a failure holds subsequent writes.
     */
    public boolean saveSyncWithResult() {
        if (isWriteBlocked()) {
            logger.log(
                    Level.WARNING,
                    "Refusing to save pets registry; ledger is not writable: " + loadIssue);
            return false;
        }
        long seq = saveSeq.incrementAndGet();
        long generation = loadGeneration.get();
        if (refuseSave(generation)) {
            return false;
        }
        return writeSnapshot(seq, snapshot(generation));
    }

    private void publishLoaded(
            Map<UUID, PetRecord> pets, Map<UUID, OwnerPrefs> prefs) {
        loadFinished = true;
        synchronized (writeLock) {
            byPetId.clear();
            byPetId.putAll(pets);
            ownerPrefs.clear();
            ownerPrefs.putAll(prefs);
        }
    }

    private Snapshot snapshot(long generation) {
        synchronized (writeLock) {
            List<PetRecord> pets = new ArrayList<>(byPetId.size());
            for (PetRecord record : byPetId.values()) {
                pets.add(record.copy());
            }
            Map<UUID, OwnerPrefs> prefs = new LinkedHashMap<>(ownerPrefs);
            return new Snapshot(List.copyOf(pets), Map.copyOf(prefs), generation);
        }
    }

    private boolean writeSnapshot(long seq, Snapshot snapshot) {
        if (refuseSave(snapshot.generation())) {
            return false;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, OwnerPrefs> entry : snapshot.prefs().entrySet()) {
            String base = "owners." + entry.getKey();
            yaml.set(base + ".hud-enabled", entry.getValue().hudEnabled());
            yaml.set(base + ".classic-preferred", entry.getValue().classicPreferred());
        }
        for (PetRecord pet : snapshot.pets()) {
            String base = "pets." + pet.petId();
            yaml.set(base + ".owner", pet.ownerId().toString());
            yaml.set(base + ".species", pet.species().name());
            yaml.set(base + ".name", pet.name());
            yaml.set(base + ".bond-level", pet.bondLevel());
            yaml.set(base + ".bond-xp", pet.bondXp());
            yaml.set(base + ".behavior", pet.behavior().name());
            yaml.set(base + ".in-soul", pet.inSoul());
            yaml.set(base + ".sitting", pet.sitting());
            yaml.set(base + ".backpack", pet.backpack());
            yaml.set(base + ".last-hp", pet.lastHp());
            yaml.set(base + ".last-max-hp", pet.lastMaxHp());
            yaml.set(base + ".last-world", pet.lastWorld());
            yaml.set(base + ".last-x", pet.lastX());
            yaml.set(base + ".last-y", pet.lastY());
            yaml.set(base + ".last-z", pet.lastZ());
            yaml.set(base + ".last-treat-at-ms", pet.lastTreatAtMs());
            yaml.set(base + ".died-at-ms", pet.diedAtMs());
            yaml.set(base + ".created-at-ms", pet.createdAtMs());
            for (Map.Entry<String, String> app : pet.appearance().entrySet()) {
                yaml.set(base + ".appearance." + app.getKey(), app.getValue());
            }
            yaml.set(base + ".soul-gear", new ArrayList<>(pet.soulGearBase64()));
            yaml.set(base + ".awakening-stars", pet.awakeningStars());
            yaml.set(base + ".personality", pet.personality().name());
            yaml.set(base + ".build-path", pet.buildPath().name());
            yaml.set(base + ".selected-nodes", new ArrayList<>(pet.selectedNodes()));
            yaml.set(base + ".owned-accessories", new ArrayList<>(pet.ownedAccessories()));
            yaml.set(base + ".equipped-accessories", new ArrayList<>(pet.equippedAccessories()));
            yaml.set(base + ".happy-until-ms", pet.happyUntilMs());
            yaml.set(base + ".last-petted-at-ms", pet.lastPettedAtMs());
            yaml.set(base + ".archived", pet.archived());
        }
        try {
            String content = yaml.saveToString();
            if (content == null || content.isBlank()) {
                content = "{}\n";
            }
            // Re-check block/generation immediately before the atomic replace (P3).
            if (refuseSave(snapshot.generation())) {
                return false;
            }
            boolean moved = writeAtomically(storePath, seq, lastWrittenSeq, writeLock, content);
            if (!moved) {
                // A newer snapshot already replaced the file; full-state snapshots make that
                // newer content a superset of this one, so the save is not a failure.
                return true;
            }
            // B-271 normal-save durability gate: the atomically replaced file must read back
            // byte-identical to the forced content just written. A mismatch (or a read
            // failure propagating to the catch below) holds every subsequent write and
            // reports false — a save is never silently treated as successful. The seq check
            // under writeLock keeps a concurrent newer snapshot (which verifies itself)
            // from being misread as this save's mismatch; generations/stop refusal and the
            // forced-temp + ATOMIC_MOVE inside writeAtomically are unchanged.
            boolean readBackMismatch;
            synchronized (writeLock) {
                readBackMismatch =
                        seq == lastWrittenSeq[0]
                                && !Arrays.equals(
                                        Files.readAllBytes(storePath),
                                        content.getBytes(StandardCharsets.UTF_8));
            }
            if (readBackMismatch) {
                logger.log(Level.WARNING, "Pets registry save read-back mismatch");
                holdWrites("save read-back mismatch");
                return false;
            }
            return true;
        } catch (IOException | RuntimeException ex) {
            // Exception type only: messages can echo paths or file contents.
            logger.log(
                    Level.WARNING,
                    "Failed to save pets registry (" + ex.getClass().getSimpleName() + ")");
            holdWrites("save failed");
            return false;
        }
    }

    /**
     * Atomic replace only: if the atomic move is unsupported or fails, the temp file is
     * removed and the exception propagates — never a non-atomic overwrite fallback.
     */
    static boolean writeAtomically(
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
            try {
                // P2-10: force the temp file to storage before the atomic replace so the
                // renamed ledger can never point at unwritten/partial content after a crash.
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp.toFile());
                        java.nio.channels.FileChannel channel = out.getChannel()) {
                    ByteBuffer buffer = ByteBuffer.wrap(content.getBytes(StandardCharsets.UTF_8));
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                    channel.force(true);
                }
            } catch (IOException | RuntimeException ex) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup; the original failure is what matters.
                }
                throw ex;
            }
            try {
                atomicMover.move(tmp, target);
            } catch (IOException | RuntimeException ex) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup; the original failure is what matters.
                }
                throw ex;
            }
            lastWrittenSeq[0] = seq;
            syncParentDirectoryBestEffort(parent);
            return true;
        }
    }

    /**
     * Best-effort fsync of the parent directory after the atomic replace (P2-10), mirroring
     * {@code PetOperationJournal}. Platforms that reject directory force keep the temp-file force
     * as the durability gate; failures are ignored here because the atomic replace already
     * succeeded and must not be reported as a failed save.
     */
    private static void syncParentDirectoryBestEffort(Path parent) {
        if (parent == null) {
            return;
        }
        try (java.nio.channels.FileChannel dirChannel =
                java.nio.channels.FileChannel.open(parent, java.nio.file.StandardOpenOption.READ)) {
            dirChannel.force(true);
        } catch (IOException | RuntimeException ignored) {
            // Best effort only (e.g. Windows rejects directory handles).
        }
    }

    /**
     * Reloads the ledger and advances {@code loadGeneration}. The whole load runs inside the
     * shared dispatch boundary (Dot audit 6856449a) — the same lock that adjudicates pet
     * dispatch gates and starts irreversible charge/refund posts in {@code EconomyClient} —
     * so a generation change either completes entirely before a gated post is adjudicated
     * (the gate then rejects against the new generation, zero posts) or waits until that post
     * has started (the post's later completion is held UNKNOWN against the new generation).
     *
     * <p>Lock order: {@code EconomyClient.DISPATCH_BOUNDARY} outermost, then this store's
     * {@code writeLock} / the operation journal's synchronized methods. Never acquire the
     * boundary while holding {@code writeLock} or a journal lock (the reverse order would
     * deadlock against gate evaluation, which reads journal state under the boundary).
     */
    public void load() {
        synchronized (EconomyClient.DISPATCH_BOUNDARY) {
            loadInternal();
        }
    }

    private void loadInternal() {
        boolean wasBlocked = loadBlocked;
        loadGeneration.incrementAndGet();
        Map<UUID, PetRecord> tempPets = new LinkedHashMap<>();
        Map<UUID, OwnerPrefs> tempOwners = new LinkedHashMap<>();
        if (!Files.exists(storePath)) {
            publishLoaded(tempPets, tempOwners);
            // §8.5 PET04 / §8.1 strict first-run: a missing pets.yml is a normal first run only
            // when no prior generation trace can be confirmed absent — every condition must
            // hold: no journal file/records beyond the durable INIT meta record, no corrupt
            // sibling, no interrupted snapshot temp, and a listable parent directory. Journal
            // history (even all-CONFIRMED), a fragment journal, corrupt siblings, a leftover
            // temp or an unlistable parent prove a generation existed and disappeared —
            // degrade fail-closed so no empty pets.yml is ever regenerated over it.
            if (hasHistoryWithoutLedger() || hasInterruptedSnapshotTemp()) {
                markLoadBlocked(
                        "pets.yml is missing but operation journal/corrupt history exists", null);
            } else if (!wasBlocked) {
                // Verified genuine first run (§8.1): durably initialize the operation journal
                // (INIT meta record, force + byte read-back) before the empty ledger is
                // treated as writable, so later starts can prove this generation's origin.
                // If the initialization is not durable, fail closed instead of publishing
                // an apparently clean first run.
                if (operationJournal.initializeDurable()) {
                    loadBlocked = false;
                    loadIssue = null;
                } else {
                    markLoadBlocked("first-run operation journal initialization is not durable", null);
                }
            }
            return;
        }
        // §8.1 startup gate for an existing ledger: a missing operation journal beside an
        // existing canonical ledger is an existing/unknown-provenance absence — degrade the
        // journal (opsDegraded) instead of silently recreating an empty one over the ledger.
        // Parsed rows stay readable for diagnostics, but every ledger-dependent write is
        // refused by isWriteBlocked()/isOpsDegraded() from the first read on.
        if (!Files.exists(operationJournal.journalPath())
                && !operationJournal.hasAnyRecords()
                && !operationJournal.isOpsDegraded()) {
            operationJournal.degradeForMissingJournal();
            if (loadIssue == null) {
                loadIssue = "existing pets.yml without operation journal (provenance unknown)";
            }
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(storePath);
        } catch (IOException | RuntimeException ex) {
            publishLoaded(tempPets, tempOwners);
            markLoadBlocked(
                    "Corrupt pets.yml detected; backing up before continuing: failed to read pets.yml",
                    ex);
            return;
        }
        String raw;
        try {
            raw =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes))
                            .toString();
        } catch (CharacterCodingException ex) {
            publishLoaded(tempPets, tempOwners);
            markLoadBlocked("failed to decode pets.yml as UTF-8", ex);
            return;
        }
        if (raw.isBlank()) {
            publishLoaded(tempPets, tempOwners);
            markLoadBlocked("existing pets.yml is empty", null);
            return;
        }
        if (hasDuplicateOrCollidingKey(raw)) {
            publishLoaded(tempPets, tempOwners);
            markLoadBlocked("duplicate or colliding key in pets.yml", null);
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(raw);
        } catch (InvalidConfigurationException | RuntimeException ex) {
            publishLoaded(tempPets, tempOwners);
            markLoadBlocked(
                    "Corrupt pets.yml detected; backing up before continuing: failed to parse pets.yml",
                    ex);
            return;
        }
        Set<String> rootKeys = yaml.getKeys(false);
        if (rootKeys.isEmpty()) {
            publishLoaded(tempPets, tempOwners);
            if (!raw.trim().equals("{}")) {
                markLoadBlocked("pets.yml has no root keys but is not the normal empty {}", null);
            } else if (hasInterruptedSnapshotTemp()) {
                // §8.1 generation-switch gate (DeathEscrowStore precedent): even the normal
                // empty ledger is a midway generation switch when its snapshot temp file
                // remains — degrade instead of treating it as clean.
                markLoadBlocked("interrupted snapshot temp file remains", null);
            }
            return;
        }
        int rejected = 0;
        String firstIssue = null;
        if (hasInterruptedSnapshotTemp()) {
            // §8.1 generation-switch gate: a leftover pets.yml.tmp means an atomic snapshot
            // replace was interrupted mid-write (forced temp, never renamed). Count it as a
            // rejected generation so writes stay blocked and the ledger is never trusted as
            // a clean generation; the temp is never renamed over the ledger at load either.
            rejected++;
            firstIssue = "interrupted snapshot temp file remains";
        }
        for (String key : rootKeys) {
            if (!KNOWN_ROOT_KEYS.contains(key)) {
                rejected++;
                if (firstIssue == null) {
                    firstIssue = "unknown root key";
                }
            }
        }
        if (yaml.contains("owners") && !yaml.isConfigurationSection("owners")) {
            rejected++;
            if (firstIssue == null) {
                firstIssue = "owners is not a section";
            }
        }
        if (yaml.contains("pets") && !yaml.isConfigurationSection("pets")) {
            rejected++;
            if (firstIssue == null) {
                firstIssue = "pets is not a section";
            }
        }
        ConfigurationSection ownersSec = yaml.getConfigurationSection("owners");
        if (ownersSec != null) {
            for (String ownerStr : ownersSec.getKeys(false)) {
                try {
                    UUID ownerId = requireCanonicalUuid(ownerStr, "non-canonical owner key");
                    ConfigurationSection sec = ownersSec.getConfigurationSection(ownerStr);
                    if (sec == null) {
                        throw new IllegalArgumentException("owner prefs row is not a section");
                    }
                    for (String key : sec.getKeys(false)) {
                        if (!KNOWN_OWNER_KEYS.contains(key)) {
                            throw new IllegalArgumentException("unknown key in owner prefs");
                        }
                    }
                    requireBooleanIfPresent(sec, "hud-enabled");
                    requireBooleanIfPresent(sec, "classic-preferred");
                    tempOwners.put(
                            ownerId,
                            new OwnerPrefs(
                                    sec.getBoolean("hud-enabled", true),
                                    sec.getBoolean("classic-preferred", false)));
                } catch (RuntimeException ex) {
                    rejected++;
                    if (firstIssue == null) {
                        firstIssue =
                                "corrupt owner prefs (" + ex.getClass().getSimpleName() + ")";
                    }
                    // Fixed reason + exception type only: messages/causes can echo raw UUIDs.
                    logger.log(
                            Level.WARNING,
                            "Skipping corrupt owner prefs (" + ex.getClass().getSimpleName() + ")");
                }
            }
        }
        ConfigurationSection petsSec = yaml.getConfigurationSection("pets");
        if (petsSec != null) {
            for (String petIdStr : petsSec.getKeys(false)) {
                try {
                    UUID petId = requireCanonicalUuid(petIdStr, "non-canonical pet key");
                    ConfigurationSection sec = petsSec.getConfigurationSection(petIdStr);
                    if (sec == null) {
                        throw new IllegalArgumentException("pet row is not a section");
                    }
                    for (String key : sec.getKeys(false)) {
                        if (!KNOWN_PET_KEYS.contains(key)) {
                            throw new IllegalArgumentException("unknown key in pet record");
                        }
                    }
                    Object ownerRaw = sec.get("owner");
                    if (!(ownerRaw instanceof String)) {
                        throw new IllegalArgumentException("missing or invalid owner in pet record");
                    }
                    UUID ownerId =
                            requireCanonicalUuid((String) ownerRaw, "non-canonical owner value");
                    Object speciesRaw = sec.get("species");
                    if (!(speciesRaw instanceof String)) {
                        throw new IllegalArgumentException(
                                "missing or invalid species in pet record");
                    }
                    EntityType species = EntityType.valueOf((String) speciesRaw);
                    validatePetTypes(sec);
                    String name = sec.getString("name", PetSpecies.speciesDisplayName(species));
                    int bondLevel = sec.getInt("bond-level", 1);
                    int bondXp = sec.getInt("bond-xp", 0);
                    PetBehaviorMode behavior =
                            PetBehaviorMode.fromName(sec.getString("behavior", "DEFENSIVE"));
                    boolean inSoul = sec.getBoolean("in-soul", false);
                    boolean sitting = sec.getBoolean("sitting", false);
                    boolean backpack = sec.getBoolean("backpack", false);
                    double lastHp = sec.getDouble("last-hp", 20.0d);
                    double lastMaxHp = sec.getDouble("last-max-hp", 20.0d);
                    String lastWorld = sec.getString("last-world", "world");
                    double lastX = sec.getDouble("last-x", 0.0d);
                    double lastY = sec.getDouble("last-y", 64.0d);
                    double lastZ = sec.getDouble("last-z", 0.0d);
                    long lastTreatAtMs = sec.getLong("last-treat-at-ms", 0L);
                    long diedAtMs = sec.getLong("died-at-ms", 0L);
                    long createdAtMs = sec.getLong("created-at-ms", System.currentTimeMillis());
                    Map<String, String> appearance = new LinkedHashMap<>();
                    ConfigurationSection appSec = sec.getConfigurationSection("appearance");
                    if (appSec != null) {
                        for (String k : appSec.getKeys(false)) {
                            String val = appSec.getString(k);
                            if (val != null && !val.isBlank()) {
                                appearance.put(k, val);
                            }
                        }
                    }
                    List<String> soulGear = sec.getStringList("soul-gear");
                    int awakeningStars = sec.getInt("awakening-stars", 0);
                    PetBuildCatalog.Personality personality =
                            PetBuildCatalog.Personality.fromNameOrNull(
                                    sec.getString("personality", ""));
                    PetBuildCatalog.BuildPath buildPath =
                            PetBuildCatalog.BuildPath.fromName(sec.getString("build-path", "NONE"));
                    List<String> selectedNodes = sec.getStringList("selected-nodes");
                    List<String> ownedAccessories = sec.getStringList("owned-accessories");
                    List<String> equippedAccessories = sec.getStringList("equipped-accessories");
                    long happyUntilMs = sec.getLong("happy-until-ms", 0L);
                    long lastPettedAtMs = sec.getLong("last-petted-at-ms", 0L);
                    // Enforce invariant: soul sanctuary pets are never archived
                    boolean archived = !inSoul && sec.getBoolean("archived", false);
                    PetRecord record =
                            new PetRecord(
                                    petId,
                                    ownerId,
                                    species,
                                    name,
                                    bondLevel,
                                    bondXp,
                                    behavior,
                                    inSoul,
                                    sitting,
                                    backpack,
                                    lastHp,
                                    lastMaxHp,
                                    lastWorld,
                                    lastX,
                                    lastY,
                                    lastZ,
                                    lastTreatAtMs,
                                    diedAtMs,
                                    createdAtMs,
                                    appearance,
                                    soulGear,
                                    awakeningStars,
                                    personality,
                                    buildPath,
                                    selectedNodes,
                                    ownedAccessories,
                                    equippedAccessories,
                                    happyUntilMs,
                                    lastPettedAtMs,
                                    archived);
                    tempPets.put(petId, record);
                } catch (RuntimeException ex) {
                    rejected++;
                    if (firstIssue == null) {
                        firstIssue =
                                "corrupt pet record (" + ex.getClass().getSimpleName() + ")";
                    }
                    // Fixed reason + exception type only: messages/causes can echo raw UUIDs
                    // or YAML fragments from the rejected row.
                    logger.log(
                            Level.WARNING,
                            "Skipping corrupt pet record (" + ex.getClass().getSimpleName() + ")");
                }
            }
        }
        publishLoaded(tempPets, tempOwners);
        if (rejected > 0) {
            markLoadBlocked(
                    "incomplete pets load: rejected=" + rejected + " first=" + firstIssue, null);
        } else if (!wasBlocked && !operationJournal.isOpsDegraded()) {
            // Do not clear the issue while the journal is degraded (e.g. existing ledger
            // without a journal): the store stays write-blocked via opsDegraded and the
            // fixed reason must remain visible for diagnosis.
            loadBlocked = false;
            loadIssue = null;
        }
    }

    /** True when an interrupted atomic snapshot temp ({@code pets.yml.tmp}) remains beside the ledger. */
    private boolean hasInterruptedSnapshotTemp() {
        try {
            return Files.exists(storePath.resolveSibling(storeFileName() + ".tmp"));
        } catch (RuntimeException ignored) {
            return true;
        }
    }

    /**
     * §8.5 PET04 / §8.1 strict first-run evidence check used only when {@code pets.yml} is absent.
     * True when any prior-generation trace exists: the operation journal is degraded (including
     * a fragment/header-only journal), holds any record beyond the durable INIT meta record,
     * exists as a file beyond that INIT-only journal, an interrupted snapshot temp remains, or a
     * preserved {@code .corrupt-*} sibling of the ledger exists — or when that absence cannot be
     * confirmed (existing parent directory cannot be listed). A verified first run (no journal
     * file or INIT-only journal, no other records, no corrupt siblings/temp, listable parent)
     * returns false.
     */
    private boolean hasHistoryWithoutLedger() {
        if (operationJournal == null) {
            return true;
        }
        if (operationJournal.isOpsDegraded()) {
            return true;
        }
        boolean initOnly = operationJournal.hasOnlyInitializationRecord();
        if (operationJournal.hasAnyRecords() && !initOnly) {
            return true;
        }
        try {
            if (Files.exists(operationJournal.journalPath()) && !initOnly) {
                return true;
            }
        } catch (RuntimeException ignored) {
            return true;
        }
        if (hasInterruptedSnapshotTemp()) {
            return true;
        }
        Path parent = storePath.getParent();
        if (parent == null || !Files.exists(parent)) {
            return false;
        }
        String prefix = storeFileName() + ".corrupt-";
        try (var stream = Files.list(parent)) {
            return stream.anyMatch(
                    candidate ->
                            candidate.getFileName() != null
                                    && candidate.getFileName().toString().startsWith(prefix));
        } catch (IOException | RuntimeException ex) {
            // Existence of a prior generation cannot be confirmed: fail closed (§8.5 PET04).
            return true;
        }
    }

    private static void validatePetTypes(ConfigurationSection sec) {
        requireIntIfPresent(sec, "bond-level", 1L, 1_000L);
        requireIntIfPresent(sec, "bond-xp", 0L, 10_000_000L);
        requireIntIfPresent(sec, "awakening-stars", 0L, PetBuildCatalog.MAX_AWAKENING_STARS);
        requireFiniteDoubleIfPresent(sec, "last-hp", 0.0d, true);
        requireFiniteDoubleIfPresent(sec, "last-max-hp", 0.0d, false);
        requireFiniteDoubleIfPresent(sec, "last-x", Double.NEGATIVE_INFINITY, true);
        requireFiniteDoubleIfPresent(sec, "last-y", Double.NEGATIVE_INFINITY, true);
        requireFiniteDoubleIfPresent(sec, "last-z", Double.NEGATIVE_INFINITY, true);
        requireLongIfPresent(sec, "last-treat-at-ms", 0L);
        requireLongIfPresent(sec, "died-at-ms", 0L);
        requireLongIfPresent(sec, "created-at-ms", 1L);
        requireLongIfPresent(sec, "happy-until-ms", 0L);
        requireLongIfPresent(sec, "last-petted-at-ms", 0L);
        for (String key : new String[] {"in-soul", "sitting", "backpack", "archived"}) {
            requireBooleanIfPresent(sec, key);
        }
        requireNonBlankStringIfPresent(sec, "name");
        requireNonBlankStringIfPresent(sec, "last-world");
        validateEnumIfPresent(sec, "behavior", PetBehaviorMode.class);
        validateEnumIfPresent(sec, "personality", PetBuildCatalog.Personality.class);
        validateEnumIfPresent(sec, "build-path", PetBuildCatalog.BuildPath.class);
        if (sec.getBoolean("in-soul", false) && sec.getBoolean("archived", false)) {
            throw new IllegalArgumentException("in-soul pet must not be archived");
        }
        validateSoulGearIfPresent(sec);
        int stars = intValueOrDefault(sec, "awakening-stars", 0);
        PetBuildCatalog.BuildPath buildPath = buildPathValue(sec);
        Set<String> owned = validateOwnedAccessoriesIfPresent(sec);
        validateSelectedNodesIfPresent(sec, buildPath);
        validateEquippedAccessoriesIfPresent(sec, owned, stars);
        if (sec.contains("appearance")) {
            if (!sec.isConfigurationSection("appearance")) {
                throw new IllegalArgumentException("appearance is not a section in pet record");
            }
            ConfigurationSection appSec = sec.getConfigurationSection("appearance");
            for (String key : appSec.getKeys(false)) {
                if (!(appSec.get(key) instanceof String val) || val.isBlank()) {
                    throw new IllegalArgumentException(
                            "invalid appearance value in pet record");
                }
            }
        }
    }

    private static UUID requireCanonicalUuid(String raw, String issue) {
        UUID parsed;
        try {
            parsed = UUID.fromString(raw);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException(issue, ex);
        }
        if (!parsed.toString().equals(raw)) {
            throw new IllegalArgumentException(issue);
        }
        return parsed;
    }

    private static long integralValue(Object value, String key) {
        if (value instanceof Integer || value instanceof Long) {
            return ((Number) value).longValue();
        }
        if (value instanceof java.math.BigInteger big) {
            try {
                return big.longValueExact();
            } catch (ArithmeticException ex) {
                throw new IllegalArgumentException("out-of-range " + key, ex);
            }
        }
        throw new IllegalArgumentException("non-integral " + key);
    }

    private static void requireIntIfPresent(
            ConfigurationSection sec, String key, long min, long max) {
        if (!sec.contains(key)) {
            return;
        }
        long value = integralValue(sec.get(key), key);
        if (value < min || value > max) {
            throw new IllegalArgumentException("out-of-range " + key);
        }
    }

    private static void requireLongIfPresent(ConfigurationSection sec, String key, long min) {
        if (!sec.contains(key)) {
            return;
        }
        long value = integralValue(sec.get(key), key);
        if (value < min) {
            throw new IllegalArgumentException("out-of-range " + key);
        }
    }

    private static int intValueOrDefault(ConfigurationSection sec, String key, int fallback) {
        if (!sec.contains(key)) {
            return fallback;
        }
        long value = integralValue(sec.get(key), key);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("out-of-range " + key);
        }
        return (int) value;
    }

    private static void requireFiniteDoubleIfPresent(
            ConfigurationSection sec, String key, double minInclusive, boolean minAllowed) {
        if (!sec.contains(key)) {
            return;
        }
        Object value = sec.get(key);
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) {
            throw new IllegalArgumentException("non-finite " + key);
        }
        double d = number.doubleValue();
        if (minAllowed ? d < minInclusive : d <= minInclusive) {
            throw new IllegalArgumentException("out-of-range " + key);
        }
    }

    private static void requireBooleanIfPresent(ConfigurationSection sec, String key) {
        if (sec.contains(key) && !(sec.get(key) instanceof Boolean)) {
            throw new IllegalArgumentException("non-boolean " + key);
        }
    }

    private static void requireNonBlankStringIfPresent(ConfigurationSection sec, String key) {
        if (!sec.contains(key)) {
            return;
        }
        if (!(sec.get(key) instanceof String str) || str.isBlank()) {
            throw new IllegalArgumentException("invalid " + key);
        }
    }

    private static <E extends Enum<E>> void validateEnumIfPresent(
            ConfigurationSection sec, String key, Class<E> enumType) {
        if (!sec.contains(key)) {
            return;
        }
        Object value = sec.get(key);
        if (!(value instanceof String str) || str.isBlank()) {
            throw new IllegalArgumentException("invalid " + key);
        }
        try {
            Enum.valueOf(enumType, str);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("unknown " + key + " value", ex);
        }
    }

    private static PetBuildCatalog.BuildPath buildPathValue(ConfigurationSection sec) {
        if (!sec.contains("build-path")) {
            return PetBuildCatalog.BuildPath.NONE;
        }
        return PetBuildCatalog.BuildPath.fromName(sec.getString("build-path", "NONE"));
    }

    private static List<String> stringListValue(ConfigurationSection sec, String key) {
        Object value = sec.get(key);
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("non-list " + key);
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object element : list) {
            if (!(element instanceof String str)) {
                throw new IllegalArgumentException("non-string " + key + " entry");
            }
            out.add(str);
        }
        return out;
    }

    private static void validateSoulGearIfPresent(ConfigurationSection sec) {
        if (!sec.contains("soul-gear")) {
            return;
        }
        List<String> entries = stringListValue(sec, "soul-gear");
        if (entries.size() > PetRecord.GEAR_SLOTS) {
            throw new IllegalArgumentException("soul-gear has too many entries");
        }
        for (String raw : entries) {
            if (raw.isBlank()) {
                continue;
            }
            byte[] bytes;
            try {
                bytes = Base64.getDecoder().decode(raw);
            } catch (RuntimeException ex) {
                // Generic message only: decoder messages can echo the raw entry.
                throw new IllegalArgumentException("invalid soul-gear entry");
            }
            ItemStack stack;
            try {
                stack = ItemStack.deserializeBytes(bytes);
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException("invalid soul-gear entry");
            }
            if (stack == null || stack.isEmpty() || stack.getType() == null || stack.getType().isAir()) {
                throw new IllegalArgumentException("invalid soul-gear entry");
            }
        }
    }

    private static void validateSelectedNodesIfPresent(
            ConfigurationSection sec, PetBuildCatalog.BuildPath buildPath) {
        if (!sec.contains("selected-nodes")) {
            return;
        }
        List<String> nodes = stringListValue(sec, "selected-nodes");
        if (nodes.size() > PetBuildCatalog.BUILD_TIER_COUNT) {
            throw new IllegalArgumentException("selected-nodes has too many entries");
        }
        for (int tier = 0; tier < nodes.size(); tier++) {
            String raw = nodes.get(tier);
            if (raw.isBlank()) {
                continue;
            }
            PetBuildCatalog.BuildNode node = PetBuildCatalog.BuildNode.fromNameOrNull(raw);
            if (node == null
                    || !raw.equals(node.name())
                    || buildPath == PetBuildCatalog.BuildPath.NONE
                    || node.path() != buildPath
                    || node.tierIndex() != tier) {
                throw new IllegalArgumentException("invalid selected-nodes entry");
            }
        }
    }

    private static Set<String> validateOwnedAccessoriesIfPresent(ConfigurationSection sec) {
        if (!sec.contains("owned-accessories")) {
            return Set.of();
        }
        Set<String> owned = new HashSet<>();
        for (String raw : stringListValue(sec, "owned-accessories")) {
            PetBuildCatalog.Accessory acc = exactAccessory(raw);
            if (acc == null || !owned.add(acc.name())) {
                throw new IllegalArgumentException("invalid owned-accessories entry");
            }
        }
        return owned;
    }

    private static void validateEquippedAccessoriesIfPresent(
            ConfigurationSection sec, Set<String> owned, int stars) {
        if (!sec.contains("equipped-accessories")) {
            return;
        }
        List<String> equipped = stringListValue(sec, "equipped-accessories");
        if (equipped.size() > PetBuildCatalog.accessorySlotsUnlocked(stars)) {
            throw new IllegalArgumentException("equipped-accessories exceeds unlocked slots");
        }
        Set<String> seen = new HashSet<>();
        for (String raw : equipped) {
            PetBuildCatalog.Accessory acc = exactAccessory(raw);
            if (acc == null || !seen.add(acc.name()) || !owned.contains(acc.name())) {
                throw new IllegalArgumentException("invalid equipped-accessories entry");
            }
        }
    }

    private static PetBuildCatalog.Accessory exactAccessory(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return PetBuildCatalog.Accessory.valueOf(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * Textual duplicate/collision scan over block (and simple flow) mappings. SnakeYAML
     * construction is last-wins, so raw duplicate keys and normalized collisions (case,
     * UUID spelling, integer spelling such as {@code 01}/{@code 1}) must be detected here.
     */
    static boolean hasDuplicateOrCollidingKey(String raw) {
        Deque<KeyFrame> stack = new ArrayDeque<>();
        for (String line : raw.split("\\R", -1)) {
            String stripped = line.strip();
            if (stripped.isEmpty() || stripped.startsWith("#")) {
                continue;
            }
            if (stripped.equals("---") || stripped.equals("...") || stripped.startsWith("%")) {
                continue;
            }
            if (stripped.startsWith("- ") || stripped.equals("-")) {
                continue;
            }
            int indent = 0;
            while (indent < line.length() && line.charAt(indent) == ' ') {
                indent++;
            }
            int colon = mappingColonIndex(stripped);
            if (colon <= 0) {
                continue;
            }
            String key = unquoteKey(stripped.substring(0, colon));
            while (!stack.isEmpty() && stack.peek().indent() > indent) {
                stack.pop();
            }
            if (stack.isEmpty() || stack.peek().indent() < indent) {
                stack.push(new KeyFrame(indent, new HashSet<>()));
            }
            Set<String> forms = stack.peek().forms();
            for (String form : normalizedKeyForms(key)) {
                if (!forms.add(form)) {
                    return true;
                }
            }
            String value = stripped.substring(colon + 1).strip();
            if (value.startsWith("{") && hasFlowDuplicate(value)) {
                return true;
            }
        }
        return false;
    }

    private record KeyFrame(int indent, Set<String> forms) {}

    private static int mappingColonIndex(String stripped) {
        for (int i = 0; i < stripped.length(); i++) {
            char c = stripped.charAt(i);
            if (c == ':' && (i == stripped.length() - 1 || stripped.charAt(i + 1) == ' ')) {
                return i;
            }
        }
        return -1;
    }

    private static String unquoteKey(String key) {
        String trimmed = key.strip();
        if (trimmed.length() >= 2
                && ((trimmed.startsWith("\"") && trimmed.endsWith("\""))
                        || (trimmed.startsWith("'") && trimmed.endsWith("'")))) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static Set<String> normalizedKeyForms(String key) {
        Set<String> forms = new HashSet<>();
        forms.add("k:" + key);
        forms.add("k:" + key.toLowerCase(Locale.ROOT));
        try {
            forms.add("u:" + UUID.fromString(key).toString());
        } catch (RuntimeException ignored) {
            // Not a UUID-shaped key; the exact/lowercase forms above still apply.
        }
        if (key.matches("[+-]?\\d+")) {
            try {
                forms.add("n:" + new java.math.BigInteger(key).toString());
            } catch (NumberFormatException ignored) {
                // Unreachable given the regex; kept for safety.
            }
        }
        return forms;
    }

    private static boolean hasFlowDuplicate(String value) {
        int end = value.lastIndexOf('}');
        if (end <= 0) {
            return false;
        }
        String inner = value.substring(1, end).strip();
        if (inner.isEmpty()) {
            return false;
        }
        Set<String> forms = new HashSet<>();
        for (String part : inner.split(",")) {
            int colon = part.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = unquoteKey(part.substring(0, colon));
            for (String form : normalizedKeyForms(key)) {
                if (!forms.add(form)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void markLoadBlocked(String reason, Throwable cause) {
        if (loadBlocked) {
            return;
        }
        loadBlocked = true;
        loadIssue = reason;
        Path backup = copyCorruptBestEffort();
        String message =
                "Blocking pets registry writes after incomplete load of "
                        + storeFileName()
                        + ": "
                        + reason
                        + (backup != null
                                ? " (verified preserved copy: " + backup.getFileName() + ")"
                                : " (no verified preserved copy)");
        // Only the exception type is logged: parser/decoder messages can echo file contents,
        // raw UUIDs or absolute paths (DeathEscrowStore precedent).
        logger.log(
                Level.SEVERE,
                message + (cause != null ? " cause=" + cause.getClass().getSimpleName() : ""));
    }

    private String storeFileName() {
        return storePath.getFileName() == null ? "pets.yml" : storePath.getFileName().toString();
    }

    private Path copyCorruptBestEffort() {
        try {
            if (!Files.exists(storePath)) {
                // Missing original (strict first-run degradation): nothing to preserve. Short-
                // circuit silently — no failed-copy log and no copy of a non-existent source.
                return null;
            }
            if (Files.isSymbolicLink(storePath)) {
                logger.log(Level.WARNING, "Failed to back up corrupt pets.yml: source is a link");
                return null;
            }
            byte[] source = Files.readAllBytes(storePath);
            String sourceHash = sha256Hex(source);
            // Legacy sibling name (production file is pets.yml); retained for compatibility.
            long ts = System.currentTimeMillis();
            for (int attempt = 0; attempt < 100; attempt++) {
                String suffix = attempt == 0 ? "" : "-" + attempt;
                Path backup = storePath.resolveSibling("pets.yml.corrupt-" + ts + suffix);
                try {
                    Files.copy(storePath, backup);
                } catch (FileAlreadyExistsException ex) {
                    continue;
                }
                byte[] copy = Files.readAllBytes(backup);
                byte[] sourceAfter = Files.readAllBytes(storePath);
                boolean verified =
                        copy.length == source.length
                                && sha256Hex(copy).equals(sourceHash)
                                && Arrays.equals(sourceAfter, source);
                if (!verified) {
                    try {
                        Files.deleteIfExists(backup);
                    } catch (IOException ignored) {
                        // Verification already failed; do not report success either way.
                    }
                    logger.log(Level.WARNING, "Preservation copy verification failed for pets.yml");
                    return null;
                }
                lastPreservedCopy = backup;
                return backup;
            }
            logger.log(Level.WARNING, "Failed to back up corrupt pets.yml: no free copy name");
            return null;
        } catch (IOException | RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to back up corrupt pets.yml (" + ex.getClass().getSimpleName() + ")");
            return null;
        }
    }

    private static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private record Snapshot(List<PetRecord> pets, Map<UUID, OwnerPrefs> prefs, long generation) {}
}
