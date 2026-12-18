package dev.fugu.blocks.world;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Single-writer allowed-transition tables for the three-boundary break separation
 * (B-233b design 2.4 / R03): boundary 1 {@code WORLD_PHYSICAL} -> boundary 2 {@code DROP} ->
 * boundary 3 {@code BREAK_SCRIPT}. Once a terminal state is reached, any rewrite is rejected;
 * a later boundary may only start after the previous boundary's external anchor commit and
 * originating {@code (intent_id, placement_id, placement_gen)} have been reconciled by the
 * caller. {@code SKIP} + {@code NOT_ELIGIBLE_PRE_BOUNDARY} terminate completely at boundary 1.
 */
public final class BreakBoundaryTransitions {
    private BreakBoundaryTransitions() {}

    /** {@code drop_ledger.status} vocabulary (DDL table 15). */
    public enum DropStatus {
        SKIP,
        PENDING,
        SUBMITTED,
        OBSERVED,
        UNKNOWN;

        public boolean isTerminal() {
            return this == SKIP || this == OBSERVED || this == UNKNOWN;
        }

        public static DropStatus fromWireName(String name) {
            return DropStatus.valueOf(name);
        }
    }

    /** {@code break_script_audit.fire_status} vocabulary (DDL table 16, eight states). */
    public enum FireStatus {
        NOT_ELIGIBLE_PRE_BOUNDARY,
        PENDING,
        BOUNDARY_RESERVED,
        DENIED_POST_BOUNDARY,
        EXECUTING,
        FIRED,
        ABORTED_NO_REPLAY_PRE_EXEC,
        UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY;

        public boolean isTerminal() {
            return switch (this) {
                case NOT_ELIGIBLE_PRE_BOUNDARY, DENIED_POST_BOUNDARY, FIRED,
                        ABORTED_NO_REPLAY_PRE_EXEC, UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY -> true;
                case PENDING, BOUNDARY_RESERVED, EXECUTING -> false;
            };
        }

        /** Complete termination at boundary 1: no boundary 2/3 may ever start. */
        public boolean isBoundary1Terminal() {
            return this == NOT_ELIGIBLE_PRE_BOUNDARY;
        }

        public static FireStatus fromWireName(String name) {
            return FireStatus.valueOf(name);
        }
    }

    private static final Map<DropStatus, Set<DropStatus>> DROP_ALLOWED =
            new EnumMap<>(DropStatus.class);
    private static final Map<FireStatus, Set<FireStatus>> FIRE_ALLOWED =
            new EnumMap<>(FireStatus.class);

    static {
        DROP_ALLOWED.put(DropStatus.PENDING, EnumSet.of(DropStatus.SUBMITTED));
        DROP_ALLOWED.put(DropStatus.SUBMITTED, EnumSet.of(DropStatus.OBSERVED, DropStatus.UNKNOWN));
        // SKIP / OBSERVED / UNKNOWN are terminal: no outgoing transitions (incl. self-rewrites).

        FIRE_ALLOWED.put(FireStatus.PENDING,
                EnumSet.of(FireStatus.BOUNDARY_RESERVED, FireStatus.ABORTED_NO_REPLAY_PRE_EXEC));
        // Unified with vm/BreakFireStatus (P-2 #1/#5): BOUNDARY_RESERVED -> UNKNOWN_PARTIAL
        // is intentionally absent here — that label is reachable only via EXECUTING.
        // EXECUTING -> DENIED_POST_BOUNDARY is likewise absent from this unconditional
        // table: only the executed-aware overload permits it, only when executed == 0.
        FIRE_ALLOWED.put(FireStatus.BOUNDARY_RESERVED,
                EnumSet.of(FireStatus.DENIED_POST_BOUNDARY, FireStatus.EXECUTING,
                        FireStatus.ABORTED_NO_REPLAY_PRE_EXEC));
        FIRE_ALLOWED.put(FireStatus.EXECUTING,
                EnumSet.of(FireStatus.FIRED,
                        FireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY));
        // All other states are terminal: no outgoing transitions.
    }

    public static boolean canTransitionDrop(DropStatus from, DropStatus to) {
        if (from == null || to == null || from == to) {
            return false;
        }
        return DROP_ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }

    public static boolean canTransitionFire(FireStatus from, FireStatus to) {
        if (from == null || to == null || from == to) {
            return false;
        }
        return FIRE_ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }

    /**
     * Executed-aware variant (mirrors {@code BreakFireStatus.canTransitionTo(next, executed)}):
     * {@code EXECUTING -> DENIED_POST_BOUNDARY} only for a zero-effect denial.
     */
    public static boolean canTransitionFire(FireStatus from, FireStatus to, int executedActions) {
        if (from == FireStatus.EXECUTING && to == FireStatus.DENIED_POST_BOUNDARY) {
            return executedActions == 0;
        }
        return canTransitionFire(from, to);
    }

    /** Throws unless the single writer permits this exact transition (terminal states never rewrite). */
    public static void assertDropTransition(DropStatus from, DropStatus to) {
        if (!canTransitionDrop(from, to)) {
            throw new IllegalStateException(
                    "drop_ledger transition not permitted (terminal/single-writer): " + from + " -> " + to);
        }
    }

    public static void assertFireTransition(FireStatus from, FireStatus to) {
        if (!canTransitionFire(from, to)) {
            throw new IllegalStateException(
                    "break_script_audit transition not permitted (terminal/single-writer): "
                            + from + " -> " + to);
        }
    }

    /** Executed-aware assert: EXECUTING -> DENIED_POST_BOUNDARY requires executedActions == 0. */
    public static void assertFireTransition(FireStatus from, FireStatus to, int executedActions) {
        if (!canTransitionFire(from, to, executedActions)) {
            throw new IllegalStateException(
                    "break_script_audit transition not permitted (terminal/single-writer): "
                            + from + " -> " + to + " executedActions=" + executedActions);
        }
    }

    /** Boundary 2 may start only from the boundary-1 {@code PENDING} drop state. */
    public static boolean canStartBoundary2(DropStatus dropStatus) {
        return dropStatus == DropStatus.PENDING;
    }

    /** Boundary 3 (normal VM entry) may start only from {@code PENDING} with drop {@code OBSERVED}. */
    public static boolean canStartBoundary3Normal(FireStatus fireStatus, DropStatus dropStatus) {
        return fireStatus == FireStatus.PENDING && dropStatus == DropStatus.OBSERVED;
    }

    /** Reconciler entry 2 may start only from {@code PENDING} with drop {@code UNKNOWN}. */
    public static boolean canStartReconcilerEntry2(FireStatus fireStatus, DropStatus dropStatus) {
        return fireStatus == FireStatus.PENDING && dropStatus == DropStatus.UNKNOWN;
    }
}
