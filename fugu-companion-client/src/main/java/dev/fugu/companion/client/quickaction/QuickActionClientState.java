package dev.fugu.companion.client.quickaction;

import dev.fugu.companion.client.quickaction.QuickActionProtocolCodec.OpenSession;
import dev.fugu.companion.client.quickaction.QuickActionProtocolCodec.Result;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe holder for the currently open face-to-face quick-action session (B-239 design
 * §3-6). A newly opened session replaces the previous one; sessions expire after
 * {@link #SESSION_TTL_MS} and a matching {@code RESULT} consumes the session. Capability getters
 * describe the raw session; button enablement should additionally gate on
 * {@link #isValidSession(long, long)} so an expired session never stays clickable.
 */
public final class QuickActionClientState {
    public static final long SESSION_TTL_MS = 30_000L;

    private static final QuickActionClientState INSTANCE = new QuickActionClientState();

    /** An opened server session plus the client clock reading at which it was opened. */
    public record Session(
            long sessionId, UUID targetUuid, String targetName, int capabilities, long openedAtMs) {
        public boolean hasCapability(int capabilityBit) {
            return capabilityBit != 0 && (capabilities & capabilityBit) != 0;
        }

        public boolean isPayAvailable() {
            return hasCapability(QuickActionProtocolCodec.CAP_PAY);
        }

        public boolean isExpired(long nowMs) {
            return nowMs - openedAtMs >= SESSION_TTL_MS;
        }

        public long remainingMs(long nowMs) {
            return Math.max(0L, SESSION_TTL_MS - (nowMs - openedAtMs));
        }
    }

    private final AtomicLong revision = new AtomicLong(0L);

    private Session session;
    private int lastResultCode = -1;
    private long lastResultSessionId;
    private long lastResultAtMs;

    public QuickActionClientState() {}

    public static QuickActionClientState get() {
        return INSTANCE;
    }

    public synchronized long revision() {
        return revision.get();
    }

    /** Opens (or replaces) the current session from a server {@code OpenSession} message. */
    public synchronized Session openSession(OpenSession message, long nowMs) {
        if (message == null) {
            throw new IllegalArgumentException("open session message must not be null");
        }
        session = new Session(
                message.sessionId(), message.targetUuid(), message.targetName(),
                message.capabilities(), nowMs);
        revision.incrementAndGet();
        return session;
    }

    /** Alias of {@link #openSession(OpenSession, long)}. */
    public synchronized Session open(OpenSession message, long nowMs) {
        return openSession(message, nowMs);
    }

    public synchronized Optional<Session> session() {
        return Optional.ofNullable(session);
    }

    public synchronized boolean hasSession() {
        return session != null;
    }

    /** Current session id, or 0 when none is open (server session ids are never 0). */
    public synchronized long sessionId() {
        return session == null ? 0L : session.sessionId();
    }

    public synchronized Optional<UUID> targetUuid() {
        return session == null ? Optional.empty() : Optional.of(session.targetUuid());
    }

    public synchronized String targetName() {
        return session == null ? "" : session.targetName();
    }

    public synchronized int capabilities() {
        return session == null ? 0 : session.capabilities();
    }

    public synchronized long openedAtMs() {
        return session == null ? -1L : session.openedAtMs();
    }

    public synchronized boolean isExpired(long nowMs) {
        return session != null && session.isExpired(nowMs);
    }

    /** True when a session with this id is open and still inside its TTL at {@code nowMs}. */
    public synchronized boolean isValidSession(long sessionId, long nowMs) {
        return session != null && session.sessionId() == sessionId && !session.isExpired(nowMs);
    }

    /** True when any session is open and still valid at {@code nowMs}. */
    public synchronized boolean isValid(long nowMs) {
        return session != null && !session.isExpired(nowMs);
    }

    /** Clears the session when it has expired at {@code nowMs}. Returns true when it cleared. */
    public synchronized boolean pruneExpired(long nowMs) {
        if (session != null && session.isExpired(nowMs)) {
            session = null;
            revision.incrementAndGet();
            return true;
        }
        return false;
    }

    public synchronized void close() {
        if (session != null) {
            session = null;
            revision.incrementAndGet();
        }
    }

    /** Closes only when the open session has the given id; returns whether it closed. */
    public synchronized boolean closeIfSession(long sessionId) {
        if (session != null && session.sessionId() == sessionId) {
            session = null;
            revision.incrementAndGet();
            return true;
        }
        return false;
    }

    public synchronized boolean hasCapability(int capabilityBit) {
        return session != null && session.hasCapability(capabilityBit);
    }

    public synchronized boolean isChinchiroAvailable() {
        return hasCapability(QuickActionProtocolCodec.CAP_CHINCHIRO);
    }

    public synchronized boolean isCointossAvailable() {
        return hasCapability(QuickActionProtocolCodec.CAP_COINTOSS);
    }

    public synchronized boolean isTradeAvailable() {
        return hasCapability(QuickActionProtocolCodec.CAP_TRADE);
    }

    /** Pay stays unavailable until B-215 lands: the server sends bit3=false in B-239. */
    public synchronized boolean isPayAvailable() {
        return hasCapability(QuickActionProtocolCodec.CAP_PAY);
    }

    public synchronized boolean isPartyInviteAvailable() {
        return hasCapability(QuickActionProtocolCodec.CAP_PARTY_INVITE);
    }

    /**
     * True when {@code action} may be offered for the current session at {@code nowMs}: a valid
     * (unexpired) session is open and its capability bit for the action is set.
     */
    public synchronized boolean isActionAvailable(int action, long nowMs) {
        int capabilityBit = QuickActionProtocolCodec.capabilityForAction(action);
        return capabilityBit != 0
                && session != null
                && !session.isExpired(nowMs)
                && session.hasCapability(capabilityBit);
    }

    /**
     * Applies a server {@code Result}. A result matching the open session records the code and
     * consumes the session (the screen closes); a stale result for another session is ignored.
     * Returns whether the result matched the open session.
     */
    public synchronized boolean applyResult(Result result, long nowMs) {
        if (result == null) {
            throw new IllegalArgumentException("result must not be null");
        }
        if (session == null || session.sessionId() != result.sessionId()) {
            return false;
        }
        lastResultCode = result.code();
        lastResultSessionId = result.sessionId();
        lastResultAtMs = nowMs;
        session = null;
        revision.incrementAndGet();
        return true;
    }

    /** Last matched result code (0..6), or -1 when no result has been applied. */
    public synchronized int lastResultCode() {
        return lastResultCode;
    }

    public synchronized long lastResultSessionId() {
        return lastResultSessionId;
    }

    public synchronized long lastResultAtMs() {
        return lastResultAtMs;
    }

    /** Dispatches a decoded S2C message against the session state. */
    public synchronized boolean apply(QuickActionProtocolCodec.S2c message, long nowMs) {
        if (message instanceof OpenSession s) {
            openSession(s, nowMs);
            return true;
        }
        if (message instanceof Result r) {
            return applyResult(r, nowMs);
        }
        throw new IllegalArgumentException("unsupported s2c message: " + message);
    }

    /**
     * Decodes and applies a raw S2C payload. Returns false (state unchanged) for invalid bytes
     * and for {@code Result} messages that do not match the open session.
     */
    public synchronized boolean onS2cBytes(byte[] bytes, long nowMs) {
        Optional<QuickActionProtocolCodec.S2c> decoded = QuickActionProtocolCodec.decodeS2c(bytes);
        if (decoded.isEmpty()) {
            return false;
        }
        return apply(decoded.get(), nowMs);
    }

    public synchronized void reset() {
        session = null;
        lastResultCode = -1;
        lastResultSessionId = 0L;
        lastResultAtMs = 0L;
        revision.set(0L);
    }

    /** Alias of {@link #reset()} matching the other client-state holders. */
    public synchronized void clear() {
        reset();
    }
}
