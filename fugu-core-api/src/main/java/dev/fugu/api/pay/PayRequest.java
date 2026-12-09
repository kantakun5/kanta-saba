package dev.fugu.api.pay;

import java.util.Objects;
import java.util.UUID;

/**
 * Side-effect-free request value for a player-to-player payment.
 *
 * <p>This object only carries the validated request. It does not move money, touch a database, or
 * decide offline eligibility; those are the responsibilities of the Pay service and Core currency
 * layer. All four fields are required, a player cannot pay themselves, and the amount is bounded
 * to {@link #MAX_AMOUNT_MINOR} minor units.
 *
 * <h2>intentId contract</h2>
 * <p>One {@code intentId} is generated for exactly one user intent. It must never be regenerated
 * for retry, UNKNOWN-result inquiry, or recovery after restart. The idempotency key is always
 * {@code player-pay-<intentId>}; use {@link #operationKey()} instead of rebuilding that string.
 *
 * <p>This record's {@link #equals(Object)} includes {@code intentId}, so it must not be used to
 * decide whether a repeated screen click is the same request. The Pay side must look up the
 * existing intent in the store and reuse it when appropriate.
 *
 * <p>{@code amountMinor} is the fugu_coin amount in minor units. The currency id is fixed by the
 * store when the intent is created; this value object does not carry or change it. {@link
 * #MAX_AMOUNT_MINOR} is the business limit for one {@code /pay} request, separate from the
 * technical Core D-048 limits.
 */
public record PayRequest(
        UUID intentId, UUID senderId, UUID recipientId, long amountMinor) {

    /** 1,000,000 coins at scale 2, i.e. 100,000,000 minor units. */
    public static final long MAX_AMOUNT_MINOR = 100_000_000L;

    public PayRequest {
        Objects.requireNonNull(intentId, "intentId");
        Objects.requireNonNull(senderId, "senderId");
        Objects.requireNonNull(recipientId, "recipientId");
        if (senderId.equals(recipientId)) {
            throw new IllegalArgumentException("senderId and recipientId must differ");
        }
        if (amountMinor < 1L || amountMinor > MAX_AMOUNT_MINOR) {
            throw new IllegalArgumentException(
                    "amountMinor must be between 1 and " + MAX_AMOUNT_MINOR + ", got " + amountMinor);
        }
    }

    /**
     * Returns the canonical idempotency key for this request: {@code player-pay-<intentId>}.
     *
     * <p>Callers must use this method instead of concatenating the key themselves. This type still
     * does not perform the transfer or enforce the full idempotency check.
     */
    public String operationKey() {
        return "player-pay-" + intentId;
    }
}
