package dev.fugu.media.gateway;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/**
 * First-frame still PNG for in-game preview. Original bytes stay in the asset store for Discord.
 * GIF animation is not played. WebP has no JDK reader and is rejected here.
 */
public final class PreviewPng {
    public static final int MAX_SOURCE_EDGE = 8192;
    public static final long MAX_PIXELS = 8_000_000L;
    public static final int PREVIEW_EDGE = 2048;

    public record Result(boolean ok, String code, byte[] png) {
        static Result fail(String code) {
            return new Result(false, code, null);
        }

        static Result ok(byte[] png) {
            return new Result(true, "OK", png);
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

    public static Result encode(byte[] raw) {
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
                BufferedImage scaled = scale(image);
                ByteArrayOutputStream png = new ByteArrayOutputStream();
                if (!ImageIO.write(scaled, "png", png) || png.size() == 0) {
                    return Result.fail("ENCODE");
                }
                if (png.size() > InspectService.DEFAULT_MAX_BYTES) {
                    return Result.fail("OVERSIZED");
                }
                return Result.ok(png.toByteArray());
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException ex) {
            return Result.fail("BAD_IMAGE");
        }
    }

    static BufferedImage scale(BufferedImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        int edge = Math.max(width, height);
        if (edge <= PREVIEW_EDGE) {
            return image;
        }
        double factor = PREVIEW_EDGE / (double) edge;
        int nw = Math.max(1, (int) Math.round(width * factor));
        int nh = Math.max(1, (int) Math.round(height * factor));
        BufferedImage out = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(image, 0, 0, nw, nh, null);
        } finally {
            g.dispose();
        }
        return out;
    }
}
