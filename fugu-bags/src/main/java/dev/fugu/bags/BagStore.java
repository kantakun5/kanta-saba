package dev.fugu.bags;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * YAML-backed bag contents. Instance UUID is the source of truth.
 *
 * <p>B-271/LB01: when the startup load is incomplete (parse/read failure, unknown root or bag
 * keys, rejected bag/slot rows, unknown rarity, out-of-range slots, undecodable items, ...) the
 * original file is preserved unchanged (a best-effort {@code .corrupt-<epochMillis>} copy is made)
 * and every save path is refused for this instance instead of overwriting the original with the
 * partially loaded in-memory state.
 *
 * <p>B-271 §8.2: ledger mutations run through the persisted operation lifecycle
 * ({@code ACCEPTED -> PROCESSING -> CONFIRMED/DENIED/UNKNOWN} in {@code bags-ops.tsv}). A save
 * only counts as successful when the atomic {@code bags.yml} replacement actually completed;
 * queueing an async save is never success. Save failures and unknown outcomes hold the store
 * ({@link #isWriteHeld()}), and a degraded operation journal ({@link #isOpsDegraded()}) refuses
 * every write. Reads stay available in all three states.
 *
 * <p>B-271 Dot改訂 §8.2 (public API compatibility): the original public {@code void
 * saveSync()} / {@code void saveAsync()} signatures are preserved exactly; they delegate to the
 * result-bearing boundaries {@link #saveSyncForOperation()} / {@link #saveAsyncWithResult()}.
 * Approved in-module callers that need the outcome use the result-bearing paths only.
 *
 * <p>B-271 Dot改訂 §8.1 (startup gate): the constructor loads and reconciles the canonical
 * {@code bags.yml} with the operation journal (existence, completeness, generation, marker)
 * and applies any unresolved-op hold <em>before</em> the store is published, so
 * {@code FuguBagsPlugin} can only register listeners/tasks after the gate is in place. An
 * established journal that vanished, a generation mismatch, or journal records without a
 * canonical file degrade the journal ({@code opsDegraded}) without recreating anything;
 * canonical diagnostic reads stay available.
 */
public final class BagStore {
    private static final Set<String> KNOWN_BAG_KEYS =
            Set.of("rarity", "generation", "revision", "lock", "lock-reason", "slots");
    private static final Set<String> KNOWN_SLOT_KEYS = Set.of("count", "item-bytes");

    private final Logger logger;
    private final File storeFile;
    private final BagSnapshot.SequencedFileWriter writer;
    private final BooleanSupplier enabledCheck;
    private final Consumer<Runnable> asyncExecutor;
    private final BagOperationJournal journal;
    private final Object snapshotLock = new Object();
    /**
     * B-271 Dot改訂 §8.1: the serial boundary that adjudicates shutdown/generation loss against
     * the actual external dispatch. The final pre-effect recheck and the effect itself run
     * inside this lock, and {@link #markWriteHeld(String)} takes the same lock, so an
     * invalidation either lands entirely before dispatch (the recheck denies) or entirely
     * after it (the outcome is post-effect UNKNOWN) — never in between. Reservation alone
     * never dispatches.
     */
    private final Object dispatchLock = new Object();
    private final ConcurrentHashMap<UUID, BagInstance> bags = new ConcurrentHashMap<>();
    private long nextSeq;
    private volatile String loadIssue;
    private volatile boolean loadBlocked;
    private volatile boolean opsDegraded;
    private volatile boolean writeHeld;
    /**
     * Set at the entry of {@link #markWriteHeld(String)} before the dispatch lock is taken, so
     * an invalidation that is serialized behind an in-flight dispatch is already visible to
     * the post-effect recheck (the outcome then deterministically becomes UNKNOWN instead of
     * racing the waiting invalidator thread).
     */
    private volatile boolean holdRequested;
    private volatile String holdIssue;
    private volatile long loadGeneration;
    private volatile OpPhaseHook opPhaseHook;

    public BagStore(JavaPlugin plugin) {
        this(
                new File(plugin.getDataFolder(), "bags.yml"),
                plugin.getLogger(),
                plugin::isEnabled,
                task -> Bukkit.getScheduler().runTaskAsynchronously(plugin, task));
    }

    BagStore(File storeFile, Logger logger) {
        this(storeFile, logger, () -> false, Runnable::run);
    }

    BagStore(
            File storeFile,
            Logger logger,
            BooleanSupplier enabledCheck,
            Consumer<Runnable> asyncExecutor) {
        this(storeFile, logger, enabledCheck, asyncExecutor, BagOperationJournal.FORCE_TRUE);
    }

    BagStore(
            File storeFile,
            Logger logger,
            BooleanSupplier enabledCheck,
            Consumer<Runnable> asyncExecutor,
            BagOperationJournal.Fsync journalFsync) {
        this.storeFile = Objects.requireNonNull(storeFile, "storeFile");
        this.logger = logger == null ? Logger.getLogger(BagStore.class.getName()) : logger;
        this.enabledCheck = enabledCheck == null ? () -> false : enabledCheck;
        this.asyncExecutor = asyncExecutor == null ? Runnable::run : asyncExecutor;
        this.writer = new BagSnapshot.SequencedFileWriter(storeFile.toPath());
        Path opsPath = storeFile.toPath().resolveSibling(BagOperationJournal.FILE_NAME);
        this.journal =
                new BagOperationJournal(
                        opsPath,
                        this.logger,
                        journalFsync == null ? BagOperationJournal.FORCE_TRUE : journalFsync);
        load();
        // Startup gate (Dot改訂 §8.1): reconcile canonical + journal and durably initialize a
        // proven first run / legacy cutover before any hold is applied or the store published.
        reconcileJournalWithCanonical();
        if (journal.isDegraded()) {
            opsDegraded = true;
            logger.log(
                    Level.SEVERE,
                    "Refusing bags.yml writes because the operation journal is degraded ("
                            + journal.issue()
                            + ")");
        }
        if (journal.hasUnresolved()) {
            // Dangling ACCEPTED/PROCESSING operations were normalized to UNKNOWN by the journal
            // load; persisted UNKNOWN rows stay unresolved too. Nothing is auto-resolved or
            // re-executed: new ledger mutations are held for manual reconciliation.
            writeHeld = true;
            holdRequested = true;
            holdIssue = "unresolved-op";
            logger.log(
                    Level.SEVERE,
                    "Holding bag ledger writes because "
                            + journal.unresolvedCount()
                            + " operation(s) have an unknown outcome; manual reconciliation required");
        }
    }

    /**
     * Registers a new instance and persists it.
     *
     * <p>B-271/LB01 contract: when the startup load was incomplete ({@link #isWriteBlocked()}),
     * returns {@code null} without registering anything or attempting a save. Callers must treat
     * {@code null} as refusal (no item may be created from it).
     *
     * <p>B-271 §8.2 contract: creation runs through the operation journal
     * ({@code ACCEPTED -> PROCESSING ->} register {@code ->} synchronous confirmed save
     * {@code -> CONFIRMED}). The instance is returned only when {@code CONFIRMED}; on
     * {@code DENIED} nothing was registered, and on {@code UNKNOWN} the in-memory row may exist
     * but the store is held and callers must not issue any item from it.
     */
    public BagInstance create(BagRarity rarity) {
        if (isWriteBlocked()) {
            return null;
        }
        BagRarity effective = rarity == null ? BagRarity.COMMON : rarity;
        UUID id = UUID.randomUUID();
        BagInstance instance = new BagInstance(id, effective);
        OpResult result =
                runOperation(
                        "CREATE",
                        "bag=" + id + ";rarity=" + effective.name(),
                        List.of("EFFECT"),
                        () -> bags.put(id, instance),
                        () -> bags.get(id) == instance);
        return result.confirmed() ? instance : null;
    }

    public BagInstance get(UUID id) {
        return id == null ? null : bags.get(id);
    }

    /**
     * Removes {@code id} from memory (no save of its own).
     *
     * <p>B-271/LB01 contract: when writes are blocked this is a no-op; state is left unchanged.
     * Deletion that must be persisted goes through {@link #deleteInstance(UUID)} or the service
     * operation lifecycle instead.
     */
    public void remove(UUID id) {
        if (id != null && !isWriteBlocked()) {
            bags.remove(id);
        }
    }

    /** Direct map removal for use inside an operation effect (the executor already re-checked). */
    void removeNow(UUID id) {
        if (id != null) {
            bags.remove(id);
        }
    }

    /**
     * Direct map registration for use inside a creation operation effect (the executor already
     * re-checked). BagService registers the new instance through this seam so registration, the
     * physical shell creation/delivery, and the confirmed save all run under one journaled op.
     */
    void registerNow(BagInstance instance) {
        if (instance != null && instance.id() != null) {
            bags.put(instance.id(), instance);
        }
    }

    /**
     * Permanently removes {@code id} from memory and persists the updated store atomically.
     *
     * <p>B-271/LB01 contract: when writes are blocked, returns {@code false} without removing
     * anything or attempting a save.
     *
     * <p>B-271 §8.2 contract: returns {@code true} only when the deletion reached
     * {@code CONFIRMED} (atomic save succeeded). On {@code UNKNOWN} the row may already be gone
     * in memory but the store is held; nothing is auto-reapplied later.
     */
    public boolean deleteInstance(UUID id) {
        if (id == null || isWriteBlocked() || !bags.containsKey(id)) {
            return false;
        }
        OpResult result =
                runOperation(
                        "DELETE",
                        "bag=" + id,
                        List.of("EFFECT"),
                        () -> bags.remove(id),
                        () -> !bags.containsKey(id));
        return result.confirmed();
    }

    /**
     * Returns the instance for {@code id}, creating a placeholder when absent.
     *
     * <p>B-271/LB01 contract: when writes are blocked no placeholder is created; the existing
     * instance (possibly {@code null}) is returned unchanged.
     */
    public BagInstance getOrMissing(UUID id, BagRarity fallback) {
        if (id == null) {
            return null;
        }
        if (isWriteBlocked()) {
            return bags.get(id);
        }
        return bags.computeIfAbsent(id, key -> new BagInstance(key, fallback == null ? BagRarity.COMMON : fallback));
    }

    /**
     * B-271/LB01 + §8.2: {@code true} when any ledger write must be refused — the startup load
     * was incomplete, the operation journal is degraded, or writes are held for an unknown
     * outcome. Read queries ({@link #get}, {@link #snapshot}) stay available in every state.
     */
    public boolean isWriteBlocked() {
        return loadBlocked || isOpsDegraded() || writeHeld || holdRequested;
    }

    /** B-271/LB01: {@code true} when only the startup load was incomplete. */
    public boolean isLoadBlocked() {
        return loadBlocked;
    }

    /** B-271 §8.2: {@code true} when the operation journal is corrupt or its appends fail. */
    public boolean isOpsDegraded() {
        return opsDegraded || journal.isDegraded();
    }

    /**
     * B-271 §8.2: {@code true} when writes are held because an operation outcome is unknown
     * (save failure after a side effect, or an unresolved journal row from a previous run).
     */
    public boolean isWriteHeld() {
        return writeHeld || holdRequested;
    }

    /** B-271 §8.2: {@code true} only when a new ledger operation may be accepted right now. */
    public boolean isLedgerWritable() {
        return !isWriteBlocked();
    }

    /**
     * Startup-gate reconciliation (Dot改訂 §8.1), run in the constructor after both files were
     * loaded and before the store is published:
     *
     * <ul>
     *   <li>journal missing + marker present: established-journal loss — already degraded by
     *       the journal load; never recreated here.
     *   <li>journal missing + no marker + canonical file present (clean or not): an
     *       established canonical ledger whose journal provenance is unknown — degrade
     *       ({@code missing-journal}) without creating an empty journal and without any
     *       dependent effect. Only a true first run may initialize (next bullet).
     *   <li>journal missing + no marker + no canonical file: the proven true first run. The
     *       journal (header + force + read-back) and its existence marker are created durably
     *       before the store becomes writable; any failure degrades the journal instead of
     *       half-publishing.
     *   <li>journal present: a store-generation mismatch, or journal records with no canonical
     *       file at all, is one-sided damage — degrade ({@code opsDegraded}) without touching
     *       either original. Canonical diagnostic reads remain available either way.
     * </ul>
     */
    private void reconcileJournalWithCanonical() {
        if (journal.isDegraded()) {
            return;
        }
        // Tri-state canonical existence: only certain absence may feed first-run
        // initialization; an I/O-unknown probe degrades instead of being read as "missing".
        BagOperationJournal.Existence canonicalExistence =
                BagOperationJournal.existenceOf(storeFile.toPath());
        if (canonicalExistence == BagOperationJournal.Existence.UNKNOWN) {
            journal.degradeWithReason("existence-unknown");
            return;
        }
        if (!journal.fileExistedAtLoad()) {
            if (journal.markerExistedAtLoad()) {
                return; // already degraded as missing-journal by the journal load
            }
            if (canonicalExistence == BagOperationJournal.Existence.PRESENT) {
                journal.degradeWithReason("missing-journal");
                return;
            }
            journal.initializeDurably();
            return;
        }
        if (journal.hasGenerationMismatch(loadGeneration)) {
            journal.degradeWithReason("generation-mismatch");
            return;
        }
        if (canonicalExistence == BagOperationJournal.Existence.ABSENT && journal.hasAnyRecord()) {
            journal.degradeWithReason("canonical-missing");
        }
    }

    /**
     * Holds every new ledger write for this instance. Reason is a fixed code, never user data.
     * Takes the dispatch lock so the hold is serialized against the actual external dispatch
     * (Dot改訂 §8.1): either the hold lands first and the dispatch recheck denies, or the
     * dispatch completes first and the post-effect recheck records UNKNOWN. The volatile
     * hold-request flag is set first, so a caller serialized behind an in-flight dispatch is
     * visible to the post-effect recheck even before it acquires the lock.
     */
    void markWriteHeld(String fixedReason) {
        holdRequested = true;
        synchronized (dispatchLock) {
            holdIssue = fixedReason;
            writeHeld = true;
        }
    }

    BagOperationJournal operationJournal() {
        return journal;
    }

    /**
     * B-271/LB01: reason the startup load was incomplete, or {@code null} when the load was clean
     * (missing file, serializer-produced empty file, or a fully readable existing file).
     */
    public String loadIssue() {
        return loadIssue;
    }

    /**
     * B-271/LB01: generation of the completed startup load. Every snapshot captures the
     * generation it was taken under and {@code writeSnapshot} refuses snapshots from any other
     * generation, so a stale queued write can never replace the file after the load state moved
     * on. Within one instance the generation is fixed once {@code load()} finishes.
     */
    long loadGeneration() {
        return loadGeneration;
    }

    /**
     * Original public async save entry, kept {@code void} for API compatibility (Dot改訂
     * §8.2): delegates to {@link #saveAsyncWithResult()} and discards the outcome. Callers that
     * need the write result (approved Lane A callers) must use the result-bearing path instead;
     * a void call is never a confirmation of anything.
     */
    public void saveAsync() {
        saveAsyncWithResult();
    }

    /**
     * Queues an asynchronous save and returns a future that completes with the actual write
     * result. Queueing is not success: the future stays incomplete until the atomic replacement
     * has been attempted, and completes {@code false} when writes are refused, the snapshot is
     * stale, queueing fails, or the replacement fails (the store is then held). The queued task
     * re-adjudicates the blocked state and snapshot generation at execution time
     * ({@link #writeSnapshot}), so a delayed write can never land after a hold/generation loss.
     */
    public CompletableFuture<Boolean> saveAsyncWithResult() {
        if (refuseIfBlocked("saveAsync")) {
            return CompletableFuture.completedFuture(false);
        }
        long generationBeforeCapture = loadGeneration;
        BagSnapshot.StoreSnapshot snapshot;
        try {
            snapshot = captureSnapshot();
        } catch (RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to snapshot bags.yml for saveAsync; writes held ("
                            + ex.getClass().getSimpleName()
                            + ")");
            markWriteHeld("snapshot-failed");
            return CompletableFuture.completedFuture(false);
        }
        // Re-check before queueing: a snapshot from a superseded generation is never queued,
        // and the disabled-plugin immediate path still goes through writeSnapshot's own check.
        if (snapshot.loadGeneration() != generationBeforeCapture || refuseIfBlocked("saveAsync")) {
            return CompletableFuture.completedFuture(false);
        }
        if (!enabledCheck.getAsBoolean()) {
            return CompletableFuture.completedFuture(writeSnapshot(snapshot));
        }
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        try {
            asyncExecutor.accept(() -> future.complete(writeSnapshot(snapshot)));
        } catch (RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to queue bags.yml save; writes held ("
                            + ex.getClass().getSimpleName()
                            + ")");
            markWriteHeld("async-queue-failed");
            future.complete(false);
        }
        return future;
    }

    /**
     * Original public synchronous save entry, kept {@code void} for API compatibility (Dot改訂
     * §8.2): delegates to {@link #saveSyncForOperation()} and discards the outcome. Approved
     * Lane A callers that act on the result (operation lifecycle, shutdown) must use the
     * result-bearing path instead.
     */
    public void saveSync() {
        saveSyncForOperation();
    }

    /**
     * Saves synchronously and returns whether the atomic replacement succeeded. Refused saves
     * (blocked/degraded/held) and failed generations return {@code false} without writing; a
     * failed replacement holds the store. Shutdown code must not treat {@code false} as saved.
     */
    public boolean saveSyncForOperation() {
        if (refuseIfBlocked("saveSync")) {
            return false;
        }
        long generationBeforeCapture = loadGeneration;
        BagSnapshot.StoreSnapshot snapshot;
        try {
            snapshot = captureSnapshot();
        } catch (RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to snapshot bags.yml for saveSync; writes held ("
                            + ex.getClass().getSimpleName()
                            + ")");
            markWriteHeld("snapshot-failed");
            return false;
        }
        if (snapshot.loadGeneration() != generationBeforeCapture || refuseIfBlocked("saveSync")) {
            return false;
        }
        return writeSnapshot(snapshot);
    }

    /** Returns {@code true} (after logging) when the current load generation forbids saving. */
    private boolean refuseIfBlocked(String operation) {
        if (!isWriteBlocked()) {
            return false;
        }
        refuseSave(operation);
        return true;
    }

    /** Fixed reason code for the current refusal; never carries ids, names, or item data. */
    private String blockedReason() {
        if (loadBlocked) {
            return "startup load incomplete (" + loadIssue + ")";
        }
        if (isOpsDegraded()) {
            return "operation journal degraded (" + journal.issue() + ")";
        }
        if (writeHeld || holdRequested) {
            return "writes held (" + holdIssue + ")";
        }
        return "unknown";
    }

    private void refuseSave(String operation) {
        logger.log(
                Level.WARNING,
                "Refusing to save bags.yml via "
                        + operation
                        + " because writes are blocked: "
                        + blockedReason());
    }

    /**
     * Builds an immutable, already-encoded snapshot on the calling (main) thread so async IO
     * never touches mutable {@link BagInstance}, {@link BagSlot}, or Bukkit {@link ItemStack} state.
     */
    private BagSnapshot.StoreSnapshot captureSnapshot() {
        synchronized (snapshotLock) {
            long seq = ++nextSeq;
            List<BagSnapshot.BagRecord> records = new ArrayList<>(bags.size());
            for (BagInstance bag : bags.values()) {
                if (bag == null || bag.id() == null) {
                    continue;
                }
                List<BagSnapshot.SlotRecord> slots = new ArrayList<>();
                for (int i = 0; i < bag.slotCount(); i++) {
                    BagSlot slot = bag.slot(i);
                    if (slot == null || slot.isEmpty()) {
                        continue;
                    }
                    String encoded = encode(slot.prototype());
                    if (!encoded.isEmpty()) {
                        slots.add(new BagSnapshot.SlotRecord(i, slot.count(), encoded));
                    }
                }
                records.add(
                        new BagSnapshot.BagRecord(
                                bag.id(),
                                bag.rarity(),
                                bag.generation(),
                                bag.revision(),
                                bag.lock(),
                                bag.lockReason(),
                                slots));
            }
            records.sort(Comparator.comparing(record -> record.id().toString()));
            return new BagSnapshot.StoreSnapshot(seq, records, loadGeneration);
        }
    }

    /**
     * Execution-time gate for every save path (queued async, plugin-disabled immediate, sync):
     * re-checks the blocked state and the snapshot generation immediately before replacing the
     * file, so delayed/stale writes are refused instead of overwriting the preserved original.
     *
     * <p>B-271 §8.2: the result is no longer swallowed. {@code true} means the replacement (or a
     * newer, superseding replacement that already includes this snapshot's state) is durable.
     * A stale-generation refusal returns {@code false} without holding the store — a later
     * current-generation write may still succeed — while a replacement failure holds the store
     * so no further ledger operation is accepted on top of an unconfirmed state.
     */
    boolean writeSnapshot(BagSnapshot.StoreSnapshot snapshot) {
        if (refuseIfBlocked("writeSnapshot")) {
            return false;
        }
        if (snapshot == null || snapshot.loadGeneration() != loadGeneration) {
            logger.log(
                    Level.WARNING,
                    "Refusing to save bags.yml via writeSnapshot because the snapshot load "
                            + "generation is stale");
            return false;
        }
        try {
            // writeIfNewer returning false means a higher sequence already replaced the file;
            // snapshots are captured on the calling thread in mutation order, so that newer
            // durable state includes this snapshot's effects and still counts as confirmed.
            writer.writeIfNewer(snapshot.sequence(), () -> BagSnapshot.renderYaml(snapshot));
            return true;
        } catch (Exception ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to save bags.yml; writes held (" + ex.getClass().getSimpleName() + ")");
            markWriteHeld("save-failed");
            return false;
        }
    }

    // ---- B-271 §8.1/§8.2 operation lifecycle -------------------------------------------------

    enum OpOutcome {
        CONFIRMED,
        DENIED,
        UNKNOWN
    }

    record OpResult(UUID opId, OpOutcome outcome) {
        boolean confirmed() {
            return outcome == OpOutcome.CONFIRMED;
        }
    }

    /** Test seam invoked at lifecycle phase boundaries; production code never sets a hook. */
    @FunctionalInterface
    interface OpPhaseHook {
        void onPhase(String phase, UUID opId);
    }

    void setOpPhaseHookForTest(OpPhaseHook hook) {
        this.opPhaseHook = hook;
    }

    private void runPhaseHook(String phase, UUID opId) {
        OpPhaseHook hook = opPhaseHook;
        if (hook != null) {
            hook.onPhase(phase, opId);
        }
    }

    /**
     * Runs one single-stage ledger operation (generic {@code EFFECT} stage) through the §8.1
     * lifecycle. See {@link #runOperation(String, String, List, Runnable, BooleanSupplier)}.
     */
    OpResult runOperation(String kind, String recoveryPayload, Runnable effect) {
        return runOperation(kind, recoveryPayload, List.of("EFFECT"), effect, null);
    }

    /**
     * Runs one ledger operation through the staged §8.1 lifecycle (Dot改訂版):
     * precheck {@code -> PARENT ACCEPTED} (durable) {@code ->} recheck {@code -> PARENT
     * PROCESSING} {@code ->} recheck {@code ->} stage {@code ACCEPTED}/{@code PROCESSING} lines
     * {@code ->} recheck {@code ->} external effect {@code ->} both-sides verification
     * ({@code bothSidesVerifier}, e.g. source-removal and destination-receipt deltas reconciled
     * to the same quantity) {@code ->} effect-stage {@code CONFIRMED} lines {@code -> BAG_LEDGER
     * PROCESSING ->} synchronous {@code bags.yml} save {@code ->} read-back verification of the
     * saved file {@code -> BAG_LEDGER CONFIRMED -> PARENT CONFIRMED}. Every journal append is
     * fsynced and read back inside {@link BagOperationJournal}. Success is reported only when
     * <em>all</em> of those checks pass; a one-sided save, a pre-written ticket, or a partial
     * multi-item move whose deltas do not reconcile is {@code UNKNOWN}, never {@code CONFIRMED}.
     *
     * <p>Failures provably before the effect are {@code DENIED} (nothing ran). Failures after
     * the effect — mid-effect exception, generation/hold change, both-sides mismatch, save or
     * read-back failure, or a failed {@code CONFIRMED} append — are {@code UNKNOWN}: the store
     * is held and nothing is auto-reapplied, re-granted, or refunded later. If even the {@code
     * UNKNOWN} lines cannot be appended, the journal keeps its last durable {@code PROCESSING}
     * record (never claimed as written) so a restart still retains the hold.
     */
    OpResult runOperation(
            String kind,
            String recoveryPayload,
            List<String> effectStages,
            Runnable effect,
            BooleanSupplier bothSidesVerifier) {
        return runOperationStages(null, kind, recoveryPayload, effectStages, effect, bothSidesVerifier);
    }

    /**
     * Same staged lifecycle under a caller-supplied parent operation id (death-escrow shared op):
     * the parent id, both ledger generations, and the shared id travel in the journal recovery
     * payload. A parent id that already exists in the journal is never re-executed here; callers
     * map the existing state (see {@code BagService}).
     */
    OpResult runOperationForParent(
            UUID parentOpId,
            String kind,
            String recoveryPayload,
            List<String> effectStages,
            Runnable effect,
            BooleanSupplier bothSidesVerifier) {
        return runOperationStages(
                Objects.requireNonNull(parentOpId, "parentOpId"),
                kind, recoveryPayload, effectStages, effect, bothSidesVerifier);
    }

    private OpResult runOperationStages(
            UUID suppliedParentOpId,
            String kind,
            String recoveryPayload,
            List<String> effectStages,
            Runnable effect,
            BooleanSupplier bothSidesVerifier) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(effectStages, "effectStages");
        Objects.requireNonNull(effect, "effect");
        if (isWriteBlocked()) {
            return new OpResult(suppliedParentOpId, OpOutcome.DENIED);
        }
        if (suppliedParentOpId != null && journal.hasParent(suppliedParentOpId)) {
            // Already journaled under this shared op: never send the effect a second time.
            return new OpResult(suppliedParentOpId, OpOutcome.DENIED);
        }
        long generation = loadGeneration;
        UUID parentOpId = suppliedParentOpId != null ? suppliedParentOpId : UUID.randomUUID();
        Map<String, UUID> stageChildren = new LinkedHashMap<>();
        if (!journal.beginStage(
                parentOpId, UUID.randomUUID(), "PARENT", kind, generation, recoveryPayload)) {
            // Journal degraded by the failed append; the effect provably has not run.
            return new OpResult(parentOpId, OpOutcome.DENIED);
        }
        try {
            runPhaseHook("accepted", parentOpId);
        } catch (RuntimeException ex) {
            return denyStaged(parentOpId, stageChildren);
        }
        if (isWriteBlocked() || loadGeneration != generation
                || journal.childState(parentOpId, "PARENT") != BagOperationJournal.State.ACCEPTED) {
            return denyStaged(parentOpId, stageChildren);
        }
        if (!journal.transitionStage(parentOpId, "PARENT", BagOperationJournal.State.PROCESSING)) {
            return new OpResult(parentOpId, OpOutcome.DENIED);
        }
        try {
            runPhaseHook("processing", parentOpId);
        } catch (RuntimeException ex) {
            return denyStaged(parentOpId, stageChildren);
        }
        if (isWriteBlocked() || loadGeneration != generation) {
            return denyStaged(parentOpId, stageChildren);
        }
        for (String stage : effectStages) {
            UUID childId = UUID.randomUUID();
            if (!journal.beginStage(parentOpId, childId, stage, kind, generation, "")) {
                return denyStaged(parentOpId, stageChildren);
            }
            stageChildren.put(stage, childId);
        }
        UUID ledgerChildId = UUID.randomUUID();
        if (!journal.beginStage(parentOpId, ledgerChildId, "BAG_LEDGER", kind, generation, "")) {
            return denyStaged(parentOpId, stageChildren);
        }
        stageChildren.put("BAG_LEDGER", ledgerChildId);
        for (String stage : effectStages) {
            if (!journal.transitionStage(parentOpId, stage, BagOperationJournal.State.PROCESSING)) {
                return denyStaged(parentOpId, stageChildren);
            }
        }
        // §8.1 serial boundary (Dot改訂): the final recheck and the actual external dispatch
        // run inside dispatchLock, the same lock markWriteHeld takes. A hold/generation loss
        // therefore either wins before this block (dispatch denied, effect never runs) or
        // lands after the effect completed (post-effect recheck below records UNKNOWN) —
        // the reservation (PROCESSING lines) alone never dispatches, and a dispatched op is
        // never re-sent. Delayed/queued work reaches this same block only at dispatch time.
        RuntimeException effectFailure = null;
        boolean dispatched;
        synchronized (dispatchLock) {
            dispatched = !isWriteBlocked() && loadGeneration == generation;
            if (dispatched) {
                try {
                    effect.run();
                } catch (RuntimeException ex) {
                    effectFailure = ex;
                }
            }
        }
        if (!dispatched) {
            return denyStaged(parentOpId, stageChildren);
        }
        if (effectFailure != null) {
            return unknownStaged(parentOpId, stageChildren, effectFailure);
        }
        try {
            runPhaseHook("effect-done", parentOpId);
        } catch (RuntimeException ex) {
            return unknownStaged(parentOpId, stageChildren, ex);
        }
        if (isWriteBlocked() || loadGeneration != generation) {
            return unknownStaged(parentOpId, stageChildren, null);
        }
        boolean bothSidesOk;
        try {
            bothSidesOk = bothSidesVerifier == null || bothSidesVerifier.getAsBoolean();
        } catch (RuntimeException ex) {
            bothSidesOk = false;
        }
        if (!bothSidesOk) {
            return unknownStaged(parentOpId, stageChildren, null);
        }
        for (String stage : effectStages) {
            if (!journal.transitionStage(parentOpId, stage, BagOperationJournal.State.CONFIRMED)) {
                return unknownStaged(parentOpId, stageChildren, null);
            }
        }
        if (!journal.transitionStage(parentOpId, "BAG_LEDGER", BagOperationJournal.State.PROCESSING)) {
            return unknownStaged(parentOpId, stageChildren, null);
        }
        if (!saveSyncForOperation()) {
            return unknownStaged(parentOpId, stageChildren, null);
        }
        try {
            runPhaseHook("saved", parentOpId);
        } catch (RuntimeException ignored) {
            // The read-back verification below still decides; a hook failure alone changes nothing.
        }
        if (isWriteBlocked() || loadGeneration != generation) {
            return unknownStaged(parentOpId, stageChildren, null);
        }
        if (!verifySavedBagsReadBack()) {
            return unknownStaged(parentOpId, stageChildren, null);
        }
        if (!journal.transitionStage(parentOpId, "BAG_LEDGER", BagOperationJournal.State.CONFIRMED)) {
            return unknownStaged(parentOpId, stageChildren, null);
        }
        if (!journal.transitionStage(parentOpId, "PARENT", BagOperationJournal.State.CONFIRMED)) {
            return unknownStaged(parentOpId, stageChildren, null);
        }
        return new OpResult(parentOpId, OpOutcome.CONFIRMED);
    }

    private OpResult denyStaged(UUID parentOpId, Map<String, UUID> stageChildren) {
        // Best effort: the effect provably did not run. A failed append degrades the journal
        // internally, which blocks every later write as well.
        for (String stage : stageChildren.keySet()) {
            BagOperationJournal.State state = journal.childState(parentOpId, stage);
            if (state == BagOperationJournal.State.ACCEPTED
                    || state == BagOperationJournal.State.PROCESSING) {
                journal.transitionStage(parentOpId, stage, BagOperationJournal.State.DENIED);
            }
        }
        BagOperationJournal.State parentState = journal.childState(parentOpId, "PARENT");
        if (parentState == BagOperationJournal.State.ACCEPTED
                || parentState == BagOperationJournal.State.PROCESSING) {
            journal.transitionStage(parentOpId, "PARENT", BagOperationJournal.State.DENIED);
        }
        return new OpResult(parentOpId, OpOutcome.DENIED);
    }

    private OpResult unknownStaged(
            UUID parentOpId, Map<String, UUID> stageChildren, RuntimeException cause) {
        markWriteHeld("unknown-op");
        for (String stage : stageChildren.keySet()) {
            BagOperationJournal.State state = journal.childState(parentOpId, stage);
            if (state == BagOperationJournal.State.ACCEPTED
                    || state == BagOperationJournal.State.PROCESSING) {
                // If even this append fails the journal is degraded and its last durable
                // PROCESSING line remains the hold evidence; nothing is claimed as written.
                journal.transitionStage(parentOpId, stage, BagOperationJournal.State.UNKNOWN);
            }
        }
        BagOperationJournal.State parentState = journal.childState(parentOpId, "PARENT");
        if (parentState == BagOperationJournal.State.ACCEPTED
                || parentState == BagOperationJournal.State.PROCESSING) {
            journal.transitionStage(parentOpId, "PARENT", BagOperationJournal.State.UNKNOWN);
        }
        logger.log(
                Level.WARNING,
                "Bag operation outcome is unknown and held for manual reconciliation ("
                        + (cause == null ? "no-exception" : cause.getClass().getSimpleName())
                        + ")");
        return new OpResult(parentOpId, OpOutcome.UNKNOWN);
    }

    /**
     * Manual-reconciliation helper (Dot改訂 §8.1): records {@code COMPENSATED} on a parent only
     * after its separate linked {@code COMPENSATE} operation (recovery payload
     * {@code compensates=<parentOpId>}, same store generation, every stage confirmed) confirmed
     * and every related stage of the parent has settled. The original stage history stays intact.
     */
    boolean markParentCompensated(UUID parentOpId, UUID compensationParentOpId) {
        return journal.appendCompensated(parentOpId, compensationParentOpId);
    }

    /**
     * Manual-reconciliation helper (Dot改訂 §8.1): resolves one {@code UNKNOWN} stage from
     * authoritative external evidence to {@code CONFIRMED} or {@code DENIED}. Automatic code
     * paths never call this.
     */
    boolean resolveUnknownFromEvidence(UUID parentOpId, String stageKey, BagOperationJournal.State to) {
        return journal.resolveStageFromEvidence(parentOpId, stageKey, to);
    }

    /**
     * Read-back verification (Dot改訂 §8.2): re-reads the just-saved {@code bags.yml} strictly
     * (UTF-8, parseable) and compares every bag record — rarity, generation, revision, lock,
     * lock-reason, and each slot's count + item-bytes — against the in-memory state that was
     * supposed to be saved. A one-sided or torn save therefore never counts as confirmed.
     * Item bytes are compared as the encoded strings that were written, so no item decoding is
     * involved. Returns {@code false} on any read/parse/mismatch, with only a fixed reason and
     * an exception type name logged.
     */
    boolean verifySavedBagsReadBack() {
        try {
            Path path = storeFile.toPath();
            if (!Files.isRegularFile(path)) {
                return false;
            }
            byte[] bytes = Files.readAllBytes(path);
            String raw =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes))
                            .toString();
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(raw);
            List<BagSnapshot.BagRecord> expected = new ArrayList<>();
            synchronized (snapshotLock) {
                for (BagInstance bag : bags.values()) {
                    if (bag == null || bag.id() == null) {
                        continue;
                    }
                    List<BagSnapshot.SlotRecord> slots = new ArrayList<>();
                    for (int i = 0; i < bag.slotCount(); i++) {
                        BagSlot slot = bag.slot(i);
                        if (slot == null || slot.isEmpty()) {
                            continue;
                        }
                        String encoded = encode(slot.prototype());
                        if (!encoded.isEmpty()) {
                            slots.add(new BagSnapshot.SlotRecord(i, slot.count(), encoded));
                        }
                    }
                    expected.add(
                            new BagSnapshot.BagRecord(
                                    bag.id(),
                                    bag.rarity(),
                                    bag.generation(),
                                    bag.revision(),
                                    bag.lock(),
                                    bag.lockReason(),
                                    slots));
                }
            }
            Set<String> rootKeys = yaml.getKeys(false);
            if (expected.isEmpty()) {
                if (rootKeys.isEmpty()) {
                    return true;
                }
                return rootKeys.equals(Set.of("bags"))
                        && yaml.isConfigurationSection("bags")
                        && yaml.getConfigurationSection("bags").getKeys(false).isEmpty();
            }
            if (!rootKeys.equals(Set.of("bags")) || !yaml.isConfigurationSection("bags")) {
                return false;
            }
            ConfigurationSection bagsSection = yaml.getConfigurationSection("bags");
            Set<String> expectedIds = new HashSet<>();
            for (BagSnapshot.BagRecord record : expected) {
                expectedIds.add(record.id().toString());
            }
            if (!bagsSection.getKeys(false).equals(expectedIds)) {
                return false;
            }
            for (BagSnapshot.BagRecord record : expected) {
                ConfigurationSection section = bagsSection.getConfigurationSection(record.id().toString());
                if (section == null) {
                    return false;
                }
                if (!record.rarity().name().equals(section.getString("rarity"))) {
                    return false;
                }
                if (!integralEquals(section.get("generation"), record.generation())) {
                    return false;
                }
                if (!integralEquals(section.get("revision"), record.revision())) {
                    return false;
                }
                if (!record.lock().name().equals(section.getString("lock"))) {
                    return false;
                }
                if (!Objects.equals(record.lockReason(), section.getString("lock-reason", ""))) {
                    return false;
                }
                ConfigurationSection slotsSection = section.getConfigurationSection("slots");
                if (record.slots().isEmpty()) {
                    if (slotsSection != null && !slotsSection.getKeys(false).isEmpty()) {
                        return false;
                    }
                    continue;
                }
                if (slotsSection == null) {
                    return false;
                }
                Set<String> expectedSlotKeys = new HashSet<>();
                for (BagSnapshot.SlotRecord slot : record.slots()) {
                    expectedSlotKeys.add(Integer.toString(slot.index()));
                }
                if (!slotsSection.getKeys(false).equals(expectedSlotKeys)) {
                    return false;
                }
                for (BagSnapshot.SlotRecord slot : record.slots()) {
                    ConfigurationSection slotSection =
                            slotsSection.getConfigurationSection(Integer.toString(slot.index()));
                    if (slotSection == null
                            || !integralEquals(slotSection.get("count"), slot.count())
                            || !Objects.equals(slot.itemBytes(), slotSection.getString("item-bytes"))) {
                        return false;
                    }
                }
            }
            return true;
        } catch (Exception ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to verify bags.yml read-back (" + ex.getClass().getSimpleName() + ")");
            return false;
        }
    }

    private static boolean integralEquals(Object raw, long expected) {
        return raw instanceof Number && ((Number) raw).longValue() == expected;
    }

    private void load() {
        bags.clear();
        Path path = storeFile.toPath();
        BagOperationJournal.Existence canonicalExistence =
                BagOperationJournal.existenceOf(path);
        if (canonicalExistence == BagOperationJournal.Existence.UNKNOWN) {
            // Unknown existence is never absence: block instead of assuming a clean first run.
            blockLoad("bags.yml existence could not be determined", null, 0);
            return;
        }
        if (canonicalExistence == BagOperationJournal.Existence.ABSENT) {
            markCleanLoad();
            return;
        }
        String raw;
        try {
            byte[] bytes = Files.readAllBytes(path);
            raw =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes))
                            .toString();
        } catch (CharacterCodingException ex) {
            blockLoad("bags.yml is not valid UTF-8", ex, 0);
            return;
        } catch (IOException | RuntimeException ex) {
            blockLoad(
                    "failed to read bags.yml (" + ex.getClass().getSimpleName() + ")",
                    ex,
                    0);
            return;
        }
        if (!hasMeaningfulContent(raw)) {
            blockLoad(
                    "existing bags.yml is empty, blank, or comment-only (the serializer writes {} even when empty)",
                    null,
                    0);
            return;
        }
        if (hasDuplicateOrCollidingKey(raw)) {
            blockLoad("duplicate or normalized-colliding key in bags.yml", null, 0);
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(raw);
        } catch (Exception ex) {
            blockLoad(
                    "failed to parse bags.yml (" + ex.getClass().getSimpleName() + ")",
                    ex,
                    0);
            return;
        }
        Set<String> rootKeys = yaml.getKeys(false);
        if (rootKeys.isEmpty()) {
            markCleanLoad();
            return;
        }
        for (String rootKey : rootKeys) {
            if (!"bags".equals(rootKey)) {
                blockLoad("unknown root key in bags.yml", null, 0);
                return;
            }
        }
        if (!yaml.isConfigurationSection("bags")) {
            blockLoad("'bags' in bags.yml is not a section", null, 0);
            return;
        }
        ConfigurationSection root = yaml.getConfigurationSection("bags");
        if (root == null || root.getKeys(false).isEmpty()) {
            markCleanLoad();
            return;
        }
        // Verify into a temporary map first; only fully verified rows are published afterwards,
        // so no partially parsed state is ever observable through get()/snapshot().
        Map<UUID, BagInstance> loaded = new HashMap<>();
        int rejected = 0;
        String firstIssue = null;
        for (String idStr : root.getKeys(false)) {
            try {
                UUID id = UUID.fromString(idStr);
                if (loaded.containsKey(id)) {
                    throw new BagRejected("normalized-colliding bag key");
                }
                if (!root.isConfigurationSection(idStr)) {
                    throw new BagRejected("bag row is not a section");
                }
                ConfigurationSection sec = root.getConfigurationSection(idStr);
                if (sec == null) {
                    throw new BagRejected("bag row is not a section");
                }
                loaded.put(id, parseBag(id, sec));
            } catch (BagRejected ex) {
                rejected++;
                if (firstIssue == null) {
                    firstIssue = ex.getMessage();
                }
                logger.log(Level.WARNING, "Skipping corrupt bag row: " + ex.getMessage());
            } catch (RuntimeException ex) {
                rejected++;
                if (firstIssue == null) {
                    firstIssue =
                            "bag row could not be parsed (" + ex.getClass().getSimpleName() + ")";
                }
                logger.log(
                        Level.WARNING,
                        "Skipping corrupt bag row ("
                                + ex.getClass().getSimpleName()
                                + ")");
            }
        }
        bags.clear();
        bags.putAll(loaded);
        if (rejected > 0) {
            blockLoad(
                    "incomplete load: rejected "
                            + rejected
                            + " corrupt bag row(s); first issue: "
                            + firstIssue,
                    null,
                    rejected);
        } else {
            markCleanLoad();
        }
    }

    private void markCleanLoad() {
        loadIssue = null;
        loadBlocked = false;
        loadGeneration = 1L;
    }

    /** True when the text holds anything besides blanks, comments, BOM, and document markers. */
    private static boolean hasMeaningfulContent(String raw) {
        String text = raw.startsWith("\uFEFF") ? raw.substring(1) : raw;
        for (String line : text.split("\\R", -1)) {
            String stripped = line.strip();
            if (stripped.isEmpty()
                    || stripped.startsWith("#")
                    || stripped.equals("---")
                    || stripped.equals("...")) {
                continue;
            }
            if (stripped.startsWith("--- ")) {
                String rest = stripped.substring(4).strip();
                if (rest.isEmpty() || rest.startsWith("#") || rest.equals("...")) {
                    continue;
                }
            }
            if (stripped.startsWith("... ")) {
                continue;
            }
            return true;
        }
        return false;
    }

    // ---- Raw-text duplicate / normalized-collision scan -------------------------------------
    // Bukkit/SnakeYAML collapses duplicate keys (last wins) and folds keys such as slot "01"
    // and "1" (or UUIDs differing only by case) onto one entry, silently discarding the earlier
    // row. The scan below therefore inspects the raw text: block-mapping keys by indentation
    // path, plus every flow mapping. Reason strings never echo raw key/value content.

    private record ScanFrame(int indent, List<String> path) {}

    private static boolean hasDuplicateOrCollidingKey(String raw) {
        String text = raw.startsWith("\uFEFF") ? raw.substring(1) : raw;
        if (hasFlowDuplicate(text)) {
            return true;
        }
        Deque<ScanFrame> stack = new ArrayDeque<>();
        Map<String, Set<String>> siblingsByParent = new HashMap<>();
        for (String line : text.split("\\R", -1)) {
            String stripped = line.strip();
            if (stripped.isEmpty()
                    || stripped.startsWith("#")
                    || stripped.equals("---")
                    || stripped.equals("...")) {
                continue;
            }
            int indent = 0;
            while (indent < line.length() && line.charAt(indent) == ' ') {
                indent++;
            }
            String content = line.substring(indent);
            if (content.startsWith("- ") || content.equals("-")) {
                continue; // block sequence item: schema validation rejects it structurally
            }
            String key = extractBlockKey(content);
            if (key == null) {
                continue;
            }
            while (!stack.isEmpty() && stack.peek().indent() >= indent) {
                stack.pop();
            }
            List<String> parentPath = stack.isEmpty() ? List.of() : stack.peek().path();
            String normalized = normalizeKey(parentPath, key);
            String parentId = String.join("\u0000", parentPath);
            Set<String> siblings = siblingsByParent.computeIfAbsent(parentId, k -> new HashSet<>());
            if (!siblings.add(normalized)) {
                return true;
            }
            List<String> childPath = new ArrayList<>(parentPath);
            childPath.add(key);
            stack.push(new ScanFrame(indent, List.copyOf(childPath)));
        }
        return false;
    }

    private static String normalizeKey(List<String> parentPath, String key) {
        if (parentPath.size() == 1 && "bags".equals(parentPath.get(0))) {
            try {
                return "uuid:" + UUID.fromString(key).toString();
            } catch (RuntimeException ignored) {
                return "raw:" + key;
            }
        }
        if (parentPath.size() == 3 && "slots".equals(parentPath.get(2))) {
            try {
                return "slot:" + Long.parseLong(key.strip());
            } catch (RuntimeException ignored) {
                return "raw:" + key;
            }
        }
        return "raw:" + key;
    }

    private static String normalizeFlowKey(String key) {
        try {
            return "uuid:" + UUID.fromString(key).toString();
        } catch (RuntimeException ignored) {
            // not a UUID key
        }
        if (key.matches("[+-]?[0-9]+")) {
            try {
                return "slot:" + Long.parseLong(key);
            } catch (RuntimeException ignored) {
                return "raw:" + key;
            }
        }
        return "raw:" + key;
    }

    /** Extracts the mapping key of a block-style line, or {@code null} when the line has none. */
    private static String extractBlockKey(String content) {
        if (content.isEmpty() || content.charAt(0) == '{' || content.charAt(0) == '[') {
            return null;
        }
        if (content.charAt(0) == '"' || content.charAt(0) == '\'') {
            char quote = content.charAt(0);
            StringBuilder key = new StringBuilder();
            int i = 1;
            boolean closed = false;
            while (i < content.length()) {
                char c = content.charAt(i);
                if (quote == '"' && c == '\\' && i + 1 < content.length()) {
                    key.append(content.charAt(i + 1));
                    i += 2;
                    continue;
                }
                if (c == quote) {
                    if (quote == '\'' && i + 1 < content.length() && content.charAt(i + 1) == '\'') {
                        key.append('\'');
                        i += 2;
                        continue;
                    }
                    closed = true;
                    i++;
                    break;
                }
                key.append(c);
                i++;
            }
            if (!closed) {
                return null;
            }
            String rest = content.substring(i).stripLeading();
            if (!rest.startsWith(":")) {
                return null;
            }
            String after = rest.substring(1);
            return (after.isEmpty() || after.charAt(0) == ' ' || after.charAt(0) == '\t')
                    ? key.toString()
                    : null;
        }
        for (int i = 0; i < content.length(); i++) {
            char c = content.charAt(i);
            if (c == ':' && (i + 1 >= content.length() || content.charAt(i + 1) == ' ')) {
                String key = content.substring(0, i).strip();
                return key.isEmpty() ? null : key;
            }
            if (c == '#' && i > 0 && content.charAt(i - 1) == ' ') {
                return null; // comment before any key delimiter
            }
        }
        return null;
    }

    /** Scans every {@code {...}} flow mapping in the raw text for duplicate normalized keys. */
    private static boolean hasFlowDuplicate(String text) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inDouble) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inDouble = false;
                }
                continue;
            }
            if (inSingle) {
                if (c == '\'') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '\'') {
                        i++;
                    } else {
                        inSingle = false;
                    }
                }
                continue;
            }
            if (c == '"') {
                inDouble = true;
            } else if (c == '\'') {
                inSingle = true;
            } else if (c == '{') {
                int end = matchingBrace(text, i);
                if (end < 0) {
                    return false;
                }
                if (flowSegmentHasDuplicate(text.substring(i + 1, end))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int matchingBrace(String text, int open) {
        int depth = 0;
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inDouble) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inDouble = false;
                }
                continue;
            }
            if (inSingle) {
                if (c == '\'') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '\'') {
                        i++;
                    } else {
                        inSingle = false;
                    }
                }
                continue;
            }
            if (c == '"') {
                inDouble = true;
            } else if (c == '\'') {
                inSingle = true;
            } else if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static boolean flowSegmentHasDuplicate(String inside) {
        Set<String> seen = new HashSet<>();
        for (String entry : splitFlowEntries(inside)) {
            String trimmed = entry.strip();
            if (trimmed.isEmpty()) {
                continue;
            }
            int colon = flowKeyColon(trimmed);
            String rawKey = colon >= 0 ? trimmed.substring(0, colon).strip() : trimmed;
            String key = unquoteFlowKey(rawKey);
            if (!seen.add(normalizeFlowKey(key))) {
                return true;
            }
        }
        return false;
    }

    private static List<String> splitFlowEntries(String inside) {
        List<String> entries = new ArrayList<>();
        int depth = 0;
        boolean inSingle = false;
        boolean inDouble = false;
        int start = 0;
        for (int i = 0; i < inside.length(); i++) {
            char c = inside.charAt(i);
            if (inDouble) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inDouble = false;
                }
                continue;
            }
            if (inSingle) {
                if (c == '\'') {
                    if (i + 1 < inside.length() && inside.charAt(i + 1) == '\'') {
                        i++;
                    } else {
                        inSingle = false;
                    }
                }
                continue;
            }
            if (c == '"') {
                inDouble = true;
            } else if (c == '\'') {
                inSingle = true;
            } else if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
            } else if (c == ',' && depth == 0) {
                entries.add(inside.substring(start, i));
                start = i + 1;
            }
        }
        entries.add(inside.substring(start));
        return entries;
    }

    private static int flowKeyColon(String entry) {
        int depth = 0;
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < entry.length(); i++) {
            char c = entry.charAt(i);
            if (inDouble) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inDouble = false;
                }
                continue;
            }
            if (inSingle) {
                if (c == '\'') {
                    if (i + 1 < entry.length() && entry.charAt(i + 1) == '\'') {
                        i++;
                    } else {
                        inSingle = false;
                    }
                }
                continue;
            }
            if (c == '"') {
                inDouble = true;
            } else if (c == '\'') {
                inSingle = true;
            } else if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
            } else if (c == ':' && depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static String unquoteFlowKey(String rawKey) {
        if (rawKey.length() >= 2 && rawKey.charAt(0) == '"' && rawKey.charAt(rawKey.length() - 1) == '"') {
            return rawKey.substring(1, rawKey.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
        }
        if (rawKey.length() >= 2 && rawKey.charAt(0) == '\'' && rawKey.charAt(rawKey.length() - 1) == '\'') {
            return rawKey.substring(1, rawKey.length() - 1).replace("''", "'");
        }
        return rawKey;
    }

    // Rejection reasons intentionally carry no bag ids, raw keys, or raw values: they end up in
    // logs and in loadIssue(), which must stay free of personal identifiers and item contents.
    private static BagInstance parseBag(UUID id, ConfigurationSection sec) {
        for (String key : sec.getKeys(false)) {
            if (!KNOWN_BAG_KEYS.contains(key)) {
                throw new BagRejected("bag row has an unknown key");
            }
        }
        if (!sec.isString("rarity")) {
            throw new BagRejected("bag row is missing a valid 'rarity'");
        }
        BagRarity rarity =
                BagRarity.parse(sec.getString("rarity"))
                        .orElseThrow(() -> new BagRejected("bag row has an unknown rarity"));
        int generation = 0;
        if (sec.contains("generation")) {
            generation = integralInt(sec.get("generation"), "generation");
        }
        long revision = 0L;
        if (sec.contains("revision")) {
            revision = integralLong(sec.get("revision"), "revision");
        }
        BagInstance.Lock lock = BagInstance.Lock.NONE;
        if (sec.contains("lock")) {
            if (!sec.isString("lock")) {
                throw new BagRejected("bag row has a non-string 'lock'");
            }
            String lockName = sec.getString("lock");
            try {
                lock = BagInstance.Lock.valueOf(lockName);
            } catch (RuntimeException ex) {
                throw new BagRejected("bag row has an unknown lock", ex);
            }
        }
        if (sec.contains("lock-reason") && !sec.isString("lock-reason")) {
            throw new BagRejected("bag row has a non-string 'lock-reason'");
        }
        BagInstance instance = new BagInstance(id, rarity, generation, revision);
        if (lock == BagInstance.Lock.ESCROW) {
            instance.lockEscrow();
        }
        if (sec.contains("slots")) {
            if (!sec.isConfigurationSection("slots")) {
                throw new BagRejected("bag row has a non-section 'slots'");
            }
            ConfigurationSection slots = sec.getConfigurationSection("slots");
            if (slots != null) {
                parseSlots(instance, slots);
            }
        }
        return instance;
    }

    private static void parseSlots(BagInstance instance, ConfigurationSection slots) {
        Set<Integer> seenIndexes = new HashSet<>();
        for (String slotKey : slots.getKeys(false)) {
            int index;
            try {
                index = Integer.parseInt(slotKey.strip());
            } catch (RuntimeException ex) {
                throw new BagRejected("bag row has a non-integer slot key", ex);
            }
            if (index < 0 || index >= instance.slotCount()) {
                throw new BagRejected(
                        "bag row has out-of-range slot index "
                                + index
                                + " (slotCount="
                                + instance.slotCount()
                                + ")");
            }
            if (!seenIndexes.add(index)) {
                throw new BagRejected("bag row has a normalized-colliding slot key");
            }
            if (!slots.isConfigurationSection(slotKey)) {
                throw new BagRejected("bag row slot " + index + " is not a section");
            }
            ConfigurationSection row = slots.getConfigurationSection(slotKey);
            if (row == null) {
                throw new BagRejected("bag row slot " + index + " is not a section");
            }
            for (String key : row.getKeys(false)) {
                if (!KNOWN_SLOT_KEYS.contains(key)) {
                    throw new BagRejected("bag row slot " + index + " has an unknown key");
                }
            }
            if (!row.contains("count")) {
                throw new BagRejected("bag row slot " + index + " is missing 'count'");
            }
            long count = integralLong(row.get("count"), "count");
            if (count <= 0L) {
                throw new BagRejected("bag row slot " + index + " has a non-positive count");
            }
            if (!row.isString("item-bytes")) {
                throw new BagRejected(
                        "bag row slot " + index + " is missing a valid 'item-bytes'");
            }
            String encoded = row.getString("item-bytes");
            if (encoded == null || encoded.isBlank()) {
                throw new BagRejected("bag row slot " + index + " has blank 'item-bytes'");
            }
            ItemStack proto = decode(encoded);
            if (proto == null) {
                throw new BagRejected(
                        "bag row slot " + index + " has undecodable 'item-bytes'");
            }
            if (BagCurseRules.isAir(proto.getType())) {
                throw new BagRejected("bag row slot " + index + " holds an AIR item");
            }
            instance.setSlot(index, proto, count);
        }
    }

    private static int integralInt(Object raw, String field) {
        long value = integralLong(raw, field);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new BagRejected("bag row has out-of-range '" + field + "'");
        }
        return (int) value;
    }

    private static long integralLong(Object raw, String field) {
        // YAML reloads serializer-written longs such as revision/count back as Integer when the
        // value is small, so every integral type is accepted here; strings/floats are rejected
        // instead of being silently coerced by ConfigurationSection getters.
        if (raw instanceof Integer
                || raw instanceof Long
                || raw instanceof Short
                || raw instanceof Byte) {
            return ((Number) raw).longValue();
        }
        throw new BagRejected("bag row has non-integer '" + field + "'");
    }

    private void blockLoad(String issue, Throwable cause, int rejected) {
        loadIssue = issue;
        loadBlocked = true;
        loadGeneration++;
        Path preserved = preserveCorruptOriginal();
        // Only the sanitized reason, the cause class name, and counts are logged: never file
        // paths (absolute or preservation-copy), bag UUIDs, raw keys/values, or item contents.
        String message =
                "Refusing to overwrite bags.yml because the startup load was incomplete (loadBlocked): "
                        + issue
                        + (cause != null ? " (" + cause.getClass().getSimpleName() + ")" : "")
                        + (rejected > 0 ? "; rejected rows: " + rejected : "")
                        + (preserved != null
                                ? "; preservation copy created (original left unchanged)"
                                : "; preservation copy could not be created");
        logger.log(Level.SEVERE, message);
    }

    /**
     * Copies the current original to a new {@code .corrupt-<epochMillis>[-seq]} file without ever
     * overwriting an existing file, then verifies the copy (size + SHA-256) against the source
     * generation it was taken from and re-reads the source to confirm the generation did not move
     * during the copy. Returns {@code null} (and removes its own unverified copy) on any failure;
     * the write block itself is never lifted by a preservation failure.
     */
    private Path preserveCorruptOriginal() {
        Path source = storeFile.toPath();
        try {
            if (!Files.exists(source) || Files.isDirectory(source) || Files.isSymbolicLink(source)) {
                return null;
            }
            byte[] sourceBytes = Files.readAllBytes(source);
            byte[] sourceHash = sha256(sourceBytes);
            for (int attempt = 0; attempt < 100; attempt++) {
                Path candidate = nextCorruptPath(source);
                try {
                    Files.write(
                            candidate,
                            sourceBytes,
                            StandardOpenOption.CREATE_NEW,
                            StandardOpenOption.WRITE);
                } catch (FileAlreadyExistsException exists) {
                    continue; // never overwrite: pick the next candidate name
                }
                byte[] copyBytes = Files.readAllBytes(candidate);
                byte[] sourceAgain = Files.readAllBytes(source);
                boolean verified =
                        copyBytes.length == sourceBytes.length
                                && MessageDigest.isEqual(sourceHash, sha256(copyBytes))
                                && Arrays.equals(sourceBytes, sourceAgain);
                if (verified) {
                    return candidate;
                }
                try {
                    Files.deleteIfExists(candidate);
                } catch (Exception ignored) {
                    // Best effort cleanup of our own unverified copy.
                }
                return null;
            }
            return null;
        } catch (Exception ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to create preservation copy of corrupt bags.yml ("
                            + ex.getClass().getSimpleName()
                            + ")");
            return null;
        }
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static Path nextCorruptPath(Path source) {
        String base = source.getFileName().toString() + ".corrupt-" + System.currentTimeMillis();
        Path candidate = source.resolveSibling(base);
        int seq = 1;
        while (Files.exists(candidate)) {
            candidate = source.resolveSibling(base + "-" + seq);
            seq++;
        }
        return candidate;
    }

    private static final class BagRejected extends RuntimeException {
        BagRejected(String message) {
            super(message);
        }

        BagRejected(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static String encode(ItemStack stack) {
        if (stack == null || BagCurseRules.isAir(stack.getType())) {
            return "";
        }
        return Base64.getEncoder().encodeToString(stack.serializeAsBytes());
    }

    private static ItemStack decode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ItemStack.deserializeBytes(Base64.getDecoder().decode(raw));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    Map<UUID, BagInstance> snapshot() {
        return Map.copyOf(bags);
    }
}
