package dev.fugu.blocks.model;

/**
 * Durable boundary phases (B-233b design DDL {@code integrity_checkpoints.boundary_phase}).
 * Wire/storage names are the exact enum names.
 */
public enum BoundaryPhase {
    INIT_EMPTY,
    PRE_BOUNDARY,
    INTERMEDIATE_UPDATE,
    COMMITTED_BOUNDARY,
    LOCAL_COMMIT,
    RESTORE_SEAL;

    public String wireName() {
        return name();
    }

    public static BoundaryPhase fromWireName(String name) {
        if (name == null) {
            throw new IllegalArgumentException("boundary phase must not be null");
        }
        for (BoundaryPhase phase : values()) {
            if (phase.name().equals(name)) {
                return phase;
            }
        }
        throw new IllegalArgumentException("unknown boundary phase: " + name);
    }

    /** Two-phase boundaries (all except INIT_EMPTY / LOCAL_COMMIT / RESTORE_SEAL). */
    public boolean isTwoPhase() {
        return this == PRE_BOUNDARY || this == INTERMEDIATE_UPDATE || this == COMMITTED_BOUNDARY;
    }

    public boolean isLocalCommit() {
        return this == LOCAL_COMMIT;
    }
}
