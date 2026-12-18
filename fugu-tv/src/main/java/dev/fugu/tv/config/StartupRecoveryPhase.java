package dev.fugu.tv.config;

/** Startup recovery phases (5 states). Terminal phases: READY_NORMAL, READY_READONLY, FAILED_CLOSED. */
public enum StartupRecoveryPhase {
    BOOTING_LOCKED,
    RECOVERY_RECLASSIFYING,
    READY_NORMAL,
    READY_READONLY,
    FAILED_CLOSED;

    public boolean isTerminal() {
        return this == READY_NORMAL || this == READY_READONLY || this == FAILED_CLOSED;
    }

    public boolean isReady() {
        return this == READY_NORMAL || this == READY_READONLY;
    }
}
