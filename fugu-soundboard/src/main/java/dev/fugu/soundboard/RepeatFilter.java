package dev.fugu.soundboard;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Drops repeats from the same player that land inside the window of their last accepted play.
 * A rejected attempt does not move the window, so a held button still plays once per window.
 */
public final class RepeatFilter {
    private final Map<UUID, Long> lastAccepted = new HashMap<>();

    public boolean accept(UUID player, long nowMillis, long windowMillis) {
        if (player == null) {
            return false;
        }
        if (windowMillis < 0L) {
            windowMillis = 0L;
        }
        Long previous = lastAccepted.get(player);
        if (previous != null && nowMillis >= previous && nowMillis - previous <= windowMillis) {
            return false;
        }
        lastAccepted.put(player, nowMillis);
        return true;
    }

    public void forget(UUID player) {
        if (player != null) {
            lastAccepted.remove(player);
        }
    }
}
