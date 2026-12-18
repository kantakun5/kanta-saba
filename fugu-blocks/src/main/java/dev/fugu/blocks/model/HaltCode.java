package dev.fugu.blocks.model;

/**
 * Startup classification halt codes (B-233b design 2.2.1 decision tree, Step 0 to
 * Step 5 plus the maintenance-only restore precondition).
 *
 * <p>Declaration order is the fixed evaluation priority: Step 0, then 1a, then 1b,
 * then 2a/2b, then 2c (same code as 1a), then Step 3, then 4a, then the mutually
 * exclusive 4b/4c split, then the single normal {@link #NORMAL_START}. Gate codes are
 * the inner {@code FuguBlocks.onEnable} gate and the outer pre-start supervisor gate
 * from design 1.2; the restore-only code carries neither (it is not a startup gate).
 */
public enum HaltCode {
    NORMAL_START("NORMAL_START", "Step 5", null, null),
    DB_OR_PRAGMA_UNREADABLE(
            "HALT-DB-OR-PRAGMA-UNREADABLE", "Step 0",
            "GATE_INNER_ANCHOR_STATE_3", "GATE_OUTER_ANCHOR_STATE_3"),
    WAL_CORRUPT_OR_MIRROR_MISMATCH(
            "HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH", "Step 1a/2c",
            "GATE_INNER_ANCHOR_STATE_3", "GATE_OUTER_ANCHOR_STATE_3"),
    LOCAL_DB_DIGEST_MISMATCH(
            "HALT-LOCAL-DB-DIGEST-MISMATCH", "Step 1b",
            "GATE_INNER_ANCHOR_STATE_3", "GATE_OUTER_ANCHOR_STATE_3"),
    LOCAL_AHEAD(
            "HALT-LOCAL-AHEAD", "Step 2a",
            "GATE_INNER_ANCHOR_STATE_3", "GATE_OUTER_ANCHOR_STATE_3"),
    EXTERNAL_AHEAD(
            "HALT-EXTERNAL-AHEAD", "Step 2b",
            "GATE_INNER_ANCHOR_STATE_3", "GATE_OUTER_ANCHOR_STATE_3"),
    RESIDUAL_UNFINISHED(
            "HALT-RESIDUAL-UNFINISHED", "Step 3",
            "GATE_INNER_HALT_RESIDUAL", "GATE_OUTER_HALT_RESIDUAL"),
    INDEPENDENT_SOURCE_UNAVAILABLE(
            "HALT-INDEPENDENT-SOURCE-UNAVAILABLE", "Step 4a",
            "GATE_INNER_ANCHOR_STATE_3", "GATE_OUTER_INDEPENDENT_SOURCE_UNAVAILABLE"),
    PREMATURE_EXTERNAL_ADVANCE(
            "HALT-PREMATURE-EXTERNAL-ADVANCE", "Step 4b",
            "GATE_INNER_ANCHOR_STATE_3", "GATE_OUTER_EXTERNAL_MISMATCH"),
    OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED(
            "HALT-OFFLINE-EXPIRED-DRAFT-SWEEP-REQUIRED", "Step 4c",
            "GATE_INNER_ANCHOR_STATE_3", "GATE_OUTER_OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED"),
    RESTORE_PRECONDITION_UNMET(
            "HALT-RESTORE-PRECONDITION-UNMET", "restore-only", null, null);

    private final String haltCode;
    private final String step;
    private final String innerGateCode;
    private final String outerGateCode;

    HaltCode(String haltCode, String step, String innerGateCode, String outerGateCode) {
        this.haltCode = haltCode;
        this.step = step;
        this.innerGateCode = innerGateCode;
        this.outerGateCode = outerGateCode;
    }

    /** The exact {@code primaryHaltCode} string used in reports. */
    public String haltCode() {
        return haltCode;
    }

    public String step() {
        return step;
    }

    /** Inner gate code, or null for NORMAL_START and the restore-only code. */
    public String innerGateCode() {
        return innerGateCode;
    }

    /** Outer supervisor gate code, or null for NORMAL_START and the restore-only code. */
    public String outerGateCode() {
        return outerGateCode;
    }

    public boolean isNormalStart() {
        return this == NORMAL_START;
    }

    public boolean isHalt() {
        return !isNormalStart();
    }

    /** Fixed-priority rank: lower evaluates earlier (Step 0 first, restore-only last). */
    public int priority() {
        return ordinal();
    }

    public static HaltCode fromHaltCode(String haltCode) {
        if (haltCode == null) {
            throw new IllegalArgumentException("haltCode must not be null");
        }
        for (HaltCode code : values()) {
            if (code.haltCode.equals(haltCode)) {
                return code;
            }
        }
        throw new IllegalArgumentException("unknown halt code: " + haltCode);
    }
}
