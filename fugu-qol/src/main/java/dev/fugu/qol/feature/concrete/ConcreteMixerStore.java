package dev.fugu.qol.feature.concrete;

import dev.fugu.qol.QolDatabase;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Q-10 persistence (§4.1/§4.5): {@code qol_ops(CONCRETE_MIX)} + {@code concrete_mix_ops} +
 * {@code concrete_mix_drop_events(bag_deltas_json)} are written in ONE transaction per unit on the
 * single {@link QolDatabase} writer. Right-click ops use {@code player_dat_state='PENDING'} (with the
 * {@code BukkitValues} op stamp required); throw-in ops use {@code NOT_APPLICABLE}.
 */
public final class ConcreteMixerStore {

    public enum Mode {
        RIGHT_CLICK,
        THROW_IN
    }

    public enum DropState {
        NONE,
        HOLDING_UNPERSISTED,
        RELEASED_TO_WORLD,
        PICKED_UP_OBSERVED,
        REMOVED_EXTERNAL,
        UNCONFIRMED_QUARANTINED
    }

    public record MixOp(
            String opId,
            String mode,
            String cauldronWorldUuid,
            int cauldronX,
            int cauldronY,
            int cauldronZ,
            int beforeWaterLevel,
            int afterWaterLevel,
            String sourceOwnerUuid,
            String sourceItemEntityUuid,
            Long sourceItemGen,
            String sourceMaterial,
            int sourceBeforeCount,
            int consumedCount,
            int invAddedCount,
            int droppedCount,
            int remainingWorldCount,
            String resultMaterial,
            String resultDropEntityUuid,
            String dropTrackingId,
            String dropState,
            String qolStatus,
            String playerDatState,
            String worldEntityState) {}

    public record DropEvent(
            String eventId,
            String opId,
            int seq,
            int deltaCount,
            int remainingCount,
            String recipientUuid,
            String bagDeltasJson,
            String channel,
            String recipientSaveState,
            long createdMs) {}

    private final QolDatabase db;

    public ConcreteMixerStore(QolDatabase db) {
        this.db = Objects.requireNonNull(db, "db");
    }

    public QolDatabase database() {
        return db;
    }

    /** 1 TX: qol_ops(APPLYING) + concrete_mix_ops row. */
    public CompletableFuture<Void> insertMixTx(
            String opId,
            Mode mode,
            String actorUuid,
            String sessionId,
            String targetKey,
            String worldFolderRelpath,
            long bootGen,
            long coordOpGen,
            long opGen,
            String cauldronWorldUuid,
            int cauldronX,
            int cauldronY,
            int cauldronZ,
            int beforeWaterLevel,
            int afterWaterLevel,
            String sourceItemEntityUuid,
            Long sourceItemGen,
            String sourceMaterial,
            int sourceBeforeCount,
            int consumedCount,
            int invAddedCount,
            int droppedCount,
            int remainingWorldCount,
            String resultMaterial,
            String resultDropEntityUuid,
            String dropTrackingId,
            DropState dropState,
            long nowMs) {
        String playerDatState = mode == Mode.RIGHT_CLICK ? "PENDING" : "NOT_APPLICABLE";
        return db.submit(
                conn -> {
                    insertQolOp(
                            conn,
                            opId,
                            actorUuid,
                            sessionId,
                            targetKey,
                            worldFolderRelpath,
                            bootGen,
                            coordOpGen,
                            opGen,
                            playerDatState,
                            "PENDING",
                            "APPLYING",
                            nowMs);
                    try (var ps =
                            conn.prepareStatement(
                                    "INSERT INTO concrete_mix_ops(op_id, mode, cauldron_world_uuid, cauldron_x, cauldron_y, cauldron_z, before_water_level, after_water_level, source_owner_uuid, source_item_entity_uuid, source_item_gen, source_material, source_before_count, consumed_count, inv_added_count, dropped_count, remaining_world_count, result_material, result_drop_entity_uuid, drop_tracking_id, drop_state) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                        int i = 1;
                        ps.setString(i++, opId);
                        ps.setString(i++, mode.name());
                        ps.setString(i++, cauldronWorldUuid);
                        ps.setInt(i++, cauldronX);
                        ps.setInt(i++, cauldronY);
                        ps.setInt(i++, cauldronZ);
                        ps.setInt(i++, beforeWaterLevel);
                        ps.setInt(i++, afterWaterLevel);
                        ps.setString(i++, actorUuid);
                        ps.setString(i++, sourceItemEntityUuid);
                        if (sourceItemGen == null) {
                            ps.setNull(i++, java.sql.Types.BIGINT);
                        } else {
                            ps.setLong(i++, sourceItemGen);
                        }
                        ps.setString(i++, sourceMaterial);
                        ps.setInt(i++, sourceBeforeCount);
                        ps.setInt(i++, consumedCount);
                        ps.setInt(i++, invAddedCount);
                        ps.setInt(i++, droppedCount);
                        ps.setInt(i++, remainingWorldCount);
                        ps.setString(i++, resultMaterial);
                        ps.setString(i++, resultDropEntityUuid);
                        ps.setString(i++, dropTrackingId);
                        ps.setString(i++, dropState.name());
                        ps.executeUpdate();
                    }
                });
    }

    private static void insertQolOp(
            Connection conn,
            String opId,
            String actorUuid,
            String sessionId,
            String targetKey,
            String worldFolderRelpath,
            long bootGen,
            long coordOpGen,
            long opGen,
            String playerDatState,
            String worldEntityState,
            String status,
            long nowMs)
            throws SQLException {
        try (var ps =
                conn.prepareStatement(
                        "INSERT INTO qol_ops(op_id, op_type, actor_uuid, session_id, target_key, world_folder_relpath, coord_op_gen, op_gen, boot_gen, player_dat_state, world_entity_state, status, created_ms, updated_ms) VALUES (?, 'CONCRETE_MIX', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, opId);
            ps.setString(2, actorUuid);
            ps.setString(3, sessionId);
            ps.setString(4, targetKey);
            ps.setString(5, worldFolderRelpath);
            ps.setLong(6, coordOpGen);
            ps.setLong(7, opGen);
            ps.setLong(8, bootGen);
            ps.setString(9, playerDatState);
            ps.setString(10, worldEntityState);
            ps.setString(11, status);
            ps.setLong(12, nowMs);
            ps.setLong(13, nowMs);
            ps.executeUpdate();
        }
    }

    /** 1 TX: APPLYING -> LIVE_APPLIED (+ verified .dat state for right-click) + drop_state CAS. */
    public CompletableFuture<Integer> markLiveAppliedTx(
            String opId, String expectedPlayerDatState, String dropState, long nowMs) {
        return db.call(
                conn -> {
                    int rows;
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE qol_ops SET status='LIVE_APPLIED', player_dat_state='VERIFIED', world_entity_state='VERIFIED', updated_ms=? WHERE op_id=? AND status='APPLYING' AND player_dat_state=?")) {
                        ps.setLong(1, nowMs);
                        ps.setString(2, opId);
                        ps.setString(3, expectedPlayerDatState);
                        rows = ps.executeUpdate();
                    }
                    if (rows == 1 && dropState != null) {
                        try (var ps =
                                conn.prepareStatement(
                                        "UPDATE concrete_mix_ops SET drop_state=? WHERE op_id=?")) {
                            ps.setString(1, dropState);
                            ps.setString(2, opId);
                            ps.executeUpdate();
                        }
                    }
                    return rows;
                });
    }

    /** Throw-in LIVE_APPLIED: player_dat_state stays NOT_APPLICABLE. */
    public CompletableFuture<Integer> markThrowInLiveAppliedTx(String opId, String dropState, long nowMs) {
        return db.call(
                conn -> {
                    int rows;
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE qol_ops SET status='LIVE_APPLIED', updated_ms=? WHERE op_id=? AND status='APPLYING' AND player_dat_state='NOT_APPLICABLE'")) {
                        ps.setLong(1, nowMs);
                        ps.setString(2, opId);
                        rows = ps.executeUpdate();
                    }
                    if (rows == 1 && dropState != null) {
                        try (var ps =
                                conn.prepareStatement(
                                        "UPDATE concrete_mix_ops SET drop_state=? WHERE op_id=?")) {
                            ps.setString(1, dropState);
                            ps.setString(2, opId);
                            ps.executeUpdate();
                        }
                    }
                    return rows;
                });
    }

    /** 1 TX: append a drop event (seq = max+1 in-TX) and decrement remaining_world_count. */
    public CompletableFuture<Integer> appendDropEventTx(
            String opId,
            int deltaCount,
            String recipientUuid,
            String bagDeltasJson,
            ConcretePickupClassifier.Channel channel,
            ConcretePickupClassifier.RecipientSaveState recipientSaveState,
            long nowMs) {
        return db.call(
                conn -> {
                    int seq;
                    try (var ps = conn.prepareStatement("SELECT COALESCE(MAX(seq),0) FROM concrete_mix_drop_events WHERE op_id=?")) {
                        ps.setString(1, opId);
                        try (ResultSet rs = ps.executeQuery()) {
                            seq = (rs.next() ? rs.getInt(1) : 0) + 1;
                        }
                    }
                    int remaining;
                    String currentDropState;
                    try (var ps = conn.prepareStatement("SELECT remaining_world_count, drop_state FROM concrete_mix_ops WHERE op_id=?")) {
                        ps.setString(1, opId);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                return 0;
                            }
                            remaining = Math.max(0, rs.getInt(1) - Math.max(0, deltaCount));
                            currentDropState = rs.getString(2);
                        }
                    }
                    // CAS guard: a quarantined row is never overwritten by a late pickup observation.
                    if (DropState.UNCONFIRMED_QUARANTINED.name().equals(currentDropState)) {
                        return 0;
                    }
                    String eventId = UUID.randomUUID().toString();
                    try (var ps =
                            conn.prepareStatement(
                                    "INSERT INTO concrete_mix_drop_events(event_id, op_id, seq, delta_count, remaining_count, recipient_uuid, bag_deltas_json, channel, recipient_save_state, created_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                        ps.setString(1, eventId);
                        ps.setString(2, opId);
                        ps.setInt(3, seq);
                        ps.setInt(4, deltaCount);
                        ps.setInt(5, remaining);
                        ps.setString(6, recipientUuid);
                        ps.setString(7, bagDeltasJson);
                        ps.setString(8, channel.name());
                        ps.setString(9, recipientSaveState.name());
                        ps.setLong(10, nowMs);
                        ps.executeUpdate();
                    }
                    String nextDropState =
                            remaining <= 0
                                    ? DropState.PICKED_UP_OBSERVED.name()
                                    : DropState.RELEASED_TO_WORLD.name();
                    int updated;
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE concrete_mix_ops SET remaining_world_count=?, drop_state=? WHERE op_id=? AND drop_state <> 'UNCONFIRMED_QUARANTINED'")) {
                        ps.setInt(1, remaining);
                        ps.setString(2, nextDropState);
                        ps.setString(3, opId);
                        updated = ps.executeUpdate();
                    }
                    if (updated != 1) {
                        return 0;
                    }
                    return 1;
                });
    }

    public CompletableFuture<Integer> updateDropStateTx(String opId, String expectedDropState, String newDropState, long nowMs) {
        return db.call(
                conn -> {
                    // expectedDropState may be null = unconditional on op row only.
                    if (expectedDropState == null) {
                        try (var ps = conn.prepareStatement("UPDATE concrete_mix_ops SET drop_state=? WHERE op_id=?")) {
                            ps.setString(1, newDropState);
                            ps.setString(2, opId);
                            return ps.executeUpdate();
                        }
                    }
                    try (var ps =
                            conn.prepareStatement("UPDATE concrete_mix_ops SET drop_state=? WHERE op_id=? AND drop_state=?")) {
                        ps.setString(1, newDropState);
                        ps.setString(2, opId);
                        ps.setString(3, expectedDropState);
                        return ps.executeUpdate();
                    }
                });
    }

    /**
     * Replaces the planned {@code result_drop_entity_uuid} with the real spawned {@code Item} UUID
     * in one TX. Returns 1 only when the row exists and is not quarantined.
     */
    public CompletableFuture<Integer> updateResultDropEntityUuidTx(String opId, String realItemUuid, long nowMs) {
        return db.call(
                conn -> {
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE concrete_mix_ops SET result_drop_entity_uuid=? WHERE op_id=? AND drop_state <> 'UNCONFIRMED_QUARANTINED'")) {
                        ps.setString(1, realItemUuid);
                        ps.setString(2, opId);
                        return ps.executeUpdate();
                    }
                });
    }

    /** Quarantine: qol_ops REVIEW_REQUIRED + drop_state UNCONFIRMED_QUARANTINED in one TX. */
    public CompletableFuture<Integer> quarantineTx(String opId, String note, long nowMs) {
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
                                        "UPDATE concrete_mix_ops SET drop_state='UNCONFIRMED_QUARANTINED' WHERE op_id=?")) {
                            ps.setString(1, opId);
                            ps.executeUpdate();
                        }
                    }
                    return rows;
                });
    }

    /** Roll back an unstarted APPLYING throw-in (unlock source + FAILED_ROLLED_BACK NOT_APPLICABLE). */
    public CompletableFuture<Integer> rollbackThrowInTx(String opId, long nowMs) {
        return db.call(
                conn -> {
                    int rows;
                    try (var ps =
                            conn.prepareStatement(
                                    "UPDATE qol_ops SET status='FAILED_ROLLED_BACK', player_dat_state='NOT_APPLICABLE', world_entity_state='NOT_APPLICABLE', updated_ms=? WHERE op_id=? AND status='APPLYING' AND player_dat_state='NOT_APPLICABLE'")) {
                        ps.setLong(1, nowMs);
                        ps.setString(2, opId);
                        rows = ps.executeUpdate();
                    }
                    if (rows == 1) {
                        try (var ps =
                                conn.prepareStatement(
                                        "UPDATE concrete_mix_ops SET drop_state='NONE' WHERE op_id=?")) {
                            ps.setString(1, opId);
                            ps.executeUpdate();
                        }
                    }
                    return rows;
                });
    }

    public CompletableFuture<Optional<MixOp>> loadMixOp(String opId) {
        return db.call(
                conn -> {
                    try (var ps =
                            conn.prepareStatement(
                                    "SELECT c.op_id, c.mode, c.cauldron_world_uuid, c.cauldron_x, c.cauldron_y, c.cauldron_z, c.before_water_level, c.after_water_level, c.source_owner_uuid, c.source_item_entity_uuid, c.source_item_gen, c.source_material, c.source_before_count, c.consumed_count, c.inv_added_count, c.dropped_count, c.remaining_world_count, c.result_material, c.result_drop_entity_uuid, c.drop_tracking_id, c.drop_state, q.status, q.player_dat_state, q.world_entity_state FROM concrete_mix_ops c JOIN qol_ops q ON q.op_id=c.op_id WHERE c.op_id=?")) {
                        ps.setString(1, opId);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                return Optional.empty();
                            }
                            return Optional.of(mapMix(rs));
                        }
                    }
                });
    }

    public CompletableFuture<List<MixOp>> loadByDropState(String dropState) {
        return db.call(
                conn -> {
                    List<MixOp> out = new ArrayList<>();
                    try (var ps =
                            conn.prepareStatement(
                                    "SELECT c.op_id, c.mode, c.cauldron_world_uuid, c.cauldron_x, c.cauldron_y, c.cauldron_z, c.before_water_level, c.after_water_level, c.source_owner_uuid, c.source_item_entity_uuid, c.source_item_gen, c.source_material, c.source_before_count, c.consumed_count, c.inv_added_count, c.dropped_count, c.remaining_world_count, c.result_material, c.result_drop_entity_uuid, c.drop_tracking_id, c.drop_state, q.status, q.player_dat_state, q.world_entity_state FROM concrete_mix_ops c JOIN qol_ops q ON q.op_id=c.op_id WHERE c.drop_state=? ORDER BY c.op_id")) {
                        ps.setString(1, dropState);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                out.add(mapMix(rs));
                            }
                        }
                    }
                    return List.copyOf(out);
                });
    }

    public CompletableFuture<List<DropEvent>> loadDropEvents(String opId) {
        return db.call(
                conn -> {
                    List<DropEvent> out = new ArrayList<>();
                    try (var ps =
                            conn.prepareStatement(
                                    "SELECT event_id, op_id, seq, delta_count, remaining_count, recipient_uuid, bag_deltas_json, channel, recipient_save_state, created_ms FROM concrete_mix_drop_events WHERE op_id=? ORDER BY seq")) {
                        ps.setString(1, opId);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                out.add(
                                        new DropEvent(
                                                rs.getString(1),
                                                rs.getString(2),
                                                rs.getInt(3),
                                                rs.getInt(4),
                                                rs.getInt(5),
                                                rs.getString(6),
                                                rs.getString(7),
                                                rs.getString(8),
                                                rs.getString(9),
                                                rs.getLong(10)));
                            }
                        }
                    }
                    return List.copyOf(out);
                });
    }

    private static MixOp mapMix(ResultSet rs) throws SQLException {
        long gen = rs.getLong(11);
        boolean genNull = rs.wasNull();
        return new MixOp(
                rs.getString(1),
                rs.getString(2),
                rs.getString(3),
                rs.getInt(4),
                rs.getInt(5),
                rs.getInt(6),
                rs.getInt(7),
                rs.getInt(8),
                rs.getString(9),
                rs.getString(10),
                genNull ? null : gen,
                rs.getString(12),
                rs.getInt(13),
                rs.getInt(14),
                rs.getInt(15),
                rs.getInt(16),
                rs.getInt(17),
                rs.getString(18),
                rs.getString(19),
                rs.getString(20),
                rs.getString(21),
                rs.getString(22),
                rs.getString(23),
                rs.getString(24));
    }

}
