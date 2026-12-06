package dev.fugu.discord.hub.link;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.discord.hub.identity.IdentityAdoptJoinListener;
import dev.fugu.discord.hub.identity.LinkIdentityAdopter;
import dev.fugu.identity.IdentityRegistry;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-134: Japanese grace/onboarding messages, offline notice, quit cancellation. */
class LinkGraceKickListenerTest {
    @TempDir Path temp;

    private IdentityRegistry registry;
    private AllowlistDiscordLinkSource links;
    private DiscordLinkGate gate;
    private IdentityAdoptJoinListener adopt;
    private FakeSession session;

    @BeforeEach
    void setUp() {
        registry = new IdentityRegistry(temp.resolve("identity.db"));
        links = new AllowlistDiscordLinkSource();
        gate = new DiscordLinkGate(true, links);
        adopt =
                new IdentityAdoptJoinListener(
                        Logger.getLogger("test"),
                        links,
                        new LinkIdentityAdopter(registry, Logger.getLogger("test")),
                        false);
        session = new FakeSession();
    }

    @AfterEach
    void tearDown() {
        registry.close();
    }

    private LinkGraceKickListener listener(boolean offline) {
        return new LinkGraceKickListener(
                Logger.getLogger("test"),
                gate,
                30,
                adopt,
                () -> offline,
                session);
    }

    @Test
    void unlinkedJoinGetsJapaneseOnboardingAndSchedulesOneKick() {
        LinkGraceKickListener listener = listener(false);
        UUID id = UUID.randomUUID();
        listener.enforce(id);

        assertEquals(List.of(LinkMessages.onboarding(30)), session.sent);
        assertTrue(listener.hasPending(id));
        assertEquals(1, session.tasks.size());
        assertTrue(LinkMessages.onboarding(30).contains("/discord link"));
        assertFalse(LinkMessages.onboarding(30).contains("Discord link required"));
    }

    @Test
    void discordOfflineShowsDedicatedJapaneseNotice() {
        LinkGraceKickListener listener = listener(true);
        listener.enforce(UUID.randomUUID());
        assertEquals(List.of(LinkMessages.SERVICE_UNAVAILABLE), session.sent);
    }

    @Test
    void reEnforceCancelsPreviousTask() {
        LinkGraceKickListener listener = listener(false);
        UUID id = UUID.randomUUID();
        listener.enforce(id);
        long first = session.tasks.keySet().iterator().next();
        listener.enforce(id);

        assertEquals(List.of(first), session.cancelled);
        assertEquals(1, listener.pendingCount());
        assertEquals(2, session.scheduledCount);
    }

    @Test
    void linkedWithinGraceGetsCompletionCardAndIsAdopted() {
        LinkGraceKickListener listener = listener(false);
        UUID id = UUID.randomUUID();
        listener.enforce(id);
        links.put(id, "123456789012345678");

        session.runAll();

        assertTrue(session.sent.contains(LinkMessages.COMPLETED));
        assertTrue(session.kicked.isEmpty());
        assertTrue(registry.findByPrincipal("mc:" + id).isPresent());
        assertEquals(
                registry.findByPrincipal("mc:" + id).orElseThrow(),
                registry.findByPrincipal("discord:123456789012345678").orElseThrow());
    }

    @Test
    void stillUnlinkedAfterGraceKicksInJapanese() {
        LinkGraceKickListener listener = listener(false);
        UUID id = UUID.randomUUID();
        listener.enforce(id);

        session.runAll();

        assertEquals(List.of(LinkMessages.KICK_REQUIRED), session.kicked);
        assertFalse(listener.hasPending(id));
        assertTrue(LinkMessages.KICK_REQUIRED.contains("/discord link"));
    }

    @Test
    void quitCancelsReservedKickTask() {
        LinkGraceKickListener listener = listener(false);
        UUID id = UUID.randomUUID();
        listener.enforce(id);
        long taskId = session.tasks.keySet().iterator().next();

        listener.cancelPending(id);

        assertEquals(List.of(taskId), session.cancelled);
        assertEquals(0, listener.pendingCount());
        session.runAll();
        assertTrue(session.kicked.isEmpty());
    }

    /** Test double: no Bukkit server, records messages/tasks. */
    private static final class FakeSession implements LinkGraceKickListener.Session {
        private final Map<UUID, Boolean> online = new LinkedHashMap<>();
        private final List<String> sent = new ArrayList<>();
        private final List<String> kicked = new ArrayList<>();
        private final Map<Long, Runnable> tasks = new LinkedHashMap<>();
        private final List<Long> cancelled = new ArrayList<>();
        private long nextTaskId = 1;
        private int scheduledCount;

        @Override
        public boolean isOnline(UUID playerId) {
            return online.getOrDefault(playerId, true);
        }

        @Override
        public void send(UUID playerId, Component message) {
            sent.add(plain(message));
        }

        @Override
        public void kick(UUID playerId, Component message) {
            kicked.add(plain(message));
            online.put(playerId, false);
        }

        @Override
        public long schedule(long delayTicks, Runnable task) {
            long id = nextTaskId++;
            scheduledCount++;
            tasks.put(id, task);
            return id;
        }

        @Override
        public void cancel(long taskId) {
            cancelled.add(taskId);
            tasks.remove(taskId);
        }

        private void runAll() {
            List<Runnable> pending = new ArrayList<>(tasks.values());
            tasks.clear();
            pending.forEach(Runnable::run);
        }

        private static String plain(Component component) {
            return PlainTextComponentSerializer.plainText().serialize(component);
        }
    }
}
