package dev.fugu.gacha;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** One in-flight ticket purchase per player. */
final class PurchaseGuard {
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();

    boolean enter(UUID playerId) {
        return playerId != null && inFlight.add(playerId);
    }

    void leave(UUID playerId) {
        if (playerId != null) {
            inFlight.remove(playerId);
        }
    }

    boolean active(UUID playerId) {
        return playerId != null && inFlight.contains(playerId);
    }
}
