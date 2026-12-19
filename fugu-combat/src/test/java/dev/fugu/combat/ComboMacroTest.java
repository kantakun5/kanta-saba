package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.actionbar.ActionBarArbiter;
import dev.fugu.api.actionbar.ActionBarService;
import dev.fugu.api.actionbar.ActionBarSessionResolver;
import dev.fugu.api.actionbar.ActionBarStatus;
import dev.fugu.api.actionbar.LeaseToken;
import dev.fugu.api.actionbar.SessionRef;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.junit.jupiter.api.Test;

final class ComboMacroTest {
    private static Player stubPlayer(UUID id, AtomicBoolean online, AtomicBoolean dead) {
        return stubPlayer(id, online, dead, new AtomicInteger());
    }

    private static Player stubPlayer(
            UUID id, AtomicBoolean online, AtomicBoolean dead, AtomicInteger directActionBarSends) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isOnline" -> online.get();
                    case "isDead" -> dead.get();
                    case "sendActionBar" -> {
                        directActionBarSends.incrementAndGet();
                        yield null;
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                });
    }

    private static final class ManualScheduler implements ComboMacroService.TaskScheduler {
        Runnable task;
        boolean cancelled;

        @Override
        public ComboMacroService.TaskHandle runRepeating(
                long delayTicks, long periodTicks, Runnable task) {
            this.task = task;
            this.cancelled = false;
            return () -> this.cancelled = true;
        }

        void step() {
            if (!cancelled && task != null) {
                task.run();
            }
        }
    }

    @Test
    void normalizesSequenceMaxFiveAndValidSlotRange() {
        assertEquals(
                List.of(0, 2, 3, 4, 5),
                ComboMacroService.normalize(Arrays.asList(0, -1, 9, null, 2, 3, 4, 5, 1)));
        assertEquals(List.of(), ComboMacroService.normalize(List.of(-2, 6, 99)));
        assertEquals(List.of(), ComboMacroService.normalize(null));
    }

    @Test
    void defaultsToTwoZeroOneWhenUnconfigured() {
        Map<UUID, List<Integer>> sequences = new HashMap<>();
        ManualScheduler scheduler = new ManualScheduler();
        ComboMacroService service =
                new ComboMacroService(
                        scheduler,
                        new ComboMacroService.MacroContext() {
                            @Override
                            public List<Integer> getSequence(UUID playerId) {
                                return sequences.get(playerId);
                            }

                            @Override
                            public void setSequence(UUID playerId, List<Integer> sequence) {
                                sequences.put(playerId, sequence);
                            }

                            @Override
                            public boolean isCombatMode(Player player) {
                                return true;
                            }

                            @Override
                            public boolean castSlot(Player player, int slot) {
                                return true;
                            }
                        });
        UUID id = UUID.randomUUID();
        assertEquals(List.of(2, 0, 1), service.sequence(id));
        assertEquals(List.of(1, 3, 5), service.setSequence(id, List.of(1, 9, 3, 5)));
        assertEquals(List.of(1, 3, 5), service.sequence(id));
    }

    @Test
    void checkStepSafetyDetectsLifeModeDeathAndOffline() {
        assertEquals(
                ComboMacroService.StopReason.NOT_ONLINE,
                ComboMacroService.checkStepSafety(false, false, true));
        assertEquals(
                ComboMacroService.StopReason.DEAD,
                ComboMacroService.checkStepSafety(true, true, true));
        assertEquals(
                ComboMacroService.StopReason.NOT_COMBAT_MODE,
                ComboMacroService.checkStepSafety(true, false, false));
        assertEquals(
                ComboMacroService.StopReason.NONE,
                ComboMacroService.checkStepSafety(true, false, true));
    }

    @Test
    void executesOnceWithoutLoopingAndStopsSafelyOnCancelOrFailure() {
        UUID id = UUID.randomUUID();
        AtomicBoolean online = new AtomicBoolean(true);
        AtomicBoolean dead = new AtomicBoolean(false);
        AtomicBoolean combatMode = new AtomicBoolean(true);
        AtomicBoolean allowCast = new AtomicBoolean(true);
        List<Integer> casted = new ArrayList<>();
        ManualScheduler scheduler = new ManualScheduler();

        ComboMacroService service =
                new ComboMacroService(
                        scheduler,
                        new ComboMacroService.MacroContext() {
                            @Override
                            public List<Integer> getSequence(UUID playerId) {
                                return List.of(2, 0, 1);
                            }

                            @Override
                            public void setSequence(UUID playerId, List<Integer> sequence) {}

                            @Override
                            public boolean isCombatMode(Player player) {
                                return combatMode.get();
                            }

                            @Override
                            public boolean castSlot(Player player, int slot) {
                                if (!allowCast.get()) {
                                    return false;
                                }
                                casted.add(slot);
                                return true;
                            }
                        });

        Player player = stubPlayer(id, online, dead);
        assertTrue(service.trigger(player));
        assertTrue(service.isRunning(id));
        scheduler.step();
        scheduler.step();
        scheduler.step();
        assertEquals(List.of(2, 0, 1), casted);
        assertFalse(service.isRunning(id));
        assertTrue(scheduler.cancelled);

        // Trigger again while running cancels safely
        casted.clear();
        assertTrue(service.trigger(player));
        scheduler.step();
        assertFalse(service.trigger(player));
        assertFalse(service.isRunning(id));
        assertTrue(scheduler.cancelled);
        scheduler.step();
        assertEquals(List.of(2), casted);

        // Leaving combat mode mid-macro stops safely
        casted.clear();
        assertTrue(service.trigger(player));
        scheduler.step();
        combatMode.set(false);
        scheduler.step();
        assertFalse(service.isRunning(id));
        assertEquals(List.of(2), casted);

        // Cast failure (CD/soul shortage) stops safely
        combatMode.set(true);
        casted.clear();
        assertTrue(service.trigger(player));
        scheduler.step();
        allowCast.set(false);
        scheduler.step();
        assertFalse(service.isRunning(id));
        assertEquals(List.of(2), casted);
    }

    /** Fake canonical FuguCore service recording calls at the B-272 arbitration boundary. */
    private static final class FakeCanonicalService
            implements ActionBarService, ActionBarSessionResolver {
        private static final long ENABLE_GENERATION = 7L;

        private SessionRef session;
        private int showCalls;
        private String lastOwner;
        private Component lastText;
        private SessionRef lastSession;
        private long lastTtlMs = Long.MIN_VALUE;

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
        public Optional<LeaseToken> show(String owner, SessionRef s, Component text, long ttlMs) {
            showCalls++;
            lastOwner = owner;
            lastText = text;
            lastSession = s;
            lastTtlMs = ttlMs;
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

    private static Plugin fakeCanonicalPlugin() {
        return (Plugin)
                Proxy.newProxyInstance(
                        Plugin.class.getClassLoader(),
                        new Class<?>[] {Plugin.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getName" -> "FuguCore";
                                    case "isEnabled" -> true;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> null;
                                });
    }

    // B-272: ActionBarProviderVerifier's lookup seam is package-private in fugu-core-api, so
    // this combat test installs the fake canonical registration reflectively and always resets it.
    private static void installFakeActionBarService(FakeCanonicalService service)
            throws Exception {
        Plugin canonicalPlugin = fakeCanonicalPlugin();
        RegisteredServiceProvider<ActionBarService> registration =
                new RegisteredServiceProvider<>(
                        ActionBarService.class, service, ServicePriority.Highest, canonicalPlugin);
        Class<?> verifier = Class.forName("dev.fugu.api.actionbar.ActionBarProviderVerifier");
        Class<?> lookupType =
                Class.forName("dev.fugu.api.actionbar.ActionBarProviderVerifier$Lookup");
        Object lookup =
                Proxy.newProxyInstance(
                        lookupType.getClassLoader(),
                        new Class<?>[] {lookupType},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "registrations" -> List.of(registration);
                                    case "canonicalPlugin" -> canonicalPlugin;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    case "toString" -> "FakeActionBarLookup";
                                    default -> null;
                                });
        Method setter = verifier.getDeclaredMethod("setLookupForTests", lookupType);
        setter.setAccessible(true);
        setter.invoke(null, lookup);
    }

    private static void resetFakeActionBarService() throws Exception {
        Method resetter =
                Class.forName("dev.fugu.api.actionbar.ActionBarProviderVerifier")
                        .getDeclaredMethod("resetLookupForTests");
        resetter.setAccessible(true);
        resetter.invoke(null);
    }

    @Test
    void macroCancelNoticeGoesThroughActionBarArbitrationBoundary() throws Exception {
        UUID id = UUID.randomUUID();
        SessionRef session = new SessionRef(id, 1L, FakeCanonicalService.ENABLE_GENERATION);
        FakeCanonicalService fakeService = new FakeCanonicalService();
        fakeService.session = session;
        AtomicInteger directSends = new AtomicInteger();
        Player player =
                stubPlayer(id, new AtomicBoolean(true), new AtomicBoolean(false), directSends);
        ComboMacroService macroService =
                new ComboMacroService(
                        new ManualScheduler(),
                        new ComboMacroService.MacroContext() {
                            @Override
                            public List<Integer> getSequence(UUID playerId) {
                                return List.of(2, 0, 1);
                            }

                            @Override
                            public void setSequence(UUID playerId, List<Integer> sequence) {}

                            @Override
                            public boolean isCombatMode(Player player) {
                                return true;
                            }

                            @Override
                            public boolean castSlot(Player player, int slot) {
                                return true;
                            }
                        });
        installFakeActionBarService(fakeService);
        try {
            assertTrue(macroService.trigger(player));
            assertEquals(0, fakeService.showCalls);
            assertFalse(macroService.trigger(player)); // second trigger cancels the macro
            assertEquals(1, fakeService.showCalls);
            assertEquals("FuguCombat", fakeService.lastOwner);
            assertEquals(session, fakeService.lastSession);
            assertEquals(ActionBarArbiter.DEFAULT_DURATION_MS, fakeService.lastTtlMs);
            assertEquals("マクロ中断", ((TextComponent) fakeService.lastText).content());
            assertEquals(NamedTextColor.YELLOW, ((TextComponent) fakeService.lastText).color());
            assertEquals(0, directSends.get());
        } finally {
            resetFakeActionBarService();
        }
    }
}
