package dev.fugu.map.gateway.proxy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.UUID;
import javax.imageio.ImageIO;

/**
 * Built-in valid 64x64 Steve and Alex PNG skins for offline bots and skin fetch fallbacks.
 */
public final class FallbackSkinPng {
    private static final byte[] STEVE_PNG = buildSkinPng(false);
    private static final byte[] ALEX_PNG = buildSkinPng(true);

    private FallbackSkinPng() {
    }

    public static byte[] stevePng() {
        return STEVE_PNG.clone();
    }

    public static byte[] alexPng() {
        return ALEX_PNG.clone();
    }

    public static byte[] forUuid(UUID uuid) {
        if (uuid != null && (uuid.hashCode() & 1) != 0) {
            return alexPng();
        }
        return stevePng();
    }

    private static byte[] buildSkinPng(boolean slim) {
        BufferedImage img = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        int skin = slim ? 0xFFF3C6A5 : 0xFFE6B08A;
        int hair = slim ? 0xFFD27D3E : 0xFF422918;
        int eyes = slim ? 0xFF3E7A2F : 0xFF3D5BB8;
        int shirt = slim ? 0xFF5FA845 : 0xFF1AA8A8;
        int pants = slim ? 0xFF4A3D32 : 0xFF2B358C;
        int shoes = 0xFF383838;

        // Head base (0..32, 0..16)
        fillRect(img, 0, 0, 32, 16, skin);
        // Hair top & back
        fillRect(img, 8, 0, 8, 8, hair);
        fillRect(img, 24, 8, 8, 8, hair);
        fillRect(img, 8, 8, 8, 2, hair);
        // Eyes & mouth on front face (8..16, 8..16)
        fillRect(img, 9, 11, 2, 1, 0xFFFFFFFF);
        fillRect(img, 10, 11, 1, 1, eyes);
        fillRect(img, 13, 11, 2, 1, 0xFFFFFFFF);
        fillRect(img, 13, 11, 1, 1, eyes);
        fillRect(img, 11, 14, 2, 1, 0xFFB87058);

        // Torso (16..40, 16..32)
        fillRect(img, 16, 16, 24, 16, shirt);

        // Right Leg (0..16, 16..32) & Left Leg (16..32, 48..64)
        fillRect(img, 0, 16, 16, 12, pants);
        fillRect(img, 0, 28, 16, 4, shoes);
        fillRect(img, 16, 48, 16, 12, pants);
        fillRect(img, 16, 60, 16, 4, shoes);

        // Right Arm (40..56, 16..32) & Left Arm (32..48, 48..64)
        int armW = slim ? 14 : 16;
        fillRect(img, 40, 16, armW, 6, shirt);
        fillRect(img, 40, 22, armW, 10, skin);
        fillRect(img, 32, 48, armW, 6, shirt);
        fillRect(img, 32, 54, armW, 10, skin);

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(1024)) {
            if (!ImageIO.write(img, "png", baos)) {
                throw new IllegalStateException("PNG ImageIO writer unavailable");
            }
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode fallback skin PNG", ex);
        }
    }

    private static void fillRect(BufferedImage img, int x, int y, int w, int h, int argb) {
        for (int dy = 0; dy < h; dy++) {
            for (int dx = 0; dx < w; dx++) {
                img.setRGB(x + dx, y + dy, argb);
            }
        }
    }
}
