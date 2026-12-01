package dev.fugu.companion.fabric.jukebox;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClientAudioCacheTest {
    private static final String HASH_A = "a".repeat(64);
    private static final String HASH_B = "b".repeat(64);
    private static final String HASH_C = "c".repeat(64);

    @Test
    void validatesStrict64LowercaseHexKeys(@TempDir Path dir) {
        ClientAudioCache cache = new ClientAudioCache(dir, 1024 * 1024);
        assertThrows(IllegalArgumentException.class, () -> cache.putAudio("../escape", new byte[] {1, 2}));
        assertThrows(IllegalArgumentException.class, () -> cache.putAudio("A".repeat(64), new byte[] {1, 2}));
        assertThrows(IllegalArgumentException.class, () -> cache.putAudio("deadbeef", new byte[] {1, 2}));
        assertThrows(IllegalArgumentException.class, () -> cache.putAudio(null, new byte[] {1, 2}));
        assertThrows(IllegalArgumentException.class, () -> cache.putAudio(HASH_A, new byte[0]));
        assertFalse(cache.hasAudio("../escape"));
        assertFalse(cache.hasCover("not-a-hash"));
    }

    @Test
    void atomicWriteAndCacheHitReturnExactBytes(@TempDir Path dir) throws Exception {
        ClientAudioCache cache = new ClientAudioCache(dir, 1024 * 1024);
        byte[] audio = new byte[] {'O', 'g', 'g', 'S', 1, 2, 3, 4, 5};
        byte[] cover = new byte[] {(byte) 0x89, 'P', 'N', 'G', 9, 8, 7};

        Path storedAudio = cache.putAudio(HASH_A, audio);
        Path storedCover = cache.putCover(HASH_B, cover);

        assertTrue(Files.isRegularFile(storedAudio));
        assertTrue(Files.isRegularFile(storedCover));
        assertTrue(cache.hasAudio(HASH_A));
        assertTrue(cache.hasCover(HASH_B));
        assertArrayEquals(audio, cache.getAudioBytes(HASH_A).orElseThrow());
        assertArrayEquals(cover, cache.getCoverBytes(HASH_B).orElseThrow());
        assertEquals(audio.length + cover.length, cache.totalBytes());
    }

    @Test
    void evictsLeastRecentlyUsedEntriesWhenQuotaExceeded(@TempDir Path dir) throws Exception {
        // Cap at 100 bytes: fits 2 files of 45 bytes (90 bytes), adding 3rd must evict the LRU entry
        ClientAudioCache cache = new ClientAudioCache(dir, 100L);
        byte[] dataA = new byte[45];
        byte[] dataB = new byte[45];
        byte[] dataC = new byte[45];
        dataA[0] = 1;
        dataB[0] = 2;
        dataC[0] = 3;

        cache.putAudio(HASH_A, dataA);
        cache.putAudio(HASH_B, dataB);
        // Touch HASH_A so HASH_B becomes the least recently used
        Optional<Path> hitA = cache.getAudioPath(HASH_A);
        assertTrue(hitA.isPresent());

        cache.putAudio(HASH_C, dataC);

        assertTrue(cache.hasAudio(HASH_A), "Recently accessed HASH_A must remain");
        assertFalse(cache.hasAudio(HASH_B), "Least recently used HASH_B must be evicted");
        assertTrue(cache.hasAudio(HASH_C), "Newly added HASH_C must remain");
        assertTrue(cache.totalBytes() <= 100L);
    }

    @Test
    void cleansUpStaleTempFiles(@TempDir Path dir) throws Exception {
        ClientAudioCache cache = new ClientAudioCache(dir, 4096);
        Path stale = cache.createTempFile("stale");
        Files.write(stale, new byte[] {1, 2, 3});
        assertTrue(Files.exists(stale));
        cache.cleanupStaleTempFiles();
        assertFalse(Files.exists(stale));
    }
}
