package dev.fugu.api.qol;

import java.util.UUID;

/**
 * Pure-read enchant durability query SPI (100% pure Java): per-slot durability, derived melee
 * reach, thorns reflection exposure and better-mending metrics. Implementations must have no
 * side effects on the inspected item or player.
 *
 * <p>Common metadata contract shared by all three QoL SPIs ({@link ProtectedBlockQuerySpi},
 * {@link PlayerActionGuardSpi} and this interface): {@code providerId()} and {@code pluginName()}
 * must never return {@code null}, every query/inspection method must never return {@code null}
 * (return the fail-closed UNKNOWN/empty snapshot instead), and {@code registrationGeneration()} /
 * {@code loadGeneration()} are monotonic non-decreasing for a given provider lifecycle - they must
 * never decrease, so callers can use them to detect stale registrations.
 */
public interface EnchantDurabilityQuerySpi {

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

    DurabilitySnapshot inspectPlayerSlot(UUID playerId, int invSlot);

    MeleeDerivedReach inspectMeleeDerivedReach(UUID attackerId);

    RetaliationExposure hasThornsReflection(UUID attackerId);

    MendingMetricsSnapshot mendingMetrics();
}
