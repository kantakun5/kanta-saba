package dev.fugu.qol.feature.creeper;

import dev.fugu.qol.QolDatabase;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.zip.GZIPOutputStream;

/**
 * Q-12 persistence (§4.2/§4.5): {@code qol_ops(CREEPER_CAPTURE)} + {@code creeper_explosion_batches} +
 * {@code creeper_restore_cells} in one TX; cell states flow
 * {@code RESERVED(capture_cell_gen=0) -> SELF_REMOVED(removed_cell_gen=1) -> RESTORING -> RESTORED(restored_cell_gen=2)},
 * with the partial UNIQUE index {@code idx_creeper_active_cell} physically preventing double capture.
 */
public final class CreeperStore {

    public record RestoreCell(
            String cellOpId,
            String opId,
            String worldUuid,
            String worldFolderRelpath,
            int chunkX,
            int chunkZ,
            int x,
            int y,
            int z,
            String originBlockData,
            long captureBootGen,
            long captureWorldEpoch,
            long captureChunkSessionSeq,
            int captureCellGen,
            Integer removedCellGen,
            Integer restoredCellGen,
            int retryCount,
            String status,
            long restoreDueMs,
            long updatedMs) {}

    public record ExplosionBatch(String opId, String worldUuid, String capturedCoordsJson, String coExplodedJson, long createdMs) {}

    private final QolDatabase db;

    public CreeperStore(QolDatabase db) {
        this.db = Objects.requireNonNull(db, "db");
    }

    public QolDatabase database() {
        return db;
    }

    // ---- provenance seals ----

    /** Compresses a coord->BlockData map into the sealed blob (sorted lines, GZIP, Base64-free raw bytes). */
    public static byte[] compressSealedMap(Map<ChunkSealTracker.CellKey, String> map) throws Exception {
        TreeMap<String, String> lines = new TreeMap<>();
        if (map != null) {
            for (Map.Entry<ChunkSealTracker.CellKey, String> e : map.entrySet()) {
                var c = e.getKey();
                lines.put(c.x() + "," + c.y() + "," + c.z(), e.getValue());
            }
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : lines.entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bos)) {
            gz.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
        return bos.toByteArray();
    }

    /** Seal write (FULL durable via the writer). Enforces the 4096-cell / 128KiB caps before insert. */
    public CompletableFuture<Void> sealChunkTx(
            UUID worldUuid, int cx, int cz, long originBootGen, long originWorldEpoch,
            Map<ChunkSealTracker.CellKey, String> sealedMap, long nowMs) {
        if (sealedMap == null || sealedMap.size() > ChunkSealTracker.MAX_CELLS_PER_CHUNK) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("sealed cell count exceeds cap 4096"));
        }
        byte[] blob;
        try {
            blob = compressSealedMap(sealedMap);
        } catch (Exception ex) {
            return CompletableFuture.failedFuture(ex);
        }
        if (blob.length > ChunkSealTracker.MAX_COMPRESSED_BLOB_BYTES) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("sealed blob exceeds 128KiB cap: " + blob.length));
        }
        byte[] blobFinal = blob;
        return db.submit(
                conn -> {
                    try (var ps =
                            conn.prepareStatement(
                                    "INSERT INTO creeper_chunk_provenance(world_uuid, chunk_x, chunk_z, origin_boot_gen, origin_world_epoch, cell_count, compressed_block_map_blob, sealed_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT(world_uuid, chunk_x, chunk_z) DO UPDATE SET origin_boot_gen=excluded.origin_boot_gen, origin_world_epoch=excluded.origin_world_epoch, cell_count=excluded.cell_count, compressed_block_map_blob=excluded.compressed_block_map_blob, sealed_ms=excluded.sealed_ms")) {
                        int i = 1;
                        ps.setString(i++, worldUuid.toString());
                        ps.setInt(i++, cx);
                        ps.setInt(i++, cz);
                        ps.setLong(i++, originBootGen);
                        ps.setLong(i++, originWorldEpoch);
                        ps.setInt(i++, sealedMap.size());
                        ps.setBytes(i++, blobFinal);
                        ps.setLong(i++, nowMs);
                        ps.executeUpdate();
                    }
                });
    }

    /** Stage A step 2: seals from older boots are revoked (deleted). */
    public CompletableFuture<Integer> purgeOldBootSealsTx(long currentBootGen) {
        return db.call(
                conn -> {
                    try (var ps =
                            conn.prepareStatement("DELETE FROM creeper_chunk_provenance WHERE origin_boot_gen != ?")) {
                        ps.setLong(1, currentBootGen);
                        return ps.executeUpdate();
                    }
                });
    }

    // ---- world epochs ----

    public CompletableFuture<Long> worldEpoch(UUID worldUuid) {
        return db.call(
                conn -> {
                    try (var ps = conn.prepareStatement("SELECT world_provenance_epoch FROM qol_world_epochs WHERE world_uuid=?")) {
                        ps.setString(1, worldUuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() ? rs.getLong(1) : 0L;
                        }
                    }
                });
    }

    /** All-world invalidation increment (upsert +1) for every supplied world, one TX. */
    public CompletableFuture<Void> incrementWorldEpochsTx(List<UUID> worldUuids, long nowMs) {
        return db.submit(
                conn -> {
                    if (worldUuids == null) {
                        return;
                    }
                    try (var ps =
                            conn.prepareStatement(
                                    "INSERT INTO qol_world_epochs(world_uuid, world_provenance_epoch, updated_ms) VALUES (?, 1, ?) ON CONFLICT(world_uuid) DO UPDATE SET world_provenance_epoch=world_provenance_epoch+1, updated_ms=excluded.updated_ms")) {
                        for (UUID w : worldUuids) {
                            ps.setString(1, w.toString());
                            ps.setLong(2, nowMs);
                            ps.executeUpdate();
                        }
                    }
                });
    }

    // ---- capture (point 2, one TX) ----

    public CompletableFuture<Void> insertCaptureTx(
            String opId,
            String targetKey,
            String worldFolderRelpath,
            long bootGen,
            long capturedEpoch,
            UUID worldUuid,
            List<CreeperRestorePlanner.Candidate> captured,
            List<ChunkSealTracker.CellKey> vanillaBlasted,
            long chunkSessionSeq,
            long restoreDueMs,
            long nowMs) {
        return insertCaptureTx(opId, targetKey, worldFolderRelpath, bootGen, capturedEpoch, worldUuid,
                captured, vanillaBlasted, chunkSessionSeq, null, restoreDueMs, nowMs);
    }

    /**
     * Per-cell variant: each restore-cell row carries its own capture world epoch and its own
     * chunk session seq (cells may span chunks with different sessions).
     * {@code epochByCell}/{@code sessionByCell} may be null (fall back to the uniform values).
     */
    public CompletableFuture<Void> insertCaptureTx(
            String opId,
            String targetKey,
            String worldFolderRelpath,
            long bootGen,
            long capturedEpoch,
            UUID worldUuid,
            List<CreeperRestorePlanner.Candidate> captured,
            List<ChunkSealTracker.CellKey> vanillaBlasted,
            long chunkSessionSeq,
            java.util.Map<ChunkSealTracker.CellKey, Long> sessionByCell,
            long restoreDueMs,
            long nowMs) {
        return db.submit(
                conn -> {
                    try (var ps =
                            conn.prepareStatement(
                                    "INSERT INTO qol_ops(op_id, op_type, actor_uuid, target_key, world_folder_relpath, coord_op_gen, op_gen, boot_gen, player_dat_state, world_entity_state, status, created_ms, updated_ms) VALUES (?, 'CREEPER_CAPTURE', 'SYSTEM', ?, ?, 1, 1, ?, 'NOT_APPLICABLE', 'PENDING', 'APPLYING', ?, ?)")) {
                        ps.setString(1, opId);
                        ps.setString(2, targetKey);
                        ps.setString(3, worldFolderRelpath);
                        ps.setLong(4, bootGen);
                        ps.setLong(5, nowMs);
                        ps.setLong(6, nowMs);
                        ps.executeUpdate();
                    }
                    try (var ps =
                            conn.prepareStatement(
                                    "INSERT INTO creeper_explosion_batches(op_id, world_uuid, captured_coords_json, co_exploded_non_captured_coords_json, created_ms) VALUES (?, ?, ?, ?, ?)")) {
                        ps.setString(1, opId);
                        ps.setString(2, worldUuid.toString());
                        ps.setString(3, coordsToJson(captured.stream().map(CreeperRestorePlanner.Candidate::coord).toList()));
                        ps.setString(4, coordsToJson(vanillaBlasted == null ? List.of() : vanillaBlasted));
                        ps.setLong(5, nowMs);
                        ps.executeUpdate();
                    }
                    try (var ps =
                            conn.prepareStatement(
                                    "INSERT INTO creeper_restore_cells(cell_op_id, op_id, world_uuid, world_folder_relpath, chunk_x, chunk_z, x, y, z, origin_block_data, capture_boot_gen, capture_world_epoch, capture_chunk_session_seq, capture_cell_gen, removed_cell_gen, restored_cell_gen, retry_count, status, restore_due_ms, updated_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, NULL, NULL, 0, 'RESERVED', ?, ?)")) {
                        for (CreeperRestorePlanner.Candidate c : captured) {
                            var coord = c.coord();
                            int i = 1;
                            ps.setString(i++, UUID.randomUUID().toString());
                            ps.setString(i++, opId);
                            ps.setString(i++, worldUuid.toString());
                            ps.setString(i++, worldFolderRelpath);
                            ps.setInt(i++, coord.chunkX());
                            ps.setInt(i++, coord.chunkZ());
                            ps.setInt(i++, coord.x());
                            ps.setInt(i++, coord.y());
                            ps.setInt(i++, coord.z());
                            ps.setString(i++, c.originBlockData());
                            ps.setLong(i++, bootGen);
                            ps.setLong(i++, capturedEpoch);
                            long cellSession = sessionByCell == null ? chunkSessionSeq
                                    : sessionByCell.getOrDefault(coord, chunkSessionSeq);
                            ps.setLong(i++, cellSession);
                            ps.setLong(i++, restoreDueMs);
                            ps.setLong(i++, nowMs);
                            ps.executeUpdate();
                        }
                    }
                });
    }

    // ---- point 4: SELF_REMOVED + LIVE_APPLIED (one TX) ----

    public CompletableFuture<Integer> markSelfRemovedTx(String opId, List<ChunkSealTracker.CellKey> captured, long nowMs) {
        return db.call(
                conn -> {
                    int total = 0;
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE creeper_restore_cells SET status='SELF_REMOVED', removed_cell_gen=1, updated_ms=? WHERE op_id=? AND world_uuid=? AND x=? AND y=? AND z=? AND status='RESERVED' AND capture_cell_gen=0")) {
                        for (var coord : captured) {
                            ps.setLong(1, nowMs);
                            ps.setString(2, opId);
                            ps.setString(3, coord.worldUuid().toString());
                            ps.setInt(4, coord.x());
                            ps.setInt(5, coord.y());
                            ps.setInt(6, coord.z());
                            total += ps.executeUpdate();
                        }
                    }
                    if (total == captured.size()) {
                        try (var ps =
                                conn.prepareStatement(
                                        "UPDATE qol_ops SET status='LIVE_APPLIED', updated_ms=? WHERE op_id=? AND status='APPLYING' AND op_type='CREEPER_CAPTURE'")) {
                            ps.setLong(1, nowMs);
                            ps.setString(2, opId);
                            ps.executeUpdate();
                        }
                    }
                    return total;
                });
    }

    // ---- point 5/6 restore transitions ----

    public CompletableFuture<Integer> markRestoringTx(String cellOpId, long nowMs) {
        return db.call(
                conn -> {
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE creeper_restore_cells SET status='RESTORING', retry_count=retry_count+1, updated_ms=? WHERE cell_op_id=? AND status='SELF_REMOVED' AND removed_cell_gen=1 AND restored_cell_gen IS NULL")) {
                        ps.setLong(1, nowMs);
                        ps.setString(2, cellOpId);
                        return ps.executeUpdate();
                    }
                });
    }

    public CompletableFuture<Integer> markRestoredTx(String cellOpId, long nowMs) {
        return db.call(
                conn -> {
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE creeper_restore_cells SET status='RESTORED', restored_cell_gen=2, updated_ms=? WHERE cell_op_id=? AND status='RESTORING' AND removed_cell_gen=1")) {
                        ps.setLong(1, nowMs);
                        ps.setString(2, cellOpId);
                        return ps.executeUpdate();
                    }
                });
    }

    public CompletableFuture<Integer> skipCellTx(String cellOpId, String newStatus, long nowMs) {
        String status = "REVIEW_REQUIRED".equals(newStatus) ? newStatus : "SKIPPED_CONFLICT";
        return db.call(
                conn -> {
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE creeper_restore_cells SET status=?, updated_ms=? WHERE cell_op_id=? AND status IN ('RESERVED','SELF_REMOVED','RESTORING')")) {
                        ps.setString(1, status);
                        ps.setLong(2, nowMs);
                        ps.setString(3, cellOpId);
                        return ps.executeUpdate();
                    }
                });
    }

    /** Marks every non-terminal cell of a batch SKIPPED_CONFLICT (pass-1 abort). */
    public CompletableFuture<Integer> skipBatchCellsTx(String opId, long nowMs) {
        return db.call(
                conn -> {
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE creeper_restore_cells SET status='SKIPPED_CONFLICT', updated_ms=? WHERE op_id=? AND status IN ('RESERVED','SELF_REMOVED','RESTORING')")) {
                        ps.setLong(1, nowMs);
                        ps.setString(2, opId);
                        return ps.executeUpdate();
                    }
                });
    }

    /** Pass-1 abort terminalization: FAILED_ROLLED_BACK (NOT_APPLICABLE / NOT_APPLICABLE). */
    public CompletableFuture<Integer> failBatchTx(String opId, long nowMs) {
        return db.call(
                conn -> {
                    int rows;
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE qol_ops SET status='FAILED_ROLLED_BACK', player_dat_state='NOT_APPLICABLE', world_entity_state='NOT_APPLICABLE', updated_ms=? WHERE op_id=? AND status='APPLYING'")) {
                        ps.setLong(1, nowMs);
                        ps.setString(2, opId);
                        rows = ps.executeUpdate();
                    }
                    if (rows == 1) {
                        try (var ps =
                                conn.prepareStatement(
                                        "UPDATE creeper_restore_cells SET status='SKIPPED_CONFLICT', updated_ms=? WHERE op_id=? AND status IN ('RESERVED','SELF_REMOVED','RESTORING')")) {
                            ps.setLong(1, nowMs);
                            ps.setString(2, opId);
                            ps.executeUpdate();
                        }
                    }
                    return rows;
                });
    }

    /** Commits the batch when every cell is terminal (RESTORED/SKIPPED_CONFLICT). */
    public CompletableFuture<Integer> commitBatchIfCompleteTx(String opId, long nowMs) {
        return db.call(
                conn -> {
                    long nonTerminal;
                    try (var ps =
                            conn.prepareStatement(
                                    "SELECT COUNT(*) FROM creeper_restore_cells WHERE op_id=? AND status IN ('RESERVED','SELF_REMOVED','RESTORING')")) {
                        ps.setString(1, opId);
                        try (ResultSet rs = ps.executeQuery()) {
                            nonTerminal = rs.next() ? rs.getLong(1) : -1L;
                        }
                    }
                    if (nonTerminal != 0L) {
                        return 0;
                    }
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE qol_ops SET status='COMMITTED', world_entity_state='VERIFIED', updated_ms=? WHERE op_id=? AND status='LIVE_APPLIED'")) {
                        ps.setLong(1, nowMs);
                        ps.setString(2, opId);
                        return ps.executeUpdate();
                    }
                });
    }

    public CompletableFuture<Integer> quarantineBatchTx(String opId, String note, long nowMs) {
        return db.call(
                conn -> {
                    int rows;
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE qol_ops SET status='REVIEW_REQUIRED', note=?, updated_ms=? WHERE op_id=? AND status IN ('APPLYING','LIVE_APPLIED')")) {
                        ps.setString(1, note);
                        ps.setLong(2, nowMs);
                        ps.setString(3, opId);
                        rows = ps.executeUpdate();
                    }
                    if (rows == 1) {
                        try (var ps =
                                conn.prepareStatement(
                                        "UPDATE creeper_restore_cells SET status='REVIEW_REQUIRED', updated_ms=? WHERE op_id=? AND status IN ('RESERVED','SELF_REMOVED','RESTORING')")) {
                            ps.setLong(1, nowMs);
                            ps.setString(2, opId);
                            ps.executeUpdate();
                        }
                    }
                    return rows;
                });
    }

    // ---- queries ----

    public CompletableFuture<Integer> activeCellCount(UUID worldUuid) {
        return db.call(
                conn -> {
                    try (var ps =
                            conn.prepareStatement(
                                    "SELECT COUNT(*) FROM creeper_restore_cells WHERE world_uuid=? AND status IN ('RESERVED','SELF_REMOVED','RESTORING')")) {
                        ps.setString(1, worldUuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() ? rs.getInt(1) : 0;
                        }
                    }
                });
    }

    public CompletableFuture<List<RestoreCell>> loadDueCells(UUID worldUuid, long nowMs, int limit) {
        return db.call(
                conn -> {
                    List<RestoreCell> out = new ArrayList<>();
                    try (var ps =
                            conn.prepareStatement(
                                    "SELECT cell_op_id, op_id, world_uuid, world_folder_relpath, chunk_x, chunk_z, x, y, z, origin_block_data, capture_boot_gen, capture_world_epoch, capture_chunk_session_seq, capture_cell_gen, removed_cell_gen, restored_cell_gen, retry_count, status, restore_due_ms, updated_ms FROM creeper_restore_cells WHERE world_uuid=? AND status='SELF_REMOVED' AND restore_due_ms<=? ORDER BY y ASC, chunk_x ASC, chunk_z ASC, x ASC, z ASC LIMIT ?")) {
                        ps.setString(1, worldUuid.toString());
                        ps.setLong(2, nowMs);
                        ps.setInt(3, Math.max(1, limit));
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                out.add(mapCell(rs));
                            }
                        }
                    }
                    return List.copyOf(out);
                });
    }

    public CompletableFuture<List<RestoreCell>> loadCellsOfOp(String opId) {
        return db.call(
                conn -> {
                    List<RestoreCell> out = new ArrayList<>();
                    try (var ps =
                            conn.prepareStatement(
                                    "SELECT cell_op_id, op_id, world_uuid, world_folder_relpath, chunk_x, chunk_z, x, y, z, origin_block_data, capture_boot_gen, capture_world_epoch, capture_chunk_session_seq, capture_cell_gen, removed_cell_gen, restored_cell_gen, retry_count, status, restore_due_ms, updated_ms FROM creeper_restore_cells WHERE op_id=? ORDER BY y ASC, x ASC, z ASC")) {
                        ps.setString(1, opId);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                out.add(mapCell(rs));
                            }
                        }
                    }
                    return List.copyOf(out);
                });
    }

    public CompletableFuture<Optional<ExplosionBatch>> loadBatch(String opId) {
        return db.call(
                conn -> {
                    try (var ps =
                            conn.prepareStatement(
                                    "SELECT op_id, world_uuid, captured_coords_json, co_exploded_non_captured_coords_json, created_ms FROM creeper_explosion_batches WHERE op_id=?")) {
                        ps.setString(1, opId);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                return Optional.empty();
                            }
                            return Optional.of(
                                    new ExplosionBatch(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5)));
                        }
                    }
                });
    }

    private static RestoreCell mapCell(ResultSet rs) throws SQLException {
        int removed = rs.getInt(15);
        Integer removedBox = rs.wasNull() ? null : removed;
        int restored = rs.getInt(16);
        Integer restoredBox = rs.wasNull() ? null : restored;
        return new RestoreCell(
                rs.getString(1),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4),
                rs.getInt(5),
                rs.getInt(6),
                rs.getInt(7),
                rs.getInt(8),
                rs.getInt(9),
                rs.getString(10),
                rs.getLong(11),
                rs.getLong(12),
                rs.getLong(13),
                rs.getInt(14),
                removedBox,
                restoredBox,
                rs.getInt(17),
                rs.getString(18),
                rs.getLong(19),
                rs.getLong(20));
    }

    public static String coordsToJson(List<ChunkSealTracker.CellKey> coords) {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        if (coords != null) {
            for (var c : coords) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append("{\"x\":").append(c.x()).append(",\"y\":").append(c.y()).append(",\"z\":").append(c.z()).append('}');
            }
        }
        return sb.append(']').toString();
    }

    /** Base64 helper kept for diagnostics (blob itself is stored raw). */
    public static String blobBase64(byte[] blob) {
        return blob == null ? "" : Base64.getEncoder().encodeToString(blob);
    }
}
