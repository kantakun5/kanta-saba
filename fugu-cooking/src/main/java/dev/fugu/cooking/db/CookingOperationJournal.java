package dev.fugu.cooking.db;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Append-only, fsync-plus-readback operation journal for ledger-dependent irreversible
 * cooking operations (B-271 revised §8.1/§8.3).
 *
 * <p>This journal intentionally lives in a <b>separate file</b>
 * ({@code cooking-durability-ops.tsv}, first line {@code FUGUCOOKOPS1}) from the pre-existing
 * {@code cooking-durability-journal.jsonl}. The old {@link DurabilityJournal} keeps its exact
 * legacy record types so an old deployment's reader/compaction can never encounter (and thus
 * erase) operation-lifecycle lines it does not understand: the old reader simply never opens
 * this file. Operation lines are therefore never added to the legacy journal.
 *
 * <p>One parent operation ({@code opId}) owns staged child operations (quota, charge,
 * generation, delivery, refund compensation), each with its own child id, stage and fixed
 * idempotency key. States: {@code ACCEPTED} (intent) -&gt; {@code PROCESSING} (durable
 * pre-send marker) -&gt; {@code CONFIRMED}/{@code DENIED} (terminal) or {@code UNKNOWN}
 * (retained, reconciled only by authoritative evidence at the caller). {@code COMPENSATED}
 * is recorded on the parent only after a separate compensation child op is {@code CONFIRMED}
 * <b>and every related child stage of the parent is resolved</b> ({@code CONFIRMED}/
 * {@code DENIED}/{@code COMPENSATED}); while any related stage is still
 * {@code ACCEPTED}/{@code PROCESSING}/{@code UNKNOWN} (effective), the parent is never marked
 * {@code COMPENSATED} and stays retained {@code UNKNOWN}. A confirmed original stage is
 * terminal and never overwritten; {@code COMPENSATED} is only the appended aggregate result
 * on the parent and does not erase the parent's original recorded effect. A refund child carries a durable
 * {@code REFUND_PENDING} marker before its single send; confirmed-not-sent is the distinct
 * terminal {@code DENIED}/{@code REFUND_NOT_SENT}, never conflated with
 * {@code UNKNOWN}/{@code REFUND_UNKNOWN}.
 *
 * <p>Single-writer: the instance holds an exclusive {@link FileLock} on
 * {@code <file>.lock} for its lifetime; a second live instance on the same file is degraded
 * and refuses every write. Every append is flushed ({@code FlushFileBuffers}) and then read
 * back through the same real write handle and verified (exact size + SHA-256 + appended-bytes
 * tail) before memory is updated. Any corrupt line, truncated tail, bad header, invalid UTF-8,
 * read failure, identity change, flush or readback failure degrades the journal
 * ({@link #isDegraded()}), refuses all further writes, and attempts a non-overwriting verified
 * preservation copy of the original file. When an {@code UNKNOWN} marker itself cannot be
 * saved, the last durable {@code PROCESSING} record (or the read failure) remains the
 * retention basis on the next start; nothing is re-written or auto-retried by this journal.
 * A failure after the first append byte has been attempted is additionally fenced by a
 * durable pending-append boundary recorded <em>inside the permanent existence marker</em>
 * ({@code cooking-durability-ops.tsv.exists}, Dot 受付244d64ef superseding c2181385): before
 * any journal byte is written the marker's contents are rewritten in place with a
 * fixed {@code PENDING1} form (generation token or {@code -}, expected size, line length,
 * line SHA-256), forced and read back; after same-handle readback and identity/marker
 * re-verification succeed the normal form is staged in the sibling {@code .next} file
 * ({@code CREATE_NEW} + write + {@code force(true)} + exact read-back) and committed by
 * {@code Files.move(ATOMIC_MOVE, REPLACE_EXISTING)} only — the normal marker is never
 * rewritten in place, so a force/read-back failure cannot make a normal marker visible
 * while the pending boundary is lost. A successful atomic move is the commit point (no
 * later check may revoke it); any {@code .next} create/write/force/read-back/move failure
 * (including {@code AtomicMoveNotSupportedException}, with no non-atomic fallback) leaves
 * the marker pending and the {@code .next} file in place and never applies the append in
 * memory. Losing {@code .next} in a crash before the move is safe (the pending marker
 * remains), and no directory-entry durability is relied on for it (unprovable via
 * {@code FlushFileBuffers} on a directory under Windows). The append path never
 * creates/deletes the legacy {@code cooking-durability-ops.tsv.tmp} sibling, and apart
 * from the {@code .next} staging file (consumed by the atomic move) it creates/deletes no
 * file. Until the atomic move commits, the append is unconfirmed even if a
 * complete-looking tail line is present: a later start degrades as
 * {@code unconfirmed-tail}, adopts nothing, preserves the original journal, the pending
 * marker and any {@code .next} untouched, and never retries, truncates or recreates the
 * journal empty. A leftover legacy {@code .tmp} or {@code .next} sibling is likewise only
 * <em>detected</em> (never created/deleted by a later start) and fences the append the
 * same way; an {@code UNKNOWN} tri-state is {@code file-state-unknown}. This
 * same-handle-plus-pending proof is specific to this new operation journal and is not
 * generalized to the legacy {@link DurabilityJournal}.
 *
 * <p><b>Compaction is prohibited</b> for this journal: there is deliberately no
 * compact/rewrite API. Unresolved, confirmed, denied and compensated records together
 * with their fixed charge/refund keys are the non-reuse evidence for their operations,
 * and no successor representation has been proven to preserve that evidence equivalently
 * (revised §8.3), so every line is retained append-only for the life of the file.
 * {@link #close()} releases the single real journal handle (below) and the writer lock; it
 * never truncates, rewrites or deletes a line, and a restart re-reads every recorded line.
 *
 * <p>True-first-run establishment (Dot監査 4482520f, Bag と同方式): a missing journal file is
 * never by itself a clean first run. {@link #initializeDurably()} — called by
 * {@code CookingDatabase} only after it proves the true first run (no pre-existing
 * {@code cooking.db}, no recorded legacy {@code cooking-durability-journal.jsonl} history, no
 * existence marker, and no lock/tmp/corrupt sibling traces) — durably creates the header plus
 * an {@code OP_INIT} generation line ({@code force(true)} + read-back + parent-directory sync)
 * and the existence marker {@code cooking-durability-ops.tsv.exists} bound to that generation
 * token the same way. A marker present with its journal missing degrades at load
 * ({@code missing-journal}) without recreating anything. A certainly-absent marker on an
 * existing journal degrades at load without recreating the marker or adopting any content
 * (the journal is preserved unchanged through the same real handle): a current-generation
 * journal (an {@code OP_INIT} token is present) as {@code marker-missing-current}, and a
 * legacy pre-marker journal with no {@code OP_INIT} likewise as
 * {@code marker-missing-legacy} (Dot 受付65da006d — marker absence alone never backfills
 * or adopts, for either generation; only the proven true-first-run creation in
 * {@link #initializeDurably()} creates journal+INIT+marker). A present static marker with
 * a no-{@code OP_INIT} journal still binds as the legacy generation.
 * Marker/INIT binding mismatches degrade ({@code marker-altered} / {@code bad-init}).
 * At establishment (Dot 受付e0986325, superseding the former separate
 * guard/probe pair) the journal opens <b>one real read/write handle</b> on the journal file
 * itself ({@code CreateFileW} via JDK {@code java.lang.foreign}, {@code GENERIC_READ} |
 * {@code GENERIC_WRITE} with {@code FILE_SHARE_READ|FILE_SHARE_WRITE} — never
 * {@code FILE_SHARE_DELETE} — {@code OPEN_EXISTING} for an existing journal and
 * {@code CREATE_NEW} only for a proven true first run), holds it (shared arena) for the
 * instance lifetime, derives the bound file-entity identity from that very handle
 * ({@code GetFileInformationByHandle}: volume serial + file index), and performs every
 * journal read, write, flush, size check and identity re-check through that same handle
 * ({@code ReadFile} / {@code SetFilePointerEx}+{@code WriteFile} /
 * {@code FlushFileBuffers} / {@code GetFileSizeEx}). There is no separate probe handle and
 * no Java {@code FileChannel} on the journal file: the {@code .lock} writer-lock file and
 * the {@code .exists} marker remain separate files handled as before. Because DELETE is
 * not shared, the OS itself refuses rename/delete/replacement of the journal while the
 * real handle is held; in-place content changes remain possible. No path-derived identity
 * ({@code fileKey}, creation time, content, size or path) and no external command is ever
 * accepted as identity: where the real handle cannot be opened, its handle identity cannot
 * be read, the platform is not Windows, or FFM is unavailable, the journal fails closed
 * ({@code exclusive-guard-failed} at establishment, {@code identity-unbound} when the bound
 * identity cannot be proven by re-reading that same handle) and writes nothing. Once
 * established, every plain append revalidates through the held handle (exact durable size
 * + SHA-256 over the consumed prefix, header intact, marker exact, and the same handle
 * still yielding the bound identity) before the first append byte, seeks explicitly to the
 * verified end, writes and flushes, then reads back and re-verifies size/SHA-256/tail,
 * marker and same-handle identity before memory is updated (never rebasing the captured
 * identity). An identical-content replacement by a different file entity therefore cannot
 * be reached through the held handle, and generation checks plus idempotent replay
 * branches revalidate the same way instead of trusting memory, so runtime damage degrades
 * them. Runtime truncation (including a header-only fragment), same-size in-place
 * replacement, or marker damage degrades this instance with a fixed reason
 * ({@code journal-missing-runtime} / {@code journal-altered-runtime} /
 * {@code marker-missing-runtime} / {@code marker-altered-runtime} /
 * {@code journal-not-established}) and never recreates an empty header/marker: only
 * {@link #initializeDurably()} on a proven true first run creates them.
 *
 * <p>All log lines use fixed reason codes and exception type names only — never opIds, UUIDs,
 * player names, item contents, exception messages, or absolute paths.
 */
public final class CookingOperationJournal implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(CookingOperationJournal.class.getName());

    public static final String HEADER = "FUGUCOOKOPS1";
    public static final String FILE_NAME = "cooking-durability-ops.tsv";
    /** Existence marker proving the journal was established; its loss pattern detects journal deletion. */
    public static final String MARKER_FILE_NAME = FILE_NAME + ".exists";
    /**
     * Staging sibling for the atomic normal-marker restore (B-271 Dot 受付2e7a8185 P1):
     * the verified normal form is created here with {@code CREATE_NEW} and committed onto
     * {@link #MARKER_FILE_NAME} by an atomic move only. A leftover {@code .next} (crash or
     * failed restore) is unconfirmed-tail evidence and is never adopted past or deleted.
     */
    public static final String NEXT_FILE_NAME = MARKER_FILE_NAME + ".next";
    /**
     * Legacy pending-append sibling (Dot 受付c2181385; superseded by 受付244d64ef). The
     * current append path never creates or deletes this {@code .tmp} file — the pending
     * boundary now lives inside the permanent {@link #MARKER_FILE_NAME} contents — but a
     * leftover {@code .tmp} from an older build remains durable unconfirmed-tail evidence:
     * its presence (like a pending marker) must never be adopted past. The suffix
     * intentionally matches the sibling-trace name {@code CookingDatabase} already detects.
     */
    public static final String PENDING_FILE_NAME = FILE_NAME + ".tmp";
    /** Pending-form tag inside the existence marker (see class Javadoc). */
    private static final String PENDING_MARKER_TAG = "PENDING1";

    private static final String MARKER_CONTENT_PREFIX = HEADER + "-EXISTS";
    private static final String TYPE_INIT = "OP_INIT";

    // Windows real-handle constants (Dot 受付e0986325). The single journal handle is opened
    // with GENERIC_READ|GENERIC_WRITE and FILE_SHARE_READ|FILE_SHARE_WRITE -- deliberately
    // WITHOUT FILE_SHARE_DELETE -- so while it is held the OS refuses delete/rename/
    // replacement of the journal file, while the held handle itself reads and writes it.
    private static final int GENERIC_READ_ACCESS = 0x80000000;
    private static final int GENERIC_WRITE_ACCESS = 0x40000000;
    private static final int FILE_SHARE_READ_WRITE = 0x00000001 | 0x00000002;
    private static final int OPEN_EXISTING_DISPOSITION = 3;
    private static final int CREATE_NEW_DISPOSITION = 1;
    private static final int FILE_ATTRIBUTE_NORMAL_VALUE = 0x80;
    private static final int FILE_BEGIN_MOVE_METHOD = 0;
    private static final long INVALID_HANDLE_ADDRESS = -1L;
    // BY_HANDLE_FILE_INFORMATION (52 bytes): dwVolumeSerialNumber at 28,
    // nFileIndexHigh at 44, nFileIndexLow at 48 (DWORD fields after 7 DWORD-sized slots:
    // attributes 0, creation 4, access 12, write 20, volume 28, sizeHigh 32, sizeLow 36,
    // linkCount 40, indexHigh 44, indexLow 48).
    private static final long BY_HANDLE_FILE_INFORMATION_BYTES = 52L;
    private static final long VOLUME_SERIAL_OFFSET = 28L;
    private static final long FILE_INDEX_HIGH_OFFSET = 44L;
    private static final long FILE_INDEX_LOW_OFFSET = 48L;
    private static final ValueLayout.OfInt LITTLE_ENDIAN_INT =
            ValueLayout.JAVA_INT.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong LITTLE_ENDIAN_LONG =
            ValueLayout.JAVA_LONG.withOrder(ByteOrder.LITTLE_ENDIAN);

    private static final String TYPE_BEGIN = "OP_BEGIN";
    private static final String TYPE_PROCESSING = "OP_PROCESSING";
    private static final String TYPE_REFUND_PENDING = "OP_REFUND_PENDING";
    private static final String TYPE_CONFIRMED = "OP_CONFIRMED";
    private static final String TYPE_DENIED = "OP_DENIED";
    private static final String TYPE_UNKNOWN = "OP_UNKNOWN";
    private static final String TYPE_COMPENSATED = "OP_COMPENSATED";

    /** Fixed reason recorded when a refund was authoritatively confirmed never sent. */
    public static final String REASON_REFUND_NOT_SENT = "REFUND_NOT_SENT";
    /** Marker reason recorded before a refund (compensation) child op is dispatched. */
    public static final String REASON_REFUND_PENDING = "REFUND_PENDING";
    /** Reason suffix distinguishing a recorded commit-unknown refund outcome. */
    public static final String REASON_REFUND_UNKNOWN = "REFUND_UNKNOWN";
    /** Reason suffix for a definitive (explicit) refund failure: safe same-key resend. */
    public static final String REASON_REFUND_FAILED = "REFUND_FAILED";

    /** B-271 §8.1 operation states. {@code UNKNOWN} is retained until authoritative reconciliation. */
    public enum OperationStatus {
        ACCEPTED,
        PROCESSING,
        CONFIRMED,
        DENIED,
        UNKNOWN,
        COMPENSATED
    }

    /**
     * One persisted operation. {@code parentOpId} is {@code "-"} for a top-level op;
     * {@code stage} names the lifecycle stage within the parent (for a top-level op it equals
     * {@code kind}); {@code fixedKey} is the stage's fixed idempotency key ({@code "-"} when
     * not applicable). {@code compensatedBy} is {@code "-"} unless status is
     * {@code COMPENSATED}. {@code reasonCode} is {@code ""} unless the recorded/effective
     * status is {@code DENIED}/{@code UNKNOWN} or a refund is {@code REFUND_PENDING}.
     */
    public record OperationRecord(
            String opId,
            String parentOpId,
            String stage,
            String kind,
            String chargeKey,
            String refundKey,
            String fixedKey,
            String playerUuid,
            String itemKey,
            long coins,
            long createdAtMs,
            OperationStatus status,
            String reasonCode,
            String compensatedBy) {
    }

    /**
     * Real-handle seam (Dot 受付e0986325, replacing the former guard/probe pair). Production
     * opens the single Windows read/write handle on the journal file itself and derives the
     * bound identity from that handle (see {@link WindowsJournalHandle}); every journal
     * read/write/flush/identity check goes through that one handle. Tests inject a factory
     * (or a wrapping handle) that fails to open, yields no/throwing bound identity, reports
     * a different identity on same-handle re-read, or fails write/flush/read — each must
     * fail closed ({@code exclusive-guard-failed} / {@code identity-unbound} /
     * {@code append-failed} / readback-mismatch) with zero claimed appends. No
     * path-derived identity and no external command is ever consulted, and there is no
     * separate probe handle.
     */
    interface HandleFactory {
        /** Opens the existing journal through its one real handle ({@code OPEN_EXISTING}). */
        JournalHandle openExisting(Path path) throws IOException;

        /** Creates a proven-first-run journal through its one real handle ({@code CREATE_NEW}). */
        JournalHandle createNew(Path path) throws IOException;
    }

    /**
     * The single live real handle bound to one opened journal file entity. The bound
     * identity is captured from this handle itself at establishment and is never
     * re-acquired by path; later checks re-read this same handle. All journal content
     * reads and writes go through this handle (production: {@code ReadFile} /
     * {@code SetFilePointerEx}+{@code WriteFile} / {@code FlushFileBuffers} /
     * {@code GetFileSizeEx}), never through a Java channel or a separate probe.
     */
    interface JournalHandle extends AutoCloseable {
        /** Identity derived from this handle at establishment (never from the path). */
        Object boundIdentity();

        /** Identity re-read from this same handle (handle-bound, not path-found). */
        Object currentIdentity() throws IOException;

        /** Current size through this handle ({@code GetFileSizeEx}). */
        long size() throws IOException;

        /** Whole journal content read through this handle from offset 0. */
        byte[] readAll() throws IOException;

        /** Writes all bytes at {@code offset} through this handle (explicit seek + write loop). */
        void writeAt(long offset, byte[] bytes) throws IOException;

        /** Durable flush through this handle ({@code FlushFileBuffers}). */
        void flush() throws IOException;

        /** Releases this handle ({@code CloseHandle}) and its arena; never throws. */
        @Override
        void close();
    }

    /**
     * Strict tri-state file existence (Dot 受付244d64ef): {@code ABSENT} is certain only
     * when the lookup proved no such file ({@link NoSuchFileException}); {@code PRESENT}
     * when the attributes were read; {@code UNKNOWN} for every permission/I/O failure —
     * an unknown state is never decided into present or absent, and every caller fails
     * closed ({@code file-state-unknown}) instead of backfilling, creating or adopting.
     */
    enum FileState {
        ABSENT,
        PRESENT,
        UNKNOWN
    }

    /**
     * Tri-state existence lookup seam. Production reads {@link BasicFileAttributes} without
     * following links ({@link NoSuchFileException} alone proves absence, so even a dangling
     * symlink counts as present); any other {@link IOException} or security failure is
     * {@code UNKNOWN}. Tests inject {@code UNKNOWN} per path to prove no write, backfill or
     * initialization happens without certain absence.
     */
    interface FileStateLookup {
        FileState lookup(Path path);
    }

    /** Production tri-state lookup; package-visible so tests can wrap it. */
    static final FileStateLookup DEFAULT_FILE_STATE_LOOKUP = path -> {
        try {
            Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return FileState.PRESENT;
        } catch (NoSuchFileException ex) {
            return FileState.ABSENT;
        } catch (IOException | RuntimeException ex) {
            return FileState.UNKNOWN;
        }
    };

    /**
     * Pending-marker rewrite store seam (Dot 受付244d64ef, replacing the former c2181385
     * create/delete pending store). Production rewrites the <em>existing permanent</em>
     * existence marker in place ({@code WRITE} + {@code TRUNCATE_EXISTING}, never
     * {@code CREATE}/{@code DELETE}) to the pending form only, forces it and reads it
     * back exactly, before the journal append starts. The normal form is never restored
     * through this seam (see {@link NormalMarkerRestoreStore}): an in-place normal
     * rewrite whose force/read-back failed could make a complete normal marker visible
     * while the pending boundary is no longer guaranteed to remain (Dot 受付2e7a8185 P1).
     * Tests inject write/force/readback failures for the pending rewrite; each must
     * degrade without writing any journal byte.
     */
    interface MarkerRewriteStore {
        /** Rewrites the existing marker file in place to the pending form, forces and verifies it. */
        void rewrite(Path markerFile, byte[] content) throws IOException;
    }

    /** Production pending-marker rewrite store; package-visible so tests can wrap it. */
    static final MarkerRewriteStore DEFAULT_MARKER_REWRITE_STORE = (markerFile, content) -> {
        // Existing permanent marker only: no CREATE (a missing marker fails here, never
        // recreates) and no DELETE, so no directory create/delete durability is involved.
        // The marker is a separate file (not the journal handle): force it directly.
        try (FileChannel channel = FileChannel.open(markerFile,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            writeFully(channel, content);
            channel.force(true);
        }
        if (!Files.isRegularFile(markerFile) || Files.isSymbolicLink(markerFile)
                || !Arrays.equals(content, Files.readAllBytes(markerFile))) {
            throw new IOException("marker rewrite unverified");
        }
    };

    /**
     * Atomic normal-marker restore seam (Dot 受付2e7a8185 P1). Production stages the
     * normal form in the sibling {@code .next} file ({@code CREATE_NEW} + write +
     * {@code force(true)} + exact read-back) and commits it onto the marker with
     * {@code Files.move(ATOMIC_MOVE, REPLACE_EXISTING)} only — no in-place rewrite and no
     * non-atomic fallback ({@code AtomicMoveNotSupportedException} propagates as a
     * failure). A successful return is the commit point: the caller applies the append
     * in memory without any further verification that could revoke it. On any failure
     * the {@code .next} file is left in place (never deleted) and the caller degrades
     * with the marker still in pending form. Tests inject create/write/force/read-back
     * and move failures (including atomic-move-unsupported) through this seam.
     */
    interface NormalMarkerRestoreStore {
        /** Stages, verifies and atomically commits the normal marker form; move success commits. */
        void restore(Path markerFile, Path nextFile, byte[] content) throws IOException;
    }

    /** Production atomic normal-marker restore store; package-visible so tests can wrap it. */
    static final NormalMarkerRestoreStore DEFAULT_NORMAL_MARKER_RESTORE_STORE =
            (markerFile, nextFile, content) -> {
                if (Files.isSymbolicLink(nextFile)) {
                    throw new IOException("next marker unverified");
                }
                // CREATE_NEW only: an existing/unknown/symlink .next fails here and is
                // left untouched. No directory sync is relied on: losing .next in a
                // crash before the move still leaves the pending marker behind.
                try (FileChannel channel = FileChannel.open(nextFile,
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    writeFully(channel, content);
                    channel.force(true);
                }
                if (!Files.isRegularFile(nextFile) || Files.isSymbolicLink(nextFile)
                        || !Arrays.equals(content, Files.readAllBytes(nextFile))) {
                    throw new IOException("next marker unverified");
                }
                // Commit point. Atomic move only; AtomicMoveNotSupportedException (and
                // any other move failure) propagates with .next left in place.
                Files.move(nextFile, markerFile,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            };

    /** Production factory; package-visible so tests can wrap the real handle. */
    static final HandleFactory DEFAULT_HANDLE_FACTORY = new HandleFactory() {
        @Override
        public JournalHandle openExisting(Path path) throws IOException {
            return WindowsJournalHandle.open(path, OPEN_EXISTING_DISPOSITION);
        }

        @Override
        public JournalHandle createNew(Path path) throws IOException {
            return WindowsJournalHandle.open(path, CREATE_NEW_DISPOSITION);
        }
    };

    /** Deterministic child op id for one stage of a parent operation. */
    public static String stageOpId(String parentOpId, String stage) {
        return UUID.nameUUIDFromBytes(
                ("fugu-cooking-op:" + (parentOpId == null ? "" : parentOpId)
                        + ":" + (stage == null ? "" : stage))
                        .getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** Deterministic compensation (refund) child op id for one fixed refund key. */
    public static String refundCompensationOpId(String refundKey) {
        return UUID.nameUUIDFromBytes(
                ("fugu-cooking-refund-op:" + (refundKey == null ? "" : refundKey))
                        .getBytes(StandardCharsets.UTF_8)).toString();
    }

    private final Path file;
    private final Path markerFile;
    private final Path nextFile;
    private final Path pendingFile;
    private final HandleFactory handleFactory;
    private final MarkerRewriteStore markerStore;
    private final NormalMarkerRestoreStore normalMarkerRestoreStore;
    private final FileStateLookup fileStateLookup;
    private final Map<String, OperationRecord> operations = new LinkedHashMap<>();
    /** Ops this instance itself moved to PROCESSING (or resumed); absence after load = prior process. */
    private final Set<String> sessionProcessingOps = new java.util.HashSet<>();
    private FileChannel lockChannel;
    private FileLock lock;
    private boolean degraded;
    private String issue;
    private boolean closed;
    private long expectedSize;
    /**
     * Live single real journal handle, opened at establishment and held until
     * {@link #close()}; it performs every journal read/write/flush/size/identity check.
     */
    private JournalHandle journalHandle;
    /**
     * Handle-bound file-entity identity derived from {@link #journalHandle}'s own handle at
     * establishment (load / durable initialization / pristine adoption). It is never
     * re-acquired from the path: later checks re-read that same handle and compare against
     * this captured value (no separate probe exists). {@code null} until the handle is
     * established; a missing/unprovable binding degrades as {@code identity-unbound}
     * (fail-closed) — creation time, content, size and path are never identity substitutes
     * (Dot 受付e0986325).
     */
    private Object expectedIdentity;
    private boolean expectedExists;
    private MessageDigest consumedDigest = newSha256Digest();
    private boolean fileExistedAtLoad;
    private boolean markerExistedAtLoad;
    private boolean pendingExistedAtLoad;
    private boolean nextExistedAtLoad;
    /**
     * Established = a valid journal was loaded at startup (its marker present and bound),
     * or {@link #initializeDurably} durably created it on a proven true first run. A
     * certainly-absent marker on an existing journal never establishes here (load degrades
     * instead; see class Javadoc). Plain appends refuse (and degrade) while unestablished
     * and never create header/marker.
     */
    private boolean established;
    /** Generation token from the {@code OP_INIT} line ({@code null} for pre-marker legacy journals). */
    private String initToken;

    public CookingOperationJournal(Path file) {
        this(file, DEFAULT_HANDLE_FACTORY);
    }

    /**
     * Test seam constructor: injects the real-handle factory (see {@link HandleFactory}).
     * The former {@code Fsync}/guard constructors are gone: flush, write and readback
     * failures are now injected through the handle itself.
     */
    CookingOperationJournal(Path file, HandleFactory handleFactory) {
        this(file, handleFactory, DEFAULT_MARKER_REWRITE_STORE, DEFAULT_FILE_STATE_LOOKUP);
    }

    /**
     * Test seam constructor: additionally injects the pending marker-rewrite store (see
     * {@link MarkerRewriteStore}) and the tri-state file-state lookup (see
     * {@link FileStateLookup}) so pending-write failures and {@code UNKNOWN} existence
     * states can be injected deterministically around an otherwise real append. The
     * normal-marker restore uses the production atomic store.
     */
    CookingOperationJournal(Path file, HandleFactory handleFactory,
            MarkerRewriteStore markerStore, FileStateLookup fileStateLookup) {
        this(file, handleFactory, markerStore, DEFAULT_NORMAL_MARKER_RESTORE_STORE,
                fileStateLookup);
    }

    /**
     * Test seam constructor: additionally injects the atomic normal-marker restore
     * store (see {@link NormalMarkerRestoreStore}) so {@code .next} create/force/
     * read-back and atomic-move failures can be injected deterministically around an
     * otherwise real append.
     */
    CookingOperationJournal(Path file, HandleFactory handleFactory,
            MarkerRewriteStore markerStore, NormalMarkerRestoreStore normalMarkerRestoreStore,
            FileStateLookup fileStateLookup) {
        this.file = Objects.requireNonNull(file, "file").toAbsolutePath();
        this.markerFile = this.file.resolveSibling(MARKER_FILE_NAME);
        this.nextFile = this.file.resolveSibling(NEXT_FILE_NAME);
        this.pendingFile = this.file.resolveSibling(PENDING_FILE_NAME);
        this.handleFactory = handleFactory == null ? DEFAULT_HANDLE_FACTORY : handleFactory;
        this.markerStore = markerStore == null ? DEFAULT_MARKER_REWRITE_STORE : markerStore;
        this.normalMarkerRestoreStore = normalMarkerRestoreStore == null
                ? DEFAULT_NORMAL_MARKER_RESTORE_STORE : normalMarkerRestoreStore;
        this.fileStateLookup = fileStateLookup == null ? DEFAULT_FILE_STATE_LOOKUP : fileStateLookup;
        try {
            Path parent = this.file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException | RuntimeException ex) {
            degradeLocked("create-failed", false);
            return;
        }
        if (!acquireWriterLock()) {
            return;
        }
        load();
    }

    public synchronized Path journalPath() {
        return file;
    }

    /** True when this journal refuses every write (corrupt/read/identity/fsync/readback/writer conflict). */
    public synchronized boolean isDegraded() {
        return degraded;
    }

    /** Alias matching the §8.1 vocabulary ({@code opsDegraded}). */
    public synchronized boolean isOpsDegraded() {
        return degraded;
    }

    /** Fixed reason code (safe to log), or {@code null} when the journal is healthy. */
    public synchronized String issue() {
        return issue;
    }

    /** Whether the journal file existed when this instance loaded (startup-gate evidence). */
    public synchronized boolean fileExistedAtLoad() {
        return fileExistedAtLoad;
    }

    /** Whether the existence marker was present at load (the journal had been established). */
    public synchronized boolean markerExistedAtLoad() {
        return markerExistedAtLoad;
    }

    /** Whether a valid journal was loaded, or durably created by {@link #initializeDurably}. */
    public synchronized boolean isEstablished() {
        return established;
    }

    /** Existence-marker path ({@code cooking-durability-ops.tsv.exists} next to the journal). */
    public synchronized Path markerPath() {
        return markerFile;
    }

    /**
     * Legacy pending sibling path ({@code cooking-durability-ops.tsv.tmp} next to the
     * journal). Current appends never create it; it is only detected as unconfirmed-tail
     * evidence (the live pending boundary is the marker contents, see class Javadoc).
     */
    public synchronized Path pendingPath() {
        return pendingFile;
    }

    /** Whether a legacy {@code .tmp} pending sibling was certainly present at load. */
    public synchronized boolean pendingExistedAtLoad() {
        return pendingExistedAtLoad;
    }

    /**
     * Atomic-restore staging path ({@code cooking-durability-ops.tsv.exists.next} next
     * to the journal). It exists only transiently inside a verified append's restore;
     * a leftover at load is unconfirmed-tail evidence and is never deleted by this
     * journal.
     */
    public synchronized Path nextPath() {
        return nextFile;
    }

    /** Whether a {@code .next} staging sibling was certainly present at load. */
    public synchronized boolean nextExistedAtLoad() {
        return nextExistedAtLoad;
    }

    /** Degrades this journal with a fixed reason code (startup-gate evidence mismatches). */
    public synchronized void degradeWithReason(String reason) {
        degradeLocked(reason, false);
    }

    /**
     * Durably creates header + {@code OP_INIT} generation line plus the bound existence marker
     * (Dot監査 4482520f). {@code CookingDatabase} calls this only for a proven true first run
     * (no pre-existing DB, no legacy-journal records, no marker, no sibling traces); either
     * both files are durable (single real handle created with {@code CREATE_NEW}, header+INIT
     * written and flushed through it, read-back verified through it, parent directory synced
     * best-effort) or this journal degrades and no operation is ever accepted on a
     * half-created journal. An already-established journal is only revalidated (never
     * healed); a journal that appeared after load is adopted only when exactly pristine
     * (header-only, or header+INIT only). This is the <em>only</em> path that creates
     * header/INIT/marker.
     */
    public synchronized boolean initializeDurably() {
        if (degraded || closed) {
            return false;
        }
        if (established) {
            String failure = runtimeIntegrityFailureLocked();
            if (failure != null) {
                LOGGER.log(Level.WARNING, "Cooking operation journal initialization refused; "
                        + "established journal or marker altered (" + failure
                        + "); operation writes refused");
                degradeLocked(failure, !failure.startsWith("marker-"));
                return false;
            }
            return true;
        }
        // Dot 受付244d64ef: strict tri-state existence for journal/marker/legacy .tmp.
        // Dot 受付2e7a8185 P1: the .next staging sibling is fenced exactly the same way.
        // UNKNOWN (permission/I/O cannot prove the state) degrades as file-state-unknown
        // and is never decided into absent: no creation, adoption or backfill proceeds
        // unless absence is certain. A leftover .tmp or .next proves a prior append may
        // have started writing and was never confirmed, so it fences creation exactly
        // like a pending marker (the established branch above reaches the same refusals
        // through runtimeIntegrityFailureLocked(), and
        // adoptPristineHeaderOnlyLocked() rechecks before any adoption).
        FileState journalState = lookupStateLocked(file);
        FileState markerState = lookupStateLocked(markerFile);
        FileState tmpState = lookupStateLocked(pendingFile);
        FileState nextState = lookupNextStateLocked();
        if (journalState == FileState.UNKNOWN || markerState == FileState.UNKNOWN
                || tmpState == FileState.UNKNOWN || nextState == FileState.UNKNOWN) {
            LOGGER.log(Level.WARNING, "Cooking operation journal initialization refused; "
                    + "file state unknown (file-state-unknown); operation writes refused");
            degradeLocked("file-state-unknown",
                    tryEstablishHandleForPreserveLocked(journalState));
            return false;
        }
        if (tmpState == FileState.PRESENT) {
            LOGGER.log(Level.WARNING, "Cooking operation journal initialization refused; "
                    + "legacy pending append boundary present (unconfirmed-tail); "
                    + "operation writes refused");
            degradeLocked("unconfirmed-tail",
                    tryEstablishHandleForPreserveLocked(journalState));
            return false;
        }
        if (nextState == FileState.PRESENT) {
            LOGGER.log(Level.WARNING, "Cooking operation journal initialization refused; "
                    + "next-marker staging boundary present (unconfirmed-tail); "
                    + "operation writes refused");
            degradeLocked("unconfirmed-tail",
                    tryEstablishHandleForPreserveLocked(journalState));
            return false;
        }
        if (journalState == FileState.PRESENT || markerState == FileState.PRESENT) {
            // Adoption re-checks tri-state via lookup and fences a pending marker before verifying
            // pristine content; the adoption marker path itself is verification-only (Dot
            // 受付f9492460: verifyMarkerLocked() -- no CREATE_NEW, no backfill).
            return adoptPristineHeaderOnlyLocked();
        }
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Failed to initialize cooking operation journal ("
                    + ex.getClass().getSimpleName()
                    + "); operation journal degraded, operation writes refused");
            degradeLocked("first-init-failed", false);
            return false;
        }
        // Dot 受付e0986325: the proven-first-run creation IS the single real handle
        // (CREATE_NEW) -- identity, write, flush and read-back all go through it, and a
        // handle that cannot be opened (incl. non-Windows / FFM unavailable) or whose
        // identity cannot be read fails closed before anything is written or marked.
        // The pre-existing writer-lock (.lock) file is a separate file and is not this.
        String token = UUID.randomUUID().toString();
        byte[] headerBytes = (HEADER + "\n").getBytes(StandardCharsets.UTF_8);
        byte[] initBytes = (TYPE_INIT + "\t" + token + "\n").getBytes(StandardCharsets.UTF_8);
        byte[] createdBytes = new byte[headerBytes.length + initBytes.length];
        System.arraycopy(headerBytes, 0, createdBytes, 0, headerBytes.length);
        System.arraycopy(initBytes, 0, createdBytes, headerBytes.length, initBytes.length);
        JournalHandle createdHandle;
        try {
            createdHandle = handleFactory.createNew(file);
        } catch (IOException | RuntimeException | LinkageError ex) {
            LOGGER.log(Level.WARNING, "Cooking operation journal real handle unavailable ("
                    + ex.getClass().getSimpleName()
                    + "); operation writes refused (exclusive-guard-failed)");
            degradeLocked("exclusive-guard-failed", false);
            return false;
        }
        if (!bindJournalHandleLocked(createdHandle)) {
            degradeLocked("exclusive-guard-failed", false);
            return false;
        }
        try {
            journalHandle.writeAt(0L, createdBytes);
            journalHandle.flush();
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Failed to initialize cooking operation journal ("
                    + ex.getClass().getSimpleName()
                    + "); operation journal degraded, operation writes refused");
            degradeLocked("first-init-failed", false);
            return false;
        }
        syncParentDirectoryBestEffort();
        byte[] created;
        try {
            created = journalHandle.readAll();
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Failed to initialize cooking operation journal ("
                    + ex.getClass().getSimpleName()
                    + "); operation journal degraded, operation writes refused");
            degradeLocked("first-init-failed", false);
            return false;
        }
        if (!Arrays.equals(created, createdBytes)) {
            degradeLocked("readback-failed", true);
            return false;
        }
        initToken = token;
        expectedSize = created.length;
        expectedExists = true;
        consumedDigest = newSha256Digest();
        consumedDigest.update(created);
        fileExistedAtLoad = true;
        // Dot 受付f9492460: this instance just created the journal itself on the proven
        // true-first-run branch, so this is the sole CREATE_NEW marker creation path.
        if (!createMarkerLocked()) {
            degradeLocked("marker-init-failed", false);
            return false;
        }
        established = true;
        return true;
    }

    /**
     * Current generation token: {@code 1} only while the verified file generation is intact,
     * {@code -1} once degraded/closed or not yet established. For an established journal this
     * revalidates the on-disk file (handle-bound identity/size/SHA-256/header/marker) on
     * every call and degrades this instance on failure, so runtime alteration cannot keep a
     * stale {@code 1} alive. Callers capture it before a send and re-check it immediately
     * before the actual handover; a mismatch means the generation expired.
     */
    public synchronized long generation() {
        if (degraded || closed || !established) {
            return -1L;
        }
        return verifyEstablishedRuntimeLocked() ? 1L : -1L;
    }

    public synchronized boolean isGenerationCurrent(long generation) {
        return generation == 1L && generation() == 1L;
    }

    /**
     * Fsyncs the {@code OP_BEGIN} intent line (state ACCEPTED) before any external side
     * effect. Re-beginning the same opId with an identical payload is an idempotent replay;
     * a conflicting payload is refused. Memory changes only after fsync + readback succeed.
     */
    public synchronized boolean beginOperation(
            String opId, String kind, String chargeKey, String refundKey, String playerUuid,
            String itemKey, long coins, long createdAtMs) {
        return beginOperation(opId, "-", kind, kind, chargeKey, refundKey, "-",
                playerUuid, itemKey, coins, createdAtMs);
    }

    /** Staged-child BEGIN: explicit parent, stage and fixed key (all durable in the line). */
    public synchronized boolean beginOperation(
            String opId, String parentOpId, String stage, String kind,
            String chargeKey, String refundKey, String fixedKey,
            String playerUuid, String itemKey, long coins, long createdAtMs) {
        if (!isValidOpId(opId) || !isValidParentField(parentOpId)
                || !isValidKindToken(stage) || !isValidKindToken(kind)
                || !isValidOptionalKey(chargeKey) || !isValidOptionalKey(refundKey)
                || !isValidOptionalKey(fixedKey)
                || !isValidPlayerField(playerUuid) || !isValidOptionalKey(itemKey)
                || coins < 0L || createdAtMs < 0L) {
            LOGGER.log(Level.WARNING, "Refusing to begin operation with invalid fields");
            return false;
        }
        if (degraded || closed) {
            return false;
        }
        OperationRecord existing = operations.get(opId);
        if (existing != null) {
            boolean samePayload = existing.parentOpId().equals(parentOpId)
                    && existing.stage().equals(stage)
                    && existing.kind().equals(kind)
                    && existing.chargeKey().equals(chargeKey)
                    && existing.refundKey().equals(refundKey)
                    && existing.fixedKey().equals(fixedKey)
                    && existing.playerUuid().equals(playerUuid)
                    && existing.itemKey().equals(itemKey)
                    && existing.coins() == coins
                    && existing.createdAtMs() == createdAtMs;
            if (!samePayload) {
                LOGGER.log(Level.WARNING, "Refusing to begin operation conflicting with an "
                        + "already persisted operation");
                return false;
            }
            // Replay claims durable state, so it must revalidate the established file
            // (identity/size/SHA-256/header/marker) instead of trusting memory after
            // runtime deletion or replacement. Same for every no-append replay branch.
            return verifyEstablishedRuntimeLocked();
        }
        String line = String.join("\t",
                TYPE_BEGIN, escape(opId), escape(parentOpId), stage, kind,
                escape(chargeKey), escape(refundKey), escape(fixedKey),
                escape(playerUuid), escape(itemKey), String.valueOf(coins),
                String.valueOf(createdAtMs));
        OperationRecord created = new OperationRecord(opId, parentOpId, stage, kind,
                chargeKey, refundKey, fixedKey, playerUuid, itemKey, coins, createdAtMs,
                OperationStatus.ACCEPTED, "", "-");
        return appendAndApply(line, created);
    }

    /**
     * Fsyncs {@code OP_PROCESSING} immediately before the external side effect. A stored
     * PROCESSING record from a previous process may be resumed without a duplicate line.
     * Recorded UNKNOWN resumes only for a definitive refund failure
     * ({@code REFUND_FAILED}: the ledger explicitly rejected, so a same-key resend is the
     * documented retry); recorded {@code REFUND_UNKNOWN} never re-enters PROCESSING.
     */
    public synchronized boolean markOperationProcessing(String opId) {
        if (opId == null || opId.isBlank() || degraded || closed) {
            return false;
        }
        OperationRecord existing = operations.get(opId);
        if (existing == null) {
            return false;
        }
        if (existing.status() == OperationStatus.PROCESSING) {
            if (!verifyEstablishedRuntimeLocked()) {
                return false;
            }
            sessionProcessingOps.add(opId);
            return true;
        }
        boolean definitiveRefundRetry = existing.status() == OperationStatus.UNKNOWN
                && REASON_REFUND_FAILED.equals(existing.reasonCode());
        if (existing.status() != OperationStatus.ACCEPTED && !definitiveRefundRetry) {
            return false;
        }
        if (!appendAndApply(TYPE_PROCESSING + "\t" + escape(opId),
                withStatus(existing, OperationStatus.PROCESSING, ""))) {
            return false;
        }
        sessionProcessingOps.add(opId);
        return true;
    }

    /**
     * Fsyncs {@code OP_REFUND_PENDING} before the single refund send: the refund is intended
     * under its fixed key but not yet sent. Distinct from both confirmed-not-sent
     * ({@code DENIED}/{@code REFUND_NOT_SENT}) and commit-unknown
     * ({@code UNKNOWN}/{@code REFUND_UNKNOWN}); after a restart it reads effective UNKNOWN
     * with reason {@code REFUND_PENDING} and must be reconciled by the fixed key, never
     * blindly re-sent.
     */
    public synchronized boolean markRefundPending(String opId) {
        if (opId == null || opId.isBlank() || degraded || closed) {
            return false;
        }
        OperationRecord existing = operations.get(opId);
        if (existing == null || existing.status() != OperationStatus.PROCESSING) {
            return false;
        }
        if (REASON_REFUND_PENDING.equals(existing.reasonCode())
                && sessionProcessingOps.contains(opId)) {
            return verifyEstablishedRuntimeLocked();
        }
        return appendAndApply(TYPE_REFUND_PENDING + "\t" + escape(opId),
                withStatus(existing, OperationStatus.PROCESSING, REASON_REFUND_PENDING));
    }

    /**
     * Fsyncs {@code OP_CONFIRMED}. Allowed from ACCEPTED/PROCESSING and from recorded UNKNOWN
     * (authoritative reconciliation only, decided by the caller). Already-confirmed (or
     * compensated) returns {@code true} without rewriting; DENIED never regresses.
     */
    public synchronized boolean markOperationConfirmed(String opId) {
        if (opId == null || opId.isBlank() || degraded || closed) {
            return false;
        }
        OperationRecord existing = operations.get(opId);
        if (existing == null || existing.status() == OperationStatus.DENIED) {
            return false;
        }
        if (existing.status() == OperationStatus.CONFIRMED
                || existing.status() == OperationStatus.COMPENSATED) {
            return verifyEstablishedRuntimeLocked();
        }
        if (!appendAndApply(TYPE_CONFIRMED + "\t" + escape(opId),
                withStatus(existing, OperationStatus.CONFIRMED, ""))) {
            return false;
        }
        sessionProcessingOps.remove(opId);
        return true;
    }

    /**
     * Fsyncs {@code OP_DENIED} for a failure confirmed to have had no external side effect.
     * Terminal and immutable; an already-denied op only replays {@code true} for the
     * identical reason code.
     */
    public synchronized boolean markOperationDenied(String opId, String reasonCode) {
        if (opId == null || opId.isBlank() || !isValidReasonCode(reasonCode)
                || degraded || closed) {
            return false;
        }
        OperationRecord existing = operations.get(opId);
        if (existing == null || existing.status() == OperationStatus.CONFIRMED
                || existing.status() == OperationStatus.COMPENSATED) {
            return false;
        }
        if (existing.status() == OperationStatus.DENIED) {
            return existing.reasonCode().equals(reasonCode)
                    && verifyEstablishedRuntimeLocked();
        }
        if (!appendAndApply(TYPE_DENIED + "\t" + escape(opId) + "\t" + reasonCode,
                withStatus(existing, OperationStatus.DENIED, reasonCode))) {
            return false;
        }
        sessionProcessingOps.remove(opId);
        return true;
    }

    /**
     * Refund-specific confirmed-not-sent marker: {@code DENIED}/{@code REFUND_NOT_SENT}.
     * Callable only when the caller holds authoritative proof the send never happened
     * (e.g. a pre-send gate refused it). This is the sole refund outcome that makes a
     * compensation child eligible; it is never inferred from absence or UNKNOWN.
     */
    public synchronized boolean markRefundNotSentConfirmed(String opId) {
        return markOperationDenied(opId, REASON_REFUND_NOT_SENT);
    }

    /** True only for the distinct confirmed-not-sent refund outcome (never UNKNOWN/pending). */
    public synchronized boolean isRefundConfirmedNotSent(String opId) {
        OperationRecord record = opId == null ? null : operations.get(opId);
        return record != null && record.status() == OperationStatus.DENIED
                && REASON_REFUND_NOT_SENT.equals(record.reasonCode());
    }

    /** True only when the durable {@code REFUND_PENDING} marker was recorded for the op. */
    public synchronized boolean isRefundPendingRecorded(String opId) {
        OperationRecord record = opId == null ? null : operations.get(opId);
        return record != null && record.status() == OperationStatus.PROCESSING
                && REASON_REFUND_PENDING.equals(record.reasonCode());
    }

    /**
     * Fsyncs {@code OP_UNKNOWN} when the external outcome cannot be confirmed. Not a
     * resolution marker; the op stays retained until the caller reconciles it from an
     * authoritative source. If this append itself cannot be saved, the journal degrades and
     * the last durable PROCESSING record remains the retention basis (never re-written here).
     */
    public synchronized boolean markOperationUnknown(String opId, String reasonCode) {
        if (opId == null || opId.isBlank() || !isValidReasonCode(reasonCode)
                || degraded || closed) {
            return false;
        }
        OperationRecord existing = operations.get(opId);
        if (existing == null || existing.status() == OperationStatus.CONFIRMED
                || existing.status() == OperationStatus.DENIED
                || existing.status() == OperationStatus.COMPENSATED) {
            return false;
        }
        if (existing.status() == OperationStatus.UNKNOWN) {
            return verifyEstablishedRuntimeLocked();
        }
        if (!appendAndApply(TYPE_UNKNOWN + "\t" + escape(opId) + "\t" + reasonCode,
                withStatus(existing, OperationStatus.UNKNOWN, reasonCode))) {
            return false;
        }
        sessionProcessingOps.remove(opId);
        return true;
    }

    /**
     * Records {@code COMPENSATED} on the parent, only after the separate compensation child
     * op is itself {@code CONFIRMED} and names this parent <b>and every related child stage
     * of the parent is resolved</b> (effective {@code CONFIRMED}/{@code DENIED}/
     * {@code COMPENSATED}). While any related stage is still {@code ACCEPTED}/
     * {@code PROCESSING}/{@code UNKNOWN} (effective), this refuses without writing anything:
     * the parent stays retained {@code UNKNOWN} until the stage is authoritatively resolved
     * and this is retried. A {@code CONFIRMED} parent (an original confirmed stage) is never
     * overwritten. The parent's original recorded effect is not erased (its charge/delivery
     * fields stay); only the aggregate result is marked.
     */
    public synchronized boolean markCompensated(String parentOpId, String compensationOpId) {
        if (parentOpId == null || parentOpId.isBlank()
                || compensationOpId == null || compensationOpId.isBlank()
                || degraded || closed) {
            return false;
        }
        OperationRecord parent = operations.get(parentOpId);
        OperationRecord compensation = operations.get(compensationOpId);
        if (parent == null || compensation == null) {
            return false;
        }
        if (parent.status() == OperationStatus.COMPENSATED) {
            return compensationOpId.equals(parent.compensatedBy())
                    && verifyEstablishedRuntimeLocked();
        }
        if (parent.status() == OperationStatus.CONFIRMED
                || parent.status() == OperationStatus.DENIED) {
            return false;
        }
        if (compensation.status() != OperationStatus.CONFIRMED
                || !parentOpId.equals(compensation.parentOpId())) {
            LOGGER.log(Level.WARNING, "Refusing to record COMPENSATED without a confirmed "
                    + "compensation child op naming the parent");
            return false;
        }
        // §8.1 revised: reconcile ALL related stages of the parent before showing the
        // aggregate COMPENSATED result. The compensation child itself is CONFIRMED above,
        // so it counts as resolved; any other child still ACCEPTED/PROCESSING/UNKNOWN
        // (effective, e.g. a PROCESSING stage loaded after a restart reads UNKNOWN) holds
        // the parent UNKNOWN — nothing is appended and the parent is left untouched.
        for (OperationRecord record : operations.values()) {
            if (!parentOpId.equals(record.parentOpId())) {
                continue;
            }
            OperationStatus effective = effectiveStatusLocked(record);
            if (effective == OperationStatus.ACCEPTED
                    || effective == OperationStatus.PROCESSING
                    || effective == OperationStatus.UNKNOWN) {
                LOGGER.log(Level.WARNING, "Refusing to record COMPENSATED while a related "
                        + "stage remains unresolved; parent retained UNKNOWN");
                return false;
            }
        }
        OperationRecord updated = new OperationRecord(parent.opId(), parent.parentOpId(),
                parent.stage(), parent.kind(), parent.chargeKey(), parent.refundKey(),
                parent.fixedKey(), parent.playerUuid(), parent.itemKey(), parent.coins(),
                parent.createdAtMs(), OperationStatus.COMPENSATED, "", compensationOpId);
        return appendAndApply(
                TYPE_COMPENSATED + "\t" + escape(parentOpId) + "\t" + escape(compensationOpId),
                updated);
    }

    /** Effective operation state (loaded PROCESSING and degraded-generation ops read as UNKNOWN). */
    public synchronized Optional<OperationRecord> readOperation(String opId) {
        if (opId == null) {
            return Optional.empty();
        }
        OperationRecord record = operations.get(opId);
        return record == null ? Optional.empty() : Optional.of(effectiveRecordLocked(record));
    }

    /** Recorded (not restart-normalized) operation state, for retention-basis checks. */
    public synchronized Optional<OperationRecord> readRecordedOperation(String opId) {
        if (opId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(operations.get(opId));
    }

    /** All persisted operations with effective statuses, in BEGIN order. */
    public synchronized List<OperationRecord> readOperations() {
        List<OperationRecord> out = new ArrayList<>(operations.size());
        for (OperationRecord record : operations.values()) {
            out.add(effectiveRecordLocked(record));
        }
        return List.copyOf(out);
    }

    /** Operations carrying the given fixed charge idempotency key (effective statuses). */
    public synchronized List<OperationRecord> findOperationsByChargeKey(String chargeKey) {
        if (chargeKey == null || "-".equals(chargeKey)) {
            return List.of();
        }
        List<OperationRecord> out = new ArrayList<>();
        for (OperationRecord record : operations.values()) {
            if (chargeKey.equals(record.chargeKey())) {
                out.add(effectiveRecordLocked(record));
            }
        }
        return List.copyOf(out);
    }

    /** Operations carrying the given fixed refund idempotency key (effective statuses). */
    public synchronized List<OperationRecord> findOperationsByRefundKey(String refundKey) {
        if (refundKey == null || "-".equals(refundKey)) {
            return List.of();
        }
        List<OperationRecord> out = new ArrayList<>();
        for (OperationRecord record : operations.values()) {
            if (refundKey.equals(record.refundKey())
                    || refundKey.equals(record.fixedKey())) {
                out.add(effectiveRecordLocked(record));
            }
        }
        return List.copyOf(out);
    }

    /** Child operations naming the given parent (effective statuses, BEGIN order). */
    public synchronized List<OperationRecord> findChildren(String parentOpId) {
        if (parentOpId == null || "-".equals(parentOpId)) {
            return List.of();
        }
        List<OperationRecord> out = new ArrayList<>();
        for (OperationRecord record : operations.values()) {
            if (parentOpId.equals(record.parentOpId())) {
                out.add(effectiveRecordLocked(record));
            }
        }
        return List.copyOf(out);
    }

    /**
     * True only when an {@code OP_UNKNOWN} line was recorded for the op. Distinct from the
     * effective status: a PROCESSING record merely loaded after a restart reads effective
     * UNKNOWN but is not recorded-unknown, so receipt-based reconciliation can still resume it.
     */
    public synchronized boolean isOperationUnknownRecorded(String opId) {
        OperationRecord record = opId == null ? null : operations.get(opId);
        return record != null && record.status() == OperationStatus.UNKNOWN;
    }

    /** Number of operations whose effective status is UNKNOWN (retained for reconciliation). */
    public synchronized int unresolvedCount() {
        int count = 0;
        for (OperationRecord record : operations.values()) {
            if (effectiveStatusLocked(record) == OperationStatus.UNKNOWN) {
                count++;
            }
        }
        return count;
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        // Append-only: closing never compacts, truncates or rewrites the journal file.
        // A pending marker (and any leftover .next staging file) is likewise never
        // restored, cleared or deleted by close(): pending contents are the durable
        // evidence that an append stayed unconfirmed (Dot 受付244d64ef; .next fence per
        // Dot 受付2e7a8185 P1); only the atomic move of a fully verified append commits
        // the normal marker form before returning success.
        // Release the single real journal handle (CloseHandle + arena) before the writer
        // lock so no successor instance can ever observe a half-released handle.
        releaseJournalHandleLocked();
        releaseWriterLock();
    }

    /** Closes the real journal handle if present; the bound identity is dropped with it. */
    private void releaseJournalHandleLocked() {
        if (journalHandle != null) {
            JournalHandle handle = journalHandle;
            journalHandle = null;
            try {
                handle.close();
            } catch (RuntimeException ignored) {
                // Handle release is best-effort at close; the handle itself is closed by
                // the handle implementation before its arena, and the writer lock (still
                // held by the caller sequence) keeps other instances out meanwhile.
            }
        }
        expectedIdentity = null;
    }

    // ---- internals ----

    private boolean acquireWriterLock() {
        Path lockPath = file.resolveSibling(file.getFileName().toString() + ".lock");
        try {
            lockChannel = FileChannel.open(lockPath,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            try {
                lock = lockChannel.tryLock();
            } catch (OverlappingFileLockException ex) {
                lock = null;
            }
            if (lock == null) {
                // Another live writer owns this journal: refuse every write in this instance.
                // No preservation copy: the owner may be mid-append on the current generation.
                degraded = true;
                issue = "writer-conflict";
                LOGGER.log(Level.SEVERE, "Cooking operation journal writer conflict "
                        + "(writer-lock-unavailable); operation writes refused in this instance");
                return false;
            }
            return true;
        } catch (IOException | RuntimeException ex) {
            releaseWriterLock();
            degradeLocked("writer-lock-failed", true);
            return false;
        }
    }

    private void releaseWriterLock() {
        if (lock != null) {
            try {
                lock.release();
            } catch (IOException | RuntimeException ignored) {
            }
            lock = null;
        }
        if (lockChannel != null) {
            try {
                lockChannel.close();
            } catch (IOException | RuntimeException ignored) {
            }
            lockChannel = null;
        }
    }

    private void load() {
        // Dot 受付244d64ef: strict tri-state existence for journal/marker/legacy .tmp.
        // Only NoSuchFileException proves absence; permission/I/O failures are UNKNOWN
        // and degrade as file-state-unknown (fail-closed: never decided present/absent,
        // never backfilled over, never treated as a proven first run).
        FileState journalState = lookupStateLocked(file);
        FileState markerState = lookupStateLocked(markerFile);
        FileState tmpState = lookupStateLocked(pendingFile);
        FileState nextState = lookupNextStateLocked();
        fileExistedAtLoad = journalState == FileState.PRESENT;
        markerExistedAtLoad = markerState == FileState.PRESENT;
        pendingExistedAtLoad = tmpState == FileState.PRESENT;
        nextExistedAtLoad = nextState == FileState.PRESENT;
        if (journalState == FileState.UNKNOWN || markerState == FileState.UNKNOWN
                || tmpState == FileState.UNKNOWN || nextState == FileState.UNKNOWN) {
            degradeLocked("file-state-unknown",
                    tryEstablishHandleForPreserveLocked(journalState));
            return;
        }
        // A pending-form marker (readable), any legacy .tmp sibling object (regular,
        // directory, symlink, ...) or any .next staging object is durable evidence that
        // a prior append started writing but was never confirmed (Dot 受付2e7a8185 P1:
        // .next presence is checked strictly here and is never deleted). Adopt nothing
        // from the journal -- not even a complete looking tail line -- degrade as
        // unconfirmed-tail, and leave journal, tail, marker (pending contents), .tmp
        // and .next byte-identical (no retry, truncation, empty recreation, marker
        // backfill/restore or pending/next deletion). When the
        // journal is an existing regular file whose real handle can be opened, that same
        // handle makes the preservation copy (preserve=true); without a handle
        // degradeLocked simply makes no copy. This check precedes
        // missing-journal/marker handling so the UNKNOWN boundary is never masked, a
        // missing journal is never recreated over it, and a certainly-absent marker falls
        // through to the marker-missing degradation below (never a backfill).
        MarkerParse markerParse = null;
        boolean markerUnreadable = false;
        if (markerState == FileState.PRESENT && Files.isRegularFile(markerFile)
                && !Files.isSymbolicLink(markerFile)) {
            try {
                markerParse = parseMarker(Files.readString(markerFile,
                        StandardCharsets.UTF_8));
            } catch (IOException | RuntimeException ex) {
                markerUnreadable = true;
            }
        }
        if (tmpState == FileState.PRESENT || nextState == FileState.PRESENT
                || (markerParse != null && markerParse.kind() == MarkerKind.PENDING)) {
            degradeLocked("unconfirmed-tail",
                    tryEstablishHandleForPreserveLocked(journalState));
            return;
        }
        if (markerExistedAtLoad && !Files.isRegularFile(markerFile)) {
            degradeLocked("marker-unreadable", false);
            return;
        }
        if (!fileExistedAtLoad) {
            if (markerExistedAtLoad) {
                // Established-journal loss (Dot監査 4482520f): the marker proves this journal
                // once existed, so its disappearance is provenance-unknown damage, not a first
                // run. Degrade without recreating an empty journal; CookingDatabase may still
                // prove a true first run only when neither file nor marker exists.
                degradeLocked("missing-journal", false);
            }
            // Otherwise genuinely unproven here: the caller (CookingDatabase's startup
            // reconciliation, or a direct initializeDurably call) decides true-first vs.
            // history-evidence before anything is published. Plain appends refuse while
            // unestablished and never create the header.
            return;
        }
        if (Files.isDirectory(file)) {
            degradeLocked("read-failed", false);
            return;
        }
        // Dot 受付e0986325: open the single real handle (OPEN_EXISTING) and bind its
        // identity before consuming any content, then read the whole journal through
        // that same handle -- never through the path. The writer lock is already held
        // (acquireWriterLock precedes load), so no rival journal instance can interleave.
        // Without a handle no content is consumed at all (fail-closed).
        if (!establishJournalHandleLocked()) {
            degradeLocked("exclusive-guard-failed", true);
            return;
        }
        byte[] bytes;
        try {
            bytes = journalHandle.readAll();
        } catch (IOException | RuntimeException ex) {
            degradeLocked("read-failed", true);
            return;
        }
        if (bytes.length == 0) {
            degradeLocked("empty-journal", true);
            return;
        }
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) {
            degradeLocked("not-utf8", true);
            return;
        }
        if (!text.endsWith("\n")) {
            degradeLocked("truncated-tail", true);
            return;
        }
        String[] lines = text.split("\n", -1);
        if (lines.length < 2 || !HEADER.equals(lines[0])) {
            degradeLocked("bad-header", true);
            return;
        }
        Map<String, OperationRecord> parsed = new LinkedHashMap<>();
        String parsedInitToken = null;
        for (int i = 1; i < lines.length - 1; i++) {
            String line = lines[i];
            if (line.isEmpty()) {
                degradeLocked("blank-line", true);
                return;
            }
            if (i == 1 && line.startsWith(TYPE_INIT + "\t")) {
                // Generation binding written only by initializeDurably as the second line;
                // an OP_INIT anywhere else falls through to parseLine as unknown-line.
                String candidate = line.substring(TYPE_INIT.length() + 1);
                if (!isValidOpId(candidate)) {
                    degradeLocked("bad-init", true);
                    return;
                }
                parsedInitToken = candidate;
                continue;
            }
            String failure = parseLine(line, parsed);
            if (failure != null) {
                degradeLocked(failure, true);
                return;
            }
        }
        // Marker binding (Dot監査 4482520f): a token marker proves an OP_INIT line existed, so
        // a journal missing it is a header-only fragment; a static (pre-marker) marker cannot
        // bind an OP_INIT journal. Dot 受付2e7a8185 P1 + 受付65da006d: a certainly-absent marker
        // on an existing journal is never migration material, for either generation -- a
        // current-generation journal (parsedInitToken != null) degrades as
        // marker-missing-current and a legacy pre-marker journal (parsedInitToken == null)
        // likewise as marker-missing-legacy, both with no marker recreation/backfill and
        // no content adoption (preserved unchanged through the same real handle). Absence
        // alone never backfills; only a proven true-first-run initializeDurably() creates
        // journal+INIT+marker. A present static marker still binds the no-INIT generation.
        if (markerExistedAtLoad) {
            // Pending contents were already fenced as unconfirmed-tail above; every
            // other unreadable/invalid/mismatched marker degrades closed here.
            if (markerUnreadable || markerParse == null
                    || markerParse.kind() == MarkerKind.INVALID
                    || markerParse.kind() == MarkerKind.PENDING) {
                degradeLocked("marker-altered", false);
                return;
            }
            String markerToken = markerParse.token();
            if (parsedInitToken != null && markerToken == null) {
                degradeLocked("marker-altered", false);
                return;
            }
            if (parsedInitToken == null && markerToken != null) {
                degradeLocked("bad-init", true);
                return;
            }
            if (parsedInitToken != null && !parsedInitToken.equals(markerToken)) {
                degradeLocked("marker-altered", false);
                return;
            }
            initToken = parsedInitToken;
        } else {
            // Marker certainly ABSENT here (UNKNOWN already degraded above; PRESENT is
            // handled in the branch above). Neither generation is adopted or backfilled
            // on absence alone (Dot 受付65da006d): current-generation journals degrade as
            // marker-missing-current and legacy no-INIT pre-marker journals alike as
            // marker-missing-legacy -- journal/marker untouched, no content adopted,
            // dependent operations stopped. Only a proven true-first-run
            // initializeDurably() (both files certainly absent at its own tri-state
            // check) creates journal+INIT+marker.
            if (parsedInitToken != null) {
                LOGGER.log(Level.WARNING, "Cooking operation journal current-generation "
                        + "existence marker missing (marker-missing-current); contents "
                        + "not adopted, operation writes refused");
                degradeLocked("marker-missing-current", true);
                return;
            }
            LOGGER.log(Level.WARNING, "Cooking operation journal legacy pre-marker "
                    + "existence marker missing (marker-missing-legacy); contents "
                    + "not adopted, operation writes refused");
            degradeLocked("marker-missing-legacy", true);
            return;
        }
        operations.putAll(parsed);
        expectedSize = bytes.length;
        expectedExists = true;
        consumedDigest = newSha256Digest();
        consumedDigest.update(bytes);
        // The handle-bound identity was captured from the real handle above, before any
        // content was consumed; it is never re-acquired from the path here.
        established = true;
    }

    /** Marker content states (Dot 受付244d64ef): normal token, pre-marker static, pending, invalid. */
    private enum MarkerKind {
        NORMAL,
        LEGACY_STATIC,
        PENDING,
        INVALID
    }

    /**
     * Parsed marker contents. {@code token} is the generation token ({@code null} for the
     * static legacy form and for a pending form recorded with {@code -}); the pending
     * boundary fields are meaningful only for {@link MarkerKind#PENDING}.
     */
    private record MarkerParse(MarkerKind kind, String token, long pendingExpectedSize,
                               long pendingLineLength, String pendingLineSha256) {
        private static MarkerParse invalid() {
            return new MarkerParse(MarkerKind.INVALID, null, -1L, -1L, null);
        }
    }

    /**
     * Parses marker content into its state (Dot 受付244d64ef): the static legacy form
     * ({@code PREFIX\n}) is {@code LEGACY_STATIC}, the token form
     * ({@code PREFIX\t<token>\n}) is {@code NORMAL}, the pending form
     * ({@code PREFIX\tPENDING1\t<token|->\t<expectedSize>\t<lineLength>\t<lineSha256Hex>\n})
     * is {@code PENDING}, and anything else is {@code INVALID}. No path, position or
     * personal data is ever recorded in any form.
     */
    private static MarkerParse parseMarker(String markerText) {
        if (markerText == null || !markerText.endsWith("\n")
                || markerText.indexOf('\n') != markerText.length() - 1
                || markerText.indexOf('\r') >= 0) {
            return MarkerParse.invalid();
        }
        if ((MARKER_CONTENT_PREFIX + "\n").equals(markerText)) {
            return new MarkerParse(MarkerKind.LEGACY_STATIC, null, -1L, -1L, null);
        }
        String prefix = MARKER_CONTENT_PREFIX + "\t";
        if (!markerText.startsWith(prefix)) {
            return MarkerParse.invalid();
        }
        String body = markerText.substring(prefix.length(), markerText.length() - 1);
        if (PENDING_MARKER_TAG.equals(body) || body.startsWith(PENDING_MARKER_TAG + "\t")) {
            String[] parts = body.split("\t", -1);
            if (parts.length != 5 || !PENDING_MARKER_TAG.equals(parts[0])) {
                return MarkerParse.invalid();
            }
            String token = "-".equals(parts[1]) ? null : parts[1];
            if (token != null && !isValidOpId(token)) {
                return MarkerParse.invalid();
            }
            long pendingSize;
            long pendingLength;
            try {
                pendingSize = parseCanonicalLongChecked(parts[2]);
                pendingLength = parseCanonicalLongChecked(parts[3]);
            } catch (IllegalArgumentException ex) {
                return MarkerParse.invalid();
            }
            if (pendingSize < 0L || pendingLength < 0L || !isSha256Hex(parts[4])) {
                return MarkerParse.invalid();
            }
            return new MarkerParse(MarkerKind.PENDING, token, pendingSize, pendingLength,
                    parts[4]);
        }
        if (body.indexOf('\t') >= 0 || !isValidOpId(body)) {
            return MarkerParse.invalid();
        }
        return new MarkerParse(MarkerKind.NORMAL, body, -1L, -1L, null);
    }

    private static boolean isSha256Hex(String value) {
        if (value == null || value.length() != 64) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    private static String markerContentFor(String token) {
        return token == null
                ? MARKER_CONTENT_PREFIX + "\n"
                : MARKER_CONTENT_PREFIX + "\t" + token + "\n";
    }

    /**
     * Fixed pending marker content (Dot 受付244d64ef): the generation token (or {@code -}
     * for a static pre-marker generation), expected journal size before the append,
     * appended line length, and hex SHA-256 of the line bytes. No path, id or personal
     * data beyond the generation token itself is ever recorded.
     */
    private static byte[] pendingMarkerContent(String token, long expectedSizeBefore,
            byte[] lineBytes) {
        String content = MARKER_CONTENT_PREFIX + "\t" + PENDING_MARKER_TAG + "\t"
                + (token == null ? "-" : token) + "\t" + expectedSizeBefore + "\t"
                + lineBytes.length + "\t" + HexFormat.of().formatHex(sha256(lineBytes)) + "\n";
        return content.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Strict tri-state lookup of one sibling path; a null or throwing lookup result is
     * {@code UNKNOWN} (never decided into present/absent). Caller must hold the journal
     * monitor (load/initialize paths run under it as well).
     */
    private FileState lookupStateLocked(Path path) {
        FileState state;
        try {
            state = fileStateLookup.lookup(path);
        } catch (RuntimeException ex) {
            return FileState.UNKNOWN;
        }
        return state == null ? FileState.UNKNOWN : state;
    }

    /**
     * Strict tri-state for the {@code .next} staging sibling: the injected/production
     * lookup state, with a symlink always counting as {@code PRESENT} (the production
     * {@code NOFOLLOW_LINKS} lookup already does; this keeps a dangling symlink from
     * ever being decided absent). Caller must hold the journal monitor.
     */
    private FileState lookupNextStateLocked() {
        FileState state = lookupStateLocked(nextFile);
        if (state == FileState.PRESENT) {
            return state;
        }
        try {
            if (Files.isSymbolicLink(nextFile)) {
                return FileState.PRESENT;
            }
        } catch (RuntimeException ex) {
            return FileState.UNKNOWN;
        }
        return state;
    }

    /**
     * Opens the journal through its one real handle solely so a fenced (pending/unknown)
     * generation can make its preservation copy through that same handle; {@code false}
     * (and no copy) when the journal is not certainly a present regular non-symlink file
     * or the handle cannot be opened.
     */
    private boolean tryEstablishHandleForPreserveLocked(FileState journalState) {
        return journalState == FileState.PRESENT && Files.isRegularFile(file)
                && !Files.isSymbolicLink(file) && establishJournalHandleLocked();
    }

    /** Returns a fixed failure reason, or {@code null} after merging the line into {@code parsed}. */
    private static String parseLine(String line, Map<String, OperationRecord> parsed) {
        String[] parts = line.split("\t", -1);
        try {
            switch (parts[0]) {
                case TYPE_BEGIN -> {
                    requireParts(parts, 12);
                    String opId = requireValidOpIdField(parts[1]);
                    String parentOpId = requireParentField(parts[2]);
                    String stage = requireKindField(parts[3]);
                    String kind = requireKindField(parts[4]);
                    String chargeKey = requireOptionalKeyField(parts[5]);
                    String refundKey = requireOptionalKeyField(parts[6]);
                    String fixedKey = requireOptionalKeyField(parts[7]);
                    String playerUuid = requirePlayerField(parts[8]);
                    String itemKey = requireOptionalKeyField(parts[9]);
                    long coins = parseCanonicalLongChecked(parts[10]);
                    long createdAtMs = parseCanonicalLongChecked(parts[11]);
                    if (coins < 0L || createdAtMs < 0L) {
                        return "bad-number";
                    }
                    if (parsed.containsKey(opId)) {
                        return "duplicate-begin";
                    }
                    parsed.put(opId, new OperationRecord(opId, parentOpId, stage, kind,
                            chargeKey, refundKey, fixedKey, playerUuid, itemKey, coins,
                            createdAtMs, OperationStatus.ACCEPTED, "", "-"));
                }
                case TYPE_PROCESSING -> {
                    requireParts(parts, 2);
                    String opId = requireValidOpIdField(parts[1]);
                    OperationRecord existing = requireOperation(parsed, opId);
                    boolean definitiveRefundRetry = existing.status() == OperationStatus.UNKNOWN
                            && REASON_REFUND_FAILED.equals(existing.reasonCode());
                    if (existing.status() != OperationStatus.ACCEPTED && !definitiveRefundRetry) {
                        return "illegal-transition";
                    }
                    parsed.put(opId, withStatus(existing, OperationStatus.PROCESSING, ""));
                }
                case TYPE_REFUND_PENDING -> {
                    requireParts(parts, 2);
                    String opId = requireValidOpIdField(parts[1]);
                    OperationRecord existing = requireOperation(parsed, opId);
                    if (existing.status() != OperationStatus.PROCESSING
                            || REASON_REFUND_PENDING.equals(existing.reasonCode())) {
                        return "illegal-transition";
                    }
                    parsed.put(opId, withStatus(existing, OperationStatus.PROCESSING,
                            REASON_REFUND_PENDING));
                }
                case TYPE_CONFIRMED -> {
                    requireParts(parts, 2);
                    String opId = requireValidOpIdField(parts[1]);
                    OperationRecord existing = requireOperation(parsed, opId);
                    if (existing.status() == OperationStatus.CONFIRMED
                            || existing.status() == OperationStatus.DENIED
                            || existing.status() == OperationStatus.COMPENSATED) {
                        return "illegal-transition";
                    }
                    parsed.put(opId, withStatus(existing, OperationStatus.CONFIRMED, ""));
                }
                case TYPE_DENIED -> {
                    requireParts(parts, 3);
                    String opId = requireValidOpIdField(parts[1]);
                    String reasonCode = requireReasonCodeField(parts[2]);
                    OperationRecord existing = requireOperation(parsed, opId);
                    if (existing.status() == OperationStatus.CONFIRMED
                            || existing.status() == OperationStatus.DENIED
                            || existing.status() == OperationStatus.COMPENSATED) {
                        return "illegal-transition";
                    }
                    parsed.put(opId, withStatus(existing, OperationStatus.DENIED, reasonCode));
                }
                case TYPE_UNKNOWN -> {
                    requireParts(parts, 3);
                    String opId = requireValidOpIdField(parts[1]);
                    String reasonCode = requireReasonCodeField(parts[2]);
                    OperationRecord existing = requireOperation(parsed, opId);
                    // A second UNKNOWN is only a parse-level duplicate; the live API replays it.
                    if (existing.status() != OperationStatus.ACCEPTED
                            && existing.status() != OperationStatus.PROCESSING) {
                        return "illegal-transition";
                    }
                    parsed.put(opId, withStatus(existing, OperationStatus.UNKNOWN, reasonCode));
                }
                case TYPE_COMPENSATED -> {
                    requireParts(parts, 3);
                    String parentOpId = requireValidOpIdField(parts[1]);
                    String compensationOpId = requireValidOpIdField(parts[2]);
                    OperationRecord parent = requireOperation(parsed, parentOpId);
                    OperationRecord compensation = requireOperation(parsed, compensationOpId);
                    if (parent.status() == OperationStatus.CONFIRMED
                            || parent.status() == OperationStatus.DENIED
                            || parent.status() == OperationStatus.COMPENSATED
                            || compensation.status() != OperationStatus.CONFIRMED
                            || !parentOpId.equals(compensation.parentOpId())) {
                        return "illegal-transition";
                    }
                    // §8.1 revised (load-side mirror of markCompensated): at this point in
                    // the append-only history every related child stage already recorded
                    // must be resolved; an OP_COMPENSATED line written while a stage was
                    // still ACCEPTED/PROCESSING/UNKNOWN is an illegal transition.
                    for (OperationRecord sibling : parsed.values()) {
                        if (!parentOpId.equals(sibling.parentOpId())) {
                            continue;
                        }
                        OperationStatus siblingStatus = sibling.status();
                        if (siblingStatus == OperationStatus.ACCEPTED
                                || siblingStatus == OperationStatus.PROCESSING
                                || siblingStatus == OperationStatus.UNKNOWN) {
                            return "illegal-transition";
                        }
                    }
                    parsed.put(parentOpId, new OperationRecord(parent.opId(), parent.parentOpId(),
                            parent.stage(), parent.kind(), parent.chargeKey(), parent.refundKey(),
                            parent.fixedKey(), parent.playerUuid(), parent.itemKey(),
                            parent.coins(), parent.createdAtMs(), OperationStatus.COMPENSATED,
                            "", compensationOpId));
                }
                default -> {
                    return "unknown-line";
                }
            }
        } catch (IllegalArgumentException ex) {
            return "bad-line";
        }
        return null;
    }

    /**
     * Appends one line to the established journal through the single held real handle:
     * revalidates size/SHA-256/header/marker/same-handle identity, seeks explicitly to the
     * verified end, writes, flushes and reads back through that handle, verifies exact size
     * + SHA-256 + appended tail (+ marker + same-handle identity), and only then applies the
     * new record to memory. No {@code CREATE}/{@code APPEND} and no separate channel/probe
     * ever touches the journal, so a deleted/truncated journal can never be restarted as an
     * empty history; header/INIT/marker are created only by {@link #initializeDurably} on a
     * proven true first run. Any failure degrades the journal permanently for this instance
     * and leaves memory untouched (no claimed success, no auto-retry).
     *
     * <p>Durable pending boundary (Dot 受付244d64ef): after the pre-write revalidation
     * (runtime integrity + size, whose refusal writes zero journal bytes and touches no
     * marker) and strict tri-state legacy-{@code .tmp}/{@code .next} checks, the existing
     * permanent marker's contents are rewritten in place to the fixed pending form —
     * forced and read back exactly — <em>before</em> the first journal byte; any rewrite
     * failure degrades as {@code pending-marker-failed} with zero journal bytes written.
     * Only after write + flush + same-handle readback (size/SHA-256/tail) + pending-marker
     * exactness + same-handle identity all succeed is the normal form staged in a new
     * {@code .next} file ({@code CREATE_NEW} + write + {@code force(true)} + exact
     * read-back) and committed onto the marker by {@code ATOMIC_MOVE} only (Dot
     * 受付2e7a8185 P1: never an in-place normal rewrite, never a non-atomic fallback).
     * The successful move is the commit point — no later check revokes it — and only it
     * updates {@code expectedSize}/{@code consumedDigest}/memory. Any {@code .next}
     * create/write/force/read-back/move failure degrades as
     * {@code pending-marker-clear-failed} without applying the (possibly durably
     * complete) line, leaves the pending marker in place and leaves {@code .next}
     * behind undeleted. Any write/flush/readback/marker/identity failure after the
     * pending rewrite likewise leaves the pending marker in place as durable UNKNOWN
     * evidence, preserves a copy of the current journal, and is never retried,
     * truncated away or restored by this instance. Apart from the transient {@code .next}
     * staging file (consumed by the atomic move) the append path creates and deletes no
     * file. Post-rewrite verification deliberately uses the individual
     * pending-marker/identity/readback checks instead of
     * {@link #runtimeIntegrityFailureLocked()} so this instance's own pending marker (and
     * transient {@code .next}) is not mistaken for foreign unconfirmed-tail evidence
     * mid-append.
     */
    private boolean appendAndApply(String line, OperationRecord updated) {
        if (degraded || closed) {
            return false;
        }
        if (!established) {
            LOGGER.log(Level.WARNING, "Cooking operation journal append refused; journal not "
                    + "established (journal-not-established); operation writes refused");
            degradeLocked("journal-not-established", false);
            return false;
        }
        String failure = runtimeIntegrityFailureLocked();
        if (failure != null) {
            LOGGER.log(Level.WARNING, "Cooking operation journal append refused; established "
                    + "journal or marker altered at runtime (" + failure
                    + "); operation writes refused");
            degradeLocked(failure, !failure.startsWith("marker-"));
            return false;
        }
        String out = line + "\n";
        byte[] bytes = out.getBytes(StandardCharsets.UTF_8);
        // digest() resets the instance, so hash a throwaway clone and keep a second clone
        // as the next consumed-prefix state (assigning the hashed clone would lose the prefix).
        MessageDigest digestAfter = cloneDigest(consumedDigest);
        digestAfter.update(bytes);
        byte[] expectedHash = digestAfter.digest();
        MessageDigest nextConsumed = cloneDigest(consumedDigest);
        nextConsumed.update(bytes);
        long expectedAfterSize = expectedSize + bytes.length;
        // Pre-write revalidation (still zero journal bytes and the marker still in
        // normal form): the write goes to the verified end offset of the one held
        // handle, so revalidate size + SHA-256 prefix + header + marker + same-handle
        // identity (plus the legacy-.tmp tri-state check inside
        // runtimeIntegrityFailureLocked) through that handle immediately before the
        // pending rewrite, so alteration between the first pre-check and here is still
        // caught as a write-nothing refusal.
        try {
            String lockedFailure = runtimeIntegrityFailureLocked();
            if (lockedFailure != null) {
                LOGGER.log(Level.WARNING, "Cooking operation journal append refused under "
                        + "write; established journal or marker altered at runtime ("
                        + lockedFailure + "); operation writes refused");
                degradeLocked(lockedFailure, !lockedFailure.startsWith("marker-"));
                return false;
            }
            if (journalHandle.size() != expectedSize) {
                LOGGER.log(Level.WARNING, "Cooking operation journal append refused under "
                        + "write; established journal altered at runtime "
                        + "(journal-altered-runtime); operation writes refused");
                degradeLocked("journal-altered-runtime", true);
                return false;
            }
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Cooking operation journal append refused before "
                    + "writing (" + ex.getClass().getSimpleName()
                    + "); operation journal degraded");
            degradeLocked("append-failed", true);
            return false;
        }
        // Legacy .tmp tri-state (Dot 受付244d64ef step 2): a leftover .tmp from an older
        // build is foreign unconfirmed-tail evidence, and an UNKNOWN lookup state is
        // never decided absent. The runtime checks above normally catch both first;
        // this recheck closes the gap before any marker rewrite or journal byte.
        FileState tmpState = lookupStateLocked(pendingFile);
        if (tmpState == FileState.UNKNOWN) {
            LOGGER.log(Level.WARNING, "Cooking operation journal append refused; legacy "
                    + "pending state unknown (file-state-unknown); operation writes refused");
            degradeLocked("file-state-unknown", true);
            return false;
        }
        if (tmpState == FileState.PRESENT) {
            LOGGER.log(Level.WARNING, "Cooking operation journal append refused; legacy "
                    + "pending append boundary present (unconfirmed-tail); "
                    + "operation writes refused");
            degradeLocked("unconfirmed-tail", true);
            return false;
        }
        // .next tri-state recheck (Dot 受付2e7a8185 P1, same gap as .tmp above): a
        // leftover staging file is foreign unconfirmed-tail evidence and an UNKNOWN
        // state is never decided absent. Our own .next is created only later, inside
        // the atomic restore after readback verification, never before this check.
        FileState nextState = lookupNextStateLocked();
        if (nextState == FileState.UNKNOWN) {
            LOGGER.log(Level.WARNING, "Cooking operation journal append refused; "
                    + "next-marker state unknown (file-state-unknown); "
                    + "operation writes refused");
            degradeLocked("file-state-unknown", true);
            return false;
        }
        if (nextState == FileState.PRESENT) {
            LOGGER.log(Level.WARNING, "Cooking operation journal append refused; "
                    + "next-marker staging boundary present (unconfirmed-tail); "
                    + "operation writes refused");
            degradeLocked("unconfirmed-tail", true);
            return false;
        }
        // The marker must still be exactly the normal form immediately before rewriting
        // it (a foreign pending/absent/unknown/altered marker is never overwritten);
        // refusals here still write zero journal bytes and rewrite no marker.
        String preWriteMarkerFailure = markerIntegrityFailureLocked();
        if (preWriteMarkerFailure != null) {
            LOGGER.log(Level.WARNING, "Cooking operation journal append refused before "
                    + "pending rewrite; existence marker not in normal form ("
                    + preWriteMarkerFailure + "); operation writes refused");
            degradeLocked(preWriteMarkerFailure,
                    !preWriteMarkerFailure.startsWith("marker-"));
            return false;
        }
        // Durable pending boundary (Dot 受付244d64ef step 3): rewrite the existing
        // permanent marker file in place to the pending form, force it and read it back
        // exactly BEFORE the first journal byte. No file is created or deleted (a
        // missing marker fails the rewrite and is never recreated here), so no
        // directory-entry durability is relied on. Write/force/readback failure (or an
        // UNKNOWN state) degrades as pending-marker-failed with zero journal bytes
        // written; whatever the rewrite left in the marker is deliberately left in place.
        byte[] pendingContent = pendingMarkerContent(initToken, expectedSize, bytes);
        byte[] normalContent = markerContentFor(initToken)
                .getBytes(StandardCharsets.UTF_8);
        try {
            markerStore.rewrite(markerFile, pendingContent);
            verifyMarkerExactLocked(pendingContent);
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Cooking operation journal pending marker failed ("
                    + ex.getClass().getSimpleName()
                    + "); journal not written (pending-marker-failed); "
                    + "operation journal degraded");
            degradeLocked("pending-marker-failed", false);
            return false;
        }
        // From here the append has started: any failure leaves the marker in pending
        // form as durable UNKNOWN evidence and must never be retried, truncated away
        // or restored to normal by this instance.
        try {
            // No CREATE/APPEND and no second channel: the write goes to the verified end
            // offset of the one held handle.
            journalHandle.writeAt(expectedSize, bytes);
            journalHandle.flush();
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Cooking operation journal append failed ("
                    + ex.getClass().getSimpleName() + "); operation journal degraded");
            degradeLocked("append-failed", true);
            return false;
        }
        // Readback verification through the same handle: the durable bytes must be exactly
        // the verified prefix + this line. Every failure below leaves the marker in
        // pending form (durable UNKNOWN evidence) and preserves the current journal.
        byte[] readBack;
        try {
            readBack = journalHandle.readAll();
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Cooking operation journal readback failed ("
                    + ex.getClass().getSimpleName() + "); operation journal degraded");
            degradeLocked("readback-failed", true);
            return false;
        }
        boolean tailMatches = readBack.length >= bytes.length;
        if (tailMatches) {
            for (int i = 0; i < bytes.length && tailMatches; i++) {
                tailMatches = readBack[readBack.length - bytes.length + i] == bytes[i];
            }
        }
        if (readBack.length != expectedAfterSize
                || !MessageDigest.isEqual(sha256(readBack), expectedHash)
                || !tailMatches) {
            LOGGER.log(Level.WARNING, "Cooking operation journal readback mismatch; "
                    + "operation journal degraded, append not claimed");
            degradeLocked("readback-mismatch", true);
            return false;
        }
        // The marker must still be exactly this append's pending form (Dot 受付244d64ef
        // step 4): a foreign rewrite to normal/junk/another pending form, a missing
        // marker, or an UNKNOWN lookup state is never mistaken for our own boundary and
        // never restored here — the marker is left exactly as found.
        String pendingMarkerFailure = pendingMarkerIntegrityFailureLocked(pendingContent);
        if (pendingMarkerFailure != null) {
            LOGGER.log(Level.WARNING, "Cooking operation journal readback verified but the "
                    + "pending marker is altered (" + pendingMarkerFailure
                    + "); append not claimed, operation journal degraded");
            // Dot 受付244d64ef: the append already started (pending marker in place),
            // so preserve the current journal as for every other post-write failure.
            degradeLocked(pendingMarkerFailure, true);
            return false;
        }
        // Additional post-write defense only (Dot 受付e0986325): the same-handle identity
        // was already proven before the first append byte by both pre-write runtime
        // checks above (same-handle re-reads through the held real handle; no separate
        // probe exists); this re-check additionally catches an identity change during
        // the write itself. The captured identity is never adopted or rebased here.
        String postWriteIdentityFailure = fileIdentityFailureLocked();
        if (postWriteIdentityFailure != null) {
            degradeLocked(postWriteIdentityFailure, true);
            return false;
        }
        // Boundary clear (Dot 受付244d64ef step 5, Dot 受付2e7a8185 P1): only now --
        // write, flush, same-handle readback, pending marker and same-handle identity
        // all verified -- may the normal form be committed. It is staged in .next
        // (CREATE_NEW + write + force(true) + exact read-back) and committed onto the
        // marker by ATOMIC_MOVE only; the normal marker is never rewritten in place.
        // The store returns only after the move (its last step), so a successful return
        // is the commit point: no further verification here may revoke it into false.
        // Any .next create/write/force/read-back/move failure (including
        // AtomicMoveNotSupportedException, no non-atomic fallback) degrades without
        // updating memory, even though a complete line may already be durable in the
        // journal: the marker stays pending (and .next stays in place), so on the next
        // start that tail fences as unconfirmed-tail and is never adopted on sight of
        // a merely complete-looking normal marker.
        try {
            normalMarkerRestoreStore.restore(markerFile, nextFile, normalContent);
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Cooking operation journal pending marker clear "
                    + "failed (" + ex.getClass().getSimpleName()
                    + "); append not claimed (pending-marker-clear-failed); "
                    + "operation journal degraded");
            degradeLocked("pending-marker-clear-failed", true);
            return false;
        }
        consumedDigest = nextConsumed;
        expectedSize = expectedAfterSize;
        expectedExists = true;
        operations.put(updated.opId(), updated);
        return true;
    }

    /**
     * Establishes the single real handle at load / pristine adoption (Dot 受付e0986325):
     * opens the journal handle ({@code OPEN_EXISTING}; production
     * {@link WindowsJournalHandle} — {@code CreateFileW} {@code GENERIC_READ} |
     * {@code GENERIC_WRITE} + {@code FILE_SHARE_READ|FILE_SHARE_WRITE} without
     * {@code FILE_SHARE_DELETE}) and binds the identity derived from that very handle via
     * {@code GetFileInformationByHandle}. The same handle is then used for every read,
     * write, flush and identity re-check for the instance lifetime, so the OS itself
     * blocks delete/rename/replacement meanwhile. Where the handle cannot be opened, the
     * platform is not Windows, FFM is unavailable, or the handle identity cannot be read,
     * establishment fails and the caller degrades as {@code exclusive-guard-failed}
     * (fail-closed, writes refused) — no path-derived identity, no separate probe and no
     * external command is ever substituted. Logs carry only a fixed reason and an
     * exception type name (never a path, an identity value, or output).
     */
    private boolean establishJournalHandleLocked() {
        if (journalHandle != null && expectedIdentity != null) {
            return true;
        }
        JournalHandle handle;
        try {
            handle = handleFactory.openExisting(file);
        } catch (IOException | RuntimeException | LinkageError ex) {
            LOGGER.log(Level.WARNING, "Cooking operation journal real handle "
                    + "unavailable (" + ex.getClass().getSimpleName()
                    + "); operation writes refused (exclusive-guard-failed)");
            journalHandle = null;
            expectedIdentity = null;
            return false;
        }
        return bindJournalHandleLocked(handle);
    }

    /**
     * Binds an already-opened real handle (load/adoption, or the {@code CREATE_NEW}
     * creation in {@link #initializeDurably}) by capturing its own bound identity. A
     * missing handle or a null/throwing identity closes the handle again and fails
     * closed; on success the handle becomes the one held handle for this instance.
     */
    private boolean bindJournalHandleLocked(JournalHandle handle) {
        Object identity;
        try {
            identity = handle == null ? null : handle.boundIdentity();
        } catch (RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Cooking operation journal real handle "
                    + "unavailable (" + ex.getClass().getSimpleName()
                    + "); operation writes refused (exclusive-guard-failed)");
            closeJournalHandleQuietly(handle);
            journalHandle = null;
            expectedIdentity = null;
            return false;
        }
        if (identity == null) {
            LOGGER.log(Level.WARNING, "Cooking operation journal real handle identity "
                    + "unavailable (exclusive-guard-failed); operation writes refused");
            closeJournalHandleQuietly(handle);
            journalHandle = null;
            expectedIdentity = null;
            return false;
        }
        journalHandle = handle;
        expectedIdentity = identity;
        return true;
    }

    private static void closeJournalHandleQuietly(JournalHandle handle) {
        if (handle != null) {
            try {
                handle.close();
            } catch (RuntimeException ignored) {
                // Best-effort cleanup of a handle that produced no bound identity.
            }
        }
    }

    /**
     * Pre-write file-entity proof (Dot 受付e0986325): the identity bound to the held real
     * handle at establishment must be re-provable by re-reading <em>that same handle</em>
     * ({@code GetFileInformationByHandle} on the very handle used for reads/writes) — no
     * separate probe handle exists to drift from the write channel. Any missing handle,
     * unreadable handle identity, or same-handle re-read mismatch fails closed as
     * {@code identity-unbound}: the same generation cannot be proven. The result is not
     * cached across checks and the captured identity is never rebased, so a change
     * between the pre-check, the pre-write check and the post-write check is still caught.
     */
    private String fileIdentityFailureLocked() {
        if (journalHandle == null || expectedIdentity == null) {
            return "identity-unbound";
        }
        Object currentIdentity;
        try {
            currentIdentity = journalHandle.currentIdentity();
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Cooking operation journal handle-bound identity "
                    + "unprovable (" + ex.getClass().getSimpleName()
                    + "); operation writes refused (identity-unbound)");
            return "identity-unbound";
        }
        if (currentIdentity == null) {
            LOGGER.log(Level.WARNING, "Cooking operation journal handle-bound identity "
                    + "unprovable (identity-unbound); operation writes refused");
            return "identity-unbound";
        }
        return sameIdentity(expectedIdentity, currentIdentity) ? null : "identity-unbound";
    }

    /** Windows-only handle platform test (Dot 受付e0986325): non-Windows fails closed. */
    private static boolean isWindowsPlatform() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    /** File-entity identity read from an open handle (volume serial + NTFS file index). */
    private record WindowsHandleIdentity(long volumeSerialNumber, long fileIndexHigh,
                                         long fileIndexLow) {
    }

    /**
     * Production single real journal handle (Dot 受付e0986325): a {@code CreateFileW} handle
     * opened with {@code GENERIC_READ} | {@code GENERIC_WRITE} and
     * {@code FILE_SHARE_READ|FILE_SHARE_WRITE} (never {@code FILE_SHARE_DELETE}) via the JDK
     * foreign-function API against {@code kernel32.dll} — no external command, no
     * path-derived identity, no separate probe. The bound identity is read from this very
     * handle by {@code GetFileInformationByHandle}, and this same handle performs every
     * journal read ({@code ReadFile}), write ({@code SetFilePointerEx}+{@code WriteFile}),
     * flush ({@code FlushFileBuffers}), size ({@code GetFileSizeEx}) and identity re-read;
     * the missing DELETE share means the OS refuses delete/rename/replacement of the
     * journal while this handle lives. Held (shared arena + handle) until
     * {@link #close()} runs {@code CloseHandle} (return value received) and closes the
     * arena. Any open/lookup/read/write/flush/identity failure is an {@link IOException}
     * here and a fail-closed degradation in the journal; exception messages carry no path
     * or identity value and are never logged.
     */
    private static final class WindowsJournalHandle implements JournalHandle {
        private final Arena arena;
        private final MethodHandle getFileInformationByHandle;
        private final MethodHandle getFileSizeEx;
        private final MethodHandle setFilePointerEx;
        private final MethodHandle readFile;
        private final MethodHandle writeFile;
        private final MethodHandle flushFileBuffers;
        private final MethodHandle closeHandle;
        private final long handleAddress;
        private final WindowsHandleIdentity identity;
        private boolean handleClosed;

        private WindowsJournalHandle(Arena arena, MethodHandle getFileInformationByHandle,
                MethodHandle getFileSizeEx, MethodHandle setFilePointerEx,
                MethodHandle readFile, MethodHandle writeFile,
                MethodHandle flushFileBuffers, MethodHandle closeHandle,
                long handleAddress, WindowsHandleIdentity identity) {
            this.arena = arena;
            this.getFileInformationByHandle = getFileInformationByHandle;
            this.getFileSizeEx = getFileSizeEx;
            this.setFilePointerEx = setFilePointerEx;
            this.readFile = readFile;
            this.writeFile = writeFile;
            this.flushFileBuffers = flushFileBuffers;
            this.closeHandle = closeHandle;
            this.handleAddress = handleAddress;
            this.identity = identity;
        }

        static WindowsJournalHandle open(Path path, int disposition) throws IOException {
            if (!isWindowsPlatform()) {
                throw new IOException("journal handle requires Windows");
            }
            // Shared arena: the downcall handles / symbol lookup are invoked from async
            // worker threads (e.g. ForkJoinPool continuations) as well as the owner thread;
            // a confined arena would throw WrongThreadException there. All accesses remain
            // serialized by the journal monitor and close runs under it.
            Arena arena = Arena.ofShared();
            MethodHandle close = null;
            long openedHandle = 0L;
            try {
                Linker linker = Linker.nativeLinker();
                SymbolLookup kernel32 = SymbolLookup.libraryLookup("kernel32.dll", arena);
                MethodHandle create = linker.downcallHandle(kernel32.findOrThrow("CreateFileW"),
                        FunctionDescriptor.of(ValueLayout.ADDRESS,
                                ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS));
                MethodHandle getInfo = linker.downcallHandle(
                        kernel32.findOrThrow("GetFileInformationByHandle"),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS, ValueLayout.ADDRESS));
                MethodHandle getSize = linker.downcallHandle(
                        kernel32.findOrThrow("GetFileSizeEx"),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS, ValueLayout.ADDRESS));
                MethodHandle setPointer = linker.downcallHandle(
                        kernel32.findOrThrow("SetFilePointerEx"),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.ADDRESS,
                                ValueLayout.JAVA_INT));
                MethodHandle read = linker.downcallHandle(
                        kernel32.findOrThrow("ReadFile"),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS, ValueLayout.ADDRESS));
                MethodHandle write = linker.downcallHandle(
                        kernel32.findOrThrow("WriteFile"),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS, ValueLayout.ADDRESS));
                MethodHandle flush = linker.downcallHandle(
                        kernel32.findOrThrow("FlushFileBuffers"),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
                close = linker.downcallHandle(kernel32.findOrThrow("CloseHandle"),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
                MemorySegment pathSegment = arena.allocateFrom(
                        path.toAbsolutePath().toString(), StandardCharsets.UTF_16LE);
                MemorySegment handleSegment = (MemorySegment) create.invokeExact(pathSegment,
                        GENERIC_READ_ACCESS | GENERIC_WRITE_ACCESS, FILE_SHARE_READ_WRITE,
                        MemorySegment.NULL, disposition, FILE_ATTRIBUTE_NORMAL_VALUE,
                        MemorySegment.NULL);
                openedHandle = handleSegment.address();
                if (openedHandle == 0L || openedHandle == INVALID_HANDLE_ADDRESS) {
                    throw new IOException("journal handle open failed");
                }
                WindowsHandleIdentity openedIdentity =
                        readHandleIdentity(getInfo, openedHandle, arena);
                return new WindowsJournalHandle(arena, getInfo, getSize, setPointer, read,
                        write, flush, close, openedHandle, openedIdentity);
            } catch (Throwable ex) {
                if (ex instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                closeHandleQuietly(close, openedHandle);
                try {
                    arena.close();
                } catch (Throwable ignored) {
                    // Cleanup only; the failure below is what the journal acts on.
                }
                if (ex instanceof IOException ioException) {
                    throw ioException;
                }
                throw new IOException("journal handle unavailable", ex);
            }
        }

        @Override
        public Object boundIdentity() {
            return identity;
        }

        @Override
        public Object currentIdentity() throws IOException {
            ensureOpen();
            // Re-read from this same held handle (never from the path, never a probe).
            // The info buffer uses a fresh confined arena so this works on the calling
            // thread (incl. async workers); the lookup arena stays held for the lifetime.
            try (Arena callArena = Arena.ofConfined()) {
                return readHandleIdentity(getFileInformationByHandle, handleAddress, callArena);
            }
        }

        @Override
        public long size() throws IOException {
            ensureOpen();
            try (Arena callArena = Arena.ofConfined()) {
                MemorySegment sizeSegment = callArena.allocate(8L, 8L);
                int result;
                try {
                    result = (int) getFileSizeEx.invokeExact(
                            MemorySegment.ofAddress(handleAddress), sizeSegment);
                } catch (Throwable ex) {
                    if (ex instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    throw new IOException("journal handle size unavailable", ex);
                }
                if (result == 0) {
                    throw new IOException("journal handle size unavailable");
                }
                return sizeSegment.get(LITTLE_ENDIAN_LONG, 0L);
            }
        }

        @Override
        public byte[] readAll() throws IOException {
            ensureOpen();
            long total = size();
            if (total < 0L || total > Integer.MAX_VALUE) {
                throw new IOException("journal handle size unavailable");
            }
            if (total == 0L) {
                return new byte[0];
            }
            byte[] out = new byte[(int) total];
            try (Arena callArena = Arena.ofConfined()) {
                MemorySegment buffer = callArena.allocate(total, 1L);
                seekTo(0L);
                MemorySegment bytesReadSegment = callArena.allocate(4L, 4L);
                long position = 0L;
                while (position < total) {
                    int chunk = (int) Math.min(8192L, total - position);
                    int result;
                    try {
                        result = (int) readFile.invokeExact(
                                MemorySegment.ofAddress(handleAddress),
                                buffer.asSlice(position, chunk), chunk,
                                bytesReadSegment, MemorySegment.NULL);
                    } catch (Throwable ex) {
                        if (ex instanceof InterruptedException) {
                            Thread.currentThread().interrupt();
                        }
                        throw new IOException("journal handle read failed", ex);
                    }
                    if (result == 0) {
                        throw new IOException("journal handle read failed");
                    }
                    int read = bytesReadSegment.get(LITTLE_ENDIAN_INT, 0L);
                    if (read <= 0) {
                        throw new IOException("journal handle read failed");
                    }
                    for (int i = 0; i < read; i++) {
                        out[(int) position + i] = buffer.get(ValueLayout.JAVA_BYTE, position + i);
                    }
                    position += read;
                }
            }
            return out;
        }

        @Override
        public void writeAt(long offset, byte[] bytes) throws IOException {
            ensureOpen();
            if (bytes.length == 0) {
                return;
            }
            try (Arena callArena = Arena.ofConfined()) {
                seekTo(offset);
                MemorySegment buffer = callArena.allocate(bytes.length, 1L);
                MemorySegment.copy(bytes, 0, buffer, ValueLayout.JAVA_BYTE, 0, bytes.length);
                MemorySegment bytesWrittenSegment = callArena.allocate(4L, 4L);
                int writtenTotal = 0;
                while (writtenTotal < bytes.length) {
                    int chunk = bytes.length - writtenTotal;
                    int result;
                    try {
                        result = (int) writeFile.invokeExact(
                                MemorySegment.ofAddress(handleAddress),
                                buffer.asSlice(writtenTotal, chunk), chunk,
                                bytesWrittenSegment, MemorySegment.NULL);
                    } catch (Throwable ex) {
                        if (ex instanceof InterruptedException) {
                            Thread.currentThread().interrupt();
                        }
                        throw new IOException("journal handle write failed", ex);
                    }
                    if (result == 0) {
                        throw new IOException("journal handle write failed");
                    }
                    int written = bytesWrittenSegment.get(LITTLE_ENDIAN_INT, 0L);
                    if (written <= 0) {
                        throw new IOException("journal handle write failed");
                    }
                    writtenTotal += written;
                }
            }
        }

        @Override
        public void flush() throws IOException {
            ensureOpen();
            int result;
            try {
                result = (int) flushFileBuffers.invokeExact(
                        MemorySegment.ofAddress(handleAddress));
            } catch (Throwable ex) {
                if (ex instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                throw new IOException("journal handle flush failed", ex);
            }
            if (result == 0) {
                throw new IOException("journal handle flush failed");
            }
        }

        private void seekTo(long offset) throws IOException {
            int result;
            try {
                result = (int) setFilePointerEx.invokeExact(
                        MemorySegment.ofAddress(handleAddress), offset,
                        MemorySegment.NULL, FILE_BEGIN_MOVE_METHOD);
            } catch (Throwable ex) {
                if (ex instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                throw new IOException("journal handle seek failed", ex);
            }
            if (result == 0) {
                throw new IOException("journal handle seek failed");
            }
        }

        private void ensureOpen() throws IOException {
            if (handleClosed) {
                throw new IOException("journal handle closed");
            }
        }

        @Override
        public void close() {
            if (handleClosed) {
                return;
            }
            handleClosed = true;
            // CloseHandle return value is received (best-effort release; the journal
            // fails closed on any real problem observed before close).
            int closeResult = 0;
            if (closeHandle != null && handleAddress != 0L
                    && handleAddress != INVALID_HANDLE_ADDRESS) {
                try {
                    closeResult = (int) closeHandle.invokeExact(
                            MemorySegment.ofAddress(handleAddress));
                } catch (Throwable ignored) {
                    closeResult = 0;
                }
            }
            try {
                arena.close();
            } catch (Throwable ignored) {
                // The handle is already closed above; arena release is best-effort here.
            }
        }

        private static WindowsHandleIdentity readHandleIdentity(MethodHandle getInfo,
                long handleAddress, Arena arena) throws IOException {
            MemorySegment info = arena.allocate(BY_HANDLE_FILE_INFORMATION_BYTES, 8L);
            int result;
            try {
                result = (int) getInfo.invokeExact(MemorySegment.ofAddress(handleAddress), info);
            } catch (Throwable ex) {
                if (ex instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                throw new IOException("journal handle identity unavailable", ex);
            }
            if (result == 0) {
                throw new IOException("journal handle identity unavailable");
            }
            long volume = info.get(LITTLE_ENDIAN_INT, VOLUME_SERIAL_OFFSET) & 0xFFFF_FFFFL;
            long indexHigh = info.get(LITTLE_ENDIAN_INT, FILE_INDEX_HIGH_OFFSET) & 0xFFFF_FFFFL;
            long indexLow = info.get(LITTLE_ENDIAN_INT, FILE_INDEX_LOW_OFFSET) & 0xFFFF_FFFFL;
            return new WindowsHandleIdentity(volume, indexHigh, indexLow);
        }

        private static void closeHandleQuietly(MethodHandle close, long handleAddress) {
            if (close == null || handleAddress == 0L
                    || handleAddress == INVALID_HANDLE_ADDRESS) {
                return;
            }
            try {
                int ignored = (int) close.invokeExact(MemorySegment.ofAddress(handleAddress));
            } catch (Throwable ignored) {
                // Best-effort handle release; callers fail closed on any real problem.
            }
        }
    }

    /**
     * Revalidates the established journal for paths that claim durable state without
     * appending (generation checks and idempotent replay branches): runtime alteration
     * or an unprovable handle-bound identity degrades this instance and returns {@code false}
     * instead of trusting the in-memory mirror. Caller must hold the journal monitor.
     */
    private boolean verifyEstablishedRuntimeLocked() {
        if (degraded || closed || !established) {
            return false;
        }
        String failure = runtimeIntegrityFailureLocked();
        if (failure == null) {
            return true;
        }
        degradeLocked(failure, !failure.startsWith("marker-"));
        return false;
    }

    /**
     * Read-only revalidation of the established journal before an append, entirely through
     * the single held real handle. Returns a fixed failure reason, or {@code null} when the
     * same handle still yields the bound identity (a missing handle or an unreadable /
     * different same-handle identity is {@code identity-unbound}) and the content read
     * through that handle is byte-identical to the tracked durable state
     * (size + SHA-256 over the consumed prefix + header) and the marker is in normal
     * form, no legacy pending {@code .tmp} and no {@code .next} staging file is present
     * ({@code unconfirmed-tail}), and no tri-state lookup is {@code UNKNOWN}
     * ({@code file-state-unknown}). Never creates, deletes or repairs anything. Caller
     * must hold the journal monitor.
     */
    private String runtimeIntegrityFailureLocked() {
        if (!established) {
            return "journal-not-established";
        }
        // Dot 受付244d64ef: tri-state fences at any pre-write / generation / replay
        // revalidation. A legacy .tmp present is unconfirmed-tail evidence (foreign, or
        // left by an older build's unconfirmed append); an UNKNOWN state for .tmp or the
        // journal is file-state-unknown, never decided absent. Dot 受付2e7a8185 P1: a
        // .next present (or UNKNOWN) fences exactly the same way — this instance's own
        // transient .next exists only inside the atomic restore, after the last
        // runtime revalidation and before the commit move, never at a point where this
        // method runs. A pending-form marker is detected by
        // markerIntegrityFailureLocked() below in the same check order as before
        // (journal content/identity first, marker last). appendAndApply calls this only
        // BEFORE rewriting its own pending marker; after the rewrite it uses the
        // individual pending-marker/readback/identity checks instead, so its own
        // pending boundary is never mistaken for foreign evidence mid-append.
        FileState tmpState = lookupStateLocked(pendingFile);
        if (tmpState == FileState.UNKNOWN) {
            return "file-state-unknown";
        }
        if (tmpState == FileState.PRESENT) {
            return "unconfirmed-tail";
        }
        FileState nextState = lookupNextStateLocked();
        if (nextState == FileState.UNKNOWN) {
            return "file-state-unknown";
        }
        if (nextState == FileState.PRESENT) {
            return "unconfirmed-tail";
        }
        if (lookupStateLocked(file) == FileState.UNKNOWN) {
            return "file-state-unknown";
        }
        if (journalHandle == null) {
            return "identity-unbound";
        }
        if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)) {
            return "journal-missing-runtime";
        }
        byte[] bytes;
        try {
            bytes = journalHandle.readAll();
        } catch (IOException | RuntimeException ex) {
            return "journal-missing-runtime";
        }
        byte[] expectedHash;
        try {
            expectedHash = cloneDigest(consumedDigest).digest();
        } catch (RuntimeException ex) {
            return "journal-altered-runtime";
        }
        if (bytes.length != expectedSize
                || !MessageDigest.isEqual(expectedHash, sha256(bytes))
                || !startsWithHeader(bytes)) {
            return "journal-altered-runtime";
        }
        String identityFailure = fileIdentityFailureLocked();
        if (identityFailure != null) {
            return identityFailure;
        }
        return markerIntegrityFailureLocked();
    }

    /**
     * Read-only normal-marker check: certainly present, regular, and exactly the
     * established normal content for this generation. A pending-form marker is
     * {@code unconfirmed-tail} (foreign evidence, never a normal marker); an UNKNOWN
     * lookup/read state is {@code file-state-unknown}; certain absence or a non-regular
     * marker is {@code marker-missing-runtime}; any other readable mismatch is
     * {@code marker-altered-runtime}. Never repairs anything.
     */
    private String markerIntegrityFailureLocked() {
        FileState markerState = lookupStateLocked(markerFile);
        if (markerState == FileState.UNKNOWN) {
            return "file-state-unknown";
        }
        if (markerState == FileState.ABSENT || !Files.isRegularFile(markerFile)
                || Files.isSymbolicLink(markerFile)) {
            return "marker-missing-runtime";
        }
        String markerText;
        try {
            markerText = Files.readString(markerFile, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException ex) {
            return "file-state-unknown";
        }
        MarkerParse parsed = parseMarker(markerText);
        if (parsed.kind() == MarkerKind.PENDING) {
            return "unconfirmed-tail";
        }
        if (parsed.kind() == MarkerKind.INVALID
                || !Objects.equals(parsed.token(), initToken)) {
            return "marker-altered-runtime";
        }
        return null;
    }

    /**
     * Mid-append pending-marker check (Dot 受付244d64ef step 4): the marker must still be
     * byte-exactly this append's pending form. UNKNOWN lookup/read states are
     * {@code file-state-unknown}; certain absence or any content mismatch (foreign
     * normal/junk/other-pending rewrite) is {@code marker-altered-runtime}. The marker
     * is only inspected here, never restored.
     */
    private String pendingMarkerIntegrityFailureLocked(byte[] expectedPendingContent) {
        FileState markerState = lookupStateLocked(markerFile);
        if (markerState == FileState.UNKNOWN) {
            return "file-state-unknown";
        }
        if (markerState == FileState.ABSENT || !Files.isRegularFile(markerFile)
                || Files.isSymbolicLink(markerFile)) {
            return "marker-altered-runtime";
        }
        byte[] markerBytes;
        try {
            markerBytes = Files.readAllBytes(markerFile);
        } catch (IOException | RuntimeException ex) {
            return "file-state-unknown";
        }
        return Arrays.equals(expectedPendingContent, markerBytes)
                ? null : "marker-altered-runtime";
    }

    /**
     * Journal-level exact read-back after a marker rewrite (Dot 受付244d64ef): the
     * marker must certainly be present, regular/non-symlink, and byte-identical to the
     * content just rewritten, independent of how the rewrite store reported its own
     * verification. Throws {@link IOException} on any unverified state.
     */
    private void verifyMarkerExactLocked(byte[] expectedContent) throws IOException {
        if (lookupStateLocked(markerFile) != FileState.PRESENT
                || !Files.isRegularFile(markerFile) || Files.isSymbolicLink(markerFile)
                || !Arrays.equals(expectedContent, Files.readAllBytes(markerFile))) {
            throw new IOException("marker rewrite unverified");
        }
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

    private static void writeFully(FileChannel channel, byte[] bytes) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }
    }

    /**
     * Best-effort durability of the journal file's directory entry after first creation. Some
     * platforms (Windows) do not support directory fsync; the file data itself is always forced
     * before this runs, so a failure here never turns a durable creation into a false one.
     */
    private void syncParentDirectoryBestEffort() {
        syncDirectoryBestEffort(file.getParent());
    }

    private static void syncDirectoryBestEffort(Path parent) {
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
     * Adopts a journal that appeared after load only when it is exactly pristine (header-only,
     * or header+INIT only) <em>and</em> its bound marker is already present (verified, never
     * backfilled on absence alone — Dot 受付65da006d mirrors load(): a certainly-absent marker
     * degrades as {@code marker-missing-current} / {@code marker-missing-legacy} with no
     * adoption), then starts tracking its digest. Anything else (empty file, foreign content,
     * marker-only, non-regular path) degrades as runtime alteration: initialization is never
     * a repair path for established damage.
     * Caller must hold the journal monitor; the journal is neither established nor degraded.
     */
    private boolean adoptPristineHeaderOnlyLocked() {
        // Dot 受付244d64ef: adoption is a creation-like publication, so strict tri-state
        // fences it exactly like a true-first-run creation. UNKNOWN states degrade as
        // file-state-unknown; a pending-form marker, a legacy .tmp or a .next staging
        // file (Dot 受付2e7a8185 P1) fences it as unconfirmed-tail: no pristine
        // adoption, no marker backfill, no pending/next deletion/restore, journal left
        // untouched. When the journal now present is a certainly-present regular
        // (non-symlink) file, open it through the one real handle and let
        // degradeLocked make the preservation copy (mirror of load()).
        FileState journalState = lookupStateLocked(file);
        FileState markerState = lookupStateLocked(markerFile);
        FileState tmpState = lookupStateLocked(pendingFile);
        FileState nextState = lookupNextStateLocked();
        if (journalState == FileState.UNKNOWN || markerState == FileState.UNKNOWN
                || tmpState == FileState.UNKNOWN || nextState == FileState.UNKNOWN) {
            LOGGER.log(Level.WARNING, "Cooking operation journal initialization refused: "
                    + "file state unknown (file-state-unknown); operation writes refused");
            degradeLocked("file-state-unknown",
                    tryEstablishHandleForPreserveLocked(journalState));
            return false;
        }
        boolean markerPending = false;
        if (markerState == FileState.PRESENT && Files.isRegularFile(markerFile)
                && !Files.isSymbolicLink(markerFile)) {
            try {
                markerPending = parseMarker(Files.readString(markerFile,
                        StandardCharsets.UTF_8)).kind() == MarkerKind.PENDING;
            } catch (IOException | RuntimeException ignored) {
                // An unreadable marker is not a readable pending boundary; the marker
                // verification in verifyMarkerLocked() below still fails closed.
                markerPending = false;
            }
        }
        if (tmpState == FileState.PRESENT || markerPending
                || nextState == FileState.PRESENT) {
            LOGGER.log(Level.WARNING, "Cooking operation journal initialization refused: "
                    + "pending append boundary present (unconfirmed-tail); "
                    + "operation writes refused");
            degradeLocked("unconfirmed-tail",
                    tryEstablishHandleForPreserveLocked(journalState));
            return false;
        }
        if (journalState != FileState.PRESENT || !Files.isRegularFile(file)
                || Files.isSymbolicLink(file)) {
            LOGGER.log(Level.WARNING, "Cooking operation journal initialization refused: "
                    + "journal missing, non-regular, or marker-only; operation writes refused");
            degradeLocked(markerState == FileState.PRESENT
                    && journalState == FileState.ABSENT
                    ? "missing-journal" : "journal-altered-runtime", false);
            return false;
        }
        // Dot 受付e0986325: open the existing journal through its one real handle first,
        // verify pristine content through that same handle, then verify its present marker.
        if (!establishJournalHandleLocked()) {
            degradeLocked("exclusive-guard-failed", true);
            return false;
        }
        byte[] bytes;
        try {
            bytes = journalHandle.readAll();
        } catch (IOException | RuntimeException ex) {
            degradeLocked("journal-altered-runtime", false);
            return false;
        }
        byte[] headerBytes = (HEADER + "\n").getBytes(StandardCharsets.UTF_8);
        String token = null;
        if (!Arrays.equals(bytes, headerBytes)) {
            token = parsePristineInitToken(bytes, headerBytes);
            if (token == null) {
                LOGGER.log(Level.WARNING, "Cooking operation journal initialization refused: "
                        + "pre-existing journal is not the pristine header/INIT-only file; "
                        + "operation writes refused");
                degradeLocked("journal-altered-runtime", false);
                return false;
            }
        }
        initToken = token;
        expectedSize = bytes.length;
        expectedExists = true;
        consumedDigest = newSha256Digest();
        consumedDigest.update(bytes);
        fileExistedAtLoad = true;
        // Dot 受付65da006d + 受付f9492460: pristine adoption verifies a present bound marker
        // only, through verifyMarkerLocked() -- a verification-only path on which no
        // CREATE_NEW exists at all. A certainly-absent marker is never backfilled for a
        // pre-existing journal (mirrors load()), and a marker that disappears or turns
        // UNKNOWN between these checks and verification likewise creates and adopts
        // nothing: MISSING degrades here by generation, FAILED fails closed.
        if (lookupStateLocked(markerFile) == FileState.ABSENT) {
            String missingReason = token != null
                    ? "marker-missing-current" : "marker-missing-legacy";
            LOGGER.log(Level.WARNING, "Cooking operation journal initialization refused: "
                    + "existence marker missing (" + missingReason
                    + "); operation writes refused");
            degradeLocked(missingReason, true);
            return false;
        }
        MarkerVerification markerVerification = verifyMarkerLocked();
        if (markerVerification == MarkerVerification.MISSING) {
            String missingReason = token != null
                    ? "marker-missing-current" : "marker-missing-legacy";
            LOGGER.log(Level.WARNING, "Cooking operation journal initialization refused: "
                    + "existence marker missing (" + missingReason
                    + "); operation writes refused");
            degradeLocked(missingReason, true);
            return false;
        }
        if (markerVerification != MarkerVerification.VERIFIED) {
            degradeLocked("marker-init-failed", true);
            return false;
        }
        established = true;
        return true;
    }

    /** Exact header+INIT token of a pristine created file, or {@code null} when not pristine. */
    private static String parsePristineInitToken(byte[] bytes, byte[] headerBytes) {
        if (bytes.length <= headerBytes.length) {
            return null;
        }
        for (int i = 0; i < headerBytes.length; i++) {
            if (bytes[i] != headerBytes[i]) {
                return null;
            }
        }
        String rest = new String(bytes, headerBytes.length,
                bytes.length - headerBytes.length, StandardCharsets.UTF_8);
        String prefix = TYPE_INIT + "\t";
        if (!rest.startsWith(prefix) || !rest.endsWith("\n") || rest.indexOf('\n') != rest.length() - 1) {
            return null;
        }
        String candidate = rest.substring(prefix.length(), rest.length() - 1);
        return isValidOpId(candidate) ? candidate : null;
    }

    /**
     * Creates the existence marker durably for the current generation token -- the ONLY
     * marker {@code CREATE_NEW} in this journal (Dot 受付f9492460). Reached solely from
     * the proven true-first-run creation branch of {@link #initializeDurably()} after
     * this very instance created the journal itself (both files certainly absent at that
     * branch's tri-state check), so a certainly-absent marker here is first-run material,
     * never a pre-existing journal's missing marker. A marker that raced into existence
     * meanwhile is only verified, never overwritten. Dot 受付244d64ef: never create or
     * verify over a legacy {@code .tmp}, a {@code .next} staging file (present or
     * UNKNOWN), or an UNKNOWN marker tri-state -- callers degrade on this false result.
     */
    private boolean createMarkerLocked() {
        if (lookupStateLocked(pendingFile) != FileState.ABSENT) {
            return false; // .tmp present or state unknown: never create over it
        }
        if (lookupNextStateLocked() != FileState.ABSENT) {
            return false; // .next present or state unknown: never create over it
        }
        FileState markerState = lookupStateLocked(markerFile);
        if (markerState == FileState.UNKNOWN) {
            return false; // absence is not certain: never create
        }
        String expected = markerContentFor(initToken);
        try {
            if (markerState == FileState.PRESENT) {
                return verifyPresentMarkerBoundLocked();
            }
            try (FileChannel channel = FileChannel.open(markerFile,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                writeFully(channel, expected.getBytes(StandardCharsets.UTF_8));
                // The marker is a separate file (not the journal handle): force it directly.
                channel.force(true);
            }
            syncParentDirectoryBestEffort();
            boolean verified = Files.isRegularFile(markerFile)
                    && expected.equals(Files.readString(markerFile, StandardCharsets.UTF_8));
            if (verified) {
                markerExistedAtLoad = true;
            }
            return verified;
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Failed to create cooking operation journal existence "
                    + "marker (" + ex.getClass().getSimpleName() + ")");
            return false;
        }
    }

    /** Verification-only marker outcome for pre-existing journals (Dot 受付f9492460). */
    private enum MarkerVerification {
        VERIFIED,
        MISSING,
        FAILED
    }

    /**
     * Verifies (never creates or backfills) the existence marker of a pre-existing
     * journal (Dot 受付f9492460): this is the only marker path of pristine adoption, and
     * it holds no {@code CREATE_NEW} at all -- a marker that turns ABSENT or UNKNOWN
     * after the adoption checks likewise creates and adopts nothing.
     * {@link MarkerVerification#MISSING} degrades as {@code marker-missing-current} /
     * {@code marker-missing-legacy} by generation token; {@link MarkerVerification#FAILED}
     * (UNKNOWN, unreadable/invalid/mismatched marker,
     * or a {@code .tmp}/{@code .next} sibling present or UNKNOWN) fails closed.
     */
    private MarkerVerification verifyMarkerLocked() {
        if (lookupStateLocked(pendingFile) != FileState.ABSENT
                || lookupNextStateLocked() != FileState.ABSENT) {
            return MarkerVerification.FAILED;
        }
        FileState markerState = lookupStateLocked(markerFile);
        if (markerState == FileState.ABSENT) {
            return MarkerVerification.MISSING;
        }
        if (markerState == FileState.UNKNOWN) {
            return MarkerVerification.FAILED;
        }
        try {
            return verifyPresentMarkerBoundLocked()
                    ? MarkerVerification.VERIFIED : MarkerVerification.FAILED;
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Failed to verify cooking operation journal existence "
                    + "marker (" + ex.getClass().getSimpleName() + ")");
            return MarkerVerification.FAILED;
        }
    }

    /** Exact-token verification of a certainly-present marker; reads it as-is, writes nothing. */
    private boolean verifyPresentMarkerBoundLocked() throws IOException {
        if (!Files.isRegularFile(markerFile) || Files.isSymbolicLink(markerFile)) {
            return false; // a non-regular marker is not proof of anything
        }
        MarkerParse parsed = parseMarker(
                Files.readString(markerFile, StandardCharsets.UTF_8));
        return parsed.kind() != MarkerKind.PENDING
                && parsed.kind() != MarkerKind.INVALID
                && Objects.equals(parsed.token(), initToken);
    }

    private static OperationRecord withStatus(OperationRecord record, OperationStatus status,
            String reasonCode) {
        return new OperationRecord(record.opId(), record.parentOpId(), record.stage(),
                record.kind(), record.chargeKey(), record.refundKey(), record.fixedKey(),
                record.playerUuid(), record.itemKey(), record.coins(), record.createdAtMs(),
                status, reasonCode, record.compensatedBy());
    }

    private OperationStatus effectiveStatusLocked(OperationRecord record) {
        return switch (record.status()) {
            case CONFIRMED, DENIED, UNKNOWN, COMPENSATED -> record.status();
            case ACCEPTED, PROCESSING -> {
                if (degraded || closed) {
                    yield OperationStatus.UNKNOWN;
                }
                if (record.status() == OperationStatus.PROCESSING
                        && !sessionProcessingOps.contains(record.opId())) {
                    yield OperationStatus.UNKNOWN;
                }
                yield record.status();
            }
        };
    }

    private OperationRecord effectiveRecordLocked(OperationRecord record) {
        OperationStatus effective = effectiveStatusLocked(record);
        if (effective == record.status()) {
            return record;
        }
        String reason;
        if (record.status() == OperationStatus.PROCESSING
                && REASON_REFUND_PENDING.equals(record.reasonCode())) {
            reason = REASON_REFUND_PENDING; // pending-not-sent stays distinguishable after restart
        } else if (record.status() == OperationStatus.PROCESSING) {
            reason = "PROCESSING_RESTART";
        } else {
            reason = "OPS_DEGRADED";
        }
        return withStatus(record, effective, reason);
    }

    private synchronized void degradeLocked(String reason, boolean preserve) {
        if (degraded) {
            return;
        }
        degraded = true;
        issue = reason;
        Path preserved = preserve ? preserveCorruptOriginal() : null;
        LOGGER.log(Level.SEVERE, "Cooking operation journal is degraded (" + reason
                + "); operation writes refused"
                + (preserved != null ? "; preservation copy created" : ""));
    }

    /**
     * Non-overwriting, verified preservation copy: {@code CREATE_NEW} candidates only, size +
     * SHA-256 verified against the source generation, and an unverified copy of our own making
     * is removed. The source journal is read only through the one held real handle (Dot
     * 受付e0986325 — no path-based journal read); without a handle no copy is attempted.
     * Returns {@code null} on any failure; degradation is never lifted by it.
     */
    private Path preserveCorruptOriginal() {
        Path source = file;
        try {
            if (journalHandle == null) {
                return null;
            }
            if (lookupStateLocked(source) != FileState.PRESENT || Files.isDirectory(source)
                    || Files.isSymbolicLink(source)) {
                return null;
            }
            byte[] sourceBytes = journalHandle.readAll();
            byte[] sourceHash = sha256(sourceBytes);
            for (int attempt = 0; attempt < 100; attempt++) {
                String base = source.getFileName().toString() + ".corrupt-"
                        + System.currentTimeMillis();
                Path candidate = source.resolveSibling(base);
                int seq = 1;
                while (Files.exists(candidate)) {
                    candidate = source.resolveSibling(base + "-" + seq);
                    seq++;
                }
                try {
                    Files.write(candidate, sourceBytes,
                            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                } catch (FileAlreadyExistsException exists) {
                    continue;
                }
                byte[] copyBytes = Files.readAllBytes(candidate);
                byte[] sourceAgain = journalHandle.readAll();
                boolean verified = copyBytes.length == sourceBytes.length
                        && MessageDigest.isEqual(sourceHash, sha256(copyBytes))
                        && Arrays.equals(sourceBytes, sourceAgain);
                if (verified) {
                    return candidate;
                }
                try {
                    Files.deleteIfExists(candidate);
                } catch (RuntimeException ignored) {
                    // Best-effort cleanup of our own unverified copy.
                }
                return null;
            }
            return null;
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "Failed to create preservation copy of degraded cooking "
                    + "operation journal (" + ex.getClass().getSimpleName() + ")");
            return null;
        }
    }

    private static OperationRecord requireOperation(Map<String, OperationRecord> parsed, String opId) {
        OperationRecord existing = parsed.get(opId);
        if (existing == null) {
            throw new IllegalArgumentException("operation transition for an unknown operation id");
        }
        return existing;
    }

    private static void requireParts(String[] parts, int expected) {
        if (parts.length != expected) {
            throw new IllegalArgumentException("operation journal line field count");
        }
    }

    private static boolean isValidOpId(String opId) {
        UUID parsed = tryParseUuid(opId);
        return parsed != null && opId.equals(parsed.toString());
    }

    private static boolean isValidKindToken(String kind) {
        return kind != null && kind.matches("[A-Z][A-Z0-9_]*") && kind.length() <= 32;
    }

    private static boolean isValidReasonCode(String reasonCode) {
        return reasonCode != null && reasonCode.matches("[A-Z][A-Z0-9_]*")
                && reasonCode.length() <= 48;
    }

    private static boolean isValidOptionalKey(String value) {
        return value != null && !value.isBlank() && !value.contains("\t") && !value.contains("\n")
                && !value.contains("\r");
    }

    private static boolean isValidPlayerField(String value) {
        return "-".equals(value) || isValidOpId(value);
    }

    private static boolean isValidParentField(String value) {
        return "-".equals(value) || isValidOpId(value);
    }

    private static String requireValidOpIdField(String raw) {
        String value = unescapeStrict(raw);
        if (!isValidOpId(value)) {
            throw new IllegalArgumentException("invalid operation id");
        }
        return value;
    }

    private static String requireParentField(String raw) {
        String value = unescapeStrict(raw);
        if (!"-".equals(value) && !isValidOpId(value)) {
            throw new IllegalArgumentException("invalid parent operation id");
        }
        return value;
    }

    private static String requireKindField(String raw) {
        if (!isValidKindToken(raw)) {
            throw new IllegalArgumentException("invalid operation kind");
        }
        return raw;
    }

    private static String requireReasonCodeField(String raw) {
        if (!isValidReasonCode(raw)) {
            throw new IllegalArgumentException("invalid operation reason code");
        }
        return raw;
    }

    private static String requireOptionalKeyField(String raw) {
        if ("-".equals(raw)) {
            return "-";
        }
        return requireNonBlankField(raw);
    }

    private static String requirePlayerField(String raw) {
        if ("-".equals(raw)) {
            return "-";
        }
        String value = unescapeStrict(raw);
        if (!isValidOpId(value)) {
            throw new IllegalArgumentException("invalid operation player uuid");
        }
        return value;
    }

    private static String requireNonBlankField(String raw) {
        String value = unescapeStrict(raw);
        if (value.isBlank()) {
            throw new IllegalArgumentException("blank field");
        }
        return value;
    }

    private static long parseCanonicalLongChecked(String raw) {
        long value = Long.parseLong(raw);
        if (!raw.equals(String.valueOf(value))) {
            throw new IllegalArgumentException("non-canonical numeric field");
        }
        return value;
    }

    private static UUID tryParseUuid(String key) {
        try {
            return UUID.fromString(key);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static boolean sameIdentity(Object first, Object second) {
        return Objects.equals(first, second)
                || (first != null && second != null && first.equals(second));
    }

    private static MessageDigest newSha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static MessageDigest cloneDigest(MessageDigest digest) {
        try {
            return (MessageDigest) digest.clone();
        } catch (CloneNotSupportedException ex) {
            throw new IllegalStateException("SHA-256 clone unavailable", ex);
        }
    }

    private static byte[] sha256(byte[] bytes) {
        return newSha256Digest().digest(bytes);
    }

    private static String escape(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '\t' -> sb.append("\\t");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String unescape(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < raw.length()) {
                char next = raw.charAt(++i);
                switch (next) {
                    case 't' -> sb.append('\t');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    default -> sb.append(next);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String unescapeStrict(String raw) {
        String value = unescape(raw);
        if (!escape(value).equals(raw)) {
            throw new IllegalArgumentException("non-canonical escaped field");
        }
        return value;
    }
}
