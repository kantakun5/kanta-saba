package dev.fugu.blocks.order;

import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;

/**
 * Logical (tombstone) deletion of a block definition (B-233b design 3.4,
 * boundary {@code DEF_LIFECYCLE} {@code del:<blockDefId>:<rev>:<attemptId>}).
 *
 * <p>General delete ({@code FBA1 delete_block}, actor kind {@code CREATOR})
 * and admin tombstone ({@code /blockadmin tombstone}, actor kind
 * {@code ADMIN}) share the same six-condition mutual exclusion — admin rights
 * never bypass it. The admin permission check itself belongs to the plugin
 * lane; this service trusts the {@code actorKind} it is handed and enforces
 * creator ownership for {@code CREATOR}.
 *
 * <p>Flow in the caller's transaction: authorize against the definition row,
 * acquire only the caller's own known short fence
 * ({@code DEF_LIFECYCLE/deleteOpId/boundary} on {@code def:<id>}; a foreign
 * unreleased fence makes the acquire fail and rejects), evaluate
 * {@link ShortFenceGate#checkLogicalDeleteSixConditions}, then either ABORT
 * (own fence to {@code COMMITTED_AWAITING_ANCHOR}, definition untouched,
 * retry must mint a fresh attempt/boundary id) or COMMIT in one transaction:
 * {@code ACTIVE -> DELETED_TOMBSTONE} with {@code revision+1} and
 * {@code deleted_actor_kind}/{@code deleted_boundary_id} persisted in the
 * same TX (never via the excluded audit log), plus every
 * {@code placed_blocks} row of the def bulk-flipped
 * {@code ACTIVE -> TOMBSTONE_PENDING} ({@code QUARANTINED} rows untouched).
 */
public final class BlockLogicalDeleteService {

    public enum ActorKind {
        CREATOR("CREATOR"),
        ADMIN("ADMIN");

        private final String storedValue;

        ActorKind(String storedValue) {
            this.storedValue = storedValue;
        }

        /** Stored {@code block_defs.deleted_actor_kind} literal. */
        public String storedValue() {
            return storedValue;
        }
    }

    public record DeleteCommand(
            String blockDefId,
            String deleteOpId,
            String boundaryId,
            String fenceId,
            ActorKind actorKind,
            String actorUuid,
            Long expectedRevision,
            long stepGen,
            long nowEpochSec,
            boolean previousShortFenceExternallyCommitted) {}

    public record DeleteResult(
            String blockDefId,
            String boundaryId,
            String actorKind,
            long revisionAfter,
            long tombstonePendingCount,
            boolean deleted,
            ShortFenceGate.LogicalDeleteCheck check) {}

    private record DefRow(String creatorUuid, String lifecycleState, long revision) {}

    /**
     * Read-only six-condition evaluation (status/dry-run). Requires the
     * caller's own fence to already exist for condition 6 to pass.
     */
    public ShortFenceGate.LogicalDeleteCheck checkOnly(
            Connection connection, String blockDefId, String deleteOpId,
            String boundaryId, Long expectedRevision) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        return ShortFenceGate.checkLogicalDeleteSixConditions(
                connection, blockDefId, deleteOpId, boundaryId, expectedRevision);
    }

    public DeleteResult delete(Connection connection, DeleteCommand command) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(command.actorKind(), "actorKind");
        DefRow def = findDef(connection, command.blockDefId())
                .orElseThrow(() -> new OrderRejectedException(CustomBlockErrorCode.BLOCK_NOT_FOUND, null));
        if ("DELETED_TOMBSTONE".equals(def.lifecycleState())) {
            throw new OrderRejectedException(CustomBlockErrorCode.ALREADY_DELETED, null);
        }
        if (!"ACTIVE".equals(def.lifecycleState())) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        if (command.actorKind() == ActorKind.CREATOR) {
            if (!def.creatorUuid().equals(command.actorUuid())) {
                throw new OrderRejectedException(CustomBlockErrorCode.FORBIDDEN, null);
            }
            if (command.expectedRevision() == null) {
                throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
            }
        }
        String expectedBoundaryPrefix = "del:" + command.blockDefId() + ":" + def.revision() + ":";
        if (command.boundaryId() == null || !command.boundaryId().startsWith(expectedBoundaryPrefix)
                || command.boundaryId().length() == expectedBoundaryPrefix.length()) {
            throw new OrderRejectedException(CustomBlockErrorCode.INVALID_ARGUMENT, null);
        }
        // Next-boundary handover: only an externally-proved awaiting fence
        // (e.g. a prior ABORTED attempt of this same delete) may release in
        // this TX; ACTIVE or unproved fences keep blocking below.
        if (command.previousShortFenceExternallyCommitted()) {
            java.util.Optional<ShortFenceGate.Fence> blocking =
                    ShortFenceGate.findBlockingShortTerm(connection, "def:" + command.blockDefId());
            if (blocking.isPresent()
                    && ShortFenceGate.STATE_AWAITING.equals(blocking.get().fenceState())) {
                ShortFenceGate.releaseCommittedAwaitingAnchor(connection, blocking.get().fenceId(), true);
            }
        }
        // Own known short acquire only; a foreign ACTIVE/awaiting fence on the
        // def makes the partial unique index reject, which is the exclusion.
        try {
            ShortFenceGate.acquireShortTerm(connection, command.fenceId(), "def:" + command.blockDefId(),
                    "DEF_LIFECYCLE", command.deleteOpId(), null, command.boundaryId(), command.stepGen());
        } catch (SQLException ex) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, "DEF_FENCE_HELD");
        }
        ShortFenceGate.LogicalDeleteCheck check = ShortFenceGate.checkLogicalDeleteSixConditions(
                connection, command.blockDefId(), command.deleteOpId(), command.boundaryId(),
                command.expectedRevision());
        if (!check.allowed()) {
            // ABORTED terminal for this attempt: own fence awaiting-anchor,
            // definition and placements untouched.
            ShortFenceGate.markCommittedAwaitingAnchor(
                    connection, command.fenceId(), command.boundaryId());
            return new DeleteResult(command.blockDefId(), command.boundaryId(),
                    command.actorKind().storedValue(), def.revision(), 0L, false, check);
        }
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE block_defs SET lifecycle_state = 'DELETED_TOMBSTONE', revision = revision + 1,"
                        + " deleted_actor_kind = ?, deleted_boundary_id = ?, updated_epoch_sec = ?"
                        + " WHERE block_def_id = ? AND lifecycle_state = 'ACTIVE' AND revision = ?")) {
            ps.setString(1, command.actorKind().storedValue());
            ps.setString(2, command.boundaryId());
            ps.setLong(3, command.nowEpochSec());
            ps.setString(4, command.blockDefId());
            ps.setLong(5, def.revision());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            throw new IllegalStateException("tombstone CAS failed for def " + command.blockDefId());
        }
        long pending;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE placed_blocks SET cell_state = 'TOMBSTONE_PENDING'"
                        + " WHERE block_def_id = ? AND cell_state = 'ACTIVE'")) {
            ps.setString(1, command.blockDefId());
            pending = ps.executeUpdate();
        }
        ShortFenceGate.markCommittedAwaitingAnchor(connection, command.fenceId(), command.boundaryId());
        return new DeleteResult(command.blockDefId(), command.boundaryId(),
                command.actorKind().storedValue(), def.revision() + 1L, pending, true, check);
    }

    private static java.util.Optional<DefRow> findDef(Connection c, String defId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT creator_uuid, lifecycle_state, revision FROM block_defs WHERE block_def_id = ?")) {
            ps.setString(1, defId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return java.util.Optional.empty();
                }
                return java.util.Optional.of(new DefRow(rs.getString(1), rs.getString(2), rs.getLong(3)));
            }
        }
    }
}
