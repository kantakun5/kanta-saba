package dev.fugu.playerux.onboarding;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.LongUnaryOperator;

/**
 * In-memory quick-action sessions: random non-zero id, 30s TTL, one session per actor,
 * single-consumption. A new OPEN replaces the actor's previous session.
 */
public final class QuickActionSessions {

    public static final long TTL_MS = 30_000L;
    public static final long OPEN_RATE_LIMIT_MS = 500L;

    public record Session(
            long sessionId,
            UUID actorId,
            UUID targetId,
            int targetEntityId,
            String targetName,
            UUID worldId,
            long createdAtMs) {
        public boolean expiredAt(long nowMs) {
            return nowMs - createdAtMs >= TTL_MS;
        }
    }

    private final Map<UUID, Session> byActor = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastOpenAtMs = new ConcurrentHashMap<>();
    private final LongSupplier clockMs;
    private final LongUnaryOperator idGenerator;

    public QuickActionSessions(LongSupplier clockMs, LongUnaryOperator idGenerator) {
        this.clockMs = clockMs;
        this.idGenerator = idGenerator;
    }

    /** Creates (or replaces) the actor's session. The generated id is never persisted. */
    public Session create(
            UUID actorId, UUID targetId, int targetEntityId, String targetName, UUID worldId) {
        long now = clockMs.getAsLong();
        long id = 0L;
        int guard = 0;
        while (id == 0L && guard++ < 16) {
            id = idGenerator.applyAsLong(now);
        }
        if (id == 0L) {
            // Extremely defensive: a zero id must never reach the wire.
            id = now ^ 0x5DEECE66DL;
            if (id == 0L) {
                id = 1L;
            }
        }
        Session session = new Session(id, actorId, targetId, targetEntityId, targetName, worldId, now);
        byActor.put(actorId, session);
        return session;
    }

    /** Returns the session only when id matches and it has not expired (expired entries drop). */
    public Optional<Session> findValid(UUID actorId, long sessionId) {
        if (actorId == null) {
            return Optional.empty();
        }
        Session session = byActor.get(actorId);
        if (session == null || session.sessionId() != sessionId) {
            return Optional.empty();
        }
        if (session.expiredAt(clockMs.getAsLong())) {
            byActor.remove(actorId, session);
            return Optional.empty();
        }
        return Optional.of(session);
    }

    /** Single consumption: removes and returns the session only on an id match (any expiry). */
    public Optional<Session> consume(UUID actorId, long sessionId) {
        if (actorId == null) {
            return Optional.empty();
        }
        Session session = byActor.get(actorId);
        if (session == null || session.sessionId() != sessionId) {
            return Optional.empty();
        }
        byActor.remove(actorId, session);
        return Optional.of(session);
    }

    public void remove(UUID actorId) {
        if (actorId != null) {
            byActor.remove(actorId);
        }
    }

    public void clearPlayer(UUID actorId) {
        if (actorId == null) {
            return;
        }
        byActor.remove(actorId);
        lastOpenAtMs.remove(actorId);
    }

    /** 500ms OPEN rate limit; returns true when this attempt may proceed (and stamps it). */
    public boolean tryPassOpenRateLimit(UUID actorId) {
        if (actorId == null) {
            return false;
        }
        long now = clockMs.getAsLong();
        Long last = lastOpenAtMs.get(actorId);
        if (last != null && now - last < OPEN_RATE_LIMIT_MS) {
            return false;
        }
        lastOpenAtMs.put(actorId, now);
        return true;
    }

    public int purgeExpired() {
        long now = clockMs.getAsLong();
        int before = byActor.size();
        byActor.entrySet().removeIf(e -> e.getValue().expiredAt(now));
        return before - byActor.size();
    }

    public int size() {
        return byActor.size();
    }
}
