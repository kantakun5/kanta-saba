package dev.fugu.cooking.db;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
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
 * before the call returns. An in-memory mirror is maintained as well: even if a disk write
 * fails, the entry remains visible inside this process (and is logged), and a later restart
 * re-reads the file so anything that did reach disk survives. Corrupt lines are skipped with
 * a {@code WARNING} instead of failing the load.
 *
 * <p>R3-P2-1: re-reads are incremental ({@link #syncFromFileLocked()} tracks the byte offset
 * and mtime already consumed, so an unchanged file costs zero disk reads and an appended file
 * costs only the new tail), the maximum numeric delivery id is maintained as an O(1) running
 * high-water mark (also persisted as a {@code HIGH_WATER} line), resolved charge/refund
 * payloads are dropped from memory immediately, and {@link #compact} rewrites the file
 * atomically keeping only entries that are still live in the database plus the high-water
 * mark — so finished history can neither grow without bound nor lose the replay guard for a
 * completed delivery whose DB row delete failed, nor ever allow a delivery id to be reused.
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

    public DurabilityJournal(Path journalPath) {
        this.journalPath = Objects.requireNonNull(journalPath, "journalPath").toAbsolutePath();
        try {
            Path parent = this.journalPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException ex) {
            LOGGER.log(Level.WARNING, "Failed to create durability journal directory for "
                    + this.journalPath + "; continuing with in-memory mirror only", ex);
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
        int clamped = Math.max(0, deliveredCount);
        if (!appendLine(TYPE_DELIVERY_PROG + "\t" + escape(key) + "\t" + clamped)) {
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
        if (!appendLine(TYPE_DELIVERY_DONE + "\t" + escape(key))) {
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
        List<CookingDatabase.PendingDeliveryRow> toWrite = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (CookingDatabase.PendingDeliveryRow row : rows) {
            if (row == null) {
                continue;
            }
            String id = row.id() == null ? "" : row.id();
            if (completedDeliveries.contains(id) || fallbackDeliveries.containsKey(id)) {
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
            LOGGER.log(Level.SEVERE, "Failed to persist pending delivery fallback batch to "
                    + journalPath + "; rows are NOT registered as durable", ex);
            return false;
        }
        for (CookingDatabase.PendingDeliveryRow row : toWrite) {
            String id = row.id() == null ? "" : row.id();
            fallbackDeliveries.putIfAbsent(id, row);
            updateMaxNumericDeliveryId(id);
        }
        lastReadOffset = writtenSize;
        totalAppliedLines += toWrite.size();
        try {
            lastFileMtime = Files.getLastModifiedTime(journalPath);
        } catch (IOException ignored) {
            lastFileMtime = null;
        }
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

    public synchronized void appendPendingAiCharge(CookingDatabase.PendingAiChargeRow row) {
        Objects.requireNonNull(row, "row");
        if (!resolvedAiCharges.contains(row.chargeKey())) {
            aiCharges.putIfAbsent(row.chargeKey(), row);
        }
        appendLine(aiChargeLine(row));
    }

    public synchronized void appendPendingRefund(CookingDatabase.PendingRefundRow row) {
        Objects.requireNonNull(row, "row");
        if (!resolvedRefunds.contains(row.idempotencyKey())) {
            refunds.putIfAbsent(row.idempotencyKey(), row);
        }
        appendLine(refundLine(row));
    }

    public synchronized void markAiChargeResolved(String chargeKey) {
        if (chargeKey == null || chargeKey.isBlank()) {
            return;
        }
        resolvedAiCharges.add(chargeKey);
        aiCharges.remove(chargeKey);
        appendLine(TYPE_AI_CHARGE_RESOLVED + "\t" + escape(chargeKey));
    }

    public synchronized void markRefundResolved(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return;
        }
        resolvedRefunds.add(idempotencyKey);
        refunds.remove(idempotencyKey);
        appendLine(TYPE_REFUND_RESOLVED + "\t" + escape(idempotencyKey));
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
     *         original file and in-memory state untouched) when the rewrite failed
     */
    public synchronized boolean compact(
            Set<String> activeDeliveryIds,
            Set<String> activeChargeKeys,
            Set<String> activeRefundKeys) {
        syncFromFileLocked();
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

        Path tmpPath = journalPath.resolveSibling(journalPath.getFileName() + ".compact.tmp");
        try {
            long compactSize;
            try (FileChannel channel = FileChannel.open(
                    tmpPath,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE)) {
                for (String line : lines) {
                    writeFully(channel, (line + "\n").getBytes(StandardCharsets.UTF_8));
                }
                channel.force(true);
                compactSize = channel.size();
            }
            FileTime compactMtime = Files.getLastModifiedTime(tmpPath);
            try {
                Files.move(tmpPath, journalPath,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmpPath, journalPath, StandardCopyOption.REPLACE_EXISTING);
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
            lastReadOffset = compactSize;
            lastFileMtime = compactMtime;
            totalAppliedLines = lines.size();
            return true;
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Failed to compact durability journal " + journalPath
                    + "; keeping the existing journal unchanged", ex);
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
     * (DELIVERY_PROG / DELIVERY_DONE) never treat the entry as persisted. Legacy callers
     * (AI charge / refund) keep their previous in-memory behaviour by ignoring the result.
     * The consumed offset / mtime are advanced on success so later reads need no disk re-read.
     */
    private boolean appendLine(String line) {
        syncFromFileLocked();
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        boolean written = false;
        try (FileChannel channel = FileChannel.open(
                journalPath, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            writeFully(channel, bytes);
            channel.force(true);
            lastReadOffset = channel.size();
            written = true;
        } catch (IOException ex) {
            LOGGER.log(Level.WARNING, "Failed to persist durability journal entry to "
                    + journalPath + ": " + line, ex);
            return false;
        }
        totalAppliedLines++;
        try {
            lastFileMtime = Files.getLastModifiedTime(journalPath);
        } catch (IOException ignored) {
            lastFileMtime = null;
        }
        return written;
    }

    private static void writeFully(FileChannel channel, byte[] bytes) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }
    }

    /**
     * Incrementally merges the on-disk log into the in-memory mirror (union semantics; safe to
     * call often). An unchanged file (same size and mtime) returns without touching disk; a
     * grown file reads only the bytes past {@link #lastReadOffset}; a shrunk or same-size
     * rewritten file is re-read from offset 0. Corrupt lines are skipped with a WARNING.
     */
    private void syncFromFileLocked() {
        BasicFileAttributes attrs;
        try {
            if (!Files.exists(journalPath)) {
                return;
            }
            attrs = Files.readAttributes(journalPath, BasicFileAttributes.class);
        } catch (IOException ex) {
            LOGGER.log(Level.WARNING, "Failed to stat durability journal " + journalPath
                    + "; continuing with in-memory mirror", ex);
            return;
        }
        long size = attrs.size();
        FileTime mtime = attrs.lastModifiedTime();
        if (size == lastReadOffset && Objects.equals(mtime, lastFileMtime)) {
            return;
        }
        boolean fullReread = size <= lastReadOffset;
        long startOffset = fullReread ? 0L : lastReadOffset;
        byte[] bytes;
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
            bytes = buffer.toByteArray();
        } catch (IOException ex) {
            LOGGER.log(Level.WARNING, "Failed to read durability journal " + journalPath
                    + "; continuing with in-memory mirror", ex);
            return;
        }
        fileReadCount++;
        if (fullReread) {
            totalAppliedLines = 0;
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        for (String segment : text.split("\n", -1)) {
            String line = segment.endsWith("\r")
                    ? segment.substring(0, segment.length() - 1)
                    : segment;
            if (line.isBlank()) {
                continue;
            }
            try {
                applyLine(line);
                totalAppliedLines++;
            } catch (RuntimeException ex) {
                LOGGER.log(Level.WARNING, "Skipping corrupt durability journal line in "
                        + journalPath + ": " + line, ex);
            }
        }
        lastReadOffset = startOffset + bytes.length;
        lastFileMtime = mtime;
    }

    private void applyLine(String line) {
        String[] parts = line.split("\t", -1);
        switch (parts[0]) {
            case TYPE_DELIVERY_PROG -> {
                requireParts(parts, 3, line);
                String deliveryKey = unescape(parts[1]);
                int delivered = Integer.parseInt(parts[2]);
                deliveryProgress.merge(deliveryKey, Math.max(0, delivered), Math::max);
                updateMaxNumericDeliveryId(deliveryKey);
            }
            case TYPE_DELIVERY_DONE -> {
                requireParts(parts, 2, line);
                String deliveryKey = unescape(parts[1]);
                completedDeliveries.add(deliveryKey);
                if (fallbackDeliveries.remove(deliveryKey) != null) {
                    completedFallbackDeliveries.add(deliveryKey);
                }
                updateMaxNumericDeliveryId(deliveryKey);
            }
            case TYPE_PENDING_DELIVERY -> {
                requireParts(parts, 8, line);
                CookingDatabase.PendingDeliveryRow row = new CookingDatabase.PendingDeliveryRow(
                        unescape(parts[1]),
                        unescape(parts[2]),
                        unescape(parts[3]),
                        unescape(parts[4]),
                        Integer.parseInt(parts[5]),
                        Long.parseLong(parts[6]),
                        Long.parseLong(parts[7]));
                if (!completedDeliveries.contains(row.id())) {
                    fallbackDeliveries.putIfAbsent(row.id(), row);
                }
                updateMaxNumericDeliveryId(row.id());
            }
            case TYPE_HIGH_WATER -> {
                requireParts(parts, 2, line);
                long highWater = Long.parseLong(parts[1]);
                if (highWater > maxNumericDeliveryId) {
                    maxNumericDeliveryId = highWater;
                }
            }
            case TYPE_AI_CHARGE -> {
                requireParts(parts, 7, line);
                CookingDatabase.PendingAiChargeRow row = new CookingDatabase.PendingAiChargeRow(
                        unescape(parts[1]),
                        unescape(parts[2]),
                        unescape(parts[3]),
                        Long.parseLong(parts[4]),
                        unescape(parts[5]),
                        Long.parseLong(parts[6]));
                if (!resolvedAiCharges.contains(row.chargeKey())) {
                    aiCharges.putIfAbsent(row.chargeKey(), row);
                }
            }
            case TYPE_AI_CHARGE_RESOLVED -> {
                requireParts(parts, 2, line);
                String chargeKey = unescape(parts[1]);
                resolvedAiCharges.add(chargeKey);
                aiCharges.remove(chargeKey);
            }
            case TYPE_REFUND -> {
                requireParts(parts, 6, line);
                CookingDatabase.PendingRefundRow row = new CookingDatabase.PendingRefundRow(
                        unescape(parts[1]),
                        unescape(parts[2]),
                        Long.parseLong(parts[3]),
                        unescape(parts[4]),
                        Long.parseLong(parts[5]));
                if (!resolvedRefunds.contains(row.idempotencyKey())) {
                    refunds.putIfAbsent(row.idempotencyKey(), row);
                }
            }
            case TYPE_REFUND_RESOLVED -> {
                requireParts(parts, 2, line);
                String idempotencyKey = unescape(parts[1]);
                resolvedRefunds.add(idempotencyKey);
                refunds.remove(idempotencyKey);
            }
            default -> throw new IllegalArgumentException("unknown durability journal entry type: " + parts[0]);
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

    private static void requireParts(String[] parts, int expected, String line) {
        if (parts.length != expected) {
            throw new IllegalArgumentException(
                    "durability journal line has " + parts.length + " fields, expected " + expected + ": " + line);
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
