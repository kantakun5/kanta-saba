package dev.fugu.blocks.anchor;

/**
 * A single effect-launch permit (B-233b design 2.2.1): the permit is granted,
 * handed off, linearised, independently anchor-proved and post-commit delivered
 * as five strictly separate boundaries; conflating any two is forbidden.
 *
 * <p>Granting binds the current {@code haltEpoch}; after a halt bumps the
 * epoch every later check of this permit fails in O(1) without scanning any
 * permit registry. Lifecycle mutations happen only through
 * {@link RuntimeExecutionGate} (same package) under its short lock.
 */
public final class EffectLaunchPermit {

    /** How the effect leaves the short-lock check (design path kinds A/B1/B2). */
    public enum PathKind {
        /** Linearised inside the gate short lock; no real I/O under the lock. */
        LINEARIZABLE_LOCAL,
        /** Handed to an external executor after the short-lock check (B2). */
        EXTERNAL_HANDOFF
    }

    /** Permit lifecycle states (design 2.2.1 / 2.2.3 proof vocabulary). */
    public enum PermitState {
        ISSUED,
        HANDED_OFF_IN_FLIGHT,
        HANDED_OFF_LOCAL_EXEC,
        LINEARIZED_IN_CRITICAL_SECTION,
        CANCELLED_BEFORE_START,
        UNUSED_WITHDRAWN,
        SEALED_EXEC_UNKNOWN,
        SEALED_HANDED_OFF_UNKNOWN,
        ANCHOR_COMMIT_PROVED,
        RETIRED_PROVED,
        NOOP_CLOSED_PROVED
    }

    private final String permitId;
    private final String boundaryId;
    private final String stageKind;
    private final String effectKind;
    private final PathKind pathKind;
    private final String attemptId;
    private final long boundHaltEpoch;
    private final boolean drainTerminable;

    private volatile PermitState state = PermitState.ISSUED;
    private volatile boolean everHandedOff;
    private volatile boolean everHandedOffExternal;
    private volatile boolean everLinearized;
    private volatile long provedAnchorSeq = -1L;
    private volatile RuntimeExecutionGate.PermitOutcome retiredOutcome;

    EffectLaunchPermit(
            String permitId,
            String boundaryId,
            String stageKind,
            String effectKind,
            PathKind pathKind,
            String attemptId,
            long boundHaltEpoch,
            boolean drainTerminable) {
        this.permitId = requireNonBlank(permitId, "permitId");
        this.boundaryId = requireNonBlank(boundaryId, "boundaryId");
        this.stageKind = requireNonBlank(stageKind, "stageKind");
        this.effectKind = requireNonBlank(effectKind, "effectKind");
        if (pathKind == null) {
            throw new IllegalArgumentException("pathKind must not be null");
        }
        this.pathKind = pathKind;
        this.attemptId = requireNonBlank(attemptId, "attemptId");
        if (boundHaltEpoch < 0) {
            throw new IllegalArgumentException("boundHaltEpoch must be >= 0");
        }
        this.boundHaltEpoch = boundHaltEpoch;
        this.drainTerminable = drainTerminable;
    }

    private static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    public String permitId() {
        return permitId;
    }

    public String boundaryId() {
        return boundaryId;
    }

    public String stageKind() {
        return stageKind;
    }

    public String effectKind() {
        return effectKind;
    }

    public PathKind pathKind() {
        return pathKind;
    }

    public String attemptId() {
        return attemptId;
    }

    public long boundHaltEpoch() {
        return boundHaltEpoch;
    }

    /** True when this already-started boundary may terminate while DRAINING. */
    public boolean drainTerminable() {
        return drainTerminable;
    }

    public PermitState state() {
        return state;
    }

    public boolean everHandedOff() {
        return everHandedOff;
    }

    public boolean everHandedOffExternal() {
        return everHandedOffExternal;
    }

    public boolean everLinearized() {
        return everLinearized;
    }

    /** True once any real start (handoff or linearised section) has happened. */
    public boolean everStarted() {
        return everHandedOff || everLinearized;
    }

    /** Anchor sequence of ANCHOR_COMMIT_PROVED / RETIRED_PROVED, or -1. */
    public long provedAnchorSeq() {
        return provedAnchorSeq;
    }

    public RuntimeExecutionGate.PermitOutcome retiredOutcome() {
        return retiredOutcome;
    }

    public boolean isSealedUnknown() {
        return state == PermitState.SEALED_EXEC_UNKNOWN
                || state == PermitState.SEALED_HANDED_OFF_UNKNOWN;
    }

    public boolean isRetired() {
        return state == PermitState.RETIRED_PROVED || state == PermitState.NOOP_CLOSED_PROVED;
    }

    // Package-private lifecycle mutators: only RuntimeExecutionGate drives these,
    // always under its short O(1) lock and never while holding it across real I/O.

    void markHandedOffExternal() {
        everHandedOff = true;
        everHandedOffExternal = true;
        state = PermitState.HANDED_OFF_IN_FLIGHT;
    }

    void markHandedOffLocalExec() {
        everHandedOff = true;
        state = PermitState.HANDED_OFF_LOCAL_EXEC;
    }

    void markLinearized() {
        everLinearized = true;
        state = PermitState.LINEARIZED_IN_CRITICAL_SECTION;
    }

    void markCancelledBeforeStart() {
        state = PermitState.CANCELLED_BEFORE_START;
    }

    void markWithdrawnUnused() {
        state = PermitState.UNUSED_WITHDRAWN;
    }

    void markSealedUnknown() {
        state = everHandedOffExternal
                ? PermitState.SEALED_HANDED_OFF_UNKNOWN
                : PermitState.SEALED_EXEC_UNKNOWN;
    }

    void markAnchorCommitProved(long anchorSeq) {
        provedAnchorSeq = anchorSeq;
        state = PermitState.ANCHOR_COMMIT_PROVED;
    }

    void markRetiredCommitted(long anchorSeq, RuntimeExecutionGate.PermitOutcome outcome) {
        provedAnchorSeq = anchorSeq;
        retiredOutcome = outcome;
        state = PermitState.RETIRED_PROVED;
    }

    void markRetiredNoOp(long anchorSeq, RuntimeExecutionGate.PermitOutcome outcome) {
        provedAnchorSeq = anchorSeq;
        retiredOutcome = outcome;
        state = PermitState.NOOP_CLOSED_PROVED;
    }

    void markRetiredFailedPreHandoff(RuntimeExecutionGate.PermitOutcome outcome) {
        retiredOutcome = outcome;
        state = PermitState.CANCELLED_BEFORE_START;
    }

    void markRetiredSealedUnknown(RuntimeExecutionGate.PermitOutcome outcome) {
        retiredOutcome = outcome;
        markSealedUnknown();
    }
}
