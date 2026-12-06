package dev.fugu.discord.hub.link;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.discord.hub.HubTexts;
import dev.fugu.discord.hub.identity.IdentityAdoptJoinListener;
import dev.fugu.discord.hub.identity.LinkIdentityAdopter;
import dev.fugu.identity.IdentityRegistry;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LinkGraceKickListenerTest {
    @TempDir Path temp;

    @Test
    void preventsDuplicateScheduledTasksUntilTaskCompletes() throws Exception {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("id.db"))) {
            Logger logger = Logger.getLogger("grace-test");
            AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
            DiscordLinkGate gate = new DiscordLinkGate(true, source);
            IdentityAdoptJoinListener adopt =
                    new IdentityAdoptJoinListener(
                            logger, source, new LinkIdentityAdopter(registry, logger), true);
            LinkGraceKickListener listener =
                    new LinkGraceKickListener(logger, gate, 60, adopt);

            UUID playerId = UUID.randomUUID();
            List<Runnable> tasks = new ArrayList<>();
            AtomicInteger notices = new AtomicInteger();
            AtomicInteger linkedCallbacks = new AtomicInteger();
            AtomicInteger kicks = new AtomicInteger();

            listener.evaluateOnline(
                    playerId,
                    () -> true,
                    notices::incrementAndGet,
                    linkedCallbacks::incrementAndGet,
                    kicks::incrementAndGet,
                    (task, ticks) -> {
                        assertEquals(1200L, ticks);
                        tasks.add(task);
                    });
            // Calling again while still pending must not schedule a duplicate task.
            listener.evaluateOnline(
                    playerId,
                    () -> true,
                    notices::incrementAndGet,
                    linkedCallbacks::incrementAndGet,
                    kicks::incrementAndGet,
                    (task, ticks) -> tasks.add(task));

            assertEquals(1, notices.get());
            assertEquals(1, tasks.size());
            assertTrue(listener.isScheduled(playerId));

            // Task completes while still unlinked -> kicks and clears scheduled guard.
            tasks.get(0).run();
            assertEquals(1, kicks.get());
            assertEquals(0, linkedCallbacks.get());
            assertFalse(listener.isScheduled(playerId));

            // Now link player and evaluate again -> immediately allowed without scheduling.
            source.put(playerId, "123456789012345678");
            listener.evaluateOnline(
                    playerId,
                    () -> true,
                    notices::incrementAndGet,
                    linkedCallbacks::incrementAndGet,
                    kicks::incrementAndGet,
                    (task, ticks) -> tasks.add(task));
            assertEquals(1, tasks.size());
            assertFalse(listener.isScheduled(playerId));
        }
    }

    @Test
    void linkingDuringGraceRunsOnLinkedAndClearsScheduled() throws Exception {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("id2.db"))) {
            Logger logger = Logger.getLogger("grace-test-2");
            AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
            DiscordLinkGate gate = new DiscordLinkGate(true, source);
            IdentityAdoptJoinListener adopt =
                    new IdentityAdoptJoinListener(
                            logger, source, new LinkIdentityAdopter(registry, logger), true);
            LinkGraceKickListener listener =
                    new LinkGraceKickListener(logger, gate, 30, adopt);

            UUID playerId = UUID.randomUUID();
            List<Runnable> tasks = new ArrayList<>();
            AtomicInteger linkedCallbacks = new AtomicInteger();
            AtomicInteger kicks = new AtomicInteger();

            listener.evaluateOnline(
                    playerId,
                    () -> true,
                    () -> {},
                    linkedCallbacks::incrementAndGet,
                    kicks::incrementAndGet,
                    (task, ticks) -> tasks.add(task));
            assertEquals(1, tasks.size());

            source.put(playerId, "987654321098765432");
            tasks.get(0).run();
            assertEquals(1, linkedCallbacks.get());
            assertEquals(0, kicks.get());
            assertFalse(listener.isScheduled(playerId));
        }
    }

    @Test
    void relogAfterQuitCancelsOldTaskAndKicksNewSession() throws Exception {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("id3.db"))) {
            Logger logger = Logger.getLogger("grace-test-3");
            AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
            DiscordLinkGate gate = new DiscordLinkGate(true, source);
            IdentityAdoptJoinListener adopt =
                    new IdentityAdoptJoinListener(
                            logger, source, new LinkIdentityAdopter(registry, logger), true);
            Map<UUID, Player> onlinePlayers = new ConcurrentHashMap<>();
            List<ScheduledTaskStub> scheduled = new ArrayList<>();
            LinkGraceKickListener listener =
                    new LinkGraceKickListener(
                            logger,
                            gate,
                            30,
                            adopt,
                            onlinePlayers::get,
                            (task, ticks) -> {
                                assertEquals(600L, ticks);
                                ScheduledTaskStub stub = new ScheduledTaskStub(task);
                                scheduled.add(stub);
                                return stub.cancelHandle();
                            });

            UUID playerId = UUID.randomUUID();
            AtomicBoolean p1Online = new AtomicBoolean(true);
            List<Component> p1Messages = new ArrayList<>();
            List<Component> p1Kicks = new ArrayList<>();
            Player p1 = playerProxy(playerId, p1Online, p1Messages, p1Kicks);
            onlinePlayers.put(playerId, p1);

            listener.onJoin(new PlayerJoinEvent(p1, Component.empty()));
            assertEquals(1, scheduled.size());
            assertEquals(1, p1Messages.size());
            assertTrue(listener.isScheduled(playerId));

            // Player disconnects before deadline.
            p1Online.set(false);
            onlinePlayers.remove(playerId);
            listener.onQuit(
                    new PlayerQuitEvent(
                            p1, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
            assertTrue(scheduled.get(0).cancelled.get());
            assertFalse(listener.isScheduled(playerId));

            // Player rejoins with a brand-new Player instance p2.
            AtomicBoolean p2Online = new AtomicBoolean(true);
            List<Component> p2Messages = new ArrayList<>();
            List<Component> p2Kicks = new ArrayList<>();
            Player p2 = playerProxy(playerId, p2Online, p2Messages, p2Kicks);
            onlinePlayers.put(playerId, p2);

            listener.onJoin(new PlayerJoinEvent(p2, Component.empty()));
            assertEquals(2, scheduled.size());
            assertEquals(1, p2Messages.size());
            assertTrue(listener.isScheduled(playerId));

            // New task executes and kicks live p2.
            scheduled.get(1).task.run();
            assertTrue(p1Kicks.isEmpty());
            assertEquals(1, p2Kicks.size());
            assertEquals(
                    HubTexts.LINK_KICK,
                    PlainTextComponentSerializer.plainText().serialize(p2Kicks.get(0)));
            assertFalse(listener.isScheduled(playerId));
        }
    }

    @Test
    void staleTaskFiringWhileNewSessionIsOnlineStillKicksLivePlayer() throws Exception {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("id4.db"))) {
            Logger logger = Logger.getLogger("grace-test-4");
            AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
            DiscordLinkGate gate = new DiscordLinkGate(true, source);
            IdentityAdoptJoinListener adopt =
                    new IdentityAdoptJoinListener(
                            logger, source, new LinkIdentityAdopter(registry, logger), true);
            Map<UUID, Player> onlinePlayers = new ConcurrentHashMap<>();
            List<ScheduledTaskStub> scheduled = new ArrayList<>();
            LinkGraceKickListener listener =
                    new LinkGraceKickListener(
                            logger,
                            gate,
                            30,
                            adopt,
                            onlinePlayers::get,
                            (task, ticks) -> {
                                ScheduledTaskStub stub = new ScheduledTaskStub(task);
                                scheduled.add(stub);
                                return stub.cancelHandle();
                            });

            UUID playerId = UUID.randomUUID();
            AtomicBoolean p1Online = new AtomicBoolean(true);
            List<Component> p1Kicks = new ArrayList<>();
            Player p1 = playerProxy(playerId, p1Online, new ArrayList<>(), p1Kicks);
            onlinePlayers.put(playerId, p1);
            listener.onJoin(new PlayerJoinEvent(p1, Component.empty()));

            p1Online.set(false);
            AtomicBoolean p2Online = new AtomicBoolean(true);
            List<Component> p2Kicks = new ArrayList<>();
            Player p2 = playerProxy(playerId, p2Online, new ArrayList<>(), p2Kicks);
            onlinePlayers.put(playerId, p2);

            // Even if old task T1 somehow runs after p1 went offline, it looks up live p2.
            scheduled.get(0).task.run();
            assertTrue(p1Kicks.isEmpty());
            assertEquals(1, p2Kicks.size());
            assertFalse(listener.isScheduled(playerId));
        }
    }

    @Test
    void linkingBeforeDeadlineAdoptsLivePlayerWithoutKicking() throws Exception {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("id5.db"))) {
            Logger logger = Logger.getLogger("grace-test-5");
            AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
            DiscordLinkGate gate = new DiscordLinkGate(true, source);
            LinkIdentityAdopter adopter = new LinkIdentityAdopter(registry, logger);
            IdentityAdoptJoinListener adopt =
                    new IdentityAdoptJoinListener(logger, source, adopter, true);
            Map<UUID, Player> onlinePlayers = new ConcurrentHashMap<>();
            List<ScheduledTaskStub> scheduled = new ArrayList<>();
            LinkGraceKickListener listener =
                    new LinkGraceKickListener(
                            logger,
                            gate,
                            30,
                            adopt,
                            onlinePlayers::get,
                            (task, ticks) -> {
                                ScheduledTaskStub stub = new ScheduledTaskStub(task);
                                scheduled.add(stub);
                                return stub.cancelHandle();
                            });

            UUID playerId = UUID.randomUUID();
            AtomicBoolean p1Online = new AtomicBoolean(true);
            Player p1 = playerProxy(playerId, p1Online, new ArrayList<>(), new ArrayList<>());
            onlinePlayers.put(playerId, p1);
            listener.onJoin(new PlayerJoinEvent(p1, Component.empty()));

            p1Online.set(false);
            listener.onQuit(
                    new PlayerQuitEvent(
                            p1, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));

            AtomicBoolean p2Online = new AtomicBoolean(true);
            List<Component> p2Messages = new ArrayList<>();
            List<Component> p2Kicks = new ArrayList<>();
            Player p2 = playerProxy(playerId, p2Online, p2Messages, p2Kicks);
            onlinePlayers.put(playerId, p2);
            listener.onJoin(new PlayerJoinEvent(p2, Component.empty()));

            source.put(playerId, "555666777888999000");
            scheduled.get(1).task.run();

            assertTrue(p2Kicks.isEmpty());
            assertEquals(2, p2Messages.size());
            assertEquals(
                    HubTexts.LINK_OK,
                    PlainTextComponentSerializer.plainText().serialize(p2Messages.get(1)));
            assertTrue(adopter.resolveMinecraft(playerId).isPresent());
            assertFalse(listener.isScheduled(playerId));
        }
    }

    private static Player playerProxy(
            UUID id, AtomicBoolean online, List<Component> messages, List<Component> kicks) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            return switch (name) {
                                case "getUniqueId" -> id;
                                case "isOnline" -> online.get();
                                case "sendMessage" -> {
                                    if (args != null && args.length == 1 && args[0] instanceof Component c) {
                                        messages.add(c);
                                    }
                                    yield null;
                                }
                                case "kick" -> {
                                    if (args != null && args.length >= 1 && args[0] instanceof Component c) {
                                        kicks.add(c);
                                    }
                                    yield null;
                                }
                                case "equals" -> args != null && args.length == 1 && proxy == args[0];
                                case "hashCode" -> System.identityHashCode(proxy);
                                case "toString" -> "PlayerStub[" + id + "]";
                                default -> null;
                            };
                        });
    }

    private static final class ScheduledTaskStub {
        final Runnable task;
        final AtomicBoolean cancelled = new AtomicBoolean(false);

        ScheduledTaskStub(Runnable task) {
            this.task = task;
        }

        Runnable cancelHandle() {
            return () -> cancelled.set(true);
        }
    }
}
