package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.qol.OwnershipKind;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;

/** B-243a Wave 1b-2: MarketQolQueryBridge tri-state mapping over board-cell indexes. */
class MarketQolQueryBridgeTest {

    @Test
    void metadataReflectsStoreReadiness() throws Exception {
        MarketBoardManager manager = allocateManager();
        MarketQolQueryBridge bridge = bridge(manager, new FakeWorlds(), Map.of());
        assertEquals("FuguMarket", bridge.pluginName());
        assertFalse(bridge.isReady());
        assertEquals(0L, bridge.loadGeneration());

        setField(manager, "storeLoadedSuccessfully", true);
        setField(manager, "loadGeneration", 3L);
        assertTrue(bridge.isReady());
        assertEquals(3L, bridge.loadGeneration());
        assertTrue(manager.isStoreLoadedSuccessfully());
        assertEquals(3L, manager.loadGeneration());
    }

    @Test
    void queryBlockOwnedUnownedAndUnknownStates() throws Exception {
        MarketBoardManager manager = readyManager();
        manager.indexProtectedCellForTest("world", 10, 64, 10);
        UUID worldId = UUID.randomUUID();
        FakeWorlds worlds = new FakeWorlds();
        worlds.add(worldId, "world");
        MarketQolQueryBridge bridge = bridge(manager, worlds, Map.of());

        assertEquals(OwnershipKind.OWNED, bridge.queryBlock(worldId, 10, 64, 10).kind());
        assertEquals("FuguMarket", bridge.queryBlock(worldId, 10, 64, 10).ownerPlugin());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED, bridge.queryBlock(worldId, 11, 64, 10).kind());

        worlds.loadedChunks.clear();
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(worldId, 10, 64, 10).kind());
        assertEquals(
                OwnershipKind.UNKNOWN, bridge.queryBlock(UUID.randomUUID(), 10, 64, 10).kind());
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(null, 10, 64, 10).kind());
    }

    @Test
    void queryBlockUnknownWhenStoreNotLoaded() throws Exception {
        MarketBoardManager manager = allocateManager();
        manager.indexProtectedCellForTest("world", 10, 64, 10);
        UUID worldId = UUID.randomUUID();
        FakeWorlds worlds = new FakeWorlds();
        worlds.add(worldId, "world");
        MarketQolQueryBridge bridge = bridge(manager, worlds, Map.of());

        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(worldId, 10, 64, 10).kind());
        assertEquals(
                OwnershipKind.UNKNOWN,
                bridge.queryEntity(worldId, UUID.randomUUID()).kind());
    }

    @Test
    void queryEntityManagedUnownedAndUnknown() throws Exception {
        MarketBoardManager manager = readyManager();
        UUID managedId = UUID.randomUUID();
        manager.indexManagedFrameForTest(managedId);
        UUID otherId = UUID.randomUUID();
        Map<UUID, Entity> entities = new ConcurrentHashMap<>();
        entities.put(managedId, fakeEntity(managedId));
        entities.put(otherId, fakeEntity(otherId));
        UUID worldId = UUID.randomUUID();
        FakeWorlds worlds = new FakeWorlds();
        worlds.add(worldId, "world");
        MarketQolQueryBridge bridge = bridge(manager, worlds, entities);

        assertTrue(manager.isManagedBoardFrame(managedId));
        assertFalse(manager.isManagedBoardFrame(otherId));
        assertEquals(OwnershipKind.OWNED, bridge.queryEntity(worldId, managedId).kind());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                bridge.queryEntity(worldId, otherId).kind(),
                "loaded non-managed entity must be PROVEN_UNOWNED");
        assertEquals(
                OwnershipKind.UNKNOWN, bridge.queryEntity(worldId, UUID.randomUUID()).kind());
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryEntity(worldId, null).kind());
    }

    @Test
    void explicitlyDisabledBridgeProvesUnowned() throws Exception {
        MarketBoardManager manager = allocateManager();
        MarketQolQueryBridge bridge =
                new MarketQolQueryBridge(
                        manager, 1L, true, id -> null, (w, x, z) -> false, id -> null);
        assertTrue(bridge.isExplicitlyDisabled());
        assertFalse(bridge.isReady());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED, bridge.queryBlock(UUID.randomUUID(), 0, 0, 0).kind());
    }

    /**
     * Patrol P2 (section 1.6-4): an IOException on (re)load must downgrade the store
     * ({@code storeLoadedSuccessfully=false, loadGeneration=0}), not merely return and
     * leave a stale success generation behind. A closed MarketStore makes
     * {@code listBoards()} throw IOException deterministically.
     */
    @Test
    void failedReloadDowngradesStoreLoadedAndGeneration() throws Exception {
        MarketBoardManager manager = allocateManager();

        MarketStore closedStore = allocateInstance(MarketStore.class);
        setFieldOn(MarketStore.class, closedStore, "closed", true);
        MarketBroker broker = allocateInstance(MarketBroker.class);
        setFieldOn(MarketBroker.class, broker, "store", closedStore);
        setField(manager, "broker", broker);

        // JavaPlugin is abstract (Unsafe.allocateInstance rejects it), so allocate the
        // concrete in-module subclass and set the inherited JavaPlugin logger field.
        JavaPlugin plugin = allocateInstance(FuguMarketPlugin.class);
        setFieldOn(
                JavaPlugin.class,
                plugin,
                "logger",
                Logger.getLogger("MarketQolQueryBridgeTest"));
        setField(manager, "plugin", plugin);

        // Initial load path: previously loaded state must be downgraded on IOException.
        setField(manager, "storeLoadedSuccessfully", true);
        setField(manager, "loadGeneration", 5L);
        Method loadFromStore = MarketBoardManager.class.getDeclaredMethod("loadBoardsFromStore");
        loadFromStore.setAccessible(true);
        loadFromStore.invoke(manager);
        assertFalse(manager.isStoreLoadedSuccessfully(), "failed initial reload must downgrade");
        assertEquals(0L, manager.loadGeneration());
        assertFalse(bridge(manager, new FakeWorlds(), Map.of()).isReady());

        // World reload path: same downgrade contract.
        setField(manager, "storeLoadedSuccessfully", true);
        setField(manager, "loadGeneration", 7L);
        FakeWorlds worlds = new FakeWorlds();
        UUID worldId = UUID.randomUUID();
        worlds.add(worldId, "world");
        Method loadForWorld =
                MarketBoardManager.class.getDeclaredMethod("loadBoardsForWorld", World.class);
        loadForWorld.setAccessible(true);
        loadForWorld.invoke(manager, worlds.byId(worldId));
        assertFalse(manager.isStoreLoadedSuccessfully(), "failed world reload must downgrade");
        assertEquals(0L, manager.loadGeneration());
    }

    private MarketBoardManager readyManager() throws Exception {
        MarketBoardManager manager = allocateManager();
        setField(manager, "storeLoadedSuccessfully", true);
        setField(manager, "loadGeneration", 1L);
        return manager;
    }

    private MarketQolQueryBridge bridge(
            MarketBoardManager manager, FakeWorlds worlds, Map<UUID, Entity> entities) {
        return new MarketQolQueryBridge(
                manager,
                1L,
                false,
                worlds::byId,
                (world, cx, cz) -> worlds.isLoaded(world, cx, cz),
                entities::get);
    }

    private static MarketBoardManager allocateManager() throws Exception {
        MarketBoardManager manager = allocateInstance(MarketBoardManager.class);
        setField(manager, "boardsById", new HashMap<>());
        setField(manager, "boardIdByEntity", new HashMap<>());
        setField(manager, "boardIdByAirPos", new HashMap<>());
        setField(manager, "boardIdsByBackingPos", new HashMap<>());
        return manager;
    }

    private static Entity fakeEntity(UUID id) {
        return (Entity)
                Proxy.newProxyInstance(
                        Entity.class.getClassLoader(),
                        new Class<?>[] {Entity.class},
                        (proxy, method, args) ->
                                "getUniqueId".equals(method.getName()) ? id : defaultReturn(method.getReturnType()));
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
        setFieldOn(MarketBoardManager.class, target, name, value);
    }

    private static void setFieldOn(Class<?> type, Object target, String name, Object value)
            throws Exception {
        // Unsafe put* bypasses final-field reflection restrictions on allocateInstance objects.
        Field field = type.getDeclaredField(name);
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
        }

        World byId(UUID id) {
            return id == null ? null : worlds.get(id);
        }

        boolean isLoaded(World world, int cx, int cz) {
            return loadedChunks.contains(world.getName() + "|" + cx + "|" + cz);
        }
    }
}
