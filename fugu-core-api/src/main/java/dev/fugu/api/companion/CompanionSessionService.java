package dev.fugu.api.companion;

import dev.fugu.contracts.ids.PlayerId;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Current Companion session ledger (B-302 R5-B2): the hub {@code HELLO} path records the player's
 * current session here so pre-delivery guards can verify, on any thread, that the player still
 * holds the exact session generation an operation was bound to.
 *
 * <p>Generations are monotonically increasing for the lifetime of the service instance and are
 * never reused: every {@link #recordHello} (first connect, reconnect, re-HELLO, or an
 * incompatible-version HELLO) allocates a fresh generation, and {@link #invalidate} (quit)
 * revokes the current snapshot so any previously issued generation stops verifying. Reads are
 * thread-safe; {@link #verifyCurrent(PlayerId, long)} is the synchronous same-boundary check
 * B-302 operations must use (no cached asynchronous pre-read).
 *
 * <p>The production instance is owned and registered by FuguCore ({@code
 * dev.fugu.core.companion.CompanionSessionCore}); the hub handler falls back to {@link InMemory}
 * when no service is registered yet so HELLO recording never breaks the existing hub protocol.
 */
public interface CompanionSessionService {

    /** Client kind recorded for {@code fugu:hub_c2s} HELLO sessions. */
    String CLIENT_KIND_HUB = "hub";

    /** Fixed entitlement type whose guard-facing verification this service supports (B-302). */
    String MINION_REWARD_ENTITLEMENT_TYPE = "minion_reward";

    /** Immutable snapshot of a player's current Companion session. */
    record SessionSnapshot(
            PlayerId playerId,
            long generation,
            String clientKind,
            String clientVersionOrNull,
            long connectedAtMillis,
            boolean compatible) {

        public SessionSnapshot {
            Objects.requireNonNull(playerId, "playerId");
            if (generation <= 0L) {
                throw new IllegalArgumentException("generation must be positive");
            }
            clientKind = clientKind == null || clientKind.isBlank() ? "unknown" : clientKind;
        }
    }

    /**
     * Records a HELLO as the player's current session and returns its snapshot. Any previous
     * snapshot for the player is replaced (its generation stops verifying). {@code compatible}
     * is {@code false} for version/contract mismatches: the generation still advances and the
     * snapshot is visible via {@link #current}, but {@code verifyCurrent*} returns {@code false}.
     */
    SessionSnapshot recordHello(
            PlayerId playerId,
            String clientKind,
            String clientVersionOrNull,
            long connectedAtMillis,
            boolean compatible);

    /** Revokes the player's current session (quit). The next HELLO allocates a higher generation. */
    void invalidate(PlayerId playerId);

    /** Current snapshot for the player, if a session is recorded. */
    Optional<SessionSnapshot> current(PlayerId playerId);

    /** True only when the player's current snapshot is compatible and has exactly this generation. */
    boolean verifyCurrent(PlayerId playerId, long generation);

    /** True only when the player currently holds a compatible session (any generation). */
    boolean verifyCurrent(PlayerId playerId);

    /**
     * Guard-facing overload (B-302): true only for {@code entitlementType == "minion_reward"}
     * when the player currently holds a compatible session.
     */
    boolean verifyCurrent(PlayerId playerId, String entitlementType);

    // ---------------------------------------------------------------------------------------------
    // UUID convenience overloads (hub/bridge call sites use java.util.UUID)
    // ---------------------------------------------------------------------------------------------

    default SessionSnapshot recordHello(
            UUID playerId, String clientKind, String clientVersionOrNull, long connectedAtMillis, boolean compatible) {
        Objects.requireNonNull(playerId, "playerId");
        return recordHello(new PlayerId(playerId.toString()), clientKind, clientVersionOrNull, connectedAtMillis, compatible);
    }

    default void invalidate(UUID playerId) {
        if (playerId != null) {
            invalidate(new PlayerId(playerId.toString()));
        }
    }

    default Optional<SessionSnapshot> current(UUID playerId) {
        return playerId == null ? Optional.empty() : current(new PlayerId(playerId.toString()));
    }

    default boolean verifyCurrent(UUID playerId, long generation) {
        return playerId != null && verifyCurrent(new PlayerId(playerId.toString()), generation);
    }

    default boolean verifyCurrent(UUID playerId) {
        return playerId != null && verifyCurrent(new PlayerId(playerId.toString()));
    }

    default boolean verifyCurrent(UUID playerId, String entitlementType) {
        return playerId != null && verifyCurrent(new PlayerId(playerId.toString()), entitlementType);
    }

    /**
     * Thread-safe in-memory implementation. One instance is the identity shared between the hub
     * HELLO writer and guard readers; {@link #clear()} (hub close fallback only) drops snapshots
     * but never resets the generation sequence.
     */
    class InMemory implements CompanionSessionService {
        private final Object lock = new Object();
        private final Map<PlayerId, SessionSnapshot> sessions = new HashMap<>();
        private final AtomicLong generations = new AtomicLong(0L);

        @Override
        public SessionSnapshot recordHello(
                PlayerId playerId,
                String clientKind,
                String clientVersionOrNull,
                long connectedAtMillis,
                boolean compatible) {
            Objects.requireNonNull(playerId, "playerId");
            synchronized (lock) {
                long generation = generations.incrementAndGet();
                SessionSnapshot snapshot = new SessionSnapshot(
                        playerId, generation, clientKind, clientVersionOrNull, connectedAtMillis, compatible);
                sessions.put(playerId, snapshot);
                return snapshot;
            }
        }

        @Override
        public void invalidate(PlayerId playerId) {
            if (playerId == null) {
                return;
            }
            synchronized (lock) {
                sessions.remove(playerId);
            }
        }

        @Override
        public Optional<SessionSnapshot> current(PlayerId playerId) {
            if (playerId == null) {
                return Optional.empty();
            }
            synchronized (lock) {
                return Optional.ofNullable(sessions.get(playerId));
            }
        }

        @Override
        public boolean verifyCurrent(PlayerId playerId, long generation) {
            if (generation <= 0L) {
                return false;
            }
            return current(playerId)
                    .map(snapshot -> snapshot.compatible() && snapshot.generation() == generation)
                    .orElse(false);
        }

        @Override
        public boolean verifyCurrent(PlayerId playerId) {
            return current(playerId).map(SessionSnapshot::compatible).orElse(false);
        }

        @Override
        public boolean verifyCurrent(PlayerId playerId, String entitlementType) {
            return MINION_REWARD_ENTITLEMENT_TYPE.equals(entitlementType) && verifyCurrent(playerId);
        }

        /** Drops all snapshots (generations keep increasing afterwards). */
        public void clear() {
            synchronized (lock) {
                sessions.clear();
            }
        }
    }
}
