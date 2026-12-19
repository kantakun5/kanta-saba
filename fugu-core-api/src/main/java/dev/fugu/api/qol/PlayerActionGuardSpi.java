package dev.fugu.api.qol;

import java.util.UUID;

/**
 * Pure-read guard SPI for player actions, respawn rights and damage retaliation exposure
 * (100% pure Java). Implementations must have no side effects: no inventory, store or PDC writes.
 *
 * <p>Common metadata contract shared by all three QoL SPIs ({@link ProtectedBlockQuerySpi},
 * {@link PlayerActionGuardSpi} and {@link EnchantDurabilityQuerySpi}): {@code providerId()} and
 * {@code pluginName()} must never return {@code null}, every query/inspection method must never
 * return {@code null} (return the fail-closed UNKNOWN result instead), and {@code
 * registrationGeneration()} / {@code loadGeneration()} are monotonic non-decreasing for a given
 * provider lifecycle - they must never decrease, so callers can use them to detect stale
 * registrations.
 */
public interface PlayerActionGuardSpi {

    /** Unique provider id; must never be {@code null}. */
    String providerId();

    /** Owning plugin name; must never be {@code null}. */
    String pluginName();

    /** Monotonic (never decreasing) registration generation; must never regress for a provider. */
    long registrationGeneration();

    /** Monotonic (never decreasing) load generation; must never regress for a provider. */
    long loadGeneration();

    boolean isReady();

    /** Providers running with an explicit {@code enabled: false} setting return {@code true} here. */
    default boolean isExplicitlyDisabled() {
        return false;
    }

    ActionGuardDecision evaluateAction(UUID playerId, ActionKind actionKind, UUID worldId);

    /**
     * Whether this provider would override the player's respawn destination, given the death and
     * would-be respawn worlds in {@code context}.
     *
     * <p>Mapping to Q-17: {@link RespawnRightDecision#NOT_OVERRIDDEN} is equivalent to Q-17 {@code
     * ALLOWED} (vanilla/default respawn may proceed); {@link RespawnRightDecision#WILL_OVERRIDE}
     * means the provider will substitute its own destination; {@link
     * RespawnRightDecision#UNKNOWN} is fail-closed and must never be treated as {@code ALLOWED}.
     * Implementations must never return {@code null}.
     */
    RespawnRightDecision evaluateRespawnRight(UUID playerId, RespawnContext context);

    /**
     * Retaliation exposure for the given entity or player. Non-player {@code LivingEntity} UUIDs
     * (for example cursed targets) must be accepted as well as player UUIDs.
     */
    RetaliationExposure inspectDamageRetaliation(UUID entityOrPlayerId);
}
