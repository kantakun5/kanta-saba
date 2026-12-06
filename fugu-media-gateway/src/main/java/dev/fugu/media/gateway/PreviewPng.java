package dev.fugu.media.gateway;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Optional;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/**
 * In-game preview. Original bytes stay in the asset store for Discord.
 * {@link #encode} is the still path (first frame). Animation is {@link PreviewEncoder}.
 */
public final class PreviewPng {
    public static final int MAX_SOURCE_EDGE = 8192;
    public static final long MAX_PIXELS = 8_000_000L;
    public static final int PREVIEW_EDGE = 2048;

    public record Result(boolean ok, String code, byte[] png, String contentType) {
        static Result fail(String code) {
            return new Result(false, code, null, null);
        }

        static Result ok(byte[] png) {
            return new Result(true, "OK", png, "image/png");
        }

        static Result anim(byte[] body) {
            return new Result(true, "OK", body, AnimPng.CONTENT_TYPE);
        }

        public boolean animation() {
            return ok && AnimPng.CONTENT_TYPE.equals(contentType);
        }
    }

    private PreviewPng() {}

    /** Null when the size is allowed. */
    public static String dimensionCode(int width, int height) {
        if (width <= 0 || height <= 0) {
            return "BAD_IMAGE";
        }
        if (width > MAX_SOURCE_EDGE || height > MAX_SOURCE_EDGE) {
            return "EDGE";
        }
        if ((long) width * (long) height > MAX_PIXELS) {
            return "TOO_MANY_PIXELS";
        }
        return null;
    }

    /** Still preview. GIF stays on the first frame. WebP is decoded when the bytes are valid. */
    public static Result encode(byte[] raw) {
        return PreviewEncoder.encode(raw, false);
    }

    static Result encodeStill(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return Result.fail("EMPTY");
        }
        ImageIO.setUseCache(false);
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(raw))) {
            if (in == null) {
                return Result.fail("PREVIEW_UNSUPPORTED");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return Result.fail("PREVIEW_UNSUPPORTED");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, false, false);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                String dim = dimensionCode(width, height);
                if (dim != null) {
                    return Result.fail(dim);
                }
                BufferedImage image = reader.read(0);
                if (image == null) {
                    return Result.fail("BAD_IMAGE");
                }
                return writeScaled(image, PREVIEW_EDGE);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException ex) {
            return Result.fail("BAD_IMAGE");
        }
    }

    static Result writeScaled(BufferedImage image, int maxEdge) {
        if (image == null) {
            return Result.fail("BAD_IMAGE");
        }
        int edge = Math.max(1, maxEdge);
        while (edge >= 64) {
            byte[] png = writeUnscaled(scale(image, edge));
            if (png == null) {
                return Result.fail("ENCODE");
            }
            if (png.length <= InspectService.DEFAULT_MAX_BYTES) {
                return Result.ok(png);
            }
            if (edge == 64) {
                break;
            }
            edge = Math.max(64, (edge * 4) / 5);
        }
        return Result.fail("OVERSIZED");
    }

    /** Resize an already-encoded still PNG for the chat thumbnail endpoint. */
    public static Result resize(byte[] png, int maxEdge) {
        if (png == null || png.length == 0) {
            return Result.fail("EMPTY");
        }
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
            if (image == null) {
                return Result.fail("BAD_IMAGE");
            }
            return writeScaled(image, Math.max(64, Math.min(maxEdge, PREVIEW_EDGE)));
        } catch (IOException | RuntimeException ex) {
            return Result.fail("BAD_IMAGE");
        }
    }

    /** Decode any supported image and scale into a bounded RGBA PNG without upscaling. */
    static Result encodeBoundedStill(byte[] raw, int maxEdge) {
        if (raw == null || raw.length == 0) {
            return Result.fail("EMPTY");
        }
        int bounded = Math.max(1, Math.min(maxEdge, PREVIEW_EDGE));
        Optional<String> mime = InspectService.detectImageMime(raw);
        if (mime.isEmpty()) {
            return Result.fail("PREVIEW_UNSUPPORTED");
        }
        if ("image/gif".equals(mime.get())) {
            return GifPreview.encodeBounded(raw, false, bounded, 1, FrameBudget.MIN_DELAY_MS);
        }
        if ("image/webp".equals(mime.get())) {
            Result decoded = WebpPreview.encode(raw, false);
            if (!decoded.ok()) {
                return decoded;
            }
            return toBoundedRgbaPng(decoded.png(), bounded);
        }
        ImageIO.setUseCache(false);
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(raw))) {
            if (in == null) {
                return Result.fail("PREVIEW_UNSUPPORTED");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return Result.fail("PREVIEW_UNSUPPORTED");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, false, false);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                String dim = dimensionCode(width, height);
                if (dim != null) {
                    return Result.fail(dim);
                }
                BufferedImage image = reader.read(0);
                if (image == null) {
                    return Result.fail("BAD_IMAGE");
                }
                byte[] png = writeUnscaled(scaleCopy(image, bounded));
                if (png == null) {
                    return Result.fail("ENCODE");
                }
                if (png.length > InspectService.DEFAULT_MAX_BYTES) {
                    return Result.fail("OVERSIZED");
                }
                return Result.ok(png);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException ex) {
            return Result.fail("BAD_IMAGE");
        }
    }

    private static Result toBoundedRgbaPng(byte[] pngBytes, int maxEdge) {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(pngBytes));
            if (image == null) {
                return Result.fail("BAD_IMAGE");
            }
            byte[] out = writeUnscaled(scaleCopy(image, maxEdge));
            if (out == null) {
                return Result.fail("ENCODE");
            }
            if (out.length > InspectService.DEFAULT_MAX_BYTES) {
                return Result.fail("OVERSIZED");
            }
            return Result.ok(out);
        } catch (IOException | RuntimeException ex) {
            return Result.fail("BAD_IMAGE");
        }
    }

    static byte[] writeUnscaled(BufferedImage image) {
        if (image == null) {
            return null;
        }
        try {
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            if (!ImageIO.write(image, "png", png) || png.size() == 0) {
                return null;
            }
            return png.toByteArray();
        } catch (IOException ex) {
            return null;
        }
    }

    /** Output size after fitting inside {@code maxEdge}. Does not upscale. */
    public static int[] fit(int width, int height, int maxEdge) {
        int w = Math.max(1, width);
        int h = Math.max(1, height);
        int edge = Math.max(w, h);
        if (edge <= maxEdge) {
            return new int[] {w, h};
        }
        double factor = maxEdge / (double) edge;
        return new int[] {
            Math.max(1, (int) Math.round(w * factor)), Math.max(1, (int) Math.round(h * factor))
        };
    }

    static BufferedImage scale(BufferedImage image) {
        return scale(image, PREVIEW_EDGE);
    }

    static BufferedImage scale(BufferedImage image, int maxEdge) {
        int width = image.getWidth();
        int height = image.getHeight();
        int[] fitted = fit(width, height, maxEdge);
        if (fitted[0] == width && fitted[1] == height) {
            return image;
        }
        BufferedImage out = new BufferedImage(fitted[0], fitted[1], BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(image, 0, 0, fitted[0], fitted[1], null);
        } finally {
            g.dispose();
        }
        return out;
    }

    /** Independent bitmap. {@link #scale} may return its input when no resize is needed. */
    static BufferedImage scaleCopy(BufferedImage image, int maxEdge) {
        BufferedImage scaled = scale(image, maxEdge);
        if (scaled != image) {
            return scaled;
        }
        BufferedImage out = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            g.drawImage(image, 0, 0, null);
        } finally {
            g.dispose();
        }
        return out;
    }
}
