package dev.fugu.map.core.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.map.core.protocol.MapTileCodec.ChunkTile;
import dev.fugu.map.core.protocol.MapTileCodec.Frame;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.Deflater;
import org.junit.jupiter.api.Test;

class MapTileCodecTest {

    private static ChunkTile chunk(int cx, int cz, long rev, boolean cave) {
        int[] palette = { 0xFF3A7D44, 0xFF8B8B8B };
        byte[] indices = new byte[256];
        byte[] elevations = new byte[256];
        for (int i = 0; i < 256; i++) {
            indices[i] = (byte) (i % 2);
            elevations[i] = (byte) (64 + (i % 16));
        }
        if (!cave) {
            return new ChunkTile(cx, cz, rev, palette, indices, elevations, new int[0], new byte[0], new byte[0]);
        }
        byte[] caveIdx = new byte[256];
        byte[] caveElev = new byte[256];
        Arrays.fill(caveIdx, (byte) 1);
        Arrays.fill(caveElev, (byte) 32);
        return new ChunkTile(cx, cz, rev, palette, indices, elevations, new int[] { 0xFF111111, 0xFF222222 },
                caveIdx, caveElev);
    }

    @Test
    void roundTripSurfaceOnly() {
        ChunkTile tile = chunk(3, -7, 123L, false);
        Frame frame = new Frame(9L, List.of(tile));
        Frame dec = MapTileCodec.decode(MapTileCodec.encode(frame));
        assertEquals(9L, dec.worldGen());
        assertEquals(1, dec.chunks().size());
        assertEquals(tile, dec.chunks().get(0));
        assertArrayEquals(tile.surfaceIndices(), dec.chunks().get(0).surfaceIndices());
        assertArrayEquals(tile.surfaceElevations(), dec.chunks().get(0).surfaceElevations());
    }

    @Test
    void roundTripWithCaveLayer() {
        ChunkTile tile = chunk(0, 0, 1L, true);
        Frame dec = MapTileCodec.decode(MapTileCodec.encode(new Frame(1L, List.of(tile))));
        assertEquals(tile, dec.chunks().get(0));
        assertEquals(2, dec.chunks().get(0).cavePaletteArgb().length);
    }

    @Test
    void max48ChunksPerFrame() {
        List<ChunkTile> tiles = new ArrayList<>();
        for (int i = 0; i < 48; i++) {
            tiles.add(chunk(i, 0, i, false));
        }
        Frame dec = MapTileCodec.decode(MapTileCodec.encode(new Frame(1L, tiles)));
        assertEquals(48, dec.chunks().size());
        assertThrows(IllegalArgumentException.class, () -> new Frame(1L, tilesWith(49)));
    }

    private static List<ChunkTile> tilesWith(int n) {
        List<ChunkTile> tiles = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            tiles.add(chunk(i, 0, i, false));
        }
        return tiles;
    }

    @Test
    void validationRejections() {
        byte[] indices = new byte[256];
        byte[] elevations = new byte[256];
        // palette index out of range
        indices[0] = 5;
        assertThrows(IllegalArgumentException.class, () -> new ChunkTile(0, 0, 0,
                new int[] { 0 }, indices, elevations, new int[0], new byte[0], new byte[0]));
        indices[0] = 0;
        assertThrows(IllegalArgumentException.class, () -> new ChunkTile(0, 0, -1,
                new int[] { 0 }, indices, elevations, new int[0], new byte[0], new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new ChunkTile(0, 0, 0,
                new int[0], indices, elevations, new int[0], new byte[0], new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new ChunkTile(0, 0, 0,
                new int[] { 0 }, new byte[255], elevations, new int[0], new byte[0], new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new ChunkTile(0, 0, 0,
                new int[] { 0 }, indices, new byte[10], new int[0], new byte[0], new byte[0]));
        // cave indices without cave palette
        assertThrows(IllegalArgumentException.class, () -> new ChunkTile(0, 0, 0,
                new int[] { 0 }, indices, elevations, new int[0], indices, elevations));
        // cave palette but missing cave arrays
        assertThrows(IllegalArgumentException.class, () -> new ChunkTile(0, 0, 0,
                new int[] { 0 }, indices, elevations, new int[] { 1 }, new byte[0], new byte[0]));
        // cave index out of range
        byte[] caveIdx = new byte[256];
        caveIdx[3] = 9;
        assertThrows(IllegalArgumentException.class, () -> new ChunkTile(0, 0, 0,
                new int[] { 0 }, indices, elevations, new int[] { 1 }, caveIdx, elevations));
        assertThrows(IllegalArgumentException.class, () -> new Frame(-1L, List.of()));
    }

    @Test
    void strictFramingRejections() {
        byte[] good = MapTileCodec.encode(new Frame(1L, List.of(chunk(0, 0, 0, false))));
        byte[] badMagic = good.clone();
        badMagic[1] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> MapTileCodec.decode(badMagic));
        byte[] badVersion = good.clone();
        badVersion[4] = 7;
        assertThrows(IllegalArgumentException.class, () -> MapTileCodec.decode(badVersion));
        assertThrows(IllegalArgumentException.class,
                () -> MapTileCodec.decode(Arrays.copyOf(good, good.length + 1)));
        assertThrows(IllegalArgumentException.class,
                () -> MapTileCodec.decode(Arrays.copyOf(good, good.length - 1)));
        byte[] oversize = Arrays.copyOf(good, MapProtocolConstants.MAX_FMT1_BYTES + 1);
        assertThrows(IllegalArgumentException.class, () -> MapTileCodec.decode(oversize));
    }

    @Test
    void zipBombExpansionCapped() throws Exception {
        // Inflated payload of 128 KiB of zeros must be rejected at the 64 KiB cap.
        byte[] big = new byte[128 * 1024];
        byte[] compressed = deflate(big);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeInt(MapProtocolConstants.MAGIC_FMT1);
        dos.writeByte(1);
        dos.writeLong(1L);
        dos.writeInt(1);
        dos.write(compressed);
        dos.flush();
        assertThrows(IllegalArgumentException.class, () -> MapTileCodec.decode(baos.toByteArray()));
    }

    @Test
    void tinyInflatedButWrongChunkCountRejected() throws Exception {
        // Header claims 49 chunks even though payload is tiny/invalid for that many.
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeInt(MapProtocolConstants.MAGIC_FMT1);
        dos.writeByte(1);
        dos.writeLong(1L);
        dos.writeInt(49);
        dos.write(deflate(new byte[0]));
        dos.flush();
        assertThrows(IllegalArgumentException.class, () -> MapTileCodec.decode(baos.toByteArray()));
    }

    @Test
    void corruptedZlibRejected() throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeInt(MapProtocolConstants.MAGIC_FMT1);
        dos.writeByte(1);
        dos.writeLong(1L);
        dos.writeInt(1);
        dos.write(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 });
        dos.flush();
        assertThrows(IllegalArgumentException.class, () -> MapTileCodec.decode(baos.toByteArray()));
        assertTrue(MapTileCodec.MAX_INFLATED_BYTES == 64 * 1024);
    }

    private static byte[] deflate(byte[] data) {
        Deflater deflater = new Deflater();
        deflater.setInput(data);
        deflater.finish();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] tmp = new byte[1024];
        while (!deflater.finished()) {
            int n = deflater.deflate(tmp);
            baos.write(tmp, 0, n);
        }
        deflater.end();
        return baos.toByteArray();
    }
}
