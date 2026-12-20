package dev.fugu.playerux;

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
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Append-only, fsync-backed operation journal for death-escrow ledger operations (B-271 §8.5).
 *
 * <p>File format (UTF-8 TSV, one record per line, every line terminated by {@code \n}):
 *
 * <pre>
 * FUDEATHOPS1
 * BEGIN\t&lt;opId&gt;\t&lt;kind&gt;\t&lt;generation&gt;\t&lt;escrowId|-&gt;\t&lt;chargeKey|-&gt;\t&lt;refundKey|-&gt;\t&lt;detailHash|-&gt;\t&lt;createdAtMs&gt;[\t&lt;parentOpId&gt;]
 * TRANS\t&lt;opId&gt;\t&lt;PROCESSING|CONFIRMED|DENIED|UNKNOWN|COMPENSATED&gt;\t&lt;reasonCode|-&gt;\t&lt;updatedAtMs&gt;
 * RECOV\t&lt;opId&gt;\t&lt;recoveryPayload&gt;\t&lt;createdAtMs&gt;[\t&lt;recoveryMeta&gt;]
 * </pre>
 *
 * <p>A {@code RECOV} line is DEATH_CREATE-only durable recovery evidence (Dot audit follow-up):
 * the serialized escrow-target stacks (slot order and empty slots preserved, see
 * {@code DeathEscrowStore.encodeRecoveryItems}) are appended with the same force + byte read-back
 * boundary as every other line and attached to the existing op record — it is not a new operation
 * record, so record counts/generations are unchanged. It must be durable <b>before</b> any
 * destructive death-side effect (vanishing-bag resolution, prepared registration, bag lock, drop
 * removal, OPEN publication); legacy ops without a {@code RECOV} line remain loadable with an
 * absent payload. The optional fifth field carries minimal reconciliation metadata (player /
 * world / coordinates, Base64-encoded by the store; opaque to this journal). The payload is item
 * data: it is never logged, and the journal file is restricted owner-only <b>strictly</b>
 * (POSIX {@code rw-------} where supported, otherwise a single-owner ACL where supported)
 * with a read-back verification of the effective permissions whenever a payload is appended
 * (before the {@code RECOV} write), at initialization, and at load of a payload-bearing
 * journal. If the owner-only restriction cannot be set or verified, nothing is written and
 * the journal degrades (fail-closed) — a payload is never accepted under loose permissions.
 *
 * <p>State machine (B-271 §8.1): {@code BEGIN} creates an {@code ACCEPTED} record; {@code PROCESSING}
 * is only valid from {@code ACCEPTED}. {@code UNKNOWN} is <b>not</b> terminal — only authoritative
 * evidence may move it to {@code CONFIRMED}/{@code DENIED}, and a parent op may be recorded
 * {@code COMPENSATED} only after a separate compensation child op reached {@code CONFIRMED}
 * (which never erases the original effect). {@code CONFIRMED}/{@code DENIED}/{@code COMPENSATED}
 * are terminal and immutable. Stage operations (charge, compensation) are child records linked
 * to their parent by an optional tenth {@code BEGIN} field (root records keep the original
 * nine-field form). A transition is considered persisted only after {@link FileChannel#force(boolean)}
 * succeeds and the appended bytes read back identically.
 *
 * <p>Single-writer ownership (B-271 P2-9, mirroring {@code PetOperationJournal}): each journal
 * instance owns a random {@code writerId}; records begun by this instance carry it and only the
 * owning instance may transition them. Records loaded from disk are unowned ({@code writerId}
 * {@code null}) so a second live instance can never move the first instance's in-flight ops.
 * Appends additionally take an exclusive {@link FileLock} (released per append) so concurrent
 * instances/processes cannot interleave torn lines; lock contention degrades the journal.
 *
 * <p>Runtime integrity (B-271 additional fix): once a journal generation is established (at
 * load, first initialization, or first creation), its durable size, SHA-256 and full content
 * prefix are held in memory. Every later append re-verifies — under the file lock, before
 * writing — that the path is still a regular non-symlink file of exactly that size and
 * content and that the existence marker is still valid; established appends open without
 * {@code CREATE} (no implicit recreation) and write positionally at the established end.
 * Deletion, truncation, same-size replacement or marker loss at runtime degrades the journal
 * and writes nothing. Only a genuine first creation uses {@code CREATE_NEW}. Existence
 * probes are strict tri-state: only {@code NoSuchFileException} proves absence; any other
 * I/O failure is unknown and fails closed.
 *
 * <p>Loading is strict: a torn last line, blank lines, duplicate op ids, transitions for unknown
 * ops, invalid fields or any I/O failure mark the journal {@code opsDegraded}. The degraded
 * journal refuses every append, keeps the original file untouched and records a verified,
 * non-overwriting preservation copy ({@code <name>.corrupt-<epochMillis>[-n]}). Leftover
 * {@code ACCEPTED}/{@code PROCESSING} records from a previous run are normalized to {@code UNKNOWN}
 * in memory only on load (never auto re-executed, nothing appended) so the owning store stays held
 * until manual reconciliation; the durable last line remains the hold basis across restarts.
 *
 * <p>B-271 Dot改訂 §8.1 startup gate: a missing journal is <em>not</em> automatically a clean
 * first run. A genuine first run (no canonical ledger, no journal, no marker, no history) is
 * durably initialized exactly once by {@link #initializeDurable()}: the header plus an {@code INIT}
 * meta record ({@code ACCEPTED}→{@code CONFIRMED} as one forced payload with byte read-back and
 * parent-directory sync) plus an existence marker {@code <journal>.exists} (creation +
 * {@code force(true)} + read-back + parent sync). A header-only file is a fragment, never an
 * initialization (every legitimate writer emits the header together with at least one record), so
 * it degrades; a marker without its journal (or with fragmentary content) likewise degrades as
 * established-journal loss and the empty journal is never recreated over it. A journal that
 * exists without its marker is likewise not adopted: the marker is never backfilled over an
 * established journal (fixed reason {@code marker-missing}, content not used).
 *
 * <p>Log lines contain only fixed reason categories and counts — never op ids, player names,
 * UUIDs, item contents or absolute paths.
 */
final class DeathEscrowOperationJournal {
    enum State {
        ACCEPTED,
        PROCESSING,
        CONFIRMED,
        DENIED,
        /** Non-terminal quarantine: resolved only by authoritative evidence (§8.1). */
        UNKNOWN,
        /** Parent outcome recorded after a separate compensation child op CONFIRMED (§8.1). */
        COMPENSATED
    }

    static final class OpRecord {
        private final UUID opId;
        private final String kind;
        private final long generation;
        private final UUID escrowId;
        private final String chargeKey;
        private final String refundKey;
        private final String detailHash;
        /** Parent op for stage children (charge/compensation); {@code null} for root ops. */
        private final UUID parentOpId;
        /**
         * Owning journal instance (P2-9 single-writer ownership); {@code null} for records loaded
         * from disk, which no live instance may transition.
         */
        private final String writerId;
        private State state;
        /** Reason of the latest durable transition ({@code "-"} when none); restart-readable evidence. */
        private String reasonCode = "-";
        /**
         * Durable {@code RECOV} recovery payload (DEATH_CREATE only); {@code null} when absent
         * (legacy records). Item data — never logged, only exposed via the store's read-only
         * recovery-evidence accessors.
         */
        private String recoveryPayload;
        /**
         * Optional Base64 minimal reconciliation metadata attached with the payload (opaque here;
         * the store decodes player/world/coordinates); {@code null} when absent.
         */
        private String recoveryMeta;

        private OpRecord(
                UUID opId,
                String kind,
                long generation,
                UUID escrowId,
                String chargeKey,
                String refundKey,
                String detailHash,
                UUID parentOpId,
                String writerId) {
            this.opId = opId;
            this.kind = kind;
            this.generation = generation;
            this.escrowId = escrowId;
            this.chargeKey = chargeKey;
            this.refundKey = refundKey;
            this.detailHash = detailHash;
            this.parentOpId = parentOpId;
            this.writerId = writerId;
            this.state = State.ACCEPTED;
        }

        UUID opId() {
            return opId;
        }

        String kind() {
            return kind;
        }

        long generation() {
            return generation;
        }

        UUID escrowId() {
            return escrowId;
        }

        String chargeKey() {
            return chargeKey;
        }

        String refundKey() {
            return refundKey;
        }

        String detailHash() {
            return detailHash;
        }

        State state() {
            return state;
        }

        UUID parentOpId() {
            return parentOpId;
        }

        String writerId() {
            return writerId;
        }

        String reasonCode() {
            return reasonCode;
        }

        /** Recovery payload, or {@code ""} when none was durably attached (legacy records). */
        String recoveryPayload() {
            return recoveryPayload == null ? "" : recoveryPayload;
        }

        boolean hasRecoveryPayload() {
            return recoveryPayload != null && !recoveryPayload.isEmpty();
        }

        /** Recovery metadata token, or {@code ""} when none was attached. */
        String recoveryMeta() {
            return recoveryMeta == null ? "" : recoveryMeta;
        }
    }

    private static final String HEADER = "FUDEATHOPS1";
    /** Upper bound on recovery-payload slots (a player inventory is far smaller; sanity only). */
    static final int MAX_RECOVERY_SLOTS = 8192;
    private static final String TOKEN_PATTERN = "[A-Za-z0-9._-]{1,160}";
    private static final String KIND_PATTERN = "[A-Z][A-Z0-9_]{1,63}";
    private static final String REASON_PATTERN = "[A-Z0-9_]{1,64}";

    /** Kind of the durable first-run initialization meta record (§8.1 startup gate). */
    static final String INIT_KIND = "INIT";
    /** Exact content of the journal existence marker sibling ({@code <journal>.exists}). */
    static final String MARKER_CONTENT = "FUDEATHOPS1-EXISTS\n";

    private final Path path;
    private final Path markerPath;
    private final Logger logger;
    /** Whether the journal file existed when this instance loaded (startup-gate evidence). */
    private volatile boolean fileExistedAtLoad;
    /** Whether the existence marker was present at load (the journal had been established). */
    private volatile boolean markerExistedAtLoad;
    /** Identity of this journal instance as sole writer of its own records (P2-9). */
    private final String writerId = UUID.randomUUID().toString();
    private final Map<UUID, OpRecord> ops = new LinkedHashMap<>();
    private volatile boolean degraded;
    private volatile String issue;
    /**
     * Established durable generation (runtime integrity): exact size/SHA-256/content of the
     * journal as last verified by this instance. {@code establishedSize < 0} until a generation
     * is established at load, first initialization, or first creation. Guarded by this
     * instance's monitor (all appends and establishment happen synchronously).
     */
    private volatile long establishedSize = -1L;
    private volatile String establishedSha256;
    private volatile byte[] establishedBytes;
    /** Whether the established content carries a {@code RECOV} payload line. */
    private volatile boolean establishedHasPayload;

    /** Test seam: when true, the next append fails as if fsync failed (and clears the flag). */
    volatile boolean failNextAppendForTest;

    DeathEscrowOperationJournal(Path path, Logger logger) {
        this.path = path;
        this.markerPath =
                path.resolveSibling(
                        (path.getFileName() == null ? "death-escrow-ops.tsv" : path.getFileName().toString())
                                + ".exists");
        this.logger = logger != null ? logger : Logger.getLogger(DeathEscrowOperationJournal.class.getName());
        load();
    }

    Path path() {
        return path;
    }

    /** Existence-marker sibling path ({@code death-escrow-ops.tsv.exists} for the standard name). */
    Path markerPath() {
        return markerPath;
    }

    /** Whether the journal file existed when this instance loaded (startup-gate evidence). */
    boolean fileExistedAtLoad() {
        return fileExistedAtLoad;
    }

    /** Whether the existence marker was present at load (the journal had been established). */
    boolean markerExistedAtLoad() {
        return markerExistedAtLoad;
    }

    /** Whether any operation record was loaded (used by the store's strict first-run check). */
    synchronized boolean hasAnyRecords() {
        return !ops.isEmpty();
    }

    /**
     * True only when the journal holds exactly the durable first-run initialization record
     * ({@code INIT}, CONFIRMED) and nothing else (§8.1: verified first run whose first ledger
     * save may not have happened yet; it must not look like a disappeared generation later).
     */
    synchronized boolean hasOnlyInitializationRecord() {
        if (ops.size() != 1) {
            return false;
        }
        OpRecord only = ops.values().iterator().next();
        return INIT_KIND.equals(only.kind) && only.state == State.CONFIRMED;
    }

    /** Whether any loaded record (INIT included) belongs to a different store generation. */
    synchronized boolean hasGenerationMismatch(long generation) {
        for (OpRecord rec : ops.values()) {
            if (rec.generation != generation) {
                return true;
            }
        }
        return false;
    }

    /**
     * Marks the journal degraded because an existing canonical ledger was found without any
     * operation journal (§8.1: existing / unknown-provenance journal absence is {@code
     * opsDegraded} — never silently recreate an empty journal over an existing ledger).
     * Idempotent: an already-degraded journal keeps its first degradation reason.
     */
    synchronized void degradeForMissingJournal() {
        markDegraded("existing ledger without operation journal", null, null, -1L);
    }

    /** Degrades this journal with a fixed reason (startup-gate mismatches; safe to log). */
    synchronized void degradeWithReason(String reason) {
        markDegraded(reason, null, null, -1L);
    }

    /**
     * Durably initializes the journal for a verified genuine first run (§8.1): writes the header
     * plus the {@code INIT} meta record as one forced payload with byte read-back verification and
     * parent-directory sync, then creates the existence marker the same way, so the first run is
     * provable on later starts and any later journal disappearance is detectable. Idempotent when
     * only the INIT record exists. Returns false — and degrades the journal — when the
     * initialization cannot be made durable; callers must fail closed instead of treating the run
     * as a normal first run. Refuses (without writing) when records or any pre-existing/fragment
     * file are present: that is not a genuine first run and must never be initialized over.
     */
    synchronized boolean initializeDurable() {
        if (degraded) {
            return false;
        }
        if (hasOnlyInitializationRecord()) {
            if (ensureMarkerLocked()) {
                return true;
            }
            markDegraded("marker-init-failed", null, null, -1L);
            return false;
        }
        if (hasAnyRecords() || probeExistence(path) != Existence.ABSENT) {
            return false;
        }
        long now = System.currentTimeMillis();
        UUID initId = UUID.randomUUID();
        String hash = sha256Hex("FUDEATHOPS1-INIT".getBytes(StandardCharsets.UTF_8));
        String payload =
                HEADER
                        + "\nBEGIN\t"
                        + initId
                        + "\t"
                        + INIT_KIND
                        + "\t0\t-\t-\t-\t"
                        + hash
                        + "\t"
                        + now
                        + "\nTRANS\t"
                        + initId
                        + "\tCONFIRMED\t-\t"
                        + now
                        + "\n";
        if (!writeExactPayloadDurably(payload)) {
            markDegraded("first-run journal initialization not durable", null, null, -1L);
            return false;
        }
        OpRecord initRecord =
                new OpRecord(initId, INIT_KIND, 0L, null, "", "", hash, null, writerId);
        initRecord.state = State.CONFIRMED;
        ops.put(initId, initRecord);
        fileExistedAtLoad = true;
        if (!ensureMarkerLocked()) {
            markDegraded("marker-init-failed", null, null, -1L);
            return false;
        }
        return true;
    }

    /**
     * Writes exactly {@code payload} to a not-yet-existing journal file under the exclusive writer
     * lock, forces it to storage and reads the written bytes back for comparison (same durability
     * gate as {@link #appendLine}). Used only for first-run initialization.
     */
    private boolean writeExactPayloadDurably(String payload) {
        try {
            Path parent = path.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
            // CREATE_NEW only: a genuine first initialization must never truncate or
            // overwrite a file that appeared after the absence probe.
            try (FileChannel channel =
                    FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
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
            byte[] readBack = Files.readAllBytes(path);
            if (!java.util.Arrays.equals(readBack, payloadBytes)) {
                return false;
            }
            // Strict owner-only for the initialization itself: unverifiable permissions
            // fail the initialization instead of being accepted as success.
            if (!restrictAccessStrict(path)) {
                return false;
            }
            syncParentDirectoryBestEffort(parent);
            establishDurable(payloadBytes);
            return true;
        } catch (IOException | RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Death operation journal initialization failed (" + ex.getClass().getSimpleName() + ")");
            return false;
        }
    }

    /**
     * Creates (or verifies) the existence marker durably: creation + {@code force(true)} + read
     * back, plus parent-directory sync after creation. Caller must hold this instance's monitor
     * (invoked from synchronized load/initialize/append paths).
     */
    private boolean ensureMarkerLocked() {
        try {
            if (Files.isSymbolicLink(markerPath)) {
                return false;
            }
            if (Files.isRegularFile(markerPath, LinkOption.NOFOLLOW_LINKS)) {
                return MARKER_CONTENT.equals(Files.readString(markerPath, StandardCharsets.UTF_8));
            }
            if (Files.exists(markerPath)) {
                return false; // a non-regular marker is not proof of anything
            }
            Path parent = markerPath.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            try (FileChannel channel =
                    FileChannel.open(
                            markerPath,
                            java.nio.file.StandardOpenOption.CREATE_NEW,
                            java.nio.file.StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(MARKER_CONTENT.getBytes(StandardCharsets.UTF_8));
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            syncParentDirectoryBestEffort(parent);
            boolean verified =
                    MARKER_CONTENT.equals(Files.readString(markerPath, StandardCharsets.UTF_8));
            if (verified) {
                markerExistedAtLoad = true;
            }
            return verified;
        } catch (IOException | RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to create death operation journal existence marker ("
                            + ex.getClass().getSimpleName()
                            + ")");
            return false;
        }
    }

    /** Strict tri-state existence: only {@code NoSuchFileException} proves absence. */
    private enum Existence {
        PRESENT,
        ABSENT,
        UNKNOWN
    }

    private static Existence probeExistence(Path candidate) {
        try {
            Files.readAttributes(candidate, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return Existence.PRESENT;
        } catch (NoSuchFileException ex) {
            return Existence.ABSENT;
        } catch (IOException | RuntimeException ex) {
            return Existence.UNKNOWN;
        }
    }

    /** Marker tri-state: valid content, certainly absent, certainly invalid, or unknown. */
    private enum MarkerState {
        VALID,
        ABSENT,
        INVALID,
        UNKNOWN
    }

    private MarkerState markerState() {
        Existence probe = probeExistence(markerPath);
        if (probe == Existence.ABSENT) {
            return MarkerState.ABSENT;
        }
        if (probe == Existence.UNKNOWN) {
            return MarkerState.UNKNOWN;
        }
        try {
            if (Files.isSymbolicLink(markerPath)
                    || !Files.isRegularFile(markerPath, LinkOption.NOFOLLOW_LINKS)) {
                return MarkerState.INVALID;
            }
            return MARKER_CONTENT.equals(Files.readString(markerPath, StandardCharsets.UTF_8))
                    ? MarkerState.VALID
                    : MarkerState.INVALID;
        } catch (NoSuchFileException ex) {
            return MarkerState.ABSENT;
        } catch (IOException | RuntimeException ex) {
            return MarkerState.UNKNOWN;
        }
    }

    /** Degrade reason for a non-valid marker state (fixed strings, safe to log). */
    private static String markerDegradeReason(MarkerState state) {
        return switch (state) {
            case ABSENT -> "marker-missing";
            case UNKNOWN -> "marker-state-unknown";
            case INVALID -> "operation journal existence marker is invalid";
            case VALID -> "marker-valid";
        };
    }

    /** Records the exact durable generation this instance has verified (size/SHA/prefix). */
    private void establishDurable(byte[] content) {
        establishedBytes = content.clone();
        establishedSize = content.length;
        establishedSha256 = sha256Hex(content);
        establishedHasPayload =
                new String(content, StandardCharsets.UTF_8).contains("\nRECOV\t");
    }

    /** Established durable size, or -1 until a generation is established (tests/diagnostics). */
    synchronized long establishedSize() {
        return establishedSize;
    }

    /** Established durable SHA-256, or null until a generation is established. */
    synchronized String establishedSha256() {
        return establishedSha256;
    }

    /**
     * Best-effort fsync of the parent directory after journal/marker creation. Platforms that
     * reject directory force (e.g. Windows) keep the file force＋read-back as the durability gate.
     */
    private static void syncParentDirectoryBestEffort(Path parent) {
        if (parent == null) {
            return;
        }
        try (FileChannel dirChannel =
                FileChannel.open(parent, java.nio.file.StandardOpenOption.READ)) {
            dirChannel.force(true);
        } catch (IOException | RuntimeException ignored) {
            // Best effort only (e.g. Windows rejects directory handles).
        }
    }

    /** This instance's writer identity (P2-9); records it begins carry this value. */
    String writerId() {
        return writerId;
    }

    synchronized boolean isDegraded() {
        return degraded;
    }

    synchronized String issue() {
        return issue;
    }

    synchronized State stateOf(UUID opId) {
        OpRecord rec = opId == null ? null : ops.get(opId);
        return rec == null ? null : rec.state;
    }

    synchronized OpRecord recordOf(UUID opId) {
        return opId == null ? null : ops.get(opId);
    }

    synchronized boolean hasUnknown() {
        for (OpRecord rec : ops.values()) {
            if (rec.state == State.UNKNOWN) {
                return true;
            }
        }
        return false;
    }

    synchronized boolean hasNonTerminal() {
        for (OpRecord rec : ops.values()) {
            if (rec.state == State.ACCEPTED
                    || rec.state == State.PROCESSING
                    || rec.state == State.UNKNOWN) {
                return true;
            }
        }
        return false;
    }

    /** Child stage records (charge/compensation) whose parent is {@code parentOpId}, in order. */
    synchronized java.util.List<OpRecord> childrenOf(UUID parentOpId) {
        if (parentOpId == null) {
            return java.util.List.of();
        }
        java.util.List<OpRecord> out = new java.util.ArrayList<>();
        for (OpRecord rec : ops.values()) {
            if (parentOpId.equals(rec.parentOpId)) {
                out.add(rec);
            }
        }
        return java.util.List.copyOf(out);
    }

    synchronized int size() {
        return ops.size();
    }

    /** All records in journal order (diagnostics/tests; states and reasons are restart-readable). */
    synchronized java.util.List<OpRecord> allRecords() {
        return java.util.List.copyOf(ops.values());
    }

    /**
     * True when an {@code UNKNOWN} record of {@code kind} (any kind when {@code null}) references
     * {@code escrowId}. Used at store load to quarantine an OPEN row whose publishing operation
     * never confirmed (P2-7): memory PREPARED must not resurrect as disk OPEN after a restart.
     */
    synchronized boolean hasUnknownForEscrow(String kind, UUID escrowId) {
        if (escrowId == null) {
            return false;
        }
        for (OpRecord rec : ops.values()) {
            if (rec.state == State.UNKNOWN
                    && (kind == null || kind.equals(rec.kind))
                    && escrowId.equals(rec.escrowId)) {
                return true;
            }
        }
        return false;
    }

    /**
     * B-271 §8.5 revised: true when a {@code DEATH_CREATE} record exists for {@code escrowId} and
     * is not durably {@code CONFIRMED} (any ACCEPTED/PROCESSING/UNKNOWN/DENIED/COMPENSATED record,
     * including restart leftovers normalized to UNKNOWN). An OPEN yml row under such an op was
     * saved on one side before its parent confirmed and must stay quarantined until the same op's
     * both-ledger protection, death-side ownership transfer and durable CONFIRMED all match.
     * Journal-level only: rows with no DEATH_CREATE record return false here; whether such a row
     * may publish at all is the store's §8.1 startup gate (a provenance-unknown legacy ledger
     * without journal corroboration is quarantined by the store, never auto-normalized).
     */
    synchronized boolean hasUnconfirmedCreateForEscrow(UUID escrowId) {
        if (escrowId == null) {
            return false;
        }
        for (OpRecord rec : ops.values()) {
            if ("DEATH_CREATE".equals(rec.kind)
                    && escrowId.equals(rec.escrowId)
                    && rec.state != State.CONFIRMED) {
                return true;
            }
        }
        return false;
    }

    /**
     * Persists an {@code ACCEPTED} record (fsynced) and returns the new op id, or {@code null}
     * when the journal is degraded or the append failed (no in-memory record is kept then).
     */
    synchronized UUID begin(
            String kind, long generation, UUID escrowId, String chargeKey, String refundKey,
            String detailHash) {
        return beginInternal(null, kind, generation, escrowId, chargeKey, refundKey, detailHash);
    }

    /**
     * Persists a stage child record ({@code ACCEPTED}, fsynced + read back) linked to an existing
     * parent op, or returns {@code null} when refused. Each external stage (charge, compensation)
     * uses its own child id and fixed key under the shared parent (§8.1).
     */
    synchronized UUID beginChild(
            UUID parentOpId,
            String kind,
            long generation,
            UUID escrowId,
            String chargeKey,
            String refundKey,
            String detailHash) {
        if (parentOpId == null || !ops.containsKey(parentOpId)) {
            return null;
        }
        return beginInternal(
                parentOpId, kind, generation, escrowId, chargeKey, refundKey, detailHash);
    }

    private UUID beginInternal(
            UUID parentOpId,
            String kind,
            long generation,
            UUID escrowId,
            String chargeKey,
            String refundKey,
            String detailHash) {
        if (degraded || kind == null || !kind.matches(KIND_PATTERN) || generation < 0L) {
            return null;
        }
        if (!validOptionalToken(chargeKey) || !validOptionalToken(refundKey)
                || !validOptionalToken(detailHash)) {
            return null;
        }
        UUID opId = UUID.randomUUID();
        String line =
                "BEGIN\t"
                        + opId
                        + "\t"
                        + kind
                        + "\t"
                        + generation
                        + "\t"
                        + (escrowId == null ? "-" : escrowId.toString())
                        + "\t"
                        + tokenOrDash(chargeKey)
                        + "\t"
                        + tokenOrDash(refundKey)
                        + "\t"
                        + tokenOrDash(detailHash)
                        + "\t"
                        + System.currentTimeMillis()
                        + (parentOpId == null ? "" : "\t" + parentOpId);
        if (!appendLine(line)) {
            return null;
        }
        ops.put(
                opId,
                new OpRecord(
                        opId,
                        kind,
                        generation,
                        escrowId,
                        nullToEmpty(chargeKey),
                        nullToEmpty(refundKey),
                        nullToEmpty(detailHash),
                        parentOpId,
                        writerId));
        return opId;
    }

    synchronized boolean toProcessing(UUID opId) {
        return transition(opId, State.PROCESSING, null);
    }

    /**
     * {@code toProcessing} carrying a durable reason (e.g. {@code PREPARED} for the death-time
     * PREPARED intent, §8.5 revised: the PREPARED hold lives in this journal only).
     */
    synchronized boolean toProcessing(UUID opId, String reasonCode) {
        return transition(opId, State.PROCESSING, reasonCode);
    }

    synchronized boolean toConfirmed(UUID opId) {
        return transition(opId, State.CONFIRMED, null);
    }

    /** {@code toConfirmed} carrying durable stage evidence in the transition reason (P2-3/P2-4). */
    synchronized boolean toConfirmed(UUID opId, String reasonCode) {
        return transition(opId, State.CONFIRMED, reasonCode);
    }

    synchronized boolean toDenied(UUID opId, String reasonCode) {
        return transition(opId, State.DENIED, reasonCode);
    }

    synchronized boolean toUnknown(UUID opId, String reasonCode) {
        return transition(opId, State.UNKNOWN, reasonCode);
    }

    /**
     * Records a parent op as {@code COMPENSATED}. Callers must invoke this only after a separate
     * compensation child op reached {@code CONFIRMED}; the original effect record is preserved.
     */
    synchronized boolean toCompensated(UUID opId) {
        // P3: a parent may be recorded COMPENSATED only after a separate compensation child op
        // actually reached CONFIRMED under it — never on the caller's say-so alone.
        if (opId == null) {
            return false;
        }
        boolean compensationConfirmed = false;
        for (OpRecord rec : ops.values()) {
            if (opId.equals(rec.parentOpId)
                    && "PAY_COMPENSATION".equals(rec.kind)
                    && rec.state == State.CONFIRMED) {
                compensationConfirmed = true;
                break;
            }
        }
        if (!compensationConfirmed) {
            return false;
        }
        return transition(opId, State.COMPENSATED, null);
    }

    /**
     * Durably attaches recovery evidence to a {@code DEATH_CREATE} op: appends one {@code RECOV}
     * line through the same {@link #appendLine} force + byte read-back boundary as state
     * transitions, then records the payload in memory. Only the owning writer may attach, only
     * while the op is {@code ACCEPTED}/{@code PROCESSING}, and only once (an attached payload is
     * never overwritten). Returns false without any in-memory change when refused or when the
     * append cannot be made durable — callers must then refuse every destructive side effect for
     * the operation. The payload is item data and is never logged.
     */
    synchronized boolean attachRecoveryPayload(UUID opId, String payload) {
        return attachRecoveryPayload(opId, payload, null);
    }

    /**
     * {@link #attachRecoveryPayload(UUID, String)} with an optional opaque metadata token
     * (Base64, {@code null}/empty/{@code "-"} for none) stored as the fifth RECOV field.
     */
    synchronized boolean attachRecoveryPayload(UUID opId, String payload, String metaToken) {
        if (degraded || opId == null || !isValidRecoveryPayload(payload)) {
            return false;
        }
        boolean hasMeta = metaToken != null && !metaToken.isEmpty() && !"-".equals(metaToken);
        if (hasMeta && !isValidRecoveryMetaToken(metaToken)) {
            return false;
        }
        OpRecord rec = ops.get(opId);
        if (rec == null || !"DEATH_CREATE".equals(rec.kind) || rec.hasRecoveryPayload()) {
            return false;
        }
        if (rec.state != State.ACCEPTED && rec.state != State.PROCESSING) {
            return false;
        }
        if (rec.writerId == null || !rec.writerId.equals(writerId)) {
            // Single-writer ownership (P2-9), same rule as transitions.
            return false;
        }
        String line =
                "RECOV\t"
                        + opId
                        + "\t"
                        + payload
                        + "\t"
                        + System.currentTimeMillis()
                        + (hasMeta ? "\t" + metaToken : "");
        if (!appendLine(line)) {
            return false;
        }
        rec.recoveryPayload = payload;
        rec.recoveryMeta = hasMeta ? metaToken : null;
        return true;
    }

    /** Structural check for an opaque recovery metadata token (single Base64 token). */
    static boolean isValidRecoveryMetaToken(String token) {
        if (token == null || token.isEmpty() || token.length() % 4 != 0) {
            return false;
        }
        try {
            Base64.getDecoder().decode(token);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** Durable recovery payload for {@code opId}, or {@code null} when absent/unknown. */
    synchronized String recoveryPayloadOf(UUID opId) {
        OpRecord rec = opId == null ? null : ops.get(opId);
        return rec == null ? null : rec.recoveryPayload;
    }

    synchronized boolean hasRecoveryPayload(UUID opId) {
        OpRecord rec = opId == null ? null : ops.get(opId);
        return rec != null && rec.hasRecoveryPayload();
    }

    /**
     * Durable recovery payload of the {@code DEATH_CREATE} op for {@code escrowId} (first match
     * carrying a payload), or {@code null}. Retained across CONFIRMED/UNKNOWN alike so an OPEN
     * published before an interrupt can still be reconciled against its evidence.
     */
    synchronized String recoveryPayloadForEscrow(UUID escrowId) {
        if (escrowId == null) {
            return null;
        }
        for (OpRecord rec : ops.values()) {
            if ("DEATH_CREATE".equals(rec.kind)
                    && escrowId.equals(rec.escrowId)
                    && rec.hasRecoveryPayload()) {
                return rec.recoveryPayload;
            }
        }
        return null;
    }

    /** Durable recovery metadata token for {@code opId}, or {@code null} when absent/unknown. */
    synchronized String recoveryMetaOf(UUID opId) {
        OpRecord rec = opId == null ? null : ops.get(opId);
        return rec == null ? null : rec.recoveryMeta;
    }

    /** Recovery metadata token of the payload-carrying DEATH_CREATE op for {@code escrowId}. */
    synchronized String recoveryMetaForEscrow(UUID escrowId) {
        if (escrowId == null) {
            return null;
        }
        for (OpRecord rec : ops.values()) {
            if ("DEATH_CREATE".equals(rec.kind)
                    && escrowId.equals(rec.escrowId)
                    && rec.hasRecoveryPayload()) {
                return rec.recoveryMeta;
            }
        }
        return null;
    }

    /**
     * Structural validation of a recovery payload ({@code v1.<count>(.<entry>)*}, entry {@code -}
     * for an empty slot or Base64 stack bytes): canonical count, exact entry count, bounded slot
     * count and well-formed Base64 entries. No per-entry size cap (stack bytes are bounded by the
     * game itself); semantic decoding stays with the store's codec.
     */
    static boolean isValidRecoveryPayload(String payload) {
        if (payload == null || payload.isEmpty()) {
            return false;
        }
        String[] parts = payload.split("\\.", -1);
        if (parts.length < 2 || !"v1".equals(parts[0])) {
            return false;
        }
        int count;
        try {
            count = Integer.parseInt(parts[1]);
        } catch (RuntimeException ex) {
            return false;
        }
        if (count < 0 || count > MAX_RECOVERY_SLOTS || parts.length != count + 2) {
            return false;
        }
        if (!Integer.toString(count).equals(parts[1])) {
            return false; // canonical decimal only (no leading zeros / signs)
        }
        for (int i = 2; i < parts.length; i++) {
            String entry = parts[i];
            if ("-".equals(entry)) {
                continue;
            }
            if (entry.isEmpty() || entry.length() % 4 != 0) {
                return false;
            }
            try {
                Base64.getDecoder().decode(entry);
            } catch (RuntimeException ex) {
                return false;
            }
        }
        return true;
    }

    /**
     * Applies owner-only permissions to a journal (or preserved-copy) file: POSIX {@code
     * rw-------} where a POSIX view exists, otherwise a single-owner allow ACL where an ACL
     * view exists. The recovery payload is item data, so other local accounts must not read
     * it. Never throws; callers that need a guarantee must use {@link #restrictAccessStrict}
     * (apply + read-back verification) instead.
     */
    private static void applyOwnerOnlyPermissions(Path target) {
        if (target == null) {
            return;
        }
        try {
            java.nio.file.attribute.PosixFileAttributeView posixView =
                    Files.getFileAttributeView(
                            target, java.nio.file.attribute.PosixFileAttributeView.class);
            if (posixView != null) {
                posixView.setPermissions(
                        java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                return;
            }
        } catch (IOException | RuntimeException ignored) {
            // Fall through to the ACL attempt (e.g. a platform exposing both views).
        }
        try {
            java.nio.file.attribute.AclFileAttributeView aclView =
                    Files.getFileAttributeView(
                            target, java.nio.file.attribute.AclFileAttributeView.class);
            if (aclView == null) {
                return;
            }
            java.nio.file.attribute.UserPrincipal owner = aclView.getOwner();
            if (owner == null) {
                return;
            }
            java.nio.file.attribute.AclEntry entry =
                    java.nio.file.attribute.AclEntry.newBuilder()
                            .setType(java.nio.file.attribute.AclEntryType.ALLOW)
                            .setPrincipal(owner)
                            .setPermissions(
                                    java.nio.file.attribute.AclEntryPermission.READ_DATA,
                                    java.nio.file.attribute.AclEntryPermission.WRITE_DATA,
                                    java.nio.file.attribute.AclEntryPermission.APPEND_DATA,
                                    java.nio.file.attribute.AclEntryPermission.READ_NAMED_ATTRS,
                                    java.nio.file.attribute.AclEntryPermission.WRITE_NAMED_ATTRS,
                                    java.nio.file.attribute.AclEntryPermission.READ_ATTRIBUTES,
                                    java.nio.file.attribute.AclEntryPermission.WRITE_ATTRIBUTES,
                                    java.nio.file.attribute.AclEntryPermission.DELETE,
                                    java.nio.file.attribute.AclEntryPermission.READ_ACL,
                                    java.nio.file.attribute.AclEntryPermission.WRITE_ACL,
                                    java.nio.file.attribute.AclEntryPermission.SYNCHRONIZE)
                            .build();
            aclView.setAcl(java.util.List.of(entry));
        } catch (IOException | RuntimeException ignored) {
            // Verification (restrictAccessStrict/hasOwnerOnlyAccess) decides success.
        }
    }

    /**
     * Legacy best-effort entry, retained for internal compatibility: applies owner-only
     * permissions without verification. Payload-bearing writes, initialization, load of a
     * payload journal and preserved copies use {@link #restrictAccessStrict} instead.
     */
    static void restrictAccessBestEffort(Path target) {
        applyOwnerOnlyPermissions(target);
    }

    /**
     * True only when the <b>effective</b> permissions of {@code target} are provably
     * owner-only: exactly POSIX {@code rw-------}, or an ACL whose every entry is an ALLOW
     * for the file owner granting read+write. Any doubt (no view, IO failure, symlink,
     * non-regular file, foreign/DENY entries) is false.
     */
    static boolean hasOwnerOnlyAccess(Path target) {
        if (target == null) {
            return false;
        }
        try {
            if (Files.isSymbolicLink(target)
                    || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            java.nio.file.attribute.PosixFileAttributeView posixView =
                    Files.getFileAttributeView(
                            target, java.nio.file.attribute.PosixFileAttributeView.class);
            if (posixView != null) {
                java.util.Set<java.nio.file.attribute.PosixFilePermission> permissions =
                        posixView.readAttributes().permissions();
                return permissions != null
                        && permissions.equals(
                                java.util.Set.of(
                                        java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                                        java.nio.file.attribute.PosixFilePermission.OWNER_WRITE));
            }
            java.nio.file.attribute.AclFileAttributeView aclView =
                    Files.getFileAttributeView(
                            target, java.nio.file.attribute.AclFileAttributeView.class);
            if (aclView == null) {
                return false;
            }
            java.nio.file.attribute.UserPrincipal owner = aclView.getOwner();
            java.util.List<java.nio.file.attribute.AclEntry> acl = aclView.getAcl();
            if (owner == null || acl == null || acl.isEmpty()) {
                return false;
            }
            boolean ownerCanReadWrite = false;
            for (java.nio.file.attribute.AclEntry entry : acl) {
                if (entry.type() != java.nio.file.attribute.AclEntryType.ALLOW
                        || !owner.equals(entry.principal())) {
                    return false;
                }
                if (entry.permissions().contains(
                                java.nio.file.attribute.AclEntryPermission.READ_DATA)
                        && entry.permissions().contains(
                                java.nio.file.attribute.AclEntryPermission.WRITE_DATA)) {
                    ownerCanReadWrite = true;
                }
            }
            return ownerCanReadWrite;
        } catch (IOException | RuntimeException ex) {
            return false;
        }
    }

    /**
     * Strict owner-only restriction: apply the permissions, then read the effective
     * permissions back. True only when {@link #hasOwnerOnlyAccess} verifies owner-only
     * afterwards; platforms/filesystems without a provable view return false so callers
     * fail closed instead of treating an unverifiable payload file as protected.
     */
    static boolean restrictAccessStrict(Path target) {
        if (target == null) {
            return false;
        }
        applyOwnerOnlyPermissions(target);
        return hasOwnerOnlyAccess(target);
    }

    private boolean transition(UUID opId, State target, String reasonCode) {
        if (degraded || opId == null) {
            return false;
        }
        OpRecord rec = ops.get(opId);
        if (rec == null || !isTransitionAllowed(rec.state, target)) {
            return false;
        }
        if (rec.writerId == null || !rec.writerId.equals(writerId)) {
            // Single-writer ownership (P2-9): loaded records are unowned and other instances'
            // records are theirs to move — a second live instance must never append for them.
            return false;
        }
        String reason = reasonCode == null ? "-" : reasonCode;
        if (!"-".equals(reason) && !reason.matches(REASON_PATTERN)) {
            return false;
        }
        String line =
                "TRANS\t" + opId + "\t" + target.name() + "\t" + reason + "\t"
                        + System.currentTimeMillis();
        if (!appendLine(line)) {
            return false;
        }
        rec.state = target;
        rec.reasonCode = reason;
        return true;
    }

    static boolean isTransitionAllowed(State from, State target) {
        if (from == null || target == null || target == State.ACCEPTED) {
            return false;
        }
        return switch (from) {
            // COMPENSATED is a parent-resolution recorded only after its compensation child is
            // CONFIRMED; it is never a direct outcome of a freshly accepted op.
            case ACCEPTED -> target != State.COMPENSATED && target != State.PROCESSING
                    ? target == State.CONFIRMED || target == State.DENIED || target == State.UNKNOWN
                    : target == State.PROCESSING;
            case PROCESSING -> target != State.PROCESSING;
            // UNKNOWN is non-terminal: only authoritative evidence (or the confirmed
            // compensation child) may resolve it; it can never go back to PROCESSING.
            case UNKNOWN -> target == State.CONFIRMED
                    || target == State.DENIED
                    || target == State.COMPENSATED;
            case CONFIRMED, DENIED, COMPENSATED -> false;
        };
    }

    /**
     * Appends one line, forces it to storage and reads the appended segment back for an exact
     * byte comparison (§8.1: force + readback). Only a successful return means the line is durable;
     * force or readback failure degrades the journal (the on-disk state is then unknown,
     * so every later append is refused rather than risking a torn interleaving — the last durable
     * {@code PROCESSING} row remains the hold basis after a restart and is never rewritten).
     */
    private boolean appendLine(String line) {
        if (degraded) {
            return false;
        }
        if (failNextAppendForTest) {
            failNextAppendForTest = false;
            markDegraded("injected append failure", null, null, -1L);
            return false;
        }
        try {
            Path parent = path.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            if (establishedSize >= 0L) {
                return appendEstablished(line);
            }
            return appendInitial(line);
        } catch (IOException | RuntimeException ex) {
            markDegraded("append failed", ex, null, -1L);
            return false;
        }
    }

    /**
     * Established append (runtime integrity): opens the existing file <b>without</b> {@code
     * CREATE}, takes the exclusive writer lock, and re-verifies under the lock — regular
     * non-symlink file, exact established size, byte-identical established prefix (hence
     * SHA-256), and a valid existence marker — before writing positionally at the established
     * end (never via an implicit append-create). Deletion, truncation, same-size replacement
     * or marker loss degrades the journal and writes nothing. A {@code RECOV} append (or any
     * append to an already payload-bearing journal) first strict-restricts owner-only access
     * and verifies the effective permissions; failure writes nothing.
     */
    private boolean appendEstablished(String line) throws IOException {
        boolean recoveryAppend = line.startsWith("RECOV\t");
        Existence probe = probeExistence(path);
        if (probe == Existence.ABSENT) {
            markDegraded("journal-missing-runtime", null, null, -1L);
            return false;
        }
        if (probe == Existence.UNKNOWN) {
            markDegraded("journal-state-unknown", null, null, -1L);
            return false;
        }
        MarkerState markerBefore = markerState();
        if (markerBefore != MarkerState.VALID) {
            markDegraded(markerDegradeReason(markerBefore), null, null, -1L);
            return false;
        }
        byte[] lineBytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        byte[] newContent;
        // Single-writer file lock (P2-9, PetOperationJournal pattern): verification, the
        // positional write and the force all happen under an exclusive lock so a second
        // instance or process cannot interleave a torn line. Contention degrades.
        try (FileChannel channel =
                FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException ex) {
                markDegraded("journal writer lock unavailable", ex, null, -1L);
                return false;
            }
            if (lock == null) {
                markDegraded("journal writer lock unavailable", null, null, -1L);
                return false;
            }
            try {
                if (!verifyEstablishedUnderLock(channel)) {
                    markDegraded("journal-runtime-integrity-mismatch", null, null, -1L);
                    return false;
                }
                MarkerState markerUnderLock = markerState();
                if (markerUnderLock != MarkerState.VALID) {
                    markDegraded(markerDegradeReason(markerUnderLock), null, null, -1L);
                    return false;
                }
                if ((recoveryAppend || establishedHasPayload) && !restrictAccessStrict(path)) {
                    markDegraded("journal-access-not-owner-only", null, null, -1L);
                    return false;
                }
                channel.position(establishedSize);
                ByteBuffer buffer = ByteBuffer.wrap(lineBytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
                byte[] readBack = readChannelFully(channel, establishedSize + lineBytes.length);
                byte[] expected = new byte[establishedBytes.length + lineBytes.length];
                System.arraycopy(establishedBytes, 0, expected, 0, establishedBytes.length);
                System.arraycopy(lineBytes, 0, expected, establishedBytes.length, lineBytes.length);
                if (!java.util.Arrays.equals(readBack, expected)) {
                    markDegraded("append readback mismatch", null, null, -1L);
                    return false;
                }
                newContent = readBack;
            } finally {
                lock.release();
            }
        }
        establishDurable(newContent);
        if ((recoveryAppend || establishedHasPayload) && !hasOwnerOnlyAccess(path)) {
            // The bytes are durable but the payload file is not provably owner-only:
            // refuse the append's success so no destructive caller effect may follow.
            markDegraded("journal-access-not-owner-only", null, null, -1L);
            return false;
        }
        return true;
    }

    /**
     * Genuine-first-creation append: the journal was absent at load and nothing has been
     * established by this instance. Creates the file with {@code CREATE_NEW} (never
     * truncating a file that appeared in the meantime), writes header + first line as one
     * forced payload, establishes the marker, strict-restricts owner-only access and records
     * the established generation.
     */
    private boolean appendInitial(String line) throws IOException {
        Existence probe = probeExistence(path);
        if (probe == Existence.PRESENT) {
            markDegraded("journal-already-exists-unverified", null, null, -1L);
            return false;
        }
        if (probe == Existence.UNKNOWN) {
            markDegraded("journal-state-unknown", null, null, -1L);
            return false;
        }
        MarkerState marker = markerState();
        if (marker != MarkerState.ABSENT) {
            // A marker without a journal proves an established generation vanished; an
            // unreadable marker proves nothing. Either way, never recreate the journal.
            markDegraded(
                    marker == MarkerState.VALID ? "journal-missing-runtime" : markerDegradeReason(marker),
                    null,
                    null,
                    -1L);
            return false;
        }
        byte[] contentBytes = (HEADER + "\n" + line + "\n").getBytes(StandardCharsets.UTF_8);
        try (FileChannel channel =
                FileChannel.open(
                        path,
                        StandardOpenOption.READ,
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE)) {
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException ex) {
                markDegraded("journal writer lock unavailable", ex, null, -1L);
                return false;
            }
            if (lock == null) {
                markDegraded("journal writer lock unavailable", null, null, -1L);
                return false;
            }
            try {
                ByteBuffer buffer = ByteBuffer.wrap(contentBytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
                byte[] readBack = readChannelFully(channel, contentBytes.length);
                if (!java.util.Arrays.equals(readBack, contentBytes)) {
                    markDegraded("append readback mismatch", null, null, -1L);
                    return false;
                }
            } finally {
                lock.release();
            }
        }
        establishDurable(contentBytes);
        syncParentDirectoryBestEffort(path.getParent());
        if (!ensureMarkerLocked()) {
            markDegraded("marker-init-failed", null, null, -1L);
            return false;
        }
        if (!restrictAccessStrict(path)) {
            markDegraded("journal-access-not-owner-only", null, null, -1L);
            return false;
        }
        return true;
    }

    /** True when the open (locked) channel still holds exactly the established generation. */
    private boolean verifyEstablishedUnderLock(FileChannel channel) throws IOException {
        if (Files.isSymbolicLink(path)
                || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (channel.size() != establishedSize || establishedSize > Integer.MAX_VALUE - 8L) {
            return false;
        }
        byte[] current = readChannelFully(channel, establishedSize);
        return java.util.Arrays.equals(current, establishedBytes)
                && establishedSha256 != null
                && establishedSha256.equals(sha256Hex(current));
    }

    /** Reads exactly {@code size} bytes from position 0 of {@code channel} (must be exact). */
    private static byte[] readChannelFully(FileChannel channel, long size) throws IOException {
        if (size < 0L || size > Integer.MAX_VALUE - 8L) {
            throw new IOException("journal size out of range");
        }
        byte[] bytes = new byte[(int) size];
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        long position = 0L;
        while (position < size) {
            int read = channel.read(buffer, position);
            if (read < 0) {
                throw new IOException("journal short read");
            }
            position += read;
        }
        return bytes;
    }

    private synchronized void load() {
        ops.clear();
        degraded = false;
        issue = null;
        establishedSize = -1L;
        establishedSha256 = null;
        establishedBytes = null;
        establishedHasPayload = false;
        // Strict tri-state existence: only NoSuchFileException proves absence; any other
        // I/O failure is UNKNOWN and fails closed (never treated as a clean first run).
        Existence journalProbe = probeExistence(path);
        Existence markerProbe = probeExistence(markerPath);
        fileExistedAtLoad = journalProbe == Existence.PRESENT;
        markerExistedAtLoad = markerProbe == Existence.PRESENT;
        if (journalProbe == Existence.UNKNOWN) {
            markDegraded("journal-state-unknown", null, null, -1L);
            return;
        }
        if (markerProbe == Existence.UNKNOWN) {
            markDegraded("marker-state-unknown", null, null, -1L);
            return;
        }
        if (markerProbe == Existence.PRESENT) {
            MarkerState marker = markerState();
            if (marker != MarkerState.VALID) {
                // A fragmentary/non-regular marker proves nothing: fail closed instead of
                // treating the pair as an established (or first-run) generation.
                markDegraded(markerDegradeReason(marker), null, null, -1L);
                return;
            }
        }
        if (!fileExistedAtLoad) {
            if (markerExistedAtLoad) {
                // Established-journal loss (§8.1): the marker proves this journal once existed,
                // so its disappearance is provenance-unknown damage, not a first run. Degrade
                // without recreating an empty journal; the store quarantines OPEN rows.
                markDegraded(
                        "journal file missing but existence marker proves a prior generation",
                        null,
                        null,
                        -1L);
                return;
            }
            // §8.1 startup gate: only a verifiable first run may treat an absent journal as
            // clean. A preserved corrupt sibling proves a journal generation existed and its
            // file vanished (既設・来歴不明の欠落) — degrade instead of recreating it empty.
            // An existing-but-unlistable parent likewise cannot confirm absence: fail closed.
            // A not-yet-created parent directory is the genuine first run (the first durable
            // append creates it together with the header).
            Path parent = path.getParent();
            if (parent != null && Files.exists(parent)) {
                String prefix =
                        (path.getFileName() == null ? "death-escrow-ops.tsv" : path.getFileName().toString())
                                + ".corrupt-";
                boolean preservedSibling = false;
                boolean listable = true;
                try (var stream = Files.list(parent)) {
                    preservedSibling =
                            stream.anyMatch(
                                    candidate ->
                                            candidate.getFileName() != null
                                                    && candidate.getFileName().toString().startsWith(prefix));
                } catch (IOException | RuntimeException ex) {
                    listable = false;
                }
                if (preservedSibling) {
                    markDegraded(
                            "journal file missing but a preserved copy proves a prior generation",
                            null,
                            null,
                            -1L);
                } else if (!listable) {
                    markDegraded("journal absence cannot be confirmed", null, null, -1L);
                }
            }
            return;
        }
        if (Files.isSymbolicLink(path)) {
            markDegraded("journal is a symbolic link", null, null, -1L);
            return;
        }
        byte[] rawBytes;
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                markDegraded("journal is not a regular file", null, null, -1L);
                return;
            }
            rawBytes = Files.readAllBytes(path);
        } catch (NoSuchFileException ex) {
            // Vanished between the probe and the read: certainly absent now, but this is
            // established-generation loss, not a first run — degrade and write nothing.
            markDegraded("journal-missing-runtime", ex, null, -1L);
            return;
        } catch (IOException | RuntimeException ex) {
            markDegraded("failed to read journal", ex, null, -1L);
            return;
        }
        String expectedSha = sha256Hex(rawBytes);
        long expectedSize = rawBytes.length;
        if (markerProbe == Existence.ABSENT) {
            // Established journal without its marker: never backfill the marker and never
            // adopt the content. The exact bytes are preserved (strict copy) as evidence.
            ops.clear();
            markDegraded("marker-missing", null, expectedSha, expectedSize);
            return;
        }
        String raw;
        try {
            raw =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(rawBytes))
                            .toString();
        } catch (CharacterCodingException ex) {
            markDegraded("journal is not valid UTF-8", ex, expectedSha, expectedSize);
            return;
        }
        if (rawBytes.length == 0 || raw.isBlank()) {
            markDegraded("existing journal is empty", null, expectedSha, expectedSize);
            return;
        }
        if (!raw.endsWith("\n")) {
            markDegraded("journal ends with a torn line", null, expectedSha, expectedSize);
            return;
        }
        String[] lines = raw.split("\n", -1);
        // The final element after the terminating newline must be empty; anything else was
        // already rejected above. Blank lines elsewhere are corruption.
        if (lines.length < 2 || !HEADER.equals(stripCr(lines[0]))) {
            markDegraded("journal header is missing or invalid", null, expectedSha, expectedSize);
            return;
        }
        for (int i = 1; i < lines.length - 1; i++) {
            String line = stripCr(lines[i]);
            if (line.isEmpty()) {
                markDegraded("journal contains a blank line", null, expectedSha, expectedSize);
                return;
            }
            if (!parseLine(line)) {
                markDegraded("journal contains an invalid record", null, expectedSha, expectedSize);
                return;
            }
        }
        if (ops.isEmpty()) {
            // A header-only file is a fragment, not an initialization: every legitimate writer
            // (appendLine / initializeDurable) writes the header together with at least the INIT
            // or BEGIN record in one forced payload, so a bare header can only be a torn or
            // truncated write. Degrade fail-closed instead of treating it as a clean journal.
            markDegraded(
                    "existing journal has a header but no records (fragment)",
                    null,
                    expectedSha,
                    expectedSize);
            return;
        }
        convertLeftoversToUnknown();
        // Establish the verified durable generation for runtime-integrity checks: every
        // later append re-verifies this exact size/SHA-256/prefix under the file lock.
        establishDurable(rawBytes);
        boolean carriesPayload =
                ops.values().stream().anyMatch(OpRecord::hasRecoveryPayload);
        if (carriesPayload && !restrictAccessStrict(path)) {
            // A payload-bearing journal whose effective permissions cannot be proven
            // owner-only is not reusable: fail closed instead of adopting its content
            // for payload recovery in this run.
            markDegraded("journal-access-not-owner-only", null, expectedSha, expectedSize);
            return;
        }
    }

    private boolean parseLine(String line) {
        String[] fields = line.split("\t", -1);
        if (fields.length == 0) {
            return false;
        }
        switch (fields[0]) {
            case "BEGIN" -> {
                if (fields.length != 9 && fields.length != 10) {
                    return false;
                }
                UUID opId = parseUuid(fields[1]);
                if (opId == null || ops.containsKey(opId)) {
                    return false;
                }
                if (!fields[2].matches(KIND_PATTERN)) {
                    return false;
                }
                Long generation = parseNonNegativeLong(fields[3]);
                if (generation == null) {
                    return false;
                }
                UUID escrowId = "-".equals(fields[4]) ? null : parseUuid(fields[4]);
                if (!"-".equals(fields[4]) && escrowId == null) {
                    return false;
                }
                if (!validOptionalToken(dashToNull(fields[5]))
                        || !validOptionalToken(dashToNull(fields[6]))
                        || !validOptionalToken(dashToNull(fields[7]))) {
                    return false;
                }
                if (parseNonNegativeLong(fields[8]) == null) {
                    return false;
                }
                UUID parentOpId = null;
                if (fields.length == 10) {
                    parentOpId = parseUuid(fields[9]);
                    if (parentOpId == null || !ops.containsKey(parentOpId)) {
                        return false;
                    }
                }
                ops.put(
                        opId,
                        new OpRecord(
                                opId,
                                fields[2],
                                generation,
                                escrowId,
                                nullToEmpty(dashToNull(fields[5])),
                                nullToEmpty(dashToNull(fields[6])),
                                nullToEmpty(dashToNull(fields[7])),
                                parentOpId,
                                null));
                return true;
            }
            case "TRANS" -> {
                if (fields.length != 5) {
                    return false;
                }
                UUID opId = parseUuid(fields[1]);
                if (opId == null) {
                    return false;
                }
                State target;
                try {
                    target = State.valueOf(fields[2]);
                } catch (RuntimeException ex) {
                    return false;
                }
                if (target == State.ACCEPTED) {
                    return false;
                }
                if (!"-".equals(fields[3]) && !fields[3].matches(REASON_PATTERN)) {
                    return false;
                }
                if (parseNonNegativeLong(fields[4]) == null) {
                    return false;
                }
                OpRecord rec = ops.get(opId);
                if (rec == null || !isTransitionAllowed(rec.state, target)) {
                    return false;
                }
                rec.state = target;
                rec.reasonCode = fields[3];
                return true;
            }
            case "RECOV" -> {
                // DEATH_CREATE recovery evidence: exactly one per op, attached while the op is
                // ACCEPTED/PROCESSING on disk. Legacy journals without RECOV lines parse with an
                // absent payload (see the BEGIN case); duplicates/unknown/terminal attachments
                // are corruption and degrade the whole journal (strict load).
                if (fields.length != 4 && fields.length != 5) {
                    return false;
                }
                UUID opId = parseUuid(fields[1]);
                if (opId == null) {
                    return false;
                }
                OpRecord rec = ops.get(opId);
                if (rec == null || !"DEATH_CREATE".equals(rec.kind) || rec.hasRecoveryPayload()) {
                    return false;
                }
                if (rec.state != State.ACCEPTED && rec.state != State.PROCESSING) {
                    return false;
                }
                if (!isValidRecoveryPayload(fields[2])
                        || parseNonNegativeLong(fields[3]) == null) {
                    return false;
                }
                String meta = null;
                if (fields.length == 5 && !"-".equals(fields[4])) {
                    if (!isValidRecoveryMetaToken(fields[4])) {
                        return false;
                    }
                    meta = fields[4];
                }
                rec.recoveryPayload = fields[2];
                rec.recoveryMeta = meta;
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    /**
     * Leftover ACCEPTED/PROCESSING ops become UNKNOWN in memory only (PetOperationJournal pattern,
     * P2-9) so they are never re-run and a loading instance appends nothing on behalf of a previous
     * writer. The durable last line is the hold basis re-derived on every restart; a later
     * resolution appends its TRANS directly after that line (a legal transition from the durable
     * predecessor state).
     */
    private void convertLeftoversToUnknown() {
        for (OpRecord rec : ops.values()) {
            if (rec.state == State.ACCEPTED || rec.state == State.PROCESSING) {
                rec.state = State.UNKNOWN;
                rec.reasonCode = "RESTART";
            }
        }
    }

    private void markDegraded(String reason, Throwable cause, String expectedSha, long expectedSize) {
        if (degraded) {
            return;
        }
        degraded = true;
        issue = reason;
        Path backup = expectedSha == null ? null : copyCorruptVerified(expectedSha, expectedSize);
        String fileName = path.getFileName() == null ? "death-escrow-ops.tsv" : path.getFileName().toString();
        logger.log(
                Level.SEVERE,
                "Blocking death escrow operations after incomplete operation journal load of "
                        + fileName
                        + ": "
                        + reason
                        + " records="
                        + ops.size()
                        + (backup != null
                                ? " (verified preserved copy: " + backup.getFileName() + ")"
                                : " (no verified preserved copy)")
                        + (cause != null ? " cause=" + cause.getClass().getSimpleName() : ""));
    }

    /**
     * Copies the exact source generation read at load to a new {@code .corrupt-<epochMillis>}
     * sibling without ever overwriting, then verifies size and SHA-256 of copy and source
     * <b>and</b> strict owner-only permissions on the copy. Only a byte-identical, strictly
     * owner-only copy counts as a successful preservation; anything else is deleted and
     * reported as no verified copy.
     */
    private Path copyCorruptVerified(String expectedSha, long expectedSize) {
        try {
            if (Files.isSymbolicLink(path)
                    || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            if (!sourceMatchesGeneration(expectedSha, expectedSize)) {
                return null;
            }
            long ts = System.currentTimeMillis();
            String fileName = path.getFileName().toString();
            for (int attempt = 0; attempt < 100; attempt++) {
                String suffix = attempt == 0 ? "" : "-" + attempt;
                Path backup = path.resolveSibling(fileName + ".corrupt-" + ts + suffix);
                try {
                    Files.copy(path, backup);
                } catch (FileAlreadyExistsException exists) {
                    continue;
                }
                byte[] copyBytes = Files.readAllBytes(backup);
                boolean verified =
                        !Files.isSymbolicLink(backup)
                                && Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)
                                && copyBytes.length == expectedSize
                                && sha256Hex(copyBytes).equals(expectedSha)
                                && sourceMatchesGeneration(expectedSha, expectedSize);
                if (verified && restrictAccessStrict(backup)) {
                    // The preserved copy holds the same (possibly payload-bearing) bytes
                    // under provably owner-only permissions.
                    return backup;
                }
                deleteQuietly(backup);
                logger.warning("Preserved operation journal copy failed verification for " + fileName);
                return null;
            }
            return null;
        } catch (IOException | RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to preserve corrupt operation journal copy ("
                            + ex.getClass().getSimpleName()
                            + ")");
            return null;
        }
    }

    private boolean sourceMatchesGeneration(String expectedSha, long expectedSize) throws IOException {
        byte[] current = Files.readAllBytes(path);
        return current.length == expectedSize && sha256Hex(current).equals(expectedSha);
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException | RuntimeException ignored) {
            // Best effort: a leftover copy is preferable to masking the real failure.
        }
    }

    private static boolean validOptionalToken(String value) {
        return value == null || value.isEmpty() || value.matches(TOKEN_PATTERN);
    }

    private static String tokenOrDash(String value) {
        return value == null || value.isEmpty() ? "-" : value;
    }

    private static String dashToNull(String value) {
        return "-".equals(value) ? null : value;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String stripCr(String line) {
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
    }

    private static UUID parseUuid(String raw) {
        try {
            return UUID.fromString(raw.trim());
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static Long parseNonNegativeLong(String raw) {
        try {
            long value = Long.parseLong(raw.trim());
            return value < 0L ? null : value;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
