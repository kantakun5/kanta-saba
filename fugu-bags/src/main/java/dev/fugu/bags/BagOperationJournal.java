package dev.fugu.bags;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Append-only, single-writer operation journal for {@code bags.yml} mutations
 * (B-271 §8.1/§8.2, Dot改訂版). One record per line, UTF-8 TSV, first line {@code FUBAGOPS2}:
 * {@code parentOpId \t childOpId \t stageKey \t storeGeneration \t kind \t state \t createdAtMs
 * \t updatedAtMs \t recoveryB64url}.
 *
 * <p>Every operation has a persistent parent op id plus one child id per effective stage
 * ({@code PARENT}, {@code EFFECT}, {@code BAG_LEDGER}, {@code SOURCE_REMOVAL}, {@code BAG_RECEIPT},
 * {@code PLAYER_DELIVERY}). The {@code PARENT} line carries the recovery payload; child-stage
 * lines carry an empty payload. A parent reaches {@code CONFIRMED} only after all of its stage
 * children confirmed. {@code COMPENSATED} is recorded on the parent only by {@link
 * #appendCompensated} after a separate {@code COMPENSATE} operation — linked via its recovery
 * payload ({@code compensates=<parentOpId>}), under the same store generation, with every stage
 * confirmed — confirmed; it appends one parent line and never rewrites settled stage history,
 * and the aggregate stays {@code UNKNOWN} while any related stage is still live
 * ({@code ACCEPTED}/{@code PROCESSING}). {@code UNKNOWN} is not terminal in the file grammar: only the explicit
 * authoritative-evidence paths ({@link #resolveStageFromEvidence}, {@link #appendCompensated})
 * may leave it; plain transitions refuse.
 *
 * <p>Durability per append: the line is written under a short-lived exclusive {@code FileLock}
 * (another journal instance/process cannot append concurrently; overlap fails the append and
 * degrades this instance), {@code force(true)} runs, then the file is <b>read back</b> and the
 * last line must match the written line exactly. The in-memory record is updated only after
 * write + force + read-back all succeeded, so an {@code UNKNOWN} line that could not be saved is
 * never claimed as written: the last durable {@code PROCESSING} line stays the restart evidence.
 * Appends only ever add lines at the end; the canonical journal is never replaced or rewritten
 * (the sole exception is the non-overwriting {@code .corrupt-*} preservation copy on degradation).
 * A journal created by the pre-revision one-line format ({@code FUBAGOPS1}) therefore fails
 * closed as degraded instead of being silently reinterpreted.
 *
 * <p>Strict load: any corrupt row, truncated tail line, illegal transition, identity mismatch,
 * bad header, invalid UTF-8, or read failure degrades the journal ({@link #isDegraded()}),
 * refusing every ledger write, with a best-effort non-overwriting preservation copy. Dangling
 * {@code ACCEPTED}/{@code PROCESSING} children from a previous run are normalized to {@code
 * UNKNOWN} in memory only (file untouched, nothing auto-resolved or re-executed) and reported
 * via {@link #hasUnresolved()}.
 *
 * <p>B-271 Dot改訂 §8.1 (startup gate): a missing journal is <em>not</em> automatically a clean
 * first run. {@link BagStore} reconciles the canonical {@code bags.yml} with this journal before
 * the store is published: only a proven first run (no canonical file, no journal, no marker) may
 * durably initialize the journal (header creation + force + read-back, plus an existence marker
 * {@code bags-ops.tsv.exists} created the same way). An established canonical file with neither
 * journal nor marker is provenance-unknown journal loss and degrades without recreation.
 * Once the marker exists, a later disappearance of the journal file is an established-journal
 * loss: the journal degrades ({@code missing-journal}) and the empty file is never recreated.
 * A legacy {@code FUBAGOPS1} file still fails closed as {@code bad-header} with a preservation
 * copy, exactly as before. Symmetrically, an existing {@code FUBAGOPS2} journal whose marker is
 * certainly absent is <em>not</em> backfilled or adopted: the journal degrades as {@code
 * marker-missing} with both originals untouched, because a marker created retroactively would
 * fabricate establishment evidence. Existence is tri-state ({@link #existenceOf}): only {@link
 * NoSuchFileException} is {@code ABSENT}; permission/I/O failures are {@code UNKNOWN} and never
 * treated as absence (nothing is created or adopted on unknown existence).
 *
 * <p>Runtime integrity (Dot監査指摘対応): once established (valid journal loaded at startup, or
 * durably created by {@link #initializeDurably} on a proven true first run), every plain append
 * revalidates the on-disk journal before writing — regular file, exact tracked size and SHA-256
 * of the last durable content (verified again under the file lock), and an intact existence
 * marker. Any runtime deletion, truncation, replacement, or marker damage degrades this instance
 * ({@code journal-missing-runtime} / {@code journal-altered-runtime} /
 * {@code marker-missing-runtime} / {@code marker-altered-runtime}) without writing or recreating
 * anything: plain appends open without {@code CREATE} and never create a header/marker, so a
 * journal deleted mid-run can never be silently restarted as an empty history. Only
 * {@link #initializeDurably} (the approved true-first-run flow) creates header + marker.
 *
 * <p>All log lines use fixed reason codes and exception type names only — never opIds, UUIDs,
 * player names, item contents, exception messages, or absolute paths.
 */
final class BagOperationJournal {
    static final String HEADER = "FUBAGOPS2";
    static final String FILE_NAME = "bags-ops.tsv";
    /** Existence marker proving the journal was established; its loss pattern detects journal deletion. */
    static final String MARKER_FILE_NAME = FILE_NAME + ".exists";

    private static final String MARKER_CONTENT = "FUBAGOPS2-EXISTS\n";
    static final Set<String> KINDS =
            Set.of(
                    "CREATE",
                    "DELETE",
                    "STRIP_VANISHING",
                    "AUTO_DEPOSIT",
                    "GUI_DEPOSIT",
                    "GUI_WITHDRAW",
                    "LOCK_ESCROW",
                    "UNLOCK_ESCROW",
                    "COMPENSATE");
    static final Set<String> STAGES =
            Set.of(
                    "PARENT",
                    "EFFECT",
                    "BAG_LEDGER",
                    "SOURCE_REMOVAL",
                    "BAG_RECEIPT",
                    "PLAYER_DELIVERY");

    enum State {
        ACCEPTED,
        PROCESSING,
        CONFIRMED,
        DENIED,
        UNKNOWN,
        COMPENSATED
    }

    /**
     * Tri-state existence evidence. {@code Files.exists} conflates "certainly absent" with "could
     * not be determined" (both {@code false}); establishment decisions must never create or adopt
     * files on the conflated answer, so only {@link NoSuchFileException} counts as {@code ABSENT}.
     */
    enum Existence {
        PRESENT,
        ABSENT,
        UNKNOWN
    }

    /** Certain-absence-only existence probe: {@code NoSuchFileException} is the sole ABSENT signal. */
    static Existence existenceOf(Path path) {
        if (path == null) {
            return Existence.UNKNOWN;
        }
        try {
            Files.readAttributes(path, BasicFileAttributes.class);
            return Existence.PRESENT;
        } catch (NoSuchFileException ex) {
            return Existence.ABSENT;
        } catch (IOException | RuntimeException ex) {
            return Existence.UNKNOWN;
        }
    }

    record OpRecord(
            UUID parentOpId,
            UUID childOpId,
            String stageKey,
            String kind,
            long storeGeneration,
            State state,
            long createdAtMs,
            long updatedAtMs,
            String recoveryPayload) {}

    private record ParentInfo(
            UUID parentOpId, String kind, long storeGeneration, long createdAtMs, String recoveryPayload) {}

    private record ChildKey(UUID parentOpId, String stageKey) {}

    /** Durability seam: production forces the channel; tests inject failures here. */
    @FunctionalInterface
    interface Fsync {
        void sync(FileChannel channel) throws IOException;
    }

    static final Fsync FORCE_TRUE = channel -> channel.force(true);

    private final Path file;
    private final Path markerFile;
    private final Logger logger;
    private final Fsync fsync;
    private final Object lock = new Object();
    private final Map<ChildKey, OpRecord> children = new LinkedHashMap<>();
    private final Map<UUID, ParentInfo> parents = new LinkedHashMap<>();
    private final Set<UUID> childIds = new LinkedHashSet<>();
    private volatile boolean degraded;
    private volatile String issue;
    private volatile boolean fileExistedAtLoad;
    private volatile boolean markerExistedAtLoad;
    /**
     * Established = a valid journal was loaded at startup, or {@link #initializeDurably}
     * durably created it on a proven true first run. The tracked
     * {@link #knownDurableSize}/{@link #knownDurableSha256} always describe the last durable
     * content verified at load or after the last successful append; plain appends revalidate
     * the on-disk file against them and refuse (without recreating anything) on any mismatch.
     */
    private volatile boolean established;
    private volatile long knownDurableSize = -1L;
    private volatile byte[] knownDurableSha256;

    BagOperationJournal(Path file, Logger logger) {
        this(file, logger, FORCE_TRUE);
    }

    BagOperationJournal(Path file, Logger logger, Fsync fsync) {
        this.file = Objects.requireNonNull(file, "file");
        this.markerFile = file.resolveSibling(MARKER_FILE_NAME);
        this.logger = logger == null ? Logger.getLogger(BagOperationJournal.class.getName()) : logger;
        this.fsync = fsync == null ? FORCE_TRUE : fsync;
        load();
    }

    /** Whether the journal file existed when this instance loaded (startup-gate evidence). */
    boolean fileExistedAtLoad() {
        return fileExistedAtLoad;
    }

    /** Whether the existence marker was present at load (the journal had been established). */
    boolean markerExistedAtLoad() {
        return markerExistedAtLoad;
    }

    /** Whether any operation parent was loaded from the journal file. */
    boolean hasAnyRecord() {
        synchronized (lock) {
            return !parents.isEmpty();
        }
    }

    /** Whether any loaded parent belongs to a different canonical store generation. */
    boolean hasGenerationMismatch(long generation) {
        synchronized (lock) {
            for (ParentInfo parent : parents.values()) {
                if (parent.storeGeneration() != generation) {
                    return true;
                }
            }
            return false;
        }
    }

    /** Degrades this journal with a fixed reason code (startup-gate mismatches; safe to log). */
    void degradeWithReason(String reason) {
        degradeLocked(reason);
    }

    boolean isDegraded() {
        return degraded;
    }

    /** Fixed reason code (safe to log), or {@code null} when the journal loaded cleanly. */
    String issue() {
        return issue;
    }

    boolean hasParent(UUID parentOpId) {
        if (parentOpId == null) {
            return false;
        }
        synchronized (lock) {
            return parents.containsKey(parentOpId);
        }
    }

    /** Latest state of one stage child, or {@code null} when the parent/stage is unknown. */
    State childState(UUID parentOpId, String stageKey) {
        if (parentOpId == null || stageKey == null) {
            return null;
        }
        synchronized (lock) {
            OpRecord record = children.get(new ChildKey(parentOpId, stageKey));
            return record == null ? null : record.state();
        }
    }

    /**
     * Aggregate parent state: the explicit {@code PARENT} stage state when present (including
     * {@code COMPENSATED}); otherwise derived from children ({@code UNKNOWN} wins, then
     * non-terminal, then {@code CONFIRMED} only when every child confirmed). {@code null} when
     * the parent is unknown.
     */
    State parentState(UUID parentOpId) {
        if (parentOpId == null) {
            return null;
        }
        synchronized (lock) {
            return parentStateLocked(parentOpId, children, parents);
        }
    }

    /** Child state by child id, else the aggregate parent state; {@code null} when unknown. */
    State stateOf(UUID opId) {
        if (opId == null) {
            return null;
        }
        synchronized (lock) {
            for (OpRecord record : children.values()) {
                if (opId.equals(record.childOpId())) {
                    return record.state();
                }
            }
            return parentStateLocked(opId, children, parents);
        }
    }

    private static State parentStateLocked(
            UUID parentOpId, Map<ChildKey, OpRecord> childMap, Map<UUID, ParentInfo> parentMap) {
        if (!parentMap.containsKey(parentOpId)) {
            return null;
        }
        OpRecord parentRecord = childMap.get(new ChildKey(parentOpId, "PARENT"));
        boolean anyUnknown = false;
        boolean anyNonTerminal = false;
        boolean allConfirmed = true;
        boolean anyChild = false;
        for (Map.Entry<ChildKey, OpRecord> entry : childMap.entrySet()) {
            if (!parentOpId.equals(entry.getKey().parentOpId())) {
                continue;
            }
            anyChild = true;
            State state = entry.getValue().state();
            if (state == State.UNKNOWN) {
                anyUnknown = true;
            }
            if (state == State.ACCEPTED || state == State.PROCESSING) {
                anyNonTerminal = true;
            }
            if (state != State.CONFIRMED) {
                allConfirmed = false;
            }
        }
        if (parentRecord != null) {
            State parentStage = parentRecord.state();
            if (parentStage == State.COMPENSATED) {
                // Aggregate COMPENSATED only once no related stage is still live: UNKNOWN stage
                // lines remain as history and are covered by the separate confirmed COMPENSATE
                // operation, but an ACCEPTED/PROCESSING stage is unresolved and keeps UNKNOWN.
                return anyNonTerminal ? State.UNKNOWN : State.COMPENSATED;
            }
            if (parentStage == State.CONFIRMED) {
                // A CONFIRMED parent line never confirms a stage child that did not confirm:
                // parent CONFIRMED is an aggregate claim over all stages, so any child that
                // is not CONFIRMED (UNKNOWN wins) keeps the aggregate held as UNKNOWN.
                return allConfirmed && anyChild ? State.CONFIRMED : State.UNKNOWN;
            }
            if (parentStage == State.DENIED) {
                return State.DENIED;
            }
        }
        if (anyUnknown) {
            return State.UNKNOWN;
        }
        if (parentRecord != null) {
            return parentRecord.state();
        }
        if (!anyChild) {
            return null;
        }
        if (anyNonTerminal) {
            return State.PROCESSING;
        }
        return allConfirmed ? State.CONFIRMED : State.DENIED;
    }

    boolean hasUnresolved() {
        return unresolvedCount() > 0;
    }

    /** Number of parents held unresolved (a {@code COMPENSATED} parent is resolved). */
    int unresolvedCount() {
        synchronized (lock) {
            int count = 0;
            for (UUID parentOpId : parents.keySet()) {
                if (isParentUnresolvedLocked(parentOpId)) {
                    count++;
                }
            }
            return count;
        }
    }

    List<OpRecord> unresolvedRecords() {
        synchronized (lock) {
            List<OpRecord> out = new ArrayList<>();
            for (OpRecord record : children.values()) {
                if (record.state() == State.UNKNOWN
                        && isParentUnresolvedLocked(record.parentOpId())) {
                    out.add(record);
                }
            }
            return List.copyOf(out);
        }
    }

    private boolean isParentUnresolvedLocked(UUID parentOpId) {
        if (parentStateLocked(parentOpId, children, parents) == State.COMPENSATED) {
            return false;
        }
        for (Map.Entry<ChildKey, OpRecord> entry : children.entrySet()) {
            if (parentOpId.equals(entry.getKey().parentOpId())
                    && entry.getValue().state() == State.UNKNOWN) {
                return true;
            }
        }
        return false;
    }

    /**
     * Legacy single-stage adaptor (parent = child = {@code opId}, stage {@code BAG_LEDGER}):
     * the first call for an op must be {@code ACCEPTED} and carries the recovery payload; later
     * calls transition that child. Kept for compact internal/test uses; new flows should prefer
     * {@link #beginStage}/{@link #transitionStage}.
     */
    boolean append(UUID opId, String kind, long storeGeneration, State to, String recoveryPayload) {
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(to, "to");
        synchronized (lock) {
            OpRecord current = children.get(new ChildKey(opId, "BAG_LEDGER"));
            if (current == null) {
                if (to != State.ACCEPTED) {
                    degradeLocked("illegal-transition");
                    return false;
                }
                return beginStageLocked(opId, opId, "BAG_LEDGER", kind, storeGeneration, recoveryPayload);
            }
            return transitionLocked(opId, "BAG_LEDGER", to);
        }
    }

    /**
     * Appends the {@code ACCEPTED} line of one stage child (durable intent). Only the
     * {@code PARENT} stage carries a recovery payload; other stages always write an empty one.
     */
    boolean beginStage(
            UUID parentOpId, UUID childOpId, String stageKey, String kind, long storeGeneration,
            String recoveryPayload) {
        Objects.requireNonNull(parentOpId, "parentOpId");
        Objects.requireNonNull(childOpId, "childOpId");
        Objects.requireNonNull(stageKey, "stageKey");
        synchronized (lock) {
            String payload = "PARENT".equals(stageKey) ? Objects.requireNonNullElse(recoveryPayload, "") : "";
            return beginStageLocked(parentOpId, childOpId, stageKey, kind, storeGeneration, payload);
        }
    }

    private boolean beginStageLocked(
            UUID parentOpId, UUID childOpId, String stageKey, String kind, long storeGeneration,
            String payload) {
        if (degraded) {
            return false;
        }
        if (!STAGES.contains(stageKey) || kind == null || !KINDS.contains(kind)) {
            degradeLocked("illegal-transition");
            return false;
        }
        ChildKey key = new ChildKey(parentOpId, stageKey);
        if (children.containsKey(key) || childIds.contains(childOpId)) {
            degradeLocked("illegal-transition");
            return false;
        }
        ParentInfo parent = parents.get(parentOpId);
        if (parent != null
                && (!kind.equals(parent.kind()) || storeGeneration != parent.storeGeneration())) {
            degradeLocked("identity-mismatch");
            return false;
        }
        return writeRecordLocked(
                parentOpId, childOpId, stageKey, kind, storeGeneration,
                parent == null ? -1L : parent.createdAtMs(), State.ACCEPTED, payload);
    }

    /**
     * Plain stage transition. {@code UNKNOWN} is never left through this method, and {@code
     * COMPENSATED} is never written through it: both require their explicit evidence paths.
     * Any illegal plain transition degrades this journal instance.
     */
    boolean transitionStage(UUID parentOpId, String stageKey, State to) {
        Objects.requireNonNull(parentOpId, "parentOpId");
        Objects.requireNonNull(stageKey, "stageKey");
        Objects.requireNonNull(to, "to");
        synchronized (lock) {
            return transitionLocked(parentOpId, stageKey, to);
        }
    }

    private boolean transitionLocked(UUID parentOpId, String stageKey, State to) {
        if (degraded) {
            return false;
        }
        OpRecord current = children.get(new ChildKey(parentOpId, stageKey));
        if (current == null || to == State.COMPENSATED || !isLegalPlain(current.state(), to)) {
            degradeLocked("illegal-transition");
            return false;
        }
        return writeRecordLocked(
                current.parentOpId(), current.childOpId(), stageKey,
                current.kind(), current.storeGeneration(), current.createdAtMs(), to, "");
    }

    /**
     * Authoritative-evidence resolution of one {@code UNKNOWN} stage to {@code CONFIRMED} (the
     * effect and ledger are proven to have been applied) or {@code DENIED} (proven not applied).
     * The caller must hold the external/authoritative evidence; this journal only records the
     * transition. Precondition failures return {@code false} without degrading.
     */
    boolean resolveStageFromEvidence(UUID parentOpId, String stageKey, State to) {
        Objects.requireNonNull(parentOpId, "parentOpId");
        Objects.requireNonNull(stageKey, "stageKey");
        Objects.requireNonNull(to, "to");
        synchronized (lock) {
            if (degraded || (to != State.CONFIRMED && to != State.DENIED)) {
                return false;
            }
            OpRecord current = children.get(new ChildKey(parentOpId, stageKey));
            if (current == null || current.state() != State.UNKNOWN) {
                return false;
            }
            return writeRecordLocked(
                    current.parentOpId(), current.childOpId(), stageKey,
                    current.kind(), current.storeGeneration(), current.createdAtMs(), to, "");
        }
    }

    /**
     * Records {@code COMPENSATED} as the parent result, but only after the separate compensation
     * operation (its own parent id) reached aggregate {@code CONFIRMED} as a linked
     * {@code COMPENSATE} operation under the same store generation. The original stage history is
     * appended to (one new parent line), never erased or rewritten. Precondition failures return
     * {@code false} without degrading and without writing anything.
     */
    boolean appendCompensated(UUID parentOpId, UUID compensationParentOpId) {
        Objects.requireNonNull(parentOpId, "parentOpId");
        Objects.requireNonNull(compensationParentOpId, "compensationParentOpId");
        synchronized (lock) {
            if (degraded || parentOpId.equals(compensationParentOpId)) {
                return false;
            }
            ParentInfo original = parents.get(parentOpId);
            ParentInfo compensation = parents.get(compensationParentOpId);
            // §8.1 (Dot改訂): the compensation must be a separate COMPENSATE operation linked to
            // this parent in its recovery payload, under the same store generation, whose
            // aggregate state (every stage confirmed) is CONFIRMED. An unlinked or wrong-kind
            // confirmed op never compensates this parent. The in-memory gate here and the reload
            // validation in validateAggregates require exactly the same evidence, so an appended
            // COMPENSATED line can never degrade the journal on the next load.
            if (original == null
                    || compensation == null
                    || !"COMPENSATE".equals(compensation.kind())
                    || compensation.storeGeneration() != original.storeGeneration()
                    || compensation.recoveryPayload() == null
                    || !compensation.recoveryPayload().contains("compensates=" + parentOpId)
                    || parentStateLocked(compensationParentOpId, children, parents) != State.CONFIRMED) {
                return false;
            }
            OpRecord parentRecord = children.get(new ChildKey(parentOpId, "PARENT"));
            if (parentRecord == null
                    || parentRecord.state() == State.COMPENSATED
                    || parentRecord.state() == State.DENIED
                    || parentRecord.state() == State.ACCEPTED
                    || parentRecord.state() == State.PROCESSING) {
                return false;
            }
            // Every related stage must have settled (CONFIRMED/DENIED/UNKNOWN): a stage still
            // live in ACCEPTED/PROCESSING is unresolved, so the aggregate stays UNKNOWN until it
            // settles and the compensation evidence covers it. Settled stages are never rewritten
            // here; only the new COMPENSATED parent line below is appended.
            for (Map.Entry<ChildKey, OpRecord> entry : children.entrySet()) {
                if (parentOpId.equals(entry.getKey().parentOpId())
                        && (entry.getValue().state() == State.ACCEPTED
                                || entry.getValue().state() == State.PROCESSING)) {
                    return false;
                }
            }
            return writeRecordLocked(
                    parentRecord.parentOpId(), parentRecord.childOpId(), "PARENT",
                    parentRecord.kind(), parentRecord.storeGeneration(),
                    parentRecord.createdAtMs(), State.COMPENSATED, "");
        }
    }

    private static boolean isLegalPlain(State from, State to) {
        return switch (from) {
            case ACCEPTED -> to == State.PROCESSING || to == State.DENIED || to == State.UNKNOWN;
            case PROCESSING -> to == State.CONFIRMED || to == State.DENIED || to == State.UNKNOWN;
            // UNKNOWN is left only via the evidence/compensation paths, never plainly.
            case UNKNOWN, CONFIRMED, DENIED, COMPENSATED -> false;
        };
    }

    /** File-grammar legality used when reloading: evidence resolutions appear as plain lines. */
    private static boolean isLegalInFile(State from, String stageKey, State to) {
        if (isLegalPlain(from, to)) {
            return true;
        }
        if (from == State.UNKNOWN && (to == State.CONFIRMED || to == State.DENIED)) {
            return true;
        }
        return "PARENT".equals(stageKey)
                && to == State.COMPENSATED
                && (from == State.UNKNOWN || from == State.CONFIRMED);
    }

    /**
     * Writes one line durably (single-writer file lock + force + full-line read-back) and only
     * then updates the in-memory maps. Caller must hold {@link #lock}. On any failure this
     * instance is degraded and the in-memory state keeps the last durable record.
     *
     * <p>Runtime-integrity gate (Dot監査指摘対応): the established journal is revalidated before
     * every append — regular file, size and SHA-256 equal to the last durable state tracked at
     * load / after the last successful append (checked again under the file lock), header intact,
     * and the existence marker present with its exact content. Any mismatch degrades without
     * writing or recreating anything: the channel opens without {@code CREATE}, so a journal
     * deleted or truncated mid-run can never be restarted as an empty history. Only {@link
     * #initializeDurably} on a proven true first run creates header/marker; an unestablished
     * journal refuses plain appends outright.
     */
    private boolean writeRecordLocked(
            UUID parentOpId, UUID childOpId, String stageKey, String kind, long storeGeneration,
            long createdAtMs, State to, String payload) {
        if (degraded) {
            return false;
        }
        long now = System.currentTimeMillis();
        long created = createdAtMs >= 0L ? createdAtMs : now;
        String encodedPayload =
                payload == null || payload.isEmpty()
                        ? ""
                        : Base64.getUrlEncoder()
                                .withoutPadding()
                                .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        String line =
                String.join(
                        "\t",
                        parentOpId.toString(),
                        childOpId.toString(),
                        stageKey,
                        Long.toString(storeGeneration),
                        kind,
                        to.name(),
                        Long.toString(created),
                        Long.toString(now),
                        encodedPayload);
        byte[] lineBytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        if (!established || knownDurableSize < 0L || knownDurableSha256 == null) {
            logger.log(
                    Level.WARNING,
                    "Bag operation journal append refused: journal not established; ledger writes refused");
            degradeLocked("journal-not-established");
            return false;
        }
        String failure = runtimeIntegrityFailureLocked();
        if (failure != null) {
            logger.log(
                    Level.WARNING,
                    "Bag operation journal append refused; established journal or marker altered at runtime ("
                            + failure
                            + "); ledger writes refused");
            degradeLocked(failure);
            return false;
        }
        long sizeBefore = knownDurableSize;
        byte[] hashBefore = knownDurableSha256;
        String lockedFailure = null;
        try {
            // No CREATE: a journal deleted after the pre-check above must fail, never be recreated.
            // Windows rejects READ + APPEND; open READ+WRITE, revalidate via positional reads,
            // then seek to the durable end under the lock before appending the new line.
            try (FileChannel channel =
                    FileChannel.open(
                            file,
                            StandardOpenOption.READ,
                            StandardOpenOption.WRITE)) {
                FileLock fileLock;
                try {
                    fileLock = channel.tryLock();
                } catch (OverlappingFileLockException ex) {
                    // Another instance in this JVM holds the journal: single-writer exclusion.
                    throw new IOException("journal lock overlap", ex);
                }
                if (fileLock == null) {
                    throw new IOException("journal lock unavailable");
                }
                try {
                    // Revalidate under the lock (exact size + full-content digest through this
                    // channel) so alteration between the pre-check and lock acquisition is still
                    // caught before a single byte is written.
                    lockedFailure = runtimeIntegrityFailureLocked(channel);
                    if (lockedFailure == null) {
                        channel.position(channel.size());
                        ByteBuffer buffer = ByteBuffer.wrap(lineBytes);
                        while (buffer.hasRemaining()) {
                            channel.write(buffer);
                        }
                        fsync.sync(channel);
                    }
                } finally {
                    fileLock.release();
                }
            }
        } catch (IOException | RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Bag operation journal append failed ("
                            + ex.getClass().getSimpleName()
                            + "); operation journal degraded, ledger writes refused");
            degradeLocked("append-failed");
            return false;
        }
        if (lockedFailure != null) {
            logger.log(
                    Level.WARNING,
                    "Bag operation journal append refused under lock; established journal or marker altered at runtime ("
                            + lockedFailure
                            + "); ledger writes refused");
            degradeLocked(lockedFailure);
            return false;
        }
        // Read-back: the file must have grown by exactly this line, the tracked prefix must be
        // byte-identical (digest), the header must be intact, and the tail must be exactly the
        // line just forced.
        byte[] after;
        try {
            after = Files.readAllBytes(file);
        } catch (IOException | RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Bag operation journal read-back failed ("
                            + ex.getClass().getSimpleName()
                            + "); journal degraded");
            degradeLocked("readback-failed");
            return false;
        }
        boolean verified =
                after.length == sizeBefore + lineBytes.length
                        && MessageDigest.isEqual(
                                hashBefore, sha256(Arrays.copyOf(after, (int) sizeBefore)))
                        && Arrays.equals(
                                Arrays.copyOfRange(after, (int) sizeBefore, after.length), lineBytes)
                        && startsWithHeader(after);
        if (!verified) {
            logger.log(
                    Level.WARNING,
                    "Bag operation journal read-back mismatch; journal degraded");
            degradeLocked("readback-failed");
            return false;
        }
        knownDurableSize = after.length;
        knownDurableSha256 = sha256(after);
        OpRecord record =
                new OpRecord(parentOpId, childOpId, stageKey, kind, storeGeneration, to, created, now,
                        payload == null ? "" : payload);
        children.put(new ChildKey(parentOpId, stageKey), record);
        childIds.add(childOpId);
        parents.putIfAbsent(
                parentOpId, new ParentInfo(parentOpId, kind, storeGeneration, created, record.recoveryPayload()));
        return true;
    }

    /**
     * Read-only revalidation of the established journal before an append. Returns a fixed
     * failure reason, or {@code null} when the file is byte-identical to the tracked durable
     * state and the marker is intact. Never creates or repairs anything. Caller must hold
     * {@link #lock} and the journal must be established.
     */
    private String runtimeIntegrityFailureLocked() {
        if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)) {
            return "journal-missing-runtime";
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (IOException | RuntimeException ex) {
            return "journal-missing-runtime";
        }
        if (bytes.length != knownDurableSize
                || !MessageDigest.isEqual(knownDurableSha256, sha256(bytes))
                || !startsWithHeader(bytes)) {
            return "journal-altered-runtime";
        }
        return markerIntegrityFailureLocked();
    }

    /** Same revalidation through the locked channel (positional reads; appends unaffected). */
    private String runtimeIntegrityFailureLocked(FileChannel channel) {
        try {
            if (channel.size() != knownDurableSize) {
                return "journal-altered-runtime";
            }
            MessageDigest digest = newSha256();
            ByteBuffer chunk = ByteBuffer.allocate(8192);
            long position = 0L;
            while (position < knownDurableSize) {
                chunk.clear();
                chunk.limit((int) Math.min(chunk.capacity(), knownDurableSize - position));
                int read = channel.read(chunk, position);
                if (read < 0) {
                    return "journal-altered-runtime";
                }
                chunk.flip();
                digest.update(chunk);
                position += read;
            }
            // Digest equality also pins the header: the tracked content started with it.
            if (!MessageDigest.isEqual(knownDurableSha256, digest.digest())) {
                return "journal-altered-runtime";
            }
        } catch (IOException | RuntimeException ex) {
            return "journal-altered-runtime";
        }
        return markerIntegrityFailureLocked();
    }

    /** Read-only marker check: present, regular, and exactly the established content. */
    private String markerIntegrityFailureLocked() {
        if (!Files.isRegularFile(markerFile) || Files.isSymbolicLink(markerFile)) {
            return "marker-missing-runtime";
        }
        try {
            if (!MARKER_CONTENT.equals(Files.readString(markerFile, StandardCharsets.UTF_8))) {
                return "marker-altered-runtime";
            }
        } catch (IOException | RuntimeException ex) {
            return "marker-altered-runtime";
        }
        return null;
    }

    private static boolean startsWithHeader(byte[] bytes) {
        byte[] header = (HEADER + "\n").getBytes(StandardCharsets.UTF_8);
        if (bytes.length < header.length) {
            return false;
        }
        for (int i = 0; i < header.length; i++) {
            if (bytes[i] != header[i]) {
                return false;
            }
        }
        return true;
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /**
     * Best-effort durability of the journal file's directory entry after first creation. Some
     * platforms (Windows) do not support directory fsync; the file data itself is always forced
     * before this runs, so a failure here never turns a durable append into a false one.
     */
    private void syncParentDirectoryBestEffort() {
        Path parent = file.toAbsolutePath().getParent();
        if (parent == null) {
            return;
        }
        try (FileChannel channel = FileChannel.open(parent, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (Exception ignored) {
            // Unsupported on this platform; documented best effort only.
        }
    }

    /**
     * Durably creates a header-only journal plus the existence marker (Dot改訂 §8.1 startup
     * gate). Called by {@link BagStore} only for a proven true first run (no canonical file, no
     * journal, no marker): either both files are durable (creation + {@code force(true)} +
     * read-back verified) or this journal degrades and no ledger operation is ever accepted on
     * top of a half-created journal. An already-established journal is only revalidated (never
     * healed); a journal that appeared after load is adopted only when exactly pristine
     * header-only. This is the <em>only</em> path that creates header/marker.
     */
    boolean initializeDurably() {
        synchronized (lock) {
            if (degraded) {
                return false;
            }
            if (established) {
                // Already established (loaded or initialized): never heal a runtime-altered
                // journal/marker here. Intact state stays initialized; divergence degrades.
                String failure =
                        knownDurableSha256 == null
                                ? "journal-not-established"
                                : runtimeIntegrityFailureLocked();
                if (failure != null) {
                    logger.log(
                            Level.WARNING,
                            "Bag operation journal initialization refused; established journal or marker altered ("
                                    + failure
                                    + "); ledger writes refused");
                    degradeLocked(failure);
                    return false;
                }
                return true;
            }
            Existence journalExistence = existenceOf(file);
            Existence markerExistence = existenceOf(markerFile);
            if (journalExistence == Existence.UNKNOWN || markerExistence == Existence.UNKNOWN) {
                // Unknown existence is never absence: do not create (or adopt) anything.
                logger.log(
                        Level.WARNING,
                        "Bag operation journal initialization refused: journal/marker existence unknown; ledger writes refused");
                degradeLocked("existence-unknown");
                return false;
            }
            if (journalExistence == Existence.PRESENT || markerExistence == Existence.PRESENT) {
                return adoptPristineHeaderOnlyLocked();
            }
            try {
                Path parent = file.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                byte[] headerBytes = (HEADER + "\n").getBytes(StandardCharsets.UTF_8);
                try (FileChannel channel =
                        FileChannel.open(
                                file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    FileLock fileLock;
                    try {
                        fileLock = channel.tryLock();
                    } catch (OverlappingFileLockException ex) {
                        throw new IOException("journal lock overlap", ex);
                    }
                    if (fileLock == null) {
                        throw new IOException("journal lock unavailable");
                    }
                    try {
                        ByteBuffer buffer = ByteBuffer.wrap(headerBytes);
                        while (buffer.hasRemaining()) {
                            channel.write(buffer);
                        }
                        channel.force(true);
                    } finally {
                        fileLock.release();
                    }
                }
                syncParentDirectoryBestEffort();
                byte[] created = Files.readAllBytes(file);
                if (!Arrays.equals(created, headerBytes)) {
                    degradeLocked("readback-failed");
                    return false;
                }
                knownDurableSize = created.length;
                knownDurableSha256 = sha256(created);
            } catch (IOException | RuntimeException ex) {
                logger.log(
                        Level.WARNING,
                        "Failed to initialize bag operation journal ("
                                + ex.getClass().getSimpleName()
                                + "); operation journal degraded, ledger writes refused");
                degradeLocked("first-init-failed");
                return false;
            }
            fileExistedAtLoad = true;
            if (!ensureMarkerLocked()) {
                degradeLocked("marker-init-failed");
                return false;
            }
            established = true;
            return true;
        }
    }

    /**
     * Adopts a journal that appeared after load only when it is exactly the pristine
     * header-only file, then backfills/verifies the marker and starts tracking its digest.
     * Anything else (empty file, foreign content, marker-only, non-regular path) degrades as
     * runtime alteration: initialization is never a repair path for established damage.
     * Caller must hold {@link #lock}; the journal is neither established nor degraded.
     */
    private boolean adoptPristineHeaderOnlyLocked() {
        if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)) {
            logger.log(
                    Level.WARNING,
                    "Bag operation journal initialization refused: journal missing, non-regular, or marker-only; ledger writes refused");
            degradeLocked(
                    existenceOf(markerFile) == Existence.PRESENT
                                    && existenceOf(file) != Existence.PRESENT
                            ? "missing-journal"
                            : "journal-altered-runtime");
            return false;
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (IOException | RuntimeException ex) {
            degradeLocked("journal-altered-runtime");
            return false;
        }
        byte[] headerBytes = (HEADER + "\n").getBytes(StandardCharsets.UTF_8);
        if (!Arrays.equals(bytes, headerBytes)) {
            logger.log(
                    Level.WARNING,
                    "Bag operation journal initialization refused: pre-existing journal is not the pristine header-only file; ledger writes refused");
            degradeLocked("journal-altered-runtime");
            return false;
        }
        knownDurableSize = bytes.length;
        knownDurableSha256 = sha256(bytes);
        fileExistedAtLoad = true;
        if (!ensureMarkerLocked()) {
            degradeLocked("marker-init-failed");
            return false;
        }
        established = true;
        return true;
    }

    /** Creates (or verifies) the existence marker durably. Caller must hold {@link #lock}. */
    private boolean ensureMarkerLocked() {
        try {
            if (Files.isRegularFile(markerFile)) {
                return MARKER_CONTENT.equals(Files.readString(markerFile, StandardCharsets.UTF_8));
            }
            Existence markerExistence = existenceOf(markerFile);
            if (markerExistence == Existence.PRESENT) {
                return false; // a non-regular marker is not proof of anything
            }
            if (markerExistence == Existence.UNKNOWN) {
                // Unknown existence is never absence: never create a marker on this evidence.
                logger.log(
                        Level.WARNING,
                        "Bag operation journal marker existence unknown; marker not created");
                return false;
            }
            try (FileChannel channel =
                    FileChannel.open(
                            markerFile,
                            StandardOpenOption.CREATE_NEW,
                            StandardOpenOption.WRITE)) {
                ByteBuffer buffer =
                        ByteBuffer.wrap(MARKER_CONTENT.getBytes(StandardCharsets.UTF_8));
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            syncParentDirectoryBestEffort();
            boolean verified =
                    MARKER_CONTENT.equals(Files.readString(markerFile, StandardCharsets.UTF_8));
            if (verified) {
                markerExistedAtLoad = true;
            }
            return verified;
        } catch (IOException | RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to create bag operation journal existence marker ("
                            + ex.getClass().getSimpleName()
                            + ")");
            return false;
        }
    }

    private void load() {
        Path path = file;
        Existence journalExistence = existenceOf(path);
        Existence markerExistence = existenceOf(markerFile);
        fileExistedAtLoad = journalExistence == Existence.PRESENT;
        markerExistedAtLoad = markerExistence == Existence.PRESENT;
        if (journalExistence == Existence.UNKNOWN || markerExistence == Existence.UNKNOWN) {
            // Unknown existence is never absence: neither create nor adopt anything on an
            // I/O-error {@code false} from an exists-style probe.
            degradeLocked("existence-unknown");
            return;
        }
        if (markerExistedAtLoad && !Files.isRegularFile(markerFile)) {
            degradeLocked("marker-unreadable");
            return;
        }
        if (!fileExistedAtLoad) {
            if (markerExistedAtLoad) {
                // Established-journal loss (Dot改訂 §8.1): the marker proves this journal once
                // existed, so its disappearance is provenance-unknown damage, not a first run.
                // Degrade without recreating an empty journal; BagStore keeps canonical reads
                // available for safe diagnosis but refuses every dependent effect.
                degradeLocked("missing-journal");
            }
            // Otherwise genuinely unproven here: BagStore decides (true first run, legacy
            // canonical cutover, or canonical-blocked no-init) before publishing the store.
            return;
        }
        byte[] bytes;
        try {
            if (Files.isDirectory(path)) {
                throw new IOException("journal path is a directory");
            }
            bytes = Files.readAllBytes(path);
        } catch (IOException | RuntimeException ex) {
            degradeLocked("read-failed");
            return;
        }
        if (bytes.length == 0) {
            degradeLocked("empty-journal");
            return;
        }
        String text;
        try {
            text =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes))
                            .toString();
        } catch (CharacterCodingException ex) {
            degradeLocked("not-utf8");
            return;
        }
        if (!text.endsWith("\n")) {
            degradeLocked("truncated-tail");
            return;
        }
        String[] lines = text.split("\n", -1);
        if (lines.length < 2 || !HEADER.equals(lines[0])) {
            degradeLocked("bad-header");
            return;
        }
        Map<ChildKey, OpRecord> parsedChildren = new LinkedHashMap<>();
        Map<UUID, ParentInfo> parsedParents = new LinkedHashMap<>();
        Set<UUID> parsedChildIds = new LinkedHashSet<>();
        for (int i = 1; i < lines.length - 1; i++) {
            String line = lines[i];
            if (line.isEmpty()) {
                degradeLocked("blank-line");
                return;
            }
            String failure = parseLine(line, parsedChildren, parsedParents, parsedChildIds);
            if (failure != null) {
                degradeLocked(failure);
                return;
            }
        }
        String aggregateFailure = validateAggregates(parsedChildren, parsedParents);
        if (aggregateFailure != null) {
            degradeLocked(aggregateFailure);
            return;
        }
        // Restart normalization: dangling ACCEPTED/PROCESSING children become UNKNOWN in memory
        // only. The file is never rewritten here and nothing is re-executed automatically.
        for (Map.Entry<ChildKey, OpRecord> entry : parsedChildren.entrySet()) {
            OpRecord record = entry.getValue();
            if (record.state() == State.ACCEPTED || record.state() == State.PROCESSING) {
                entry.setValue(
                        new OpRecord(
                                record.parentOpId(),
                                record.childOpId(),
                                record.stageKey(),
                                record.kind(),
                                record.storeGeneration(),
                                State.UNKNOWN,
                                record.createdAtMs(),
                                record.updatedAtMs(),
                                record.recoveryPayload()));
            }
        }
        // A valid existing FUBAGOPS2 journal whose marker is certainly absent is never
        // backfilled and its contents are never adopted: retroactively creating the marker
        // would fabricate establishment evidence and hide a possible marker deletion. The
        // originals stay untouched (no marker recreation, no journal rewrite) and the journal
        // degrades with the fixed reason only. Marker creation remains exclusive to the
        // proven true-first-run path ({@link #initializeDurably} on no journal/no marker/no
        // canonical file, decided by BagStore before publication).
        if (markerExistence == Existence.ABSENT) {
            degradeLocked("marker-missing");
            return;
        }
        synchronized (lock) {
            children.putAll(parsedChildren);
            parents.putAll(parsedParents);
            childIds.addAll(parsedChildIds);
            // Track the exact durable bytes just validated: every plain append revalidates
            // size + SHA-256 (+ marker) against this baseline before writing anything.
            knownDurableSize = bytes.length;
            knownDurableSha256 = sha256(bytes);
            established = true;
        }
    }

    private static String validateAggregates(
            Map<ChildKey, OpRecord> childMap, Map<UUID, ParentInfo> parentMap) {
        for (UUID parentOpId : parentMap.keySet()) {
            OpRecord parentRecord = childMap.get(new ChildKey(parentOpId, "PARENT"));
            if (parentRecord == null) {
                continue;
            }
            if (parentRecord.state() == State.CONFIRMED) {
                for (Map.Entry<ChildKey, OpRecord> entry : childMap.entrySet()) {
                    if (parentOpId.equals(entry.getKey().parentOpId())
                            && !"PARENT".equals(entry.getKey().stageKey())
                            && entry.getValue().state() != State.CONFIRMED) {
                        return "inconsistent-parent";
                    }
                }
            }
            if (parentRecord.state() == State.COMPENSATED) {
                // Same evidence as the appendCompensated gate: a separate COMPENSATE operation,
                // linked via its recovery payload, under the same store generation, whose
                // aggregate state (every stage confirmed) is CONFIRMED. A bare CONFIRMED parent
                // line on the compensation op does not count.
                ParentInfo original = parentMap.get(parentOpId);
                boolean compensationConfirmed = false;
                for (ParentInfo info : parentMap.values()) {
                    if (info.parentOpId().equals(parentOpId)) {
                        continue;
                    }
                    if ("COMPENSATE".equals(info.kind())
                            && original != null
                            && info.storeGeneration() == original.storeGeneration()
                            && info.recoveryPayload() != null
                            && info.recoveryPayload().contains("compensates=" + parentOpId)
                            && parentStateLocked(info.parentOpId(), childMap, parentMap)
                                    == State.CONFIRMED) {
                        compensationConfirmed = true;
                    }
                }
                if (!compensationConfirmed) {
                    return "inconsistent-parent";
                }
            }
        }
        return null;
    }

    /** Returns a fixed failure reason, or {@code null} after merging the line into the maps. */
    private static String parseLine(
            String line,
            Map<ChildKey, OpRecord> parsedChildren,
            Map<UUID, ParentInfo> parsedParents,
            Set<UUID> parsedChildIds) {
        String[] fields = line.split("\t", -1);
        if (fields.length != 9) {
            return "bad-columns";
        }
        UUID parentOpId;
        UUID childOpId;
        try {
            parentOpId = UUID.fromString(fields[0]);
            childOpId = UUID.fromString(fields[1]);
        } catch (RuntimeException ex) {
            return "bad-op-id";
        }
        String stageKey = fields[2];
        if (!STAGES.contains(stageKey)) {
            return "unknown-stage";
        }
        long generation;
        long created;
        long updated;
        try {
            generation = Long.parseLong(fields[3]);
            created = Long.parseLong(fields[6]);
            updated = Long.parseLong(fields[7]);
        } catch (RuntimeException ex) {
            return "bad-number";
        }
        if (generation < 0L || created < 0L || updated < created) {
            return "bad-number";
        }
        String kind = fields[4];
        if (!KINDS.contains(kind)) {
            return "unknown-kind";
        }
        State state;
        try {
            state = State.valueOf(fields[5]);
        } catch (RuntimeException ex) {
            return "unknown-state";
        }
        String payload;
        try {
            payload =
                    fields[8].isEmpty()
                            ? ""
                            : new String(
                                    Base64.getUrlDecoder().decode(fields[8]), StandardCharsets.UTF_8);
        } catch (RuntimeException ex) {
            return "bad-recovery";
        }
        if (state != State.ACCEPTED && !payload.isEmpty()) {
            return "bad-recovery";
        }
        ChildKey key = new ChildKey(parentOpId, stageKey);
        OpRecord current = parsedChildren.get(key);
        ParentInfo parent = parsedParents.get(parentOpId);
        if (current == null) {
            if (state != State.ACCEPTED) {
                return "illegal-transition";
            }
            if (!parsedChildIds.add(childOpId)) {
                return "child-id-collision";
            }
            if (parent == null) {
                parsedParents.put(
                        parentOpId, new ParentInfo(parentOpId, kind, generation, created, payload));
            } else if (!kind.equals(parent.kind())
                    || generation != parent.storeGeneration()
                    || created != parent.createdAtMs()) {
                return "identity-mismatch";
            }
            parsedChildren.put(
                    key,
                    new OpRecord(parentOpId, childOpId, stageKey, kind, generation, state, created, updated, payload));
            return null;
        }
        if (!childOpId.equals(current.childOpId())
                || !kind.equals(current.kind())
                || generation != current.storeGeneration()
                || created != current.createdAtMs()) {
            return "identity-mismatch";
        }
        if (!isLegalInFile(current.state(), stageKey, state)) {
            return current.state() == State.ACCEPTED && state == State.ACCEPTED
                    ? "duplicate-accept"
                    : "illegal-transition";
        }
        parsedChildren.put(
                key,
                new OpRecord(
                        parentOpId,
                        childOpId,
                        stageKey,
                        current.kind(),
                        current.storeGeneration(),
                        state,
                        current.createdAtMs(),
                        updated,
                        current.recoveryPayload()));
        return null;
    }

    private void degradeLocked(String reason) {
        synchronized (lock) {
            if (degraded) {
                return;
            }
            degraded = true;
            issue = reason;
            Path preserved = preserveCorruptOriginal();
            logger.log(
                    Level.SEVERE,
                    "Bag operation journal is degraded (" + reason + "); ledger writes refused"
                            + (preserved != null ? "; preservation copy created" : ""));
        }
    }

    /**
     * Same non-overwriting, verified-copy discipline as the {@code bags.yml} preservation copy:
     * {@code CREATE_NEW} candidates only, size + SHA-256 verified against the source generation,
     * and an unverified copy of our own making is removed. Returns {@code null} on any failure;
     * degradation is never lifted by a preservation failure.
     */
    private Path preserveCorruptOriginal() {
        Path source = file;
        try {
            if (existenceOf(source) != Existence.PRESENT
                    || Files.isDirectory(source)
                    || Files.isSymbolicLink(source)) {
                return null;
            }
            byte[] sourceBytes = Files.readAllBytes(source);
            byte[] sourceHash = sha256(sourceBytes);
            for (int attempt = 0; attempt < 100; attempt++) {
                String base =
                        source.getFileName().toString() + ".corrupt-" + System.currentTimeMillis();
                Path candidate = source.resolveSibling(base);
                int seq = 1;
                while (Files.exists(candidate)) {
                    candidate = source.resolveSibling(base + "-" + seq);
                    seq++;
                }
                try {
                    Files.write(
                            candidate,
                            sourceBytes,
                            StandardOpenOption.CREATE_NEW,
                            StandardOpenOption.WRITE);
                } catch (FileAlreadyExistsException exists) {
                    continue;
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
                } catch (RuntimeException ignored) {
                    // Best effort cleanup of our own unverified copy.
                }
                return null;
            }
            return null;
        } catch (Exception ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to create preservation copy of degraded bag operation journal ("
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
}
