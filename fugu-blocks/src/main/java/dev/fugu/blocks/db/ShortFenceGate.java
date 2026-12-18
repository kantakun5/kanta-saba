package dev.fugu.blocks.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Durable short/long fence gate over {@code operation_fences}
 * (B-233b design 2.2.3 / 3.4). Frozen rules enforced here:
 *
 * <ul>
 *   <li>Partial unique index {@code uq_fence_unreleased_short} covers BOTH
 *       {@code ACTIVE} and {@code COMMITTED_AWAITING_ANCHOR} short fences, so an
 *       externally-unconfirmed fence still blocks every later acquire on the
 *       same resource key.</li>
 *   <li>{@code ACTIVE} always blocks. {@code COMMITTED_AWAITING_ANCHOR} blocks
 *       unless the bound boundary's COMMITTED_BOUNDARY is independently proved
 *       in the external WAL; only then may it move to {@code RELEASED}, and only
 *       inside the next boundary's anchored transaction.</li>
 *   <li>Every UNKNOWN-family outcome keeps its short fence at {@code ACTIVE}
 *       (never {@code COMMITTED_AWAITING_ANCHOR}, never released, never a
 *       FENCE_GC/step-7 target) -- {@link #assertUnknownKeepsActive} is the
 *       single check every UNKNOWN path must pass.</li>
 * </ul>
 *
 * <p>All methods run on the caller's single-writer connection/transaction.
 */
public final class ShortFenceGate {
    private ShortFenceGate() {}

    public static final String KIND_SHORT = "OP_SHORT_TERM";
    public static final String KIND_LONG = "RIGHT_LONG_TERM";
    public static final String STATE_ACTIVE = "ACTIVE";
    public static final String STATE_AWAITING = "COMMITTED_AWAITING_ANCHOR";
    public static final String STATE_RELEASED = "RELEASED";

    /** One {@code operation_fences} row. */
    public record Fence(
            String fenceId,
            String resourceKey,
            String ownerKind,
            String ownerId,
            String orderId,
            String fenceKind,
            String boundBoundaryId,
            String fenceState,
            long stepGen) {

        public boolean isShortTerm() {
            return KIND_SHORT.equals(fenceKind);
        }

        public boolean isLongTerm() {
            return KIND_LONG.equals(fenceKind);
        }

        public boolean isBlockingUnproven() {
            return STATE_ACTIVE.equals(fenceState) || STATE_AWAITING.equals(fenceState);
        }
    }

    /**
     * Six-condition logical-delete check result (design 3.4). Each condition is
     * evaluated independently; {@link #allowed()} requires all six.
     */
    public record LogicalDeleteCheck(
            boolean condition1NoNonterminalOrders,
            boolean condition2NoUnfinishedIntentsOrCells,
            boolean condition3NoPulses,
            boolean condition4NoNonterminalDrops,
            boolean condition5NoUnresolvedBreakScripts,
            boolean condition6FenceExclusivityAndRevision,
            long nonterminalOrderCount,
            long unfinishedIntentCount,
            long cellReservationCount,
            long pulseCount,
            long nonterminalDropCount,
            long unresolvedBreakCount,
            long foreignDefFenceCount,
            long relatedPlacementFenceCount,
            long ownDefFenceCount,
            boolean revisionMatches) {

        public boolean allowed() {
            return condition1NoNonterminalOrders && condition2NoUnfinishedIntentsOrCells
                    && condition3NoPulses && condition4NoNonterminalDrops
                    && condition5NoUnresolvedBreakScripts && condition6FenceExclusivityAndRevision;
        }
    }

    // -------------------------------------------------------------- blocking

    /** ACTIVE always blocks; COMMITTED_AWAITING_ANCHOR blocks unless externally proved committed. */
    public static boolean isBlocking(Fence fence, boolean externalCommitProved) {
        Objects.requireNonNull(fence, "fence");
        if (STATE_ACTIVE.equals(fence.fenceState())) {
            return true;
        }
        if (STATE_AWAITING.equals(fence.fenceState())) {
            return !externalCommitProved;
        }
        return false;
    }

    /** State-only view: both ACTIVE and COMMITTED_AWAITING_ANCHOR block (unproven external state). */
    public static boolean isBlockingState(String fenceState) {
        return STATE_ACTIVE.equals(fenceState) || STATE_AWAITING.equals(fenceState);
    }

    public static Optional<Fence> findFence(Connection connection, String fenceId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT fence_id, resource_key, owner_kind, owner_id, order_id, fence_kind,"
                        + " bound_boundary_id, fence_state, step_gen FROM operation_fences WHERE fence_id = ?")) {
            ps.setString(1, fenceId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        }
    }

    public static Fence requireFence(Connection connection, String fenceId) throws SQLException {
        return findFence(connection, fenceId)
                .orElseThrow(() -> new IllegalStateException("operation_fences row missing: " + fenceId));
    }

    /** First blocking short-term fence on the resource (ACTIVE or awaiting-anchor), if any. */
    public static Optional<Fence> findBlockingShortTerm(Connection connection, String resourceKey)
            throws SQLException {
        List<Fence> fences = listFences(connection,
                "SELECT fence_id, resource_key, owner_kind, owner_id, order_id, fence_kind,"
                        + " bound_boundary_id, fence_state, step_gen FROM operation_fences"
                        + " WHERE resource_key = ? AND fence_kind = 'OP_SHORT_TERM'"
                        + " AND fence_state IN ('ACTIVE','COMMITTED_AWAITING_ANCHOR')"
                        + " ORDER BY fence_id LIMIT 1",
                resourceKey);
        return fences.isEmpty() ? Optional.empty() : Optional.of(fences.get(0));
    }

    public static long countBlockingShortTerm(Connection connection, String resourceKey) throws SQLException {
        return count(connection,
                "SELECT COUNT(*) FROM operation_fences WHERE resource_key = ?"
                        + " AND fence_kind = 'OP_SHORT_TERM'"
                        + " AND fence_state IN ('ACTIVE','COMMITTED_AWAITING_ANCHOR')",
                resourceKey);
    }

    public static List<Fence> listFencesForResource(Connection connection, String resourceKey) throws SQLException {
        return listFences(connection,
                "SELECT fence_id, resource_key, owner_kind, owner_id, order_id, fence_kind,"
                        + " bound_boundary_id, fence_state, step_gen FROM operation_fences"
                        + " WHERE resource_key = ? ORDER BY fence_id",
                resourceKey);
    }

    // -------------------------------------------------------------- acquire

    /**
     * Inserts an {@code OP_SHORT_TERM/ACTIVE} fence. The partial unique index is
     * the arbiter: a second unreleased short fence on the same resource key
     * (ACTIVE or COMMITTED_AWAITING_ANCHOR) fails with SQLException -- callers
     * must treat that as the exclusion verdict, never as a retryable race.
     */
    public static Fence acquireShortTerm(
            Connection connection, String fenceId, String resourceKey,
            String ownerKind, String ownerId, String orderId,
            String boundBoundaryId, long stepGen) throws SQLException {
        return acquire(connection, fenceId, resourceKey, ownerKind, ownerId, orderId,
                KIND_SHORT, boundBoundaryId, stepGen);
    }

    /** Inserts a {@code RIGHT_LONG_TERM/ACTIVE} fence (partial unique on resource+owner while ACTIVE). */
    public static Fence acquireLongTerm(
            Connection connection, String fenceId, String resourceKey,
            String ownerKind, String ownerId, String orderId,
            String boundBoundaryId, long stepGen) throws SQLException {
        return acquire(connection, fenceId, resourceKey, ownerKind, ownerId, orderId,
                KIND_LONG, boundBoundaryId, stepGen);
    }

    private static Fence acquire(
            Connection connection, String fenceId, String resourceKey,
            String ownerKind, String ownerId, String orderId,
            String fenceKind, String boundBoundaryId, long stepGen) throws SQLException {
        requireNonBlank(fenceId, "fenceId");
        requireNonBlank(resourceKey, "resourceKey");
        requireNonBlank(ownerKind, "ownerKind");
        requireNonBlank(ownerId, "ownerId");
        requireNonBlank(boundBoundaryId, "boundBoundaryId");
        if (stepGen < 0) {
            throw new IllegalArgumentException("stepGen must be >= 0");
        }
        if ("ORDER".equals(ownerKind)) {
            if (orderId == null || !orderId.equals(ownerId)) {
                throw new IllegalArgumentException("ORDER fences require order_id == owner_id");
            }
        } else if (orderId != null) {
            throw new IllegalArgumentException("non-ORDER fences require order_id IS NULL");
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO operation_fences(fence_id, resource_key, owner_kind, owner_id, order_id,"
                        + " fence_kind, bound_boundary_id, fence_state, step_gen)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?)")) {
            ps.setString(1, fenceId);
            ps.setString(2, resourceKey);
            ps.setString(3, ownerKind);
            ps.setString(4, ownerId);
            ps.setString(5, orderId);
            ps.setString(6, fenceKind);
            ps.setString(7, boundBoundaryId);
            ps.setLong(8, stepGen);
            ps.executeUpdate();
        }
        return requireFence(connection, fenceId);
    }

    // ------------------------------------------------------------ transitions

    /**
     * Normal-terminal transition {@code ACTIVE -> COMMITTED_AWAITING_ANCHOR} for
     * the fence bound to {@code boundBoundaryId}. UNKNOWN outcomes must never
     * call this (see {@link #assertUnknownKeepsActive}).
     */
    public static Fence markCommittedAwaitingAnchor(
            Connection connection, String fenceId, String boundBoundaryId) throws SQLException {
        int updated = updateState(connection,
                "UPDATE operation_fences SET fence_state = 'COMMITTED_AWAITING_ANCHOR'"
                        + " WHERE fence_id = ? AND bound_boundary_id = ? AND fence_kind = 'OP_SHORT_TERM'"
                        + " AND fence_state = 'ACTIVE'",
                fenceId, boundBoundaryId);
        if (updated != 1) {
            throw new IllegalStateException("short fence not ACTIVE for boundary " + boundBoundaryId
                    + " (fence=" + fenceId + ", updated=" + updated + ")");
        }
        return requireFence(connection, fenceId);
    }

    /**
     * {@code COMMITTED_AWAITING_ANCHOR -> RELEASED}. Refused unless the caller
     * has independently proved the bound COMMITTED_BOUNDARY in the external WAL;
     * an unproven awaiting fence can never be released or GC'd here.
     */
    public static Fence releaseCommittedAwaitingAnchor(
            Connection connection, String fenceId, boolean externalCommitProved) throws SQLException {
        if (!externalCommitProved) {
            throw new IllegalStateException(
                    "cannot release COMMITTED_AWAITING_ANCHOR without external COMMITTED_BOUNDARY proof: " + fenceId);
        }
        int updated = updateState(connection,
                "UPDATE operation_fences SET fence_state = 'RELEASED'"
                        + " WHERE fence_id = ? AND fence_kind = 'OP_SHORT_TERM'"
                        + " AND fence_state = 'COMMITTED_AWAITING_ANCHOR'",
                fenceId, null);
        if (updated != 1) {
            throw new IllegalStateException("short fence not COMMITTED_AWAITING_ANCHOR: " + fenceId);
        }
        return requireFence(connection, fenceId);
    }

    /** {@code RIGHT_LONG_TERM ACTIVE -> RELEASED} (normal delivery/terminal paths only). */
    public static Fence releaseLongTerm(Connection connection, String fenceId) throws SQLException {
        int updated = updateState(connection,
                "UPDATE operation_fences SET fence_state = 'RELEASED'"
                        + " WHERE fence_id = ? AND fence_kind = 'RIGHT_LONG_TERM' AND fence_state = 'ACTIVE'",
                fenceId, null);
        if (updated != 1) {
            throw new IllegalStateException("long-term fence not ACTIVE: " + fenceId);
        }
        return requireFence(connection, fenceId);
    }

    /**
     * UNKNOWN-family invariant: the fence must still be {@code ACTIVE}. Returns
     * the fence when the invariant holds; throws when an UNKNOWN path finds its
     * fence already awaiting-anchor or released (both are design violations).
     */
    public static Fence assertUnknownKeepsActive(Connection connection, String fenceId) throws SQLException {
        Fence fence = requireFence(connection, fenceId);
        if (!KIND_SHORT.equals(fence.fenceKind()) || !STATE_ACTIVE.equals(fence.fenceState())) {
            throw new IllegalStateException("UNKNOWN outcome requires OP_SHORT_TERM ACTIVE, got "
                    + fence.fenceKind() + "/" + fence.fenceState() + " (fence=" + fenceId + ")");
        }
        return fence;
    }

    private static int updateState(Connection connection, String sql, String fenceId, String boundaryId)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, fenceId);
            // fence_id is always parameter 1; boundary (when used) is parameter 2.
            if (sql.contains("bound_boundary_id = ?")) {
                ps.setString(2, boundaryId);
            }
            return ps.executeUpdate();
        }
    }

    // ------------------------------------------------- logical-delete 6 checks

    /**
     * Evaluates the six mutually-exclusive logical-delete conditions
     * (design 3.4) for {@code blockDefId}. {@code expectedRevision} may be null
     * (admin tombstone without {@code --expected-rev}); when non-null it must
     * equal {@code block_defs.revision}. The fence condition accepts exactly
     * the caller's own known short acquisition
     * ({@code DEF_LIFECYCLE/deleteOpId/boundaryId/ACTIVE} on {@code def:<id>})
     * and rejects every other unreleased short fence plus every ACTIVE long
     * fence on the def, and every unreleased drop/brk/brk-reconcile fence tied
     * to the def's placements.
     */
    public static LogicalDeleteCheck checkLogicalDeleteSixConditions(
            Connection connection, String blockDefId, String deleteOpId,
            String boundaryId, Long expectedRevision) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        requireNonBlank(blockDefId, "blockDefId");
        requireNonBlank(deleteOpId, "deleteOpId");
        requireNonBlank(boundaryId, "boundaryId");

        long orders = count(connection,
                "SELECT COUNT(*) FROM block_orders WHERE block_def_id = ?"
                        + " AND order_status NOT IN ('DELIVERED','FAILED_PRE_SETTLEMENT',"
                        + "'CANCELLED_PRE_SETTLEMENT','CANCELLED_HOLD_RELEASED')",
                blockDefId);
        long intents = count(connection,
                "SELECT COUNT(DISTINCT i.intent_id) FROM placed_block_intents i"
                        + " JOIN intent_cells c ON c.intent_id = i.intent_id"
                        + " WHERE c.block_def_id = ?"
                        + " AND i.intent_state IN ('RESERVED','WORLD_OBSERVED','MIRROR_PENDING','UNKNOWN')",
                blockDefId);
        long cells = count(connection,
                "SELECT COUNT(*) FROM cell_reservations r"
                        + " JOIN intent_cells c ON c.intent_id = r.intent_id"
                        + " WHERE c.block_def_id = ?",
                blockDefId);
        long pulses = count(connection,
                "SELECT COUNT(*) FROM active_redstone_pulses WHERE block_def_id = ?", blockDefId);
        long drops = count(connection,
                "SELECT COUNT(*) FROM drop_ledger WHERE block_def_id = ?"
                        + " AND status IN ('PENDING','SUBMITTED','UNKNOWN')",
                blockDefId);
        long breaks = count(connection,
                "SELECT COUNT(*) FROM break_script_audit WHERE block_def_id = ?"
                        + " AND fire_status IN ('PENDING','BOUNDARY_RESERVED','EXECUTING',"
                        + "'UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY')",
                blockDefId);

        boolean revisionMatches;
        if (expectedRevision == null) {
            revisionMatches = true;
        } else {
            Long actual = queryRevision(connection, blockDefId);
            revisionMatches = actual != null && actual.longValue() == expectedRevision.longValue();
        }

        long ownDefFences = count(connection,
                "SELECT COUNT(*) FROM operation_fences WHERE resource_key = ?"
                        + " AND owner_kind = 'DEF_LIFECYCLE' AND owner_id = ?"
                        + " AND bound_boundary_id = ? AND fence_kind = 'OP_SHORT_TERM'"
                        + " AND fence_state = 'ACTIVE'",
                "def:" + blockDefId, deleteOpId, boundaryId);
        long foreignDefFences = count(connection,
                "SELECT COUNT(*) FROM operation_fences WHERE resource_key = ?"
                        + " AND fence_state IN ('ACTIVE','COMMITTED_AWAITING_ANCHOR')"
                        + " AND NOT (owner_kind = 'DEF_LIFECYCLE' AND owner_id = ?"
                        + " AND bound_boundary_id = ? AND fence_kind = 'OP_SHORT_TERM'"
                        + " AND fence_state = 'ACTIVE')"
                        + " AND (fence_kind = 'OP_SHORT_TERM' OR fence_state = 'ACTIVE')",
                "def:" + blockDefId, deleteOpId, boundaryId);
        long relatedPlacementFences = countPlacementFences(connection, blockDefId);

        boolean cond6 = ownDefFences == 1 && foreignDefFences == 0
                && relatedPlacementFences == 0 && revisionMatches;
        return new LogicalDeleteCheck(
                orders == 0,
                intents == 0 && cells == 0,
                pulses == 0,
                drops == 0,
                breaks == 0,
                cond6,
                orders, intents, cells, pulses, drops, breaks,
                foreignDefFences, relatedPlacementFences, ownDefFences,
                revisionMatches);
    }

    private static long countPlacementFences(Connection connection, String blockDefId) throws SQLException {
        // AND binds tighter than OR in SQL, so the three resource-key alternatives
        // MUST be parenthesised as one group: without the parentheses the fence_state
        // filter applies only to the drop: branch and RELEASED brk/brk-reconcile
        // fences would wrongly block logical deletion forever.
        String sql = "SELECT COUNT(*) FROM operation_fences f WHERE f.fence_state IN ('ACTIVE','COMMITTED_AWAITING_ANCHOR')"
                + " AND (f.resource_key IN ("
                + " SELECT 'drop:' || placement_id || ':' || placement_gen FROM ("
                + "   SELECT placement_id, placement_gen FROM placed_blocks WHERE block_def_id = ?"
                + "   UNION SELECT placement_id, placement_gen FROM drop_ledger WHERE block_def_id = ?"
                + "   UNION SELECT placement_id, placement_gen FROM break_script_audit WHERE block_def_id = ?"
                + "   UNION SELECT placement_id, placement_gen FROM active_redstone_pulses WHERE block_def_id = ?)"
                + " UNION SELECT 'x' WHERE 0)"
                + " OR f.resource_key IN ("
                + " SELECT 'brk:' || placement_id || ':' || placement_gen FROM ("
                + "   SELECT placement_id, placement_gen FROM placed_blocks WHERE block_def_id = ?"
                + "   UNION SELECT placement_id, placement_gen FROM drop_ledger WHERE block_def_id = ?"
                + "   UNION SELECT placement_id, placement_gen FROM break_script_audit WHERE block_def_id = ?"
                + "   UNION SELECT placement_id, placement_gen FROM active_redstone_pulses WHERE block_def_id = ?)"
                + " UNION SELECT 'x' WHERE 0)"
                + " OR f.resource_key IN ("
                + " SELECT 'brk-reconcile:' || placement_id || ':' || placement_gen FROM ("
                + "   SELECT placement_id, placement_gen FROM placed_blocks WHERE block_def_id = ?"
                + "   UNION SELECT placement_id, placement_gen FROM drop_ledger WHERE block_def_id = ?"
                + "   UNION SELECT placement_id, placement_gen FROM break_script_audit WHERE block_def_id = ?"
                + "   UNION SELECT placement_id, placement_gen FROM active_redstone_pulses WHERE block_def_id = ?)"
                + " UNION SELECT 'x' WHERE 0))";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 1; i <= 12; i++) {
                ps.setString(i, blockDefId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static Long queryRevision(Connection connection, String blockDefId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT revision FROM block_defs WHERE block_def_id = ?")) {
            ps.setString(1, blockDefId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    // ----------------------------------------------------------------- utils

    private static Fence mapRow(ResultSet rs) throws SQLException {
        return new Fence(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getLong(9));
    }

    private static List<Fence> listFences(Connection connection, String sql, String... params)
            throws SQLException {
        List<Fence> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setString(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(mapRow(rs));
                }
            }
        }
        return out;
    }

    private static long count(Connection connection, String sql, String... params) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setString(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
