package dev.fugu.core.pay;

import java.util.Objects;
import java.util.UUID;

/**
 * One row of V15 {@code pay_intent}. The currency id is fixed when the intent is created and is
 * never replaced later: confirmation and unknown-result inquiry use this value, not the current
 * config. {@link #operationKey()} is the only place the Core idempotency key is built.
 */
public record PayIntent(
        UUID intentId,
        String idempotencyKey,
        UUID from,
        UUID to,
        long amountMinor,
        String currencyId,
        String reason,
        PayIntentState state,
        long createdUtc,
        long executeAfterUtc,
        Long confirmedUtc,
        long updatedUtc,
        String operationId,
        String lastError) {

    public PayIntent {
        Objects.requireNonNull(intentId, "intentId");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(currencyId, "currencyId");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(state, "state");
        if (from.equals(to)) {
            throw new IllegalArgumentException("pay intent cannot target the sender");
        }
        if (amountMinor < 1L) {
            throw new IllegalArgumentException("amountMinor must be positive");
        }
        if (createdUtc < 1L || executeAfterUtc < 1L || updatedUtc < 1L) {
            throw new IllegalArgumentException("timestamps must be positive");
        }
    }

    /** Canonical Core idempotency key: {@code player-pay-<intentId>}. */
    public String operationKey() {
        return "player-pay-" + intentId;
    }

    public boolean inFlight() {
        return state.isInFlight();
    }

    public boolean cancellable() {
        return state.isCancellable();
    }
}
