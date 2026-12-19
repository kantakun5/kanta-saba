package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Pure pack/unpack + marker-array behaviour of {@link LifePlacedBlockStore}. */
class LifePlacedBlockStoreCoordinateTest {

    @Test
    void packUnpackRoundTripsChunkLocalCoordinates() {
        int[][] cases = {
                {0, -64, 0}, {15, 319, 15}, {3, 64, 9}, {15, -1, 0},
                {0, 0, 15}, {7, -64, 7}, {8, 200, 3}};
        for (int[] coords : cases) {
            long packed = LifePlacedBlockStore.pack(coords[0], coords[1], coords[2]);
            assertArrayEquals(coords, LifePlacedBlockStore.unpack(packed),
                    "roundtrip failed for " + coords[0] + "," + coords[1] + "," + coords[2]);
        }
    }

    @Test
    void packReducesAbsoluteXzToChunkLocalBits() {
        // Same chunk-local position in different chunks packs identically;
        // markers are stored per chunk PDC, so this is the intended scope.
        assertEquals(
                LifePlacedBlockStore.pack(3, 64, 9),
                LifePlacedBlockStore.pack(3 + 16 * 5, 64, 9 + 16 * -2));
        assertEquals(
                LifePlacedBlockStore.pack(0, -64, 0),
                LifePlacedBlockStore.pack(-16, -64, 32));
    }

    @Test
    void packNeverCollidesAcrossLocalXZAndY() {
        Set<Long> seen = new HashSet<>();
        int[] heights = {-64, -1, 0, 64, 319};
        for (int y : heights) {
            for (int localX = 0; localX < 16; localX++) {
                for (int localZ = 0; localZ < 16; localZ++) {
                    long packed = LifePlacedBlockStore.pack(localX, y, localZ);
                    assertTrue(seen.add(packed),
                            "collision at localX=" + localX + " y=" + y + " localZ=" + localZ);
                }
            }
        }
        assertEquals(16 * 16 * heights.length, seen.size());
    }

    @Test
    void withAddedDeduplicatesAndPreservesExisting() {
        long first = LifePlacedBlockStore.pack(1, 64, 2);
        long second = LifePlacedBlockStore.pack(4, 65, 5);
        long[] one = LifePlacedBlockStore.withAdded(null, first);
        assertEquals(1, one.length);
        long[] unchanged = LifePlacedBlockStore.withAdded(one, first);
        assertSame(one, unchanged);
        long[] two = LifePlacedBlockStore.withAdded(one, second);
        assertEquals(2, two.length);
        assertTrue(LifePlacedBlockStore.containsPacked(two, first));
        assertTrue(LifePlacedBlockStore.containsPacked(two, second));
        assertFalse(LifePlacedBlockStore.containsPacked(two, LifePlacedBlockStore.pack(9, 64, 9)));
        assertFalse(LifePlacedBlockStore.containsPacked(null, first));
    }

    @Test
    void perChunkCapIs2048() {
        assertEquals(2048, LifePlacedBlockStore.MAX_PER_CHUNK);
    }

    @Test
    void withAddedStopsAtPerChunkCapWithoutFifoPushOut() {
        long[] full = new long[LifePlacedBlockStore.MAX_PER_CHUNK];
        for (int i = 0; i < full.length; i++) {
            full[i] = i;
        }
        long extra = LifePlacedBlockStore.pack(15, 319, 15);
        long[] result = LifePlacedBlockStore.withAdded(full, extra);
        // Full bucket: the existing array is returned unchanged (same reference,
        // oldest entries retained) — overflow is handled by the store marking
        // the chunk+bucket ORIGIN_UNKNOWN, never by evicting FIFO entries.
        assertSame(full, result);
        assertEquals(LifePlacedBlockStore.MAX_PER_CHUNK, result.length);
        assertEquals(0L, result[0]);
        assertFalse(LifePlacedBlockStore.containsPacked(result, extra));
    }

    @Test
    void withAddedAppendsBelowPerChunkCap() {
        long[] almostFull = new long[LifePlacedBlockStore.MAX_PER_CHUNK - 1];
        for (int i = 0; i < almostFull.length; i++) {
            almostFull[i] = i;
        }
        long extra = LifePlacedBlockStore.pack(15, 319, 15);
        long[] result = LifePlacedBlockStore.withAdded(almostFull, extra);
        assertEquals(LifePlacedBlockStore.MAX_PER_CHUNK, result.length);
        assertEquals(extra, result[result.length - 1]);
        assertTrue(LifePlacedBlockStore.containsPacked(result, extra));
        assertEquals(0L, result[0]);
    }

    @Test
    void withRemovedDeletesOneOccurrenceOnly() {
        long first = LifePlacedBlockStore.pack(1, 64, 2);
        long second = LifePlacedBlockStore.pack(4, 65, 5);
        long[] both = LifePlacedBlockStore.withAdded(
                LifePlacedBlockStore.withAdded(null, first), second);
        assertSame(both, LifePlacedBlockStore.withRemoved(both, LifePlacedBlockStore.pack(9, 9, 9)));
        long[] one = LifePlacedBlockStore.withRemoved(both, first);
        assertEquals(1, one.length);
        assertFalse(LifePlacedBlockStore.containsPacked(one, first));
        assertTrue(LifePlacedBlockStore.containsPacked(one, second));
        assertEquals(0, LifePlacedBlockStore.withRemoved(one, second).length);
    }
}
