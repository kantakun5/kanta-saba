package dev.fugu.cooking.db;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Local append-only durability journal (R2-P1-1 / R2-P1-3): a UTF-8, tab-separated
 * JSON-lines-style log sitting next to {@code cooking.db} that records delivery progress,
 * completed deliveries, and unresolved AI charge / refund obligations.
 *
 * <p>Every append is flushed with {@code FileChannel.force(true)} so the entry reaches disk
 * before the call returns, and the in-memory mirror is updated only after that succeeds.
 * Corrupt lines are skipped with a {@code WARNING} instead of failing the load, but they mark
 * the load incomplete (see below).
 *
 * <p>R3-P2-1: re-reads are incremental ({@link #syncFromFileLocked()} tracks the byte offset
 * and mtime already consumed, so an unchanged file costs zero disk reads and an externally
 * grown file costs one re-read whose consumed prefix is proven byte-exact before its tail
 * is applied), the maximum numeric delivery id is maintained as an O(1) running
 * high-water mark (also persisted as a {@code HIGH_WATER} line), resolved charge/refund
 * payloads are dropped from memory immediately, and {@link #compact} rewrites the file
 * atomically keeping only entries that are still live in the database plus the high-water
 * mark — so finished history can neither grow without bound nor lose the replay guard for a
 * completed delivery whose DB row delete failed, nor ever allow a delivery id to be reused.
 *
 * <p>B-271 (LCO01, revised §3.2/§7.2): the journal file generation this instance has verified
 * is frozen as soon as any anomaly is detected — a stat/read failure, a short read, the
 * verified file disappearing / being replaced / shrinking, a tail that is not closed by a
 * newline, strict-UTF-8 malformation, or a corrupt / unknown / duplicate / semantically
 * inconsistent / non-canonically encoded line. A frozen or otherwise incomplete generation is
 * never un-frozen by a later incremental sync or no-op, and {@link #compact} permanently
 * refuses to rewrite it in this instance (it re-verifies the same generation immediately
 * before replacing, and creates no temporary file while incomplete). Appends are allowed only
 * after re-proving that the stable same file was read to its end, is newline-closed, and its
 * consumed bytes are an exact prefix (size + SHA-256 + file identity); independent complete
 * lines may then be appended even when completed corrupt lines exist, but resolution markers
 * (charge/refund resolved, delivery completed) are refused while the load is incomplete, and
 * every append is refused after an identity/read freeze. Void-era charge/refund APIs now
 * return {@code boolean} and update memory only after a successful fsynced append. Those
 * limited appends are strictly post-convergence records of effects that already happened
 * (caller-attested handovers/obligations): they never create a new operation, a
 * compensation send, or send permission, never mint ACCEPTED/PROCESSING state (that lives
 * only in {@link CookingOperationJournal}), and never lift the incomplete/blocked state —
 * dependent sends stay refused at the DB-level lifecycle gate until a repaired restart.
 *
 * <p>B-271 revised §8.3 (downgrade protection): this journal keeps <b>only</b> its
 * pre-existing legacy record types ({@code DELIVERY_PROG} / {@code DELIVERY_DONE} /
 * {@code PENDING_DELIVERY} / {@code HIGH_WATER} / {@code AI_CHARGE} /
 * {@code AI_CHARGE_RESOLVED} / {@code REFUND} / {@code REFUND_RESOLVED}). No operation
 * lifecycle lines are ever written here: an old deployment's reader/compaction encountering
 * unknown {@code OP_*} lines in this file could silently lose them, so the operation
 * lifecycle lives in the separate append-only {@link CookingOperationJournal} file
 * ({@code cooking-durability-ops.tsv}), which legacy readers never open. Any {@code OP_*}
 * (or otherwise unknown) line found in <i>this</i> file is therefore treated as an unknown
 * record: the generation freezes, compaction is refused, and the original bytes are kept —
 * never silently dropped. A failed append write/fsync freeze is never auto-retried.
 *
 * <p>B-271 revised §8.3 (legal repeats vs illegal duplicates): in pre-existing legacy
 * files, repeated {@code DELIVERY_PROG} lines for the same key before completion and
 * repeated {@code DELIVERY_DONE} lines (like repeated resolved markers) are the legacy
 * writer's idempotent shape: they stay readable (progress keeps the maximum recorded
 * count, completion is a set), do not count as corrupt, and do not freeze compaction. A
 * repeat evidences only the already-recorded effect — never a new handover in the
 * current run. By contrast a {@code DELIVERY_PROG} after that key's {@code DELIVERY_DONE},
 * a duplicate entity line ({@code PENDING_DELIVERY}/{@code AI_CHARGE}/{@code REFUND}) for
 * an already-seen key, an entity after its resolution marker, a non-canonical or negative
 * field, an unknown or post-version record type, or a torn tail is an illegal
 * duplicate/inconsistency: the line is rejected whole, counted corrupt, the generation is
 * marked incomplete (sticky compaction refusal in this instance), and the original bytes
 * are preserved.
 */
public final class DurabilityJournal {
    private static final Logger LOGGER = Logger.getLogger(DurabilityJournal.class.getName());

    private static final String TYPE_DELIVERY_PROG = "DELIVERY_PROG";
    private static final String TYPE_DELIVERY_DONE = "DELIVERY_DONE";
    private static final String TYPE_PENDING_DELIVERY = "PENDING_DELIVERY";
    private static final String TYPE_HIGH_WATER = "HIGH_WATER";
    private static final String TYPE_AI_CHARGE = "AI_CHARGE";
    private static final String TYPE_AI_CHARGE_RESOLVED = "AI_CHARGE_RESOLVED";
    private static final String TYPE_REFUND = "REFUND";
    private static final String TYPE_REFUND_RESOLVED = "REFUND_RESOLVED";
    // B-271 revised §8.3: deliberately NO operation-lifecycle (OP_*) line types here.
    // Operation state lives in the separate CookingOperationJournal file so legacy
    // readers/compaction of this file can never erase lines they do not understand.

    private final Path journalPath;
    private final Map<String, Integer> deliveryProgress = new HashMap<>();
    private final Set<String> completedDeliveries = new HashSet<>();
    private final Map<String, CookingDatabase.PendingAiChargeRow> aiCharges = new LinkedHashMap<>();
    private final Set<String> resolvedAiCharges = new HashSet<>();
    private final Map<String, CookingDatabase.PendingRefundRow> refunds = new LinkedHashMap<>();
    private final Set<String> resolvedRefunds = new HashSet<>();
    private final Map<String, CookingDatabase.PendingDeliveryRow> fallbackDeliveries = new LinkedHashMap<>();
    private final Set<String> completedFallbackDeliveries = new HashSet<>();

    /** Running maximum over every numeric delivery id ever seen (R3-P2-1 high-water mark). */
    private long maxNumericDeliveryId = 0L;
    /** Byte offset up to which {@code journalPath} has been consumed by this instance. */
    private long lastReadOffset = 0L;
    /** Modification time observed at {@link #lastReadOffset}; {@code null} until first sync. */
    private FileTime lastFileMtime = null;
    /** Journal lines applied (appended + read) since the last compaction-sized file state. */
    private int totalAppliedLines = 0;
    /** Number of times bytes were actually read from disk by {@link #syncFromFileLocked()}. */
    private long fileReadCount = 0L;
    /** Test-only hook run after an append's force, before readback verification (B-271 P2-1). */
    private Runnable appendReadbackHookForTest;
    /**
     * Lines skipped as corrupt/invalid by this instance (unknown type, unparsable or
     * non-canonical fields, duplicates, semantic inconsistencies). Cumulative for the
     * lifetime of this instance: once positive, compaction stays blocked until a fresh
     * instance reads a repaired file completely (B-271 fail-closed).
     */
    private int corruptLineCount = 0;
    /** True when the most recent sync failed to stat/read/verify the journal file. */
    private boolean readFailure = false;
    /**
     * Sticky B-271 state: the verified generation is incomplete (corrupt/invalid lines were
     * skipped, or a read/identity anomaly froze it). Never cleared by a later sync/no-op in
     * this instance; while true, {@link #compact} and resolution-marker appends are refused.
     */
    private boolean generationIncomplete = false;
    /**
     * Sticky B-271 state: the file generation's identity/read integrity can no longer be
     * proven (disappearance, replacement, shrink, short/failed read, partial tail, failed
     * append write). While true, every append and compaction is refused in this instance and
     * syncs stop consuming bytes, so an unverified result/offset is never confirmed.
     */
    private boolean identityFrozen = false;
    /** File identity ({@code BasicFileAttributes.fileKey()}) of the consumed prefix, if known. */
    private Object verifiedFileKey = null;
    /** Whether a journal file existence was verified by this instance (even when empty). */
    private boolean verifiedExists = false;
    /** Running SHA-256 over exactly the consumed prefix bytes ({@link #lastReadOffset}). */
    private MessageDigest consumedDigest = newSha256Digest();
    /** Charge keys ever adopted as entity lines by this instance (duplicate detection). */
    private final Set<String> seenAiChargeKeys = new HashSet<>();
    /** Refund idempotency keys ever adopted as entity lines by this instance. */
    private final Set<String> seenRefundKeys = new HashSet<>();
    /** Pending-delivery ids ever adopted as entity lines by this instance. */
    private final Set<String> seenPendingDeliveryIds = new HashSet<>();

    public DurabilityJournal(Path journalPath) {
        this.journalPath = Objects.requireNonNull(journalPath, "journalPath").toAbsolutePath();
        try {
            Path parent = this.journalPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException ex) {
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=JOURNAL_DIR_CREATE_FAILED ex="
                    + ex.getClass().getSimpleName() + "; continuing with in-memory mirror only");
        }
        syncFromFileLocked();
    }

    public Path journalPath() {
        return journalPath;
    }

    public synchronized boolean appendDeliveryProgress(long deliveryId, int deliveredCount) {
        return appendDeliveryProgress(String.valueOf(deliveryId), deliveredCount);
    }

    /**
     * String-keyed variant: covers shop-purchase rows whose {@code pending_deliveries.id} is a
     * UUID string (not just numeric outbox ids). The key is escaped in the file format.
     * R5-P1-1: the in-memory mirror is updated only after the line is written and fsynced;
     * a disk failure returns {@code false} and polls nothing.
     */
    public synchronized boolean appendDeliveryProgress(String deliveryId, int deliveredCount) {
        String key = deliveryId == null ? "" : deliveryId;
        if (!isValidDeliveryKey(key)) {
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=DELIVERY_PROGRESS_INVALID_KEY");
            return false;
        }
        syncFromFileLocked();
        if (completedDeliveries.contains(key)) {
            // §8.3 latest: progress for an already-completed key is an illegal duplicate,
            // not a convergence record. Refuse without writing so a fresh reader never
            // meets DELIVERY_PROG after DELIVERY_DONE; the completion already on disk is
            // the authoritative record and this call is not evidence of a new handover.
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=DELIVERY_PROGRESS_AFTER_COMPLETION");
            return false;
        }
        int clamped = Math.max(0, deliveredCount);
        if (!appendLine(TYPE_DELIVERY_PROG + "\t" + escape(key) + "\t" + clamped, false)) {
            return false;
        }
        deliveryProgress.merge(key, clamped, Math::max);
        updateMaxNumericDeliveryId(key);
        return true;
    }

    public synchronized boolean appendDeliveryCompleted(long deliveryId) {
        return appendDeliveryCompleted(String.valueOf(deliveryId));
    }

    /**
     * String-keyed variant of {@link #appendDeliveryCompleted(long)}.
     * R5-P1-1: the in-memory mirror is updated only after the line is written and fsynced;
     * a disk failure returns {@code false} and polls nothing.
     */
    public synchronized boolean appendDeliveryCompleted(String deliveryId) {
        String key = deliveryId == null ? "" : deliveryId;
        if (!isValidDeliveryKey(key)) {
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=DELIVERY_COMPLETION_INVALID_KEY");
            return false;
        }
        syncFromFileLocked();
        if (completedDeliveries.contains(key)) {
            // Idempotent DONE (including a repeated legacy marker read from file): the
            // already-persisted completion is the convergence record. Returning true
            // here only converges that pre-existing effect; it is never evidence of a
            // new handover in this run (callers must still require their own handover,
            // receipt and PROCESSING op before counting a fresh effect).
            return true;
        }
        // DELIVERY_DONE is a resolution marker: refused while the load is incomplete.
        if (!appendLine(TYPE_DELIVERY_DONE + "\t" + escape(key), true)) {
            return false;
        }
        completedDeliveries.add(key);
        if (fallbackDeliveries.remove(key) != null) {
            completedFallbackDeliveries.add(key);
        }
        updateMaxNumericDeliveryId(key);
        return true;
    }

    /**
     * R4-P1-1/P1-3: appends journal-only pending-delivery fallback rows as one fsynced batch.
     * Rows are registered in memory only after the single write+force succeeds; on
     * {@link IOException} nothing is registered and {@code false} is returned so callers never
     * treat unpersisted deliveries as durable.
     */
    public synchronized boolean appendPendingDeliveryFallbackBatch(
            List<CookingDatabase.PendingDeliveryRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return true;
        }
        syncFromFileLocked();
        if (identityFrozen || readFailure) {
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=FALLBACK_BATCH_FROZEN "
                    + "rows are NOT registered as durable");
            return false;
        }
        List<CookingDatabase.PendingDeliveryRow> toWrite = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (CookingDatabase.PendingDeliveryRow row : rows) {
            if (row == null) {
                continue;
            }
            String id = row.id() == null ? "" : row.id();
            if (!isValidDeliveryKey(id)
                    || row.playerUuid() == null || row.playerUuid().isBlank()
                    || row.amount() < 1 || row.coinsPaid() < 0L) {
                LOGGER.log(Level.WARNING, "b271-durability-journal reason=FALLBACK_BATCH_INVALID_ROW "
                        + "rows are NOT registered as durable");
                return false;
            }
            CookingDatabase.PendingDeliveryRow existingFallback = fallbackDeliveries.get(id);
            if (existingFallback != null) {
                if (!existingFallback.equals(row)) {
                    LOGGER.log(Level.WARNING, "b271-durability-journal reason=FALLBACK_BATCH_CONFLICT "
                            + "rows are NOT registered as durable");
                    return false;
                }
                continue;
            }
            if (completedDeliveries.contains(id)) {
                continue;
            }
            if (!seenIds.add(id)) {
                continue;
            }
            toWrite.add(row);
        }
        if (toWrite.isEmpty()) {
            return true;
        }
        // §3.2 limited append: an independent complete line is allowed even when completed
        // corrupt lines exist, but only after proving the stable same file, its exact
        // consumed prefix, and a newline-closed tail (see verifyConsumedPrefixUnchangedLocked).
        if (!verifyConsumedPrefixUnchangedLocked()) {
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=FALLBACK_BATCH_PREFIX_UNPROVEN "
                    + "rows are NOT registered as durable");
            return false;
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        for (CookingDatabase.PendingDeliveryRow row : toWrite) {
            byte[] bytes = (pendingDeliveryLine(row) + "\n").getBytes(StandardCharsets.UTF_8);
            buffer.writeBytes(bytes);
        }
        byte[] batchBytes = buffer.toByteArray();
        long writtenSize;
        try (FileChannel channel = FileChannel.open(
                journalPath, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            writeFully(channel, batchBytes);
            channel.force(true);
            writtenSize = channel.size();
        } catch (IOException ex) {
            LOGGER.log(Level.SEVERE, "b271-durability-journal reason=FALLBACK_BATCH_PERSIST_FAILED ex="
                    + ex.getClass().getSimpleName() + "; rows are NOT registered as durable");
            freezeGenerationLocked("pending-delivery fallback append write/force failed");
            return false;
        }
        if (writtenSize != lastReadOffset + batchBytes.length) {
            freezeGenerationLocked("pending-delivery fallback append size mismatch");
            return false;
        }
        // B-271 P2-1: claim success only after the actual file reads back exactly
        // (size + SHA-256 + tail). A mismatch freezes and registers nothing.
        if (appendReadbackHookForTest != null) {
            appendReadbackHookForTest.run();
        }
        if (!verifyAppendedBytesLocked(batchBytes, writtenSize)) {
            return false;
        }
        BasicFileAttributes afterAppend;
        try {
            afterAppend = Files.readAttributes(journalPath, BasicFileAttributes.class);
        } catch (IOException ex) {
            freezeGenerationLocked("pending-delivery fallback append succeeded but the "
                    + "journal identity could not be re-verified");
            return false;
        }
        consumedDigest.update(batchBytes);
        for (CookingDatabase.PendingDeliveryRow row : toWrite) {
            String id = row.id() == null ? "" : row.id();
            fallbackDeliveries.putIfAbsent(id, row);
            seenPendingDeliveryIds.add(id);
            updateMaxNumericDeliveryId(id);
        }
        lastReadOffset = writtenSize;
        lastFileMtime = afterAppend.lastModifiedTime();
        verifiedFileKey = afterAppend.fileKey();
        verifiedExists = true;
        totalAppliedLines += toWrite.size();
        return true;
    }

    /** Single-row variant of {@link #appendPendingDeliveryFallbackBatch(List)}. */
    public synchronized boolean appendPendingDeliveryFallback(CookingDatabase.PendingDeliveryRow row) {
        if (row == null) {
            return false;
        }
        return appendPendingDeliveryFallbackBatch(List.of(row));
    }

    /** Uncompleted journal-only fallback deliveries for one player, {@code createdAtMs} ascending. */
    public synchronized List<CookingDatabase.PendingDeliveryRow> readPendingDeliveryFallbacks(UUID playerUuid) {
        syncFromFileLocked();
        if (playerUuid == null) {
            return List.of();
        }
        String player = playerUuid.toString();
        List<CookingDatabase.PendingDeliveryRow> out = new ArrayList<>();
        for (CookingDatabase.PendingDeliveryRow row : fallbackDeliveries.values()) {
            String id = row.id() == null ? "" : row.id();
            if (player.equals(row.playerUuid()) && !completedDeliveries.contains(id)) {
                out.add(row);
            }
        }
        out.sort(Comparator.comparingLong(CookingDatabase.PendingDeliveryRow::createdAtMs));
        return List.copyOf(out);
    }

    /** One uncompleted journal-only fallback delivery by id, when present. */
    public synchronized Optional<CookingDatabase.PendingDeliveryRow> readPendingDeliveryFallbackById(String id) {
        syncFromFileLocked();
        if (id == null) {
            return Optional.empty();
        }
        CookingDatabase.PendingDeliveryRow row = fallbackDeliveries.get(id);
        if (row == null || completedDeliveries.contains(id)) {
            return Optional.empty();
        }
        return Optional.of(row);
    }

    /**
     * Consumes a completed journal-only fallback marker so a DB-miss delete can answer
     * {@code true} exactly once for that fallback id.
     */
    public synchronized boolean consumeCompletedFallbackDelivery(String deliveryId) {
        syncFromFileLocked();
        return completedFallbackDeliveries.remove(deliveryId);
    }

    /** Long view over the string-keyed progress map: only numeric-parseable keys are exposed. */
    public synchronized Map<Long, Integer> readDeliveryProgress() {
        syncFromFileLocked();
        Map<Long, Integer> out = new HashMap<>();
        for (Map.Entry<String, Integer> entry : deliveryProgress.entrySet()) {
            Long numeric = tryParseLong(entry.getKey());
            if (numeric != null) {
                out.merge(numeric, entry.getValue(), Math::max);
            }
        }
        return Map.copyOf(out);
    }

    /** All delivery progress keyed by the raw pending-delivery id string (UUID or numeric). */
    public synchronized Map<String, Integer> readDeliveryProgressByKey() {
        syncFromFileLocked();
        return Map.copyOf(deliveryProgress);
    }

    /** Long view over the completed set: only numeric-parseable keys are exposed. */
    public synchronized Set<Long> readCompletedDeliveryIds() {
        syncFromFileLocked();
        Set<Long> out = new HashSet<>();
        for (String key : completedDeliveries) {
            Long numeric = tryParseLong(key);
            if (numeric != null) {
                out.add(numeric);
            }
        }
        return Set.copyOf(out);
    }

    /** All completed delivery id strings (UUID-string shop ids and numeric outbox ids alike). */
    public synchronized Set<String> readCompletedDeliveryKeys() {
        syncFromFileLocked();
        return Set.copyOf(completedDeliveries);
    }

    /**
     * B-271 P2-1: confirms delivery progress against the actual on-disk journal, not only
     * the in-memory mirror. Syncs from disk, requires the mirrored progress to cover the
     * expected count, then re-reads the whole file and proves the consumed prefix (size +
     * SHA-256 + file identity) still matches the consumed bytes.
     */
    public synchronized boolean verifyDeliveryProgressPersistedOnDisk(String deliveryId, int deliveredCount) {
        String key = deliveryId == null ? "" : deliveryId;
        syncFromFileLocked();
        if (identityFrozen || readFailure) {
            return false;
        }
        Integer persisted = deliveryProgress.get(key);
        if (persisted == null || persisted < Math.max(0, deliveredCount)) {
            return false;
        }
        return verifyConsumedPrefixUnchangedLocked();
    }

    /**
     * B-271 P2-1: confirms a delivery completion against the actual on-disk journal (see
     * {@link #verifyDeliveryProgressPersistedOnDisk}).
     */
    public synchronized boolean verifyDeliveryCompletedPersistedOnDisk(String deliveryId) {
        String key = deliveryId == null ? "" : deliveryId;
        syncFromFileLocked();
        if (identityFrozen || readFailure) {
            return false;
        }
        if (!completedDeliveries.contains(key)) {
            return false;
        }
        return verifyConsumedPrefixUnchangedLocked();
    }

    /**
     * Maximum numeric delivery id ever recorded (progress, completed, or {@code HIGH_WATER}),
     * or 0 when none. Maintained incrementally on every append/read, so this is O(1) after the
     * (usually no-op) incremental sync. Outbox id allocation folds this in so a completed id
     * can never be handed out again after {@code pending_deliveries} has been emptied — even
     * after compaction has dropped the finished delivery rows themselves.
     */
    public synchronized long maxNumericDeliveryId() {
        syncFromFileLocked();
        return maxNumericDeliveryId;
    }

    private void updateMaxNumericDeliveryId(String key) {
        Long numeric = tryParseLong(key);
        if (numeric != null && numeric > maxNumericDeliveryId) {
            maxNumericDeliveryId = numeric;
        }
    }

    private static Long tryParseLong(String key) {
        if (key == null) {
            return null;
        }
        try {
            return Long.parseLong(key);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /**
     * B-271 (§7.2): returns {@code true} only after the charge line is fsynced (or the same
     * charge was already adopted with an equal payload); memory is updated only on success,
     * so a failure leaves the charge unregistered and propagates to the caller.
     */
    public synchronized boolean appendPendingAiCharge(CookingDatabase.PendingAiChargeRow row) {
        Objects.requireNonNull(row, "row");
        String key = row.chargeKey();
        if (key == null || key.isBlank() || row.refundKey() == null || row.refundKey().isBlank()
                || row.playerUuid() == null || row.playerUuid().isBlank()) {
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=AI_CHARGE_INVALID_KEYS");
            return false;
        }
        syncFromFileLocked();
        if (resolvedAiCharges.contains(key)) {
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=AI_CHARGE_ALREADY_RESOLVED");
            return false;
        }
        CookingDatabase.PendingAiChargeRow existing = aiCharges.get(key);
        if (existing != null) {
            if (existing.equals(row)) {
                return true; // already persisted; never write a duplicate entity line
            }
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=AI_CHARGE_CONFLICT");
            return false;
        }
        if (!appendLine(aiChargeLine(row), false)) {
            return false;
        }
        aiCharges.put(key, row);
        seenAiChargeKeys.add(key);
        return true;
    }

    /**
     * B-271 (§7.2): returns {@code true} only after the refund line is fsynced (or the same
     * refund was already adopted with an equal payload); memory is updated only on success.
     */
    public synchronized boolean appendPendingRefund(CookingDatabase.PendingRefundRow row) {
        Objects.requireNonNull(row, "row");
        String key = row.idempotencyKey();
        if (key == null || key.isBlank()
                || row.playerUuid() == null || row.playerUuid().isBlank()) {
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=REFUND_INVALID_KEYS");
            return false;
        }
        syncFromFileLocked();
        if (resolvedRefunds.contains(key)) {
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=REFUND_ALREADY_RESOLVED");
            return false;
        }
        CookingDatabase.PendingRefundRow existing = refunds.get(key);
        if (existing != null) {
            if (existing.equals(row)) {
                return true; // already persisted; never write a duplicate entity line
            }
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=REFUND_CONFLICT");
            return false;
        }
        if (!appendLine(refundLine(row), false)) {
            return false;
        }
        refunds.put(key, row);
        seenRefundKeys.add(key);
        return true;
    }

    /**
     * B-271 (§7.2): the resolution marker is fsynced before any memory change. Returns
     * {@code false} (charge stays unresolved) when persistence fails or the load is
     * incomplete — a resolution must never be guessed from a journal whose adopted rows
     * could be hidden among corrupt/rejected lines. Callers must only resolve charges that
     * are adopted persistent records (a DB {@code pending_ai_charges} row or this journal).
     * An already-persisted marker returns {@code true} without rewriting it.
     */
    public synchronized boolean markAiChargeResolved(String chargeKey) {
        if (chargeKey == null || chargeKey.isBlank()) {
            return false;
        }
        syncFromFileLocked();
        if (resolvedAiCharges.contains(chargeKey)) {
            return true;
        }
        if (!appendLine(TYPE_AI_CHARGE_RESOLVED + "\t" + escape(chargeKey), true)) {
            return false;
        }
        resolvedAiCharges.add(chargeKey);
        aiCharges.remove(chargeKey);
        return true;
    }

    /**
     * B-271 (§7.2): refund counterpart of {@link #markAiChargeResolved(String)} — fsync
     * first, memory only on success, {@code false} while the load is incomplete.
     */
    public synchronized boolean markRefundResolved(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return false;
        }
        syncFromFileLocked();
        if (resolvedRefunds.contains(idempotencyKey)) {
            return true;
        }
        if (!appendLine(TYPE_REFUND_RESOLVED + "\t" + escape(idempotencyKey), true)) {
            return false;
        }
        resolvedRefunds.add(idempotencyKey);
        refunds.remove(idempotencyKey);
        return true;
    }

    public synchronized List<CookingDatabase.PendingAiChargeRow> readUnresolvedAiCharges() {
        syncFromFileLocked();
        List<CookingDatabase.PendingAiChargeRow> out = new ArrayList<>();
        for (CookingDatabase.PendingAiChargeRow row : aiCharges.values()) {
            if (!resolvedAiCharges.contains(row.chargeKey())) {
                out.add(row);
            }
        }
        return List.copyOf(out);
    }

    public synchronized List<CookingDatabase.PendingRefundRow> readUnresolvedRefunds() {
        syncFromFileLocked();
        List<CookingDatabase.PendingRefundRow> out = new ArrayList<>();
        for (CookingDatabase.PendingRefundRow row : refunds.values()) {
            if (!resolvedRefunds.contains(row.idempotencyKey())) {
                out.add(row);
            }
        }
        return List.copyOf(out);
    }

    // B-271 revised §8.3: operation-lifecycle APIs (begin/mark/read by opId) live in
    // CookingOperationJournal (separate file), never in this legacy journal.

    /** Total number of entries held across the in-memory journal collections. */
    public synchronized int trackedEntryCount() {
        syncFromFileLocked();
        return deliveryProgress.size()
                + completedDeliveries.size()
                + aiCharges.size()
                + resolvedAiCharges.size()
                + refunds.size()
                + resolvedRefunds.size()
                + fallbackDeliveries.size();
    }

    /** Lines applied to the in-memory mirror (drives the DB-side auto-compaction threshold). */
    public synchronized int totalAppliedLines() {
        syncFromFileLocked();
        return totalAppliedLines;
    }

    /** Test observability: how many times {@link #syncFromFileLocked()} read bytes from disk. */
    public synchronized long fileReadCountForTest() {
        return fileReadCount;
    }

    /** Test-only (B-271 P2-1): installs a hook run between append force and readback verification. */
    void setAppendReadbackHookForTest(Runnable hook) {
        this.appendReadbackHookForTest = hook;
    }

    /**
     * B-271 (LCO01): true when the on-disk journal has not been read completely by this
     * instance — corrupt/invalid lines were skipped, the generation was frozen by a
     * read/identity anomaly, or the latest sync failed to stat/read the file. Sticky for
     * this instance: a later incremental sync or no-op never clears it. While true,
     * {@link #compact} refuses to replace the original journal and resolution markers are
     * refused.
     */
    public synchronized boolean isLoadIncomplete() {
        syncFromFileLocked();
        return generationIncomplete || corruptLineCount > 0 || readFailure;
    }

    /**
     * B-271 (LCO01): true when this instance's verified generation is identity-frozen
     * (disappearance/replacement/shrink/short or failed read/partial tail/failed append).
     * While true, every append and compaction is refused in this instance.
     */
    public synchronized boolean isGenerationFrozen() {
        syncFromFileLocked();
        return identityFrozen;
    }

    /** Corrupt lines skipped by this instance so far (see {@link #isLoadIncomplete()}). */
    public synchronized int corruptLineCount() {
        syncFromFileLocked();
        return corruptLineCount;
    }

    /** True when the most recent sync failed to stat or read the journal file. */
    public synchronized boolean isReadFailure() {
        syncFromFileLocked();
        return readFailure;
    }

    /**
     * Atomically rewrites the journal keeping only still-live state (R3-P2-1). A completed
     * delivery is retained only while its row still exists in {@code pending_deliveries}
     * (a failed DB delete keeps the replay guard); uncompleted journal-only pending-delivery
     * fallback rows and unresolved charges/refunds are always kept; resolved markers are kept
     * only while the DB row still exists. The numeric high-water mark is never decreased and
     * is written as the first line, so delivery ids are never reused after compaction.
     *
     * @param activeDeliveryIds ids still present in {@code pending_deliveries} (null = none)
     * @param activeChargeKeys charge keys still present in {@code pending_ai_charges} (null = none)
     * @param activeRefundKeys idempotency keys still present in {@code pending_refunds} (null = none)
     * @return {@code true} when the compacted file replaced the journal; {@code false} (with the
     *         original file and in-memory compacted state untouched) when the rewrite failed
     *         or the load is incomplete (B-271 fail-closed: corrupt lines were skipped or the
     *         file could not be read completely)
     */
    public synchronized boolean compact(
            Set<String> activeDeliveryIds,
            Set<String> activeChargeKeys,
            Set<String> activeRefundKeys) {
        syncFromFileLocked();
        if (generationIncomplete || identityFrozen || corruptLineCount > 0 || readFailure) {
            // B-271: an incomplete generation is permanently uncompactable in this instance.
            // Refuse before creating any temporary file or touching memory.
            LOGGER.log(Level.SEVERE, "b271-durability-journal reason=COMPACT_REFUSED_INCOMPLETE corruptLines="
                    + corruptLineCount + "; keeping the original journal unchanged");
            return false;
        }
        Set<String> activeDeliveries = activeDeliveryIds == null ? Set.of() : activeDeliveryIds;
        Set<String> activeCharges = activeChargeKeys == null ? Set.of() : activeChargeKeys;
        Set<String> activeRefunds = activeRefundKeys == null ? Set.of() : activeRefundKeys;

        Map<String, CookingDatabase.PendingDeliveryRow> newFallbackDeliveries = new LinkedHashMap<>();
        for (Map.Entry<String, CookingDatabase.PendingDeliveryRow> entry : fallbackDeliveries.entrySet()) {
            if (!completedDeliveries.contains(entry.getKey())) {
                newFallbackDeliveries.put(entry.getKey(), entry.getValue());
            }
        }
        Set<String> liveDeliveryIds = new HashSet<>(activeDeliveries);
        liveDeliveryIds.addAll(newFallbackDeliveries.keySet());
        Set<String> newCompleted = new HashSet<>();
        for (String key : completedDeliveries) {
            if (activeDeliveries.contains(key)) {
                newCompleted.add(key);
            }
        }
        Map<String, Integer> newProgress = new HashMap<>();
        for (Map.Entry<String, Integer> entry : deliveryProgress.entrySet()) {
            String key = entry.getKey();
            if (liveDeliveryIds.contains(key) && !newCompleted.contains(key)) {
                newProgress.put(key, entry.getValue());
            }
        }
        Map<String, CookingDatabase.PendingAiChargeRow> newAiCharges = new LinkedHashMap<>();
        for (CookingDatabase.PendingAiChargeRow row : aiCharges.values()) {
            if (!resolvedAiCharges.contains(row.chargeKey())) {
                newAiCharges.put(row.chargeKey(), row);
            }
        }
        Set<String> newResolvedAiCharges = new HashSet<>();
        for (String key : resolvedAiCharges) {
            if (activeCharges.contains(key)) {
                newResolvedAiCharges.add(key);
            }
        }
        Map<String, CookingDatabase.PendingRefundRow> newRefunds = new LinkedHashMap<>();
        for (CookingDatabase.PendingRefundRow row : refunds.values()) {
            if (!resolvedRefunds.contains(row.idempotencyKey())) {
                newRefunds.put(row.idempotencyKey(), row);
            }
        }
        Set<String> newResolvedRefunds = new HashSet<>();
        for (String key : resolvedRefunds) {
            if (activeRefunds.contains(key)) {
                newResolvedRefunds.add(key);
            }
        }

        List<String> lines = new ArrayList<>();
        if (maxNumericDeliveryId > 0L) {
            lines.add(TYPE_HIGH_WATER + "\t" + maxNumericDeliveryId);
        }
        List<String> progressKeys = new ArrayList<>(newProgress.keySet());
        Collections.sort(progressKeys);
        for (String key : progressKeys) {
            lines.add(TYPE_DELIVERY_PROG + "\t" + escape(key) + "\t" + newProgress.get(key));
        }
        List<String> completedKeys = new ArrayList<>(newCompleted);
        Collections.sort(completedKeys);
        for (String key : completedKeys) {
            lines.add(TYPE_DELIVERY_DONE + "\t" + escape(key));
        }
        for (CookingDatabase.PendingDeliveryRow row : newFallbackDeliveries.values()) {
            lines.add(pendingDeliveryLine(row));
        }
        for (CookingDatabase.PendingAiChargeRow row : newAiCharges.values()) {
            lines.add(aiChargeLine(row));
        }
        List<String> resolvedChargeKeys = new ArrayList<>(newResolvedAiCharges);
        Collections.sort(resolvedChargeKeys);
        for (String key : resolvedChargeKeys) {
            lines.add(TYPE_AI_CHARGE_RESOLVED + "\t" + escape(key));
        }
        for (CookingDatabase.PendingRefundRow row : newRefunds.values()) {
            lines.add(refundLine(row));
        }
        List<String> resolvedRefundKeys = new ArrayList<>(newResolvedRefunds);
        Collections.sort(resolvedRefundKeys);
        for (String key : resolvedRefundKeys) {
            lines.add(TYPE_REFUND_RESOLVED + "\t" + escape(key));
        }
        // B-271 revised §8.3: operation lifecycle lives in the separate
        // CookingOperationJournal file; this compaction only rewrites legacy record types
        // above, so it can never erase operation lines (it never sees them).

        Path tmpPath = journalPath.resolveSibling(journalPath.getFileName() + ".compact.tmp");
        try {
            long compactSize;
            MessageDigest compactDigest = newSha256Digest();
            try (FileChannel channel = FileChannel.open(
                    tmpPath,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE)) {
                for (String line : lines) {
                    byte[] lineBytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
                    compactDigest.update(lineBytes);
                    writeFully(channel, lineBytes);
                }
                channel.force(true);
                compactSize = channel.size();
            }
            FileTime compactMtime = Files.getLastModifiedTime(tmpPath);
            // B-271 same-generation re-verification immediately before replacement: if the
            // generation became unknown/incomplete while the temp file was built, delete the
            // temp file and fail without replacing the journal or updating memory.
            if (!verifyConsumedPrefixUnchangedLocked()) {
                LOGGER.log(Level.SEVERE, "b271-durability-journal reason=COMPACT_REPLACE_REFUSED_UNVERIFIED "
                        + "keeping the original journal unchanged");
                try {
                    Files.deleteIfExists(tmpPath);
                } catch (IOException ignored) {
                }
                return false;
            }
            try {
                Files.move(tmpPath, journalPath,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                // Fail closed: never fall back to a non-atomic overwrite of the journal.
                LOGGER.log(Level.WARNING, "b271-durability-journal reason=COMPACT_ATOMIC_MOVE_UNSUPPORTED ex="
                        + ex.getClass().getSimpleName() + "; keeping the existing journal unchanged");
                try {
                    Files.deleteIfExists(tmpPath);
                } catch (IOException ignored) {
                }
                return false;
            }
            deliveryProgress.clear();
            deliveryProgress.putAll(newProgress);
            completedDeliveries.clear();
            completedDeliveries.addAll(newCompleted);
            aiCharges.clear();
            aiCharges.putAll(newAiCharges);
            resolvedAiCharges.clear();
            resolvedAiCharges.addAll(newResolvedAiCharges);
            refunds.clear();
            refunds.putAll(newRefunds);
            resolvedRefunds.clear();
            resolvedRefunds.addAll(newResolvedRefunds);
            fallbackDeliveries.clear();
            fallbackDeliveries.putAll(newFallbackDeliveries);
            completedFallbackDeliveries.clear();
            seenAiChargeKeys.clear();
            seenAiChargeKeys.addAll(newAiCharges.keySet());
            seenAiChargeKeys.addAll(newResolvedAiCharges);
            seenRefundKeys.clear();
            seenRefundKeys.addAll(newRefunds.keySet());
            seenRefundKeys.addAll(newResolvedRefunds);
            seenPendingDeliveryIds.clear();
            seenPendingDeliveryIds.addAll(newFallbackDeliveries.keySet());
            lastReadOffset = compactSize;
            lastFileMtime = compactMtime;
            try {
                // compactDigest was updated with exactly the compacted line bytes while the
                // temp file was written, so cloning it yields the new consumed-prefix state.
                consumedDigest = (MessageDigest) compactDigest.clone();
            } catch (CloneNotSupportedException | RuntimeException ex) {
                freezeGenerationLocked("compacted journal hash could not be rebuilt");
            }
            try {
                BasicFileAttributes compactedAttrs =
                        Files.readAttributes(journalPath, BasicFileAttributes.class);
                verifiedFileKey = compactedAttrs.fileKey();
                verifiedExists = true;
                lastFileMtime = compactedAttrs.lastModifiedTime();
            } catch (IOException ex) {
                freezeGenerationLocked("compacted journal identity could not be re-verified");
            }
            totalAppliedLines = lines.size();
            return true;
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=COMPACT_FAILED ex="
                    + ex.getClass().getSimpleName() + "; keeping the existing journal unchanged");
            try {
                Files.deleteIfExists(tmpPath);
            } catch (IOException ignored) {
            }
            return false;
        }
    }

    /**
     * Appends one line and forces it to disk (R5-P1-1). Returns {@code true} only when
     * {@code writeFully} and {@code force(true)} both succeed; on {@link IOException} the
     * failure is logged and {@code false} is returned so callers that require durability
     * never treat the entry as persisted (B-271: every caller now checks the result, and a
     * write/force failure freezes the generation instead of letting later syncs adopt the
     * partially landed bytes as success). The consumed offset / mtime / prefix hash are
     * advanced on success so later reads need no disk re-read.
     */
    private boolean appendLine(String line, boolean resolution) {
        syncFromFileLocked();
        if (identityFrozen || readFailure) {
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=APPEND_REFUSED_FROZEN");
            return false;
        }
        if (resolution && generationIncomplete) {
            // §3.2: a resolution marker must never be guessed while corrupt/unknown/rejected
            // lines could hide the target's true state.
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=APPEND_RESOLUTION_REFUSED_INCOMPLETE");
            return false;
        }
        if (!verifyConsumedPrefixUnchangedLocked()) {
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=APPEND_REFUSED_PREFIX_UNPROVEN");
            return false;
        }
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        long writtenSize;
        try (FileChannel channel = FileChannel.open(
                journalPath, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            writeFully(channel, bytes);
            channel.force(true);
            writtenSize = channel.size();
        } catch (IOException ex) {
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=APPEND_PERSIST_FAILED ex="
                    + ex.getClass().getSimpleName());
            freezeGenerationLocked("append write/force failed");
            return false;
        }
        if (writtenSize != lastReadOffset + bytes.length) {
            freezeGenerationLocked("append size mismatch (unexpected external bytes)");
            return false;
        }
        // B-271 P2-1: claim success only after the actual file reads back exactly
        // (size + SHA-256 + tail bytes). A mismatch freezes without advancing the
        // consumed offset/hash, so no caller mirror update follows.
        if (appendReadbackHookForTest != null) {
            appendReadbackHookForTest.run();
        }
        if (!verifyAppendedBytesLocked(bytes, writtenSize)) {
            return false;
        }
        BasicFileAttributes afterAppend;
        try {
            afterAppend = Files.readAttributes(journalPath, BasicFileAttributes.class);
        } catch (IOException ex) {
            // The bytes reached disk, but success is never claimed without re-verification.
            freezeGenerationLocked("append succeeded but the journal identity could not "
                    + "be re-verified");
            return false;
        }
        consumedDigest.update(bytes);
        lastReadOffset = writtenSize;
        lastFileMtime = afterAppend.lastModifiedTime();
        verifiedFileKey = afterAppend.fileKey();
        verifiedExists = true;
        totalAppliedLines++;
        return true;
    }

    /**
     * B-271 P2-1 append readback: re-reads the actual journal file after the append's force
     * and requires the exact size, the SHA-256 of (consumed prefix + appended bytes), and
     * the appended tail bytes to match before the append is claimed. Any mismatch freezes
     * the generation; callers must not advance the consumed offset/hash or their mirror.
     * Must be called before {@code consumedDigest} advances for the appended bytes.
     */
    private boolean verifyAppendedBytesLocked(byte[] appendedBytes, long expectedSize) {
        byte[] expectedHash;
        try {
            MessageDigest expected = (MessageDigest) consumedDigest.clone();
            expected.update(appendedBytes);
            expectedHash = expected.digest();
        } catch (CloneNotSupportedException | RuntimeException ex) {
            freezeGenerationLocked("append readback hash could not be built");
            return false;
        }
        BasicFileAttributes before;
        byte[] allBytes;
        try {
            before = Files.readAttributes(journalPath, BasicFileAttributes.class);
            if (before.isDirectory() || !before.isRegularFile()) {
                freezeGenerationLocked("append readback journal is not a regular file");
                return false;
            }
            allBytes = readJournalBytes(0L);
        } catch (IOException ex) {
            freezeGenerationLocked("append readback could not be read");
            return false;
        }
        BasicFileAttributes after;
        try {
            after = Files.readAttributes(journalPath, BasicFileAttributes.class);
        } catch (IOException ex) {
            freezeGenerationLocked("append readback identity could not be re-verified");
            return false;
        }
        if (after.isDirectory() || !after.isRegularFile()
                || after.size() != before.size()
                || !after.lastModifiedTime().equals(before.lastModifiedTime())
                || !sameFileKey(before.fileKey(), after.fileKey())) {
            freezeGenerationLocked("append readback changed during verification");
            return false;
        }
        boolean tailMatches = allBytes.length >= appendedBytes.length;
        if (tailMatches) {
            int start = allBytes.length - appendedBytes.length;
            for (int i = 0; i < appendedBytes.length && tailMatches; i++) {
                tailMatches = allBytes[start + i] == appendedBytes[i];
            }
        }
        if (allBytes.length != expectedSize
                || before.size() != expectedSize
                || !MessageDigest.isEqual(sha256(allBytes), expectedHash)
                || !tailMatches) {
            freezeGenerationLocked("append readback mismatch (size/hash/tail)");
            return false;
        }
        return true;
    }

    /**
     * B-271 §3.2 append/compaction proof: re-reads the whole journal and requires the same
     * stable file (identity, size, mtime before and after the read), exactly the consumed
     * prefix bytes (SHA-256), and a newline-closed tail. Any mismatch freezes the generation
     * and returns {@code false} without confirming a new read result or offset.
     */
    private boolean verifyConsumedPrefixUnchangedLocked() {
        if (identityFrozen) {
            return false;
        }
        BasicFileAttributes before;
        try {
            if (!Files.exists(journalPath)) {
                if (verifiedExists || lastReadOffset > 0L) {
                    freezeGenerationLocked("verified durability journal disappeared");
                    return false;
                }
                return true; // proven absence; the append creates the first file
            }
            before = Files.readAttributes(journalPath, BasicFileAttributes.class);
        } catch (IOException ex) {
            freezeGenerationLocked("durability journal could not be stat'ed for verification");
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=APPEND_VERIFY_STAT_FAILED ex="
                    + ex.getClass().getSimpleName());
            return false;
        }
        if (before.isDirectory() || !before.isRegularFile() || !verifiedExists) {
            freezeGenerationLocked("durability journal identity is unknown or not a "
                    + "regular file");
            return false;
        }
        if (!sameFileKey(verifiedFileKey, before.fileKey())) {
            freezeGenerationLocked("durability journal was replaced (file identity changed)");
            return false;
        }
        byte[] allBytes;
        try {
            allBytes = readJournalBytes(0L);
        } catch (IOException ex) {
            freezeGenerationLocked("durability journal could not be read for verification");
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=APPEND_VERIFY_READ_FAILED ex="
                    + ex.getClass().getSimpleName());
            return false;
        }
        if (allBytes.length != before.size()) {
            freezeGenerationLocked("short read while verifying the durability journal");
            return false;
        }
        BasicFileAttributes after;
        try {
            after = Files.readAttributes(journalPath, BasicFileAttributes.class);
        } catch (IOException ex) {
            freezeGenerationLocked("durability journal changed during verification");
            return false;
        }
        if (after.isDirectory() || !after.isRegularFile()
                || after.size() != before.size()
                || !after.lastModifiedTime().equals(before.lastModifiedTime())
                || !sameFileKey(before.fileKey(), after.fileKey())) {
            freezeGenerationLocked("durability journal changed during verification");
            return false;
        }
        if (allBytes.length > 0 && allBytes[allBytes.length - 1] != (byte) '\n') {
            freezeGenerationLocked("durability journal tail is not newline-closed");
            return false;
        }
        if (!Arrays.equals(consumedSnapshotLocked(), sha256(allBytes))) {
            freezeGenerationLocked("durability journal prefix does not match the consumed "
                    + "bytes (replacement or in-place rewrite)");
            return false;
        }
        if (allBytes.length != lastReadOffset) {
            freezeGenerationLocked("durability journal size does not match the consumed offset");
            return false;
        }
        if (verifiedFileKey == null) {
            verifiedFileKey = before.fileKey();
        }
        return true;
    }

    private byte[] consumedSnapshotLocked() {
        try {
            MessageDigest clone = (MessageDigest) consumedDigest.clone();
            return clone.digest();
        } catch (CloneNotSupportedException | RuntimeException ex) {
            freezeGenerationLocked("consumed-prefix hash could not be snapshotted");
            return new byte[0];
        }
    }

    private static MessageDigest newSha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required for the durability journal", ex);
        }
    }

    private static byte[] sha256(byte[] bytes) {
        return newSha256Digest().digest(bytes);
    }

    private static boolean sameFileKey(Object first, Object second) {
        // A null fileKey (provider does not expose one) is not proof of a change; the
        // byte-exact prefix hash in verifyConsumedPrefixUnchangedLocked covers that case.
        return first == null || second == null || first.equals(second);
    }

    /**
     * Permanently freezes this instance's generation: compaction and appends are refused and
     * syncs stop consuming bytes. The in-memory mirror and consumed offset are left exactly
     * as they were before the anomaly (only diagnostics already adopted from complete,
     * newline-closed lines remain readable).
     */
    private void freezeGenerationLocked(String reason) {
        generationIncomplete = true;
        identityFrozen = true;
        readFailure = true;
        LOGGER.log(Level.SEVERE, "b271-durability-journal reason=GENERATION_FROZEN ("
                + reason + "); appends and compaction refused in this instance");
    }

    private byte[] readJournalBytes(long startOffset) throws IOException {
        try (FileChannel channel = FileChannel.open(journalPath, StandardOpenOption.READ)) {
            channel.position(startOffset);
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            ByteBuffer chunk = ByteBuffer.allocate(8192);
            int read;
            while ((read = channel.read(chunk)) >= 0) {
                if (read > 0) {
                    buffer.write(chunk.array(), 0, read);
                }
                chunk.clear();
                if (read == 0) {
                    break;
                }
            }
            return buffer.toByteArray();
        }
    }

    private static void writeFully(FileChannel channel, byte[] bytes) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }
    }

    /**
     * Incrementally merges the on-disk log into the in-memory mirror (union semantics; safe to
     * call often). An unchanged file (same size, mtime and identity) returns without touching
     * disk; a grown file is re-read once and, when a prefix was already consumed, its consumed
     * prefix SHA-256 must match before the new tail is applied. B-271: a stat/read
     * failure, short read, disappearance, replacement (identity change, same-size content
     * change, or a grown file whose consumed prefix changed), or shrink freezes the generation
     * — the batch is not applied and the consumed offset/hash are not advanced. A tail not
     * closed by a newline also freezes the generation: only its complete newline-closed
     * segments become readable diagnostics, the
     * partial segment is never applied, and the offset/hash stay unadvanced. Complete newline-closed
     * lines are applied one by one (strict UTF-8); corrupt/unknown/duplicate/semantically
     * inconsistent lines are skipped, counted, and mark the generation incomplete forever in
     * this instance, while readable valid lines stay readable for diagnostics.
     */
    private void syncFromFileLocked() {
        if (identityFrozen) {
            return; // frozen generation: never confirm a new read result or offset
        }
        BasicFileAttributes attrs;
        try {
            if (!Files.exists(journalPath)) {
                if (verifiedExists) {
                    freezeGenerationLocked("verified durability journal disappeared");
                } else {
                    readFailure = false;
                }
                return;
            }
            attrs = Files.readAttributes(journalPath, BasicFileAttributes.class);
        } catch (IOException ex) {
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=JOURNAL_STAT_FAILED ex="
                    + ex.getClass().getSimpleName() + "; continuing with in-memory mirror");
            freezeGenerationLocked("durability journal could not be stat'ed");
            return;
        }
        if (attrs.isDirectory() || !attrs.isRegularFile()) {
            freezeGenerationLocked("durability journal path is not a regular file");
            return;
        }
        long size = attrs.size();
        FileTime mtime = attrs.lastModifiedTime();
        Object fileKey = attrs.fileKey();
        if (verifiedExists) {
            if (!sameFileKey(verifiedFileKey, fileKey)) {
                freezeGenerationLocked("durability journal was replaced (file identity changed)");
                return;
            }
            if (size < lastReadOffset) {
                freezeGenerationLocked("durability journal shrank below the consumed offset");
                return;
            }
            if (size == lastReadOffset && Objects.equals(mtime, lastFileMtime)) {
                readFailure = false;
                return;
            }
            if (size == lastReadOffset) {
                // Same size but mtime changed: prove byte-equality before treating it as a
                // no-op; any content difference is a replacement and freezes the generation.
                byte[] allBytes;
                try {
                    allBytes = readJournalBytes(0L);
                } catch (IOException ex) {
                    LOGGER.log(Level.WARNING, "b271-durability-journal reason=JOURNAL_READ_FAILED ex="
                            + ex.getClass().getSimpleName() + "; continuing with in-memory mirror");
                    freezeGenerationLocked("durability journal could not be read");
                    return;
                }
                fileReadCount++;
                if (allBytes.length != size) {
                    freezeGenerationLocked("short read while re-verifying the durability journal");
                    return;
                }
                if (!Arrays.equals(consumedSnapshotLocked(), sha256(allBytes))) {
                    freezeGenerationLocked("durability journal was replaced with same-size "
                            + "different contents");
                    return;
                }
                lastFileMtime = mtime;
                verifiedFileKey = fileKey;
                readFailure = false;
                return;
            }
        } else if (size == 0L) {
            verifiedExists = true;
            verifiedFileKey = fileKey;
            lastFileMtime = mtime;
            lastReadOffset = 0L;
            readFailure = false;
            return;
        }
        long expectedTail = size - lastReadOffset;
        byte[] tail;
        try {
            if (verifiedExists && lastReadOffset > 0L) {
                // B-271: growth alone does not prove an append to the verified file. A
                // replacement (or in-place rewrite) that is larger than the consumed
                // offset must not have its tail adopted as if those bytes were appended:
                // re-read the file once and require the consumed prefix to be byte-exact
                // (SHA-256) before deriving the tail. This covers platforms where
                // fileKey() is null/unreliable, which sameFileKey() cannot distinguish.
                // A mismatch freezes the generation (identityFrozen) without applying
                // the tail or advancing the offset/hash; a match is a genuine append,
                // so corrupt tail lines below only mark generationIncomplete.
                byte[] allBytes = readJournalBytes(0L);
                fileReadCount++;
                if (allBytes.length != size) {
                    freezeGenerationLocked("short read of the durability journal");
                    return;
                }
                MessageDigest prefixDigest = newSha256Digest();
                prefixDigest.update(allBytes, 0, (int) lastReadOffset);
                if (!Arrays.equals(consumedSnapshotLocked(), prefixDigest.digest())) {
                    freezeGenerationLocked("durability journal was replaced "
                            + "(consumed prefix changed)");
                    return;
                }
                tail = Arrays.copyOfRange(allBytes, (int) lastReadOffset, allBytes.length);
            } else {
                tail = readJournalBytes(lastReadOffset);
                fileReadCount++;
            }
        } catch (IOException ex) {
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=JOURNAL_READ_FAILED ex="
                    + ex.getClass().getSimpleName() + "; continuing with in-memory mirror");
            freezeGenerationLocked("durability journal could not be read");
            return;
        }
        if (tail.length != expectedTail) {
            freezeGenerationLocked("short read of the durability journal tail");
            return;
        }
        BasicFileAttributes afterRead;
        try {
            afterRead = Files.readAttributes(journalPath, BasicFileAttributes.class);
        } catch (IOException ex) {
            freezeGenerationLocked("durability journal changed during read");
            return;
        }
        if (afterRead.isDirectory() || !afterRead.isRegularFile()
                || afterRead.size() != size
                || !afterRead.lastModifiedTime().equals(mtime)
                || !sameFileKey(fileKey, afterRead.fileKey())) {
            freezeGenerationLocked("durability journal changed during read");
            return;
        }
        if (tail.length > 0 && tail[tail.length - 1] != (byte) '\n') {
            // Partial tail: the complete newline-closed segments before it remain readable
            // for diagnostics, but the partial segment is never applied and the consumed
            // offset/hash are not advanced — the unconfirmed tail freezes the generation.
            int lastNewline = -1;
            for (int i = tail.length - 1; i >= 0; i--) {
                if (tail[i] == (byte) '\n') {
                    lastNewline = i;
                    break;
                }
            }
            if (lastNewline >= 0) {
                applyTailBytesLocked(Arrays.copyOfRange(tail, 0, lastNewline + 1));
            }
            freezeGenerationLocked("durability journal tail is not newline-closed");
            return;
        }
        applyTailBytesLocked(tail);
        consumedDigest.update(tail);
        lastReadOffset = size;
        lastFileMtime = mtime;
        verifiedFileKey = fileKey;
        verifiedExists = true;
        readFailure = false;
    }

    /** Applies each complete newline-closed segment of a verified tail; see sync contract. */
    private void applyTailBytesLocked(byte[] tail) {
        int segmentStart = 0;
        for (int i = 0; i < tail.length; i++) {
            if (tail[i] != (byte) '\n') {
                continue;
            }
            segmentStart = applySegmentLocked(tail, segmentStart, i);
        }
        if (segmentStart != tail.length) {
            // Unreachable: the caller froze partial tails before applying. Stay defensive.
            generationIncomplete = true;
        }
    }

    private int applySegmentLocked(byte[] tail, int start, int endExclusive) {
        int effectiveEnd = endExclusive;
        if (effectiveEnd > start && tail[effectiveEnd - 1] == (byte) '\r') {
            effectiveEnd--;
        }
        byte[] segment = Arrays.copyOfRange(tail, start, effectiveEnd);
        String line;
        try {
            line = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(segment)).toString();
        } catch (CharacterCodingException ex) {
            corruptLineCount++;
            generationIncomplete = true;
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=CORRUPT_LINE_UTF8 corruptLines="
                    + corruptLineCount + " ex=" + ex.getClass().getSimpleName());
            return endExclusive + 1;
        }
        if (line.isBlank()) {
            corruptLineCount++;
            generationIncomplete = true;
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=CORRUPT_LINE_BLANK corruptLines="
                    + corruptLineCount);
            return endExclusive + 1;
        }
        try {
            applyLine(line);
            totalAppliedLines++;
        } catch (RuntimeException ex) {
            corruptLineCount++;
            generationIncomplete = true;
            LOGGER.log(Level.WARNING, "b271-durability-journal reason=CORRUPT_LINE corruptLines="
                    + corruptLineCount + " ex=" + ex.getClass().getSimpleName());
        }
        return endExclusive + 1;
    }

    /**
     * Applies one already-decoded line. Every field is validated (canonical escaping,
     * canonical numerics, ranges, non-blank keys, duplicate entity keys, and semantic
     * ordering such as entity-after-resolution) <em>before</em> any mutation for that line,
     * so an invalid line throws {@link IllegalArgumentException} and is skipped whole.
     * Legal legacy repeats keep their tolerance and are not anomalies: same-key
     * DELIVERY_PROG repeats before completion (progress keeps the maximum recorded
     * count, including a later lower repeat), repeated DELIVERY_DONE/resolved markers,
     * and a HIGH_WATER at or below the running maximum. Illegal duplicates are rejected:
     * DELIVERY_PROG after the same key's DELIVERY_DONE, duplicate entity keys, and
     * entities after their resolution markers.
     */
    private void applyLine(String line) {
        String[] parts = line.split("\t", -1);
        switch (parts[0]) {
            case TYPE_DELIVERY_PROG -> {
                requireParts(parts, 3);
                String deliveryKey = requireValidDeliveryKeyField(parts[1]);
                int delivered = parseCanonicalInt(parts[2]);
                if (delivered < 0) {
                    throw new IllegalArgumentException("negative delivery progress");
                }
                if (completedDeliveries.contains(deliveryKey)) {
                    // Illegal duplicate (§8.3 latest): progress may repeat before
                    // completion, but never after the same key's DELIVERY_DONE.
                    throw new IllegalArgumentException("delivery progress after its completion marker");
                }
                deliveryProgress.merge(deliveryKey, delivered, Math::max);
                updateMaxNumericDeliveryId(deliveryKey);
            }
            case TYPE_DELIVERY_DONE -> {
                requireParts(parts, 2);
                String deliveryKey = requireValidDeliveryKeyField(parts[1]);
                completedDeliveries.add(deliveryKey);
                if (fallbackDeliveries.remove(deliveryKey) != null) {
                    completedFallbackDeliveries.add(deliveryKey);
                }
                updateMaxNumericDeliveryId(deliveryKey);
            }
            case TYPE_PENDING_DELIVERY -> {
                requireParts(parts, 8);
                String id = requireValidDeliveryKeyField(parts[1]);
                String playerUuid = requireNonBlankField(parts[2], "playerUuid");
                String itemKind = unescapeStrict(parts[3]);
                String itemId = unescapeStrict(parts[4]);
                int amount = parseCanonicalInt(parts[5]);
                long coinsPaid = parseCanonicalLongChecked(parts[6]);
                long createdAtMs = parseCanonicalLongChecked(parts[7]);
                if (amount < 1) {
                    throw new IllegalArgumentException("pending delivery amount must be >= 1");
                }
                if (coinsPaid < 0L) {
                    throw new IllegalArgumentException("pending delivery coinsPaid must be >= 0");
                }
                if (seenPendingDeliveryIds.contains(id)) {
                    throw new IllegalArgumentException("duplicate pending delivery id");
                }
                if (completedDeliveries.contains(id)) {
                    throw new IllegalArgumentException("pending delivery after its completion marker");
                }
                CookingDatabase.PendingDeliveryRow row = new CookingDatabase.PendingDeliveryRow(
                        id, playerUuid, itemKind, itemId, amount, coinsPaid, createdAtMs);
                seenPendingDeliveryIds.add(id);
                fallbackDeliveries.put(id, row);
                updateMaxNumericDeliveryId(id);
            }
            case TYPE_HIGH_WATER -> {
                requireParts(parts, 2);
                long highWater = parseCanonicalLongChecked(parts[1]);
                if (highWater < 0L) {
                    throw new IllegalArgumentException("negative HIGH_WATER");
                }
                if (highWater > maxNumericDeliveryId) {
                    maxNumericDeliveryId = highWater;
                }
            }
            case TYPE_AI_CHARGE -> {
                requireParts(parts, 7);
                String chargeKey = requireNonBlankField(parts[1], "chargeKey");
                String refundKey = requireNonBlankField(parts[2], "refundKey");
                String playerUuid = requireNonBlankField(parts[3], "playerUuid");
                long coins = parseCanonicalLongChecked(parts[4]);
                String reason = unescapeStrict(parts[5]);
                long createdAtMs = parseCanonicalLongChecked(parts[6]);
                if (coins < 0L) {
                    throw new IllegalArgumentException("negative AI charge coins");
                }
                if (seenAiChargeKeys.contains(chargeKey)) {
                    throw new IllegalArgumentException("duplicate AI charge key");
                }
                if (resolvedAiCharges.contains(chargeKey)) {
                    throw new IllegalArgumentException("AI charge after its resolution marker");
                }
                CookingDatabase.PendingAiChargeRow row = new CookingDatabase.PendingAiChargeRow(
                        chargeKey, refundKey, playerUuid, coins, reason, createdAtMs);
                seenAiChargeKeys.add(chargeKey);
                aiCharges.put(chargeKey, row);
            }
            case TYPE_AI_CHARGE_RESOLVED -> {
                requireParts(parts, 2);
                String chargeKey = requireNonBlankField(parts[1], "chargeKey");
                resolvedAiCharges.add(chargeKey);
                aiCharges.remove(chargeKey);
            }
            case TYPE_REFUND -> {
                requireParts(parts, 6);
                String idempotencyKey = requireNonBlankField(parts[1], "idempotencyKey");
                String playerUuid = requireNonBlankField(parts[2], "playerUuid");
                long coins = parseCanonicalLongChecked(parts[3]);
                String reason = unescapeStrict(parts[4]);
                long createdAtMs = parseCanonicalLongChecked(parts[5]);
                if (coins < 0L) {
                    throw new IllegalArgumentException("negative refund coins");
                }
                if (seenRefundKeys.contains(idempotencyKey)) {
                    throw new IllegalArgumentException("duplicate refund key");
                }
                if (resolvedRefunds.contains(idempotencyKey)) {
                    throw new IllegalArgumentException("refund after its resolution marker");
                }
                CookingDatabase.PendingRefundRow row = new CookingDatabase.PendingRefundRow(
                        idempotencyKey, playerUuid, coins, reason, createdAtMs);
                seenRefundKeys.add(idempotencyKey);
                refunds.put(idempotencyKey, row);
            }
            case TYPE_REFUND_RESOLVED -> {
                requireParts(parts, 2);
                String idempotencyKey = requireNonBlankField(parts[1], "idempotencyKey");
                resolvedRefunds.add(idempotencyKey);
                refunds.remove(idempotencyKey);
            }
            // B-271 revised §8.3: OP_* lines are UNKNOWN record types in this legacy file.
            // They fall into default below: the line is corrupt-counted, the generation is
            // frozen, compaction is refused and the original bytes are preserved — an old
            // reader must never silently drop operation state via compaction.
            default -> throw new IllegalArgumentException("unknown durability journal entry type");
        }
    }

    private static String pendingDeliveryLine(CookingDatabase.PendingDeliveryRow row) {
        return String.join("\t",
                TYPE_PENDING_DELIVERY,
                escape(row.id()),
                escape(row.playerUuid()),
                escape(row.itemKind()),
                escape(row.itemId()),
                String.valueOf(row.amount()),
                String.valueOf(row.coinsPaid()),
                String.valueOf(row.createdAtMs()));
    }

    private static String aiChargeLine(CookingDatabase.PendingAiChargeRow row) {
        return String.join("\t",
                TYPE_AI_CHARGE,
                escape(row.chargeKey()),
                escape(row.refundKey()),
                escape(row.playerUuid()),
                String.valueOf(Math.max(0L, row.coins())),
                escape(row.reason()),
                String.valueOf(row.createdAtMs()));
    }

    private static String refundLine(CookingDatabase.PendingRefundRow row) {
        return String.join("\t",
                TYPE_REFUND,
                escape(row.idempotencyKey()),
                escape(row.playerUuid()),
                String.valueOf(Math.max(0L, row.coins())),
                escape(row.reason()),
                String.valueOf(row.createdAtMs()));
    }

    private static void requireParts(String[] parts, int expected) {
        if (parts.length != expected) {
            throw new IllegalArgumentException(
                    "durability journal line has " + parts.length + " fields, expected " + expected);
        }
    }

    /**
     * Canonical-encoding check: the raw field must be exactly {@code escape(unescape(raw))}.
     * This rejects lossy escapes such as {@code \q} (which the legacy lenient unescape would
     * silently rewrite) and any second raw encoding that would normalize to the same key.
     */
    private static String unescapeStrict(String raw) {
        String value = unescape(raw);
        if (!escape(value).equals(raw)) {
            throw new IllegalArgumentException("non-canonical escaped durability journal field");
        }
        return value;
    }

    private static long parseCanonicalLongChecked(String raw) {
        long value = Long.parseLong(raw);
        if (!raw.equals(String.valueOf(value))) {
            throw new IllegalArgumentException("non-canonical numeric durability journal field");
        }
        return value;
    }

    private static int parseCanonicalInt(String raw) {
        long value = parseCanonicalLongChecked(raw);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("numeric durability journal field out of int range");
        }
        return (int) value;
    }

    private static String requireNonBlankField(String raw, String fieldName) {
        String value = unescapeStrict(raw);
        if (value.isBlank()) {
            throw new IllegalArgumentException("blank " + fieldName + " in durability journal");
        }
        return value;
    }

    private static String requireValidDeliveryKeyField(String raw) {
        String key = unescapeStrict(raw);
        if (!isValidDeliveryKey(key)) {
            throw new IllegalArgumentException("invalid or non-canonical delivery key");
        }
        return key;
    }

    /**
     * Delivery-id canonical form: non-blank; numeric ids must be the canonical decimal form
     * of a non-negative long ({@code 01}/{@code +1} would collide with {@code 1}); UUID-like
     * ids must equal their lowercase canonical form (case variants would collide).
     */
    private static boolean isValidDeliveryKey(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        Long numeric = tryParseLong(key);
        if (numeric != null) {
            return numeric >= 0L && key.equals(String.valueOf(numeric));
        }
        UUID uuid = tryParseUuid(key);
        return uuid == null || key.equals(uuid.toString());
    }

    private static UUID tryParseUuid(String key) {
        try {
            return UUID.fromString(key);
        } catch (RuntimeException ex) {
            return null;
        }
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
}
