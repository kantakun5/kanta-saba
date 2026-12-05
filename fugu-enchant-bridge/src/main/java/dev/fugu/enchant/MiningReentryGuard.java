package dev.fugu.enchant;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared mining reentry guard for Efficiency AoE and Aqua Tunnel so synthetic {@code breakBlock}
 * calls never chain into each other or trigger secondary Silk Touch chest proc rolls.
 */
final class MiningReentryGuard {
    static final Set<UUID> ACTIVE = ConcurrentHashMap.newKeySet();

    private MiningReentryGuard() {}

    static boolean tryEnter(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        return ACTIVE.add(playerId);
    }

    static void exit(UUID playerId) {
        if (playerId != null) {
            ACTIVE.remove(playerId);
        }
    }

    static boolean isActive(UUID playerId) {
        return playerId != null && ACTIVE.contains(playerId);
    }

    static void clear(UUID playerId) {
        exit(playerId);
    }
}
