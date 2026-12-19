package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/**
 * B-257 regression coverage for the command-hub boundary lane: HELLO compatibility in the raid
 * world, stale-snapshot invalidation across world switches/reconnects, /kasegi denial, and
 * dashboard fetch coalescing (G7-M30-01..03).
 */
class HubBoundaryProtectionTest {

    private static byte[] json(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0.0d;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }

    private static World worldProxy(AtomicReference<String> worldName) {
        return (World)
                Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getName" -> worldName.get();
                                    case "getEnvironment" -> World.Environment.NORMAL;
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static Player playerProxy(
            UUID playerId,
            AtomicReference<String> worldName,
            List<String> messages,
            List<String> commands,
            AtomicInteger closes) {
        World world = worldProxy(worldName);
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "isOnline" -> {
                                    return true;
                                }
                                case "isDead" -> {
                                    return false;
                                }
                                case "hasPermission" -> {
                                    return true;
                                }
                                case "getUniqueId" -> {
                                    return playerId;
                                }
                                case "getWorld" -> {
                                    return world;
                                }
                                case "getName" -> {
                                    return "Tester";
                                }
                                case "sendMessage" -> {
                                    if (args != null
                                            && args.length > 0
                                            && args[0] instanceof Component component) {
                                        messages.add(
                                                PlainTextComponentSerializer.plainText()
                                                        .serialize(component));
                                    } else if (args != null && args.length > 0) {
                                        messages.add(String.valueOf(args[0]));
                                    }
                                    return null;
                                }
                                case "performCommand" -> {
                                    commands.add(String.valueOf(args[0]));
                                    return true;
                                }
                                case "closeInventory" -> {
                                    closes.incrementAndGet();
                                    return null;
                                }
                                default -> {
                                    return defaultReturn(method.getReturnType());
                                }
                            }
                        });
    }

    @Test
    void helloInRaidAcksAsClientButGrantsNoOperation() {
        HubChannelHandler handler = new HubChannelHandler(null, null, null);
        UUID playerId = UUID.randomUUID();
        AtomicReference<String> worldName = new AtomicReference<>("fugu_raid");
        List<String> messages = new ArrayList<>();
        List<String> commands = new ArrayList<>();
        Player player =
                playerProxy(playerId, worldName, messages, commands, new AtomicInteger());

        handler.onPluginMessageReceived(
                HubChannelHandler.CHANNEL_C2S,
                player,
                json("{\"v\":1,\"type\":\"HELLO\",\"clientVersion\":\"1\"}"));
        assertTrue(handler.isHubClient(playerId), "HELLO must be acked/registered in raid");

        var raidSnapshot = handler.captureBoundary(playerId, "fugu_raid");
        assertFalse(
                handler.isBoundaryCurrent(raidSnapshot, playerId, "fugu_raid"),
                "an ack-only HELLO must never make a raid snapshot applicable");

        handler.onPluginMessageReceived(
                HubChannelHandler.CHANNEL_C2S,
                player,
                json("{\"v\":1,\"type\":\"OPEN_REQUEST\"}"));
        assertTrue(messages.contains(HubSecurity.RAID_DENIED), messages.toString());

        handler.onPluginMessageReceived(
                HubChannelHandler.CHANNEL_C2S,
                player,
                json("{\"v\":1,\"type\":\"EXECUTE\",\"id\":\"fugu_claim\"}"));
        assertTrue(commands.isEmpty(), "no command may run from a raid HELLO/EXECUTE");
    }

    @Test
    void worldSwitchAndReconnectInvalidateStaleSnapshotsButReturnAllowsNewOnes() {
        HubChannelHandler handler = new HubChannelHandler(null, null, null);
        UUID playerId = UUID.randomUUID();

        var overworldSnapshot = handler.captureBoundary(playerId, "world");
        assertTrue(handler.isBoundaryCurrent(overworldSnapshot, playerId, "world"));

        handler.advanceBoundary(playerId, "fugu_raid");
        assertFalse(handler.isBoundaryCurrent(overworldSnapshot, playerId, "fugu_raid"));

        handler.advanceBoundary(playerId, "world");
        assertFalse(
                handler.isBoundaryCurrent(overworldSnapshot, playerId, "world"),
                "returning to the overworld must not revive a pre-raid snapshot");

        var freshAfterReturn = handler.captureBoundary(playerId, "world");
        assertTrue(handler.isBoundaryCurrent(freshAfterReturn, playerId, "world"));

        handler.resetBoundary(playerId, "world");
        assertFalse(
                handler.isBoundaryCurrent(freshAfterReturn, playerId, "world"),
                "a reconnect HELLO (new token) must invalidate the previous session");

        assertTrue(
                handler.isBoundaryCurrent(
                        handler.captureBoundary(playerId, "world"), playerId, "world"));
    }

    @Test
    void kasegiCommandDeniedInRaidForGuiAndTextModes() {
        EarningGuideCommand command = new EarningGuideCommand(null);
        UUID playerId = UUID.randomUUID();
        AtomicReference<String> worldName = new AtomicReference<>("fugu_raid");
        List<String> messages = new ArrayList<>();
        AtomicInteger closes = new AtomicInteger();
        Player player =
                playerProxy(playerId, worldName, messages, new ArrayList<>(), closes);

        assertTrue(command.onCommand(player, null, "kasegi", new String[0]));
        assertEquals(List.of(HubSecurity.GUIDE_RAID_DENIED), messages);
        assertTrue(closes.get() >= 1, "a stale guide screen must be closed");

        messages.clear();
        assertTrue(command.onCommand(player, null, "kasegi", new String[] {"text"}));
        assertEquals(
                List.of(HubSecurity.GUIDE_RAID_DENIED),
                messages,
                "text mode must not disclose the guide in raid either");

        worldName.set("world");
        assertEquals(
                HubSecurity.BoundaryDecision.ALLOW, HubSecurity.decideBoundary("world"));
        assertEquals(
                HubSecurity.BoundaryDecision.DENY_UNKNOWN_WORLD,
                HubSecurity.decideBoundary(null));
    }

    @Test
    void dashboardRegistryCoalescesSubscribersAndSettlesEachOnce() {
        DashboardFetchRegistry registry = new DashboardFetchRegistry();
        UUID playerId = UUID.randomUUID();
        AtomicInteger first = new AtomicInteger();
        AtomicInteger second = new AtomicInteger();

        var firstRegistration = registry.register(playerId, "world", first::incrementAndGet, 0L);
        assertTrue(firstRegistration.started());
        var coalesced = registry.register(playerId, "world", second::incrementAndGet, 100L);
        assertFalse(coalesced.started());
        assertSame(firstRegistration.flight(), coalesced.flight());

        DashboardFetchRegistry.Completion completion =
                registry.complete(firstRegistration.flight(), playerId);
        assertTrue(completion.applied());
        assertEquals(2, completion.waiters().size());
        for (DashboardFetchRegistry.Waiter waiter : completion.waiters()) {
            assertTrue(waiter.trySettle());
            waiter.callback().run();
            assertFalse(waiter.trySettle(), "a waiter must settle exactly once");
        }
        assertEquals(1, first.get());
        assertEquals(1, second.get());

        DashboardFetchRegistry.Completion again =
                registry.complete(firstRegistration.flight(), playerId);
        assertFalse(again.applied(), "a completed flight must not drain twice");
        assertTrue(again.waiters().isEmpty());
    }

    @Test
    void dashboardRegistryInvalidateTimeoutAndClearReleaseWithoutFiring() {
        DashboardFetchRegistry registry = new DashboardFetchRegistry();
        UUID playerId = UUID.randomUUID();
        AtomicInteger stub = new AtomicInteger();

        var invalidated = registry.register(playerId, "world", stub::incrementAndGet, 0L);
        registry.invalidate(playerId);
        DashboardFetchRegistry.Completion afterInvalidate =
                registry.complete(invalidated.flight(), playerId);
        assertFalse(afterInvalidate.applied());
        assertTrue(afterInvalidate.waiters().isEmpty(), "invalidated waiters are dropped");
        var afterInvalidateRegistration =
                registry.register(playerId, "world", stub::incrementAndGet, 10L);
        assertTrue(afterInvalidateRegistration.started(), "a fresh fetch may start");

        var timedOut =
                registry.register(
                        playerId, "world", stub::incrementAndGet, 20L);
        assertFalse(timedOut.started());
        var swept =
                registry.register(
                        playerId,
                        "world",
                        stub::incrementAndGet,
                        20L + DashboardFetchRegistry.FETCH_TIMEOUT_MS + 1L);
        assertTrue(swept.started(), "an expired flight must be swept for a new fetch");
        assertNotSame(timedOut.flight(), swept.flight());
        assertFalse(
                registry.complete(timedOut.flight(), playerId).applied(),
                "the timed-out flight must not apply its late result");

        UUID latePlayer = UUID.randomUUID();
        var late = registry.register(latePlayer, "world", stub::incrementAndGet, 0L);
        assertFalse(
                registry.complete(
                                late.flight(),
                                latePlayer,
                                DashboardFetchRegistry.FETCH_TIMEOUT_MS + 1L)
                        .applied(),
                "a result arriving past the deadline must be released, not applied");
        registry.clear(latePlayer);

        registry.clear(playerId);
        assertEquals(0, registry.sessionCount());
        assertEquals(0L, registry.generationOf(playerId));
        assertFalse(
                registry.complete(swept.flight(), playerId).applied(),
                "a quit-cleared flight must stay dropped after reconnect");
        var reconnected = registry.register(playerId, "world", stub::incrementAndGet, 30_000L);
        assertTrue(reconnected.started());
        assertTrue(registry.complete(reconnected.flight(), playerId).applied());
        assertEquals(0, stub.get(), "dropped waiters must never fire");
    }

    @Test
    void dashboardServiceClearReleasesGenerationEntries() {
        HubDashboardService service = new HubDashboardService(2, "fugu_coin");
        UUID playerId = UUID.randomUUID();
        service.invalidateBalance(playerId);
        assertEquals(1L, service.balanceGeneration(playerId));
        service.clear(playerId);
        assertEquals(0L, service.balanceGeneration(playerId));
        assertEquals(0L, service.mailboxGeneration(playerId));
        service.shutdown();
    }

    @Test
    void guiHoldersCaptureTheOpeningWorld() {
        HubGui.Holder hubHolder = new HubGui.Holder("home", "world");
        assertEquals("world", hubHolder.worldName());
        assertNull(new HubGui.Holder("home").worldName());

        EarningGuideGui.Holder guideHolder =
                new EarningGuideGui.Holder(EarningGuideCatalog.Tab.WALK, "world");
        assertEquals("world", guideHolder.worldName());
        assertNotNull(guideHolder);
    }
}
