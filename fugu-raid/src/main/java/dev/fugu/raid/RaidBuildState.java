package dev.fugu.raid;

/** Lifecycle states of asynchronous raid generation and placement. */
public enum RaidBuildState {
    IDLE,
    SYNTHESIZING,
    PLACING,
    READY,
    FAILED
}
