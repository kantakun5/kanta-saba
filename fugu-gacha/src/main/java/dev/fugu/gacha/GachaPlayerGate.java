package dev.fugu.gacha;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-player mutual exclusion across async pulls, paid rerolls, and session finalization.
 * Prevents concurrent pull/reroll/ESC-finalize races.
 */
final class GachaPlayerGate {
    enum Phase {
        IDLE,
        PULLING,
        REROLLING,
        FINALIZING
    }

    private final Map<UUID, Phase> phases = new ConcurrentHashMap<>();

    boolean tryBeginPull(UUID playerId) {
        return tryEnter(playerId, Phase.PULLING);
    }

    void endPull(UUID playerId) {
        leave(playerId, Phase.PULLING);
    }

    boolean tryBeginReroll(UUID playerId) {
        return tryEnter(playerId, Phase.REROLLING);
    }

    void endReroll(UUID playerId) {
        leave(playerId, Phase.REROLLING);
    }

    boolean tryBeginFinalize(UUID playerId) {
        return tryEnter(playerId, Phase.FINALIZING);
    }

    void endFinalize(UUID playerId) {
        leave(playerId, Phase.FINALIZING);
    }

    Phase phase(UUID playerId) {
        return playerId == null ? Phase.IDLE : phases.getOrDefault(playerId, Phase.IDLE);
    }

    boolean isPulling(UUID playerId) {
        return phase(playerId) == Phase.PULLING;
    }

    boolean isRerolling(UUID playerId) {
        return phase(playerId) == Phase.REROLLING;
    }

    boolean isBusy(UUID playerId) {
        return phase(playerId) != Phase.IDLE;
    }

    void clear(UUID playerId) {
        if (playerId != null) {
            phases.remove(playerId);
        }
    }

    private boolean tryEnter(UUID playerId, Phase target) {
        return playerId != null && phases.putIfAbsent(playerId, target) == null;
    }

    private void leave(UUID playerId, Phase expected) {
        if (playerId != null) {
            phases.remove(playerId, expected);
        }
    }
}
