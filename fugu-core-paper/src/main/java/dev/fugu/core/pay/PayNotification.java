package dev.fugu.core.pay;

import java.util.Objects;
import java.util.UUID;

/**
 * One V15 {@code pay_notification} row. {@code kind} is {@code RECEIPT} for the recipient and
 * {@code SENDER_RESULT} for the sender when an outcome was recovered later (UNKNOWN inquiry).
 */
public record PayNotification(
        String notificationId,
        UUID intentId,
        Kind kind,
        UUID recipient,
        UUID from,
        long amountMinor,
        String currencyId,
        long createdUtc,
        Long deliveredUtc,
        String deliveryChannel) {

    public enum Kind {
        RECEIPT,
        SENDER_RESULT
    }

    public PayNotification {
        Objects.requireNonNull(notificationId, "notificationId");
        Objects.requireNonNull(intentId, "intentId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(recipient, "recipient");
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(currencyId, "currencyId");
        if (amountMinor < 1L) {
            throw new IllegalArgumentException("amountMinor must be positive");
        }
        if (createdUtc < 1L) {
            throw new IllegalArgumentException("createdUtc must be positive");
        }
    }

    public boolean delivered() {
        return deliveredUtc != null;
    }
}
