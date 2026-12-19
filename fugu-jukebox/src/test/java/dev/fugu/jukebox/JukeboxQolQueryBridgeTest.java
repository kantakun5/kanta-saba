package dev.fugu.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.qol.OwnershipKind;
import dev.fugu.jukebox.store.JukeboxRegistry;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-243a Wave 1b-2: JukeboxQolQueryBridge over JukeboxRegistry placed-body/support index. */
class JukeboxQolQueryBridgeTest {
    @TempDir Path tempDir;

    private static final UUID WORLD_ID = UUID.randomUUID();

    @Test
    void metadataReflectsRegistryReadiness() throws Exception {
        JukeboxRegistry registry = new JukeboxRegistry(tempDir.resolve("registry.ndjson"));
        JukeboxQolQueryBridge bridge = bridge(registry, new FakeWorlds(), Map.of());
        assertEquals("FuguJukebox", bridge.pluginName());
        assertFalse(bridge.isReady(), "not ready before load");
        assertEquals(0L, bridge.loadGeneration());

        registry.load();
        assertTrue(bridge.isReady());
        assertEquals(1L, bridge.loadGeneration());
    }

    @Test
    void queryBlockBodyAndSupportOwnedOthersUnowned() throws Exception {
        JukeboxRegistry registry = loadedRegistryWithPlaced();
        FakeWorlds worlds = new FakeWorlds();
        worlds.add(WORLD_ID, "world");
        JukeboxQolQueryBridge bridge = bridge(registry, worlds, Map.of());

        assertTrue(registry.isProtectedBlock(WORLD_ID, 10, 64, 10), "jukebox body");
        assertTrue(registry.isProtectedBlock(WORLD_ID, 10, 63, 10), "under-support");
        assertFalse(registry.isProtectedBlock(WORLD_ID, 10, 65, 10));

        assertEquals(OwnershipKind.OWNED, bridge.queryBlock(WORLD_ID, 10, 64, 10).kind());
        assertEquals("FuguJukebox", bridge.queryBlock(WORLD_ID, 10, 64, 10).ownerPlugin());
        assertEquals(
                OwnershipKind.OWNED,
                bridge.queryBlock(WORLD_ID, 10, 63, 10).kind(),
                "support cell below the placed body");
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED, bridge.queryBlock(WORLD_ID, 40, 64, 40).kind());
    }

    @Test
    void queryBlockUnknownWhenChunkUnloadedWorldUnknownOrNotReady() throws Exception {
        JukeboxRegistry registry = loadedRegistryWithPlaced();
        FakeWorlds worlds = new FakeWorlds();
        worlds.add(WORLD_ID, "world");
        JukeboxQolQueryBridge bridge = bridge(registry, worlds, Map.of());

        worlds.loadedChunks.clear();
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(WORLD_ID, 10, 64, 10).kind());
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(null, 10, 64, 10).kind());
        assertEquals(
                OwnershipKind.UNKNOWN, bridge.queryBlock(UUID.randomUUID(), 10, 64, 10).kind());

        JukeboxRegistry fresh = new JukeboxRegistry(tempDir.resolve("other.ndjson"));
        JukeboxQolQueryBridge notReady = bridge(fresh, worlds, Map.of());
        worlds.loadedChunks.add("world|0|0");
        assertEquals(OwnershipKind.UNKNOWN, notReady.queryBlock(WORLD_ID, 10, 64, 10).kind());
    }

    @Test
    void queryEntityLoadedEntityProvenUnownedUnresolvedUnknown() throws Exception {
        JukeboxRegistry registry = loadedRegistryWithPlaced();
        UUID entityId = UUID.randomUUID();
        Map<UUID, Entity> entities = new ConcurrentHashMap<>();
        entities.put(entityId, fakeEntity(entityId));
        FakeWorlds worlds = new FakeWorlds();
        worlds.add(WORLD_ID, "world");
        JukeboxQolQueryBridge bridge = bridge(registry, worlds, entities);

        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                bridge.queryEntity(WORLD_ID, entityId).kind(),
                "jukebox owns no entities; a loaded entity is proven unowned");
        assertEquals(
                OwnershipKind.UNKNOWN, bridge.queryEntity(WORLD_ID, UUID.randomUUID()).kind());
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryEntity(WORLD_ID, null).kind());
    }

    private JukeboxRegistry loadedRegistryWithPlaced() throws IOException {
        JukeboxRegistry registry = new JukeboxRegistry(tempDir.resolve("registry.ndjson"));
        registry.load();
        registry.registerPlaced(
                UUID.randomUUID(),
                new JukeboxRegistry.BlockKey(WORLD_ID, 10, 64, 10));
        return registry;
    }

    private JukeboxQolQueryBridge bridge(
            JukeboxRegistry registry, FakeWorlds worlds, Map<UUID, Entity> entities) {
        return new JukeboxQolQueryBridge(
                registry,
                1L,
                false,
                worlds::byId,
                (world, cx, cz) -> worlds.isLoaded(world, cx, cz),
                entities::get);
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
