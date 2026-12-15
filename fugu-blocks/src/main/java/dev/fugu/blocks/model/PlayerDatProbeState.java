package dev.fugu.blocks.model;

/**
 * Player {@code .dat} probe outcome (B-233b design 3.3, exactly five values).
 *
 * <p>Only {@link #READABLE_CLEAN_NO_CUSTOM_MARKERS} can ever be a genesis
 * ({@code GENESIS_ABSENT}) candidate. {@link #FILE_ABSENT}, {@link #OWNER_MISMATCH} and
 * {@link #MULTIPLE_OR_CORRUPT_OR_UNREADABLE} are never genesis successes, and
 * {@link #READABLE_WITH_CUSTOM_MARKERS} at committed generation 0 is separated by
 * {@link PlayerDatProbeEvaluation} into its three design contexts instead of being
 * blanket-quarantined or blanket-accepted.
 */
public enum PlayerDatProbeState {
    /** Single readable canonical file, owner UUID matches, all five custom markers absent. */
    READABLE_CLEAN_NO_CUSTOM_MARKERS,
    /** Single readable canonical file, owner UUID matches, custom PDC markers present. */
    READABLE_WITH_CUSTOM_MARKERS,
    /** The {@code <uuid>.dat} file itself does not exist on disk. */
    FILE_ABSENT,
    /** Single readable file whose root UUID belongs to a different actor. */
    OWNER_MISMATCH,
    /** Multiple candidates, I/O failure, permission denied, GZIP/NBT corruption, budget or marker-format damage. */
    MULTIPLE_OR_CORRUPT_OR_UNREADABLE;

    /** True for the two states where a single canonical file was readable and owner-matched. */
    public boolean isReadableOwnerMatched() {
        return this == READABLE_CLEAN_NO_CUSTOM_MARKERS || this == READABLE_WITH_CUSTOM_MARKERS;
    }

    /** The only state eligible as a genesis candidate (still requires the lineage checks). */
    public boolean isGenesisCandidate() {
        return this == READABLE_CLEAN_NO_CUSTOM_MARKERS;
    }

    /** True when this state must never be counted as a genesis/no-effect success. */
    public boolean isNeverGenesisSuccess() {
        return !isGenesisCandidate();
    }
}
