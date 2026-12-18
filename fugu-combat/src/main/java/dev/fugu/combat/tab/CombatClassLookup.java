package dev.fugu.combat.tab;

import dev.fugu.combat.core.CombatJob;
import java.util.UUID;

/**
 * Reads the saved combat job for one player without touching Bukkit.
 *
 * <p>Implemented by {@code PlayerCombatStore} so the TAB provider answers from the in-memory
 * players.yml cache instead of reloading YAML or asking for a {@code Player} object.
 */
@FunctionalInterface
public interface CombatClassLookup {
    /** Returns the saved job, or {@code null} when the player has no saved combat row. */
    CombatJob storedJob(UUID playerId);
}
