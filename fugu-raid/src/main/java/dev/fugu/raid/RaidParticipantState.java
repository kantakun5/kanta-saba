package dev.fugu.raid;

/** One-shot per-player settlement lifecycle states within a raid run. */
public enum RaidParticipantState {
    ACTIVE,
    SETTLING,
    EXTRACTED,
    DEAD,
    TIMED_OUT,
    LEFT,
    QUIT
}
