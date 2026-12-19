package dev.fugu.api.actionbar;

import java.util.Objects;

/**
 * Server-accepted arbitration state for one connection (B-272).
 *
 * <p>This describes what the server accepted most recently; it never claims the client screen
 * currently shows (or stopped showing) the text. {@link State#ACTIVE} carries the normalized
 * owner display name, the human-readable lease ID and the remaining lease time in milliseconds
 * (from the arbiter's monotonic clock). {@link #none()} means arbitration holds no lease;
 * {@link #unavailable()} means the state cannot be confirmed (unknown send outcome, stale
 * enable generation, off-main-thread query, or a shut-down arbiter).
 */
public record ActionBarStatus(State state, String owner, String leaseId, long remainingMs) {
    public enum State {
        ACTIVE,
        NONE,
        UNAVAILABLE
    }

    public ActionBarStatus {
        Objects.requireNonNull(state, "state");
        if (state == State.ACTIVE) {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(leaseId, "leaseId");
            remainingMs = Math.max(0L, remainingMs);
        }
    }

    public static ActionBarStatus active(String owner, String leaseId, long remainingMs) {
        return new ActionBarStatus(State.ACTIVE, owner, leaseId, remainingMs);
    }

    public static ActionBarStatus none() {
        return new ActionBarStatus(State.NONE, null, null, 0L);
    }

    public static ActionBarStatus unavailable() {
        return new ActionBarStatus(State.UNAVAILABLE, null, null, 0L);
    }

    public boolean isActive() {
        return state == State.ACTIVE;
    }
}
