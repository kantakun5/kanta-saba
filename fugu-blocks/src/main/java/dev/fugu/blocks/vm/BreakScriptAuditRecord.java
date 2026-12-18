package dev.fugu.blocks.vm;

import java.util.Objects;

/**
 * One frozen {@code break_script_audit} row (design 2.2 table 16): the boundary-1
 * pre-break evidence (previous placement, coordinates, actor, break token) that the
 * post-break independent boundary-3 authorization re-validates against.
 *
 * <p>{@code actorUuid}/{@code breakTokenJson} are nullable (absent for unmanned breaks,
 * which boundary 1 closes as {@code NOT_ELIGIBLE_PRE_BOUNDARY}); {@code scriptBoundaryId}
 * is {@code null} exactly for {@code NOT_ELIGIBLE_PRE_BOUNDARY}/{@code PENDING}.
 */
public record BreakScriptAuditRecord(
        String intentId,
        String scriptBoundaryId,
        String placementId,
        long placementGen,
        String blockDefId,
        long prevDefRevision,
        String prevCellState,
        String oldWorldUuid,
        int oldX,
        int oldY,
        int oldZ,
        String actorUuid,
        String breakTokenJson,
        String dropStatusSnapshot,
        BreakFireStatus fireStatus,
        String reasonCode,
        long updatedEpochMs) {

    public BreakScriptAuditRecord {
        Objects.requireNonNull(intentId, "intentId");
        Objects.requireNonNull(placementId, "placementId");
        Objects.requireNonNull(blockDefId, "blockDefId");
        Objects.requireNonNull(prevCellState, "prevCellState");
        Objects.requireNonNull(oldWorldUuid, "oldWorldUuid");
        Objects.requireNonNull(dropStatusSnapshot, "dropStatusSnapshot");
        Objects.requireNonNull(fireStatus, "fireStatus");
        Objects.requireNonNull(reasonCode, "reasonCode");
        if (placementGen < 1) {
            throw new IllegalArgumentException("placementGen must be >= 1");
        }
        if (prevDefRevision < 1) {
            throw new IllegalArgumentException("prevDefRevision must be >= 1");
        }
        if (reasonCode.isBlank()) {
            throw new IllegalArgumentException("reasonCode must not be blank");
        }
    }

    /** Resource key of the normal boundary-3 fence. */
    public String breakResourceKey() {
        return "brk:" + placementId + ":" + placementGen;
    }

    /** Resource key of the case-A reconciliation fence (never the normal brk fence). */
    public String reconcileResourceKey() {
        return "brk-reconcile:" + placementId + ":" + placementGen;
    }

    /** Resource key of the boundary-2 drop fence (preserved, never seized, by case A). */
    public String dropResourceKey() {
        return "drop:" + placementId + ":" + placementGen;
    }

    public boolean hasBreakToken() {
        return breakTokenJson != null && !breakTokenJson.isBlank();
    }
}
