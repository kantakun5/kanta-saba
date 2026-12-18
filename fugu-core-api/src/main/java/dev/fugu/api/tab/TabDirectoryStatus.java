package dev.fugu.api.tab;

/** Outcome of an offline directory lookup or name resolution. */
public enum TabDirectoryStatus {
    /** Exactly one player was resolved. */
    OK,
    /** More than one player matched. Never pick one automatically. */
    AMBIGUOUS,
    /** No registered player matched. Do not guess an account. */
    NOT_FOUND,
    /** The directory is missing or failed. Search and payment must stop. */
    UNAVAILABLE
}
