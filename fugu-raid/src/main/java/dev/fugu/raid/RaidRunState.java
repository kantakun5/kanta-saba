package dev.fugu.raid;

/** Lifecycle states of a B-130 P4 raid run session. */
public enum RaidRunState {
    IDLE,
    STARTING,
    ACTIVE,
    FINISHING,
    ENDED
}
