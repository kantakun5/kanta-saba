package dev.fugu.enchant;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared reentry guard across {@link CombatEnchantListener}, {@link ArmorEnchantListener}, {@link
 * TridentEnchantBridgeListener}, and {@link PiercingReachListener} so synthetic damage calls
 * never recursively re-enter or cross-trigger Bridge combat listeners.
 */
final class CombatReentryGuard {
    static final Set<UUID> ACTIVE = ConcurrentHashMap.newKeySet();

    private CombatReentryGuard() {}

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
