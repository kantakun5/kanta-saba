package dev.fugu.rpg.jobskill;

import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Thin encounter gate for job skills (D-052). OP /hunt encounter start|stop. */
public final class EncounterGate {
    private final Set<UUID> active = ConcurrentHashMap.newKeySet();
    private volatile boolean globalActive;

    public void startGlobal() {
        globalActive = true;
    }

    public void stopGlobal() {
        globalActive = false;
        active.clear();
    }

    public void add(UUID playerId) {
        active.add(playerId);
    }

    public void remove(UUID playerId) {
        active.remove(playerId);
    }

    public boolean isInEncounter(UUID playerId) {
        return globalActive || active.contains(playerId);
    }

    public boolean globalActive() {
        return globalActive;
    }

    public Set<UUID> members() {
        return Collections.unmodifiableSet(active);
    }
}
