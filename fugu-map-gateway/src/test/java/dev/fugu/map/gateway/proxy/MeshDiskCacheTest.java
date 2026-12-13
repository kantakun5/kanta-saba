package dev.fugu.map.gateway.proxy;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MeshDiskCacheTest {
    @TempDir
    Path tempDir;

    @Test
    void rejectsPathTraversalWorldNames() throws Exception {
        MeshDiskCache cache = new MeshDiskCache(tempDir, 1024L);
        byte[] data = new byte[] {1, 2, 3, 4};
        for (String bad : List.of("../escape", "a/b", "a\\b", "world:1", "", "world name", "..")) {
            assertThrows(IllegalArgumentException.class, () -> cache.put(bad, 0, 0, 0, 1, data));
            assertThrows(IllegalArgumentException.class, () -> cache.get(bad, 0, 0, 0));
            assertThrows(IllegalArgumentException.class, () -> cache.listInRadius(bad, 0, 0, 2));
        }
    }

    @Test
    void evictsLeastRecentlyUsedEntriesAndReloadsCleanly() throws Exception {
        AtomicLong clock = new AtomicLong(1000L);
        Path cacheDir = tempDir.resolve("meshes");
        // Cap at 200 bytes: 3 entries of 80 bytes = 240 -> eldest gets evicted.
        MeshDiskCache cache = new MeshDiskCache(cacheDir, 200L, clock::get);
        byte[] a = filled(80, (byte) 1);
        byte[] b = filled(80, (byte) 2);
        byte[] c = filled(80, (byte) 3);

        cache.put("world", 0, 4, 0, 1, a);
        clock.addAndGet(10);
        cache.put("world", 1, 4, 0, 2, b);
        clock.addAndGet(10);
        // Touch 'a' so 'b' becomes LRU.
        assertArrayEquals(a, cache.get("world", 0, 4, 0).orElseThrow());
        clock.addAndGet(10);
        cache.put("world", 2, 4, 0, 3, c);

        assertEquals(160L, cache.totalBytes());
        assertTrue(cache.get("world", 0, 4, 0).isPresent(), "recently accessed entry must remain");
        assertFalse(cache.get("world", 1, 4, 0).isPresent(), "LRU entry must be evicted");
        assertTrue(cache.get("world", 2, 4, 0).isPresent());

        // Verify no leftover .tmp files exist.
        try (var stream = Files.walk(cacheDir)) {
            assertTrue(stream.noneMatch(p -> p.getFileName().toString().contains(".tmp.")));
        }

        // Reload from disk.
        MeshDiskCache reloaded = new MeshDiskCache(cacheDir, 200L, clock::get);
        assertEquals(160L, reloaded.totalBytes());
        assertArrayEquals(a, reloaded.get("world", 0, 4, 0).orElseThrow());
        assertArrayEquals(c, reloaded.get("world", 2, 4, 0).orElseThrow());
    }

    @Test
    void listInRadiusFiltersAndSortsByDistance() throws Exception {
        MeshDiskCache cache = new MeshDiskCache(tempDir.resolve("radius"), 10_000L);
        cache.put("world", 10, 4, 10, 1, filled(16, (byte) 1));
        cache.put("world", 11, 4, 10, 2, filled(16, (byte) 2));
        cache.put("world", 13, 4, 10, 3, filled(16, (byte) 3));
        cache.put("world_nether", 10, 4, 10, 4, filled(16, (byte) 4));

        List<MeshDiskCache.MeshEntry> near = cache.listInRadius("world", 10, 10, 1);
        assertEquals(2, near.size());
        assertEquals(10, near.get(0).chunkX());
        assertArrayEquals(filled(16, (byte) 1), near.get(0).fm3dBytes());
        assertEquals(11, near.get(1).chunkX());
    }

    @Test
    void concurrentPutGetListAndEvictRemainConsistent() throws Exception {
        assertTrue(MeshDiskCache.isValidWorldName("world_nether-1"));
        assertFalse(MeshDiskCache.isValidWorldName("../evil"));

        MeshDiskCache cache = new MeshDiskCache(tempDir.resolve("concurrent"), 512L);
        int threads = 8;
        int iterations = 30;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < iterations; i++) {
                        int cx = i % 10;
                        byte val = (byte) ((tid * 31 + i) & 0x7F);
                        byte[] payload = filled(64, val);
                        cache.put("world", cx, 0, tid % 3, i + 1, payload);
                        cache.get("world", cx, 0, tid % 3).ifPresent(bytes -> assertEquals(64, bytes.length));
                        if (i % 5 == 0) {
                            for (MeshDiskCache.MeshEntry e : cache.listInRadius("world", 5, 1, 5)) {
                                assertEquals(64, e.fm3dBytes().length);
                            }
                        }
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertTrue(cache.totalBytes() <= cache.maxBytes(),
                "totalBytes " + cache.totalBytes() + " exceeded cap " + cache.maxBytes());
    }

    private static byte[] filled(int len, byte val) {
        byte[] out = new byte[len];
        java.util.Arrays.fill(out, val);
        return out;
    }
}
