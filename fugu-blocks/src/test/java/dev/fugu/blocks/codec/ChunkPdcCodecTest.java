package dev.fugu.blocks.codec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.db.BlocksDbTestSupport;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Chunk PDC split-mirror codec: empty canonical form, splitting, strict read-back (design 2.3). */
class ChunkPdcCodecTest {
    private static final String WORLD = BlocksDbTestSupport.WORLD1;

    @Test
    void chunkCoordUsesFloorDiv() {
        assertEquals(0, ChunkPdcCodec.chunkCoord(15));
        assertEquals(1, ChunkPdcCodec.chunkCoord(16));
        assertEquals(-1, ChunkPdcCodec.chunkCoord(-1));
        assertEquals(-1, ChunkPdcCodec.chunkCoord(-16));
        assertEquals(-2, ChunkPdcCodec.chunkCoord(-17));
    }

    @Test
    void emptyCanonicalForm() {
        ChunkPdcCodec.EncodedChunkPdc encoded = ChunkPdcCodec.encodeEmpty(
                WORLD, "world", 3, -2, 41L, 7L, "intent-empty");
        assertEquals(41L, encoded.chunkGen());
        assertEquals(0, encoded.index().cellCount());
        assertEquals(0, encoded.index().totalBytes());
        assertEquals(0, encoded.index().partCount());
        assertEquals(ChunkPdcCodec.EMPTY_SHA256, encoded.index().sha256());
        assertTrue(encoded.parts().isEmpty());
        assertTrue(encoded.isEmptyCanonical());

        ChunkPdcCodec.DecodedChunkPdc decoded = ChunkPdcCodec.decode(
                encoded.chunkGen(), encoded.indexJson(), encoded.parts());
        assertEquals(encoded.index(), decoded.index());
        assertEquals(0, decoded.payload().length);
        assertTrue(ChunkPdcCodec.verifyRoundTrip(encoded));

        // Surplus part on an empty chunk is rejected (no silent ignore).
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.decode(
                encoded.chunkGen(), encoded.indexJson(), List.of(new byte[] {1})));
        // chunk_gen mismatch is rejected even for the empty form.
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.decode(
                42L, encoded.indexJson(), encoded.parts()));
    }

    @Test
    void splitAndRoundTrip() {
        byte[] payload = new byte[70_000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i % 251);
        }
        ChunkPdcCodec.EncodedChunkPdc encoded = ChunkPdcCodec.encode(
                WORLD, "world", -1, 2, 9L, 3L, "intent-1", null, null, 12, payload);
        assertEquals(3, encoded.parts().size());
        assertEquals(ChunkPdcCodec.MAX_PART_BYTES, encoded.parts().get(0).length);
        assertEquals(ChunkPdcCodec.MAX_PART_BYTES, encoded.parts().get(1).length);
        assertEquals(70_000 - 2 * ChunkPdcCodec.MAX_PART_BYTES, encoded.parts().get(2).length);
        assertEquals(3, encoded.index().partCount());
        assertTrue(ChunkPdcCodec.verifyRoundTrip(encoded));

        ChunkPdcCodec.DecodedChunkPdc decoded = ChunkPdcCodec.decode(
                encoded.chunkGen(), encoded.indexJson(), encoded.parts());
        assertArrayEquals(payload, decoded.payload());
        assertEquals("fugu_blocks:chunk_gen", ChunkPdcCodec.KEY_CHUNK_GEN);
        assertEquals("fugu_blocks:chunk_palette_v1", ChunkPdcCodec.KEY_PALETTE_V1);
        assertEquals("fugu_blocks:chunk_palette_part_0", ChunkPdcCodec.partKey(0));
        assertEquals("fugu_blocks:chunk_palette_part_31", ChunkPdcCodec.partKey(31));
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.partKey(32));
    }

    @Test
    void pulsePairRoundTripsAndMustBePaired() {
        byte[] payload = {1, 2, 3};
        ChunkPdcCodec.EncodedChunkPdc encoded = ChunkPdcCodec.encode(
                WORLD, "world", 0, 0, 5L, 1L, "intent-p", "pulse-9", 4L, 1, payload);
        assertEquals("pulse-9", encoded.index().pulseId());
        assertEquals(4L, encoded.index().pulseGen());
        assertTrue(ChunkPdcCodec.verifyRoundTrip(encoded));
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.encode(
                WORLD, "world", 0, 0, 5L, 1L, "intent-p", "pulse-9", null, 1, payload));
    }

    @Test
    void strictDecodeRejectsTampering() {
        byte[] payload = new byte[40_000];
        Arrays.fill(payload, (byte) 7);
        ChunkPdcCodec.EncodedChunkPdc encoded = ChunkPdcCodec.encode(
                WORLD, "world", 0, 0, 2L, 1L, "intent-t", null, null, 2, payload);
        List<byte[]> good = encoded.parts();

        // Missing part.
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.decode(
                2L, encoded.indexJson(), good.subList(0, 1)));
        // Surplus part.
        List<byte[]> surplus = new ArrayList<>(good);
        surplus.add(new byte[] {1});
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.decode(
                2L, encoded.indexJson(), surplus));
        // Corrupted payload byte -> SHA mismatch.
        List<byte[]> corrupt = new ArrayList<>();
        byte[] first = Arrays.copyOf(good.get(0), good.get(0).length);
        first[0] = 99;
        corrupt.add(first);
        corrupt.add(good.get(1));
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.decode(
                2L, encoded.indexJson(), corrupt));
        // Non-canonical part filling (short first part).
        List<byte[]> shortFirst = List.of(new byte[10], good.get(1));
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.decode(
                2L, encoded.indexJson(), shortFirst));
        // Tampered index JSON (duplicate key, trailing junk, float).
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.decode(
                2L, encoded.indexJson() + "x", good));
        // Unknown index keys are rejected strictly (P2-21), via decode and parse alike.
        String withUnknown = encoded.indexJson().substring(0, encoded.indexJson().length() - 1)
                + ",\"evilKey\":1}";
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.decode(2L, withUnknown, good));
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.parseIndexJson(withUnknown));
        String withUnknownNull = encoded.indexJson().substring(0, encoded.indexJson().length() - 1)
                + ",\"surprise\":null}";
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.parseIndexJson(withUnknownNull));
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.decode(
                2L, "{\"a\":1,\"a\":2}", good));
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.decode(
                2L, "{\"mirrorGen\":2.5}", good));
    }

    @Test
    void budgetsAndIndexValidation() {
        // >32 parts (1 MiB + 1 byte) rejected at encode.
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.encode(
                WORLD, "world", 0, 0, 1L, 1L, "i", null, null, 512,
                new byte[ChunkPdcCodec.MAX_TOTAL_BYTES + 1]));
        // cellCount bounds.
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.encode(
                WORLD, "world", 0, 0, 1L, 1L, "i", null, null, 513, new byte[] {1}));
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.encode(
                WORLD, "world", 0, 0, 1L, 1L, "i", null, null, 1, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> ChunkPdcCodec.encode(
                WORLD, "world", 0, 0, 1L, 1L, "i", null, null, 0, new byte[] {1}));
        // Bad index shapes constructed directly.
        assertThrows(IllegalArgumentException.class, () -> new ChunkPdcCodec.ChunkPaletteIndex(
                1, WORLD, "world", 0, 0, 1L, 1L, "i", null, null, 0, 5, 0,
                ChunkPdcCodec.EMPTY_SHA256));
        assertThrows(IllegalArgumentException.class, () -> new ChunkPdcCodec.ChunkPaletteIndex(
                1, WORLD, "world", 0, 0, 1L, 1L, "i", null, null, 1, 5, 2,
                ChunkPdcCodec.EMPTY_SHA256));
        assertThrows(IllegalArgumentException.class, () -> new ChunkPdcCodec.ChunkPaletteIndex(
                2, WORLD, "world", 0, 0, 1L, 1L, "i", null, null, 0, 0, 0,
                ChunkPdcCodec.EMPTY_SHA256));
        // Exactly 32 full parts encodes and round-trips.
        ChunkPdcCodec.EncodedChunkPdc max = ChunkPdcCodec.encode(
                WORLD, "world", 0, 0, 1L, 1L, "i", null, null, 512,
                new byte[ChunkPdcCodec.MAX_TOTAL_BYTES]);
        assertEquals(32, max.parts().size());
        assertTrue(ChunkPdcCodec.verifyRoundTrip(max));
    }
}
