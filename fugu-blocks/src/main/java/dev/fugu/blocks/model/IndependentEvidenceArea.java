package dev.fugu.blocks.model;

/**
 * The four independent evidence areas reconciled bidirectionally at startup
 * (B-233b design 2.2.2): Core SQLite, Gateway real disk, world regions, player data.
 * An unreadable area in any one of them is a class-0 head stop, never a partial confirm.
 */
public enum IndependentEvidenceArea {
    CORE,
    GATEWAY,
    WORLD,
    PLAYERS
}
