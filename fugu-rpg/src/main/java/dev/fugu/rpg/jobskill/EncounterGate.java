package dev.fugu.rpg.jobskill;

import java.util.Collection;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Per-encounter participant gate for job skills and hunt rewards. */
public final class EncounterGate {
    private final Set<UUID> active = ConcurrentHashMap.newKeySet();

    /** Replaces the participant set with the players who are in the arena at start. */
    public void startMembers(Collection<UUID> playerIds) {
        active.clear();
        if (playerIds != null) {
            active.addAll(playerIds);
        }
    }

    /** Clears the participant set at encounter end. */
    public void clear() {
        active.clear();
    }

    public void add(UUID playerId) {
        if (playerId != null) {
            active.add(playerId);
        }
    }

    public void remove(UUID playerId) {
        active.remove(playerId);
    }

    public boolean isInEncounter(UUID playerId) {
        return playerId != null && active.contains(playerId);
    }

    public Set<UUID> members() {
        return Collections.unmodifiableSet(active);
    }
}
