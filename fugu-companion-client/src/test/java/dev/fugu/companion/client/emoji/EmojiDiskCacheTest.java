package dev.fugu.companion.client.emoji;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EmojiDiskCacheTest {
    @Test
    void storesReadsAndRejectsInvalidIds(@TempDir Path tempDir) {
        EmojiDiskCache cache = new EmojiDiskCache(tempDir.resolve("emoji-cache"));
        byte[] payload = new byte[] {1, 2, 3, 4, 5};
        cache.put("123456789012345678", false, payload, "\"etag1\"", "image/png");

        Optional<EmojiDiskCache.CachedEntry> hit = cache.get("123456789012345678", false);
        assertTrue(hit.isPresent());
        assertArrayEquals(payload, hit.get().data());
        assertEquals("\"etag1\"", hit.get().etag());
        assertEquals("image/png", hit.get().contentType());

        // Still vs anim are isolated
        assertTrue(cache.get("123456789012345678", true).isEmpty());

        // Reject traversal / invalid IDs
        cache.put("../evil", false, payload, "x", "image/png");
        assertTrue(cache.get("../evil", false).isEmpty());
        assertTrue(cache.get("abc", false).isEmpty());
    }

    @Test
    void evictsLeastRecentlyUsedWhenExceedingBudget(@TempDir Path tempDir) throws Exception {
        Path dir = tempDir.resolve("emoji-cache");
        EmojiDiskCache cache = new EmojiDiskCache(dir, 140L);
        byte[] chunk = new byte[40];
        String id1 = "100000000000000001";
        String id2 = "100000000000000002";
        String id3 = "100000000000000003";

        cache.put(id1, false, chunk, "e1", "image/png");
        Files.setLastModifiedTime(dir.resolve(id1 + "_still.bin"), FileTime.fromMillis(1_000L));
        cache.put(id2, false, chunk, "e2", "image/png");
        Files.setLastModifiedTime(dir.resolve(id2 + "_still.bin"), FileTime.fromMillis(2_000L));

        // Refresh id1 so id2 becomes the oldest
        Files.setLastModifiedTime(dir.resolve(id1 + "_still.bin"), FileTime.fromMillis(5_000L));

        cache.put(id3, false, chunk, "e3", "image/png");
        assertTrue(cache.totalBytes() <= 140L);
        assertTrue(cache.get(id1, false).isPresent());
        assertFalse(cache.get(id2, false).isPresent());
        assertTrue(cache.get(id3, false).isPresent());
    }
}
