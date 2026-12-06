package dev.fugu.core.pay;

/**
 * B-136 pay intent states. {@link #PENDING} and {@link #AWAITING_CONFIRM} are the only states a
 * sender may cancel; {@link #SENDING} and {@link #UNKNOWN} hold the per-sender lock and are settled
 * only by reading the existing Core operation with the same idempotency key.
 */
public enum PayIntentState {
    PENDING,
    AWAITING_CONFIRM,
    SENDING,
    COMMITTED,
    FAILED,
    UNKNOWN,
    EXPIRED,
    CANCELLED;

    /** True while a new {@code /pay} from the same sender must be refused. */
    public boolean isInFlight() {
        return this == PENDING || this == AWAITING_CONFIRM || this == SENDING || this == UNKNOWN;
    }

    /** True while the sender may still cancel the intent. */
    public boolean isCancellable() {
        return this == PENDING || this == AWAITING_CONFIRM;
    }

    /** True when the transfer may have reached Core and must not be sent again. */
    public boolean needsInquiry() {
        return this == SENDING || this == UNKNOWN;
    }
}
