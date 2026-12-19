package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.OwnershipKind;
import dev.fugu.api.qol.RespawnContext;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

/** B-243a Wave 1b-2: FishingQolQueryBridge block/entity tri-state + pull-minigame guard. */
class FishingQolQueryBridgeTest {

    @Test
    void metadataReflectsLoadState() throws Exception {
        FishDisplayManager manager = allocateManager();
        FishingQolQueryBridge bridge = bridge(manager, new FakeWorlds(), Map.of(), Set.of());
        assertEquals("FuguFishing", bridge.pluginName());
        assertFalse(bridge.isReady());
        assertEquals(0L, bridge.loadGeneration());

        setField(manager, "loadedSuccessfully", true);
        setField(manager, "loadGeneration", 2L);
        assertTrue(bridge.isReady());
        assertEquals(2L, bridge.loadGeneration());
        assertTrue(manager.isLoadedSuccessfully());
    }

    @Test
    void queryBlockOccupiedSupportUnownedAndUnknown() throws Exception {
        FishDisplayManager manager = readyManagerWithAquarium();
        UUID worldId = UUID.randomUUID();
        FakeWorlds worlds = new FakeWorlds();
        worlds.add(worldId, "world");
        FishingQolQueryBridge bridge = bridge(manager, worlds, Map.of(), Set.of());

        assertTrue(manager.isOccupiedCell("world", 10, 64, 10), "aquarium cell");
        assertTrue(manager.isProtectedBlock("world", 10, 64, 10), "aquarium cell protected");
        assertTrue(manager.isProtectedBlock("world", 10, 63, 10), "aquarium floor support y-1");
        assertEquals(OwnershipKind.OWNED, bridge.queryBlock(worldId, 10, 64, 10).kind());
        assertEquals(OwnershipKind.OWNED, bridge.queryBlock(worldId, 10, 63, 10).kind());
        assertEquals("FuguFishing", bridge.queryBlock(worldId, 10, 64, 10).ownerPlugin());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED, bridge.queryBlock(worldId, 40, 64, 40).kind());

        worlds.loadedChunks.clear();
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(worldId, 10, 64, 10).kind());
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(null, 10, 64, 10).kind());
        assertEquals(
                OwnershipKind.UNKNOWN, bridge.queryBlock(UUID.randomUUID(), 10, 64, 10).kind());
    }

    @Test
    void queryBlockUnknownWhenNotLoaded() throws Exception {
        FishDisplayManager manager = allocateManager();
        FishDisplayLogic.ProtectionIndex index = new FishDisplayLogic.ProtectionIndex();
        index.index(aquariumRecord());
        setField(manager, "protectionIndex", index);
        UUID worldId = UUID.randomUUID();
        FakeWorlds worlds = new FakeWorlds();
        worlds.add(worldId, "world");
        FishingQolQueryBridge bridge = bridge(manager, worlds, Map.of(), Set.of());

        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(worldId, 10, 64, 10).kind());
    }

    @Test
    void queryEntityDisplayUnownedAndUnknown() throws Exception {
        FishDisplayManager manager = readyManagerWithAquarium();
        UUID worldId = UUID.randomUUID();
        UUID displayId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        Map<UUID, Entity> entities = new ConcurrentHashMap<>();
        entities.put(displayId, fakeDisplay(displayId, true));
        entities.put(otherId, fakeDisplay(otherId, false));
        FakeWorlds worlds = new FakeWorlds();
        worlds.add(worldId, "world");
        FishingQolQueryBridge bridge = bridge(manager, worlds, entities, Set.of());

        assertEquals(OwnershipKind.OWNED, bridge.queryEntity(worldId, displayId).kind());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                bridge.queryEntity(worldId, otherId).kind(),
                "loaded non-display entity must be PROVEN_UNOWNED");
        assertEquals(
                OwnershipKind.UNKNOWN, bridge.queryEntity(worldId, UUID.randomUUID()).kind());
    }

    @Test
    void guardDeniesOnlyDuringPullMinigame() throws Exception {
        FishDisplayManager manager = readyManagerWithAquarium();
        UUID playerId = UUID.randomUUID();
        Set<UUID> active = new HashSet<>();
        FishingQolQueryBridge bridge = bridge(manager, new FakeWorlds(), Map.of(), active);

        assertEquals(
                ActionGuardDecision.ALLOWED,
                bridge.evaluateAction(playerId, ActionKind.GENERIC_QOL, UUID.randomUUID()));
        active.add(playerId);
        assertEquals(
                ActionGuardDecision.DENIED,
                bridge.evaluateAction(playerId, ActionKind.GENERIC_QOL, UUID.randomUUID()));
        assertEquals(
                RespawnRightDecision.NOT_OVERRIDDEN,
                bridge.evaluateRespawnRight(
                        playerId, new RespawnContext(UUID.randomUUID(), 0, 64, 0, false, false)));
        assertEquals(
                RetaliationExposure.NONE, bridge.inspectDamageRetaliation(playerId));
        assertEquals(
                ActionGuardDecision.UNKNOWN,
                bridge.evaluateAction(null, ActionKind.GENERIC_QOL, null));
        assertEquals(
                RespawnRightDecision.UNKNOWN, bridge.evaluateRespawnRight(playerId, null));
        assertEquals(RetaliationExposure.UNKNOWN, bridge.inspectDamageRetaliation(null));
    }

    @Test
    void guardUnknownWhenStoreNotLoaded() throws Exception {
        FishDisplayManager manager = allocateManager();
        FishingQolQueryBridge bridge = bridge(manager, new FakeWorlds(), Map.of(), Set.of());
        UUID playerId = UUID.randomUUID();
        assertEquals(
                ActionGuardDecision.UNKNOWN,
                bridge.evaluateAction(playerId, ActionKind.GENERIC_QOL, null));
        assertEquals(
                RespawnRightDecision.UNKNOWN,
                bridge.evaluateRespawnRight(
                        playerId, new RespawnContext(null, 0, 0, 0, false, false)));
        assertEquals(RetaliationExposure.UNKNOWN, bridge.inspectDamageRetaliation(playerId));
    }

    private FishDisplayManager readyManagerWithAquarium() throws Exception {
        FishDisplayManager manager = allocateManager();
        FishDisplayLogic.ProtectionIndex index = new FishDisplayLogic.ProtectionIndex();
        index.index(aquariumRecord());
        setField(manager, "protectionIndex", index);
        setField(manager, "loadedSuccessfully", true);
        setField(manager, "loadGeneration", 1L);
        return manager;
    }

    private static FishingDatabase.DisplayRecord aquariumRecord() {
        return new FishingDatabase.DisplayRecord(
                "display-1",
                UUID.randomUUID(),
                "owner",
                DisplayKitKind.AQUARIUM,
                "world",
                10,
                64,
                10,
                "SOUTH",
                List.of(),
                1L);
    }

    private FishingQolQueryBridge bridge(
            FishDisplayManager manager,
            FakeWorlds worlds,
            Map<UUID, Entity> entities,
            Set<UUID> activePullPlayers) {
        return new FishingQolQueryBridge(
                manager,
                activePullPlayers::contains,
                1L,
                false,
                worlds::byId,
                (world, cx, cz) -> worlds.isLoaded(world, cx, cz),
                entities::get);
    }

    private static FishDisplayManager allocateManager() throws Exception {
        FishDisplayManager manager = allocateInstance(FishDisplayManager.class);
        setField(manager, "protectionIndex", new FishDisplayLogic.ProtectionIndex());
        return manager;
    }

    private static Entity fakeDisplay(UUID id, boolean ownedMarker) {
        PersistentDataContainer pdc =
                (PersistentDataContainer)
                        Proxy.newProxyInstance(
                                PersistentDataContainer.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainer.class},
                                (proxy, method, args) -> {
                                    if ("get".equals(method.getName()) && ownedMarker) {
                                        return (byte) 1;
                                    }
                                    return defaultReturn(method.getReturnType());
                                });
        return (Entity)
                Proxy.newProxyInstance(
                        Display.class.getClassLoader(),
                        new Class<?>[] {Display.class},
                        (proxy, method, args) -> {
                            if ("getUniqueId".equals(method.getName())) {
                                return id;
                            }
                            if ("getPersistentDataContainer".equals(method.getName())) {
                                return pdc;
                            }
                            return defaultReturn(method.getReturnType());
                        });
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }

    private static <T> T allocateInstance(Class<T> type) throws Exception {
        Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeType.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Method allocateInstance = unsafeType.getMethod("allocateInstance", Class.class);
        return type.cast(allocateInstance.invoke(unsafe, type));
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        // Unsafe put* bypasses final-field reflection restrictions on allocateInstance objects.
        Field field = FishDisplayManager.class.getDeclaredField(name);
        Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeType.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        long offset =
                (Long)
                        unsafeType
                                .getMethod("objectFieldOffset", Field.class)
                                .invoke(unsafe, field);
        if (field.getType() == boolean.class) {
            unsafeType.getMethod("putBoolean", Object.class, long.class, boolean.class)
                    .invoke(unsafe, target, offset, (Boolean) value);
        } else if (field.getType() == long.class) {
            unsafeType.getMethod("putLong", Object.class, long.class, long.class)
                    .invoke(unsafe, target, offset, ((Number) value).longValue());
        } else {
            unsafeType.getMethod("putObject", Object.class, long.class, Object.class)
                    .invoke(unsafe, target, offset, value);
        }
    }

    private static final class FakeWorlds {
        private final Map<UUID, World> worlds = new ConcurrentHashMap<>();
        private final Set<String> loadedChunks = new HashSet<>();

        void add(UUID id, String name) {
            World world =
                    (World)
                            Proxy.newProxyInstance(
                                    World.class.getClassLoader(),
                                    new Class<?>[] {World.class},
                                    (proxy, method, args) -> {
                                        if ("getName".equals(method.getName())) {
                                            return name;
                                        }
                                        if ("getUID".equals(method.getName())) {
                                            return id;
                                        }
                                        return defaultReturn(method.getReturnType());
                                    });
            worlds.put(id, world);
            loadedChunks.add(name + "|0|0");
            loadedChunks.add(name + "|2|2");
        }

        World byId(UUID id) {
            return id == null ? null : worlds.get(id);
        }

        boolean isLoaded(World world, int cx, int cz) {
            return loadedChunks.contains(world.getName() + "|" + cx + "|" + cz);
        }
    }
}
