package dev.fugu.paper.actionbar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.actionbar.SessionRef;
import java.lang.reflect.Proxy;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class ActionBarConnectionTrackerTest {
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
                                    default -> null;
                                });
    }

    @Test
    void joinsGetMonotonicallyIncreasingGenerationsAcrossPlayers() {
        ActionBarConnectionTracker tracker = new ActionBarConnectionTracker(9L);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();

        var first = tracker.onJoin(a, fakePlayer(a));
        var second = tracker.onJoin(b, fakePlayer(b));
        var third = tracker.onJoin(a, fakePlayer(a));

        assertEquals(1L, first.session().loginGeneration());
        assertEquals(2L, second.session().loginGeneration());
        assertEquals(3L, third.session().loginGeneration());
        assertEquals(9L, third.session().enableGeneration());
        assertTrue(first.displaced().isEmpty());
        assertTrue(second.displaced().isEmpty());
        // Re-joining the same UUID displaces the earlier session reference.
        assertEquals(Optional.of(first.session()), third.displaced());
    }

    @Test
    void quitOnlyEndsSessionForTheTrackedInstance() {
        ActionBarConnectionTracker tracker = new ActionBarConnectionTracker(1L);
        UUID id = UUID.randomUUID();
        Player joined = fakePlayer(id);
        Player sameUuidOtherInstance = fakePlayer(id);
        SessionRef session = tracker.onJoin(id, joined).session();

        // Delayed quit carrying a stale instance must not end the current session.
        assertTrue(tracker.onQuit(id, sameUuidOtherInstance).isEmpty());
        assertEquals(Optional.of(session), tracker.currentSession(id));

        assertEquals(Optional.of(session), tracker.onQuit(id, joined));
        assertTrue(tracker.currentSession(id).isEmpty());
        assertTrue(tracker.onQuit(id, joined).isEmpty());
    }

    @Test
    void currentSessionForRequiresInstanceIdentity() {
        ActionBarConnectionTracker tracker = new ActionBarConnectionTracker(1L);
        UUID id = UUID.randomUUID();
        Player joined = fakePlayer(id);
        SessionRef session = tracker.onJoin(id, joined).session();

        assertEquals(Optional.of(session), tracker.currentSessionFor(joined));
        assertTrue(tracker.currentSessionFor(fakePlayer(id)).isEmpty());
        assertTrue(tracker.currentSessionFor(null).isEmpty());
        assertTrue(tracker.currentSession(null).isEmpty());
        assertTrue(tracker.onQuit(null, joined).isEmpty());
        assertTrue(tracker.onQuit(id, null).isEmpty());
    }

    @Test
    void invalidateAllClearsSessionsButGenerationsKeepIncreasing() {
        ActionBarConnectionTracker tracker = new ActionBarConnectionTracker(1L);
        UUID id = UUID.randomUUID();
        tracker.onJoin(id, fakePlayer(id));

        tracker.invalidateAll();

        assertTrue(tracker.currentSession(id).isEmpty());
        assertEquals(2L, tracker.onJoin(id, fakePlayer(id)).session().loginGeneration());
    }
}
