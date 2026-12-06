package dev.fugu.media.gateway;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageInputStream;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/** GIF preview. More than {@link FrameBudget#MAX_FRAMES} falls back to the first frame. */
final class GifPreview {
    private GifPreview() {}

    static PreviewPng.Result encode(byte[] raw, boolean allowAnim) {
        ImageIO.setUseCache(false);
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(raw))) {
            if (in == null) {
                return PreviewPng.Result.fail("BAD_IMAGE");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("gif");
            if (!readers.hasNext()) {
                return PreviewPng.Result.fail("PREVIEW_UNSUPPORTED");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, false, false);
                int count = reader.getNumImages(true);
                if (count <= 0) {
                    return PreviewPng.Result.fail("BAD_IMAGE");
                }
                int[] screen = screenSize(reader);
                String dim = PreviewPng.dimensionCode(screen[0], screen[1]);
                if (dim != null) {
                    return PreviewPng.Result.fail(dim);
                }
                if (!allowAnim || count == 1 || count > FrameBudget.MAX_FRAMES) {
                    FrameMeta first = readAndValidateFrameMeta(reader, 0, 0L);
                    if (first.errorCode() != null) {
                        return PreviewPng.Result.fail(first.errorCode());
                    }
                    return PreviewPng.encodeStill(raw);
                }
                return encodeAll(reader, raw, screen[0], screen[1], count);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException ex) {
            return PreviewPng.Result.fail("BAD_IMAGE");
        }
    }

    static final long MAX_CUMULATIVE_PIXELS = PreviewPng.MAX_PIXELS * 8L;
    static final long MAX_DECODE_MS = 3_000L;

    /**
     * Validates an individual GIF frame's ImageDescriptor dimensions, offsets, and cumulative pixel
     * budget BEFORE calling {@link ImageReader#read(int)} (BUG-127).
     */
    static String validateFrameBounds(
            int frameW, int frameH, int left, int top, long cumulativePixels) {
        String dim = PreviewPng.dimensionCode(frameW, frameH);
        if (dim != null) {
            return dim;
        }
        if (left < 0
                || top < 0
                || left > PreviewPng.MAX_SOURCE_EDGE
                || top > PreviewPng.MAX_SOURCE_EDGE) {
            return "BAD_IMAGE";
        }
        long pixels = (long) frameW * (long) frameH;
        if (cumulativePixels > MAX_CUMULATIVE_PIXELS - pixels) {
            return "TOO_MANY_PIXELS";
        }
        return null;
    }

    /**
     * Transcodes a GIF for bounded surfaces (e.g. 64x64 server emojis), uniformly subsampling
     * to {@code maxFrames} while preserving loop duration and enforcing {@code minDelayMs}.
     */
    static PreviewPng.Result encodeBounded(
            byte[] raw, boolean allowAnim, int targetEdge, int maxFrames, int minDelayMs) {
        if (raw == null || raw.length == 0) {
            return PreviewPng.Result.fail("EMPTY");
        }
        int boundedEdge = Math.max(1, targetEdge);
        int boundedFrames = Math.max(1, Math.min(maxFrames, FrameBudget.MAX_FRAMES));
        int boundedMinDelay = Math.max(FrameBudget.MIN_DELAY_MS, minDelayMs);
        ImageIO.setUseCache(false);
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(raw))) {
            if (in == null) {
                return PreviewPng.Result.fail("BAD_IMAGE");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("gif");
            if (!readers.hasNext()) {
                return PreviewPng.Result.fail("PREVIEW_UNSUPPORTED");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, false, false);
                int count = reader.getNumImages(true);
                if (count <= 0) {
                    return PreviewPng.Result.fail("BAD_IMAGE");
                }
                int[] screen = screenSize(reader);
                String dim = PreviewPng.dimensionCode(screen[0], screen[1]);
                if (dim != null) {
                    return PreviewPng.Result.fail(dim);
                }
                if (!allowAnim || count == 1 || boundedFrames == 1 || count > 1024) {
                    return encodeBoundedStill(reader, screen[0], screen[1], boundedEdge);
                }
                return encodeBoundedAnim(
                        reader, screen[0], screen[1], count, boundedEdge, boundedFrames, boundedMinDelay);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException ex) {
            return PreviewPng.Result.fail("BAD_IMAGE");
        }
    }

    private static PreviewPng.Result encodeAll(ImageReader reader, byte[] raw, int width, int height, int count)
            throws IOException {
        int edge = FrameBudget.previewEdge(width, height, count);
        BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = canvas.createGraphics();
        List<AnimPng.Frame> frames = new ArrayList<>(count);
        long cumulativePixels = 0L;
        long deadlineNanos = System.nanoTime() + MAX_DECODE_MS * 1_000_000L;
        try {
            for (int i = 0; i < count; i++) {
                if (System.nanoTime() > deadlineNanos) {
                    return PreviewPng.Result.fail("DECODE_TIMEOUT");
                }
                FrameMeta fm = readAndValidateFrameMeta(reader, i, cumulativePixels);
                if (fm.errorCode() != null) {
                    return PreviewPng.Result.fail(fm.errorCode());
                }
                cumulativePixels += fm.framePixels();
                BufferedImage restore = "restoreToPrevious".equals(fm.disposal()) ? copy(canvas) : null;
                BufferedImage frame = reader.read(i);
                if (frame != null) {
                    g.drawImage(frame, fm.left(), fm.top(), null);
                }
                byte[] png = PreviewPng.writeUnscaled(PreviewPng.scaleCopy(canvas, edge));
                if (png == null) {
                    return PreviewPng.encodeStill(raw);
                }
                long ms = (long) fm.delayCs() * 10L;
                if (ms > Integer.MAX_VALUE) {
                    ms = Integer.MAX_VALUE;
                }
                frames.add(new AnimPng.Frame(FrameBudget.clampDelay((int) ms), png));
                applyDisposal(
                        g,
                        fm.disposal(),
                        restore,
                        fm.left(),
                        fm.top(),
                        Math.max(1, fm.width()),
                        Math.max(1, fm.height()));
            }
        } finally {
            g.dispose();
        }
        return packOrStill(raw, frames);
    }

    private static PreviewPng.Result encodeBoundedStill(
            ImageReader reader, int width, int height, int targetEdge) throws IOException {
        FrameMeta fm = readAndValidateFrameMeta(reader, 0, 0L);
        if (fm.errorCode() != null) {
            return PreviewPng.Result.fail(fm.errorCode());
        }
        BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = canvas.createGraphics();
        try {
            BufferedImage frame = reader.read(0);
            if (frame == null) {
                return PreviewPng.Result.fail("BAD_IMAGE");
            }
            g.drawImage(frame, fm.left(), fm.top(), null);
            byte[] png = PreviewPng.writeUnscaled(PreviewPng.scaleCopy(canvas, targetEdge));
            if (png == null) {
                return PreviewPng.Result.fail("ENCODE");
            }
            return PreviewPng.Result.ok(png);
        } finally {
            g.dispose();
        }
    }

    private static PreviewPng.Result encodeBoundedAnim(
            ImageReader reader,
            int width,
            int height,
            int count,
            int targetEdge,
            int maxFrames,
            int minDelayMs)
            throws IOException {
        BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = canvas.createGraphics();
        List<byte[]> keptPngs = new ArrayList<>(Math.min(count, maxFrames));
        List<Integer> keptDelays = new ArrayList<>(Math.min(count, maxFrames));
        byte[] firstFramePng = null;
        int keptLimit = Math.min(count, maxFrames);
        int keptCursor = 0;
        int nextKeep = 0;
        long cumulativePixels = 0L;
        long deadlineNanos = System.nanoTime() + MAX_DECODE_MS * 1_000_000L;
        try {
            for (int i = 0; i < count; i++) {
                if (System.nanoTime() > deadlineNanos) {
                    return PreviewPng.Result.fail("DECODE_TIMEOUT");
                }
                FrameMeta fm = readAndValidateFrameMeta(reader, i, cumulativePixels);
                if (fm.errorCode() != null) {
                    return PreviewPng.Result.fail(fm.errorCode());
                }
                cumulativePixels += fm.framePixels();
                BufferedImage restore = "restoreToPrevious".equals(fm.disposal()) ? copy(canvas) : null;
                BufferedImage frame = reader.read(i);
                if (frame != null) {
                    g.drawImage(frame, fm.left(), fm.top(), null);
                }
                int rawMs = fm.delayCs() <= 0
                        ? FrameBudget.ZERO_DELAY_MS
                        : (int) Math.min(FrameBudget.MAX_DELAY_MS, (long) fm.delayCs() * 10L);
                if (i == nextKeep) {
                    byte[] png = PreviewPng.writeUnscaled(PreviewPng.scaleCopy(canvas, targetEdge));
                    if (i == 0) {
                        firstFramePng = png;
                    }
                    if (png == null) {
                        return firstFramePng != null
                                ? PreviewPng.Result.ok(firstFramePng)
                                : PreviewPng.Result.fail("ENCODE");
                    }
                    keptPngs.add(png);
                    keptDelays.add(rawMs);
                    keptCursor++;
                    nextKeep = keptCursor < keptLimit
                            ? (int) (((long) keptCursor * count) / keptLimit)
                            : count;
                } else if (!keptDelays.isEmpty()) {
                    int lastIdx = keptDelays.size() - 1;
                    int accumulated = (int) Math.min(
                            FrameBudget.MAX_DELAY_MS, (long) keptDelays.get(lastIdx) + rawMs);
                    keptDelays.set(lastIdx, accumulated);
                }
                applyDisposal(
                        g,
                        fm.disposal(),
                        restore,
                        fm.left(),
                        fm.top(),
                        Math.max(1, fm.width()),
                        Math.max(1, fm.height()));
            }
        } finally {
            g.dispose();
        }
        List<AnimPng.Frame> frames = new ArrayList<>(keptPngs.size());
        for (int i = 0; i < keptPngs.size(); i++) {
            int clampedDelay = Math.max(minDelayMs, Math.min(FrameBudget.MAX_DELAY_MS, keptDelays.get(i)));
            frames.add(new AnimPng.Frame(clampedDelay, keptPngs.get(i)));
        }
        byte[] packed = AnimPng.encode(frames);
        if (packed != null) {
            return PreviewPng.Result.anim(packed);
        }
        return firstFramePng != null
                ? PreviewPng.Result.ok(firstFramePng)
                : PreviewPng.Result.fail("ENCODE");
    }

    private record FrameMeta(
            int left,
            int top,
            int width,
            int height,
            long framePixels,
            String disposal,
            int delayCs,
            String errorCode) {}

    private static FrameMeta readAndValidateFrameMeta(
            ImageReader reader, int index, long cumulativePixels) throws IOException {
        IIOMetadata meta = reader.getImageMetadata(index);
        Node root = meta == null ? null : meta.getAsTree(meta.getNativeMetadataFormatName());
        IIOMetadataNode gce = find(root, "GraphicControlExtension");
        IIOMetadataNode desc = find(root, "ImageDescriptor");
        int left = attr(desc, "imageLeftPosition", 0);
        int top = attr(desc, "imageTopPosition", 0);
        if (left < 0 || top < 0) {
            return new FrameMeta(left, top, 0, 0, 0L, "none", 0, "BAD_IMAGE");
        }
        int rw = reader.getWidth(index);
        int rh = reader.getHeight(index);
        String dim = PreviewPng.dimensionCode(rw, rh);
        if (dim != null) {
            return new FrameMeta(left, top, rw, rh, 0L, "none", 0, dim);
        }
        int fw = rw;
        int fh = rh;
        if (desc != null) {
            boolean hasW = hasAttr(desc, "imageWidth");
            boolean hasH = hasAttr(desc, "imageHeight");
            if (hasW || hasH) {
                fw = hasW ? attr(desc, "imageWidth", -1) : rw;
                fh = hasH ? attr(desc, "imageHeight", -1) : rh;
                String descDim = PreviewPng.dimensionCode(fw, fh);
                if (descDim != null) {
                    return new FrameMeta(left, top, fw, fh, 0L, "none", 0, descDim);
                }
            }
        }
        int preW = Math.max(fw, rw);
        int preH = Math.max(fh, rh);
        String boundsErr = validateFrameBounds(preW, preH, left, top, cumulativePixels);
        if (boundsErr != null) {
            return new FrameMeta(left, top, preW, preH, 0L, "none", 0, boundsErr);
        }
        long framePixels = (long) preW * (long) preH;
        String disposal = gce == null ? "none" : gce.getAttribute("disposalMethod");
        int delayCs = attr(gce, "delayTime", 0);
        return new FrameMeta(left, top, fw, fh, framePixels, disposal, delayCs, null);
    }

    private static boolean hasAttr(IIOMetadataNode node, String name) {
        String value = node.getAttribute(name);
        return value != null && !value.isBlank();
    }

    static PreviewPng.Result packOrStill(byte[] raw, List<AnimPng.Frame> frames) {
        byte[] packed = AnimPng.encode(frames);
        if (packed == null) {
            return PreviewPng.encodeStill(raw);
        }
        return PreviewPng.Result.anim(packed);
    }

    private static int[] screenSize(ImageReader reader) throws IOException {
        IIOMetadata meta = reader.getStreamMetadata();
        if (meta != null) {
            Node root = meta.getAsTree(meta.getNativeMetadataFormatName());
            IIOMetadataNode screen = find(root, "LogicalScreenDescriptor");
            int w = attr(screen, "logicalScreenWidth", 0);
            int h = attr(screen, "logicalScreenHeight", 0);
            if (w > 0 && h > 0) {
                return new int[] {w, h};
            }
        }
        return new int[] {reader.getWidth(0), reader.getHeight(0)};
    }

    private static void applyDisposal(
            Graphics2D g, String disposal, BufferedImage previous, int left, int top, int width, int height) {
        if ("restoreToBackgroundColor".equals(disposal)) {
            Composite old = g.getComposite();
            g.setComposite(AlphaComposite.Src);
            g.setColor(new Color(0, true));
            g.fillRect(left, top, width, height);
            g.setComposite(old);
        } else if ("restoreToPrevious".equals(disposal) && previous != null) {
            Composite old = g.getComposite();
            g.setComposite(AlphaComposite.Src);
            g.drawImage(previous, 0, 0, null);
            g.setComposite(old);
        }
    }

    private static BufferedImage copy(BufferedImage src) {
        BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setComposite(AlphaComposite.Src);
            g.drawImage(src, 0, 0, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static IIOMetadataNode find(Node node, String name) {
        if (node == null) {
            return null;
        }
        if (name.equals(node.getNodeName()) && node instanceof IIOMetadataNode meta) {
            return meta;
        }
        NodeList list = node.getChildNodes();
        for (int i = 0; i < list.getLength(); i++) {
            IIOMetadataNode found = find(list.item(i), name);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static int attr(IIOMetadataNode node, String name, int fallback) {
        if (node == null) {
            return fallback;
        }
        String value = node.getAttribute(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
