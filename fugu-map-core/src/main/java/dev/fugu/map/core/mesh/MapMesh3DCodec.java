package dev.fugu.map.core.mesh;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;

/**
 * FM3D v1 セクションメッシュコーデック（自己完結）。
 *
 * <p>形式: 4B magic {@code 0x464D3344} ("FM3D") + 1B version 1 +
 * chunkX/sectionY/chunkZ/sectionRev（各 int32, big-endian）+ zlib deflate ペイロード。
 * ペイロード順は不透過クワッド群・半透明クワッド群・カスタムブロック
 * オーバーレイ群に加え、プリミティブ/交差テンプレートクワッド群を続ける
 * （テンプレートを不透過群へ落とさず保持するため）。ヘッダ込上限
 * 131_072 B、展開後上限 1_048_576 B。不正マジック/版/サイズ超過/破損 zlib/
 * 展開後余剰バイトをすべて {@link IllegalArgumentException} で拒否する。</p>
 */
public final class MapMesh3DCodec {

    public static final int MAGIC_FM3D = 0x464D3344;
    public static final int VERSION_1 = 1;
    public static final int MAX_FM3D_BYTES = 131_072;
    public static final int MAX_DECOMPRESSED_BYTES = 1_048_576;
    public static final int MAX_EXPANDED_BYTES = MAX_DECOMPRESSED_BYTES;
    public static final int HEADER_BYTES = 4 + 1 + 4 + 4 + 4 + 4;

    private static final int QUAD_RECORD_BYTES = 17;
    private static final int OVERLAY_RECORD_BYTES = 40;
    private static final int TEMPLATE_RECORD_BYTES = 37;

    private MapMesh3DCodec() {
    }

    /** FM3D ペイロード（デコード結果／エンコード入力）。 */
    public record Payload(
            int chunkX,
            int sectionY,
            int chunkZ,
            int sectionRev,
            List<GreedySectionMesher.Quad> opaqueQuads,
            List<GreedySectionMesher.Quad> translucentQuads,
            List<CustomBlockOverlayInput> customBlockOverlays,
            List<GreedySectionMesher.TemplateQuad> primitiveQuads,
            List<GreedySectionMesher.TemplateQuad> crossQuads) {

        public Payload {
            if (sectionRev < 0) {
                throw new IllegalArgumentException("sectionRev must be >= 0: " + sectionRev);
            }
            opaqueQuads = copyList(opaqueQuads, "opaqueQuads");
            translucentQuads = copyList(translucentQuads, "translucentQuads");
            customBlockOverlays = copyList(customBlockOverlays, "customBlockOverlays");
            primitiveQuads = copyList(primitiveQuads, "primitiveQuads");
            crossQuads = copyList(crossQuads, "crossQuads");
        }

        /** 必須 3 群のみを指定するコンストラクタ（テンプレート群は空）。 */
        public Payload(int chunkX, int sectionY, int chunkZ, int sectionRev,
                       List<GreedySectionMesher.Quad> opaqueQuads,
                       List<GreedySectionMesher.Quad> translucentQuads,
                       List<CustomBlockOverlayInput> customBlockOverlays) {
            this(chunkX, sectionY, chunkZ, sectionRev, opaqueQuads, translucentQuads,
                    customBlockOverlays, List.of(), List.of());
        }

        private static <T> List<T> copyList(List<T> src, String name) {
            if (src == null) {
                throw new IllegalArgumentException(name + " must not be null");
            }
            for (T e : src) {
                if (e == null) {
                    throw new IllegalArgumentException(name + " must not contain null");
                }
            }
            return List.copyOf(src);
        }
    }

    public static Payload payloadOf(int chunkX, int sectionY, int chunkZ, int sectionRev,
                                    GreedySectionMesher.Result result) {
        if (result == null) {
            throw new IllegalArgumentException("result must not be null");
        }
        return new Payload(chunkX, sectionY, chunkZ, sectionRev,
                result.opaqueQuads(), result.translucentQuads(), result.customBlockOverlays(),
                result.primitiveQuads(), result.crossQuads());
    }

    public static Payload fromResult(int chunkX, int sectionY, int chunkZ, int sectionRev,
                                     GreedySectionMesher.Result result) {
        return payloadOf(chunkX, sectionY, chunkZ, sectionRev, result);
    }

    // ---------------------------------------------------------------- encode

    public static byte[] encode(Payload payload) {
        if (payload == null) {
            throw new IllegalArgumentException("payload must not be null");
        }
        byte[] raw = encodeRaw(payload);
        if (raw.length > MAX_DECOMPRESSED_BYTES) {
            throw new IllegalArgumentException("decompressed payload too large: " + raw.length);
        }
        byte[] compressed;
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (DeflaterOutputStream dos = new DeflaterOutputStream(bos, deflater)) {
                dos.write(raw);
            }
            compressed = bos.toByteArray();
        } catch (IOException e) {
            throw new IllegalArgumentException("zlib compression failed", e);
        } finally {
            deflater.end();
        }
        if (HEADER_BYTES + compressed.length > MAX_FM3D_BYTES) {
            throw new IllegalArgumentException("FM3D frame too large: "
                    + (HEADER_BYTES + compressed.length) + " > " + MAX_FM3D_BYTES);
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(HEADER_BYTES + compressed.length);
            DataOutputStream out = new DataOutputStream(bos);
            out.writeInt(MAGIC_FM3D);
            out.writeByte(VERSION_1);
            out.writeInt(payload.chunkX());
            out.writeInt(payload.sectionY());
            out.writeInt(payload.chunkZ());
            out.writeInt(payload.sectionRev());
            out.write(compressed);
            out.flush();
            return bos.toByteArray();
        } catch (IOException e) {
            throw new IllegalArgumentException("FM3D encoding failed", e);
        }
    }

    public static byte[] encodePayload(Payload payload) {
        return encode(payload);
    }

    private static byte[] encodeRaw(Payload payload) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bos);
            out.writeInt(payload.opaqueQuads().size());
            for (GreedySectionMesher.Quad q : payload.opaqueQuads()) {
                writeQuad(out, q);
            }
            out.writeInt(payload.translucentQuads().size());
            for (GreedySectionMesher.Quad q : payload.translucentQuads()) {
                writeQuad(out, q);
            }
            out.writeInt(payload.customBlockOverlays().size());
            for (CustomBlockOverlayInput o : payload.customBlockOverlays()) {
                writeOverlay(out, o);
            }
            out.writeInt(payload.primitiveQuads().size());
            for (GreedySectionMesher.TemplateQuad q : payload.primitiveQuads()) {
                writeTemplate(out, q);
            }
            out.writeInt(payload.crossQuads().size());
            for (GreedySectionMesher.TemplateQuad q : payload.crossQuads()) {
                writeTemplate(out, q);
            }
            out.flush();
            return bos.toByteArray();
        } catch (IOException e) {
            throw new IllegalArgumentException("FM3D payload encoding failed", e);
        }
    }

    private static void writeQuad(DataOutputStream out, GreedySectionMesher.Quad q) throws IOException {
        out.writeByte(q.direction().id());
        out.writeByte(q.plane());
        out.writeByte(q.u());
        out.writeByte(q.v());
        out.writeByte(q.width());
        out.writeByte(q.height());
        out.writeInt(q.textureLayerId());
        out.writeByte((q.biomeColorRgb() >> 16) & 0xFF);
        out.writeByte((q.biomeColorRgb() >> 8) & 0xFF);
        out.writeByte(q.biomeColorRgb() & 0xFF);
        out.writeByte(q.ao0());
        out.writeByte(q.ao1());
        out.writeByte(q.ao2());
        out.writeByte(q.ao3());
    }

    private static void writeOverlay(DataOutputStream out, CustomBlockOverlayInput o) throws IOException {
        out.writeByte(o.x());
        out.writeByte(o.y());
        out.writeByte(o.z());
        out.writeByte(o.facing().id());
        out.writeByte(o.stateByte());
        out.write(o.textureSha256Bytes());
        out.writeByte(o.resolution());
        out.writeByte(o.renderLayer().ordinalValue());
        out.writeByte(o.lightLevel());
    }

    private static void writeTemplate(DataOutputStream out, GreedySectionMesher.TemplateQuad q)
            throws IOException {
        out.writeByte(q.shape().ordinal());
        out.writeByte(q.category().ordinal());
        out.writeInt(q.textureLayerId());
        out.writeByte((q.biomeColorRgb() >> 16) & 0xFF);
        out.writeByte((q.biomeColorRgb() >> 8) & 0xFF);
        out.writeByte(q.biomeColorRgb() & 0xFF);
        out.writeByte(q.ao0());
        out.writeByte(q.ao1());
        out.writeByte(q.ao2());
        out.writeByte(q.ao3());
        for (int i = 0; i < 12; i++) {
            float v = q.vertex(i);
            int quantized = Math.round(v * 16.0f);
            if (quantized < 0 || quantized > 256 || Math.abs(v - quantized / 16.0f) > 1e-6f) {
                throw new IllegalArgumentException(
                        "template vertex must be a multiple of 1/16 within 0..16: " + v);
            }
            out.writeShort(quantized);
        }
    }

    // ---------------------------------------------------------------- decode

    public static Payload decode(byte[] data) {
        if (data == null) {
            throw new IllegalArgumentException("data must not be null");
        }
        if (data.length > MAX_FM3D_BYTES) {
            throw new IllegalArgumentException("FM3D frame too large: " + data.length
                    + " > " + MAX_FM3D_BYTES);
        }
        if (data.length < HEADER_BYTES + 2) {
            throw new IllegalArgumentException("FM3D frame too short: " + data.length);
        }
        ByteBuffer header = ByteBuffer.wrap(data);
        int magic = header.getInt();
        if (magic != MAGIC_FM3D) {
            throw new IllegalArgumentException("invalid FM3D magic: " + Integer.toHexString(magic));
        }
        int version = header.get() & 0xFF;
        if (version != VERSION_1) {
            throw new IllegalArgumentException("unsupported FM3D version: " + version);
        }
        int chunkX = header.getInt();
        int sectionY = header.getInt();
        int chunkZ = header.getInt();
        int sectionRev = header.getInt();
        if (sectionRev < 0) {
            throw new IllegalArgumentException("invalid sectionRev: " + sectionRev);
        }
        byte[] raw = inflate(data);
        return parseRaw(chunkX, sectionY, chunkZ, sectionRev, raw);
    }

    public static Payload decodePayload(byte[] data) {
        return decode(data);
    }

    private static byte[] inflate(byte[] data) {
        Inflater inflater = new Inflater();
        inflater.setInput(data, HEADER_BYTES, data.length - HEADER_BYTES);
        ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.min(MAX_DECOMPRESSED_BYTES, 8192));
        byte[] buf = new byte[8192];
        int remaining = 0;
        try {
            while (!inflater.finished()) {
                int n;
                try {
                    n = inflater.inflate(buf);
                } catch (DataFormatException e) {
                    throw new IllegalArgumentException("corrupt zlib payload", e);
                }
                if (n > 0) {
                    if (bos.size() + n > MAX_DECOMPRESSED_BYTES) {
                        throw new IllegalArgumentException("decompressed payload exceeds Zip Bomb cap "
                                + MAX_DECOMPRESSED_BYTES);
                    }
                    bos.write(buf, 0, n);
                } else if (inflater.finished()) {
                    break;
                } else {
                    throw new IllegalArgumentException("truncated zlib payload");
                }
            }
            remaining = inflater.getRemaining();
        } finally {
            inflater.end();
        }
        if (remaining > 0) {
            throw new IllegalArgumentException("trailing bytes after zlib stream: " + remaining);
        }
        return bos.toByteArray();
    }

    private static Payload parseRaw(int chunkX, int sectionY, int chunkZ, int sectionRev, byte[] raw) {
        ByteBuffer bb = ByteBuffer.wrap(raw);
        List<GreedySectionMesher.Quad> opaque = readQuads(bb);
        List<GreedySectionMesher.Quad> translucent = readQuads(bb);
        List<CustomBlockOverlayInput> overlays = readOverlays(bb);
        List<GreedySectionMesher.TemplateQuad> primitive = readTemplates(bb);
        List<GreedySectionMesher.TemplateQuad> cross = readTemplates(bb);
        if (bb.hasRemaining()) {
            throw new IllegalArgumentException("trailing bytes in decompressed FM3D payload: "
                    + bb.remaining());
        }
        return new Payload(chunkX, sectionY, chunkZ, sectionRev, opaque, translucent, overlays,
                primitive, cross);
    }

    private static int readCount(ByteBuffer bb, int minRecordBytes, String name) {
        require(bb, 4, name + " count");
        int count = bb.getInt();
        if (count < 0) {
            throw new IllegalArgumentException(name + " count must be >= 0: " + count);
        }
        if (count > bb.remaining() / Math.max(1, minRecordBytes)) {
            throw new IllegalArgumentException(name + " count exceeds payload size: " + count);
        }
        return count;
    }

    private static List<GreedySectionMesher.Quad> readQuads(ByteBuffer bb) {
        int count = readCount(bb, QUAD_RECORD_BYTES, "quad");
        List<GreedySectionMesher.Quad> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            require(bb, QUAD_RECORD_BYTES, "quad record");
            MeshBlockFacing direction = MeshBlockFacing.fromId(readU8(bb));
            int plane = readU8(bb);
            int u = readU8(bb);
            int v = readU8(bb);
            int width = readU8(bb);
            int height = readU8(bb);
            int texture = bb.getInt();
            int biome = readRgb(bb);
            int ao0 = readU8(bb);
            int ao1 = readU8(bb);
            int ao2 = readU8(bb);
            int ao3 = readU8(bb);
            out.add(new GreedySectionMesher.Quad(direction, plane, u, v, width, height,
                    texture, biome, ao0, ao1, ao2, ao3));
        }
        return out;
    }

    private static List<CustomBlockOverlayInput> readOverlays(ByteBuffer bb) {
        int count = readCount(bb, OVERLAY_RECORD_BYTES, "overlay");
        List<CustomBlockOverlayInput> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            require(bb, OVERLAY_RECORD_BYTES, "overlay record");
            int x = readU8(bb);
            int y = readU8(bb);
            int z = readU8(bb);
            MeshBlockFacing facing = MeshBlockFacing.fromId(readU8(bb));
            byte state = (byte) readU8(bb);
            byte[] sha = new byte[32];
            bb.get(sha);
            String hex = CustomBlockOverlayInput.toSha256Hex(sha);
            int resolution = readU8(bb);
            CustomBlockRenderLayer layer = CustomBlockRenderLayer.fromOrdinal(readU8(bb));
            int light = readU8(bb);
            out.add(new CustomBlockOverlayInput(x, y, z, facing, state, hex, resolution, layer, light));
        }
        return out;
    }

    private static List<GreedySectionMesher.TemplateQuad> readTemplates(ByteBuffer bb) {
        int count = readCount(bb, TEMPLATE_RECORD_BYTES, "template");
        List<GreedySectionMesher.TemplateQuad> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            require(bb, TEMPLATE_RECORD_BYTES, "template record");
            PrimitiveShape shape = enumByOrdinal(PrimitiveShape.values(), readU8(bb), "shape");
            BlockRenderCategory category = enumByOrdinal(
                    BlockRenderCategory.values(), readU8(bb), "category");
            int texture = bb.getInt();
            int biome = readRgb(bb);
            int ao0 = readU8(bb);
            int ao1 = readU8(bb);
            int ao2 = readU8(bb);
            int ao3 = readU8(bb);
            float[] verts = new float[12];
            for (int j = 0; j < 12; j++) {
                int q = readU16(bb);
                if (q > 256) {
                    throw new IllegalArgumentException("template vertex out of range: " + (q / 16.0));
                }
                verts[j] = q / 16.0f;
            }
            out.add(new GreedySectionMesher.TemplateQuad(shape, category, verts, texture, biome,
                    ao0, ao1, ao2, ao3));
        }
        return out;
    }

    private static <E extends Enum<E>> E enumByOrdinal(E[] values, int ordinal, String name) {
        if (ordinal < 0 || ordinal >= values.length) {
            throw new IllegalArgumentException("invalid " + name + " ordinal: " + ordinal);
        }
        return values[ordinal];
    }

    private static int readRgb(ByteBuffer bb) {
        require(bb, 3, "rgb");
        return (readU8(bb) << 16) | (readU8(bb) << 8) | readU8(bb);
    }

    private static int readU8(ByteBuffer bb) {
        require(bb, 1, "u8");
        return bb.get() & 0xFF;
    }

    private static int readU16(ByteBuffer bb) {
        require(bb, 2, "u16");
        return bb.getShort() & 0xFFFF;
    }

    private static void require(ByteBuffer bb, int n, String what) {
        if (bb.remaining() < n) {
            throw new IllegalArgumentException("truncated FM3D payload while reading " + what);
        }
    }
}
