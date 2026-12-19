package dev.fugu.blocks.vm;

import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.ShortFenceGate;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * JDBC implementation of {@link VmAuditRepository} over the single-writer
 * {@link BlocksDatabase} connection. Every transition is a CAS update guarded by the
 * {@link BreakFireStatus} table plus the frozen DDL CHECK semantics; a zero-row CAS
 * or a table/DDL violation raises instead of silently overwriting a terminal label.
 */
public final class JdbcBreakScriptAuditRepository implements VmAuditRepository {

    private final BlocksDatabase database;

    /** Primary wiring (B4 plugin lane): repository bound to the writer database. */
    public JdbcBreakScriptAuditRepository(BlocksDatabase database) {
        this.database = java.util.Objects.requireNonNull(database, "database");
    }

    /** Stateless connection-mode wiring (caller supplies the writer connection per call). */
    public JdbcBreakScriptAuditRepository() {
        this.database = null;
    }

    public Optional<BlocksDatabase> database() {
        return Optional.ofNullable(database);
    }

    private static final String COLUMNS =
            "intent_id, script_boundary_id, placement_id, placement_gen, block_def_id,"
                    + " prev_def_revision, prev_cell_state, old_world_uuid, old_x, old_y, old_z,"
                    + " actor_uuid, break_token_json, drop_status_snapshot, fire_status,"
                    + " reason_code, updated_epoch_ms";

    private static final List<String> PLACEMENT_BOUNDARY_PREFIXES =
            List.of("brk:", "brk-vm:", "brk-close:", "brk-maint-close:", "brk-reconcile:");

    @Override
    public Optional<BreakScriptAuditRecord> find(
            Connection connection, String placementId, long placementGen) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT " + COLUMNS + " FROM break_script_audit"
                        + " WHERE placement_id = ? AND placement_gen = ?")) {
            ps.setString(1, placementId);
            ps.setLong(2, placementGen);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        }
    }

    @Override
    public void insertInitial(Connection connection, BreakScriptAuditRecord record) throws SQLException {
        if (record.fireStatus() != BreakFireStatus.PENDING
                && record.fireStatus() != BreakFireStatus.NOT_ELIGIBLE_PRE_BOUNDARY) {
            throw new IllegalArgumentException(
                    "insertInitial only creates PENDING/NOT_ELIGIBLE_PRE_BOUNDARY rows, got " + record.fireStatus());
        }
        if (record.scriptBoundaryId() != null) {
            throw new IllegalArgumentException(
                    "insertInitial rows must carry script_boundary_id IS NULL (design table 16 CHECK)");
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO break_script_audit(" + COLUMNS + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            int i = 1;
            ps.setString(i++, record.intentId());
            ps.setString(i++, null);
            ps.setString(i++, record.placementId());
            ps.setLong(i++, record.placementGen());
            ps.setString(i++, record.blockDefId());
            ps.setLong(i++, record.prevDefRevision());
            ps.setString(i++, record.prevCellState());
            ps.setString(i++, record.oldWorldUuid());
            ps.setInt(i++, record.oldX());
            ps.setInt(i++, record.oldY());
            ps.setInt(i++, record.oldZ());
            ps.setString(i++, record.actorUuid());
            ps.setString(i++, record.breakTokenJson());
            ps.setString(i++, record.dropStatusSnapshot());
            ps.setString(i++, record.fireStatus().name());
            ps.setString(i++, record.reasonCode());
            ps.setLong(i++, record.updatedEpochMs());
            ps.executeUpdate();
        }
    }

    @Override
    public BreakScriptAuditRecord transitionCas(
            Connection connection, String placementId, long placementGen,
            BreakFireStatus expected, BreakFireStatus target,
            String scriptBoundaryId, String reasonCode, int executedActions, long updatedEpochMs)
            throws SQLException {
        if (executedActions < 0) {
            throw new IllegalArgumentException("executedActions must be >= 0: " + executedActions);
        }
        BreakScriptAuditRecord current = find(connection, placementId, placementGen)
                .orElseThrow(() -> new IllegalStateException(
                        "break_script_audit row missing: " + placementId + ":" + placementGen));
        if (current.fireStatus() != expected) {
            throw new IllegalStateException("break_script_audit CAS expected " + expected
                    + " but found " + current.fireStatus() + " (" + placementId + ":" + placementGen + ")");
        }
        if (!expected.canTransitionTo(target, executedActions)) {
            throw new IllegalStateException(
                    "illegal break_script_audit transition " + expected + " -> " + target + " (terminal labels never rewrite)");
        }
        String effectiveBoundaryId = current.scriptBoundaryId();
        if (target.requiresScriptBoundaryId()) {
            if (scriptBoundaryId != null) {
                if (effectiveBoundaryId != null && !effectiveBoundaryId.equals(scriptBoundaryId)) {
                    throw new IllegalStateException("script boundary id mismatch: stored="
                            + effectiveBoundaryId + " supplied=" + scriptBoundaryId);
                }
                effectiveBoundaryId = scriptBoundaryId;
            }
            if (effectiveBoundaryId == null || effectiveBoundaryId.isBlank()) {
                throw new IllegalArgumentException(
                        target + " requires a script_boundary_id (design table 16 CHECK)");
            }
        }
        if (target.requiresObservedDrop()) {
            if (current.actorUuid() == null || current.actorUuid().isBlank()
                    || !current.hasBreakToken()) {
                throw new IllegalStateException(target
                        + " requires actor_uuid and break_token_json (design table 16 CHECK);"
                        + " unmanned breaks close as NOT_ELIGIBLE_PRE_BOUNDARY instead");
            }
            if (target != BreakFireStatus.BOUNDARY_RESERVED
                    && !"OBSERVED".equals(current.dropStatusSnapshot())) {
                throw new IllegalStateException(target + " requires drop_status_snapshot=OBSERVED, got "
                        + current.dropStatusSnapshot());
            }
        }
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE break_script_audit SET fire_status = ?, script_boundary_id = ?,"
                        + " drop_status_snapshot = CASE WHEN ? = 'BOUNDARY_RESERVED' THEN 'OBSERVED'"
                        + " ELSE drop_status_snapshot END,"
                        + " reason_code = ?, updated_epoch_ms = ?"
                        + " WHERE placement_id = ? AND placement_gen = ? AND fire_status = ?")) {
            ps.setString(1, target.name());
            ps.setString(2, target.requiresScriptBoundaryId() ? effectiveBoundaryId : null);
            ps.setString(3, target.name());
            ps.setString(4, reasonCode);
            ps.setLong(5, updatedEpochMs);
            ps.setString(6, placementId);
            ps.setLong(7, placementGen);
            ps.setString(8, expected.name());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new IllegalStateException("break_script_audit CAS updated " + updated + " rows for "
                    + placementId + ":" + placementGen + " " + expected + " -> " + target);
        }
        return find(connection, placementId, placementGen)
                .orElseThrow(() -> new IllegalStateException("break_script_audit row vanished after CAS"));
    }

    @Override
    public Optional<String> findDropStatus(
            Connection connection, String placementId, long placementGen) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT status FROM drop_ledger WHERE placement_id = ? AND placement_gen = ?")) {
            ps.setString(1, placementId);
            ps.setLong(2, placementGen);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
            }
        }
    }

    @Override
    public long countUnresolvedForDef(Connection connection, String blockDefId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM break_script_audit WHERE block_def_id = ?"
                        + " AND fire_status IN ('PENDING','BOUNDARY_RESERVED','EXECUTING',"
                        + "'UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY')")) {
            ps.setString(1, blockDefId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    @Override
    public List<CheckpointRef> listCheckpointsForPlacement(
            Connection connection, String placementId, long placementGen) throws SQLException {
        List<CheckpointRef> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT boundary_id, boundary_step_seq, boundary_phase FROM integrity_checkpoints"
                        + " WHERE boundary_domain = 'BREAK_SCRIPT' ORDER BY anchor_seq")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String boundaryId = rs.getString(1);
                    if (belongsToPlacement(boundaryId, placementId, placementGen)) {
                        out.add(new CheckpointRef(boundaryId, rs.getInt(2), rs.getString(3)));
                    }
                }
            }
        }
        return out;
    }

    /** True when {@code boundaryId} is one of this placement's brk-family boundary ids. */
    public static boolean belongsToPlacement(String boundaryId, String placementId, long placementGen) {
        if (boundaryId == null) {
            return false;
        }
        String infix = ":" + placementId + ":" + placementGen + ":";
        for (String prefix : PLACEMENT_BOUNDARY_PREFIXES) {
            if (boundaryId.startsWith(prefix) && boundaryId.contains(infix)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public List<ShortFenceGate.Fence> listPlacementFences(
            Connection connection, String placementId, long placementGen) throws SQLException {
        List<ShortFenceGate.Fence> out = new ArrayList<>();
        out.addAll(ShortFenceGate.listFencesForResource(
                connection, "drop:" + placementId + ":" + placementGen));
        out.addAll(ShortFenceGate.listFencesForResource(
                connection, "brk:" + placementId + ":" + placementGen));
        out.addAll(ShortFenceGate.listFencesForResource(
                connection, "brk-reconcile:" + placementId + ":" + placementGen));
        return List.copyOf(out);
    }

    @Override
    public ShortFenceGate.LogicalDeleteCheck logicalDeleteCheck(
            Connection connection, String blockDefId, String deleteOpId,
            String boundaryId, Long expectedRevision) throws SQLException {
        return ShortFenceGate.checkLogicalDeleteSixConditions(
                connection, blockDefId, deleteOpId, boundaryId, expectedRevision);
    }

    private static BreakScriptAuditRecord mapRow(ResultSet rs) throws SQLException {
        return new BreakScriptAuditRecord(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4),
                rs.getString(5), rs.getLong(6), rs.getString(7), rs.getString(8),
                rs.getInt(9), rs.getInt(10), rs.getInt(11),
                rs.getString(12), rs.getString(13), rs.getString(14),
                BreakFireStatus.fromWireName(rs.getString(15)),
                rs.getString(16), rs.getLong(17));
    }
}
