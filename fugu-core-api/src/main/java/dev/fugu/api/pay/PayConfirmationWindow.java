package dev.fugu.api.pay;

/**
 * Side-effect-free time window for the B-136 player payment flow.
 *
 * <p>After {@code /pay} is issued the sender must wait 3,000 ms and then press the final
 * confirmation button themselves. Money is never sent automatically when the window elapses; this
 * type only reports whether confirmation may be pressed at a given clock reading. It performs no
 * transfer, database access, or state mutation.
 *
 * <p>The window is immutable and is defined solely by {@link #requestedAtEpochMillis()}. Its
 * {@link #readyAtEpochMillis()} is always {@code requestedAtEpochMillis() + 3000}, computed
 * without wraparound. Because {@code readyAtEpochMillis()} is derived, it is impossible to
 * construct a window whose confirmation becomes available sooner or later than 3,000 ms.
 */
public record PayConfirmationWindow(long requestedAtEpochMillis) {

    /** Delay between request creation and the moment confirmation becomes allowed. */
    public static final long CONFIRMATION_DELAY_MILLIS = 3_000L;

    public PayConfirmationWindow {
        if (requestedAtEpochMillis < 0L) {
            throw new IllegalArgumentException(
                    "requestedAtEpochMillis must be >= 0, got " + requestedAtEpochMillis);
        }
    }

    /** Creates a window from its request time. */
    public static PayConfirmationWindow of(long requestedAtEpochMillis) {
        return new PayConfirmationWindow(requestedAtEpochMillis);
    }

    /** The moment confirmation becomes allowed: {@code requestedAtEpochMillis + 3000}. */
    public long readyAtEpochMillis() {
        long result = requestedAtEpochMillis + CONFIRMATION_DELAY_MILLIS;
        // Both operands are non-negative, so wraparound shows up as a smaller result.
        return (result < requestedAtEpochMillis) ? Long.MAX_VALUE : result;
    }

    /** Returns {@code true} when {@code nowEpochMillis >= readyAtEpochMillis()}. */
    public boolean canConfirm(long nowEpochMillis) {
        return nowEpochMillis >= readyAtEpochMillis();
    }

    /** Milliseconds still to wait; never negative. */
    public long remainingMillis(long nowEpochMillis) {
        long readyAt = readyAtEpochMillis();
        if (nowEpochMillis >= readyAt) {
            return 0L;
        }
        try {
            long diff = Math.subtractExact(readyAt, nowEpochMillis);
            return (diff < 0L) ? 0L : diff;
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }
}
