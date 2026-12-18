package dev.fugu.blocks.model;

/**
 * The three contexts in which a {@link PlayerDatProbeState} is interpreted
 * (B-233b design 3.3, R01 generation-zero separation).
 */
public enum DatProbeContext {
    /** Startup (after Step 3), pre-operation image, or PREPARED/RESERVED non-exercise check (phase 1). */
    STARTUP_OR_PHASE1,
    /** Running post-save verification of the current SUBMITTED attempt (phase 2). */
    RUNNING_PHASE2_AFTER_SUBMIT,
    /** Step-3 residual observation at startup or any observation after HALTED: read-only facts only. */
    HALTED_OR_STEP3_OBSERVATION_ONLY
}
