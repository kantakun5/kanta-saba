package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.qol.OwnershipKind;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-243a Wave 1b-2: SignShopQolQueryBridge tri-state mapping over ShopStore indexes. */
class SignShopQolQueryBridgeTest {
    @TempDir Path temp;

    @Test
    void metadataReflectsStoreReadiness() {
        ShopStore store = newStore();
        SignShopQolQueryBridge bridge = bridge(store, new FakeWorlds());
        assertEquals("FuguSignShop", bridge.pluginName());
        assertFalse(bridge.providerId().isBlank());
        assertFalse(bridge.isExplicitlyDisabled());
        assertFalse(bridge.isReady(), "not ready before load");
        assertEquals(0L, bridge.loadGeneration());
        assertEquals(1L, bridge.registrationGeneration());

        store.load();
        assertTrue(bridge.isReady());
        assertEquals(1L, bridge.loadGeneration());
    }

    @Test
    void queryBlockOwnedUnownedAndUnknownStates() {
        ShopStore store = loadedStore();
        UUID worldId = UUID.randomUUID();
        store.indexForTest(record("world", 10, 64, 10, 10, 64, 9));
        FakeWorlds worlds = new FakeWorlds();
        worlds.add(worldId, "world");
        SignShopQolQueryBridge bridge = bridge(store, worlds);

        assertEquals(
                OwnershipKind.OWNED, bridge.queryBlock(worldId, 10, 64, 10).kind(), "chest cell");
        assertEquals(
                OwnershipKind.OWNED, bridge.queryBlock(worldId, 10, 64, 9).kind(), "sign cell");
        assertEquals("FuguSignShop", bridge.queryBlock(worldId, 10, 64, 10).ownerPlugin());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                bridge.queryBlock(worldId, 99, 64, 99).kind(),
                "loaded chunk non-target cell");

        // Chunk unloaded: UNKNOWN even for stored cells, and no block read is induced.
        worlds.loadedChunks.clear();
        assertEquals(
                OwnershipKind.UNKNOWN, bridge.queryBlock(worldId, 10, 64, 10).kind());
        assertEquals(
                OwnershipKind.UNKNOWN, bridge.queryBlock(worldId, 99, 64, 99).kind());
        assertEquals(
                OwnershipKind.UNKNOWN,
                bridge.queryBlock(UUID.randomUUID(), 10, 64, 10).kind(),
                "unknown world");
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(null, 10, 64, 10).kind());
    }

    @Test
    void queryBlockUnknownWhenStoreNotReady() {
        ShopStore store = newStore();
        store.indexForTest(record("world", 10, 64, 10, 10, 64, 9));
        UUID worldId = UUID.randomUUID();
        FakeWorlds worlds = new FakeWorlds();
        worlds.add(worldId, "world");
        SignShopQolQueryBridge bridge = bridge(store, worlds);

        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(worldId, 10, 64, 10).kind());
        assertEquals(
                OwnershipKind.UNKNOWN,
                bridge.queryEntity(worldId, UUID.randomUUID()).kind());
    }

    @Test
    void queryEntityOwnedUnownedAndUnknown() {
        ShopStore store = loadedStore();
        UUID worldId = UUID.randomUUID();
        UUID displayId = UUID.randomUUID();
        UUID labelId = UUID.randomUUID();
        ShopRecord rec =
                new ShopRecord(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "Owner",
                        "world",
                        10,
                        64,
                        10,
                        10,
                        64,
                        9,
                        null,
                        100L,
                        ShopMode.SELL,
                        PricingMode.MANUAL,
                        displayId,
                        labelId,
                        false);
        store.indexForTest(rec);
        FakeWorlds worlds = new FakeWorlds();
        worlds.add(worldId, "world");
        Map<UUID, Entity> entities = new ConcurrentHashMap<>();
        entities.put(displayId, fakeEntity(displayId));
        entities.put(labelId, fakeEntity(labelId));
        UUID otherId = UUID.randomUUID();
        entities.put(otherId, fakeEntity(otherId));
        SignShopQolQueryBridge bridge = bridge(store, worlds, entities);

        assertEquals(OwnershipKind.OWNED, bridge.queryEntity(worldId, displayId).kind());
        assertEquals(OwnershipKind.OWNED, bridge.queryEntity(worldId, labelId).kind());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                bridge.queryEntity(worldId, otherId).kind(),
                "loaded non-target entity must be PROVEN_UNOWNED");
        assertEquals(
                OwnershipKind.UNKNOWN,
                bridge.queryEntity(worldId, UUID.randomUUID()).kind(),
                "unresolved entity must be UNKNOWN");
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryEntity(worldId, null).kind());
    }

    @Test
    void explicitlyDisabledBridgeProvesUnowned() {
        ShopStore store = newStore();
        SignShopQolQueryBridge bridge =
                new SignShopQolQueryBridge(
                        store, 1L, true, id -> null, (w, x, z) -> false, id -> null);
        assertTrue(bridge.isExplicitlyDisabled());
        assertFalse(bridge.isReady());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                bridge.queryBlock(UUID.randomUUID(), 0, 64, 0).kind());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                bridge.queryEntity(UUID.randomUUID(), UUID.randomUUID()).kind());
    }

    private ShopStore newStore() {
        return new ShopStore(
                temp.resolve("shops-" + UUID.randomUUID() + ".yml").toFile(),
                Logger.getLogger("SignShopQolQueryBridgeTest"));
    }

    private ShopStore loadedStore() {
        ShopStore store = newStore();
        store.load();
        return store;
    }

    private SignShopQolQueryBridge bridge(ShopStore store, FakeWorlds worlds) {
        return bridge(store, worlds, Map.of());
    }

    private SignShopQolQueryBridge bridge(
            ShopStore store, FakeWorlds worlds, Map<UUID, Entity> entities) {
        return new SignShopQolQueryBridge(
                store,
                1L,
                false,
                worlds::byId,
                (world, cx, cz) -> worlds.isLoaded(world, cx, cz),
                entities::get);
    }

    private static ShopRecord record(String world, int cx, int cy, int cz, int sx, int sy, int sz) {
        return new ShopRecord(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Owner",
                world,
                cx,
                cy,
                cz,
                sx,
                sy,
                sz,
                null,
                100L,
                ShopMode.SELL,
                PricingMode.MANUAL,
                null,
                null,
                false);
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
                                        if ("isChunkLoaded".equals(method.getName())) {
                                            int cx = ((Number) args[0]).intValue();
                                            int cz = ((Number) args[1]).intValue();
                                            return loadedChunks.contains(key(name, cx, cz));
                                        }
                                        return defaultReturn(method.getReturnType());
                                    });
            worlds.put(id, world);
            loadedChunks.add(key(name, 0, 0));
            loadedChunks.add(key(name, 6, 6));
        }

        World byId(UUID id) {
            return id == null ? null : worlds.get(id);
        }

        boolean isLoaded(World world, int cx, int cz) {
            return loadedChunks.contains(key(world.getName(), cx, cz));
        }

        private static String key(String name, int cx, int cz) {
            return name + "|" + cx + "|" + cz;
        }
    }
}
