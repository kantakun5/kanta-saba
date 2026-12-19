package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.qol.OwnershipKind;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-243a Wave 1b-2: GachaQolQueryBridge over SlotMachineManager pure coordinate reads. */
class GachaQolQueryBridgeTest {
    @TempDir Path temp;

    private static final UUID WORLD_ID = UUID.randomUUID();
    private static final UUID MACHINE_ID = UUID.randomUUID();

    @Test
    void metadataReflectsStoreReadiness() throws Exception {
        SlotMachineStore store = loadedStore();
        GachaQolQueryBridge bridge = bridge(managerFor(store), store, new FakeWorlds(), Map.of());
        assertEquals("FuguGacha", bridge.pluginName());
        assertTrue(bridge.isReady());
        assertEquals(1L, bridge.loadGeneration());
        assertFalse(bridge.isExplicitlyDisabled());
    }

    @Test
    void queryBlockSeatBlocksSupportAndScreenOwnedOthersUnowned() throws Exception {
        SlotMachineStore store = loadedStore();
        SlotMachineManager manager = managerFor(store);
        FakeWorlds worlds = new FakeWorlds();
        worlds.add(WORLD_ID, "world");
        GachaQolQueryBridge bridge = bridge(manager, store, worlds, Map.of());

        assertTrue(manager.isProtectedOrSupport(WORLD_ID, 10, 64, 10), "seat");
        assertTrue(manager.isProtectedOrSupport(WORLD_ID, 11, 64, 10), "cabinet block");
        assertTrue(manager.isProtectedOrSupport(WORLD_ID, 10, 63, 10), "seat support y-1");
        assertTrue(manager.isProtectedOrSupport(WORLD_ID, 11, 65, 10), "screen space y+1");
        assertFalse(manager.isProtectedOrSupport(WORLD_ID, 10, 65, 10));
        assertFalse(manager.isProtectedOrSupport(UUID.randomUUID(), 10, 64, 10));

        assertEquals(OwnershipKind.OWNED, bridge.queryBlock(WORLD_ID, 10, 64, 10).kind(), "seat");
        assertEquals(
                OwnershipKind.OWNED, bridge.queryBlock(WORLD_ID, 11, 64, 10).kind(), "cabinet");
        assertEquals(
                OwnershipKind.OWNED, bridge.queryBlock(WORLD_ID, 10, 63, 10).kind(), "support");
        assertEquals(
                OwnershipKind.OWNED, bridge.queryBlock(WORLD_ID, 11, 65, 10).kind(), "screen");
        assertEquals("FuguGacha", bridge.queryBlock(WORLD_ID, 10, 64, 10).ownerPlugin());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED, bridge.queryBlock(WORLD_ID, 30, 64, 30).kind());
    }

    @Test
    void queryBlockUnknownWhenChunkUnloadedOrStoreCorrupt() throws Exception {
        SlotMachineStore store = loadedStore();
        SlotMachineManager manager = managerFor(store);
        FakeWorlds worlds = new FakeWorlds();
        worlds.add(WORLD_ID, "world");
        GachaQolQueryBridge bridge = bridge(manager, store, worlds, Map.of());

        worlds.loadedChunks.clear();
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(WORLD_ID, 10, 64, 10).kind());
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(null, 10, 64, 10).kind());
        assertEquals(
                OwnershipKind.UNKNOWN, bridge.queryBlock(UUID.randomUUID(), 10, 64, 10).kind());

        // Corrupt store: generation 0 / not ready -> UNKNOWN.
        Path file = temp.resolve("slot-machines.yml");
        Files.write(file, new byte[0]);
        store.load();
        assertFalse(store.loadedSuccessfully());
        assertEquals(0L, bridge.loadGeneration());
        assertFalse(bridge.isReady());
        worlds.loadedChunks.add("world|0|0");
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(WORLD_ID, 10, 64, 10).kind());
    }

    @Test
    void queryEntitySlotUnownedAndUnknown() throws Exception {
        SlotMachineStore store = loadedStore();
        SlotMachineManager manager = managerFor(store);
        UUID ownedId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        Map<UUID, Entity> entities = new ConcurrentHashMap<>();
        entities.put(ownedId, fakeEntity(ownedId, MACHINE_ID.toString()));
        entities.put(otherId, fakeEntity(otherId, null));
        FakeWorlds worlds = new FakeWorlds();
        worlds.add(WORLD_ID, "world");
        GachaQolQueryBridge bridge = bridge(manager, store, worlds, entities);

        assertEquals(OwnershipKind.OWNED, bridge.queryEntity(WORLD_ID, ownedId).kind());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                bridge.queryEntity(WORLD_ID, otherId).kind(),
                "loaded non-slot entity must be PROVEN_UNOWNED");
        assertEquals(
                OwnershipKind.UNKNOWN, bridge.queryEntity(WORLD_ID, UUID.randomUUID()).kind());
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryEntity(WORLD_ID, null).kind());
    }

    private SlotMachineStore loadedStore() throws Exception {
        Path file = temp.resolve("slot-machines.yml");
        String yaml =
                "machines:\n"
                        + "  "
                        + MACHINE_ID
                        + ":\n"
                        + "    world-uid: "
                        + WORLD_ID
                        + "\n"
                        + "    world: world\n"
                        + "    seat: [10, 64, 10]\n"
                        + "    facing: EAST\n"
                        + "    blocks:\n"
                        + "      - x: 10\n"
                        + "        y: 64\n"
                        + "        z: 10\n"
                        + "        material: DARK_OAK_STAIRS\n"
                        + "      - x: 11\n"
                        + "        y: 64\n"
                        + "        z: 10\n"
                        + "        material: JUKEBOX\n";
        Files.writeString(file, yaml, StandardCharsets.UTF_8);
        return new SlotMachineStore(temp.toFile(), Logger.getLogger("GachaQolQueryBridgeTest"));
    }

    private static SlotMachineManager managerFor(SlotMachineStore store) throws Exception {
        SlotMachineManager manager = allocateInstance(SlotMachineManager.class);
        // Unsafe putObject bypasses final-field reflection restrictions on allocateInstance objects.
        Field field = SlotMachineManager.class.getDeclaredField("store");
        Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeType.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        long offset =
                (Long)
                        unsafeType
                                .getMethod("objectFieldOffset", Field.class)
                                .invoke(unsafe, field);
        unsafeType.getMethod("putObject", Object.class, long.class, Object.class)
                .invoke(unsafe, manager, offset, store);
        return manager;
    }

    private GachaQolQueryBridge bridge(
            SlotMachineManager manager,
            SlotMachineStore store,
            FakeWorlds worlds,
            Map<UUID, Entity> entities) {
        return new GachaQolQueryBridge(
                manager,
                store,
                1L,
                false,
                worlds::byId,
                (world, cx, cz) -> worlds.isLoaded(world, cx, cz),
                entities::get);
    }

    private static Entity fakeEntity(UUID id, String slotMachineTag) {
        PersistentDataContainer pdc =
                (PersistentDataContainer)
                        Proxy.newProxyInstance(
                                PersistentDataContainer.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainer.class},
                                (proxy, method, args) -> {
                                    if ("get".equals(method.getName())
                                            && args != null
                                            && args.length >= 1
                                            && args[0] instanceof org.bukkit.NamespacedKey key
                                            && "slot_machine".equals(key.getKey())
                                            && slotMachineTag != null) {
                                        return slotMachineTag;
                                    }
                                    return defaultReturn(method.getReturnType());
                                });
        return (Entity)
                Proxy.newProxyInstance(
                        Entity.class.getClassLoader(),
                        new Class<?>[] {Entity.class},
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
        if (type == PersistentDataType.class) return null;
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
            loadedChunks.add(name + "|1|1");
        }

        World byId(UUID id) {
            return id == null ? null : worlds.get(id);
        }

        boolean isLoaded(World world, int cx, int cz) {
            return loadedChunks.contains(world.getName() + "|" + cx + "|" + cz);
        }
    }
}
