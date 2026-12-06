package dev.fugu.discord.hub.summary;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/** Per-player gap for {@code /matome}. Accepting a request starts the gap. */
public final class SummaryRateLimit {
    private final ConcurrentHashMap<UUID, Long> lastAccepted = new ConcurrentHashMap<>();

    public boolean tryAccept(UUID playerId, long now, long windowMs) {
        if (playerId == null) {
            return false;
        }
        AtomicBoolean accepted = new AtomicBoolean(false);
        lastAccepted.compute(
                playerId,
                (id, previous) -> {
                    if (windowMs > 0 && previous != null && now - previous < windowMs) {
                        return previous;
                    }
                    accepted.set(true);
                    return now;
                });
        return accepted.get();
    }

    public long remainingMs(UUID playerId, long now, long windowMs) {
        if (playerId == null || windowMs <= 0) {
            return 0L;
        }
        Long previous = lastAccepted.get(playerId);
        if (previous == null) {
            return 0L;
        }
        long elapsed = now - previous;
        return elapsed < windowMs ? (windowMs - elapsed) : 0L;
    }
}
