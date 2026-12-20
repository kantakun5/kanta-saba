package dev.fugu.playerux;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Append-only, fsync-backed operation journal for the pet registry ({@code pet-ops.tsv}).
 *
 * <p>Each irreversible ledger-dependent pet operation is recorded before its external side
 * effect: {@code ACCEPTED} (intent), optionally {@code PREPARED} (a non-public preparation row
 * for soul-gear capture/reclaim/release: the existing soul/holding record is never closed or
 * cleared on the strength of a prepared row alone), then {@code PROCESSING} (just before the
 * side effect), and only after the domain ledger ({@code pets.yml}) has been atomically saved
 * successfully may the operation be marked {@code CONFIRMED}. Failures proven to have had no
 * side effect are {@code DENIED}; anything uncertain after a side effect (save failure,
 * generation change, exception) is {@code UNKNOWN} and is held across restarts — never
 * auto-retried, auto-refunded or auto-re-granted. Per §8.1 {@code UNKNOWN} is not terminal:
 * it can be resolved only by {@link #resolveUnknown} with an authoritative-evidence hash, or
 * by {@link #compensated} after a separate confirmed compensation child op — and the parent
 * aggregate becomes {@code COMPENSATED} only when every related stage child is resolved
 * ({@link #allChildStagesResolved}); a confirmed original stage is never overwritten. The generic
 * confirm/deny paths refuse to move an {@code UNKNOWN} op. Separate effect stages (charge,
 * item consume, refund compensation, tame consume/PDC/register, ...) run as child ops linked
 * to their parent by {@code parentOpId}+{@code stage} with their own fixed keys. A corrupt or
 * partially-written journal degrades the whole journal ({@code opsDegraded}) so every
 * ledger-dependent write is refused, and a verified non-overwriting preservation copy is
 * attempted.
 *
 * <p>Log lines never contain op ids, UUIDs, player names, item contents or exception messages:
 * fixed reasons and exception type names only. The journal file itself stores only hashes and
 * fixed idempotency keys required for reconciliation, never raw item/name content.
 */
final class PetOperationJournal {
    enum State {
        ACCEPTED,
        PREPARED,
        PROCESSING,
        CONFIRMED,
        DENIED,
        UNKNOWN,
        COMPENSATED
    }

    /**
     * One journalled operation. {@code petId}/{@code ownerId} are null when recorded as {@code -}.
     * {@code parentOpId}/{@code stage} link a stage child op to its parent ({@code -} for parents);
     * {@code evidenceHash} is {@code -} except on evidence/compensation resolution lines.
     */
    record OpRecord(
            String opId,
            String kind,
            State state,
            long generation,
            UUID petId,
            UUID ownerId,
            String contentHash,
            String chargeKey,
            String refundKey,
            long createdMs,
            long updatedMs,
            String reason,
            String parentOpId,
            String stage,
            String evidenceHash) {
        /** Terminal states are immutable; {@code UNKNOWN} is explicitly not terminal (§8.1). */
        boolean terminal() {
            return state == State.CONFIRMED || state == State.DENIED || state == State.COMPENSATED;
        }

        OpRecord withTransition(State newState, String newReason, String newEvidenceHash, long newUpdatedMs) {
            return new OpRecord(
                    opId, kind, newState, generation, petId, ownerId, contentHash, chargeKey, refundKey,
                    createdMs, newUpdatedMs, newReason, parentOpId, stage, newEvidenceHash);
        }
    }

    /** Caller-side handle for one in-flight operation (kept in memory only, never logged). */
    static final class OpHandle {
        private final String opId;
        private final String kind;
        private final long generation;
        private final UUID petId;
        private final UUID ownerId;
        private final String contentHash;
        private final String chargeKey;
        private final String refundKey;
        private final long createdMs;
        private final String parentOpId;
        private final String stage;
        private final String writerId;

        OpHandle(
                String opId,
                String kind,
                long generation,
                UUID petId,
                UUID ownerId,
                String contentHash,
                String chargeKey,
                String refundKey,
                long createdMs,
                String parentOpId,
                String stage,
                String writerId) {
            this.opId = opId;
            this.kind = kind;
            this.generation = generation;
            this.petId = petId;
            this.ownerId = ownerId;
            this.contentHash = contentHash;
            this.chargeKey = chargeKey;
            this.refundKey = refundKey;
            this.createdMs = createdMs;
            this.parentOpId = parentOpId;
            this.stage = stage;
            this.writerId = writerId;
        }

        String opId() {
            return opId;
        }

        String kind() {
            return kind;
        }

        long generation() {
            return generation;
        }

        UUID petId() {
            return petId;
        }

        UUID ownerId() {
            return ownerId;
        }

        String chargeKey() {
            return chargeKey;
        }

        String refundKey() {
            return refundKey;
        }

        String contentHash() {
            return contentHash;
        }

        String parentOpId() {
            return parentOpId;
        }

        String stage() {
            return stage;
        }
    }

    /** Failure-injection seam for tests: invoked before each append; throw to simulate fsync failure. */
    @FunctionalInterface
    interface AppendHook {
        void beforeAppend(Path journalPath) throws IOException;
    }

    static volatile AppendHook appendHookForTest;

    /**
     * Strict tri-state journal existence (B-271 runtime integrity): only a proven
     * {@link NoSuchFileException} is {@link #ABSENT}; any other I/O or permission failure is
     * {@link #UNKNOWN} and must never create or adopt a journal. {@code Files.exists} is
     * deliberately not used for these decisions because it collapses unknown to absent.
     */
    enum Existence {
        PRESENT,
        ABSENT,
        UNKNOWN
    }

    /** Failure-injection seam for tests: replaces the real existence probe when set. */
    @FunctionalInterface
    interface ExistenceProbe {
        Existence probe(Path journalPath);
    }

    static volatile ExistenceProbe existenceProbeForTest;

    private Existence probeExistence() {
        ExistenceProbe probe = existenceProbeForTest;
        if (probe != null) {
            try {
                Existence result = probe.probe(journalPath);
                return result == null ? Existence.UNKNOWN : result;
            } catch (RuntimeException ex) {
                return Existence.UNKNOWN;
            }
        }
        try {
            // NOFOLLOW so a dangling symlink still probes PRESENT (and degrades as a link).
            Files.readAttributes(journalPath, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return Existence.PRESENT;
        } catch (NoSuchFileException ex) {
            return Existence.ABSENT;
        } catch (IOException | RuntimeException ex) {
            return Existence.UNKNOWN;
        }
    }

    private static final String HEADER = "FUPETOPS1";
    /** Legacy line shape (13 fields, pre parent/stage/evidence extension). */
    private static final int LEGACY_FIELD_COUNT = 13;
    /** Current line shape: legacy fields plus parentOpId, stage, evidenceHash. */
    private static final int FIELD_COUNT = 16;

    private final Path journalPath;
    private final Logger logger;
    /** Identity of this journal instance as the sole writer; handles from other instances are refused. */
    private final String writerId = UUID.randomUUID().toString();
    private final Map<String, OpRecord> opsById = new LinkedHashMap<>();
    private volatile boolean opsDegraded;
    private volatile boolean preservationAttempted;
    private volatile Path lastPreservedCopy;
    /**
     * Known durable size + SHA-256 of the established journal file (B-271 runtime integrity),
     * refreshed only after a load, a durable initialization, or a verified append. Guarded by
     * this journal's monitor (every mutating entry point is synchronized). An established
     * journal whose on-disk file no longer matches these values is never appended to again.
     */
    private long knownDurableSize = -1L;
    private String knownDurableSha256;
    private boolean knownEstablished;

    /** Known durable journal size, or {@code -1} when no journal has been established. */
    synchronized long knownDurableSize() {
        return knownDurableSize;
    }

    /** Known durable journal SHA-256 hex, or {@code null} when not established. */
    synchronized String knownDurableSha256() {
        return knownDurableSha256;
    }

    /** True once a load, initialization or verified append established the durable journal. */
    synchronized boolean isKnownEstablished() {
        return knownEstablished;
    }

    PetOperationJournal(Path journalPath, Logger logger) {
        this.journalPath = journalPath;
        this.logger = logger == null ? Logger.getLogger(PetOperationJournal.class.getName()) : logger;
        load();
    }

    Path journalPath() {
        return journalPath;
    }

    boolean isOpsDegraded() {
        return opsDegraded;
    }

    /** True when any operation record was loaded (used by the ledger's strict first-run check). */
    synchronized boolean hasAnyRecords() {
        return !opsById.isEmpty();
    }

    /** Kind of the durable first-run initialization record (the journal's meta record). */
    static final String INIT_KIND = "INIT";

    /**
     * True only when the journal holds exactly the durable first-run initialization record
     * ({@code INIT}, CONFIRMED) and nothing else. Such a journal proves a verified first run
     * whose first ledger save has not happened yet (or has happened without any journalled op):
     * it must not make a missing ledger look like a disappeared generation on the next start.
     */
    synchronized boolean hasOnlyInitializationRecord() {
        if (opsById.size() != 1) {
            return false;
        }
        OpRecord only = opsById.values().iterator().next();
        return INIT_KIND.equals(only.kind()) && only.state() == State.CONFIRMED;
    }

    /**
     * Marks the journal degraded because an existing ledger was found without any operation
     * journal (§8.1: existing / unknown-provenance journal absence is {@code opsDegraded} —
     * never silently recreate an empty journal over an existing canonical ledger). Idempotent:
     * an already-degraded journal keeps its first degradation reason.
     */
    synchronized void degradeForMissingJournal() {
        markDegraded("existing ledger without operation journal");
    }

    /**
     * Durably initializes the journal for a verified genuine first run (§8.1): writes the header
     * plus the {@code INIT} meta record (ACCEPTED→CONFIRMED as one forced payload with byte
     * read-back verification and parent-directory sync) so the first run is provable on later
     * starts. Idempotent when only the INIT record exists. Returns false — and degrades the
     * journal — when the initialization cannot be made durable; callers must then fail closed
     * instead of treating the run as a normal first run.
     */
    synchronized boolean initializeDurable() {
        if (opsDegraded) {
            return false;
        }
        if (hasOnlyInitializationRecord()) {
            // Idempotent only while the established INIT journal is still provably present;
            // a missing/unverifiable file at this point is a runtime-integrity failure.
            if (knownEstablished && probeExistence() == Existence.PRESENT) {
                return true;
            }
            markDegraded("initialized journal missing or unverifiable at initialization");
            return false;
        }
        if (hasAnyRecords() || probeExistence() != Existence.ABSENT) {
            // Not a genuine first run. PRESENT (any pre-existing/fragment file, or a file
            // that appeared after load) fails and degrades without truncation; UNKNOWN
            // (existence cannot be proven absent) likewise never creates or adopts.
            markDegraded(
                    hasAnyRecords()
                            ? "journal already exists at initialization"
                            : "journal existence not proven absent at initialization");
            return false;
        }
        long now = System.currentTimeMillis();
        String hash = sha256Hex("FUPETOPS1-INIT".getBytes(StandardCharsets.UTF_8));
        OpRecord accepted =
                new OpRecord(
                        UUID.randomUUID().toString(), INIT_KIND, State.ACCEPTED, 0L, null, null,
                        hash, "-", "-", now, now, "-", "-", "-", "-");
        OpRecord confirmed =
                new OpRecord(
                        accepted.opId(), INIT_KIND, State.CONFIRMED, 0L, null, null,
                        hash, "-", "-", now, now, "-", "-", "-", "-");
        String payload = HEADER + "\n" + formatLine(accepted) + "\n" + formatLine(confirmed) + "\n";
        if (!writeExactPayloadDurably(payload)) {
            markDegraded("first-run journal initialization not durable");
            return false;
        }
        opsById.put(confirmed.opId(), confirmed);
        return true;
    }

    /**
     * Writes exactly {@code payload} to a not-yet-existing journal file under the exclusive
     * writer lock, forces it to storage and reads the written bytes back for comparison (same
     * durability gate as {@link #appendLine}). Used only for first-run initialization. The file
     * is opened {@code CREATE_NEW}: a file that appeared after the caller's absence probe
     * fails with {@link FileAlreadyExistsException} and is never truncated or adopted.
     */
    private boolean writeExactPayloadDurably(String payload) {
        AppendHook hook = appendHookForTest;
        try {
            if (hook != null) {
                hook.beforeAppend(journalPath);
            }
            Path parent = journalPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
            try (FileChannel channel =
                    FileChannel.open(
                            journalPath, StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW)) {
                FileLock lock;
                try {
                    lock = channel.tryLock();
                } catch (OverlappingFileLockException ex) {
                    return false;
                }
                if (lock == null) {
                    return false;
                }
                try {
                    ByteBuffer buffer = ByteBuffer.wrap(payloadBytes);
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                    channel.force(true);
                } finally {
                    lock.release();
                }
            }
            byte[] readBack = new byte[payloadBytes.length];
            int readTotal = 0;
            try (FileChannel readChannel = FileChannel.open(journalPath, StandardOpenOption.READ)) {
                while (readTotal < readBack.length) {
                    int n =
                            readChannel.read(
                                    ByteBuffer.wrap(readBack, readTotal, readBack.length - readTotal),
                                    readTotal);
                    if (n < 0) {
                        break;
                    }
                    readTotal += n;
                }
                boolean exactSize =
                        readTotal == readBack.length
                                && readChannel.read(ByteBuffer.allocate(1), readTotal) < 0;
                if (!exactSize) {
                    return false;
                }
            }
            if (readTotal != payloadBytes.length || !Arrays.equals(readBack, payloadBytes)) {
                return false;
            }
            knownDurableSize = payloadBytes.length;
            knownDurableSha256 = sha256Hex(payloadBytes);
            knownEstablished = true;
            syncParentDirectoryBestEffort(journalPath.getParent());
            return true;
        } catch (IOException | RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Pet operation journal initialization failed (" + ex.getClass().getSimpleName() + ")");
            return false;
        }
    }

    /** True while any operation is UNKNOWN (including PROCESSING/ACCEPTED left over from a restart). */
    synchronized boolean hasHeldUnknown() {
        for (OpRecord op : opsById.values()) {
            if (op.state() == State.UNKNOWN) {
                return true;
            }
        }
        return false;
    }

    /**
     * True only when every recorded stage child of {@code parentOpId} is terminal
     * ({@code CONFIRMED}/{@code DENIED}/{@code COMPENSATED}) (§8.1 revised): the parent aggregate
     * may be shown as {@code COMPENSATED} only once all related stages are reconciled and the
     * necessary compensation children are {@code CONFIRMED}. Any
     * {@code ACCEPTED}/{@code PREPARED}/{@code PROCESSING}/{@code UNKNOWN} stage keeps the
     * parent's outcome unresolved ({@code UNKNOWN} is maintained, never aggregated away).
     */
    synchronized boolean allChildStagesResolved(String parentOpId) {
        if (parentOpId == null) {
            return false;
        }
        for (OpRecord op : opsById.values()) {
            if (parentOpId.equals(op.parentOpId()) && !op.terminal()) {
                return false;
            }
        }
        return true;
    }

    /**
     * True when {@code rec} is a compensation stage child (a {@code REFUND} stage, or a stage /
     * kind carrying {@code COMPENSAT} / {@code REFUND} such as {@code AWAKEN_COMPENSATE}) — the
     * only children that may evidence a parent {@code COMPENSATED} aggregate. An original effect
     * stage (charge/consume/spawn/...) being {@code CONFIRMED} is never compensation evidence.
     * Production compensation children are exactly {@code REFUND} stage + {@code *_COMPENSATE}
     * kind (PetRpgService), so this token rule does not break existing callers/tests.
     */
    private static boolean isCompensationChild(OpRecord rec) {
        if (rec == null) {
            return false;
        }
        String stage = rec.stage() == null ? "" : rec.stage();
        String kind = rec.kind() == null ? "" : rec.kind();
        return stage.contains("REFUND")
                || stage.contains("COMPENSAT")
                || kind.contains("REFUND")
                || kind.contains("COMPENSAT");
    }

    /** True when a {@code CONFIRMED} compensation child exists under {@code parentOpId}. */
    private static boolean hasConfirmedCompensationChild(
            Collection<OpRecord> records, String parentOpId) {
        if (records == null || parentOpId == null) {
            return false;
        }
        for (OpRecord rec : records) {
            if (parentOpId.equals(rec.parentOpId())
                    && rec.state() == State.CONFIRMED
                    && isCompensationChild(rec)) {
                return true;
            }
        }
        return false;
    }

    synchronized State stateOf(String opId) {
        OpRecord op = opsById.get(opId);
        return op == null ? null : op.state();
    }

    synchronized OpRecord recordOf(String opId) {
        return opsById.get(opId);
    }

    synchronized List<OpRecord> ops() {
        return List.copyOf(opsById.values());
    }

    Path lastPreservedCopy() {
        return lastPreservedCopy;
    }

    static String contentHash(String... parts) {
        StringBuilder joined = new StringBuilder();
        for (String part : parts) {
            if (joined.length() > 0) {
                joined.append('\u0001');
            }
            joined.append(part == null ? "" : part);
        }
        return sha256Hex(joined.toString().getBytes(StandardCharsets.UTF_8));
    }

    OpHandle newHandle(
            String kind,
            long generation,
            UUID petId,
            UUID ownerId,
            String contentHash,
            String chargeKey,
            String refundKey) {
        return new OpHandle(
                UUID.randomUUID().toString(),
                sanitizeKind(kind),
                generation,
                petId,
                ownerId,
                sanitizeHash(contentHash),
                sanitizeKey(chargeKey),
                sanitizeKey(refundKey),
                System.currentTimeMillis(),
                "-",
                "-",
                writerId);
    }

    /**
     * Creates a stage child handle linked to {@code parent} (same pet/owner/generation lineage is
     * caller-checked; the child carries its own op id and fixed keys). Stages such as charge,
     * item-consume and refund-compensation are separate child ops under one parent (§8.1/§8.5).
     */
    OpHandle newChildHandle(
            OpHandle parent,
            String stage,
            String kind,
            long generation,
            UUID petId,
            UUID ownerId,
            String contentHash,
            String chargeKey,
            String refundKey) {
        return new OpHandle(
                UUID.randomUUID().toString(),
                sanitizeKind(kind),
                generation,
                petId,
                ownerId,
                sanitizeHash(contentHash),
                sanitizeKey(chargeKey),
                sanitizeKey(refundKey),
                System.currentTimeMillis(),
                parent == null ? "-" : parent.opId,
                sanitizeStage(stage),
                writerId);
    }

    synchronized boolean begin(OpHandle handle) {
        return appendTransition(handle, State.ACCEPTED, "-", "-", Mode.NORMAL);
    }

    /** Non-public preparation row (§8.5 soul paths): durable intent only, never a recovery source. */
    synchronized boolean prepared(OpHandle handle) {
        return appendTransition(handle, State.PREPARED, "-", "-", Mode.NORMAL);
    }

    synchronized boolean processing(OpHandle handle) {
        return appendTransition(handle, State.PROCESSING, "-", "-", Mode.NORMAL);
    }

    synchronized boolean confirm(OpHandle handle) {
        return appendTransition(handle, State.CONFIRMED, "-", "-", Mode.NORMAL);
    }

    synchronized boolean deny(OpHandle handle, String reason) {
        return appendTransition(handle, State.DENIED, sanitizeReason(reason), "-", Mode.NORMAL);
    }

    synchronized boolean unknown(OpHandle handle, String reason) {
        return appendTransition(handle, State.UNKNOWN, sanitizeReason(reason), "-", Mode.NORMAL);
    }

    /**
     * Resolves an {@code UNKNOWN} op from authoritative evidence only (§8.1): the caller must
     * supply the SHA-256 hex of the evidence it reconciled against (e.g. the currency ledger's
     * same-key result). Generic confirm/deny refuse {@code UNKNOWN} sources; this is the only
     * direct resolution path besides a confirmed compensation child ({@link #compensated}).
     */
    synchronized boolean resolveUnknown(OpHandle handle, State target, String evidenceHash) {
        if (target == null || !(target == State.CONFIRMED || target == State.DENIED
                || target == State.COMPENSATED)) {
            return false;
        }
        if (evidenceHash == null || !evidenceHash.matches("[0-9a-f]{64}")) {
            return false;
        }
        // §8.1 revised aggregate rule: an evidence resolution to COMPENSATED is the parent
        // aggregate, so it requires every related stage child to already be resolved —
        // unresolved stages keep the parent UNKNOWN instead of being folded into COMPENSATED.
        if (target == State.COMPENSATED && !allChildStagesResolved(handle.opId)) {
            return false;
        }
        if (target == State.COMPENSATED
                && !hasConfirmedCompensationChild(opsById.values(), handle.opId)) {
            // The load-side COMPENSATED verification requires a CONFIRMED compensation child;
            // refusing here keeps any written journal reloadable instead of degrading it.
            return false;
        }
        return appendTransition(handle, target, "AUTHORITATIVE_EVIDENCE", evidenceHash, Mode.RESOLVE);
    }

    /**
     * {@link #resolveUnknown} by op id for post-restart manual reconciliation, where the original
     * in-flight handle (bound to the previous writer instance) no longer exists. The stored
     * record is authoritative for identity; only an in-memory {@code UNKNOWN} (including a
     * restart-normalized leftover) can be resolved, and only with evidence.
     */
    synchronized boolean resolveUnknownById(String opId, State target, String evidenceHash) {
        if (opId == null) {
            return false;
        }
        OpRecord current = opsById.get(opId);
        if (current == null || current.state() != State.UNKNOWN) {
            return false;
        }
        OpHandle synthetic =
                new OpHandle(
                        current.opId(), current.kind(), current.generation(), current.petId(),
                        current.ownerId(), current.contentHash(), current.chargeKey(), current.refundKey(),
                        current.createdMs(), current.parentOpId(), current.stage(), writerId);
        return resolveUnknown(synthetic, target, evidenceHash);
    }

    /**
     * Records the parent aggregate as {@code COMPENSATED} after a separate compensation child
     * op has been confirmed (§8.1 revised): the child's confirmation is the evidence, the
     * parent's original charge / effect stage records stay {@code CONFIRMED} untouched (a
     * confirmed original stage is never overwritten — terminal transitions are refused by every
     * write mode and by the file-level loader), and no generic confirm/deny may overwrite the
     * outcome. The aggregate is recorded only when every related stage child of the parent is
     * resolved (terminal) — while any stage remains {@code UNKNOWN}/{@code PROCESSING}/etc. the
     * parent stays unresolved and this returns false.
     */
    synchronized boolean compensated(OpHandle parent, OpHandle child) {
        if (parent == null || child == null || opsDegraded) {
            return false;
        }
        OpRecord childRecord = opsById.get(child.opId);
        if (childRecord == null
                || childRecord.state() != State.CONFIRMED
                || !parent.opId.equals(childRecord.parentOpId())
                || !isCompensationChild(childRecord)) {
            // Only a CONFIRMED compensation-stage child (REFUND/*_COMPENSATE) under this parent
            // evidences compensation; a CONFIRMED original effect stage never does.
            return false;
        }
        if (!allChildStagesResolved(parent.opId)) {
            // §8.1 revised: necessary compensation is confirmed, but an unrelated stage of this
            // parent is still unresolved — maintain UNKNOWN, do not aggregate to COMPENSATED.
            return false;
        }
        String evidence =
                sha256Hex(
                        (child.opId + "|" + childRecord.contentHash() + "|" + childRecord.updatedMs())
                                .getBytes(StandardCharsets.UTF_8));
        return appendTransition(parent, State.COMPENSATED, "COMPENSATION_CONFIRMED", evidence, Mode.COMPENSATE);
    }

    private enum Mode {
        NORMAL,
        RESOLVE,
        COMPENSATE
    }

    private boolean appendTransition(OpHandle handle, State target, String reason, String evidenceHash, Mode mode) {
        if (handle == null || opsDegraded) {
            return false;
        }
        if (!writerId.equals(handle.writerId)) {
            // Single-writer ownership: a handle minted by another journal instance is not ours to move.
            return false;
        }
        OpRecord current = opsById.get(handle.opId);
        State from = current == null ? null : current.state();
        if (!transitionAllowedInMode(from, target, mode)) {
            return false;
        }
        long now = System.currentTimeMillis();
        OpRecord next =
                new OpRecord(
                        handle.opId,
                        handle.kind,
                        target,
                        handle.generation,
                        handle.petId,
                        handle.ownerId,
                        handle.contentHash,
                        handle.chargeKey,
                        handle.refundKey,
                        handle.createdMs,
                        now,
                        reason,
                        handle.parentOpId,
                        handle.stage,
                        evidenceHash);
        if (!appendLine(formatLine(next))) {
            // The durable state stays at `current` (e.g. PROCESSING): it is the hold basis for the
            // next start. The journal is now degraded, so this line is never rewritten (§8.1).
            return false;
        }
        opsById.put(handle.opId, next);
        return true;
    }

    private static boolean transitionAllowedInMode(State from, State target, Mode mode) {
        if (target == null || target == State.ACCEPTED && from != null) {
            return false;
        }
        return switch (mode) {
            case NORMAL -> switch (target) {
                case ACCEPTED -> from == null;
                case PREPARED -> from == State.ACCEPTED;
                case PROCESSING -> from == State.ACCEPTED || from == State.PREPARED;
                case CONFIRMED -> from == State.PROCESSING;
                case DENIED -> from == State.ACCEPTED || from == State.PREPARED || from == State.PROCESSING;
                case UNKNOWN -> from == State.ACCEPTED || from == State.PREPARED || from == State.PROCESSING;
                case COMPENSATED -> false;
            };
            case RESOLVE -> from == State.UNKNOWN
                    && (target == State.CONFIRMED || target == State.DENIED || target == State.COMPENSATED);
            case COMPENSATE -> target == State.COMPENSATED
                    && (from == State.PROCESSING || from == State.UNKNOWN);
        };
    }

    private String formatLine(OpRecord op) {
        StringBuilder sb = new StringBuilder("OP");
        sb.append('\t').append(op.opId());
        sb.append('\t').append(op.kind());
        sb.append('\t').append(op.state().name());
        sb.append('\t').append(op.generation());
        sb.append('\t').append(op.petId() == null ? "-" : op.petId().toString());
        sb.append('\t').append(op.ownerId() == null ? "-" : op.ownerId().toString());
        sb.append('\t').append(op.contentHash());
        sb.append('\t').append(op.chargeKey());
        sb.append('\t').append(op.refundKey());
        sb.append('\t').append(op.createdMs());
        sb.append('\t').append(op.updatedMs());
        sb.append('\t').append(op.reason());
        sb.append('\t').append(op.parentOpId());
        sb.append('\t').append(op.stage());
        sb.append('\t').append(op.evidenceHash());
        return sb.toString();
    }

    /**
     * Appends one line under an exclusive file lock (single-writer ownership across instances),
     * forces it to storage, then reads the file back and compares it (§8.1 force＋読戻し). The
     * transition counts as persisted only after both succeed; any failure degrades the journal
     * instead of claiming the write or retrying it.
     *
     * <p>Runtime integrity (B-271): for an established journal the write happens only after,
     * under the file lock, the on-disk file is proven to be the known regular non-symlink file
     * whose size and SHA-256 still match the digest retained at load/initialization/last
     * verified append. A missing, truncated, replaced or unverifiable file degrades the journal
     * and is never recreated or appended to (the in-memory record history is retained as the
     * hold basis). The established append opens the existing file without {@code CREATE} and
     * updates the known digest only after force + read-back verify the untouched prefix digest
     * and the appended bytes.
     */
    private boolean appendLine(String line) {
        AppendHook hook = appendHookForTest;
        try {
            if (hook != null) {
                hook.beforeAppend(journalPath);
            }
            byte[] payloadBytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
            if (!knownEstablished) {
                return appendFreshLine(payloadBytes);
            }
            Existence existence = probeExistence();
            if (existence == Existence.ABSENT) {
                markDegraded("established journal missing at append");
                return false;
            }
            if (existence == Existence.UNKNOWN) {
                markDegraded("journal existence unknown at append");
                return false;
            }
            if (knownDurableSize < 0L
                    || knownDurableSize > Integer.MAX_VALUE
                    || knownDurableSize + payloadBytes.length > Integer.MAX_VALUE
                    || knownDurableSha256 == null) {
                markDegraded("known journal digest unavailable at append");
                return false;
            }
            long offset = knownDurableSize;
            // READ+WRITE without CREATE/APPEND: a file deleted after the probe fails here
            // (NoSuchFileException -> degraded below) instead of being silently recreated.
            try (FileChannel channel =
                    FileChannel.open(
                            journalPath, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                FileLock lock;
                try {
                    lock = channel.tryLock();
                } catch (OverlappingFileLockException ex) {
                    markDegraded("journal writer lock unavailable");
                    return false;
                }
                if (lock == null) {
                    markDegraded("journal writer lock unavailable");
                    return false;
                }
                try {
                    if (Files.isSymbolicLink(journalPath) || !Files.isRegularFile(journalPath)) {
                        markDegraded("journal is not a regular file at append");
                        return false;
                    }
                    if (channel.size() != offset) {
                        markDegraded("journal size changed at append");
                        return false;
                    }
                    byte[] prefix = readFullyAt(channel, 0L, (int) offset);
                    if (prefix.length != offset || !sha256Hex(prefix).equals(knownDurableSha256)) {
                        markDegraded("journal digest changed at append");
                        return false;
                    }
                    ByteBuffer buffer = ByteBuffer.wrap(payloadBytes);
                    long written = 0L;
                    while (buffer.hasRemaining()) {
                        written += channel.write(buffer, offset + written);
                    }
                    channel.force(true);
                    long expectedSize = offset + payloadBytes.length;
                    if (channel.size() != expectedSize) {
                        markDegraded("journal size changed after append");
                        return false;
                    }
                    // Read-back under the lock: prefix digest unchanged AND appended bytes exact.
                    byte[] afterPrefix = readFullyAt(channel, 0L, (int) offset);
                    byte[] afterPayload = readFullyAt(channel, offset, payloadBytes.length);
                    if (afterPrefix.length != offset
                            || !sha256Hex(afterPrefix).equals(knownDurableSha256)
                            || !Arrays.equals(afterPayload, payloadBytes)) {
                        markDegraded("journal read-back mismatch");
                        return false;
                    }
                    byte[] after = new byte[(int) expectedSize];
                    System.arraycopy(afterPrefix, 0, after, 0, afterPrefix.length);
                    System.arraycopy(afterPayload, 0, after, (int) offset, afterPayload.length);
                    knownDurableSize = expectedSize;
                    knownDurableSha256 = sha256Hex(after);
                    return true;
                } finally {
                    lock.release();
                }
            }
        } catch (IOException | RuntimeException ex) {
            // Fixed reason + exception type only: messages can echo paths or file contents.
            logger.log(
                    Level.WARNING,
                    "Pet operation journal append failed (" + ex.getClass().getSimpleName() + ")");
            markDegraded("append failed");
            return false;
        }
    }

    /**
     * First append to a journal that was proven absent at load and never established: creates
     * the file {@code CREATE_NEW} with header + line in one forced payload (never truncating a
     * file that appeared meanwhile) and establishes the known digest after exact read-back. A
     * present-but-unestablished or existence-unknown file degrades instead of being adopted.
     */
    private boolean appendFreshLine(byte[] lineBytes) throws IOException {
        Existence existence = probeExistence();
        if (existence == Existence.UNKNOWN) {
            markDegraded("journal existence unknown at append");
            return false;
        }
        if (existence == Existence.PRESENT) {
            markDegraded("journal exists but is not established at append");
            return false;
        }
        Path parent = journalPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        byte[] headerBytes = (HEADER + "\n").getBytes(StandardCharsets.UTF_8);
        byte[] payloadBytes = new byte[headerBytes.length + lineBytes.length];
        System.arraycopy(headerBytes, 0, payloadBytes, 0, headerBytes.length);
        System.arraycopy(lineBytes, 0, payloadBytes, headerBytes.length, lineBytes.length);
        try (FileChannel channel =
                FileChannel.open(
                        journalPath, StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW)) {
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException ex) {
                markDegraded("journal writer lock unavailable");
                return false;
            }
            if (lock == null) {
                markDegraded("journal writer lock unavailable");
                return false;
            }
            try {
                ByteBuffer buffer = ByteBuffer.wrap(payloadBytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            } finally {
                lock.release();
            }
        }
        byte[] readBack = Files.readAllBytes(journalPath);
        if (!Arrays.equals(readBack, payloadBytes)) {
            markDegraded("journal read-back mismatch");
            return false;
        }
        knownDurableSize = payloadBytes.length;
        knownDurableSha256 = sha256Hex(payloadBytes);
        knownEstablished = true;
        syncParentDirectoryBestEffort(parent);
        return true;
    }

    /** Positioned read of exactly {@code length} bytes; a short result signals EOF/tampering. */
    private static byte[] readFullyAt(FileChannel channel, long offset, int length) throws IOException {
        byte[] data = new byte[length];
        int total = 0;
        while (total < length) {
            int n = channel.read(ByteBuffer.wrap(data, total, length - total), offset + total);
            if (n < 0) {
                break;
            }
            total += n;
        }
        return total == length ? data : Arrays.copyOf(data, total);
    }

    /**
     * Best-effort fsync of the parent directory after journal creation. Platforms that reject
     * directory force (e.g. Windows) keep the file force＋read-back as the durability gate.
     */
    private void syncParentDirectoryBestEffort(Path parent) {
        if (parent == null) {
            return;
        }
        try (FileChannel dirChannel = FileChannel.open(parent, StandardOpenOption.READ)) {
            dirChannel.force(true);
        } catch (IOException | RuntimeException ignored) {
            // Best effort only (e.g. Windows rejects directory handles).
        }
    }

    private synchronized void load() {
        Existence existence = probeExistence();
        if (existence == Existence.ABSENT) {
            return;
        }
        if (existence == Existence.UNKNOWN) {
            // Existence cannot be proven: never adopted as absent/first-run, never created.
            markDegraded("journal existence unknown at load");
            return;
        }
        if (Files.isSymbolicLink(journalPath)) {
            markDegraded("journal is a symbolic link");
            return;
        }
        if (!Files.isRegularFile(journalPath)) {
            markDegraded("journal is not a regular file");
            return;
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(journalPath);
        } catch (IOException | RuntimeException ex) {
            markDegraded("journal unreadable (" + ex.getClass().getSimpleName() + ")");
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
            markDegraded("journal is not valid UTF-8");
            return;
        }
        if (raw.isBlank()) {
            markDegraded("existing journal is empty");
            return;
        }
        if (!raw.endsWith("\n")) {
            markDegraded("journal ends with a partial line");
            return;
        }
        String[] lines = raw.split("\n", -1);
        // Trailing element after the final newline is empty by construction.
        if (lines.length < 2 || !HEADER.equals(lines[0])) {
            markDegraded("journal header missing or invalid");
            return;
        }
        Map<String, OpRecord> parsed = new LinkedHashMap<>();
        for (int i = 1; i < lines.length - 1; i++) {
            OpRecord op;
            try {
                op = parseLine(lines[i]);
            } catch (RuntimeException ex) {
                markDegraded("journal record invalid at line " + (i + 1));
                return;
            }
            OpRecord previous = parsed.get(op.opId());
            if (previous == null) {
                if (op.state() != State.ACCEPTED) {
                    markDegraded("journal operation does not start with ACCEPTED");
                    return;
                }
            } else {
                if (previous.terminal() || !transitionAllowed(previous.state(), op.state())) {
                    markDegraded("journal operation has an invalid transition");
                    return;
                }
                if (!sameIdentity(previous, op)) {
                    markDegraded("journal operation identity changed between records");
                    return;
                }
                // Evidence hashes only ever appear on resolution/compensation lines. The durable
                // predecessor may be UNKNOWN itself (same-run resolution) or the pre-restart
                // ACCEPTED/PREPARED/PROCESSING line that was normalized to UNKNOWN in memory;
                // anything else (or a non-terminal target) is corruption.
                if (!"-".equals(op.evidenceHash())
                        && !(op.terminal()
                                && (previous.state() == State.UNKNOWN
                                        || previous.state() == State.ACCEPTED
                                        || previous.state() == State.PREPARED
                                        || previous.state() == State.PROCESSING))) {
                    markDegraded("journal operation has unexpected evidence");
                    return;
                }
            }
            parsed.put(op.opId(), op);
        }
        if (parsed.isEmpty()) {
            // A header-only file is a fragment, not an initialization: every legitimate writer
            // (appendLine / initializeDurable) writes the header together with at least the INIT
            // or ACCEPTED record in one forced payload, so a bare header can only be a torn or
            // truncated write. Degrade fail-closed instead of treating it as a clean journal.
            markDegraded("journal header without any record (fragment)");
            return;
        }
        // §8.1 revised aggregate integrity at file level: a COMPENSATED parent whose recorded
        // stage children are not all terminal is corrupt journal state — degrade fail-closed
        // instead of trusting (or later rewriting) the aggregate.
        for (OpRecord op : parsed.values()) {
            if (op.state() == State.COMPENSATED) {
                // Both COMPENSATED write paths (compensated() / resolveUnknown) require evidence,
                // and COMPENSATED is only meaningful with a CONFIRMED compensation child under
                // the parent. A COMPENSATED line lacking either is not trusted: legacy 13-field
                // lines carry no evidence/parent link, so they degrade here too — fail-closed
                // rather than guessing the aggregate (existing writers always emit evidence).
                if ("-".equals(op.evidenceHash())
                        || !hasConfirmedCompensationChild(parsed.values(), op.opId())) {
                    markDegraded(
                            "journal COMPENSATED operation lacks evidence or confirmed compensation");
                    return;
                }
                for (OpRecord sibling : parsed.values()) {
                    if (op.opId().equals(sibling.parentOpId()) && !sibling.terminal()) {
                        markDegraded("journal COMPENSATED operation has unresolved stages");
                        return;
                    }
                }
            }
        }
        opsById.putAll(parsed);
        // Establish the known durable digest from the exact bytes just loaded (B-271 runtime
        // integrity): later appends must prove this prefix is still untouched before writing.
        knownDurableSize = bytes.length;
        knownDurableSha256 = sha256Hex(bytes);
        knownEstablished = true;
        // Restart rule (§8.1): ACCEPTED/PREPARED/PROCESSING leftovers are normalized to UNKNOWN
        // in memory only. The durable last line (e.g. PROCESSING) stays untouched as the hold
        // basis — if an UNKNOWN line itself cannot be saved, nothing is rewritten or retried on
        // the next start either. UNKNOWN held ops are never auto-re-executed.
        for (Map.Entry<String, OpRecord> entry : opsById.entrySet()) {
            OpRecord op = entry.getValue();
            if (!op.terminal() && op.state() != State.UNKNOWN) {
                entry.setValue(op.withTransition(State.UNKNOWN, "RESTART_UNRESOLVED", "-", op.updatedMs()));
            }
        }
    }

    /**
     * File-level transitions (generic write paths enforce the stricter mode rules above). Terminal
     * targets are also reachable from ACCEPTED/PREPARED at file level because a restart-normalized
     * UNKNOWN (durable predecessor ACCEPTED/PREPARED, never rewritten) may be resolved by exactly
     * one evidence line; the write paths still refuse those jumps.
     */
    private static boolean transitionAllowed(State from, State to) {
        return switch (from) {
            case ACCEPTED -> to == State.PREPARED || to == State.PROCESSING || to == State.DENIED
                    || to == State.UNKNOWN || to == State.CONFIRMED || to == State.COMPENSATED;
            case PREPARED -> to == State.PROCESSING || to == State.DENIED || to == State.UNKNOWN
                    || to == State.CONFIRMED || to == State.COMPENSATED;
            case PROCESSING -> to == State.CONFIRMED || to == State.DENIED || to == State.UNKNOWN
                    || to == State.COMPENSATED;
            case UNKNOWN -> to == State.CONFIRMED || to == State.DENIED || to == State.COMPENSATED;
            case CONFIRMED, DENIED, COMPENSATED -> false;
        };
    }

    private static boolean sameIdentity(OpRecord a, OpRecord b) {
        return a.kind().equals(b.kind())
                && a.generation() == b.generation()
                && ObjectsEq.nullSafeEquals(a.petId(), b.petId())
                && ObjectsEq.nullSafeEquals(a.ownerId(), b.ownerId())
                && a.contentHash().equals(b.contentHash())
                && a.chargeKey().equals(b.chargeKey())
                && a.refundKey().equals(b.refundKey())
                && a.createdMs() == b.createdMs()
                && a.parentOpId().equals(b.parentOpId())
                && a.stage().equals(b.stage())
                && b.updatedMs() >= a.updatedMs();
    }

    private static OpRecord parseLine(String line) {
        String[] f = line.split("\t", -1);
        if ((f.length != FIELD_COUNT && f.length != LEGACY_FIELD_COUNT) || !"OP".equals(f[0])) {
            throw new IllegalArgumentException("bad field count");
        }
        UUID opId = requireCanonicalUuid(f[1]);
        String kind = f[2];
        if (kind.isBlank() || !kind.matches("[A-Z][A-Z0-9_]*")) {
            throw new IllegalArgumentException("bad kind");
        }
        State state = State.valueOf(f[3]);
        long generation = parseNonNegativeLong(f[4]);
        UUID petId = "-".equals(f[5]) ? null : requireCanonicalUuid(f[5]);
        UUID ownerId = "-".equals(f[6]) ? null : requireCanonicalUuid(f[6]);
        String hash = f[7];
        if (!hash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("bad content hash");
        }
        String chargeKey = parseKey(f[8]);
        String refundKey = parseKey(f[9]);
        long createdMs = parseNonNegativeLong(f[10]);
        long updatedMs = parseNonNegativeLong(f[11]);
        if (updatedMs < createdMs) {
            throw new IllegalArgumentException("updated before created");
        }
        String reason = f[12];
        if (!"-".equals(reason) && !reason.matches("[A-Z][A-Z0-9_]*")) {
            throw new IllegalArgumentException("bad reason");
        }
        String parentOpId = "-";
        String stage = "-";
        String evidenceHash = "-";
        if (f.length == FIELD_COUNT) {
            parentOpId = "-".equals(f[13]) ? "-" : requireCanonicalUuid(f[13]).toString();
            stage = f[14];
            if (!"-".equals(stage) && !stage.matches("[A-Z][A-Z0-9_]*")) {
                throw new IllegalArgumentException("bad stage");
            }
            evidenceHash = f[15];
            if (!"-".equals(evidenceHash) && !evidenceHash.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("bad evidence hash");
            }
        }
        return new OpRecord(
                opId.toString(), kind, state, generation, petId, ownerId, hash, chargeKey, refundKey,
                createdMs, updatedMs, reason, parentOpId, stage, evidenceHash);
    }

    private static String parseKey(String raw) {
        if ("-".equals(raw)) {
            return "-";
        }
        if (raw.isBlank() || !raw.matches("[A-Za-z0-9][A-Za-z0-9._-]*")) {
            throw new IllegalArgumentException("bad idempotency key");
        }
        return raw;
    }

    private static UUID requireCanonicalUuid(String raw) {
        UUID parsed;
        try {
            parsed = UUID.fromString(raw);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("bad uuid", ex);
        }
        if (!parsed.toString().equals(raw)) {
            throw new IllegalArgumentException("non-canonical uuid");
        }
        return parsed;
    }

    private static long parseNonNegativeLong(String raw) {
        long value;
        try {
            value = Long.parseLong(raw);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("bad number", ex);
        }
        if (value < 0L || !Long.toString(value).equals(raw)) {
            throw new IllegalArgumentException("non-canonical number");
        }
        return value;
    }

    private void markDegraded(String reason) {
        if (opsDegraded) {
            return;
        }
        opsDegraded = true;
        // Keep the in-memory records: the last durable state (e.g. PROCESSING) is the hold basis
        // when an UNKNOWN line itself cannot be saved, and clearing it would lose that basis.
        // During load this map is still empty (parsed records are discarded on corruption).
        Path backup = copyCorruptBestEffort();
        logger.log(
                Level.SEVERE,
                "Pet operation journal degraded; ledger-dependent writes are refused: "
                        + reason
                        + (backup != null
                                ? " (verified preserved copy: " + backup.getFileName() + ")"
                                : " (no verified preserved copy)"));
    }

    /** Verified non-overwriting preservation copy ({@code pet-ops.tsv.corrupt-<ts>[-n]}), best effort. */
    private Path copyCorruptBestEffort() {
        if (preservationAttempted) {
            return lastPreservedCopy;
        }
        preservationAttempted = true;
        try {
            if (Files.isSymbolicLink(journalPath) || !Files.exists(journalPath)) {
                return null;
            }
            byte[] source = Files.readAllBytes(journalPath);
            String sourceHash = sha256Hex(source);
            long ts = System.currentTimeMillis();
            for (int attempt = 0; attempt < 100; attempt++) {
                String suffix = attempt == 0 ? "" : "-" + attempt;
                Path backup = journalPath.resolveSibling("pet-ops.tsv.corrupt-" + ts + suffix);
                try {
                    Files.copy(journalPath, backup);
                } catch (FileAlreadyExistsException ex) {
                    continue;
                }
                byte[] copy = Files.readAllBytes(backup);
                byte[] sourceAfter = Files.readAllBytes(journalPath);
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
                    logger.log(Level.WARNING, "Pet operation journal preservation copy verification failed");
                    return null;
                }
                lastPreservedCopy = backup;
                return backup;
            }
            logger.log(Level.WARNING, "Pet operation journal: no free preservation copy name");
            return null;
        } catch (IOException | RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to back up pet operation journal (" + ex.getClass().getSimpleName() + ")");
            return null;
        }
    }

    private static String sanitizeStage(String stage) {
        if (stage == null || stage.isBlank()) {
            return "-";
        }
        String upper = stage.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_]", "_");
        return upper.matches("[A-Z][A-Z0-9_]*") ? upper : "STAGE";
    }

    private static String sanitizeKind(String kind) {
        if (kind == null || kind.isBlank()) {
            return "PET_OP";
        }
        String upper = kind.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_]", "_");
        return upper.matches("[A-Z][A-Z0-9_]*") ? upper : "PET_OP";
    }

    private static String sanitizeReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return "-";
        }
        String upper = reason.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_]", "_");
        return upper.matches("[A-Z][A-Z0-9_]*") ? upper : "FAILED";
    }

    private static String sanitizeKey(String key) {
        if (key == null || key.isBlank()) {
            return "-";
        }
        String cleaned = key.trim().replaceAll("[^A-Za-z0-9._-]", "_");
        return cleaned.isBlank() ? "-" : cleaned;
    }

    private static String sanitizeHash(String hash) {
        if (hash != null && hash.matches("[0-9a-f]{64}")) {
            return hash;
        }
        return sha256Hex(String.valueOf(hash).getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /** Null-safe equality kept tiny to avoid an extra import cycle in identity checks. */
    private static final class ObjectsEq {
        private ObjectsEq() {}

        static boolean nullSafeEquals(Object a, Object b) {
            return a == b || (a != null && a.equals(b));
        }
    }
}
