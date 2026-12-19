package dev.fugu.raid.actionbar;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.actionbar.ActionBarArbiter;
import dev.fugu.api.actionbar.ActionBarService;
import dev.fugu.api.actionbar.ActionBarSessionResolver;
import dev.fugu.api.actionbar.ActionBarStatus;
import dev.fugu.api.actionbar.LeaseToken;
import dev.fugu.api.actionbar.SessionRef;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * B-272 compat boundary contract: FuguCore absent means one direct one-shot send, FuguCore
 * present means delegation to the arbiter link, and any failure on the arbiter path means zero
 * sends without propagating to the caller. The injected-backend tests cover the seam; the
 * {@code corePresentRealPath_*} tests additionally exercise the production branch (no injected
 * backend, {@code getPlugin("FuguCore") != null} -&gt; {@code RaidActionBarArbiterLink} -&gt;
 * {@code ActionBarOutbox}) against a mock server.
 */
class RaidActionBarCompatTest {

    private final List<Component> directSends = new ArrayList<>();
    private final UUID playerId = UUID.randomUUID();
    private Player player;

    // Pre-install Bukkit.server captured by the first setServerField call in this test
    // instance. The flag separates "captured value is null" from "not captured yet".
    private final AtomicReference<Server> previousServer = new AtomicReference<>();
    private boolean serverCaptured;

    @BeforeEach
    void setUp() {
        player =
                (Player)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {Player.class},
                                (proxy, method, args) -> {
                                    switch (method.getName()) {
                                        case "sendActionBar" -> {
                                            directSends.add((Component) args[0]);
                                            return null;
                                        }
                                        case "getUniqueId" -> {
                                            return playerId;
                                        }
                                        case "isOnline" -> {
                                            return true;
                                        }
                                        default -> {
                                            return defaultValue(method.getReturnType());
                                        }
                                    }
                                });
    }

    @AfterEach
    void tearDown() {
        RaidActionBarCompat.clearBackendForTest();
        restoreServer();
    }

    @Test
    void coreAbsentWithServer_sendsDirectlyOnce() {
        installCoreAbsentServer();
        Component text = Component.text("hello raid");
        RaidActionBarCompat.show("FuguRaid", player, text);
        assertEquals(1, directSends.size());
        assertSame(text, directSends.get(0));
    }

    @Test
    void coreAbsentWithoutServer_sendsDirectlyOnce() {
        // No Bukkit server installed: the unit-test path must behave like core-absent.
        restoreServer();
        clearServerField();
        RaidActionBarCompat.show("FuguRaid", player, Component.text("no server"));
        assertEquals(1, directSends.size());
    }

    @Test
    void blankComponents_areNeverSent() {
        installCoreAbsentServer();
        RaidActionBarCompat.show("FuguRaid", player, Component.empty());
        RaidActionBarCompat.show("FuguRaid", player, Component.text("   "));
        RaidActionBarCompat.show(
                "FuguRaid", player, Component.text("").append(Component.text(" \t")));
        RaidActionBarCompat.show("FuguRaid", player, null);
        assertTrue(directSends.isEmpty());
    }

    @Test
    void indeterminateComponents_areSent() {
        installCoreAbsentServer();
        RaidActionBarCompat.show("FuguRaid", player, Component.translatable("fugu.test.key"));
        RaidActionBarCompat.show(
                "FuguRaid", player, Component.text("").append(Component.translatable("k")));
        assertEquals(2, directSends.size());
    }

    @Test
    void nullPlayer_isIgnored() {
        installCoreAbsentServer();
        RaidActionBarCompat.show("FuguRaid", null, Component.text("nobody"));
        assertTrue(directSends.isEmpty());
    }

    @Test
    void corePresent_delegatesToInjectedArbiterLink() {
        List<Object[]> delegated = new ArrayList<>();
        RaidActionBarCompat.setBackendForTest(
                (owner, p, c) -> delegated.add(new Object[] {owner, p, c}));
        Component text = Component.text("arbitrated");
        RaidActionBarCompat.show("FuguRaid", player, text);
        assertEquals(1, delegated.size());
        assertEquals("FuguRaid", delegated.get(0)[0]);
        assertSame(player, delegated.get(0)[1]);
        assertSame(text, delegated.get(0)[2]);
        assertTrue(directSends.isEmpty());
    }

    @Test
    void corePresentArbiterFailure_sendsNothingAndDoesNotPropagate() {
        RaidActionBarCompat.setBackendForTest(
                (owner, p, c) -> {
                    throw new IllegalStateException("arbiter unavailable");
                });
        RaidActionBarCompat.show("FuguRaid", player, Component.text("must not send"));
        assertTrue(directSends.isEmpty());
    }

    @Test
    void corePresentLinkageFailure_sendsNothingAndDoesNotPropagate() {
        RaidActionBarCompat.setBackendForTest(
                (owner, p, c) -> {
                    throw new NoClassDefFoundError("dev/fugu/api/actionbar/ActionBarOutbox");
                });
        RaidActionBarCompat.show("FuguRaid", player, Component.text("must not send"));
        assertTrue(directSends.isEmpty());
    }

    @Test
    void corePresentRealPath_withoutCanonicalService_sendsNothingAndDoesNotPropagate() {
        // Backend deliberately unset: this exercises the production branch
        // (getPlugin("FuguCore") != null -> RaidActionBarArbiterLink -> ActionBarOutbox)
        // rather than the injected-backend shortcut above, which returns before
        // isCoreAbsent() is ever consulted.
        RaidActionBarCompat.clearBackendForTest();
        CorePresentServer installed = installCorePresentServer();
        assertSame(installed.server, Bukkit.getServer());
        assertDoesNotThrow(
                () ->
                        RaidActionBarCompat.show(
                                "FuguRaid", player, Component.text("must not be sent directly")));
        assertTrue(directSends.isEmpty());
        // Reaching ActionBarOutbox is observable through the mock server: the real
        // BukkitLookup inside ActionBarProviderVerifier consults the ServicesManager
        // exactly once for this show, and re-resolves the canonical plugin after
        // RaidActionBarCompat.isCoreAbsent() already asked the PluginManager once.
        // With no canonical registration the Outbox fails closed, so nothing is sent.
        assertEquals(1, installed.getRegistrationsCalls.get());
        assertTrue(installed.getPluginCalls.get() >= 2);
    }

    @Test
    void corePresentRealPath_withCanonicalService_delegatesViaLinkAndOutbox() {
        RaidActionBarCompat.clearBackendForTest();
        CorePresentServer installed = installCorePresentServer();
        SessionRef session =
                new SessionRef(playerId, 1L, FakeCanonicalService.ENABLE_GENERATION);
        FakeCanonicalService fakeService = new FakeCanonicalService(session);
        installed
                .registrations
                .add(
                        new RegisteredServiceProvider<>(
                                ActionBarService.class,
                                fakeService,
                                ServicePriority.Highest,
                                installed.corePlugin));
        Component text = Component.text("arbitrated raid message");
        assertDoesNotThrow(() -> RaidActionBarCompat.show("FuguRaid", player, text));
        // Compat -> Link -> Outbox -> verified canonical service, exactly once, with the
        // resolved session, the unmodified component and the default TTL of the 3-arg
        // ActionBarOutbox.show used by the link.
        assertEquals(1, fakeService.showCalls);
        assertEquals("FuguRaid", fakeService.lastOwner);
        assertEquals(session, fakeService.lastSession);
        assertSame(text, fakeService.lastText);
        assertEquals(ActionBarArbiter.DEFAULT_DURATION_MS, fakeService.lastTtlMs);
        assertTrue(directSends.isEmpty());
        assertEquals(1, installed.getRegistrationsCalls.get());
    }

    @Test
    void serverRestore_afterReinstall_restoresCapturedPreInstallState() {
        Server beforeInstall = currentServerField();
        installCoreAbsentServer();
        assertNotSame(beforeInstall, currentServerField());
        // A captured null ("no server before this test") must not be mistaken for
        // "not captured yet": reinstalling must not recapture the first mock as the
        // value to restore.
        installCoreAbsentServer();
        restoreServer();
        assertSame(beforeInstall, currentServerField());
    }

    @Test
    void blankComponent_neverReachesArbiterLink() {
        List<Component> delegated = new ArrayList<>();
        RaidActionBarCompat.setBackendForTest((owner, p, c) -> delegated.add(c));
        RaidActionBarCompat.show("FuguRaid", player, Component.empty());
        assertTrue(delegated.isEmpty());
        assertTrue(directSends.isEmpty());
    }

    // --- Bukkit.server field stub (mirrors BukkitServerTestSupport; restored in tearDown) ---

    private void installCoreAbsentServer() {
        PluginManager pluginManager =
                (PluginManager)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {PluginManager.class},
                                (proxy, method, args) -> defaultValue(method.getReturnType()));
        Server server =
                (Server)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {Server.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("getPluginManager")) {
                                        return pluginManager;
                                    }
                                    return defaultValue(method.getReturnType());
                                });
        setServerField(server);
    }

    private void clearServerField() {
        setServerField(null);
    }

    private void setServerField(Server server) {
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            if (!serverCaptured) {
                // The captured value may legitimately be null; the flag, not the value,
                // records that the pre-install state is already known. Capturing only
                // once also keeps a later reinstall (including after a null capture)
                // from overwriting the original value with an installed mock.
                previousServer.set((Server) field.get(null));
                serverCaptured = true;
            }
            field.set(null, server);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot install test Bukkit server", ex);
        }
    }

    private void restoreServer() {
        if (!serverCaptured) {
            // Nothing was installed through setServerField in this test instance
            // (or it was already restored): leave Bukkit.server exactly as it was
            // before the test instead of forcing it to null.
            return;
        }
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            field.set(null, previousServer.get());
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot restore Bukkit server", ex);
        }
        previousServer.set(null);
        serverCaptured = false;
    }

    private static Server currentServerField() {
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            return (Server) field.get(null);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot read test Bukkit server", ex);
        }
    }

    /**
     * Core-present mock server: the PluginManager returns a non-null {@code FuguCore}
     * plugin and the ServicesManager serves the mutable {@link
     * CorePresentServer#registrations} snapshot consumed by the real {@code BukkitLookup}
     * inside {@code ActionBarProviderVerifier}. Invocation counters on both managers make
     * the Compat -&gt; Link -&gt; Outbox delegation observable.
     */
    private CorePresentServer installCorePresentServer() {
        Plugin corePlugin =
                (Plugin)
                        Proxy.newProxyInstance(
                                Plugin.class.getClassLoader(),
                                new Class<?>[] {Plugin.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getName" -> "FuguCore";
                                            case "isEnabled" -> true;
                                            case "equals" -> proxy == args[0];
                                            case "hashCode" -> System.identityHashCode(proxy);
                                            case "toString" -> "FakeFuguCorePlugin";
                                            default -> defaultValue(method.getReturnType());
                                        });
        List<RegisteredServiceProvider<ActionBarService>> registrations = new ArrayList<>();
        AtomicInteger getPluginCalls = new AtomicInteger();
        AtomicInteger getRegistrationsCalls = new AtomicInteger();
        PluginManager pluginManager =
                (PluginManager)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {PluginManager.class},
                                (proxy, method, args) -> {
                                    switch (method.getName()) {
                                        case "getPlugin" -> {
                                            getPluginCalls.incrementAndGet();
                                            return "FuguCore".equals(args[0]) ? corePlugin : null;
                                        }
                                        case "equals" -> {
                                            return proxy == args[0];
                                        }
                                        case "hashCode" -> {
                                            return System.identityHashCode(proxy);
                                        }
                                        default -> {
                                            return defaultValue(method.getReturnType());
                                        }
                                    }
                                });
        ServicesManager servicesManager =
                (ServicesManager)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ServicesManager.class},
                                (proxy, method, args) -> {
                                    switch (method.getName()) {
                                        case "getRegistrations" -> {
                                            getRegistrationsCalls.incrementAndGet();
                                            return registrations;
                                        }
                                        case "equals" -> {
                                            return proxy == args[0];
                                        }
                                        case "hashCode" -> {
                                            return System.identityHashCode(proxy);
                                        }
                                        default -> {
                                            return defaultValue(method.getReturnType());
                                        }
                                    }
                                });
        Server server =
                (Server)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {Server.class},
                                (proxy, method, args) -> {
                                    switch (method.getName()) {
                                        case "getPluginManager" -> {
                                            return pluginManager;
                                        }
                                        case "getServicesManager" -> {
                                            return servicesManager;
                                        }
                                        case "equals" -> {
                                            return proxy == args[0];
                                        }
                                        case "hashCode" -> {
                                            return System.identityHashCode(proxy);
                                        }
                                        default -> {
                                            return defaultValue(method.getReturnType());
                                        }
                                    }
                                });
        setServerField(server);
        return new CorePresentServer(
                corePlugin, server, registrations, getPluginCalls, getRegistrationsCalls);
    }

    private static final class CorePresentServer {
        private final Plugin corePlugin;
        private final Server server;
        private final List<RegisteredServiceProvider<ActionBarService>> registrations;
        private final AtomicInteger getPluginCalls;
        private final AtomicInteger getRegistrationsCalls;

        private CorePresentServer(
                Plugin corePlugin,
                Server server,
                List<RegisteredServiceProvider<ActionBarService>> registrations,
                AtomicInteger getPluginCalls,
                AtomicInteger getRegistrationsCalls) {
            this.corePlugin = corePlugin;
            this.server = server;
            this.registrations = registrations;
            this.getPluginCalls = getPluginCalls;
            this.getRegistrationsCalls = getRegistrationsCalls;
        }
    }

    /** Fake canonical FuguCore service recording calls reached via Link -&gt; Outbox. */
    private static final class FakeCanonicalService
            implements ActionBarService, ActionBarSessionResolver {
        private static final long ENABLE_GENERATION = 7L;

        private final SessionRef session;
        private int showCalls;
        private String lastOwner;
        private SessionRef lastSession;
        private Component lastText;
        private long lastTtlMs = Long.MIN_VALUE;

        private FakeCanonicalService(SessionRef session) {
            this.session = session;
        }

        @Override
        public Optional<SessionRef> resolveSession(Player player) {
            return Optional.ofNullable(session);
        }

        @Override
        public long enableGeneration() {
            return ENABLE_GENERATION;
        }

        @Override
        public boolean isAccepting() {
            return true;
        }

        @Override
        public Optional<LeaseToken> show(
                String owner, SessionRef session, Component text, long ttlMs) {
            showCalls++;
            lastOwner = owner;
            lastSession = session;
            lastText = text;
            lastTtlMs = ttlMs;
            return Optional.empty();
        }

        @Override
        public Optional<LeaseToken> acquire(
                String owner, SessionRef session, Component firstText, long ttlMs) {
            return Optional.empty();
        }

        @Override
        public boolean renew(SessionRef session, LeaseToken lease, Component text) {
            return false;
        }

        @Override
        public void release(SessionRef session, LeaseToken lease) {}

        @Override
        public void clear(SessionRef session) {}

        @Override
        public ActionBarStatus status(SessionRef session) {
            return ActionBarStatus.unavailable();
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
