package dev.fugu.api.actionbar;

import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/**
 * Bukkit static entry point for action-bar arbitration (B-272).
 *
 * <p>Every call first verifies the canonical FuguCore service via {@link
 * ActionBarProviderVerifier}, resolves the player's current {@link SessionRef} through the
 * verified {@link ActionBarSessionResolver}, and only then delegates. Unregistered, foreign or
 * duplicate providers, an unresolvable current connection, a session belonging to another
 * player, or an unexpected {@link RuntimeException} from the service all fail closed
 * ({@code Optional.empty()} / {@code false} / {@link ActionBarStatus#unavailable()}) without
 * propagating into caller game logic. There is deliberately no direct {@code sendActionBar}
 * fallback: without a verified canonical service nothing is sent.
 */
public final class ActionBarOutbox {
    private static final Logger LOG = Logger.getLogger(ActionBarOutbox.class.getName());

    private ActionBarOutbox() {}

    public static Optional<LeaseToken> show(String owner, Player player, Component text) {
        return show(owner, player, text, ActionBarArbiter.DEFAULT_DURATION_MS);
    }

    public static Optional<LeaseToken> show(String owner, Player player, Component text, long ttlMs) {
        if (player == null) {
            return Optional.empty();
        }
        try {
            Optional<Resolved> resolved = resolve(player);
            if (resolved.isEmpty()) {
                return Optional.empty();
            }
            Optional<LeaseToken> result =
                    resolved.get().service().show(owner, resolved.get().session(), text, ttlMs);
            return result == null ? Optional.empty() : result;
        } catch (RuntimeException ex) {
            LOG.log(Level.FINE, "actionbar show failed", ex);
            return Optional.empty();
        }
    }

    public static Optional<LeaseToken> acquire(
            String owner, Player player, Component firstText, long ttlMs) {
        if (player == null) {
            return Optional.empty();
        }
        try {
            Optional<Resolved> resolved = resolve(player);
            if (resolved.isEmpty()) {
                return Optional.empty();
            }
            Optional<LeaseToken> result =
                    resolved.get().service().acquire(owner, resolved.get().session(), firstText, ttlMs);
            return result == null ? Optional.empty() : result;
        } catch (RuntimeException ex) {
            LOG.log(Level.FINE, "actionbar acquire failed", ex);
            return Optional.empty();
        }
    }

    public static boolean renew(Player player, LeaseToken lease, Component text) {
        if (player == null || lease == null) {
            return false;
        }
        try {
            Optional<Resolved> resolved = resolve(player);
            if (resolved.isEmpty()) {
                return false;
            }
            return resolved.get().service().renew(resolved.get().session(), lease, text);
        } catch (RuntimeException ex) {
            LOG.log(Level.FINE, "actionbar renew failed", ex);
            return false;
        }
    }

    public static void release(Player player, LeaseToken lease) {
        if (player == null || lease == null) {
            return;
        }
        try {
            Optional<Resolved> resolved = resolve(player);
            if (resolved.isEmpty()) {
                return;
            }
            resolved.get().service().release(resolved.get().session(), lease);
        } catch (RuntimeException ex) {
            LOG.log(Level.FINE, "actionbar release failed", ex);
        }
    }

    public static ActionBarStatus status(Player player) {
        if (player == null) {
            return ActionBarStatus.unavailable();
        }
        try {
            Optional<Resolved> resolved = resolve(player);
            if (resolved.isEmpty()) {
                return ActionBarStatus.unavailable();
            }
            ActionBarStatus result = resolved.get().service().status(resolved.get().session());
            return result == null ? ActionBarStatus.unavailable() : result;
        } catch (RuntimeException ex) {
            LOG.log(Level.FINE, "actionbar status failed", ex);
            return ActionBarStatus.unavailable();
        }
    }

    private record Resolved(ActionBarService service, SessionRef session) {}

    /**
     * Verifies the canonical service once and resolves the player's current session through it,
     * re-checking that the session belongs to this player and to the verified enable generation.
     */
    private static Optional<Resolved> resolve(Player player) {
        Optional<ActionBarProviderVerifier.VerifiedService> verified =
                ActionBarProviderVerifier.verifiedService();
        if (verified.isEmpty()) {
            return Optional.empty();
        }
        ActionBarProviderVerifier.VerifiedService v = verified.get();
        Optional<SessionRef> session = v.resolver().resolveSession(player);
        if (session == null || session.isEmpty()) {
            return Optional.empty();
        }
        SessionRef ref = session.get();
        if (ref == null
                || ref.enableGeneration() != v.enableGeneration()
                || !ref.playerId().equals(player.getUniqueId())) {
            return Optional.empty();
        }
        return Optional.of(new Resolved(v.service(), ref));
    }
}
