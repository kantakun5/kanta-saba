package dev.fugu.paper.actionbar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.actionbar.ActionBarPublishResult;
import dev.fugu.api.actionbar.ActionBarStatus;
import dev.fugu.api.actionbar.SessionRef;
import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;

class ActionBarQuitListenerTest {
    private static final long ENABLE_GEN = 4L;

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

    private record Fixture(
            ActionBarConnectionTracker tracker, PaperActionBarService service, ActionBarQuitListener listener) {}

    private static Fixture fixtureWithClock(AtomicLong now) {
        ActionBarConnectionTracker tracker = new ActionBarConnectionTracker(ENABLE_GEN);
        PaperActionBarService service =
                new PaperActionBarService(
                        tracker,
                        ENABLE_GEN,
                        (s, t) -> ActionBarPublishResult.ACCEPTED,
                        now::get,
                        () -> true);
        return new Fixture(tracker, service, new ActionBarQuitListener(tracker, service));
    }

    @Test
    void quitClearsOnlyTheExitedConnectionGeneration() {
        Fixture f = fixtureWithClock(new AtomicLong(0L));
        UUID id = UUID.randomUUID();
        Player firstConnection = fakePlayer(id);

        f.listener().onJoin(new PlayerJoinEvent(firstConnection, Component.text("join")));
        SessionRef firstSession = f.service().resolveSession(firstConnection).orElseThrow();
        assertTrue(
                f.service()
                        .show("FuguCombat", firstSession, Component.text("A"), 60_000L)
                        .isPresent());
        assertEquals(ActionBarStatus.State.ACTIVE, f.service().status(firstSession).state());

        f.listener().onQuit(new PlayerQuitEvent(firstConnection, Component.text("quit")));
        assertEquals(ActionBarStatus.State.NONE, f.service().status(firstSession).state());
        assertTrue(f.service().resolveSession(firstConnection).isEmpty());

        // Reconnect (new instance + generation), lease again, then a delayed quit event for the
        // FIRST connection arrives: the new connection's lease must survive.
        Player secondConnection = fakePlayer(id);
        f.listener().onJoin(new PlayerJoinEvent(secondConnection, Component.text("join2")));
        SessionRef secondSession = f.service().resolveSession(secondConnection).orElseThrow();
        assertTrue(secondSession.loginGeneration() > firstSession.loginGeneration());
        assertTrue(
                f.service()
                        .show("FuguCooking", secondSession, Component.text("B"), 60_000L)
                        .isPresent());

        f.listener().onQuit(new PlayerQuitEvent(firstConnection, Component.text("late quit")));
        ActionBarStatus status = f.service().status(secondSession);
        assertEquals(ActionBarStatus.State.ACTIVE, status.state());
        assertEquals("FuguCooking", status.owner());
    }

    @Test
    void rejoinWithoutQuitClearsDisplacedLease() {
        Fixture f = fixtureWithClock(new AtomicLong(0L));
        UUID id = UUID.randomUUID();
        Player firstConnection = fakePlayer(id);
        f.listener().onJoin(new PlayerJoinEvent(firstConnection, Component.text("join")));
        SessionRef firstSession = f.service().resolveSession(firstConnection).orElseThrow();
        assertTrue(
                f.service().show("FuguCombat", firstSession, Component.text("A"), 60_000L).isPresent());

        Player secondConnection = fakePlayer(id);
        f.listener().onJoin(new PlayerJoinEvent(secondConnection, Component.text("rejoin")));

        assertEquals(ActionBarStatus.State.NONE, f.service().status(firstSession).state());
    }
}
