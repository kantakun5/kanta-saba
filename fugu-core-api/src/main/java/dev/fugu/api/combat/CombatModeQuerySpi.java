package dev.fugu.api.combat;

import java.util.UUID;

/**
 * Pure-Java combat-mode query provider (no Bukkit/Paper types, no nested types).
 *
 * <p>Callers combine <em>all</em> registrations with a logical OR and fail closed: a missing
 * provider, a {@code null}/empty {@link #providerId()}, a thrown exception, or {@link
 * #providerGeneration()} {@code <= 0} among the required providers ({@code COMBAT}, {@code RPG},
 * {@code RAID}) makes the composite query deny. A provider reporting {@code true} means the
 * player is really in combat or a restricted encounter, even when another system merely displays
 * a life-mode label. Implementations must return a non-empty stable {@link #providerId()} and a
 * generation {@code >= 1} that changes whenever the provider's registration health changes.
 */
public interface CombatModeQuerySpi {

    /** Stable provider identifier (for example {@code "COMBAT"}); never null or empty. */
    String providerId();

    /** Whether the player is really in combat mode right now. */
    boolean isInCombatMode(UUID playerId);

    /** Whether the player is in a restricted encounter right now. */
    boolean isInRestrictedEncounter(UUID playerId);

    /** Provider generation; healthy providers return {@code >= 1}. */
    long providerGeneration();
}
