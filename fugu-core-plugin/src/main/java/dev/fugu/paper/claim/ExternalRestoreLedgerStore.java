package dev.fugu.paper.claim;

import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Append-only, hash-chained restore ledger stored <em>outside</em> the deployment directory
 * (B-238 design §3.4.2), so a whole-deployment backup restore cannot also roll the ledger back.
 *
 * <p>Two entry types share one chain: {@code RESTORE} (admin command / isolation wrapper right
 * after a restore, {@code bootIdOrNull = null}, fixes the restored core DB hash) and {@code
 * BOOT_CONFIRMED} (Core runtime only, right after successful startup verification, carries the
 * {@code serverBootId} and forward-fixes {@code minCoreOperationsCount}). A ledger path inside
 * the deployment (or unset) is a configuration error and fails closed; there is no automatic
 * re-initialization on the startup path.
 */
public final class ExternalRestoreLedgerStore {

    public static final String ENTRY_TYPE_RESTORE = "RESTORE";
    public static final String ENTRY_TYPE_BOOT_CONFIRMED = "BOOT_CONFIRMED";
    public static final String GENESIS_PREV_SHA = "0".repeat(64);

    /** One ledger line. {@code bootIdOrNull} is non-null only for {@code BOOT_CONFIRMED}. */
    public record LedgerEntry(
            long entrySeq,
            String entryType,
            String prevEntrySha256,
            String entrySha256,
            String deploymentId,
            long restoreLedgerGeneration,
            String restoreCheckpointId,
            long anchorGeneration,
            int coreSchemaVersion,
            long minCoreOperationsCount,
            String bootCoreDbSha256,
            String bootIdOrNull,
            String assetManifestSha256,
            String recordedAtUtc,
            String writerRole) {
        public LedgerEntry {
            Objects.requireNonNull(entryType, "entryType");
            Objects.requireNonNull(deploymentId, "deploymentId");
            Objects.requireNonNull(restoreCheckpointId, "restoreCheckpointId");
            bootCoreDbSha256 = bootCoreDbSha256 == null ? "" : bootCoreDbSha256;
        }

        public boolean isRestore() {
            return ENTRY_TYPE_RESTORE.equals(entryType);
        }
    }

    private final Path ledgerFile;

    public ExternalRestoreLedgerStore(Path ledgerFile) {
        this.ledgerFile = Objects.requireNonNull(ledgerFile, "ledgerFile").toAbsolutePath().normalize();
    }

    public Path ledgerFile() {
        return ledgerFile;
    }

    /**
     * A ledger is only external when it is explicitly configured and physically outside both the
     * plugin data folder and the server (deployment) root.
     */
    public static boolean isExternalPath(Path candidate, Path dataFolder, Path deploymentRoot) {
        if (candidate == null) {
            return false;
        }
        Path normalized = candidate.toAbsolutePath().normalize();
        if (dataFolder != null && normalized.startsWith(dataFolder.toAbsolutePath().normalize())) {
            return false;
        }
        return deploymentRoot == null
                || !normalized.startsWith(deploymentRoot.toAbsolutePath().normalize());
    }

    /** Canonical hash input for one entry (every field except {@code entrySha256}). */
    public static String computeEntrySha256(
            long entrySeq,
            String entryType,
            String prevEntrySha256,
            String deploymentId,
            long restoreLedgerGeneration,
            String restoreCheckpointId,
            long anchorGeneration,
            int coreSchemaVersion,
            long minCoreOperationsCount,
            String bootCoreDbSha256,
            String bootIdOrNull,
            String assetManifestSha256,
            String recordedAtUtc,
            String writerRole) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("entry_seq", entrySeq);
        map.put("entry_type", entryType);
        map.put("prev_entry_sha256", prevEntrySha256);
        map.put("deployment_id", deploymentId);
        map.put("restore_ledger_generation", restoreLedgerGeneration);
        map.put("restore_checkpoint_id", restoreCheckpointId);
        map.put("anchor_generation", anchorGeneration);
        map.put("core_schema_version", (long) coreSchemaVersion);
        map.put("min_core_operations_count", minCoreOperationsCount);
        map.put("boot_core_db_sha256", bootCoreDbSha256 == null ? "" : bootCoreDbSha256);
        map.put("boot_id", bootIdOrNull);
        map.put("asset_manifest_sha256", assetManifestSha256);
        map.put("recorded_at_utc", recordedAtUtc);
        map.put("writer_role", writerRole);
        return Sha256.hexOfUtf8(CanonicalJson.encode(map));
    }

    /** Reads and chain-validates every entry. Empty/missing file yields an empty list. */
    public synchronized List<LedgerEntry> readVerifiedEntries() throws IOException {
        if (!Files.isRegularFile(ledgerFile)) {
            return List.of();
        }
        List<String> lines = Files.readAllLines(ledgerFile, StandardCharsets.UTF_8);
        List<LedgerEntry> entries = new ArrayList<>();
        String expectedPrev = GENESIS_PREV_SHA;
        long expectedSeq = 1L;
        for (String line : lines) {
            if (line.isBlank()) {
                continue;
            }
            LedgerEntry entry = parseLine(line);
            if (entry.entrySeq() != expectedSeq
                    || !entry.prevEntrySha256().equals(expectedPrev)
                    || !computeEntrySha256(
                                    entry.entrySeq(), entry.entryType(), entry.prevEntrySha256(),
                                    entry.deploymentId(), entry.restoreLedgerGeneration(),
                                    entry.restoreCheckpointId(), entry.anchorGeneration(),
                                    entry.coreSchemaVersion(), entry.minCoreOperationsCount(),
                                    entry.bootCoreDbSha256(), entry.bootIdOrNull(),
                                    entry.assetManifestSha256(), entry.recordedAtUtc(),
                                    entry.writerRole())
                            .equals(entry.entrySha256())) {
                throw new IOException("restore ledger hash chain broken at seq " + entry.entrySeq());
            }
            entries.add(entry);
            expectedPrev = entry.entrySha256();
            expectedSeq++;
        }
        return List.copyOf(entries);
    }

    public synchronized Optional<LedgerEntry> latestEntry() throws IOException {
        List<LedgerEntry> entries = readVerifiedEntries();
        return entries.isEmpty() ? Optional.empty() : Optional.of(entries.get(entries.size() - 1));
    }

    /** Appends a {@code RESTORE} entry (admin/wrapper path). Returns the written entry. */
    public synchronized LedgerEntry appendRestore(
            String deploymentId,
            long restoreLedgerGeneration,
            String restoreCheckpointId,
            long anchorGeneration,
            int coreSchemaVersion,
            long minCoreOperationsCount,
            String bootCoreDbSha256,
            String assetManifestSha256,
            String writerRole)
            throws IOException {
        return append(
                ENTRY_TYPE_RESTORE, deploymentId, restoreLedgerGeneration, restoreCheckpointId,
                anchorGeneration, coreSchemaVersion, minCoreOperationsCount, bootCoreDbSha256,
                null, assetManifestSha256, writerRole);
    }

    /** Appends a {@code BOOT_CONFIRMED} entry (Core runtime path only). */
    public synchronized LedgerEntry appendBootConfirmed(
            String deploymentId,
            long restoreLedgerGeneration,
            String restoreCheckpointId,
            long anchorGeneration,
            int coreSchemaVersion,
            long minCoreOperationsCount,
            String bootCoreDbSha256,
            String bootId,
            String assetManifestSha256,
            String writerRole)
            throws IOException {
        Objects.requireNonNull(bootId, "bootId");
        return append(
                ENTRY_TYPE_BOOT_CONFIRMED, deploymentId, restoreLedgerGeneration,
                restoreCheckpointId, anchorGeneration, coreSchemaVersion,
                minCoreOperationsCount, bootCoreDbSha256, bootId, assetManifestSha256, writerRole);
    }

    private LedgerEntry append(
            String entryType,
            String deploymentId,
            long restoreLedgerGeneration,
            String restoreCheckpointId,
            long anchorGeneration,
            int coreSchemaVersion,
            long minCoreOperationsCount,
            String bootCoreDbSha256,
            String bootIdOrNull,
            String assetManifestSha256,
            String writerRole)
            throws IOException {
        List<LedgerEntry> existing = readVerifiedEntries();
        long seq = existing.size() + 1L;
        String prev = existing.isEmpty() ? GENESIS_PREV_SHA : existing.get(existing.size() - 1).entrySha256();
        String recordedAt = Instant.now().toString();
        String bootSha = bootCoreDbSha256 == null ? "" : bootCoreDbSha256;
        String sha = computeEntrySha256(
                seq, entryType, prev, deploymentId, restoreLedgerGeneration, restoreCheckpointId,
                anchorGeneration, coreSchemaVersion, minCoreOperationsCount, bootSha, bootIdOrNull,
                assetManifestSha256, recordedAt, writerRole);
        LedgerEntry entry = new LedgerEntry(
                seq, entryType, prev, sha, deploymentId, restoreLedgerGeneration,
                restoreCheckpointId, anchorGeneration, coreSchemaVersion, minCoreOperationsCount,
                bootSha, bootIdOrNull, assetManifestSha256, recordedAt, writerRole);
        Path parent = ledgerFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        byte[] line = (toJson(entry) + "\n").getBytes(StandardCharsets.UTF_8);
        try (FileChannel channel = FileChannel.open(
                ledgerFile, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            channel.write(ByteBuffer.wrap(line));
            channel.force(true);
        }
        return entry;
    }

    private static String toJson(LedgerEntry entry) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("entry_seq", entry.entrySeq());
        map.put("entry_type", entry.entryType());
        map.put("prev_entry_sha256", entry.prevEntrySha256());
        map.put("entry_sha256", entry.entrySha256());
        map.put("deployment_id", entry.deploymentId());
        map.put("restore_ledger_generation", entry.restoreLedgerGeneration());
        map.put("restore_checkpoint_id", entry.restoreCheckpointId());
        map.put("anchor_generation", entry.anchorGeneration());
        map.put("core_schema_version", (long) entry.coreSchemaVersion());
        map.put("min_core_operations_count", entry.minCoreOperationsCount());
        map.put("boot_core_db_sha256", entry.bootCoreDbSha256());
        map.put("boot_id", entry.bootIdOrNull());
        map.put("asset_manifest_sha256", entry.assetManifestSha256());
        map.put("recorded_at_utc", entry.recordedAtUtc());
        map.put("writer_role", entry.writerRole());
        return CanonicalJson.encode(map);
    }

    private static LedgerEntry parseLine(String line) throws IOException {
        Map<String, Object> fields = ClaimProofAnchorStore.parseFlatJsonObject(line);
        Long seq = ClaimProofAnchorStore.longField(fields, "entry_seq");
        Long generation = ClaimProofAnchorStore.longField(fields, "restore_ledger_generation");
        Long anchorGen = ClaimProofAnchorStore.longField(fields, "anchor_generation");
        Long schema = ClaimProofAnchorStore.longField(fields, "core_schema_version");
        Long minOps = ClaimProofAnchorStore.longField(fields, "min_core_operations_count");
        String type = ClaimProofAnchorStore.stringField(fields, "entry_type");
        String prev = ClaimProofAnchorStore.stringField(fields, "prev_entry_sha256");
        String sha = ClaimProofAnchorStore.stringField(fields, "entry_sha256");
        String deployment = ClaimProofAnchorStore.stringField(fields, "deployment_id");
        String checkpoint = ClaimProofAnchorStore.stringField(fields, "restore_checkpoint_id");
        if (seq == null || generation == null || anchorGen == null || schema == null || minOps == null
                || type == null || prev == null || sha == null || deployment == null || checkpoint == null) {
            throw new IOException("restore ledger line is missing required fields");
        }
        return new LedgerEntry(
                seq, type, prev, sha, deployment, generation, checkpoint, anchorGen,
                schema.intValue(), minOps,
                ClaimProofAnchorStore.stringField(fields, "boot_core_db_sha256"),
                ClaimProofAnchorStore.stringField(fields, "boot_id"),
                ClaimProofAnchorStore.stringField(fields, "asset_manifest_sha256"),
                ClaimProofAnchorStore.stringField(fields, "recorded_at_utc"),
                ClaimProofAnchorStore.stringField(fields, "writer_role"));
    }
}
