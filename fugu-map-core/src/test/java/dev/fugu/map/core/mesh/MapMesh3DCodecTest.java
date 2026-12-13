package dev.fugu.map.core.mesh;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import org.junit.jupiter.api.Test;

class MapMesh3DCodecTest {

    private static final String SHA = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private static GreedySectionMesher.Quad quad(int tex) {
        return new GreedySectionMesher.Quad(MeshBlockFacing.UP, 6, 5, 5, 3, 2, tex, 0x12AB34, 3, 2, 1, 0);
    }

    private static CustomBlockOverlayInput overlay() {
        return new CustomBlockOverlayInput(1, 2, 3, MeshBlockFacing.EAST, (byte) 5, SHA, 32,
                CustomBlockRenderLayer.CUTOUT, 9);
    }

    private static GreedySectionMesher.TemplateQuad template(
            PrimitiveShape shape, BlockRenderCategory category, float[] verts) {
        return new GreedySectionMesher.TemplateQuad(shape, category, verts, 4, 0xFFFFFF, 3, 3, 3, 3);
    }

    private static MapMesh3DCodec.Payload samplePayload() {
        GreedySectionMesher.TemplateQuad prim = template(PrimitiveShape.SLAB_BOTTOM,
                BlockRenderCategory.PRIMITIVE_SHAPE,
                new float[]{0, 0, 0, 1, 0, 0, 1, 0.5f, 0, 0, 0.5f, 0});
        GreedySectionMesher.TemplateQuad cross = template(PrimitiveShape.NONE,
                BlockRenderCategory.CROSS_QUAD,
                new float[]{0, 0, 0, 1, 0, 1, 1, 1, 1, 0, 1, 0});
        return new MapMesh3DCodec.Payload(-5, 3, 9, 42,
                List.of(quad(1), quad(2)), List.of(quad(3)), List.of(overlay()),
                List.of(prim), List.of(cross));
    }

    @Test
    void constantsAreSelfDefined() {
        assertEquals(0x464D3344, MapMesh3DCodec.MAGIC_FM3D);
        assertEquals('F', (MapMesh3DCodec.MAGIC_FM3D >>> 24) & 0xFF);
        assertEquals('M', (MapMesh3DCodec.MAGIC_FM3D >>> 16) & 0xFF);
        assertEquals('3', (MapMesh3DCodec.MAGIC_FM3D >>> 8) & 0xFF);
        assertEquals('D', MapMesh3DCodec.MAGIC_FM3D & 0xFF);
        assertEquals(1, MapMesh3DCodec.VERSION_1);
        assertEquals(131_072, MapMesh3DCodec.MAX_FM3D_BYTES);
        assertEquals(1_048_576, MapMesh3DCodec.MAX_DECOMPRESSED_BYTES);
    }

    @Test
    void roundTripEmpty() {
        var payload = new MapMesh3DCodec.Payload(0, -1, 0, 0, List.of(), List.of(), List.of());
        byte[] encoded = MapMesh3DCodec.encode(payload);
        assertTrue(encoded.length <= MapMesh3DCodec.MAX_FM3D_BYTES);
        assertEquals(payload, MapMesh3DCodec.decode(encoded));
    }

    @Test
    void roundTripPopulated() {
        var payload = samplePayload();
        byte[] encoded = MapMesh3DCodec.encode(payload);
        assertEquals(0x46, encoded[0] & 0xFF);
        assertEquals(0x4D, encoded[1] & 0xFF);
        assertEquals(0x33, encoded[2] & 0xFF);
        assertEquals(0x44, encoded[3] & 0xFF);
        assertEquals(1, encoded[4] & 0xFF);
        var decoded = MapMesh3DCodec.decode(encoded);
        assertEquals(payload, decoded);
        assertEquals(-5, decoded.chunkX());
        assertEquals(3, decoded.sectionY());
        assertEquals(9, decoded.chunkZ());
        assertEquals(42, decoded.sectionRev());
        assertEquals(1, decoded.primitiveQuads().size());
        assertArrayEquals(new float[]{0, 0, 0, 1, 0, 0, 1, 0.5f, 0, 0, 0.5f, 0},
                decoded.primitiveQuads().get(0).vertices(), 1e-6f);
        assertEquals(5, decoded.customBlockOverlays().get(0).stateByte());
    }

    @Test
    void mesherIntegrationRoundTrip() {
        ChunkSectionInput in = ChunkSectionInput.builder()
                .set(0, 0, 0, BlockRenderCategory.FULL_OPAQUE)
                .set(2, 0, 0, BlockRenderCategory.TRANSLUCENT)
                .set(4, 0, 0, BlockRenderCategory.PRIMITIVE_SHAPE, PrimitiveShape.SLAB_TOP, 2, 0xFFFFFF)
                .set(6, 0, 0, BlockRenderCategory.CROSS_QUAD)
                .addOverlay(overlay())
                .build();
        var result = new GreedySectionMesher().mesh(in);
        var payload = MapMesh3DCodec.payloadOf(10, 2, -3, 7, result);
        assertEquals(payload, MapMesh3DCodec.decode(MapMesh3DCodec.encode(payload)));
    }

    @Test
    void rejectsBadMagicAndVersion() {
        byte[] encoded = MapMesh3DCodec.encode(samplePayload());
        byte[] badMagic = encoded.clone();
        badMagic[0] = 0;
        assertThrows(IllegalArgumentException.class, () -> MapMesh3DCodec.decode(badMagic));
        byte[] badVersion = encoded.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> MapMesh3DCodec.decode(badVersion));
        byte[] oldVersion = encoded.clone();
        oldVersion[4] = 0;
        assertThrows(IllegalArgumentException.class, () -> MapMesh3DCodec.decode(oldVersion));
    }

    @Test
    void rejectsTruncatedAndCorruptZlib() {
        byte[] encoded = MapMesh3DCodec.encode(samplePayload());
        assertThrows(IllegalArgumentException.class,
                () -> MapMesh3DCodec.decode(Arrays.copyOf(encoded, encoded.length / 2)));
        assertThrows(IllegalArgumentException.class,
                () -> MapMesh3DCodec.decode(new byte[0]));
        assertThrows(IllegalArgumentException.class,
                () -> MapMesh3DCodec.decode(null));
        byte[] corrupt = encoded.clone();
        corrupt[corrupt.length - 1] ^= (byte) 0xFF; // zlib Adler チェック破損
        assertThrows(IllegalArgumentException.class, () -> MapMesh3DCodec.decode(corrupt));
        byte[] garbageBody = encoded.clone();
        Arrays.fill(garbageBody, MapMesh3DCodec.HEADER_BYTES, garbageBody.length, (byte) 0xFF);
        assertThrows(IllegalArgumentException.class, () -> MapMesh3DCodec.decode(garbageBody));
    }

    @Test
    void rejectsTrailingBytesAfterStreamAndInPayload() {
        byte[] encoded = MapMesh3DCodec.encode(samplePayload());
        byte[] appended = Arrays.copyOf(encoded, encoded.length + 1);
        assertThrows(IllegalArgumentException.class, () -> MapMesh3DCodec.decode(appended));

        // 展開後ペイロード末尾に余剰バイトを付けた正規 zlib フレーム。
        byte[] raw = new byte[21];
        ByteBuffer bb = ByteBuffer.wrap(raw);
        for (int i = 0; i < 5; i++) {
            bb.putInt(0);
        }
        raw[20] = 1;
        assertThrows(IllegalArgumentException.class, () -> MapMesh3DCodec.decode(craftFrame(raw)));
    }

    @Test
    void rejectsZipBombExpandedPayload() {
        byte[] raw = new byte[MapMesh3DCodec.MAX_DECOMPRESSED_BYTES + 1];
        byte[] frame = craftFrame(raw);
        assertTrue(frame.length <= MapMesh3DCodec.MAX_FM3D_BYTES);
        assertThrows(IllegalArgumentException.class, () -> MapMesh3DCodec.decode(frame));
    }

    @Test
    void rejectsOversizedFrameOnDecodeAndEncode() {
        assertThrows(IllegalArgumentException.class,
                () -> MapMesh3DCodec.decode(new byte[MapMesh3DCodec.MAX_FM3D_BYTES + 1]));

        Random rnd = new Random(42L);
        List<GreedySectionMesher.Quad> many = new ArrayList<>();
        for (int i = 0; i < 20_000; i++) {
            many.add(new GreedySectionMesher.Quad(MeshBlockFacing.UP, 6,
                    rnd.nextInt(16), rnd.nextInt(16), 1, 1,
                    rnd.nextInt() & 0x7FFFFFFF, rnd.nextInt(0x1000000),
                    rnd.nextInt(4), rnd.nextInt(4), rnd.nextInt(4), rnd.nextInt(4)));
        }
        var big = new MapMesh3DCodec.Payload(0, 0, 0, 1, many, List.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> MapMesh3DCodec.encode(big));
    }

    @Test
    void rejectsInvalidCountsInRawPayload() {
        byte[] raw = new byte[20];
        ByteBuffer.wrap(raw).putInt(-1);
        assertThrows(IllegalArgumentException.class, () -> MapMesh3DCodec.decode(craftFrame(raw)));

        byte[] raw2 = new byte[20];
        ByteBuffer.wrap(raw2).putInt(999999);
        assertThrows(IllegalArgumentException.class, () -> MapMesh3DCodec.decode(craftFrame(raw2)));
    }

    @Test
    void rejectsNegativeSectionRev() {
        assertThrows(IllegalArgumentException.class, () -> new MapMesh3DCodec.Payload(
                0, 0, 0, -1, List.of(), List.of(), List.of()));
        byte[] encoded = MapMesh3DCodec.encode(samplePayload());
        encoded[17] = (byte) 0xFF; // sectionRev 先頭バイト -> 負値化
        encoded[18] = (byte) 0xFF;
        encoded[19] = (byte) 0xFF;
        encoded[20] = (byte) 0xFF;
        assertThrows(IllegalArgumentException.class, () -> MapMesh3DCodec.decode(encoded));
    }

    private static byte[] craftFrame(byte[] raw) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            DeflaterOutputStream dos = new DeflaterOutputStream(bos, new Deflater(Deflater.BEST_COMPRESSION));
            dos.write(raw);
            dos.close();
            byte[] compressed = bos.toByteArray();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write((MapMesh3DCodec.MAGIC_FM3D >>> 24) & 0xFF);
            out.write((MapMesh3DCodec.MAGIC_FM3D >>> 16) & 0xFF);
            out.write((MapMesh3DCodec.MAGIC_FM3D >>> 8) & 0xFF);
            out.write(MapMesh3DCodec.MAGIC_FM3D & 0xFF);
            out.write(MapMesh3DCodec.VERSION_1);
            out.write(new byte[16]); // chunkX/sectionY/chunkZ/sectionRev = 0
            out.write(compressed);
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
