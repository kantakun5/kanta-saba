package dev.fugu.map.core.mesh;

/**
 * B-233 カスタムブロックのセクション内オーバーレイ入力。
 *
 * <p>x/y/z はセクションローカル座標 0..15、{@code stateByte} は 0..7、
 * {@code textureSha256} は 64 桁小文字 hex、
 * {@code resolution} は 16/32/64、{@code lightLevel} は 0..15。</p>
 */
public record CustomBlockOverlayInput(
        int x,
        int y,
        int z,
        MeshBlockFacing facing,
        byte stateByte,
        String textureSha256,
        int resolution,
        CustomBlockRenderLayer renderLayer,
        int lightLevel) {

    public CustomBlockOverlayInput {
        requireLocal(x, "x");
        requireLocal(y, "y");
        requireLocal(z, "z");
        if (facing == null) {
            throw new IllegalArgumentException("facing must not be null");
        }
        if (stateByte < 0 || stateByte > 7) {
            throw new IllegalArgumentException("stateByte out of range 0..7: " + stateByte);
        }
        if (!isLowercaseSha256Hex(textureSha256)) {
            throw new IllegalArgumentException("textureSha256 must be 64 lowercase hex chars");
        }
        if (resolution != 16 && resolution != 32 && resolution != 64) {
            throw new IllegalArgumentException("resolution must be 16/32/64: " + resolution);
        }
        if (renderLayer == null) {
            throw new IllegalArgumentException("renderLayer must not be null");
        }
        if (lightLevel < 0 || lightLevel > 15) {
            throw new IllegalArgumentException("lightLevel out of range 0..15: " + lightLevel);
        }
    }

    /** facingId (0..5) / renderLayerOrdinal (0..2) で作る副コンストラクタ。 */
    public CustomBlockOverlayInput(
            int x, int y, int z, int facingId, byte stateByte, String textureSha256,
            int resolution, int renderLayerOrdinal, int lightLevel) {
        this(x, y, z, MeshBlockFacing.fromId(facingId), stateByte, textureSha256,
                resolution, CustomBlockRenderLayer.fromOrdinal(renderLayerOrdinal), lightLevel);
    }

    public int facingId() {
        return facing.id();
    }

    public int localX() {
        return x;
    }

    public int localY() {
        return y;
    }

    public int localZ() {
        return z;
    }

    /** FM3D 伝送用に sha256 hex を 32 バイトへ変換する。 */
    public byte[] textureSha256Bytes() {
        byte[] out = new byte[32];
        for (int i = 0; i < 32; i++) {
            int hi = Character.digit(textureSha256.charAt(i * 2), 16);
            int lo = Character.digit(textureSha256.charAt(i * 2 + 1), 16);
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    public static String toSha256Hex(byte[] bytes32) {
        if (bytes32 == null || bytes32.length != 32) {
            throw new IllegalArgumentException("sha256 bytes must be exactly 32 bytes");
        }
        StringBuilder sb = new StringBuilder(64);
        for (byte b : bytes32) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    public static boolean isLowercaseSha256Hex(String value) {
        if (value == null || value.length() != 64) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static void requireLocal(int value, String name) {
        if (value < 0 || value > 15) {
            throw new IllegalArgumentException(name + " out of range 0..15: " + value);
        }
    }
}
