package dev.fugu.tv.config;

/**
 * Single-winner shutdown CAS states. Transitions are ONLY via compareAndSet:
 * NONE -> COMMITTING_CLEAN -> CLEAN_DRAIN / DRAIN_FAILED_WINNER,
 * or NONE -> EMERGENCY_DISABLE. Unconditional set() is forbidden.
 */
public enum ShutdownWinner {
    NONE,
    COMMITTING_CLEAN,
    CLEAN_DRAIN,
    DRAIN_FAILED_WINNER,
    EMERGENCY_DISABLE;

    public boolean isTerminal() {
        return this == CLEAN_DRAIN || this == DRAIN_FAILED_WINNER || this == EMERGENCY_DISABLE;
    }
}
