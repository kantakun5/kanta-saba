package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.signshop.ShopStore.CoordProtection;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.WallSign;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-243a Wave 1a local layer: ShopStore loadGeneration / isReady / queryProtectedCoord. */
class ShopStoreLoadGenerationAndProtectedCoordTest {
    @TempDir Path temp;

    @Test
    void loadGenerationStartsAtZeroAndIncrementsOnlyOnSuccessfulLoad() throws Exception {
        Path file = temp.resolve("shops.yml");
        ShopStore store = new ShopStore(file.toFile(), Logger.getLogger("ShopStoreGenTest"));

        assertEquals(0L, store.loadGeneration());
        assertFalse(store.isReady(), "not ready before the first successful load");

        store.load();
        assertEquals(1L, store.loadGeneration());
        assertTrue(store.isReady());

        store.load();
        assertEquals(2L, store.loadGeneration(), "each successful load increments the generation");
        assertTrue(store.isReady());

        Files.writeString(file, "shops: broken\n", StandardCharsets.UTF_8);
        store.load();
        assertTrue(store.readOnly());
        assertEquals(2L, store.loadGeneration(), "a failed load must not increment the generation");
        assertFalse(store.isReady());

        Files.writeString(file, "shops: {}\n", StandardCharsets.UTF_8);
        store.load();
        assertEquals(3L, store.loadGeneration());
        assertTrue(store.isReady());
    }

    @Test
    void queryProtectedCoordUnknownWhenNotReady() {
        ShopStore store =
                new ShopStore(temp.resolve("shops.yml").toFile(), Logger.getLogger("ShopStoreCoordTest"));
        // Never loaded: loadGeneration == 0, so isReady() == false.
        store.indexForTest(record("world", 10, 64, 10, 10, 64, 9));
        FakeWorld world = new FakeWorld("world", UUID.randomUUID());
        world.loadChunkFor(10, 10);

        assertEquals(CoordProtection.UNKNOWN, store.queryProtectedCoord(world.world(), 10, 64, 10));
        assertEquals(CoordProtection.UNKNOWN, store.queryProtectedCoord(world.world(), 10, 64, 9));
        assertEquals(CoordProtection.UNKNOWN, store.queryProtectedCoord(world.world(), 99, 64, 99));
    }

    @Test
    void queryProtectedCoordDirectCellsComeFromIndexesWithoutTouchingBlocks() {
        ShopStore store = loadedStore();
        store.indexForTest(record("world", 10, 64, 10, 10, 64, 9));
        FakeWorld world = new FakeWorld("world", UUID.randomUUID());
        // No chunks loaded: direct index hits are still OWNED, empty cells UNOWNED.
        assertEquals(CoordProtection.OWNED, store.queryProtectedCoord(world.world(), 10, 64, 10), "stored chest cell");
        assertEquals(CoordProtection.OWNED, store.queryProtectedCoord(world.world(), 10, 64, 9), "stored sign cell");
        assertEquals(CoordProtection.UNOWNED, store.queryProtectedCoord(world.world(), 99, 64, 99));
        assertEquals(CoordProtection.UNKNOWN, store.queryProtectedCoord((World) null, 10, 64, 10));
        assertEquals(CoordProtection.UNKNOWN, store.queryProtectedCoord((UUID) null, 10, 64, 10));
        assertTrue(world.blockAtCalls.isEmpty(), "index hits must never touch world blocks");
    }

    @Test
    void queryProtectedCoordWallSignSupportOnlyWhenChunksLoaded() {
        ShopStore store = loadedStore();
        store.indexForTest(record("world", 20, 64, 22, 20, 64, 20));
        FakeWorld world = new FakeWorld("world", UUID.randomUUID());
        // Sign faces NORTH, so it is attached to the block to its south: (20, 64, 21).
        world.putWallSign(20, 64, 20, BlockFace.NORTH);

        assertEquals(
                CoordProtection.UNKNOWN,
                store.queryProtectedCoord(world.world(), 20, 64, 21),
                "unloaded sign/support chunk must be UNKNOWN, not UNOWNED");
        assertFalse(
                world.blockAtCalls.contains("20,64,20"),
                "an unloaded sign chunk must never be read (no chunk-load induction)");

        world.loadChunkFor(20, 20);
        world.loadChunkFor(20, 21);
        world.blockAtCalls.clear();
        assertEquals(
                CoordProtection.OWNED,
                store.queryProtectedCoord(world.world(), 20, 64, 21),
                "wall-sign support block");
        assertEquals(
                CoordProtection.UNOWNED,
                store.queryProtectedCoord(world.world(), 20, 64, 19),
                "the cell the sign faces is not its support");
    }

    @Test
    void queryProtectedCoordWallSignSupportAcrossChunkBoundary() {
        ShopStore store = loadedStore();
        // Sign at x=15 (chunk 0) facing WEST is attached to x=16 (chunk 1).
        store.indexForTest(record("world", 15, 64, 21, 15, 64, 20));
        FakeWorld world = new FakeWorld("world", UUID.randomUUID());
        world.putWallSign(15, 64, 20, BlockFace.WEST);

        world.loadChunkFor(15, 20);
        assertEquals(
                CoordProtection.UNKNOWN,
                store.queryProtectedCoord(world.world(), 16, 64, 20),
                "support chunk unloaded across the boundary must be UNKNOWN");
        assertFalse(world.blockAtCalls.contains("15,64,20"), "must not read the sign before both chunks load");

        world.loadChunkFor(16, 20);
        assertEquals(CoordProtection.OWNED, store.queryProtectedCoord(world.world(), 16, 64, 20));
    }

    @Test
    void queryProtectedCoordDoubleChestPartnerOnlyWhenChunksLoaded() {
        ShopStore store = loadedStore();
        store.indexForTest(record("world", 40, 64, 40, 40, 64, 39));
        FakeWorld world = new FakeWorld("world", UUID.randomUUID());
        world.putChest(40, 64, 40, Material.CHEST);
        world.putChest(41, 64, 40, Material.CHEST);

        assertEquals(
                CoordProtection.OWNED,
                store.queryProtectedCoord(world.world(), 40, 64, 40),
                "stored half is an index hit even in an unloaded chunk");
        assertEquals(
                CoordProtection.UNKNOWN,
                store.queryProtectedCoord(world.world(), 41, 64, 40),
                "unloaded partner chunk must be UNKNOWN, not UNOWNED");
        assertFalse(
                world.blockAtCalls.contains("41,64,40"),
                "an unloaded partner chunk must never be read");

        world.loadChunkFor(40, 40);
        world.loadChunkFor(41, 40);
        assertEquals(
                CoordProtection.OWNED,
                store.queryProtectedCoord(world.world(), 41, 64, 40),
                "partner half of the stored double chest");
    }

    @Test
    void queryProtectedCoordDoubleChestPartnerAcrossChunkBoundary() {
        ShopStore store = loadedStore();
        // Stored half at x=15 (chunk 0), partner at x=16 (chunk 1).
        store.indexForTest(record("world", 15, 64, 40, 15, 64, 39));
        FakeWorld world = new FakeWorld("world", UUID.randomUUID());
        world.putChest(15, 64, 40, Material.CHEST);
        world.putChest(16, 64, 40, Material.CHEST);

        world.loadChunkFor(15, 40);
        assertEquals(
                CoordProtection.UNKNOWN,
                store.queryProtectedCoord(world.world(), 16, 64, 40),
                "partner chunk (x=16) unloaded must be UNKNOWN");
        assertFalse(
                world.blockAtCalls.contains("16,64,40"),
                "the unloaded partner cell must never be read");

        world.loadChunkFor(16, 40);
        assertEquals(
                CoordProtection.OWNED,
                store.queryProtectedCoord(world.world(), 16, 64, 40),
                "loaded partner across the x=15/16 boundary");

        // Reverse direction: stored half at x=16, partner queried at x=15.
        ShopStore reverse = loadedStore();
        reverse.indexForTest(record("world", 16, 64, 40, 16, 64, 39));
        assertEquals(CoordProtection.OWNED, reverse.queryProtectedCoord(world.world(), 15, 64, 40));
    }

    @Test
    void queryProtectedCoordDerivedReadExceptionIsUnknown() {
        ShopStore store = loadedStore();
        store.indexForTest(record("world", 20, 64, 22, 20, 64, 20));
        FakeWorld world = new FakeWorld("world", UUID.randomUUID());
        world.putWallSign(20, 64, 20, BlockFace.NORTH);
        world.loadChunkFor(20, 20);
        world.loadChunkFor(20, 21);
        world.throwAt = "20,64,20";

        assertEquals(
                CoordProtection.UNKNOWN,
                store.queryProtectedCoord(world.world(), 20, 64, 21),
                "a derived-read exception must be UNKNOWN, never UNOWNED");
    }

    @Test
    void queryProtectedCoordByWorldUuidResolvesThroughBukkitServer() throws Exception {
        ShopStore store = loadedStore();
        store.indexForTest(record("world", 10, 64, 10, 10, 64, 9));
        UUID worldUid = UUID.randomUUID();
        FakeWorld world = new FakeWorld("world", worldUid);
        Server server =
                (Server)
                        Proxy.newProxyInstance(
                                Server.class.getClassLoader(),
                                new Class<?>[] {Server.class},
                                (proxy, method, args) -> {
                                    if ("getWorld".equals(method.getName()) && args != null && args.length == 1) {
                                        if (args[0] instanceof UUID id) {
                                            return worldUid.equals(id) ? world.world() : null;
                                        }
                                        if (args[0] instanceof String name) {
                                            return "world".equals(name) ? world.world() : null;
                                        }
                                    }
                                    return defaultReturn(method.getReturnType());
                                });
        Server previous = installServer(server);
        try {
            assertEquals(CoordProtection.OWNED, store.queryProtectedCoord(worldUid, 10, 64, 10));
            assertEquals(CoordProtection.UNKNOWN, store.queryProtectedCoord(UUID.randomUUID(), 10, 64, 10));
        } finally {
            installServer(previous);
        }
    }

    private ShopStore loadedStore() {
        ShopStore store =
                new ShopStore(temp.resolve("shops.yml").toFile(), Logger.getLogger("ShopStoreCoordTest"));
        store.load();
        return store;
    }

    private static Server installServer(Server server) throws Exception {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        Server previous = (Server) field.get(null);
        field.set(null, server);
        return previous;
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

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }

    private static final class FakeWorld {
        private final String name;
        private final UUID uid;
        private final Map<String, Block> blocks = new HashMap<>();
        private final List<String> blockAtCalls = new ArrayList<>();
        private final Set<Long> loadedChunks = new HashSet<>();
        private String throwAt;
        private final World worldProxy;

        FakeWorld(String name, UUID uid) {
            this.name = name;
            this.uid = uid;
            this.worldProxy =
                    (World)
                            Proxy.newProxyInstance(
                                    World.class.getClassLoader(),
                                    new Class<?>[] {World.class},
                                    (proxy, method, args) -> {
                                        switch (method.getName()) {
                                            case "getName" -> {
                                                return this.name;
                                            }
                                            case "getUID" -> {
                                                return this.uid;
                                            }
                                            case "isChunkLoaded" -> {
                                                int cx = ((Number) args[0]).intValue();
                                                int cz = ((Number) args[1]).intValue();
                                                return loadedChunks.contains(chunkKey(cx, cz));
                                            }
                                            case "getBlockAt" -> {
                                                if (args != null && args.length == 3) {
                                                    int x = ((Number) args[0]).intValue();
                                                    int y = ((Number) args[1]).intValue();
                                                    int z = ((Number) args[2]).intValue();
                                                    String callKey = x + "," + y + "," + z;
                                                    blockAtCalls.add(callKey);
                                                    if (callKey.equals(throwAt)) {
                                                        throw new IllegalStateException("derived read failed");
                                                    }
                                                    return getOrAir(x, y, z);
                                                }
                                                return null;
                                            }
                                            default -> {
                                                return defaultReturn(method.getReturnType());
                                            }
                                        }
                                    });
        }

        World world() {
            return worldProxy;
        }

        void loadChunkFor(int blockX, int blockZ) {
            loadedChunks.add(chunkKey(blockX >> 4, blockZ >> 4));
        }

        private static long chunkKey(int cx, int cz) {
            return (((long) cx) << 32) ^ (cz & 0xFFFF_FFFFL);
        }

        Block getOrAir(int x, int y, int z) {
            return blocks.computeIfAbsent(k(x, y, z), ignored -> makeBlock(x, y, z, Material.AIR, null));
        }

        Block putChest(int x, int y, int z, Material type) {
            Block block = makeBlock(x, y, z, type, null);
            blocks.put(k(x, y, z), block);
            return block;
        }

        Block putWallSign(int x, int y, int z, BlockFace facing) {
            WallSign wallSign =
                    (WallSign)
                            Proxy.newProxyInstance(
                                    WallSign.class.getClassLoader(),
                                    new Class<?>[] {WallSign.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "getFacing" -> facing;
                                                default -> defaultReturn(method.getReturnType());
                                            });
            Block block = makeBlock(x, y, z, Material.OAK_WALL_SIGN, wallSign);
            blocks.put(k(x, y, z), block);
            return block;
        }

        private Block makeBlock(int x, int y, int z, Material type, BlockData data) {
            return (Block)
                    Proxy.newProxyInstance(
                            Block.class.getClassLoader(),
                            new Class<?>[] {Block.class},
                            (proxy, method, args) -> {
                                switch (method.getName()) {
                                    case "getWorld" -> {
                                        return worldProxy;
                                    }
                                    case "getX" -> {
                                        return x;
                                    }
                                    case "getY" -> {
                                        return y;
                                    }
                                    case "getZ" -> {
                                        return z;
                                    }
                                    case "getType" -> {
                                        return type;
                                    }
                                    case "getBlockData" -> {
                                        return data;
                                    }
                                    case "getState" -> {
                                        throw new IllegalStateException(
                                                "queryProtectedCoord must not use getState()");
                                    }
                                    case "getRelative" -> {
                                        if (args != null && args.length == 1 && args[0] instanceof BlockFace face) {
                                            return getOrAir(x + face.getModX(), y + face.getModY(), z + face.getModZ());
                                        }
                                        return null;
                                    }
                                    default -> {
                                        return defaultReturn(method.getReturnType());
                                    }
                                }
                            });
        }

        private static String k(int x, int y, int z) {
            return x + "|" + y + "|" + z;
        }
    }
}
