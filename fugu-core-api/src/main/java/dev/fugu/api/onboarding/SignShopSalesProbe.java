package dev.fugu.api.onboarding;

import java.util.UUID;

/**
 * Pure-Java probe for unread offline sign-shop sales (B-239).
 *
 * <p>{@link #hasUnreadOfflineSales(UUID)} is a peek: it reports whether the player has unread
 * offline trades without consuming them. {@link #consumeUnreadForDigest(UUID)} performs the
 * one-time consumption that the legacy join delivery would otherwise do, returning the number
 * of trades covered; callers must invoke it only after the digest link has actually been
 * presented, so a suppressed or undelivered digest never loses the unread flag.
 */
public interface SignShopSalesProbe {

    /** Whether this player has any unread offline sign-shop trades (peek, no consumption). */
    boolean hasUnreadOfflineSales(UUID playerId);

    /**
     * Consumes the unread offline trades for this player and returns how many trades they
     * covered ({@code 0} when there was nothing unread).
     */
    int consumeUnreadForDigest(UUID playerId);
}
