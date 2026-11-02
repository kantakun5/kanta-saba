package dev.fugu.companion.fabric.media;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;

/**
 * Client-side compression for images over the gateway's 2 MiB limit.
 *
 * <p>Small images are returned byte-for-byte. Opaque PNG/JPEG images are
 * resized and encoded as JPEG. PNGs with real transparency stay PNG, and only
 * fall back to a white-background JPEG when PNG cannot get under the limit.
 * GIF and WebP are not re-encoded here: animations/decoders are out of scope,
 * so they are rejected with a clear code instead of being silently damaged.
 */
public final class ImageCompress {
    /** Hard gateway upload limit. */
    public static final int MAX_BYTES = ImageFileCheck.MAX_BYTES;
    /** Upper bound for a file we are willing to decode on the client. */
    public static final int MAX_INPUT_BYTES = 25 * 1024 * 1024;
    /** Avoid decoding decompression bombs. */
    public static final int MAX_PIXELS = 40_000_000;
    /** Preferred long edge. */
    public static final int MAX_EDGE = 1920;
    /** Preferred output size; MAX_BYTES remains the hard limit. */
    public static final int SOFT_BYTES = 1024 * 1024;

    private static final int[] EDGES = {1920, 1600, 1280, 1024, 800, 640};
    private static final float[] JPEG_QUALITIES = {0.88f, 0.84f, 0.80f, 0.75f, 0.70f};

    public record Result(
            boolean ok, String code, byte[] bytes, String mime, String note, int originalBytes) {
        static Result unchanged(byte[] body, String mime) {
            return new Result(true, "OK", body, mime, "UNCHANGED", body.length);
        }

        static Result compressed(byte[] body, String mime, String note, int originalBytes) {
            return new Result(true, "OK", body, mime, note, originalBytes);
        }

        static Result fail(String code) {
            return new Result(false, code, null, null, code, 0);
        }

        public int outputBytes() {
            return bytes == null ? 0 : bytes.length;
        }

        public boolean changed() {
            return ok && originalBytes > 0 && outputBytes() != originalBytes;
        }
    }

    private ImageCompress() {}

    public static Result compress(byte[] input, String filename) {
        if (input == null || input.length == 0) {
            return Result.fail("EMPTY");
        }
        if (input.length > MAX_INPUT_BYTES) {
            return Result.fail("INPUT_TOO_LARGE");
        }

        String mime = ImageFileCheck.detect(input);
        if (input.length <= MAX_BYTES) {
            return mime == null ? Result.fail("BAD_MAGIC") : Result.unchanged(input, mime);
        }

        if ("image/gif".equals(mime)) {
            return Result.fail("GIF_OVERSIZED");
        }
        if ("image/webp".equals(mime)) {
            return Result.fail("WEBP_OVERSIZED");
        }
        if (!"image/png".equals(mime) && !"image/jpeg".equals(mime)) {
            return Result.fail(mime == null ? "BAD_MAGIC" : "BAD_TYPE");
        }

        BufferedImage source;
        try {
            source = readImage(input);
        } catch (TooManyPixels ex) {
            return Result.fail("TOO_MANY_PIXELS");
        } catch (IOException | RuntimeException ex) {
            return Result.fail("BAD_IMAGE");
        }
        if (source == null) {
            return Result.fail("BAD_IMAGE");
        }

        boolean transparent = hasTransparency(source);
        if (transparent) {
            Result png = compressPng(source, input.length);
            if (png.ok()) {
                return png;
            }
            // A transparent PNG can still be too large after resizing. A JPEG
            // loses transparency, so say so in the note rather than hiding it.
            Result jpeg = compressJpeg(source, input.length);
            if (jpeg.ok()) {
                return new Result(
                        true,
                        "OK",
                        jpeg.bytes(),
                        "image/jpeg",
                        jpeg.note() + " / ALPHA_LOST",
                        input.length);
            }
            return jpeg;
        }

        return compressJpeg(source, input.length);
    }

    private static Result compressPng(BufferedImage source, int originalBytes) {
        ByteArrayOutputStream best = null;
        int bestEdge = 0;
        for (int edge : EDGES) {
            BufferedImage scaled = scale(source, edge);
            byte[] png = encodePng(scaled);
            if (png == null) {
                continue;
            }
            if (png.length <= MAX_BYTES) {
                return Result.compressed(png, "image/png", "PNG " + edge + "px", originalBytes);
            }
            if (best == null || png.length < best.size()) {
                best = new ByteArrayOutputStream(png.length);
                best.writeBytes(png);
                bestEdge = edge;
            }
        }
        if (best == null) {
            return Result.fail("ENCODE");
        }
        // Caller falls back to JPEG; return the closest PNG for diagnostics.
        return new Result(
                false,
                "STILL_TOO_LARGE",
                best.toByteArray(),
                "image/png",
                "PNG " + bestEdge + "px",
                originalBytes);
    }

    private static Result compressJpeg(BufferedImage source, int originalBytes) {
        byte[] best = null;
        String bestNote = null;
        for (int edge : EDGES) {
            BufferedImage scaled = scale(source, edge);
            BufferedImage rgb = toRgb(scaled);
            for (float quality : JPEG_QUALITIES) {
                byte[] jpeg = encodeJpeg(rgb, quality);
                if (jpeg == null || jpeg.length > MAX_BYTES) {
                    continue;
                }
                String note = "JPEG " + edge + "px q" + Math.round(quality * 100);
                if (jpeg.length <= SOFT_BYTES) {
                    return Result.compressed(jpeg, "image/jpeg", note, originalBytes);
                }
                if (best == null || jpeg.length < best.length) {
                    best = jpeg;
                    bestNote = note;
                }
            }
        }
        if (best == null) {
            return Result.fail("STILL_TOO_LARGE");
        }
        return Result.compressed(best, "image/jpeg", bestNote, originalBytes);
    }

    private static BufferedImage readImage(byte[] input) throws IOException, TooManyPixels {
        try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(input))) {
            if (stream == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if ((long) width * (long) height > MAX_PIXELS) {
                    throw new TooManyPixels();
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        }
    }

    private static boolean hasTransparency(BufferedImage image) {
        if (!image.getColorModel().hasAlpha()) {
            return false;
        }
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) >>> 24) < 255) {
                    return true;
                }
            }
        }
        return false;
    }

    private static BufferedImage scale(BufferedImage source, int maxEdge) {
        int width = source.getWidth();
        int height = source.getHeight();
        int edge = Math.max(width, height);
        if (edge <= maxEdge) {
            return source;
        }
        double factor = (double) maxEdge / edge;
        int outW = Math.max(1, (int) Math.round(width * factor));
        int outH = Math.max(1, (int) Math.round(height * factor));
        int type = source.getColorModel().hasAlpha()
                ? BufferedImage.TYPE_INT_ARGB
                : BufferedImage.TYPE_INT_RGB;
        BufferedImage out = new BufferedImage(outW, outH, type);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(
                    RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            if (type == BufferedImage.TYPE_INT_RGB) {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, outW, outH);
            }
            g.drawImage(source, 0, 0, outW, outH, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static BufferedImage toRgb(BufferedImage source) {
        if (source.getType() == BufferedImage.TYPE_INT_RGB) {
            return source;
        }
        BufferedImage out =
                new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, out.getWidth(), out.getHeight());
            g.drawImage(source, 0, 0, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static byte[] encodePng(BufferedImage image) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!ImageIO.write(image, "png", out) || out.size() == 0) {
                return null;
            }
            return out.toByteArray();
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    private static byte[] encodeJpeg(BufferedImage image, float quality) {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
        if (!writers.hasNext()) {
            return null;
        }
        ImageWriter writer = writers.next();
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (ImageOutputStream stream = ImageIO.createImageOutputStream(out)) {
                writer.setOutput(stream);
                ImageWriteParam param = writer.getDefaultWriteParam();
                if (param.canWriteCompressed()) {
                    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    param.setCompressionQuality(Math.max(0.1f, Math.min(1.0f, quality)));
                }
                writer.write(null, new IIOImage(image, null, null), param);
            }
            return out.size() == 0 ? null : out.toByteArray();
        } catch (IOException | RuntimeException ex) {
            return null;
        } finally {
            writer.dispose();
        }
    }

    private static final class TooManyPixels extends Exception {}
}
