package dev.fugu.blocks.model;

/**
 * Gateway real-disk probe outcome (B-233b design 2.2.2, exactly four values).
 *
 * <p>{@link #UNREADABLE_UNKNOWN} is the class-0 head stop: it confirms nothing (no
 * success, no non-payment, no quarantine completion, no capacity release) and must
 * never be papered over with a previous value. {@link #ABSENT_PROVED} is the only
 * legitimate precondition for a brand-new PUT, and {@link #PRESENT_VERIFIED} is
 * required before shared-asset reuse and before charging.
 */
public enum GatewayDiskProbeState {
    /** Canonical path proved absent by direct NOFOLLOW_LINKS traversal (not created or deleted). */
    ABSENT_PROVED,
    /** Real file read and fully verified (bytes, SHA-256, PNG dimensions, draft meta when present). */
    PRESENT_VERIFIED,
    /** File exists but size/PNG/SHA/meta mismatch, or symlink/junction or similar abnormality. */
    PRESENT_CORRUPT_OR_MISMATCH,
    /** I/O error, permission denied, root missing, or otherwise unverifiable: class-0 head stop. */
    UNREADABLE_UNKNOWN;

    public boolean isAbsentProved() {
        return this == ABSENT_PROVED;
    }

    public boolean isPresentVerified() {
        return this == PRESENT_VERIFIED;
    }

    /** Class-0 head stop semantics: trigger halt, confirm nothing, reuse no previous value. */
    public boolean requiresClass0Halt() {
        return this == UNREADABLE_UNKNOWN;
    }

    /** Only ABSENT_PROVED may start a first-time PUT precondition. */
    public boolean allowsNewPutPrecondition() {
        return isAbsentProved();
    }

    /** Only PRESENT_VERIFIED may support shared reuse or pre-charge verification. */
    public boolean allowsReuseOrChargeVerification() {
        return isPresentVerified();
    }
}
