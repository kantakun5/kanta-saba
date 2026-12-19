package dev.fugu.qol.feature.concrete.frames;

import dev.fugu.qol.QolDatabase;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Q-11 persistence (§4.1/§4.5): {@code INVISIBLE_FRAME_TOGGLE} uses
 * {@code player_dat_state='PENDING'} (BukkitValues stamp required); {@code INVISIBLE_FRAME_AUTO_SHOW}
 * uses {@code NOT_APPLICABLE}. Both flow {@code APPLYING -> LIVE_APPLIED}.
 */
public final class InvisibleFramesStore {

    private final QolDatabase db;

    public InvisibleFramesStore(QolDatabase db) {
        this.db = Objects.requireNonNull(db, "db");
    }

    public QolDatabase database() {
        return db;
    }

    public CompletableFuture<Void> insertToggleTx(
            String opId, String actorUuid, String sessionId, String targetKey, String worldFolderRelpath,
            long bootGen, long coordOpGen, long opGen, long nowMs) {
        return insertOp(opId, "INVISIBLE_FRAME_TOGGLE", actorUuid, sessionId, targetKey, worldFolderRelpath,
                bootGen, coordOpGen, opGen, "PENDING", nowMs);
    }

    public CompletableFuture<Void> insertAutoShowTx(
            String opId, String actorUuid, String targetKey, String worldFolderRelpath,
            long bootGen, long coordOpGen, long opGen, long nowMs) {
        return insertOp(opId, "INVISIBLE_FRAME_AUTO_SHOW", actorUuid, null, targetKey, worldFolderRelpath,
                bootGen, coordOpGen, opGen, "NOT_APPLICABLE", nowMs);
    }

    private CompletableFuture<Void> insertOp(
            String opId, String opType, String actorUuid, String sessionId, String targetKey,
            String worldFolderRelpath, long bootGen, long coordOpGen, long opGen,
            String playerDatState, long nowMs) {
        return db.submit(
                conn -> {
                    try (var ps =
                            conn.prepareStatement(
                                    "INSERT INTO qol_ops(op_id, op_type, actor_uuid, session_id, target_key, world_folder_relpath, coord_op_gen, op_gen, boot_gen, player_dat_state, world_entity_state, status, created_ms, updated_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', 'APPLYING', ?, ?)")) {
                        ps.setString(1, opId);
                        ps.setString(2, opType);
                        ps.setString(3, actorUuid);
                        ps.setString(4, sessionId);
                        ps.setString(5, targetKey);
                        ps.setString(6, worldFolderRelpath);
                        ps.setLong(7, coordOpGen);
                        ps.setLong(8, opGen);
                        ps.setLong(9, bootGen);
                        ps.setString(10, playerDatState);
                        ps.setLong(11, nowMs);
                        ps.setLong(12, nowMs);
                        ps.executeUpdate();
                    }
                });
    }

    /** Toggle LIVE_APPLIED after .dat verification (player_dat_state VERIFIED). */
    public CompletableFuture<Integer> markToggleLiveAppliedTx(String opId, long nowMs) {
        return db.call(
                conn -> {
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE qol_ops SET status='LIVE_APPLIED', player_dat_state='VERIFIED', world_entity_state='VERIFIED', updated_ms=? WHERE op_id=? AND status='APPLYING' AND op_type='INVISIBLE_FRAME_TOGGLE' AND player_dat_state='PENDING'")) {
                        ps.setLong(1, nowMs);
                        ps.setString(2, opId);
                        return ps.executeUpdate();
                    }
                });
    }

    public CompletableFuture<Integer> markAutoShowLiveAppliedTx(String opId, long nowMs) {
        return db.call(
                conn -> {
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE qol_ops SET status='LIVE_APPLIED', world_entity_state='VERIFIED', updated_ms=? WHERE op_id=? AND status='APPLYING' AND op_type='INVISIBLE_FRAME_AUTO_SHOW' AND player_dat_state='NOT_APPLICABLE'")) {
                        ps.setLong(1, nowMs);
                        ps.setString(2, opId);
                        return ps.executeUpdate();
                    }
                });
    }

    public CompletableFuture<Integer> quarantineTx(String opId, String note, long nowMs) {
        return db.call(
                conn -> {
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE qol_ops SET status='REVIEW_REQUIRED', note=?, updated_ms=? WHERE op_id=? AND status IN ('APPLYING','LIVE_APPLIED')")) {
                        ps.setString(1, note);
                        ps.setLong(2, nowMs);
                        ps.setString(3, opId);
                        return ps.executeUpdate();
                    }
                });
    }

    public CompletableFuture<Integer> rollbackToggleTx(String opId, long nowMs) {
        return db.call(
                conn -> {
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE qol_ops SET status='FAILED_ROLLED_BACK', player_dat_state='NOT_APPLICABLE', world_entity_state='NOT_APPLICABLE', updated_ms=? WHERE op_id=? AND status='APPLYING'")) {
                        ps.setLong(1, nowMs);
                        ps.setString(2, opId);
                        return ps.executeUpdate();
                    }
                });
    }
}
