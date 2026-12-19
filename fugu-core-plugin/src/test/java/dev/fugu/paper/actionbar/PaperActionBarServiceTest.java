package dev.fugu.paper.actionbar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.actionbar.ActionBarPublishResult;
import dev.fugu.api.actionbar.ActionBarPublisher;
import dev.fugu.api.actionbar.ActionBarStatus;
import dev.fugu.api.actionbar.LeaseToken;
import dev.fugu.api.actionbar.SessionRef;
import java.lang.reflect.Proxy;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class PaperActionBarServiceTest {
    private static final long ENABLE_GEN = 5L;

    private static Player fakePlayer(UUID uuid) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxyRef, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> uuid;
                                    case "getName" -> "tester";
                                    case "isOnline" -> true;
                                    case "equals" -> proxyRef == args[0];
                                    case "hashCode" -> System.identityHashCode(proxyRef);
                                    default -> {
                                        Class<?> type = method.getReturnType();
                                        if (type == boolean.class) {
                                            yield false;
                                        }
                                        if (type == int.class) {
                                            yield 0;
                                        }
                                        if (type == long.class) {
                                            yield 0L;
                                        }
                                        yield null;
                                    }
                                });
    }

    private static PaperActionBarService serviceWith(
            ActionBarConnectionTracker tracker, ActionBarPublisher publisher, AtomicLong now) {
        return new PaperActionBarService(tracker, ENABLE_GEN, publisher, now::get, () -> true);
    }

    @Test
    void delegatesShowRenewReleaseToArbiter() {
        AtomicLong now = new AtomicLong(0L);
        ActionBarConnectionTracker tracker = new ActionBarConnectionTracker(ENABLE_GEN);
        UUID id = UUID.randomUUID();
        Player player = fakePlayer(id);
        SessionRef session = tracker.onJoin(id, player).session();
        PaperActionBarService service =
                serviceWith(tracker, (s, text) -> ActionBarPublishResult.ACCEPTED, now);

        LeaseToken token =
                service.show("FuguCore", session, Component.text("hi"), 2_000L).orElseThrow();
        ActionBarStatus active = service.status(session);
        assertEquals(ActionBarStatus.State.ACTIVE, active.state());
        assertEquals("FuguCore", active.owner());

        assertTrue(service.renew(session, token, Component.text("hi2")));

        service.release(session, token);
        assertEquals(ActionBarStatus.State.NONE, service.status(session).state());
    }

    @Test
    void publisherNotSentAndUnknownSemanticsFlowThrough() {
        AtomicLong now = new AtomicLong(0L);
        ActionBarConnectionTracker tracker = new ActionBarConnectionTracker(ENABLE_GEN);
        UUID id = UUID.randomUUID();
        SessionRef session = tracker.onJoin(id, fakePlayer(id)).session();

        PaperActionBarService notSent =
                serviceWith(tracker, (s, text) -> ActionBarPublishResult.NOT_SENT, now);
        assertTrue(notSent.show("FuguCore", session, Component.text("x"), 1_000L).isEmpty());
        assertEquals(ActionBarStatus.State.NONE, notSent.status(session).state());

        PaperActionBarService unknown =
                serviceWith(tracker, (s, text) -> ActionBarPublishResult.UNKNOWN, now);
        assertTrue(unknown.show("FuguCore", session, Component.text("x"), 1_000L).isEmpty());
        assertEquals(ActionBarStatus.State.UNAVAILABLE, unknown.status(session).state());
    }

    @Test
    void defaultPublisherFailsClosedWithoutServer() {
        // Bukkit.getPlayer without a running server cannot confirm a send: UNKNOWN, never ACCEPTED.
        ActionBarConnectionTracker tracker = new ActionBarConnectionTracker(ENABLE_GEN);
        ActionBarPublisher publisher = PaperActionBarService.defaultPublisher(tracker);
        SessionRef session = new SessionRef(UUID.randomUUID(), 1L, ENABLE_GEN);
        assertEquals(
                ActionBarPublishResult.UNKNOWN, publisher.publish(session, Component.text("x")));
    }

    @Test
    void resolveSessionRequiresTrackedInstanceAndMatchingEnableGeneration() {
        ActionBarConnectionTracker tracker = new ActionBarConnectionTracker(ENABLE_GEN);
        UUID id = UUID.randomUUID();
        Player tracked = fakePlayer(id);
        tracker.onJoin(id, tracked);
        PaperActionBarService service =
                serviceWith(tracker, (s, t) -> ActionBarPublishResult.ACCEPTED, new AtomicLong());

        Optional<SessionRef> resolved = service.resolveSession(tracked);
        assertTrue(resolved.isPresent());
        assertEquals(ENABLE_GEN, resolved.get().enableGeneration());
        assertEquals(id, resolved.get().playerId());

        // Same UUID but a different Player instance (stale connection object) is rejected.
        assertTrue(service.resolveSession(fakePlayer(id)).isEmpty());
        assertTrue(service.resolveSession(null).isEmpty());
        assertTrue(service.resolveSession(fakePlayer(UUID.randomUUID())).isEmpty());

        // Tracker minted under another enable generation never resolves through this service.
        ActionBarConnectionTracker foreignTracker = new ActionBarConnectionTracker(ENABLE_GEN + 1L);
        Player foreignPlayer = fakePlayer(id);
        foreignTracker.onJoin(id, foreignPlayer);
        PaperActionBarService foreignService =
                serviceWith(foreignTracker, (s, t) -> ActionBarPublishResult.ACCEPTED, new AtomicLong());
        assertTrue(foreignService.resolveSession(foreignPlayer).isEmpty());
    }

    @Test
    void invalidateStopsAcceptanceAndDropsExistingLease() {
        AtomicLong now = new AtomicLong(0L);
        ActionBarConnectionTracker tracker = new ActionBarConnectionTracker(ENABLE_GEN);
        UUID id = UUID.randomUUID();
        Player player = fakePlayer(id);
        SessionRef session = tracker.onJoin(id, player).session();
        PaperActionBarService service =
                serviceWith(tracker, (s, t) -> ActionBarPublishResult.ACCEPTED, now);
        assertTrue(service.show("FuguCore", session, Component.text("x"), 5_000L).isPresent());

        service.invalidate();

        assertFalse(service.isAccepting());
        assertTrue(service.isInvalidated());
        assertTrue(service.resolveSession(player).isEmpty());
        assertTrue(service.show("FuguCore", session, Component.text("y"), 1_000L).isEmpty());
        assertEquals(ActionBarStatus.State.UNAVAILABLE, service.status(session).state());
        assertEquals(ENABLE_GEN, service.enableGeneration());
    }
}
