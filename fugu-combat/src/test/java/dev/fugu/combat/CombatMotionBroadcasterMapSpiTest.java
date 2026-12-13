package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.MapActorMotionListener;
import dev.fugu.api.map.MapActorMotionListener.ActorMotionEvent;
import dev.fugu.api.map.MapActorMotionListener.ActorMotionOp;
import dev.fugu.api.map.MapActorMotionListener.MotionTargetPoint;
import dev.fugu.combat.core.CombatActorMotionCodec;
import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.ElementType;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;
import org.junit.jupiter.api.Test;

final class CombatMotionBroadcasterMapSpiTest {

    @Test
    void forwardsPlayTargetedHitstopStopAndIgnoresHitFeedback() {
        AtomicLong clock = new AtomicLong(1_700_000_123_456L);
        List<ActorMotionEvent> received = new ArrayList<>();
        CombatMotionBroadcaster broadcaster =
                new CombatMotionBroadcaster(
                        stubPlugin(null, false),
                        clock::get,
                        () -> List.of(received::add));

        List<Player> worldPlayers = new ArrayList<>();
        World world = stubWorld(worldPlayers);
        UUID actorId = UUID.fromString("11111111-2222-3333-4444-555555555555");
        List<byte[]> actorSent = new ArrayList<>();
        Player actor = stubPlayer(actorId, world, new Location(world, 10.0, 64.0, 10.0), actorSent);
        worldPlayers.add(actor);

        // 1. broadcastPlay
        broadcaster.broadcastPlay(actor, "hunter_basic_1", 1.25f, 3);
        assertEquals(1, received.size());
        ActorMotionEvent playEvent = received.get(0);
        assertEquals(actorId, playEvent.actorUuid());
        assertEquals(ActorMotionOp.PLAY, playEvent.op());
        assertEquals("hunter_basic_1", playEvent.motionId());
        assertEquals(1.25f, playEvent.speed(), 0.0001f);
        assertEquals(3, playEvent.hitstopFrames());
        assertTrue(playEvent.targets().isEmpty());
        assertEquals(1_700_000_123_456L, playEvent.serverTimeMs());

        // 2. broadcastPlayTargeted (cap at 6 targets + negative clock clamped to 0)
        clock.set(-42L);
        List<Location> targets = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            targets.add(new Location(world, 11.0 + i, 65.0, 10.0));
        }
        broadcaster.broadcastPlayTargeted(actor, "mage_chain_lightning", 1.4f, 6, targets);
        assertEquals(2, received.size());
        ActorMotionEvent targetedEvent = received.get(1);
        assertEquals(ActorMotionOp.PLAY, targetedEvent.op());
        assertEquals(actorId, targetedEvent.actorUuid());
        assertEquals("mage_chain_lightning", targetedEvent.motionId());
        assertEquals(1.4f, targetedEvent.speed(), 0.0001f);
        assertEquals(6, targetedEvent.hitstopFrames());
        assertEquals(ActorMotionEvent.MAX_TARGETS, targetedEvent.targets().size());
        assertEquals(new MotionTargetPoint(11.0f, 65.0f, 10.0f), targetedEvent.targets().get(0));
        assertEquals(new MotionTargetPoint(16.0f, 65.0f, 10.0f), targetedEvent.targets().get(5));
        assertEquals(0L, targetedEvent.serverTimeMs());

        // 3. broadcastHitstop
        clock.set(1_700_000_200_000L);
        broadcaster.broadcastHitstop(actor, 5);
        assertEquals(3, received.size());
        ActorMotionEvent hitstopEvent = received.get(2);
        assertEquals(ActorMotionOp.HITSTOP, hitstopEvent.op());
        assertEquals(actorId, hitstopEvent.actorUuid());
        assertEquals("", hitstopEvent.motionId());
        assertEquals(1.0f, hitstopEvent.speed(), 0.0001f);
        assertEquals(5, hitstopEvent.hitstopFrames());
        assertTrue(hitstopEvent.targets().isEmpty());
        assertEquals(1_700_000_200_000L, hitstopEvent.serverTimeMs());

        // 4. broadcastStop
        clock.set(1_700_000_300_000L);
        broadcaster.broadcastStop(actor);
        assertEquals(4, received.size());
        ActorMotionEvent stopEvent = received.get(3);
        assertEquals(ActorMotionOp.STOP, stopEvent.op());
        assertEquals(actorId, stopEvent.actorUuid());
        assertEquals("", stopEvent.motionId());
        assertEquals(1.0f, stopEvent.speed(), 0.0001f);
        assertEquals(0, stopEvent.hitstopFrames());
        assertTrue(stopEvent.targets().isEmpty());
        assertEquals(1_700_000_300_000L, stopEvent.serverTimeMs());

        // 5. broadcastHitFeedback must still send FCA1 v3 but NOT notify MapActorMotionListener
        broadcaster.broadcastHitFeedback(
                actor,
                new Location(world, 12.0, 65.0, 10.0),
                45.0,
                true,
                false,
                false,
                false,
                CombatJob.HUNTER,
                ElementType.FIRE);
        assertEquals(5, actorSent.size());
        assertEquals(4, received.size());
    }

    @Test
    void isolatesRuntimeExceptionLinkageErrorAndAssertionErrorFromFca1AndOtherListeners() {
        List<ActorMotionEvent> healthyEvents = new ArrayList<>();
        MapActorMotionListener failingRuntime =
                event -> {
                    throw new IllegalStateException("map listener failure");
                };
        MapActorMotionListener failingLinkage =
                event -> {
                    throw new NoClassDefFoundError("dev/fugu/api/map/Missing");
                };
        MapActorMotionListener failingAssertion =
                event -> {
                    throw new AssertionError("assertion failure in listener");
                };
        MapActorMotionListener healthy = healthyEvents::add;

        CombatMotionBroadcaster broadcaster =
                new CombatMotionBroadcaster(
                        stubPlugin(null, false),
                        () -> 99_999L,
                        () -> List.of(failingRuntime, failingLinkage, failingAssertion, healthy));

        List<Player> worldPlayers = new ArrayList<>();
        World world = stubWorld(worldPlayers);
        List<byte[]> actorSent = new ArrayList<>();
        List<byte[]> peerSent = new ArrayList<>();
        Player actor =
                stubPlayer(
                        UUID.randomUUID(),
                        world,
                        new Location(world, 0.0, 64.0, 0.0),
                        actorSent);
        Player peer =
                stubPlayer(
                        UUID.randomUUID(),
                        world,
                        new Location(world, 5.0, 64.0, 0.0),
                        peerSent);
        worldPlayers.add(actor);
        worldPlayers.add(peer);

        broadcaster.broadcastPlay(actor, "warrior_slam", 1.1f, 8);

        assertEquals(1, actorSent.size());
        assertEquals(1, peerSent.size());
        assertEquals(1, healthyEvents.size());
        assertEquals("warrior_slam", healthyEvents.get(0).motionId());
        assertEquals(ActorMotionOp.PLAY, healthyEvents.get(0).op());
    }

    @Test
    void isolatesSupplierLinkageErrorAndHandlesNullServicesManagerSafely() {
        List<Player> worldPlayers = new ArrayList<>();
        World world = stubWorld(worldPlayers);
        List<byte[]> actorSent = new ArrayList<>();
        Player actor =
                stubPlayer(
                        UUID.randomUUID(),
                        world,
                        new Location(world, 0.0, 64.0, 0.0),
                        actorSent);
        worldPlayers.add(actor);

        CombatMotionBroadcaster failingSupplierBroadcaster =
                new CombatMotionBroadcaster(
                        stubPlugin(null, false),
                        () -> 1_000L,
                        () -> {
                            throw new NoClassDefFoundError("dev/fugu/api/map/MapActorMotionListener");
                        });
        failingSupplierBroadcaster.broadcastPlay(actor, "mage_bolt", 1.0f, 1);
        assertEquals(1, actorSent.size());

        CombatMotionBroadcaster nullServicesBroadcaster =
                new CombatMotionBroadcaster(stubPlugin(null, true), () -> 2_000L);
        nullServicesBroadcaster.broadcastPlay(actor, "mage_bolt", 1.0f, 1);
        assertEquals(2, actorSent.size());
    }

    @Test
    void sanitizesNonFiniteTargetCoordinatesAndReadsDefaultServicesManager() {
        List<ActorMotionEvent> serviceEvents = new ArrayList<>();
        MapActorMotionListener listener = serviceEvents::add;
        Plugin plugin = stubPlugin(listener, false);
        CombatMotionBroadcaster broadcaster = new CombatMotionBroadcaster(plugin, () -> 12_345L);

        List<Player> worldPlayers = new ArrayList<>();
        World world = stubWorld(worldPlayers);
        List<byte[]> actorSent = new ArrayList<>();
        Player actor =
                stubPlayer(
                        UUID.randomUUID(),
                        world,
                        new Location(world, 0.0, 64.0, 0.0),
                        actorSent);
        worldPlayers.add(actor);

        broadcaster.broadcastPlayTargeted(
                actor,
                "priest_smite",
                1.0f,
                4,
                List.of(
                        new Location(world, Double.NaN, 64.0, 0.0),
                        new Location(world, Double.POSITIVE_INFINITY, 64.0, 0.0),
                        new Location(world, 0.0, Double.NEGATIVE_INFINITY, 0.0),
                        new Location(world, 12.0, 65.0, 10.0)));

        assertEquals(1, actorSent.size());
        assertEquals(1, serviceEvents.size());
        ActorMotionEvent event = serviceEvents.get(0);
        assertEquals("priest_smite", event.motionId());
        assertEquals(12_345L, event.serverTimeMs());
        assertEquals(List.of(new MotionTargetPoint(12.0f, 65.0f, 10.0f)), event.targets());
    }

    private static Plugin stubPlugin(
            MapActorMotionListener registeredListener, boolean nullServicesManager) {
        Logger logger = Logger.getLogger("CombatMotionBroadcasterMapSpiTest");
        AtomicReference<Plugin> pluginRef = new AtomicReference<>();
        ServicesManager servicesManager =
                (ServicesManager) Proxy.newProxyInstance(
                        ServicesManager.class.getClassLoader(),
                        new Class<?>[] {ServicesManager.class},
                        (proxy, method, args) -> {
                            if ("getRegistrations".equals(method.getName())
                                    && registeredListener != null
                                    && args != null
                                    && args.length == 1
                                    && MapActorMotionListener.class.equals(args[0])) {
                                return List.of(
                                        new RegisteredServiceProvider<>(
                                                MapActorMotionListener.class,
                                                registeredListener,
                                                ServicePriority.Normal,
                                                pluginRef.get()));
                            }
                            return List.of();
                        });
        Server server =
                (Server) Proxy.newProxyInstance(
                        Server.class.getClassLoader(),
                        new Class<?>[] {Server.class},
                        (proxy, method, args) -> {
                            if ("getServicesManager".equals(method.getName())) {
                                return nullServicesManager ? null : servicesManager;
                            }
                            return null;
                        });
        Plugin plugin =
                (Plugin) Proxy.newProxyInstance(
                        Plugin.class.getClassLoader(),
                        new Class<?>[] {Plugin.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getLogger" -> logger;
                                    case "getServer" -> (registeredListener != null || nullServicesManager)
                                            ? server
                                            : null;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    case "toString" -> "StubPlugin";
                                    default -> null;
                                });
        pluginRef.set(plugin);
        return plugin;
    }

    private static World stubWorld(List<Player> players) {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) ->
                        switch (method.getName()) {
                            case "getPlayers" -> players;
                            case "equals" -> proxy == args[0];
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "toString" -> "StubWorld";
                            default -> null;
                        });
    }

    private static Player stubPlayer(
            UUID id, World world, Location location, List<byte[]> sentPayloads) {
        Set<String> channels = Set.of(CombatActorMotionCodec.CHANNEL_ACTOR_MOTION_S2C);
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    if ("sendPluginMessage".equals(method.getName())
                            && args != null
                            && args.length == 3
                            && args[2] instanceof byte[] bytes) {
                        sentPayloads.add(bytes.clone());
                        return null;
                    }
                    return switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "isOnline" -> true;
                        case "isDead" -> false;
                        case "isValid" -> true;
                        case "getWorld" -> world;
                        case "getLocation" -> location.clone();
                        case "getListeningPluginChannels" -> channels;
                        case "getName" -> "Player-" + id.toString().substring(0, 8);
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> id.hashCode();
                        case "toString" -> "StubPlayer[" + id + "]";
                        default -> null;
                    };
                });
    }
}
