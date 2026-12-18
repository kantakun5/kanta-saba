package dev.fugu.api.delivery;

import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import java.util.Objects;

/**
 * Short-lived, single-use claim reservation token (B-238 design §3.4.3).
 *
 * <p>Issued synchronously by Core before {@code DeliveryService.startClaimAsync}. The token binds
 * the player, entitlement, connection epoch, and core control epoch. It is <em>not</em> a delivery
 * proof: it carries no claim-attempt id and no saved-data evidence. TTL is 60 seconds; terminal
 * completion or cancellation of the attempt, or any {@code coreControlEpoch} change, finally
 * revokes it, and a cancelled reservation can never be reused.
 */
public record ClaimReservationToken(
        String tokenId,
        PlayerId playerId,
        EntitlementId entitlementId,
        long connectionEpoch,
        long coreControlEpoch,
        long expiresAtMs,
        String sealHex) {

    public ClaimReservationToken {
        tokenId = requireText(tokenId, "tokenId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(entitlementId, "entitlementId");
        if (connectionEpoch < 0L) {
            throw new IllegalArgumentException("connectionEpoch must be >= 0");
        }
        if (coreControlEpoch < 0L) {
            throw new IllegalArgumentException("coreControlEpoch must be >= 0");
        }
        if (expiresAtMs <= 0L) {
            throw new IllegalArgumentException("expiresAtMs must be positive");
        }
        sealHex = requireText(sealHex, "sealHex");
    }

    /** A reservation is valid while {@code nowMs <= expiresAtMs}. */
    public boolean isExpiredAt(long nowMs) {
        return nowMs > expiresAtMs;
    }

    /** Whether this token was issued for exactly this player/entitlement pair. */
    public boolean binds(PlayerId playerId, EntitlementId entitlementId) {
        return this.playerId.equals(playerId) && this.entitlementId.equals(entitlementId);
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
