package dev.fugu.playerux.onboarding;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Session-scoped one-shot guard for the initial onboarding sync (SNAPSHOT + WELCOME_OFFER +
 * pending-toast resend). Both delivery paths (channel registration event and the join+20tick
 * fallback) race each other; whichever runs first performs the sync and the other becomes a
 * no-op. Entries are dropped on quit so a rejoin syncs again.
 */
public final class InitialSyncGuard {

    private final Set<UUID> sent = ConcurrentHashMap.newKeySet();

    /** Returns true exactly once per session for a given player. */
    public boolean tryMark(UUID playerId) {
        return playerId != null && sent.add(playerId);
    }

    public boolean contains(UUID playerId) {
        return playerId != null && sent.contains(playerId);
    }

    public void clear(UUID playerId) {
        if (playerId != null) {
            sent.remove(playerId);
        }
    }
}
