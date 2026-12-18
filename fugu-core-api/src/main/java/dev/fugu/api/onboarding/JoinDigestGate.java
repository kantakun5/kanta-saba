package dev.fugu.api.onboarding;

import java.util.UUID;

/**
 * Pure-Java gate that tells legacy join-time deliveries to stand down (B-239).
 *
 * <p>While the return-digest owner (player-ux onboarding) is responsible for a player's join
 * notification — currently while the player has been absent for at least 6 hours — providers
 * return {@code true} from {@link #suppressesLegacyJoinDelivery(UUID)} so the legacy automatic
 * deliveries (discord-hub chat summary, sign-shop offline-sales summary) skip their join
 * schedule/send/consume for that player and leave the single-line digest to present it. A
 * missing gate, or a {@code false} verdict, means the legacy delivery proceeds exactly as
 * before; manual commands (for example {@code /matome}) are never affected by this gate.
 */
public interface JoinDigestGate {

    /**
     * Whether legacy join-time automatic delivery must be suppressed for this player because
     * the one-line return digest owns this join notification.
     */
    boolean suppressesLegacyJoinDelivery(UUID playerId);
}
