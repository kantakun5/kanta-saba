package dev.fugu.api.qol;

import java.util.UUID;

/**
 * Pure-read query SPI for blocks/entities owned by a provider plugin (100% pure Java).
 *
 * <p>Common contract for every provider: when the backing store is healthy and the target chunk
 * is loaded, a non-target / unsupported entity must always return
 * {@link OwnershipKind#PROVEN_UNOWNED}; {@link OwnershipKind#UNKNOWN} is returned only when the
 * store is not loaded or corrupt, or the target chunk is not loaded. Providers must never force
 * a chunk load for a query.
 *
 * <p>Common metadata contract shared by all three QoL SPIs ({@link ProtectedBlockQuerySpi},
 * {@link PlayerActionGuardSpi} and {@link EnchantDurabilityQuerySpi}): {@code providerId()} and
 * {@code pluginName()} must never return {@code null}, every query/inspection method must never
 * return {@code null} (return the fail-closed UNKNOWN result instead), and {@code
 * registrationGeneration()} / {@code loadGeneration()} are monotonic non-decreasing for a given
 * provider lifecycle - they must never decrease, so callers can use them to detect stale
 * registrations.
 */
public interface ProtectedBlockQuerySpi {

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

    BlockOwnershipQueryResult queryBlock(UUID worldId, int x, int y, int z);

    /**
     * Entity ownership query. Store healthy + chunk loaded + non-target/unsupported entity =
     * {@code PROVEN_UNOWNED}; store not loaded/corrupt or chunk not loaded = {@code UNKNOWN}.
     */
    BlockOwnershipQueryResult queryEntity(UUID worldId, UUID entityId);
}
