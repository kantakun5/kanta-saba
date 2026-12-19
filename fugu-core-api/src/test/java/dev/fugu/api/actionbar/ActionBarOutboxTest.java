package dev.fugu.api.actionbar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ActionBarOutboxTest {
    private static final long ENABLE_GEN = 3L;

    private UUID playerUuid;
    private SessionRef session;
    private FakePlayer player;
    private Plugin canonicalPlugin;
    private FakeCanonicalService service;

    /** Records sendActionBar calls so tests can prove Outbox never falls back to direct sends. */
    private static final class FakePlayer {
        private final Player proxy;
        private final AtomicInteger directSends = new AtomicInteger();

        FakePlayer(UUID uuid) {
            this.proxy =
                    (Player)
                            Proxy.newProxyInstance(
                                    Player.class.getClassLoader(),
                                    new Class<?>[] {Player.class},
                                    (proxyRef, method, args) ->
                                            switch (method.getName()) {
                                                case "getUniqueId" -> uuid;
                                                case "getName" -> "tester";
                                                case "isOnline" -> true;
                                                case "sendActionBar" -> {
                                                    directSends.incrementAndGet();
                                                    yield null;
                                                }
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
    }

    private static final class FakeCanonicalService
            implements ActionBarService, ActionBarSessionResolver {
        private Optional<SessionRef> sessionToResolve = Optional.empty();
        private boolean accepting = true;
        private long generation = ENABLE_GEN;
        private RuntimeException toThrow;
        private Optional<LeaseToken> showResult = Optional.empty();
        private Optional<LeaseToken> acquireResult = Optional.empty();
        private boolean renewResult;
        private ActionBarStatus statusResult = ActionBarStatus.unavailable();
        private int showCalls;
        private int acquireCalls;
        private int renewCalls;
        private int releaseCalls;
        private int statusCalls;
        private int resolveCalls;
        private String lastOwner;
        private Component lastText;
        private SessionRef lastSession;
        private long lastTtl = Long.MIN_VALUE;

        private void maybeThrow() {
            if (toThrow != null) {
                throw toThrow;
            }
        }

        @Override
        public Optional<LeaseToken> show(String owner, SessionRef s, Component text, long ttlMs) {
            showCalls++;
            lastOwner = owner;
            lastSession = s;
            lastText = text;
            lastTtl = ttlMs;
            maybeThrow();
            return showResult;
        }

        @Override
        public Optional<LeaseToken> acquire(String owner, SessionRef s, Component text, long ttlMs) {
            acquireCalls++;
            lastOwner = owner;
            lastSession = s;
            lastText = text;
            lastTtl = ttlMs;
            maybeThrow();
            return acquireResult;
        }

        @Override
        public boolean renew(SessionRef s, LeaseToken lease, Component text) {
            renewCalls++;
            lastSession = s;
            lastText = text;
            maybeThrow();
            return renewResult;
        }

        @Override
        public void release(SessionRef s, LeaseToken lease) {
            releaseCalls++;
            lastSession = s;
            maybeThrow();
        }

        @Override
        public void clear(SessionRef s) {
            lastSession = s;
        }

        @Override
        public ActionBarStatus status(SessionRef s) {
            statusCalls++;
            lastSession = s;
            maybeThrow();
            return statusResult;
        }

        @Override
        public Optional<SessionRef> resolveSession(Player p) {
            resolveCalls++;
            maybeThrow();
            return sessionToResolve;
        }

        @Override
        public long enableGeneration() {
            return generation;
        }

        @Override
        public boolean isAccepting() {
            return accepting;
        }
    }

    /** Service fake without the resolver bridge: verification must reject it. */
    private static final class ResolverlessService implements ActionBarService {
        @Override
        public Optional<LeaseToken> show(String owner, SessionRef s, Component text, long ttlMs) {
            return Optional.empty();
        }

        @Override
        public Optional<LeaseToken> acquire(String owner, SessionRef s, Component text, long ttlMs) {
            return Optional.empty();
        }

        @Override
        public boolean renew(SessionRef s, LeaseToken lease, Component text) {
            return false;
        }

        @Override
        public void release(SessionRef s, LeaseToken lease) {}

        @Override
        public void clear(SessionRef s) {}

        @Override
        public ActionBarStatus status(SessionRef s) {
            return ActionBarStatus.unavailable();
        }
    }

    @BeforeEach
    void setUp() {
        playerUuid = UUID.randomUUID();
        session = new SessionRef(playerUuid, 1L, ENABLE_GEN);
        player = new FakePlayer(playerUuid);
        canonicalPlugin = fakePlugin(true);
        service = new FakeCanonicalService();
        service.sessionToResolve = Optional.of(session);
    }

    @AfterEach
    void tearDown() {
        ActionBarProviderVerifier.resetLookupForTests();
    }

    private static Plugin fakePlugin(boolean enabled) {
        return fakePlugin(Plugin.class.getClassLoader(), enabled);
    }

    private static Plugin fakePlugin(ClassLoader loader, boolean enabled) {
        return (Plugin)
                Proxy.newProxyInstance(
                        loader,
                        new Class<?>[] {Plugin.class},
                        (proxyRef, method, args) ->
                                switch (method.getName()) {
                                    case "getName" -> "FuguCore";
                                    case "isEnabled" -> enabled;
                                    case "equals" -> proxyRef == args[0];
                                    case "hashCode" -> System.identityHashCode(proxyRef);
                                    default -> null;
                                });
    }

    private static RegisteredServiceProvider<ActionBarService> rsp(
            ActionBarService provider, Plugin plugin) {
        return new RegisteredServiceProvider<>(
                ActionBarService.class, provider, ServicePriority.Highest, plugin);
    }

    private void installLookup(
            List<RegisteredServiceProvider<ActionBarService>> registrations, Plugin canonical) {
        ActionBarProviderVerifier.setLookupForTests(
                new ActionBarProviderVerifier.Lookup() {
                    @Override
                    public List<RegisteredServiceProvider<ActionBarService>> registrations() {
                        return registrations;
                    }

                    @Override
                    public Plugin canonicalPlugin() {
                        return canonical;
                    }
                });
    }

    private void installValid() {
        installLookup(List.of(rsp(service, canonicalPlugin)), canonicalPlugin);
    }

    @Test
    void unregisteredServiceSendsNothingAndNeverFallsBack() {
        installLookup(List.of(), canonicalPlugin);

        assertTrue(ActionBarOutbox.show("FuguCombat", player.proxy, Component.text("x")).isEmpty());
        assertTrue(
                ActionBarOutbox.show("FuguCombat", player.proxy, Component.text("x"), 1_000L)
                        .isEmpty());
        assertTrue(
                ActionBarOutbox.acquire("FuguCombat", player.proxy, Component.text("x"), 1_000L)
                        .isEmpty());
        assertFalse(
                ActionBarOutbox.renew(
                        player.proxy,
                        LeaseToken.issue(session, "FuguCombat"),
                        Component.text("y")));
        ActionBarOutbox.release(player.proxy, LeaseToken.issue(session, "FuguCombat"));
        assertEquals(ActionBarStatus.State.UNAVAILABLE, ActionBarOutbox.status(player.proxy).state());
        assertEquals(0, player.directSends.get());
    }

    @Test
    void duplicateRegistrationsAreRejected() {
        installLookup(
                List.of(rsp(service, canonicalPlugin), rsp(service, canonicalPlugin)),
                canonicalPlugin);
        assertTrue(ActionBarOutbox.show("FuguCombat", player.proxy, Component.text("x")).isEmpty());
        assertEquals(ActionBarStatus.State.UNAVAILABLE, ActionBarOutbox.status(player.proxy).state());
        assertEquals(0, player.directSends.get());
    }

    @Test
    void foreignRegistrantAndDisabledCanonicalPluginAreRejected() {
        Plugin foreign = fakePlugin(true);
        installLookup(List.of(rsp(service, foreign)), canonicalPlugin);
        assertTrue(ActionBarOutbox.show("FuguCombat", player.proxy, Component.text("x")).isEmpty());

        installLookup(List.of(rsp(service, canonicalPlugin)), fakePlugin(false));
        assertTrue(ActionBarOutbox.show("FuguCombat", player.proxy, Component.text("x")).isEmpty());
        assertEquals(0, player.directSends.get());
    }

    @Test
    void disabledCanonicalPluginWithSameRegistrantInstanceIsRejected() {
        // Same instance as registrant and canonical, so the identity check passes and
        // only the isEnabled branch can reject this registration.
        Plugin disabled = fakePlugin(false);
        installLookup(List.of(rsp(service, disabled)), disabled);

        assertTrue(
                ActionBarProviderVerifier.verify(List.of(rsp(service, disabled)), disabled)
                        .isEmpty());
        assertTrue(ActionBarOutbox.show("FuguCombat", player.proxy, Component.text("x")).isEmpty());
        assertEquals(ActionBarStatus.State.UNAVAILABLE, ActionBarOutbox.status(player.proxy).state());
        assertEquals(0, service.showCalls);
        assertEquals(0, player.directSends.get());
    }

    @Test
    void classloaderMismatchBetweenProviderAndCanonicalPluginIsRejected() {
        // Canonical plugin proxy defined by a child class loader, while the provider
        // class is loaded by the test class loader: identity and enabled checks pass,
        // so only the classloader branch can reject this registration.
        ClassLoader foreignLoader =
                new URLClassLoader(new URL[0], Plugin.class.getClassLoader());
        Plugin foreignLoaderPlugin = fakePlugin(foreignLoader, true);
        assertNotSame(
                service.getClass().getClassLoader(),
                foreignLoaderPlugin.getClass().getClassLoader());
        installLookup(List.of(rsp(service, foreignLoaderPlugin)), foreignLoaderPlugin);

        assertTrue(
                ActionBarProviderVerifier.verify(
                                List.of(rsp(service, foreignLoaderPlugin)), foreignLoaderPlugin)
                        .isEmpty());
        assertTrue(ActionBarOutbox.show("FuguCombat", player.proxy, Component.text("x")).isEmpty());
        assertEquals(0, service.showCalls);
        assertEquals(0, player.directSends.get());
    }

    @Test
    void providerWithoutResolverBridgeOrNotAcceptingIsRejected() {
        installLookup(
                List.of(rsp(new ResolverlessService(), canonicalPlugin)), canonicalPlugin);
        assertTrue(ActionBarOutbox.show("FuguCombat", player.proxy, Component.text("x")).isEmpty());

        service.accepting = false;
        installValid();
        assertTrue(ActionBarOutbox.show("FuguCombat", player.proxy, Component.text("x")).isEmpty());
        assertEquals(0, player.directSends.get());
    }

    @Test
    void nullPlayerAndUnresolvableSessionFailClosed() {
        installValid();
        assertTrue(ActionBarOutbox.show("FuguCombat", null, Component.text("x")).isEmpty());
        assertFalse(
                ActionBarOutbox.renew(null, LeaseToken.issue(session, "o"), Component.text("x")));
        assertEquals(ActionBarStatus.State.UNAVAILABLE, ActionBarOutbox.status(null).state());
        ActionBarOutbox.release(null, LeaseToken.issue(session, "o"));

        service.sessionToResolve = Optional.empty();
        assertTrue(ActionBarOutbox.show("FuguCombat", player.proxy, Component.text("x")).isEmpty());
        assertEquals(
                ActionBarStatus.State.UNAVAILABLE, ActionBarOutbox.status(player.proxy).state());
        assertEquals(0, player.directSends.get());
    }

    @Test
    void sessionForAnotherPlayerOrStaleGenerationIsRejected() {
        installValid();
        service.sessionToResolve =
                Optional.of(new SessionRef(UUID.randomUUID(), 1L, ENABLE_GEN));
        assertTrue(ActionBarOutbox.show("FuguCombat", player.proxy, Component.text("x")).isEmpty());

        service.sessionToResolve =
                Optional.of(new SessionRef(playerUuid, 1L, ENABLE_GEN + 1L));
        assertTrue(ActionBarOutbox.show("FuguCombat", player.proxy, Component.text("x")).isEmpty());
        assertEquals(0, service.showCalls);
        assertEquals(0, player.directSends.get());
    }

    @Test
    void successfulCallsDelegateWithResolvedSession() {
        installValid();
        LeaseToken token = LeaseToken.issue(session, "FuguCombat");
        service.showResult = Optional.of(token);
        service.acquireResult = Optional.of(token);
        service.renewResult = true;
        service.statusResult = ActionBarStatus.active("FuguCombat", "L-9", 123L);

        assertEquals(
                Optional.of(token),
                ActionBarOutbox.show("FuguCombat", player.proxy, Component.text("hi")));
        assertEquals(1, service.showCalls);
        assertEquals(session, service.lastSession);
        assertEquals(ActionBarArbiter.DEFAULT_DURATION_MS, service.lastTtl);

        assertEquals(
                Optional.of(token),
                ActionBarOutbox.show("FuguCombat", player.proxy, Component.text("hi"), 777L));
        assertEquals(777L, service.lastTtl);

        assertEquals(
                Optional.of(token),
                ActionBarOutbox.acquire("FuguCombat", player.proxy, Component.text("spin"), 3_000L));
        assertEquals(1, service.acquireCalls);
        assertEquals(3_000L, service.lastTtl);

        assertTrue(ActionBarOutbox.renew(player.proxy, token, Component.text("again")));
        assertEquals(1, service.renewCalls);

        ActionBarOutbox.release(player.proxy, token);
        assertEquals(1, service.releaseCalls);

        assertEquals(
                ActionBarStatus.active("FuguCombat", "L-9", 123L),
                ActionBarOutbox.status(player.proxy));
        assertEquals(1, service.statusCalls);
        assertEquals(0, player.directSends.get());
    }

    @Test
    void serviceExceptionsDoNotPropagateToCaller() {
        installValid();
        service.toThrow = new IllegalStateException("boom");
        LeaseToken token = LeaseToken.issue(session, "FuguCombat");

        assertTrue(ActionBarOutbox.show("FuguCombat", player.proxy, Component.text("x")).isEmpty());
        assertTrue(
                ActionBarOutbox.acquire("FuguCombat", player.proxy, Component.text("x"), 1_000L)
                        .isEmpty());
        assertFalse(ActionBarOutbox.renew(player.proxy, token, Component.text("x")));
        ActionBarOutbox.release(player.proxy, token); // must not throw
        assertEquals(ActionBarStatus.State.UNAVAILABLE, ActionBarOutbox.status(player.proxy).state());
        assertEquals(0, player.directSends.get());
    }

    @Test
    void verifierRequiresCanonicalIdentityAndSingleRegistration() {
        // Direct pure-logic checks of the verification core.
        assertTrue(ActionBarProviderVerifier.verify(null, canonicalPlugin).isEmpty());
        assertTrue(ActionBarProviderVerifier.verify(List.of(), canonicalPlugin).isEmpty());
        assertTrue(
                ActionBarProviderVerifier.verify(
                                List.of(rsp(service, canonicalPlugin)), null)
                        .isEmpty());
        assertTrue(
                ActionBarProviderVerifier.verify(
                                List.of(rsp(service, fakePlugin(true))), canonicalPlugin)
                        .isEmpty());

        var verified =
                ActionBarProviderVerifier.verify(
                        List.of(rsp(service, canonicalPlugin)), canonicalPlugin);
        assertTrue(verified.isPresent());
        assertSame(service, verified.get().service());
        assertSame(service, verified.get().resolver());
        assertEquals(ENABLE_GEN, verified.get().enableGeneration());
    }
}
