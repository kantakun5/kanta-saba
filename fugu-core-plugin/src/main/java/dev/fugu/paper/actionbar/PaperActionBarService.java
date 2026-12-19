package dev.fugu.paper.actionbar;

import dev.fugu.api.actionbar.ActionBarArbiter;
import dev.fugu.api.actionbar.ActionBarPublishResult;
import dev.fugu.api.actionbar.ActionBarPublisher;
import dev.fugu.api.actionbar.ActionBarService;
import dev.fugu.api.actionbar.ActionBarSessionResolver;
import dev.fugu.api.actionbar.ActionBarStatus;
import dev.fugu.api.actionbar.LeaseToken;
import dev.fugu.api.actionbar.SessionRef;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Canonical Paper implementation of the action-bar arbitration service (B-272).
 *
 * <p>Delegates all lease logic to a single {@link ActionBarArbiter} and resolves live {@link
 * Player} instances to current {@link SessionRef}s through the {@link
 * ActionBarConnectionTracker}. The single publisher re-checks, on the calling (main) thread,
 * that the session still denotes the player's current tracked connection before delegating to
 * {@code Player#sendActionBar}: still-current sends return {@link
 * ActionBarPublishResult#ACCEPTED}, offline or generation-mismatched targets return {@link
 * ActionBarPublishResult#NOT_SENT}, and a thrown {@link RuntimeException} returns {@link
 * ActionBarPublishResult#UNKNOWN}. Because the arbiter invokes the publisher synchronously on
 * the main thread, the send and the lease confirmation stay serialized.
 *
 * <p>{@link #invalidate()} stops acceptance and invalidates every lease; FuguCore calls it first
 * during disable so delayed work can never publish through a stale enable generation.
 */
public final class PaperActionBarService implements ActionBarService, ActionBarSessionResolver {
    private static final Logger LOG = Logger.getLogger(PaperActionBarService.class.getName());
    private static final LongSupplier MONOTONIC_MS =
            () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime());

    private final ActionBarConnectionTracker tracker;
    private final ActionBarArbiter arbiter;
    private final long enableGeneration;
    private volatile boolean accepting = true;

    /** Production constructor: monotonic nanoTime clock and the Bukkit primary-thread check. */
    public PaperActionBarService(ActionBarConnectionTracker tracker, long enableGeneration) {
        this(tracker, enableGeneration, defaultPublisher(tracker), MONOTONIC_MS, Bukkit::isPrimaryThread);
    }

    /** Testable constructor with an injected publisher, clock and main-thread check. */
    public PaperActionBarService(
            ActionBarConnectionTracker tracker,
            long enableGeneration,
            ActionBarPublisher publisher,
            LongSupplier nowMs,
            BooleanSupplier mainThread) {
        this.tracker = tracker;
        this.enableGeneration = enableGeneration;
        this.arbiter = new ActionBarArbiter(publisher, nowMs, mainThread, enableGeneration);
    }

    static ActionBarPublisher defaultPublisher(ActionBarConnectionTracker tracker) {
        return (session, text) -> {
            Player player;
            try {
                player = Bukkit.getPlayer(session.playerId());
            } catch (RuntimeException ex) {
                LOG.log(Level.FINE, "actionbar publish player lookup failed", ex);
                return ActionBarPublishResult.UNKNOWN;
            }
            if (player == null || !player.isOnline()) {
                return ActionBarPublishResult.NOT_SENT;
            }
            Optional<SessionRef> current = tracker.currentSession(session.playerId());
            if (current.isEmpty() || !current.get().equals(session)) {
                return ActionBarPublishResult.NOT_SENT;
            }
            try {
                player.sendActionBar(text);
                return ActionBarPublishResult.ACCEPTED;
            } catch (RuntimeException ex) {
                LOG.log(Level.FINE, "actionbar publish send failed", ex);
                return ActionBarPublishResult.UNKNOWN;
            }
        };
    }

    @Override
    public Optional<LeaseToken> show(String owner, SessionRef session, Component text, long ttlMs) {
        return arbiter.show(owner, session, text, ttlMs);
    }

    @Override
    public Optional<LeaseToken> acquire(
            String owner, SessionRef session, Component firstText, long ttlMs) {
        return arbiter.acquire(owner, session, firstText, ttlMs);
    }

    @Override
    public boolean renew(SessionRef session, LeaseToken lease, Component text) {
        return arbiter.renew(session, lease, text);
    }

    @Override
    public void release(SessionRef session, LeaseToken lease) {
        arbiter.release(session, lease);
    }

    @Override
    public void clear(SessionRef session) {
        arbiter.clear(session);
    }

    @Override
    public ActionBarStatus status(SessionRef session) {
        return arbiter.status(session);
    }

    @Override
    public Optional<SessionRef> resolveSession(Player player) {
        if (player == null || !isAccepting()) {
            return Optional.empty();
        }
        return tracker
                .currentSessionFor(player)
                .filter(ref -> ref.enableGeneration() == enableGeneration);
    }

    @Override
    public long enableGeneration() {
        return enableGeneration;
    }

    @Override
    public boolean isAccepting() {
        return accepting && !arbiter.isInvalidated();
    }

    /** Stops acceptance and invalidates all leases (called first on plugin disable). */
    public void invalidate() {
        accepting = false;
        arbiter.invalidateAll();
    }

    /** Test/diagnostic visibility into the wrapped arbiter's shutdown state. */
    boolean isInvalidated() {
        return arbiter.isInvalidated();
    }
}
