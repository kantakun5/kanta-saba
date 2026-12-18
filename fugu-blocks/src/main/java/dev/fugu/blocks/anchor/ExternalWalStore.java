package dev.fugu.blocks.anchor;

import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.model.BoundaryPhase;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.codec.Sha256;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * External anchor ledger (B-233b design 2.2.1/2.2.2): the ONLY external
 * source of truth is {@code external-anchor.wal.jsonl} (one immutable line per
 * anchor seq, {@code wal_line_seq == anchor_seq}) plus the immutable
 * per-item inventory snapshots {@code inventory-snapshots/anchor-<seq>.json};
 * {@code external-anchor.json} is a secondary mirror that must agree with the
 * last WAL line or everything halts.
 *
 * <p>Publish order is strict and durable at every step: (0) a referenced
 * restore manifest for {@code RESTORE_SEAL} rows, (1) the immutable snapshot
 * for snapshot-issuing rows (temp file, fsync, atomic rename, dir fsync,
 * separate-handle read-back) -- always BEFORE the WAL append that references
 * it, (2) WAL append + fsync + read-back, (3) mirror atomic update + fsync +
 * independent read-back. A snapshot left behind by a halt before the WAL
 * append is preserved but never used as evidence; startup verification only
 * ever checks snapshots actually referenced by WAL rows.
 */
public final class ExternalWalStore {

    /** One immutable per-item inventory record (a single confirmed physical item). */
    public record InventoryRecord(IndependentEvidenceArea area, String key, String value) {
        public InventoryRecord {
            Objects.requireNonNull(area, "area");
            checkToken(key, "key");
            checkToken(value, "value");
        }

        /** Canonical line form used in snapshots and deltas. */
        public String canonicalLine() {
            return area.name() + "|" + key + "|" + value;
        }

        public static InventoryRecord parseCanonicalLine(String line) {
            String[] parts = line.split("\\|", -1);
            if (parts.length != 3) {
                throw new IllegalArgumentException("inventory record line must have 3 fields: " + line);
            }
            return new InventoryRecord(
                    IndependentEvidenceArea.valueOf(parts[0]), parts[1], parts[2]);
        }
    }

    /** A (area, key) reference used by inventory deltas. */
    public record InventoryRef(IndependentEvidenceArea area, String key) {
        public InventoryRef {
            Objects.requireNonNull(area, "area");
            checkToken(key, "key");
        }

        public String canonicalLine() {
            return "D|" + area.name() + "|" + key;
        }
    }

    private static void checkToken(String value, String field) {
        if (value == null || value.isBlank() || value.length() > 512
                || value.contains("|") || value.contains("\n") || value.contains("\r")) {
            throw new IllegalArgumentException(field + " must be a non-blank token without '|' or newlines");
        }
    }

    /** Immutable inventory snapshot with records sorted canonically. */
    public record InventorySnapshot(
            long anchorSeq, String restoreSetId, long restoreGen, List<InventoryRecord> records) {
        public InventorySnapshot {
            if (anchorSeq < 1) {
                throw new IllegalArgumentException("snapshot anchorSeq must be >= 1");
            }
            if (restoreSetId == null || restoreSetId.isBlank()) {
                throw new IllegalArgumentException("snapshot restoreSetId must not be blank");
            }
            if (restoreGen < 0) {
                throw new IllegalArgumentException("snapshot restoreGen must be >= 0");
            }
            Objects.requireNonNull(records, "records");
            List<InventoryRecord> sorted = new ArrayList<>(records);
            sorted.sort((a, b) -> a.canonicalLine().compareTo(b.canonicalLine()));
            // One value per (area, key): duplicates are rejected even when the
            // values differ (a later record must never silently win).
            java.util.Set<String> seenKeys = new java.util.HashSet<>();
            for (InventoryRecord record : sorted) {
                String areaKey = record.area().name() + "|" + record.key();
                if (!seenKeys.add(areaKey)) {
                    throw new IllegalArgumentException(
                            "duplicate inventory (area,key) record: " + areaKey + " -> " + record);
                }
            }
            records = List.copyOf(sorted);
        }
    }

    /** Everything needed to publish one anchor row durably, in strict order. */
    public record PublishEnvelope(
            CanonicalStateDigest.AnchorCheckpoint checkpoint,
            long inventoryBaseAnchorSeq,
            String inventorySnapshotManifestSha256,
            long restoreGen,
            String externalInventoryDelta,
            InventorySnapshot snapshotToPublish,
            String restoreManifestJson) {

        public PublishEnvelope {
            Objects.requireNonNull(checkpoint, "checkpoint");
            if (inventoryBaseAnchorSeq < 1 || inventoryBaseAnchorSeq > checkpoint.anchorSeq()) {
                throw new IllegalArgumentException("inventoryBaseAnchorSeq must be in 1..anchorSeq");
            }
            if (inventorySnapshotManifestSha256 != null
                    && !CustomBlockContract.isValidSha256(inventorySnapshotManifestSha256)) {
                throw new IllegalArgumentException("inventorySnapshotManifestSha256 must be 64 lowercase hex");
            }
            if (restoreGen < 0) {
                throw new IllegalArgumentException("restoreGen must be >= 0");
            }
            if (externalInventoryDelta == null) {
                externalInventoryDelta = "";
            }
            if (externalInventoryDelta.contains("\r")) {
                throw new IllegalArgumentException("externalInventoryDelta must use \\n line separators");
            }
        }

        public boolean isSnapshotIssuing() {
            return inventoryBaseAnchorSeq == checkpoint.anchorSeq();
        }
    }

    public record PublishReceipt(long anchorSeq, String snapshotManifestSha256, long restoreGen) {}

    /** One parsed WAL line: the 24 stored checkpoint columns plus inventory binding. */
    public record WalEntry(
            CanonicalStateDigest.AnchorCheckpoint checkpoint,
            long inventoryBaseAnchorSeq,
            String inventorySnapshotManifestSha256,
            long restoreGen,
            String externalInventoryDelta) {

        public boolean storedEquals(WalEntry other) {
            return other != null
                    && checkpoint.storedEquals(other.checkpoint)
                    && inventoryBaseAnchorSeq == other.inventoryBaseAnchorSeq
                    && Objects.equals(inventorySnapshotManifestSha256,
                            other.inventorySnapshotManifestSha256)
                    && restoreGen == other.restoreGen
                    && Objects.equals(externalInventoryDelta, other.externalInventoryDelta);
        }
    }

    /** One RESTORE_SEAL row read back from the WAL. */
    public record RestoreSeal(
            long sealSeq,
            long restoredFromLocalSeq,
            long supersedesAnchorSeq,
            String supersedesRestoreSetId,
            String restoreSetId,
            String restoreManifestSha256,
            long restoreGen) {}

    /** Step 1a self-consistency verdict over the external ledger only. */
    public record VerificationReport(
            boolean ok,
            List<String> problems,
            List<WalEntry> entries,
            Map<Long, Map<IndependentEvidenceArea, String>> digestsBySeq,
            List<Long> unreferencedSnapshotSeqs,
            List<RestoreSeal> restoreSeals) {

        public VerificationReport {
            problems = List.copyOf(problems);
            entries = List.copyOf(entries);
            unreferencedSnapshotSeqs = List.copyOf(unreferencedSnapshotSeqs);
            restoreSeals = List.copyOf(restoreSeals);
            Map<Long, Map<IndependentEvidenceArea, String>> copy = new TreeMap<>();
            for (Map.Entry<Long, Map<IndependentEvidenceArea, String>> e : digestsBySeq.entrySet()) {
                copy.put(e.getKey(), Map.copyOf(e.getValue()));
            }
            digestsBySeq = Map.copyOf(copy);
        }

        public long maxSeq() {
            return entries.isEmpty() ? 0L : entries.get(entries.size() - 1).checkpoint().anchorSeq();
        }
    }

    /** Test-only crash-injection points (package-private seam). */
    public enum FailPoint {
        BEFORE_SNAPSHOT_WRITE,
        AFTER_SNAPSHOT_BEFORE_WAL,
        BEFORE_WAL_APPEND,
        AFTER_WAL_BEFORE_MIRROR
    }

    @FunctionalInterface
    public interface IoFailureHook {
        void on(FailPoint point) throws IOException;
    }

    /**
     * Directory durability strategy (P1-4): after a file fsync + atomic rename,
     * the parent directory must be synced or the publish stops. Failures are
     * never swallowed: any {@link IOException} aborts the durable publish.
     *
     * <p>The default OS strategy opens the directory with {@code FileChannel}
     * and forces it; on Windows NTFS {@code FileChannel.open(dir)} always
     * throws {@code AccessDeniedException}, so the default publish path fails
     * closed there — callers on such platforms must inject a platform-appropriate
     * implementation through {@link ExternalWalStore#ExternalWalStore(Path, DirectorySyncer)}.
     */
    @FunctionalInterface
    public interface DirectorySyncer {
        void sync(Path directory) throws IOException;
    }

    /** Strict OS directory sync: open + force, propagate any failure. */
    public static DirectorySyncer osDirectorySyncer() {
        return directory -> {
            try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
                channel.force(true);
            }
        };
    }

    public static final String WAL_FILE_NAME = "external-anchor.wal.jsonl";
    public static final String MIRROR_FILE_NAME = "external-anchor.json";
    public static final String SNAPSHOT_DIR_NAME = "inventory-snapshots";

    private final Path dir;
    private final DirectorySyncer directorySyncer;
    private volatile IoFailureHook failureHook;
    private volatile long cachedMaxSeq = -1L;
    private volatile long cachedRestoreGen = -1L;

    /** Default strict store: OS directory fsync; failure aborts publish (never best-effort). */
    public ExternalWalStore(Path externalAnchorDir) {
        this(externalAnchorDir, osDirectorySyncer());
    }

    /** Store with an injected directory-sync strategy (platform adapters / tests). */
    public ExternalWalStore(Path externalAnchorDir, DirectorySyncer directorySyncer) {
        Objects.requireNonNull(externalAnchorDir, "externalAnchorDir");
        this.dir = externalAnchorDir.toAbsolutePath().normalize();
        this.directorySyncer = Objects.requireNonNull(directorySyncer, "directorySyncer");
    }

    public DirectorySyncer directorySyncer() {
        return directorySyncer;
    }

    /** Package-private test seam: throw from the hook to simulate a crash. */
    void setFailureHookForTest(IoFailureHook hook) {
        this.failureHook = hook;
    }

    /** Cached ledger tail (max seq); updated by every successful publish, loaded once. */
    public long lastSeq() throws IOException {
        ensureTailCacheLoaded();
        return cachedMaxSeq;
    }

    /** Cached restore generation of the ledger tail; updated by every successful publish. */
    public long currentRestoreGen() throws IOException {
        ensureTailCacheLoaded();
        return cachedRestoreGen;
    }

    private synchronized void ensureTailCacheLoaded() throws IOException {
        if (cachedMaxSeq >= 0) {
            return;
        }
        List<WalEntry> entries = readWalEntriesStrict();
        if (entries.isEmpty()) {
            cachedMaxSeq = 0L;
            cachedRestoreGen = 0L;
        } else {
            WalEntry last = entries.get(entries.size() - 1);
            cachedMaxSeq = last.checkpoint().anchorSeq();
            cachedRestoreGen = last.restoreGen();
        }
    }

    private void updateTailCache(long maxSeq, long restoreGen) {
        cachedMaxSeq = maxSeq;
        cachedRestoreGen = restoreGen;
    }

    private void hook(FailPoint point) throws IOException {
        IoFailureHook h = failureHook;
        if (h != null) {
            h.on(point);
        }
    }

    public Path dir() {
        return dir;
    }

    public Path walPath() {
        return dir.resolve(WAL_FILE_NAME);
    }

    public Path mirrorPath() {
        return dir.resolve(MIRROR_FILE_NAME);
    }

    public Path snapshotDir() {
        return dir.resolve(SNAPSHOT_DIR_NAME);
    }

    public Path snapshotPath(long anchorSeq) {
        return snapshotDir().resolve("anchor-" + anchorSeq + ".json");
    }

    public Path restoreManifestPath(String restoreSetId) {
        if (restoreSetId == null || restoreSetId.isBlank()
                || restoreSetId.contains("/") || restoreSetId.contains("\\")
                || restoreSetId.contains("..")) {
            throw new IllegalArgumentException("restoreSetId is not a safe file token: " + restoreSetId);
        }
        return dir.resolve("restore-manifest-" + restoreSetId + ".json");
    }

    // --------------------------------------------------------------- publishing

    /**
     * Publishes one anchor row strictly in order: referenced restore manifest
     * (seals only), referenced immutable snapshot, WAL append, mirror. Every
     * step is fsynced and read back through a separate handle before the next
     * begins; any failure throws and leaves already-durable artifacts in place
     * (orphan snapshots are preserved, never silently deleted or reused).
     */
    public synchronized PublishReceipt publish(PublishEnvelope envelope) throws IOException {
        Objects.requireNonNull(envelope, "envelope");
        var cp = envelope.checkpoint();
        validateCheckpointForPublish(cp);
        BoundaryPhase phase = BoundaryPhase.fromWireName(cp.boundaryPhase());

        List<WalEntry> existing = readWalEntriesStrict();
        if (!existing.isEmpty()) {
            WalEntry tail = existing.get(existing.size() - 1);
            updateTailCache(tail.checkpoint().anchorSeq(), tail.restoreGen());
        }
        long expectedSeq = existing.size() + 1L;
        if (cp.anchorSeq() != expectedSeq) {
            throw new IllegalStateException(
                    "anchor seq gap: expected " + expectedSeq + " but got " + cp.anchorSeq());
        }
        String expectedPrev = existing.isEmpty()
                ? CanonicalStateDigest.genesisChainDigest(cp.deploymentId(), cp.restoreSetId())
                : existing.get(existing.size() - 1).checkpoint().eventChainDigest();
        if (!expectedPrev.equals(cp.prevChainDigest())) {
            throw new IllegalStateException("prev_chain_digest mismatch at seq " + cp.anchorSeq());
        }
        if (cp.anchorSeq() == 1 && !envelope.isSnapshotIssuing()) {
            throw new IllegalStateException("INIT_EMPTY row (seq 1) must issue its own inventory snapshot");
        }
        if (phase == BoundaryPhase.RESTORE_SEAL && !envelope.isSnapshotIssuing()) {
            throw new IllegalStateException("RESTORE_SEAL row must issue its own inventory snapshot");
        }

        String manifestSha;
        if (envelope.isSnapshotIssuing()) {
            var snapshot = envelope.snapshotToPublish();
            if (snapshot == null) {
                throw new IllegalStateException("snapshot-issuing row requires snapshotToPublish");
            }
            if (snapshot.anchorSeq() != cp.anchorSeq()
                    || !snapshot.restoreSetId().equals(cp.restoreSetId())
                    || snapshot.restoreGen() != envelope.restoreGen()) {
                throw new IllegalStateException("snapshot identity does not match checkpoint/envelope");
            }
            Map<IndependentEvidenceArea, String> digests = computeDigests(snapshot.records());
            requireDigest(cp.coreIndependentDigest(), digests.get(IndependentEvidenceArea.CORE), "core");
            requireDigest(cp.worldIndependentDigest(), digests.get(IndependentEvidenceArea.WORLD), "world");
            requireDigest(cp.playersIndependentDigest(), digests.get(IndependentEvidenceArea.PLAYERS), "players");
            requireDigest(cp.gatewayIndependentDigest(), digests.get(IndependentEvidenceArea.GATEWAY), "gateway");
            byte[] bytes = canonicalSnapshotBytes(snapshot);
            manifestSha = Sha256.hex(Sha256.digest(bytes));
            if (envelope.inventorySnapshotManifestSha256() != null
                    && !envelope.inventorySnapshotManifestSha256().equals(manifestSha)) {
                throw new IllegalStateException("envelope snapshot manifest sha does not match snapshot bytes");
            }
            if (!envelope.externalInventoryDelta().isEmpty()) {
                throw new IllegalStateException("snapshot-issuing rows carry no delta (snapshot is the baseline)");
            }
            hook(FailPoint.BEFORE_SNAPSHOT_WRITE);
            writeDurablyBytes(snapshotPath(cp.anchorSeq()), bytes, false);
            hook(FailPoint.AFTER_SNAPSHOT_BEFORE_WAL);
        } else {
            if (envelope.snapshotToPublish() != null) {
                throw new IllegalStateException("non-issuing rows must not carry a snapshot to publish");
            }
            manifestSha = envelope.inventorySnapshotManifestSha256();
            if (manifestSha == null) {
                throw new IllegalStateException("non-issuing rows must reference a base snapshot sha");
            }
            Path baseFile = snapshotPath(envelope.inventoryBaseAnchorSeq());
            if (!Files.isRegularFile(baseFile, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("referenced base snapshot missing: " + baseFile);
            }
            String actual = Sha256.hex(Sha256.digest(Files.readAllBytes(baseFile)));
            if (!actual.equals(manifestSha)) {
                throw new IllegalStateException("referenced base snapshot sha mismatch at seq "
                        + envelope.inventoryBaseAnchorSeq());
            }
        }

        if (phase == BoundaryPhase.RESTORE_SEAL) {
            publishRestoreManifest(cp, envelope);
            hook(FailPoint.AFTER_SNAPSHOT_BEFORE_WAL);
        }

        WalEntry entry = new WalEntry(
                cp, envelope.inventoryBaseAnchorSeq(), manifestSha,
                envelope.restoreGen(), envelope.externalInventoryDelta());
        String line = entryToJson(entry);
        hook(FailPoint.BEFORE_WAL_APPEND);
        appendLineDurably(walPath(), line);
        List<WalEntry> after = readWalEntriesStrict();
        if (after.isEmpty() || !after.get(after.size() - 1).storedEquals(entry)) {
            throw new IOException("WAL read-back mismatch at seq " + cp.anchorSeq());
        }
        hook(FailPoint.AFTER_WAL_BEFORE_MIRROR);
        writeDurablyBytes(mirrorPath(), (line + "\n").getBytes(StandardCharsets.UTF_8), true);
        WalEntry mirror = readMirrorEntry()
                .orElseThrow(() -> new IOException("mirror missing after durable write"));
        if (!mirror.storedEquals(entry)) {
            throw new IOException("mirror read-back mismatch at seq " + cp.anchorSeq());
        }
        updateTailCache(cp.anchorSeq(), envelope.restoreGen());
        return new PublishReceipt(cp.anchorSeq(), manifestSha, envelope.restoreGen());
    }

    private void publishRestoreManifest(CanonicalStateDigest.AnchorCheckpoint cp, PublishEnvelope envelope)
            throws IOException {
        String json = envelope.restoreManifestJson();
        if (json == null || json.isBlank()) {
            throw new IllegalStateException("RESTORE_SEAL requires restoreManifestJson");
        }
        if (cp.restoreManifestSha256() == null
                || !cp.restoreManifestSha256().equals(Sha256.hexOfUtf8(json))) {
            throw new IllegalStateException("restore manifest sha does not match checkpoint");
        }
        Map<String, Object> fields = parseFlatJson(json);
        checkManifestFields(fields, cp, envelope.restoreGen());
        writeDurablyBytes(
                restoreManifestPath(cp.restoreSetId()), json.getBytes(StandardCharsets.UTF_8), false);
    }

    private static void checkManifestFields(
            Map<String, Object> fields, CanonicalStateDigest.AnchorCheckpoint cp, long restoreGen) {
        String expected = "restoreSetId=" + cp.restoreSetId()
                + ",sealAnchorSeq=" + cp.anchorSeq()
                + ",supersedesRestoreSetId=" + cp.supersedesRestoreSetId()
                + ",supersedesAnchorSeq=" + cp.supersedesAnchorSeq()
                + ",restoredFromLocalSeq=" + cp.restoredFromLocalSeq()
                + ",restoreGen=" + restoreGen;
        String actual = "restoreSetId=" + fields.get("restoreSetId")
                + ",sealAnchorSeq=" + fields.get("sealAnchorSeq")
                + ",supersedesRestoreSetId=" + fields.get("supersedesRestoreSetId")
                + ",supersedesAnchorSeq=" + fields.get("supersedesAnchorSeq")
                + ",restoredFromLocalSeq=" + fields.get("restoredFromLocalSeq")
                + ",restoreGen=" + fields.get("restoreGen");
        if (!expected.equals(actual)) {
            throw new IllegalStateException(
                    "restore manifest fields mismatch: expected [" + expected + "] actual [" + actual + "]");
        }
    }

    private static void validateCheckpointForPublish(CanonicalStateDigest.AnchorCheckpoint cp) {
        if (cp.walLineSeq() != cp.anchorSeq()) {
            throw new IllegalArgumentException("walLineSeq must equal anchorSeq");
        }
        if (cp.schemaVersion() != 1) {
            throw new IllegalArgumentException("schemaVersion must be 1");
        }
        for (String digest : new String[] {
            cp.canonicalStateDigest(), cp.eventChainDigest(), cp.prevChainDigest(),
            cp.coreIndependentDigest(), cp.worldIndependentDigest(),
            cp.playersIndependentDigest(), cp.gatewayIndependentDigest()}) {
            if (!CustomBlockContract.isValidSha256(digest)) {
                throw new IllegalArgumentException("checkpoint digest fields must be 64 lowercase hex");
            }
        }
        if (!cp.computeEventChainDigest().equals(cp.eventChainDigest())) {
            throw new IllegalStateException(
                    "eventChainDigest does not match recomputation over the 23-col chain input");
        }
    }

    private static void requireDigest(String checkpointValue, String computed, String area) {
        if (!checkpointValue.equals(computed)) {
            throw new IllegalStateException(area + " independent digest mismatch vs snapshot records");
        }
    }

    // ------------------------------------------------------------------- reads

    /** Strict WAL read: contiguous seq 1..N, trailing newline, no blank lines. */
    public List<WalEntry> readWalEntriesStrict() throws IOException {
        Path wal = walPath();
        if (!Files.isRegularFile(wal, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        String content = Files.readString(wal, StandardCharsets.UTF_8);
        if (content.isEmpty()) {
            return List.of();
        }
        if (!content.endsWith("\n")) {
            throw new IOException("WAL lacks trailing newline (incomplete tail) at " + wal);
        }
        String[] lines = content.substring(0, content.length() - 1).split("\n", -1);
        List<WalEntry> entries = new ArrayList<>(lines.length);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].isBlank()) {
                throw new IOException("WAL blank line at index " + i);
            }
            WalEntry entry;
            try {
                entry = parseEntryJson(lines[i]);
            } catch (RuntimeException ex) {
                throw new IOException("WAL line " + (i + 1) + " is not a valid entry: " + ex.getMessage(), ex);
            }
            if (entry.checkpoint().anchorSeq() != i + 1L) {
                throw new IOException("WAL sequence gap: line " + (i + 1) + " has anchorSeq "
                        + entry.checkpoint().anchorSeq());
            }
            entries.add(entry);
        }
        return entries;
    }

    public Optional<WalEntry> readMirrorEntry() throws IOException {
        Path mirror = mirrorPath();
        if (!Files.isRegularFile(mirror, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        String content = Files.readString(mirror, StandardCharsets.UTF_8).strip();
        if (content.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(parseEntryJson(content));
        } catch (RuntimeException ex) {
            throw new IOException("mirror is not a valid entry: " + ex.getMessage(), ex);
        }
    }

    /** Snapshot files on disk whose seq no WAL row references as its base. */
    public List<Long> findUnreferencedSnapshotSeqs() throws IOException {
        Set<Long> referenced = new TreeSet<>();
        for (WalEntry e : readWalEntriesStrict()) {
            referenced.add(e.inventoryBaseAnchorSeq());
        }
        List<Long> orphans = new ArrayList<>();
        Path snapshots = snapshotDir();
        if (Files.isDirectory(snapshots)) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(snapshots, "anchor-*.json")) {
                for (Path p : stream) {
                    String name = p.getFileName().toString();
                    String num = name.substring("anchor-".length(), name.length() - ".json".length());
                    try {
                        long seq = Long.parseLong(num);
                        if (!referenced.contains(seq)) {
                            orphans.add(seq);
                        }
                    } catch (NumberFormatException ignored) {
                        // foreign file in the snapshot dir: not ours to classify here
                    }
                }
            }
        }
        orphans.sort(Long::compareTo);
        return orphans;
    }

    /**
     * Surviving-interval list derived from the WAL seal chain (Step 2c input):
     * {@code [1..r1], [s1..r2], ..., [sm..maxSeq]} as inclusive [from,to] pairs.
     */
    public List<long[]> expectedSurvivingIntervals(List<WalEntry> entries) {
        List<long[]> intervals = new ArrayList<>();
        if (entries.isEmpty()) {
            return intervals;
        }
        long start = 1L;
        for (RestoreSeal seal : restoreSealsOf(entries)) {
            intervals.add(new long[] {start, seal.restoredFromLocalSeq()});
            start = seal.sealSeq();
        }
        intervals.add(new long[] {start, entries.get(entries.size() - 1).checkpoint().anchorSeq()});
        return intervals;
    }

    public static List<RestoreSeal> restoreSealsOf(List<WalEntry> entries) {
        List<RestoreSeal> seals = new ArrayList<>();
        for (WalEntry e : entries) {
            var cp = e.checkpoint();
            if ("RESTORE_SEAL".equals(cp.boundaryPhase())) {
                seals.add(new RestoreSeal(
                        cp.anchorSeq(),
                        cp.restoredFromLocalSeq() == null ? -1L : cp.restoredFromLocalSeq(),
                        cp.supersedesAnchorSeq() == null ? -1L : cp.supersedesAnchorSeq(),
                        cp.supersedesRestoreSetId(),
                        cp.restoreSetId(),
                        cp.restoreManifestSha256(),
                        e.restoreGen()));
            }
        }
        return seals;
    }

    // -------------------------------------------------------------- verification

    /**
     * Step 1a external self-consistency (design 2.2.1): WAL contiguity and
     * chain recomputation, every referenced snapshot present with matching
     * manifest sha, full-generation inventory reconstruction with the four
     * independent digests recomputed per generation, mirror agreement with
     * the last WAL line, and the monotonic multi-seal RESTORE_SEAL chain
     * ({@code s_{i-1} <= r_i <= s_i - 1}) against immutable restore manifests.
     * Unreferenced (orphan) snapshots are listed, never used as evidence.
     */
    public VerificationReport verifyExternalSelfConsistency() {
        List<String> problems = new ArrayList<>();
        List<WalEntry> entries;
        try {
            entries = readWalEntriesStrict();
        } catch (Exception ex) {
            problems.add("WAL_UNREADABLE:" + ex.getMessage());
            return new VerificationReport(false, problems, List.of(), Map.of(), List.of(), List.of());
        }
        List<Long> orphans;
        try {
            orphans = findUnreferencedSnapshotSeqs();
        } catch (Exception ex) {
            problems.add("SNAPSHOT_SCAN_FAILED:" + ex.getMessage());
            orphans = List.of();
        }
        if (entries.isEmpty()) {
            problems.add("WAL_ABSENT_OR_EMPTY");
            return new VerificationReport(false, problems, entries, Map.of(), orphans, List.of());
        }

        Map<Long, Map<IndependentEvidenceArea, String>> digestsBySeq = new TreeMap<>();
        Map<Long, String> baseShaBySeq = new TreeMap<>();
        Map<Long, WalEntry> entryBySeq = new TreeMap<>();
        for (WalEntry e : entries) {
            entryBySeq.put(e.checkpoint().anchorSeq(), e);
        }

        // Chain recomputation + genesis/prev linkage over the full 1..N ledger.
        for (int i = 0; i < entries.size(); i++) {
            WalEntry e = entries.get(i);
            var cp = e.checkpoint();
            long seq = i + 1L;
            if (!cp.verifyEventChainDigest()) {
                problems.add("EVENT_CHAIN_DIGEST_MISMATCH:seq=" + seq);
            }
            if (i == 0) {
                String genesis = CanonicalStateDigest.genesisChainDigest(
                        cp.deploymentId(), cp.restoreSetId());
                if (!genesis.equals(cp.prevChainDigest())) {
                    problems.add("GENESIS_PREV_CHAIN_MISMATCH:seq=1");
                }
            } else if (!cp.prevChainDigest()
                    .equals(entries.get(i - 1).checkpoint().eventChainDigest())) {
                problems.add("PREV_CHAIN_LINK_MISMATCH:seq=" + seq);
            }
            String previousSha = baseShaBySeq.get(e.inventoryBaseAnchorSeq());
            if (previousSha != null && !previousSha.equals(e.inventorySnapshotManifestSha256())) {
                problems.add("SNAPSHOT_REF_SHA_INCONSISTENT:base=" + e.inventoryBaseAnchorSeq());
            }
            baseShaBySeq.put(e.inventoryBaseAnchorSeq(), e.inventorySnapshotManifestSha256());
        }

        // Referenced snapshots: existence, manifest sha, issuing-entry identity.
        Map<Long, InventorySnapshot> snapshotsByBase = new TreeMap<>();
        for (Map.Entry<Long, String> ref : baseShaBySeq.entrySet()) {
            long base = ref.getKey();
            WalEntry issuing = entryBySeq.get(base);
            if (issuing == null || issuing.inventoryBaseAnchorSeq() != base) {
                problems.add("SNAPSHOT_BASE_WITHOUT_ISSUING_ROW:base=" + base);
                continue;
            }
            Path file = snapshotPath(base);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                problems.add("REFERENCED_SNAPSHOT_MISSING:base=" + base);
                continue;
            }
            byte[] bytes;
            try {
                bytes = Files.readAllBytes(file);
            } catch (IOException ex) {
                problems.add("REFERENCED_SNAPSHOT_UNREADABLE:base=" + base);
                continue;
            }
            if (!Sha256.hex(Sha256.digest(bytes)).equals(ref.getValue())) {
                problems.add("SNAPSHOT_MANIFEST_SHA_MISMATCH:base=" + base);
                continue;
            }
            try {
                InventorySnapshot snapshot = parseSnapshotBytes(bytes);
                snapshotsByBase.put(base, snapshot);
                if (snapshot.anchorSeq() != base) {
                    problems.add("SNAPSHOT_SEQ_MISMATCH:base=" + base);
                }
                if (!snapshot.restoreSetId().equals(issuing.checkpoint.restoreSetId())) {
                    problems.add("SNAPSHOT_RESTORE_SET_MISMATCH:base=" + base);
                }
                if (snapshot.restoreGen() != issuing.restoreGen()) {
                    problems.add("SNAPSHOT_RESTORE_GEN_MISMATCH:base=" + base);
                }
            } catch (RuntimeException ex) {
                problems.add("SNAPSHOT_PARSE_FAILED:base=" + base + ":" + ex.getMessage());
            }
        }

        // Seal chain: monotonic restored-from bounds + immutable manifests.
        List<RestoreSeal> seals = restoreSealsOf(entries);
        verifySealChain(entries, seals, problems);

        // Full-generation reconstruction: snapshots at bases, deltas after.
        Map<IndependentEvidenceArea, TreeMap<String, String>> inventory = new EnumMap<>(IndependentEvidenceArea.class);
        for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
            inventory.put(area, new TreeMap<>());
        }
        boolean started = false;
        long sealsSeen = 0;
        for (WalEntry e : entries) {
            var cp = e.checkpoint();
            long seq = cp.anchorSeq();
            if ("RESTORE_SEAL".equals(cp.boundaryPhase())) {
                sealsSeen++;
            }
            if (e.restoreGen() != sealsSeen) {
                problems.add("RESTORE_GEN_MISMATCH:seq=" + seq
                        + " expected=" + sealsSeen + " actual=" + e.restoreGen());
            }
            if (e.inventoryBaseAnchorSeq() == seq) {
                InventorySnapshot snapshot = snapshotsByBase.get(seq);
                if (snapshot == null) {
                    problems.add("RECONSTRUCTION_NO_SNAPSHOT:seq=" + seq);
                    continue;
                }
                for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
                    inventory.get(area).clear();
                }
                for (InventoryRecord r : snapshot.records()) {
                    if (inventory.get(r.area()).putIfAbsent(r.key(), r.value()) != null) {
                        problems.add("SNAPSHOT_DUPLICATE_AREA_KEY:seq=" + seq + ":" + r.canonicalLine());
                    }
                }
                started = true;
            } else if (!started) {
                problems.add("RECONSTRUCTION_BEFORE_FIRST_SNAPSHOT:seq=" + seq);
                continue;
            } else {
                applyDelta(inventory, e.externalInventoryDelta(), seq, problems);
            }
            Map<IndependentEvidenceArea, String> digests = computeDigestsFromInventory(inventory);
            digestsBySeq.put(seq, digests);
            if (!digests.get(IndependentEvidenceArea.CORE).equals(cp.coreIndependentDigest())
                    || !digests.get(IndependentEvidenceArea.WORLD).equals(cp.worldIndependentDigest())
                    || !digests.get(IndependentEvidenceArea.PLAYERS).equals(cp.playersIndependentDigest())
                    || !digests.get(IndependentEvidenceArea.GATEWAY).equals(cp.gatewayIndependentDigest())) {
                problems.add("RECONSTRUCTED_DIGEST_MISMATCH:seq=" + seq);
            }
        }

        // Mirror must equal the last WAL line on all 24 cols + inventory binding.
        try {
            Optional<WalEntry> mirror = readMirrorEntry();
            if (mirror.isEmpty()) {
                problems.add("MIRROR_MISSING");
            } else if (!mirror.get().storedEquals(entries.get(entries.size() - 1))) {
                problems.add("MIRROR_MISMATCH_WITH_LAST_WAL_LINE");
            }
        } catch (Exception ex) {
            problems.add("MIRROR_UNREADABLE:" + ex.getMessage());
        }

        return new VerificationReport(
                problems.isEmpty(), problems, entries, digestsBySeq, orphans, seals);
    }

    private void verifySealChain(List<WalEntry> entries, List<RestoreSeal> seals, List<String> problems) {
        long prevSealSeq = 0L;
        for (int i = 0; i < seals.size(); i++) {
            RestoreSeal seal = seals.get(i);
            long s = seal.sealSeq();
            long r = seal.restoredFromLocalSeq();
            long lower = i == 0 ? 1L : prevSealSeq;
            if (r < lower || r > s - 1) {
                problems.add("RESTORE_SEAL_NON_MONOTONIC:seal=" + s
                        + " restoredFrom=" + r + " lowerBound=" + lower);
            }
            if (seal.supersedesAnchorSeq() != s - 1) {
                problems.add("RESTORE_SEAL_SUPERSEDES_MISMATCH:seal=" + s);
            }
            if (s - 2 >= 0 && s - 2 < entries.size()) {
                String supersededSet = entries.get((int) (s - 2)).checkpoint().restoreSetId();
                if (!Objects.equals(supersededSet, seal.supersedesRestoreSetId())) {
                    problems.add("RESTORE_SEAL_SUPERSEDED_SET_MISMATCH:seal=" + s);
                }
            }
            if (seal.restoreManifestSha256() == null) {
                problems.add("RESTORE_SEAL_MANIFEST_SHA_MISSING:seal=" + s);
                continue;
            }
            Path manifest = restoreManifestPath(seal.restoreSetId());
            if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)) {
                problems.add("RESTORE_MANIFEST_MISSING:seal=" + s);
                continue;
            }
            try {
                String json = Files.readString(manifest, StandardCharsets.UTF_8);
                if (!Sha256.hexOfUtf8(json).equals(seal.restoreManifestSha256())) {
                    problems.add("RESTORE_MANIFEST_SHA_MISMATCH:seal=" + s);
                    continue;
                }
                Map<String, Object> fields = parseFlatJson(json);
                var cp = entries.get((int) (s - 1)).checkpoint();
                checkManifestFields(fields, cp, seal.restoreGen());
            } catch (IllegalStateException ex) {
                problems.add("RESTORE_MANIFEST_FIELDS_MISMATCH:seal=" + s);
            } catch (Exception ex) {
                problems.add("RESTORE_MANIFEST_UNREADABLE:seal=" + s);
            }
            prevSealSeq = s;
        }
    }

    private static void applyDelta(
            Map<IndependentEvidenceArea, TreeMap<String, String>> inventory,
            String delta, long seq, List<String> problems) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        for (String line : delta.split("\n", -1)) {
            if (line.isEmpty()) {
                continue;
            }
            try {
                if (line.startsWith("A|")) {
                    InventoryRecord r = InventoryRecord.parseCanonicalLine(line.substring(2));
                    if (inventory.get(r.area()).putIfAbsent(r.key(), r.value()) != null) {
                        problems.add("DELTA_ADD_DUPLICATE:seq=" + seq + ":" + r.canonicalLine());
                    }
                } else if (line.startsWith("D|")) {
                    String[] parts = line.split("\\|", -1);
                    if (parts.length != 3) {
                        throw new IllegalArgumentException("bad DEL line");
                    }
                    var area = IndependentEvidenceArea.valueOf(parts[1]);
                    if (inventory.get(area).remove(parts[2]) == null) {
                        problems.add("DELTA_REMOVE_MISSING:seq=" + seq + ":" + line);
                    }
                } else {
                    problems.add("DELTA_LINE_UNRECOGNISED:seq=" + seq + ":" + line);
                }
            } catch (RuntimeException ex) {
                problems.add("DELTA_PARSE_FAILED:seq=" + seq + ":" + line);
            }
        }
    }

    // --------------------------------------------------------- digest computation

    /** Per-area digests of an inventory record set (deterministic sorted lines). */
    public static Map<IndependentEvidenceArea, String> computeDigests(Collection<InventoryRecord> records) {
        Map<IndependentEvidenceArea, TreeMap<String, String>> inventory = new EnumMap<>(IndependentEvidenceArea.class);
        for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
            inventory.put(area, new TreeMap<>());
        }
        for (InventoryRecord r : records) {
            // Duplicate (area,key) with any value is a caller bug: never let a
            // later record silently overwrite an earlier one.
            if (inventory.get(r.area()).putIfAbsent(r.key(), r.value()) != null) {
                throw new IllegalArgumentException(
                        "duplicate inventory (area,key) record: " + r.area().name() + "|" + r.key());
            }
        }
        return computeDigestsFromInventory(inventory);
    }

    private static Map<IndependentEvidenceArea, String> computeDigestsFromInventory(
            Map<IndependentEvidenceArea, TreeMap<String, String>> inventory) {
        Map<IndependentEvidenceArea, String> digests = new EnumMap<>(IndependentEvidenceArea.class);
        for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : inventory.get(area).entrySet()) {
                sb.append(area.name()).append('|').append(e.getKey()).append('|')
                        .append(e.getValue()).append('\n');
            }
            digests.put(area, Sha256.hexOfUtf8(sb.toString()));
        }
        return digests;
    }

    /** Canonical delta text for adds/removes (sorted lines, \\n-joined). */
    public static String canonicalDelta(
            Collection<InventoryRecord> adds, Collection<InventoryRef> removes) {
        Set<String> lines = new TreeSet<>();
        for (InventoryRecord r : adds) {
            lines.add("A|" + r.canonicalLine());
        }
        for (InventoryRef r : removes) {
            lines.add(r.canonicalLine());
        }
        return String.join("\n", lines);
    }

    /** Returns a copy of {@code cp} with its recomputed event chain digest. */
    public static CanonicalStateDigest.AnchorCheckpoint withEventChainDigest(
            CanonicalStateDigest.AnchorCheckpoint cp) {
        return new CanonicalStateDigest.AnchorCheckpoint(
                cp.anchorSeq(), cp.walLineSeq(), cp.boundaryId(), cp.boundaryStepSeq(),
                cp.boundaryPhase(), cp.boundaryOutcome(), cp.boundaryDomain(), cp.boundaryRefId(),
                cp.deploymentId(), cp.controlEpoch(), cp.restoreSetId(), cp.restoreManifestSha256(),
                cp.supersedesRestoreSetId(), cp.supersedesAnchorSeq(), cp.restoredFromLocalSeq(),
                cp.schemaVersion(), cp.canonicalStateDigest(), cp.computeEventChainDigest(),
                cp.prevChainDigest(), cp.coreIndependentDigest(), cp.worldIndependentDigest(),
                cp.playersIndependentDigest(), cp.gatewayIndependentDigest(), cp.createdEpochMs());
    }

    // ------------------------------------------------------------ snapshot codec

    public static byte[] canonicalSnapshotBytes(InventorySnapshot snapshot) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"anchorSeq\":").append(snapshot.anchorSeq());
        sb.append(",\"restoreSetId\":").append(jsonString(snapshot.restoreSetId()));
        sb.append(",\"restoreGen\":").append(snapshot.restoreGen());
        sb.append(",\"records\":[");
        boolean first = true;
        for (InventoryRecord r : snapshot.records()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(jsonString(r.canonicalLine()));
        }
        sb.append("]}");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static String snapshotManifestSha256(InventorySnapshot snapshot) {
        return Sha256.hex(Sha256.digest(canonicalSnapshotBytes(snapshot)));
    }

    public static InventorySnapshot parseSnapshotBytes(byte[] bytes) {
        String s = new String(bytes, StandardCharsets.UTF_8);
        SnapshotCursor c = new SnapshotCursor(s);
        c.expect('{');
        c.skipWs();
        Long anchorSeq = null;
        String restoreSetId = null;
        Long restoreGen = null;
        List<InventoryRecord> records = null;
        if (!c.peekIs('}')) {
            while (true) {
                c.skipWs();
                String key = c.parseString();
                c.skipWs();
                c.expect(':');
                c.skipWs();
                switch (key) {
                    case "anchorSeq" -> anchorSeq = c.parseLong();
                    case "restoreSetId" -> restoreSetId = c.parseString();
                    case "restoreGen" -> restoreGen = c.parseLong();
                    case "records" -> records = c.parseRecordArray();
                    default -> throw new IllegalArgumentException("unknown snapshot field: " + key);
                }
                c.skipWs();
                if (c.peekIs(',')) {
                    c.expect(',');
                    continue;
                }
                break;
            }
        }
        c.expect('}');
        c.skipWs();
        c.requireEnd();
        if (anchorSeq == null || restoreSetId == null || restoreGen == null || records == null) {
            throw new IllegalArgumentException("snapshot missing required fields");
        }
        return new InventorySnapshot(anchorSeq, restoreSetId, restoreGen, records);
    }

    private static final class SnapshotCursor {
        private final String s;
        private int pos;

        SnapshotCursor(String s) {
            this.s = s;
        }

        void skipWs() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        boolean peekIs(char c) {
            return pos < s.length() && s.charAt(pos) == c;
        }

        void expect(char c) {
            if (!peekIs(c)) {
                throw new IllegalArgumentException("expected '" + c + "' at " + pos);
            }
            pos++;
        }

        void requireEnd() {
            if (pos != s.length()) {
                throw new IllegalArgumentException("trailing characters at " + pos);
            }
        }

        Long parseLong() {
            int start = pos;
            if (peekIs('-')) {
                pos++;
            }
            while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
                pos++;
            }
            if (start == pos) {
                throw new IllegalArgumentException("expected integer at " + pos);
            }
            return Long.parseLong(s.substring(start, pos));
        }

        String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (pos >= s.length()) {
                    throw new IllegalArgumentException("unterminated string");
                }
                char ch = s.charAt(pos++);
                if (ch == '"') {
                    return sb.toString();
                }
                if (ch == '\\') {
                    if (pos >= s.length()) {
                        throw new IllegalArgumentException("bad escape");
                    }
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("unsupported escape: \\" + e);
                    }
                } else {
                    sb.append(ch);
                }
            }
        }

        List<InventoryRecord> parseRecordArray() {
            expect('[');
            List<InventoryRecord> out = new ArrayList<>();
            skipWs();
            if (peekIs(']')) {
                pos++;
                return out;
            }
            while (true) {
                skipWs();
                out.add(InventoryRecord.parseCanonicalLine(parseString()));
                skipWs();
                if (peekIs(',')) {
                    pos++;
                    continue;
                }
                expect(']');
                return out;
            }
        }
    }

    // ---------------------------------------------------------------- entry codec

    static String entryToJson(WalEntry entry) {
        var cp = entry.checkpoint();
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("anchorSeq", cp.anchorSeq());
        fields.put("walLineSeq", cp.walLineSeq());
        fields.put("boundaryId", cp.boundaryId());
        fields.put("boundaryStepSeq", cp.boundaryStepSeq());
        fields.put("boundaryPhase", cp.boundaryPhase());
        fields.put("boundaryOutcome", cp.boundaryOutcome());
        fields.put("boundaryDomain", cp.boundaryDomain());
        fields.put("boundaryRefId", cp.boundaryRefId());
        fields.put("deploymentId", cp.deploymentId());
        fields.put("controlEpoch", cp.controlEpoch());
        fields.put("restoreSetId", cp.restoreSetId());
        fields.put("restoreManifestSha256", cp.restoreManifestSha256());
        fields.put("supersedesRestoreSetId", cp.supersedesRestoreSetId());
        fields.put("supersedesAnchorSeq", cp.supersedesAnchorSeq());
        fields.put("restoredFromLocalSeq", cp.restoredFromLocalSeq());
        fields.put("schemaVersion", cp.schemaVersion());
        fields.put("canonicalStateDigest", cp.canonicalStateDigest());
        fields.put("eventChainDigest", cp.eventChainDigest());
        fields.put("prevChainDigest", cp.prevChainDigest());
        fields.put("coreIndependentDigest", cp.coreIndependentDigest());
        fields.put("worldIndependentDigest", cp.worldIndependentDigest());
        fields.put("playersIndependentDigest", cp.playersIndependentDigest());
        fields.put("gatewayIndependentDigest", cp.gatewayIndependentDigest());
        fields.put("createdEpochMs", cp.createdEpochMs());
        fields.put("inventoryBaseAnchorSeq", entry.inventoryBaseAnchorSeq());
        fields.put("inventorySnapshotManifestSha256", entry.inventorySnapshotManifestSha256());
        fields.put("restoreGen", entry.restoreGen());
        fields.put("externalInventoryDelta", entry.externalInventoryDelta());
        return flatJson(fields);
    }

    /** The exact key set a WAL/mirror entry line may carry (24 checkpoint + 4 inventory binding). */
    private static final Set<String> ENTRY_KEYS = Set.of(
            "anchorSeq", "walLineSeq", "boundaryId", "boundaryStepSeq", "boundaryPhase",
            "boundaryOutcome", "boundaryDomain", "boundaryRefId", "deploymentId", "controlEpoch",
            "restoreSetId", "restoreManifestSha256", "supersedesRestoreSetId", "supersedesAnchorSeq",
            "restoredFromLocalSeq", "schemaVersion", "canonicalStateDigest", "eventChainDigest",
            "prevChainDigest", "coreIndependentDigest", "worldIndependentDigest",
            "playersIndependentDigest", "gatewayIndependentDigest", "createdEpochMs",
            "inventoryBaseAnchorSeq", "inventorySnapshotManifestSha256", "restoreGen",
            "externalInventoryDelta");

    static WalEntry parseEntryJson(String json) {
        Map<String, Object> f = parseFlatJson(json);
        // Strict key set: an unknown key is tampering or a foreign writer, never
        // something to silently ignore (P2-11).
        for (String key : f.keySet()) {
            if (!ENTRY_KEYS.contains(key)) {
                throw new IllegalArgumentException("unknown WAL entry key: " + key);
            }
        }
        var cp = new CanonicalStateDigest.AnchorCheckpoint(
                reqLong(f, "anchorSeq"), reqLong(f, "walLineSeq"), reqString(f, "boundaryId"),
                reqLong(f, "boundaryStepSeq"), reqString(f, "boundaryPhase"),
                optString(f, "boundaryOutcome"), reqString(f, "boundaryDomain"),
                reqString(f, "boundaryRefId"), reqString(f, "deploymentId"),
                reqLong(f, "controlEpoch"), reqString(f, "restoreSetId"),
                optString(f, "restoreManifestSha256"), optString(f, "supersedesRestoreSetId"),
                optLong(f, "supersedesAnchorSeq"), optLong(f, "restoredFromLocalSeq"),
                reqLong(f, "schemaVersion"), reqString(f, "canonicalStateDigest"),
                reqString(f, "eventChainDigest"), reqString(f, "prevChainDigest"),
                reqString(f, "coreIndependentDigest"), reqString(f, "worldIndependentDigest"),
                reqString(f, "playersIndependentDigest"), reqString(f, "gatewayIndependentDigest"),
                reqLong(f, "createdEpochMs"));
        return new WalEntry(
                cp, reqLong(f, "inventoryBaseAnchorSeq"),
                reqString(f, "inventorySnapshotManifestSha256"),
                reqLong(f, "restoreGen"), optStringOrEmpty(f, "externalInventoryDelta"));
    }

    // ------------------------------------------------------------------- durable io

    private void writeDurablyBytes(Path target, byte[] bytes, boolean replaceExisting) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) && !replaceExisting) {
            // Never reuse a pre-existing immutable artifact without the full
            // fsync + read-back path (P2-9): an orphan from a halted publish is
            // preserved for inspection, and any retry fails closed here so the
            // operator/halt path re-verifies it explicitly instead of trusting
            // bytes that were never re-read through a separate handle.
            throw new IOException("immutable artifact already exists, refusing unverified reuse: " + target);
        }
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp-" + UUID.randomUUID());
        try (FileChannel channel = FileChannel.open(
                tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer buf = ByteBuffer.wrap(bytes);
            while (buf.hasRemaining()) {
                channel.write(buf);
            }
            channel.force(true);
        }
        try {
            if (replaceExisting) {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            }
        } catch (AtomicMoveNotSupportedException ex) {
            if (replaceExisting) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.move(tmp, target);
            }
        }
        syncDirectory(parent);
        byte[] readBack = Files.readAllBytes(target);
        if (!java.util.Arrays.equals(readBack, bytes)) {
            throw new IOException("durable read-back mismatch for " + target);
        }
    }

    private void appendLineDurably(Path wal, String line) throws IOException {
        Path parent = wal.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        try (FileChannel channel = FileChannel.open(
                wal, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            ByteBuffer buf = ByteBuffer.wrap(bytes);
            while (buf.hasRemaining()) {
                channel.write(buf);
            }
            channel.force(true);
        }
        syncDirectory(parent);
    }

    /**
     * Directory sync is a hard publish precondition (P1-4): a failure here
     * propagates as {@link IOException} and aborts the publish. There is no
     * best-effort fallback.
     */
    private void syncDirectory(Path parent) throws IOException {
        if (parent == null) {
            throw new IOException("cannot sync a null parent directory");
        }
        directorySyncer.sync(parent);
    }

    // ------------------------------------------------------------------ flat json

    static String flatJson(Map<String, Object> fields) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : fields.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(jsonString(e.getKey())).append(':');
            Object v = e.getValue();
            if (v == null) {
                sb.append("null");
            } else if (v instanceof Number || v instanceof Boolean) {
                sb.append(v.toString());
            } else {
                sb.append(jsonString(v.toString()));
            }
        }
        return sb.append('}').toString();
    }

    static String jsonString(String value) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    /** Minimal strict parser for one flat object with string/integer/boolean/null values. */
    static Map<String, Object> parseFlatJson(String json) {
        FlatCursor c = new FlatCursor(json);
        c.skipWs();
        c.expect('{');
        Map<String, Object> map = new LinkedHashMap<>();
        c.skipWs();
        if (c.peekIs('}')) {
            c.pos++;
            c.skipWs();
            c.requireEnd();
            return map;
        }
        while (true) {
            c.skipWs();
            String key = c.parseString();
            if (map.containsKey(key)) {
                throw new IllegalArgumentException("duplicate json key: " + key);
            }
            c.skipWs();
            c.expect(':');
            c.skipWs();
            map.put(key, c.parseValue());
            c.skipWs();
            if (c.peekIs(',')) {
                c.pos++;
                continue;
            }
            c.expect('}');
            break;
        }
        c.skipWs();
        c.requireEnd();
        return map;
    }

    private static final class FlatCursor {
        private final String s;
        private int pos;

        FlatCursor(String s) {
            this.s = s;
        }

        void skipWs() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        boolean peekIs(char c) {
            return pos < s.length() && s.charAt(pos) == c;
        }

        void expect(char c) {
            if (!peekIs(c)) {
                throw new IllegalArgumentException("expected '" + c + "' at " + pos);
            }
            pos++;
        }

        void requireEnd() {
            if (pos != s.length()) {
                throw new IllegalArgumentException("trailing characters at " + pos);
            }
        }

        Object parseValue() {
            if (pos >= s.length()) {
                throw new IllegalArgumentException("unexpected end of json");
            }
            char c = s.charAt(pos);
            if (c == '"') {
                return parseString();
            }
            if (c == 'n') {
                expectLiteral("null");
                return null;
            }
            if (c == 't') {
                expectLiteral("true");
                return Boolean.TRUE;
            }
            if (c == 'f') {
                expectLiteral("false");
                return Boolean.FALSE;
            }
            if (c == '-' || Character.isDigit(c)) {
                return parseLongValue();
            }
            throw new IllegalArgumentException("unsupported json value at " + pos);
        }

        private void expectLiteral(String literal) {
            if (!s.startsWith(literal, pos)) {
                throw new IllegalArgumentException("bad literal at " + pos);
            }
            pos += literal.length();
        }

        private Long parseLongValue() {
            int start = pos;
            if (peekIs('-')) {
                pos++;
            }
            if (pos >= s.length() || !Character.isDigit(s.charAt(pos))) {
                throw new IllegalArgumentException("bad integer at " + pos);
            }
            while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
                pos++;
            }
            if (pos < s.length() && ".eE".indexOf(s.charAt(pos)) >= 0) {
                throw new IllegalArgumentException("non-integer number not allowed at " + start);
            }
            return Long.parseLong(s.substring(start, pos));
        }

        String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (pos >= s.length()) {
                    throw new IllegalArgumentException("unterminated string");
                }
                char ch = s.charAt(pos++);
                if (ch == '"') {
                    return sb.toString();
                }
                if (ch == '\\') {
                    if (pos >= s.length()) {
                        throw new IllegalArgumentException("bad escape");
                    }
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("unsupported escape: \\" + e);
                    }
                } else {
                    if (ch < 0x20) {
                        throw new IllegalArgumentException("control character in string");
                    }
                    sb.append(ch);
                }
            }
        }
    }

    private static String reqString(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException("field " + key + " must be a string");
        }
        return s;
    }

    private static String optString(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (v == null) {
            return null;
        }
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException("field " + key + " must be a string or null");
        }
        return s;
    }

    private static String optStringOrEmpty(Map<String, Object> map, String key) {
        String v = optString(map, key);
        return v == null ? "" : v;
    }

    private static long reqLong(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (!(v instanceof Long n)) {
            throw new IllegalArgumentException("field " + key + " must be an integer");
        }
        return n;
    }

    private static Long optLong(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (v == null) {
            return null;
        }
        if (!(v instanceof Long n)) {
            throw new IllegalArgumentException("field " + key + " must be an integer or null");
        }
        return n;
    }
}
