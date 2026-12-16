package dev.fugu.companion.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.map.core.protocol.MapTileCodec;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;

class MapTileCacheTest {
    private static MapTileCodec.ChunkTile tile(int chunkX, int chunkZ) {
        return tile(chunkX, chunkZ, 1L);
    }

    private static MapTileCodec.ChunkTile tile(int chunkX, int chunkZ, long chunkRev) {
        return new MapTileCodec.ChunkTile(
                chunkX,
                chunkZ,
                chunkRev,
                new int[] {0xFF3A7D44},
                new byte[MapTileCodec.CELLS_PER_CHUNK],
                new byte[MapTileCodec.CELLS_PER_CHUNK],
                new int[0],
                new byte[0],
                new byte[0]);
    }

    private static MapTileCodec.Frame frame(long worldGen, List<MapTileCodec.ChunkTile> chunks) {
        return new MapTileCodec.Frame(worldGen, chunks);
    }

    @Test
    void chunkKeyIsUniqueIncludingNegatives() {
        Set<Long> keys = ConcurrentHashMap.newKeySet();
        for (int x : new int[] {-2, -1, 0, 1, 2, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            for (int z : new int[] {-2, -1, 0, 1, 2, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
                assertTrue(keys.add(MapTileCache.chunkKey(x, z)), "key collision at " + x + "," + z);
            }
        }
        assertEquals(49, keys.size());
        assertNotEquals(MapTileCache.chunkKey(1, 0), MapTileCache.chunkKey(0, 1));
    }

    @Test
    void applyFrameStoresTilesAndTracksWorldGenAndRevision() {
        MapTileCache cache = new MapTileCache();
        assertEquals(-1L, cache.worldGen());
        assertFalse(cache.hasWorldGen());
        assertEquals(0, cache.size());
        assertEquals(0L, cache.revision());
        assertNull(cache.get(0, 0));
        assertTrue(cache.find(0, 0).isEmpty());

        assertTrue(cache.applyFrame(frame(7L, List.of(tile(1, 2), tile(-3, 4)))));
        assertEquals(2, cache.size());
        assertEquals(7L, cache.worldGen());
        assertTrue(cache.hasWorldGen());
        assertEquals(1L, cache.revision());
        assertNotNull(cache.get(1, 2));
        assertNotNull(cache.get(-3, 4));
        assertTrue(cache.find(1, 2).isPresent());
        assertTrue(cache.contains(-3, 4));

        // Same generation updates in place.
        assertTrue(cache.applyFrame(frame(7L, List.of(tile(1, 2, 99L)))));
        assertEquals(2, cache.size());
        assertEquals(99L, cache.get(1, 2).chunkRev());
    }

    @Test
    void worldGenChangeClearsStaleTilesAndOlderGenerationIsIgnored() {
        MapTileCache cache = new MapTileCache();
        cache.applyFrame(frame(1L, List.of(tile(0, 0), tile(5, 5))));

        assertTrue(cache.applyFrame(frame(2L, List.of(tile(9, 9)))));
        assertEquals(1, cache.size());
        assertNull(cache.get(0, 0), "stale generation tiles must be dropped");
        assertNotNull(cache.get(9, 9));
        assertEquals(2L, cache.worldGen());

        long revisionBefore = cache.revision();
        assertFalse(cache.applyFrame(frame(1L, List.of(tile(100, 100)))), "older worldGen is stale");
        assertEquals(revisionBefore, cache.revision());
        assertEquals(1, cache.size());
        assertNotNull(cache.get(9, 9));
        assertNull(cache.get(100, 100));
    }

    @Test
    void capacityNeverExceeds512AndLruEvictsLeastRecentlyUsed() {
        MapTileCache cache = new MapTileCache();
        assertEquals(512, MapTileCache.MAX_CAPACITY);
        assertEquals(512, cache.capacity());

        // Insert 512 distinct chunks in legal frame sizes (max 48 per frame).
        int x = 0;
        while (x < 512) {
            List<MapTileCodec.ChunkTile> batch = new ArrayList<>();
            for (int i = 0; i < 48 && x < 512; i++, x++) {
                batch.add(tile(x, 0));
            }
            cache.applyFrame(frame(1L, batch));
        }
        assertEquals(512, cache.size());

        // Touch chunk 0 so it becomes most-recently-used, then insert one more.
        assertNotNull(cache.get(0, 0));
        cache.applyFrame(frame(1L, List.of(tile(9999, 0))));
        assertEquals(512, cache.size(), "cache must never exceed 512 entries");
        assertNotNull(cache.get(0, 0), "recently accessed tile survives eviction");
        assertNull(cache.get(1, 0), "least recently used tile is evicted first");
        assertNotNull(cache.get(9999, 0));

        // Push well past capacity; size stays capped.
        for (int base = 20000; base < 20600; base += 48) {
            List<MapTileCodec.ChunkTile> batch = new ArrayList<>();
            for (int i = 0; i < 48 && base + i < 20600; i++) {
                batch.add(tile(base + i, 7));
            }
            cache.applyFrame(frame(1L, batch));
            assertTrue(cache.size() <= 512);
        }
    }

    @Test
    void clearDropsTilesAndForgetsGeneration() {
        MapTileCache cache = new MapTileCache();
        cache.applyFrame(frame(3L, List.of(tile(1, 1))));
        long revisionBefore = cache.revision();

        cache.clear();
        assertEquals(0, cache.size());
        assertEquals(-1L, cache.worldGen());
        assertFalse(cache.hasWorldGen());
        assertTrue(cache.revision() > revisionBefore);
        assertNull(cache.get(1, 1));

        // After clear, an older generation may be applied again (fresh session).
        assertTrue(cache.applyFrame(frame(1L, List.of(tile(2, 2)))));
        assertNotNull(cache.get(2, 2));
    }

    @Test
    void concurrentAppliesAreThreadSafeAndStayBounded() throws Exception {
        MapTileCache cache = new MapTileCache();
        int threads = 4;
        int perThread = 100;
        List<Thread> workers = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int threadIndex = t;
            Thread worker =
                    new Thread(
                            () -> {
                                for (int i = 0; i < perThread; i++) {
                                    int chunkX = threadIndex * perThread + i;
                                    cache.applyFrame(frame(5L, List.of(tile(chunkX, 0))));
                                    cache.get(chunkX, 0);
                                }
                            });
            workers.add(worker);
            worker.start();
        }
        for (Thread worker : workers) {
            worker.join();
        }
        assertEquals(threads * perThread, cache.size());
        assertEquals(5L, cache.worldGen());
    }
}
