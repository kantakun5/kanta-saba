package dev.fugu.paper.pay;

import dev.fugu.core.pay.PayIntent;
import java.util.Objects;

/**
 * Result of one Pay step. {@code intent} is null only when no intent could be read (for example an
 * unknown id). {@code remainingMillis} is used by the 3-second message and is 0 otherwise.
 */
public record PayResult(
        PayResultCode code, PayIntent intent, long remainingMillis, String errorCode) {

    public PayResult {
        Objects.requireNonNull(code, "code");
    }

    public static PayResult of(PayResultCode code, PayIntent intent) {
        return new PayResult(code, intent, 0L, intent == null ? null : intent.lastError());
    }

    public static PayResult of(PayResultCode code, PayIntent intent, String errorCode) {
        return new PayResult(code, intent, 0L, errorCode);
    }

    public static PayResult early(PayIntent intent, long remainingMillis) {
        return new PayResult(PayResultCode.REJECTED_TOO_EARLY, intent, remainingMillis, null);
    }

    public static PayResult rejected(PayResultCode code) {
        return new PayResult(code, null, 0L, null);
    }

    public static PayResult rejected(PayResultCode code, PayIntent intent) {
        return new PayResult(code, intent, 0L, null);
    }

    public boolean ok() {
        return !code.rejected();
    }
}
