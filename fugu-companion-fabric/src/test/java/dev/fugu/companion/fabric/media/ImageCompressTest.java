package dev.fugu.companion.fabric.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class ImageCompressTest {
    @Test
    void smallImageIsUnchanged() throws Exception {
        byte[] png = image(20, 20, false, 1);
        ImageCompress.Result result = ImageCompress.compress(png, "small.png");
        assertTrue(result.ok(), result.code());
        assertEquals("image/png", result.mime());
        assertEquals("UNCHANGED", result.note());
        assertEquals(png.length, result.outputBytes());
    }

    @Test
    void largeOpaquePngBecomesJpegUnderTheLimit() throws Exception {
        byte[] png = image(2200, 1500, false, 2);
        assertTrue(png.length > ImageFileCheck.MAX_BYTES, "test image should be oversized");

        ImageCompress.Result result = ImageCompress.compress(png, "large.png");

        assertTrue(result.ok(), result.code());
        assertEquals("image/jpeg", result.mime());
        assertTrue(result.outputBytes() <= ImageFileCheck.MAX_BYTES);
        assertEquals((byte) 0xFF, result.bytes()[0]);
        assertEquals((byte) 0xD8, result.bytes()[1]);
        assertTrue(result.changed());
    }

    @Test
    void transparentPngStaysPngOrReportsAlphaLoss() throws Exception {
        byte[] png = image(1400, 1100, true, 3);
        assertTrue(png.length > ImageFileCheck.MAX_BYTES, "test image should be oversized");

        ImageCompress.Result result = ImageCompress.compress(png, "transparent.png");

        assertTrue(result.ok(), result.code());
        assertTrue(result.outputBytes() <= ImageFileCheck.MAX_BYTES);
        assertTrue(
                "image/png".equals(result.mime())
                        || ("image/jpeg".equals(result.mime())
                                && result.note().contains("ALPHA_LOST")),
                result.mime() + " / " + result.note());
    }

    @Test
    void oversizedAnimationFormatsAreRejectedClearly() {
        byte[] gif = new byte[ImageFileCheck.MAX_BYTES + 1];
        gif[0] = 'G';
        gif[1] = 'I';
        gif[2] = 'F';
        gif[3] = '8';
        gif[4] = '9';
        gif[5] = 'a';
        assertEquals("GIF_OVERSIZED", ImageCompress.compress(gif, "anim.gif").code());

        byte[] webp = new byte[ImageFileCheck.MAX_BYTES + 1];
        webp[0] = 'R';
        webp[1] = 'I';
        webp[2] = 'F';
        webp[3] = 'F';
        webp[8] = 'W';
        webp[9] = 'E';
        webp[10] = 'B';
        webp[11] = 'P';
        assertEquals("WEBP_OVERSIZED", ImageCompress.compress(webp, "anim.webp").code());
    }

    @Test
    void brokenOversizedImageFailsWithoutThrowing() {
        byte[] broken = new byte[ImageFileCheck.MAX_BYTES + 1];
        broken[0] = (byte) 0x89;
        broken[1] = 0x50;
        broken[2] = 0x4E;
        broken[3] = 0x47;
        assertEquals("BAD_IMAGE", ImageCompress.compress(broken, "broken.png").code());
    }

    private static byte[] image(int width, int height, boolean transparent, long seed) throws Exception {
        BufferedImage image =
                new BufferedImage(
                        width, height, transparent ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Random random = new Random(seed);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int rgb = random.nextInt(0x1000000);
                if (transparent) {
                    image.setRGB(x, y, (random.nextInt(256) << 24) | rgb);
                } else {
                    image.setRGB(x, y, rgb);
                }
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", out));
        return out.toByteArray();
    }
}
