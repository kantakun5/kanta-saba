package dev.fugu.paper.actionbar;

import dev.fugu.api.actionbar.SessionRef;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.entity.Player;

/**
 * Tracks the current login connection per player for action-bar arbitration (B-272).
 *
 * <p>Each {@link #onJoin} assigns a fresh monotonically increasing login generation and stamps
 * it with this tracker's enable generation. The live {@link Player} instance is kept alongside
 * the {@link SessionRef} so {@link #onQuit} can tell a genuine quit of the tracked connection
 * from a delayed quit event belonging to an older connection of the same UUID: only an exact
 * instance match ends the session. A re-join displaces the previous reference, which the caller
 * clears in the arbiter so stale leases never leak into the new connection.
 */
public final class ActionBarConnectionTracker {
    private final long enableGeneration;
    private final AtomicLong nextLoginGeneration = new AtomicLong(0L);
    private final ConcurrentHashMap<UUID, Entry> entries = new ConcurrentHashMap<>();

    private record Entry(SessionRef session, Player player) {}

    /** Result of {@link #onJoin}: the new session plus any displaced previous session. */
    public record JoinResult(SessionRef session, Optional<SessionRef> displaced) {}

    public ActionBarConnectionTracker(long enableGeneration) {
        this.enableGeneration = enableGeneration;
    }

    public JoinResult onJoin(UUID playerId, Player player) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(player, "player");
        long loginGeneration = nextLoginGeneration.incrementAndGet();
        SessionRef session = new SessionRef(playerId, loginGeneration, enableGeneration);
        Entry previous = entries.put(playerId, new Entry(session, player));
        return new JoinResult(
                session, previous == null ? Optional.empty() : Optional.of(previous.session()));
    }

    /**
     * Ends the tracked session only when {@code player} is the exact instance recorded at join
     * time. A delayed quit for a previous connection (different instance) leaves the current
     * session untouched and returns empty.
     */
    public Optional<SessionRef> onQuit(UUID playerId, Player player) {
        if (playerId == null || player == null) {
            return Optional.empty();
        }
        Entry current = entries.get(playerId);
        if (current == null || current.player() != player) {
            return Optional.empty();
        }
        return entries.remove(playerId, current)
                ? Optional.of(current.session())
                : Optional.empty();
    }

    /** Current session by UUID, regardless of instance (publisher generation check). */
    public Optional<SessionRef> currentSession(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        Entry current = entries.get(playerId);
        return current == null ? Optional.empty() : Optional.of(current.session());
    }

    /** Current session only when {@code player} is the tracked instance for its UUID. */
    public Optional<SessionRef> currentSessionFor(Player player) {
        if (player == null) {
            return Optional.empty();
        }
        Entry current = entries.get(player.getUniqueId());
        if (current == null || current.player() != player) {
            return Optional.empty();
        }
        return Optional.of(current.session());
    }

    /** Drops every tracked session (plugin disable). Login generations keep increasing. */
    public void invalidateAll() {
        entries.clear();
    }

    public long enableGeneration() {
        return enableGeneration;
    }
}
