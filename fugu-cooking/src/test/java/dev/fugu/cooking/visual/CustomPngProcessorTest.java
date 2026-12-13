package dev.fugu.cooking.visual;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class CustomPngProcessorTest {

    private static byte[] png(int w, int h, int argb) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                img.setRGB(x, y, argb);
            }
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(img, "png", baos));
        return baos.toByteArray();
    }

    private static byte[] fakeBombPng(int w, int h) {
        byte[] out = new byte[8 + 4 + 4 + 13 + 4 + 12];
        byte[] sig = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(sig, 0, out, 0, 8);
        out[11] = 13;
        System.arraycopy("IHDR".getBytes(StandardCharsets.US_ASCII), 0, out, 12, 4);
        out[16] = (byte) (w >>> 24);
        out[17] = (byte) (w >>> 16);
        out[18] = (byte) (w >>> 8);
        out[19] = (byte) w;
        out[20] = (byte) (h >>> 24);
        out[21] = (byte) (h >>> 16);
        out[22] = (byte) (h >>> 8);
        out[23] = (byte) h;
        out[24] = 8;
        out[25] = 6;
        return out;
    }

    @Test
    void rejectsIhdrBombFakeSignatureAndOversizeBeforeDecode() throws Exception {
        assertThrows(IllegalArgumentException.class,
                () -> CustomPngProcessor.normalize(fakeBombPng(2049, 2049)));
        assertThrows(IllegalArgumentException.class,
                () -> CustomPngProcessor.normalize(fakeBombPng(2048, 2048)));
        byte[] valid = png(16, 16, 0xFFFF0000);
        byte[] oversize = Arrays.copyOf(valid, 65_537);
        assertThrows(IllegalArgumentException.class, () -> CustomPngProcessor.normalize(oversize));
        byte[] fakeSig = valid.clone();
        fakeSig[0] = 0x00;
        assertThrows(IllegalArgumentException.class, () -> CustomPngProcessor.normalize(fakeSig));
        byte[] notPng = "this is definitely not a png file at all........".getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> CustomPngProcessor.normalize(notPng));
        byte[] transparent = png(16, 16, 0x00000000);
        assertThrows(IllegalArgumentException.class, () -> CustomPngProcessor.normalize(transparent));
    }

    @Test
    void square16_24_32KeepOriginalSize() throws Exception {
        for (int size : new int[] {16, 24, 32}) {
            CustomPngProcessor.NormalizedPng out =
                    CustomPngProcessor.normalize(png(size, size, 0xFF112233));
            assertEquals(size, out.width(), "size " + size);
            assertEquals(size, out.height(), "size " + size);
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(out.pngBytes()));
            assertEquals(size, decoded.getWidth());
        }
    }

    @Test
    void nonSquareDownscalesKeepingAspectRatio() throws Exception {
        CustomPngProcessor.NormalizedPng out = CustomPngProcessor.normalize(png(64, 48, 0xFF00FF00));
        assertEquals(32, out.width());
        assertEquals(24, out.height());
        CustomPngProcessor.NormalizedPng small = CustomPngProcessor.normalize(png(7, 5, 0xFF0000FF));
        assertEquals(7, small.width());
        assertEquals(5, small.height());
    }

    @Test
    void metadataChunksAreStrippedByReEncode() throws Exception {
        byte[] valid = png(16, 16, 0xFF445566);
        byte[] withText = insertTextChunk(valid, "Comment", "secret-metadata-marker");
        assertTrue(contains(withText, "tEXt".getBytes(StandardCharsets.US_ASCII)));
        CustomPngProcessor.NormalizedPng out = CustomPngProcessor.normalize(withText);
        assertFalse(contains(out.pngBytes(), "tEXt".getBytes(StandardCharsets.US_ASCII)));
        assertFalse(contains(out.pngBytes(), "secret-metadata-marker".getBytes(StandardCharsets.US_ASCII)));
        assertEquals(16, out.width());
    }

    @Test
    void paletteGridCapsAt32ColorsAndMarksTransparency() throws Exception {
        BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                int idx = y * 8 + x;
                img.setRGB(x, y, 0xFF000000 | (idx * 0x010101));
            }
        }
        img.setRGB(0, 0, 0x00000000);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(img, "png", baos));
        CustomPngProcessor.PaletteCharGrid grid =
                CustomPngProcessor.toPaletteAndCharGrid(CustomPngProcessor.normalize(baos.toByteArray()).pngBytes());
        assertTrue(grid.paletteHex().size() <= 32, "palette=" + grid.paletteHex().size());
        assertEquals(8, grid.gridRows().size());
        assertEquals('.', grid.gridRows().get(0).charAt(0));
        for (String row : grid.gridRows()) {
            assertEquals(8, row.length());
        }
        String prompt = grid.toPromptText();
        assertTrue(prompt.contains("PALETTE:"));
        assertTrue(prompt.contains("GRID (8x8):"));
    }

    @Test
    void paletteGridUsesExactColorsWhenFew() throws Exception {
        BufferedImage img = new BufferedImage(4, 2, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, 0xFFFF0000);
        img.setRGB(1, 0, 0xFF00FF00);
        img.setRGB(2, 0, 0xFFFF0000);
        img.setRGB(3, 0, 0x00000000);
        img.setRGB(0, 1, 0xFF00FF00);
        img.setRGB(1, 1, 0xFFFF0000);
        img.setRGB(2, 1, 0x00000000);
        img.setRGB(3, 1, 0x00000000);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(img, "png", baos));
        CustomPngProcessor.PaletteCharGrid grid = CustomPngProcessor.toPaletteAndCharGrid(baos.toByteArray());
        assertEquals(2, grid.paletteHex().size());
        assertEquals('.', grid.gridRows().get(0).charAt(3));
        assertFalse(grid.gridRows().get(0).contains(".".repeat(2)));
    }

    @Test
    void renderIcon24Produces24x24Png() throws Exception {
        List<String> rows = new java.util.ArrayList<>();
        rows.add("1111" + ".".repeat(20));
        for (int i = 1; i < 24; i++) {
            rows.add(".".repeat(24));
        }
        byte[] pngBytes = CustomPngProcessor.renderIcon24ToPng(rows, Map.of("1", "#FF0000"));
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(pngBytes));
        assertEquals(24, decoded.getWidth());
        assertEquals(24, decoded.getHeight());
        assertEquals(0xFFFF0000, decoded.getRGB(0, 0));
        assertEquals(0, decoded.getRGB(5, 5) >>> 24);
        assertThrows(IllegalArgumentException.class,
                () -> CustomPngProcessor.renderIcon24ToPng(List.of("short"), Map.of()));
    }

    @Test
    void toPaletteRejectsBombOversizeAndNonPngInsteadOfDecodingRaw() throws Exception {
        assertThrows(IllegalArgumentException.class,
                () -> CustomPngProcessor.toPaletteAndCharGrid(fakeBombPng(2049, 2049)));
        assertThrows(IllegalArgumentException.class,
                () -> CustomPngProcessor.toPaletteAndCharGrid(fakeBombPng(2048, 2048)));
        byte[] valid = png(16, 16, 0xFFFF0000);
        byte[] oversize = Arrays.copyOf(valid, 65_537);
        assertThrows(IllegalArgumentException.class,
                () -> CustomPngProcessor.toPaletteAndCharGrid(oversize));
        byte[] notPng = "this is definitely not a png file at all........".getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class,
                () -> CustomPngProcessor.toPaletteAndCharGrid(notPng));
        // A valid large image is normalized (<=32x32) before palette conversion, not rejected.
        var grid = CustomPngProcessor.toPaletteAndCharGrid(png(64, 48, 0xFF00FF00));
        assertEquals(32, grid.width());
        assertEquals(24, grid.height());
    }

    @Test
    void normalizeRejectsAllSubVisibleAlphaAfterShrink() throws Exception {
        // Alpha 31 everywhere: visible pre-shrink (>0) but no pixel reaches ALPHA_VISIBLE (32).
        assertThrows(IllegalArgumentException.class,
                () -> CustomPngProcessor.normalize(png(16, 16, 0x1F112233)));
        assertThrows(IllegalArgumentException.class,
                () -> CustomPngProcessor.normalize(png(2048, 16, 0x1F112233)));
        // Alpha exactly 32 is accepted.
        var ok = CustomPngProcessor.normalize(png(16, 16, 0x20112233));
        assertEquals(16, ok.width());
    }

    @Test
    void parseHexColorRejectsSignedHex() {
        assertEquals(null, CustomPngProcessor.parseHexColor("#+FF000"));
        assertEquals(null, CustomPngProcessor.parseHexColor("#-FF000"));
        assertEquals(null, CustomPngProcessor.parseHexColor("#FF00+0"));
        assertEquals(null, CustomPngProcessor.parseHexColor("#GG0000"));
        assertEquals(0xFFFF0000, CustomPngProcessor.parseHexColor("#FF0000"));
        assertEquals(0x80FF0000, CustomPngProcessor.parseHexColor("#FF000080"));
    }

    private static byte[] insertTextChunk(byte[] png, String keyword, String text) {
        byte[] data = (keyword + "\0" + text).getBytes(StandardCharsets.ISO_8859_1);
        byte[] type = "tEXt".getBytes(StandardCharsets.US_ASCII);
        CRC32 crc = new CRC32();
        crc.update(type);
        crc.update(data);
        long crcValue = crc.getValue();
        int insertAt = 33; // signature(8) + IHDR length/type/data/crc (25) = 33
        byte[] out = new byte[png.length + 12 + data.length];
        System.arraycopy(png, 0, out, 0, insertAt);
        int p = insertAt;
        out[p++] = (byte) (data.length >>> 24);
        out[p++] = (byte) (data.length >>> 16);
        out[p++] = (byte) (data.length >>> 8);
        out[p++] = (byte) data.length;
        System.arraycopy(type, 0, out, p, 4);
        p += 4;
        System.arraycopy(data, 0, out, p, data.length);
        p += data.length;
        out[p++] = (byte) (crcValue >>> 24);
        out[p++] = (byte) (crcValue >>> 16);
        out[p++] = (byte) (crcValue >>> 8);
        out[p++] = (byte) crcValue;
        System.arraycopy(png, insertAt, out, p, png.length - insertAt);
        return out;
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
