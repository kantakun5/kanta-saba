package dev.fugu.api.combat;

import java.util.UUID;

/**
 * Pure-Java combat query provider for onboarding and face-to-face quick actions (B-239).
 *
 * <p>Implemented by {@code fugu-combat} and called from the main thread only (the onboarding
 * poll and the quick-action server validation). Implementations are read-only and must not
 * perform I/O, create player state, or throw to callers: unknown or offline players report
 * {@code false}, and any internal failure is reported as {@code false} (fail-closed), so
 * callers may treat a missing provider, an empty {@link #providerId()}, or a {@link
 * #providerGeneration()} {@code <= 0} as "combat unavailable" and deny. Healthy providers
 * return a non-empty stable {@link #providerId()} and a generation {@code >= 1}; the
 * generation drops to {@code 0} once the provider is disabled/unregistered.
 */
public interface CombatOnboardingQuerySpi {

    /** Stable provider identifier (for example {@code "fugu-combat"}); never null or empty. */
    String providerId();

    /** Provider generation; healthy providers return {@code >= 1}, disabled ones {@code 0}. */
    long providerGeneration();

    /** Whether the player has selected one of the combat classes (jobs). */
    boolean hasSelectedClass(UUID playerId);

    /** Whether the player is currently in combat mode. */
    boolean isCombatMode(UUID playerId);

    /** Whether the player is in combat right now, including the recent-engagement window. */
    boolean isInCombat(UUID playerId);
}
