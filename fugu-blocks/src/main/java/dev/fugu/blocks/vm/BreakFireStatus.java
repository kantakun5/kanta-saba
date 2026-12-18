package dev.fugu.blocks.vm;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The eight {@code break_script_audit.fire_status} states (design 2.2 table 16, R03/R04).
 * Wire/storage names are the exact enum names.
 *
 * <p>Terminal <em>labels</em> ({@link #isTerminalLabel()}) can never be rewritten.
 * {@code UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY} is a terminal label for the firing
 * itself (never replayed, never claimed "not fired") but is explicitly <strong>not</strong>
 * a terminal for asset/definition protection: it keeps {@code OP_SHORT_TERM='ACTIVE'},
 * blocks logical deletion (condition 5 of design 3.4) and is excluded from step-7
 * release ({@link #isStep7ReleaseEligible()}).
 */
public enum BreakFireStatus {
    NOT_ELIGIBLE_PRE_BOUNDARY,
    PENDING,
    BOUNDARY_RESERVED,
    DENIED_POST_BOUNDARY,
    EXECUTING,
    FIRED,
    ABORTED_NO_REPLAY_PRE_EXEC,
    UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY;

    // Unified with world/BreakBoundaryTransitions (P-2 #1/#5): BOUNDARY_RESERVED may reach
    // UNKNOWN_PARTIAL only via EXECUTING (the designed path). EXECUTING -> DENIED_POST_BOUNDARY
    // is deliberately absent from this unconditional table: only the executed-aware overload
    // below permits it, and only for a zero-effect denial (executedActions == 0), so a VM
    // DENIED / tick-budget / all-denied outcome with effects applied can never be mislabelled
    // as a denial at the persistence layer.
    private static final Map<BreakFireStatus, Set<BreakFireStatus>> ALLOWED_TRANSITIONS = Map.ofEntries(
            Map.entry(NOT_ELIGIBLE_PRE_BOUNDARY, Set.of()),
            Map.entry(PENDING, EnumSet.of(BOUNDARY_RESERVED, ABORTED_NO_REPLAY_PRE_EXEC)),
            Map.entry(BOUNDARY_RESERVED, EnumSet.of(EXECUTING, DENIED_POST_BOUNDARY,
                    ABORTED_NO_REPLAY_PRE_EXEC)),
            Map.entry(DENIED_POST_BOUNDARY, Set.of()),
            Map.entry(EXECUTING, EnumSet.of(FIRED,
                    UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY)),
            Map.entry(FIRED, Set.of()),
            Map.entry(ABORTED_NO_REPLAY_PRE_EXEC, Set.of()),
            Map.entry(UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY, Set.of()));

    /** Single-writer monotonic transition table enforcement (design R03). */
    public boolean canTransitionTo(BreakFireStatus next) {
        return next != null && ALLOWED_TRANSITIONS.get(this).contains(next);
    }

    /**
     * Executed-aware variant: {@code EXECUTING -> DENIED_POST_BOUNDARY} is permitted only
     * when the VM applied zero effects ({@code executedActions == 0}); any partial effect
     * must close as {@code UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY}, never as a denial.
     */
    public boolean canTransitionTo(BreakFireStatus next, int executedActions) {
        if (next == DENIED_POST_BOUNDARY && this == EXECUTING) {
            return executedActions == 0;
        }
        return canTransitionTo(next);
    }

    /** Reached a label that must never be rewritten (DDL/single-writer rule). */
    public boolean isTerminalLabel() {
        return switch (this) {
            case NOT_ELIGIBLE_PRE_BOUNDARY, DENIED_POST_BOUNDARY, FIRED,
                    ABORTED_NO_REPLAY_PRE_EXEC, UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY -> true;
            case PENDING, BOUNDARY_RESERVED, EXECUTING -> false;
        };
    }

    /**
     * True while the definition must survive: the four unresolved states of design 3.4
     * condition 5, including {@code UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY}.
     */
    public boolean blocksLogicalDelete() {
        return switch (this) {
            case PENDING, BOUNDARY_RESERVED, EXECUTING,
                    UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY -> true;
            case NOT_ELIGIBLE_PRE_BOUNDARY, DENIED_POST_BOUNDARY, FIRED,
                    ABORTED_NO_REPLAY_PRE_EXEC -> false;
        };
    }

    /** Step-7 memory-exclusion release applies only to normally closed FIRED/DENIED rows. */
    public boolean isStep7ReleaseEligible() {
        return this == FIRED || this == DENIED_POST_BOUNDARY;
    }

    /** DDL CHECK: every state except NOT_ELIGIBLE/PENDING carries a script boundary id. */
    public boolean requiresScriptBoundaryId() {
        return this != NOT_ELIGIBLE_PRE_BOUNDARY && this != PENDING;
    }

    /** DDL CHECK: BOUNDARY_RESERVED/EXECUTING/FIRED need actor + break token + OBSERVED drop. */
    public boolean requiresObservedDrop() {
        return this == BOUNDARY_RESERVED || this == EXECUTING || this == FIRED;
    }

    public static BreakFireStatus fromWireName(String name) {
        if (name == null) {
            throw new IllegalArgumentException("fire status must not be null");
        }
        for (BreakFireStatus s : values()) {
            if (s.name().equals(name)) {
                return s;
            }
        }
        throw new IllegalArgumentException("unknown break_script_audit fire_status: " + name);
    }
}
