package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.Inflater;
import org.junit.jupiter.api.Test;

/**
 * B-268 hardening: opaque images encode as colour type 2, any non-opaque pixel
 * keeps colour type 6, and the encoder picks the smallest of six deterministic
 * row-filter candidates. All assertions are lossless round trips.
 */
class DeterministicPngCodecTest {

    /** IHDR colour-type byte offset: 8 signature + 4 length + 4 type + 4 width + 4 height + 1 bit depth. */
    private static int colourType(byte[] png) {
        return png[25] & 0xFF;
    }

    private static int[] opaqueCopy(int[] argb) {
        int[] out = new int[argb.length];
        for (int i = 0; i < argb.length; i++) {
            out[i] = 0xFF000000 | (argb[i] & 0xFFFFFF);
        }
        return out;
    }

    /** Inflates IDAT and collects the distinct per-row filter bytes actually emitted. */
    private static Set<Integer> filterTypesUsed(byte[] png, int width, int height) throws Exception {
        int bpp = colourType(png) == 2 ? 3 : 4;
        ByteArrayOutputStream idat = new ByteArrayOutputStream();
        int pos = 8;
        while (pos < png.length) {
            int len = ((png[pos] & 0xFF) << 24) | ((png[pos + 1] & 0xFF) << 16)
                    | ((png[pos + 2] & 0xFF) << 8) | (png[pos + 3] & 0xFF);
            String type = new String(png, pos + 4, 4, java.nio.charset.StandardCharsets.US_ASCII);
            if ("IDAT".equals(type)) {
                idat.write(png, pos + 8, len);
            }
            if ("IEND".equals(type)) {
                break;
            }
            pos += 12 + len;
        }
        int stride = width * bpp;
        byte[] raw = new byte[height * (stride + 1)];
        Inflater inflater = new Inflater();
        inflater.setInput(idat.toByteArray());
        int off = 0;
        while (!inflater.finished() && off < raw.length) {
            int n = inflater.inflate(raw, off, raw.length - off);
            if (n == 0) {
                break;
            }
            off += n;
        }
        inflater.end();
        assertEquals(raw.length, off, "inflated scanlines must match IHDR dimensions");
        Set<Integer> types = new HashSet<>();
        for (int y = 0; y < height; y++) {
            types.add(raw[y * (stride + 1)] & 0xFF);
        }
        return types;
    }

    private static int[] gradient(int width, int height) {
        int[] px = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int r = width <= 1 ? 0 : x * 255 / (width - 1);
                int g = height <= 1 ? 0 : y * 255 / (height - 1);
                int b = (x * 3 + y * 5) & 0xFF;
                px[y * width + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        return px;
    }

    @Test
    void opaqueImageUsesColourType2AndRoundTripsLosslessly() throws Exception {
        int[] px = opaqueCopy(AstTestFixtures.patternedPixels(37, 23));
        byte[] png = DeterministicPngCodec.encode(px, 37, 23);
        assertEquals(2, colourType(png), "fully opaque image must use RGB colour type 2");
        var decoded = DeterministicPngCodec.decode(png);
        assertEquals(37, decoded.width());
        assertEquals(23, decoded.height());
        assertArrayEquals(px, decoded.argb(), "type 2 round trip must be bit-exact");
        assertArrayEquals(png, DeterministicPngCodec.encode(px, 37, 23),
                "same input must encode to identical bytes");
        assertArrayEquals(new int[] {37, 23}, DeterministicPngCodec.peekDimensions(png));
        assertEquals(2, colourType(png));
        assertTrue(filterTypesUsed(png, 37, 23).stream().allMatch(t -> t >= 0 && t <= 4));
    }

    @Test
    void transparentMixedImageUsesColourType6AndPreservesRgbBits() {
        int[] px = AstTestFixtures.patternedPixels(37, 23); // contains alpha 0x00/0x7F pixels with RGB bits
        byte[] png = DeterministicPngCodec.encode(px, 37, 23);
        assertEquals(6, colourType(png), "any non-opaque pixel must keep RGBA colour type 6");
        var decoded = DeterministicPngCodec.decode(png);
        assertArrayEquals(px, decoded.argb(), "type 6 round trip must preserve every ARGB bit");
        assertEquals(0x00123456, decoded.argb()[0], "fully transparent RGB bits must survive");
        assertEquals(0x00ABCDEF, decoded.argb()[7]);
        assertEquals(0x7F112233, decoded.argb()[13]);
    }

    @Test
    void singleNonOpaquePixelForcesColourType6() {
        int[] px = new int[16];
        java.util.Arrays.fill(px, 0xFF336699);
        px[5] = 0xFE336699; // alpha 0xFE is not the opaque sentinel 0xFF
        byte[] png = DeterministicPngCodec.encode(px, 4, 4);
        assertEquals(6, colourType(png));
        assertArrayEquals(px, DeterministicPngCodec.decode(png).argb());
    }

    @Test
    void multipleFilterCandidatesDecodeCorrectlyAcrossImageKinds() throws Exception {
        int[][] images = {
            gradient(64, 48),          // smooth diagonal gradient
            gradient(64, 16),          // wide gradient (rows repeat-ish, favours Up/Sub)
            gradient(16, 64),          // tall gradient
            checker(32, 32),           // hard 1px checkerboard
            AstTestFixtures.patternedPixels(29, 19), // deterministic pattern + transparency
        };
        int[][] dims = {{64, 48}, {64, 16}, {16, 64}, {32, 32}, {29, 19}};
        Set<Integer> allFilters = new HashSet<>();
        for (int i = 0; i < images.length; i++) {
            byte[] png = DeterministicPngCodec.encode(images[i], dims[i][0], dims[i][1]);
            assertArrayEquals(images[i], DeterministicPngCodec.decode(png).argb(),
                    "image " + i + " must round trip through its winning filter candidate");
            allFilters.addAll(filterTypesUsed(png, dims[i][0], dims[i][1]));
        }
        assertTrue(allFilters.stream().allMatch(t -> t >= 0 && t <= 4), "filter bytes must be 0..4: " + allFilters);
        assertTrue(allFilters.size() >= 2,
                "different image kinds should exercise multiple filter candidates, used=" + allFilters);
    }

    private static int[] checker(int width, int height) {
        int[] px = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                px[y * width + x] = ((x + y) & 1) == 0 ? 0xFF000000 : 0xFFFFFFFF;
            }
        }
        return px;
    }

    @Test
    void boundarySizesRoundTrip() {
        // 1x1 opaque -> type 2
        int[] oneOpaque = {0xFF112233};
        byte[] png1 = DeterministicPngCodec.encode(oneOpaque, 1, 1);
        assertEquals(2, colourType(png1));
        assertArrayEquals(oneOpaque, DeterministicPngCodec.decode(png1).argb());

        // 1x1 fully transparent -> type 6, RGB bits preserved
        int[] oneTransparent = {0x00112233};
        byte[] png2 = DeterministicPngCodec.encode(oneTransparent, 1, 1);
        assertEquals(6, colourType(png2));
        assertArrayEquals(oneTransparent, DeterministicPngCodec.decode(png2).argb());

        // Non-square opaque
        int[] tall = opaqueCopy(AstTestFixtures.patternedPixels(3, 7));
        byte[] png3 = DeterministicPngCodec.encode(tall, 3, 7);
        assertEquals(2, colourType(png3));
        var decodedTall = DeterministicPngCodec.decode(png3);
        assertEquals(3, decodedTall.width());
        assertEquals(7, decodedTall.height());
        assertArrayEquals(tall, decodedTall.argb());

        // Full preview size opaque gradient
        int[] big = gradient(384, 384);
        byte[] png4 = DeterministicPngCodec.encode(big, 384, 384);
        assertEquals(2, colourType(png4));
        assertArrayEquals(big, DeterministicPngCodec.decode(png4).argb());
        assertArrayEquals(png4, DeterministicPngCodec.encode(big, 384, 384),
                "384x384 encode must be byte-deterministic");
    }

    @Test
    void optimizedEncodeIsNoLargerThanLegacyNoneRgbaOnGradient() {
        // Legacy shape: filter-0 RGBA scanlines deflated at BEST_COMPRESSION.
        // The candidate search (type 2 + filters) must never lose to it here.
        int[] px = gradient(384, 384);
        byte[] optimized = DeterministicPngCodec.encode(px, 384, 384);
        byte[] legacy = legacyNoneRgba(px, 384, 384);
        assertTrue(optimized.length <= legacy.length,
                "optimized=" + optimized.length + " legacy=" + legacy.length);
    }

    /** Rebuilds the pre-hardening encoding (RGBA type 6, all rows filter 0) for size comparison. */
    private static byte[] legacyNoneRgba(int[] argb, int width, int height) {
        byte[] raw = new byte[height * (1 + 4 * width)];
        int p = 0;
        for (int y = 0; y < height; y++) {
            raw[p++] = 0;
            for (int x = 0; x < width; x++) {
                int v = argb[y * width + x];
                raw[p++] = (byte) (v >>> 16);
                raw[p++] = (byte) (v >>> 8);
                raw[p++] = (byte) v;
                raw[p++] = (byte) (v >>> 24);
            }
        }
        java.util.zip.Deflater deflater = new java.util.zip.Deflater(java.util.zip.Deflater.BEST_COMPRESSION);
        deflater.setInput(raw);
        deflater.finish();
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        while (!deflater.finished()) {
            int n = deflater.deflate(buf);
            if (n > 0) {
                compressed.write(buf, 0, n);
            }
        }
        deflater.end();
        // PNG size = signature + chunks; chunk overhead identical except IHDR type byte.
        return new byte[8 + (12 + 13) + (12 + compressed.size()) + 12];
    }
}
