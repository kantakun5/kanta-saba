package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Lossless deterministic PNG codec for 32-bit ARGB pixels.
 * A hand-written encoder is used instead of platform image-drawing APIs because
 * their colour management may discard RGB bits of fully transparent pixels
 * ({@code alpha == 0}); this codec preserves every ARGB bit exactly (0-bit difference).
 * Decoder supports 8-bit colour types 6 (RGBA), 2 (RGB), 4 (gray+alpha) and 0 (gray),
 * non-interlaced, and validates IHDR dimensions before allocating pixel storage.
 */
public final class DeterministicPngCodec {
    private static final byte[] SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
    private static final int MAX_PIXELS = 4_000_000;

    private DeterministicPngCodec() {}

    public record DecodedPng(int width, int height, int[] argb) {
        public DecodedPng {
            argb = argb == null ? new int[0] : Arrays.copyOf(argb, argb.length);
        }
        @Override public int[] argb() { return Arrays.copyOf(argb, argb.length); }
    }

    /**
     * Encodes ARGB pixels ({@code argb[y*width+x]}) as a deterministic PNG.
     * Fully opaque images use colour type 2 (RGB); any non-opaque pixel keeps
     * colour type 6 (RGBA) so transparent RGB bits are preserved exactly.
     * Six filter candidates (None/Sub/Up/Average/Paeth fixed per image, plus
     * per-row adaptive minimum-sum-of-absolute-values) are each deflated at
     * BEST_COMPRESSION and the smallest result wins (earliest candidate on ties).
     */
    public static byte[] encode(int[] argb, int width, int height) {
        if (argb == null || width <= 0 || height <= 0) {
            throw new WorkerException(CustomBlockErrorCode.PNG_DIMENSION_INVALID);
        }
        long pixelCount = (long) width * (long) height;
        if (pixelCount > MAX_PIXELS || pixelCount > Integer.MAX_VALUE - 8L
                || (long) argb.length != pixelCount) {
            throw new WorkerException(CustomBlockErrorCode.PNG_DIMENSION_INVALID);
        }
        boolean opaque = true;
        for (int px : argb) {
            if ((px >>> 24) != 0xFF) {
                opaque = false;
                break;
            }
        }
        int bpp = opaque ? 3 : 4;
        long strideLong = (long) width * bpp;
        long rawLength = (long) height * (1L + strideLong);
        if (strideLong > Integer.MAX_VALUE - 8L || rawLength > Integer.MAX_VALUE - 8L) {
            throw new WorkerException(CustomBlockErrorCode.PNG_DIMENSION_INVALID);
        }
        int stride = (int) strideLong;
        // Unfiltered channel rows (no filter bytes yet).
        byte[] rows = new byte[(int) (strideLong * height)];
        if (opaque) {
            for (int i = 0, o = 0; i < argb.length; i++, o += 3) {
                int px = argb[i];
                rows[o] = (byte) (px >>> 16);
                rows[o + 1] = (byte) (px >>> 8);
                rows[o + 2] = (byte) px;
            }
        } else {
            for (int i = 0, o = 0; i < argb.length; i++, o += 4) {
                int px = argb[i];
                rows[o] = (byte) (px >>> 16);
                rows[o + 1] = (byte) (px >>> 8);
                rows[o + 2] = (byte) px;
                rows[o + 3] = (byte) (px >>> 24);
            }
        }
        byte[] compressed = bestCompressed(rows, width, height, stride, bpp);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(SIGNATURE);
        byte[] ihdr = new byte[13];
        putInt(ihdr, 0, width);
        putInt(ihdr, 4, height);
        ihdr[8] = 8;  // bit depth
        ihdr[9] = (byte) (opaque ? 2 : 6);  // colour type RGB / RGBA
        ihdr[10] = 0; // compression
        ihdr[11] = 0; // filter
        ihdr[12] = 0; // interlace
        writeChunk(out, "IHDR", ihdr);
        writeChunk(out, "IDAT", compressed);
        writeChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    /** Deflates every filter candidate and returns the smallest (first candidate wins ties). */
    private static byte[] bestCompressed(byte[] rows, int width, int height, int stride, int bpp) {
        byte[] best = null;
        for (int fixed = 0; fixed <= 4; fixed++) {
            byte[] raw = buildFiltered(rows, height, stride, bpp, fixed);
            byte[] compressed = deflate(raw);
            if (best == null || compressed.length < best.length) {
                best = compressed;
            }
        }
        byte[] adaptive = buildAdaptiveFiltered(rows, height, stride, bpp);
        byte[] compressed = deflate(adaptive);
        if (best == null || compressed.length < best.length) {
            best = compressed;
        }
        return best;
    }

    /** Raw scanlines with one fixed filter type (0..4) applied to every row. */
    private static byte[] buildFiltered(byte[] rows, int height, int stride, int bpp, int filterType) {
        byte[] raw = new byte[height * (stride + 1)];
        byte[] prev = new byte[stride];
        byte[] filtered = new byte[stride];
        int p = 0;
        for (int y = 0; y < height; y++) {
            int off = y * stride;
            filterRow(filterType, rows, off, prev, filtered, stride, bpp);
            raw[p++] = (byte) filterType;
            System.arraycopy(filtered, 0, raw, p, stride);
            p += stride;
            System.arraycopy(rows, off, prev, 0, stride);
        }
        return raw;
    }

    /** Raw scanlines choosing, per row, the filter with the smallest sum of absolute signed bytes. */
    private static byte[] buildAdaptiveFiltered(byte[] rows, int height, int stride, int bpp) {
        byte[] raw = new byte[height * (stride + 1)];
        byte[] prev = new byte[stride];
        byte[] bestRow = new byte[stride];
        byte[] candidate = new byte[stride];
        int p = 0;
        for (int y = 0; y < height; y++) {
            int off = y * stride;
            long bestScore = Long.MAX_VALUE;
            int bestType = 0;
            for (int type = 0; type <= 4; type++) {
                filterRow(type, rows, off, prev, candidate, stride, bpp);
                long score = 0;
                for (int i = 0; i < stride; i++) {
                    score += Math.abs(candidate[i]);
                }
                if (score < bestScore) {
                    bestScore = score;
                    bestType = type;
                    System.arraycopy(candidate, 0, bestRow, 0, stride);
                }
            }
            raw[p++] = (byte) bestType;
            System.arraycopy(bestRow, 0, raw, p, stride);
            p += stride;
            System.arraycopy(rows, off, prev, 0, stride);
        }
        return raw;
    }

    /** Applies one PNG filter to a single source row (previous row all-zero for y=0). */
    private static void filterRow(int type, byte[] rows, int off, byte[] prev, byte[] out, int stride, int bpp) {
        switch (type) {
            case 0 -> System.arraycopy(rows, off, out, 0, stride);
            case 1 -> {
                for (int i = 0; i < stride; i++) {
                    int left = i >= bpp ? rows[off + i - bpp] & 0xFF : 0;
                    out[i] = (byte) ((rows[off + i] & 0xFF) - left);
                }
            }
            case 2 -> {
                for (int i = 0; i < stride; i++) {
                    out[i] = (byte) ((rows[off + i] & 0xFF) - (prev[i] & 0xFF));
                }
            }
            case 3 -> {
                for (int i = 0; i < stride; i++) {
                    int left = i >= bpp ? rows[off + i - bpp] & 0xFF : 0;
                    int up = prev[i] & 0xFF;
                    out[i] = (byte) ((rows[off + i] & 0xFF) - ((left + up) >>> 1));
                }
            }
            case 4 -> {
                for (int i = 0; i < stride; i++) {
                    int a = i >= bpp ? rows[off + i - bpp] & 0xFF : 0;
                    int b = prev[i] & 0xFF;
                    int c = i >= bpp ? prev[i - bpp] & 0xFF : 0;
                    out[i] = (byte) ((rows[off + i] & 0xFF) - paeth(a, b, c));
                }
            }
            default -> throw new IllegalStateException("filter type");
        }
    }

    /** Decodes a PNG, validating signature/IHDR/CRC/dimensions before pixel allocation. */
    public static DecodedPng decode(byte[] png) {
        if (png == null || png.length < 8) {
            throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
        }
        for (int i = 0; i < 8; i++) {
            if (png[i] != SIGNATURE[i]) throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
        }
        int width = -1;
        int height = -1;
        int bitDepth = -1;
        int colourType = -1;
        boolean seenIhdr = false;
        boolean seenIend = false;
        ByteArrayOutputStream idat = new ByteArrayOutputStream();
        int pos = 8;
        while (pos < png.length) {
            if (pos + 8 > png.length) throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
            int len = getInt(png, pos);
            if (len < 0 || pos + 12L + len > png.length) throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
            String type = new String(png, pos + 4, 4, java.nio.charset.StandardCharsets.US_ASCII);
            for (int i = 0; i < 4; i++) {
                byte tb = png[pos + 4 + i];
                boolean alpha = (tb >= 'A' && tb <= 'Z') || (tb >= 'a' && tb <= 'z');
                if (!alpha) throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
            }
            byte[] data = Arrays.copyOfRange(png, pos + 8, pos + 8 + len);
            int crcStored = getInt(png, pos + 8 + len);
            CRC32 crc = new CRC32();
            crc.update(png, pos + 4, 4 + len);
            if ((int) crc.getValue() != crcStored) throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
            if (!seenIhdr && !"IHDR".equals(type)) throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
            switch (type) {
                case "IHDR" -> {
                    if (seenIhdr || len != 13) throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
                    seenIhdr = true;
                    width = getInt(data, 0);
                    height = getInt(data, 4);
                    bitDepth = data[8] & 0xFF;
                    colourType = data[9] & 0xFF;
                    if (width <= 0 || height <= 0 || (long) width * height > MAX_PIXELS) {
                        throw new WorkerException(CustomBlockErrorCode.PNG_DIMENSION_INVALID);
                    }
                    if (bitDepth != 8 || data[10] != 0 || data[11] != 0 || data[12] != 0) {
                        throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
                    }
                    if (colourType != 6 && colourType != 2 && colourType != 4 && colourType != 0) {
                        throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
                    }
                }
                case "IDAT" -> idat.writeBytes(data);
                case "IEND" -> {
                    if (len != 0 || pos + 12 + len != png.length) {
                        throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
                    }
                    seenIend = true;
                    pos = png.length;
                }
                default -> {
                    if (!type.isEmpty() && Character.isUpperCase(type.charAt(0))) {
                        throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
                    }
                }
            }
            pos += 12 + len;
        }
        if (!seenIhdr || !seenIend || idat.size() == 0) {
            throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
        }
        int bpp = switch (colourType) {
            case 6 -> 4;
            case 2 -> 3;
            case 4 -> 2;
            default -> 1;
        };
        int stride = width * bpp;
        long expectedLong = (long) height * (stride + 1L);
        if (expectedLong > Integer.MAX_VALUE - 8) throw new WorkerException(CustomBlockErrorCode.PNG_DIMENSION_INVALID);
        int expected = (int) expectedLong;
        byte[] raw = inflate(idat.toByteArray(), expected);
        if (raw.length != expected) throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
        int[] argb = new int[width * height];
        byte[] prevRow = new byte[stride];
        byte[] curRow = new byte[stride];
        int rp = 0;
        for (int y = 0; y < height; y++) {
            int filter = raw[rp++] & 0xFF;
            System.arraycopy(raw, rp, curRow, 0, stride);
            rp += stride;
            unfilter(curRow, prevRow, bpp, filter);
            for (int x = 0; x < width; x++) {
                int o = x * bpp;
                int px = switch (colourType) {
                    case 6 -> ((curRow[o + 3] & 0xFF) << 24) | ((curRow[o] & 0xFF) << 16)
                            | ((curRow[o + 1] & 0xFF) << 8) | (curRow[o + 2] & 0xFF);
                    case 2 -> 0xFF000000 | ((curRow[o] & 0xFF) << 16) | ((curRow[o + 1] & 0xFF) << 8) | (curRow[o + 2] & 0xFF);
                    case 4 -> {
                        int g = curRow[o] & 0xFF;
                        yield ((curRow[o + 1] & 0xFF) << 24) | (g << 16) | (g << 8) | g;
                    }
                    default -> {
                        int g = curRow[o] & 0xFF;
                        yield 0xFF000000 | (g << 16) | (g << 8) | g;
                    }
                };
                argb[y * width + x] = px;
            }
            byte[] tmp = prevRow; prevRow = curRow; curRow = tmp;
        }
        return new DecodedPng(width, height, argb);
    }

    /** Validates IHDR dimensions without decoding pixels (bomb guard). */
    public static int[] peekDimensions(byte[] png) {
        if (png == null || png.length < 8 + 8 + 13) {
            throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
        }
        for (int i = 0; i < 8; i++) {
            if (png[i] != SIGNATURE[i]) throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
        }
        int len = getInt(png, 8);
        String type = new String(png, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
        if (len != 13 || !"IHDR".equals(type)) throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
        int w = getInt(png, 16);
        int h = getInt(png, 20);
        if (w <= 0 || h <= 0 || (long) w * h > MAX_PIXELS) {
            throw new WorkerException(CustomBlockErrorCode.PNG_DIMENSION_INVALID);
        }
        return new int[] {w, h};
    }

    private static void unfilter(byte[] row, byte[] prev, int bpp, int filter) {
        switch (filter) {
            case 0 -> {}
            case 1 -> {
                for (int i = bpp; i < row.length; i++) {
                    row[i] = (byte) ((row[i] & 0xFF) + (row[i - bpp] & 0xFF));
                }
            }
            case 2 -> {
                for (int i = 0; i < row.length; i++) {
                    row[i] = (byte) ((row[i] & 0xFF) + (prev[i] & 0xFF));
                }
            }
            case 3 -> {
                for (int i = 0; i < row.length; i++) {
                    int left = i >= bpp ? row[i - bpp] & 0xFF : 0;
                    int up = prev[i] & 0xFF;
                    row[i] = (byte) ((row[i] & 0xFF) + ((left + up) >>> 1));
                }
            }
            case 4 -> {
                for (int i = 0; i < row.length; i++) {
                    int a = i >= bpp ? row[i - bpp] & 0xFF : 0;
                    int b = prev[i] & 0xFF;
                    int c = i >= bpp ? prev[i - bpp] & 0xFF : 0;
                    row[i] = (byte) ((row[i] & 0xFF) + paeth(a, b, c));
                }
            }
            default -> throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
        }
    }

    private static int paeth(int a, int b, int c) {
        int p = a + b - c;
        int pa = Math.abs(p - a);
        int pb = Math.abs(p - b);
        int pc = Math.abs(p - c);
        if (pa <= pb && pa <= pc) return a;
        if (pb <= pc) return b;
        return c;
    }

    private static byte[] deflate(byte[] raw) {
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        deflater.setInput(raw);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        try {
            while (!deflater.finished()) {
                int n = deflater.deflate(buf);
                if (n > 0) out.write(buf, 0, n);
            }
        } finally {
            deflater.end();
        }
        return out.toByteArray();
    }

    private static byte[] inflate(byte[] compressed, int expected) {
        Inflater inflater = new Inflater();
        inflater.setInput(compressed);
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(expected, 65536));
        byte[] buf = new byte[65536];
        try {
            while (!inflater.finished()) {
                int n = inflater.inflate(buf);
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) {
                        throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
                    }
                    break;
                }
                if (out.size() + n > expected) throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
                out.write(buf, 0, n);
                if (out.size() > expected) throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
            }
            if (inflater.finished() && inflater.getRemaining() != 0) {
                throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
            }
        } catch (java.util.zip.DataFormatException e) {
            throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT, e);
        } finally {
            inflater.end();
        }
        return out.toByteArray();
    }

    private static void writeChunk(ByteArrayOutputStream out, String type, byte[] data) {
        byte[] len = new byte[4];
        putInt(len, 0, data.length);
        out.writeBytes(len);
        byte[] typeBytes = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        out.writeBytes(typeBytes);
        out.writeBytes(data);
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        byte[] crcBytes = new byte[4];
        putInt(crcBytes, 0, (int) crc.getValue());
        out.writeBytes(crcBytes);
    }

    private static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) (v >>> 24);
        b[off + 1] = (byte) (v >>> 16);
        b[off + 2] = (byte) (v >>> 8);
        b[off + 3] = (byte) v;
    }

    private static int getInt(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16) | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }
}
