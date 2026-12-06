package dev.fugu.paper.pay;

/** Stable outcome codes for {@code /pay}. Chat text lives in {@link PayText}. */
public enum PayResultCode {
    PENDING,
    AWAITING_CONFIRM,
    SENDING,
    CREATED,
    REUSED,
    COMMITTED,
    FAILED,
    UNKNOWN,
    CANCELLED,
    EXPIRED,

    REJECTED_SELF,
    REJECTED_AMOUNT,
    REJECTED_LIMIT,
    REJECTED_NOT_FOUND,
    REJECTED_AMBIGUOUS,
    REJECTED_DIRECTORY_UNAVAILABLE,
    REJECTED_TARGET_MISMATCH,
    REJECTED_IN_FLIGHT,
    REJECTED_NOT_OWNER,
    REJECTED_TOO_EARLY,
    REJECTED_STATE,
    REJECTED_UNAVAILABLE;

    public boolean rejected() {
        return name().startsWith("REJECTED_");
    }

    public boolean settled() {
        return this == COMMITTED || this == FAILED || this == UNKNOWN;
    }
}
