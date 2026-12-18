package dev.fugu.blocks.vm;

import dev.fugu.blocks.db.ShortFenceGate;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/**
 * Persistence port for the ON_BREAK boundary-3 ledger
 * ({@code break_script_audit} + related fence/checkpoint reads), implemented by
 * {@link JdbcBreakScriptAuditRepository} directly over {@code BlocksDatabase}
 * connections and {@link ShortFenceGate}.
 *
 * <p>Connection-based methods run inside the caller's single-writer transaction;
 * the coordinator owns transaction boundaries. State transitions are CAS updates
 * checked against the {@link BreakFireStatus} table <em>and</em> the frozen DDL
 * CHECKs (boundary id presence, OBSERVED-drop requirement). Terminal labels are
 * never rewritten.
 */
public interface VmAuditRepository {

    /** One {@code integrity_checkpoints} row relevant to a BREAK_SCRIPT boundary. */
    record CheckpointRef(String boundaryId, int boundaryStepSeq, String boundaryPhase) {}

    Optional<BreakScriptAuditRecord> find(Connection connection, String placementId, long placementGen)
            throws SQLException;

    /** Boundary-1 initial insert: only PENDING / NOT_ELIGIBLE_PRE_BOUNDARY with no boundary id. */
    void insertInitial(Connection connection, BreakScriptAuditRecord record) throws SQLException;

    /**
     * CAS transition {@code expected -> target} for one placement. When {@code target}
     * requires a boundary id and the row does not carry one yet (PENDING entries), the
     * supplied {@code scriptBoundaryId} is stamped atomically; afterwards a non-null
     * supplied id must equal the stored id. {@code BOUNDARY_RESERVED} also stamps
     * {@code drop_status_snapshot='OBSERVED'} (the coordinator proved the boundary-2
     * OBSERVED anchor before reserving, design 4.3).
     *
     * <p>{@code executedActions} is enforced here in the persistence layer:
     * {@code EXECUTING -> DENIED_POST_BOUNDARY} is rejected unless it is exactly 0
     * (via {@link BreakFireStatus#canTransitionTo(BreakFireStatus, int)}), so no
     * caller can relabel a partial execution as a denial through the CAS.
     */
    BreakScriptAuditRecord transitionCas(
            Connection connection, String placementId, long placementGen,
            BreakFireStatus expected, BreakFireStatus target,
            String scriptBoundaryId, String reasonCode, int executedActions, long updatedEpochMs)
            throws SQLException;

    Optional<String> findDropStatus(Connection connection, String placementId, long placementGen)
            throws SQLException;

    /** Unresolved (delete-blocking) break audits for one definition (design 3.4 condition 5). */
    long countUnresolvedForDef(Connection connection, String blockDefId) throws SQLException;

    /**
     * All BREAK_SCRIPT checkpoint rows whose boundary id belongs to this placement
     * ({@code brk:}/{@code brk-vm:}/{@code brk-close:}/{@code brk-maint-close:} prefixes),
     * oldest first. Used for the old-PRE pre-inspection of entries 2/3.
     */
    List<CheckpointRef> listCheckpointsForPlacement(
            Connection connection, String placementId, long placementGen) throws SQLException;

    /** Fences (any state) on the three placement resources drop/brk/brk-reconcile. */
    List<ShortFenceGate.Fence> listPlacementFences(
            Connection connection, String placementId, long placementGen) throws SQLException;

    /** Delegates to {@link ShortFenceGate#checkLogicalDeleteSixConditions}. */
    ShortFenceGate.LogicalDeleteCheck logicalDeleteCheck(
            Connection connection, String blockDefId, String deleteOpId,
            String boundaryId, Long expectedRevision) throws SQLException;
}
