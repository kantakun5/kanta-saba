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
                IIOMetadata meta = reader.getImageMetadata(i);
                Node root = meta == null ? null : meta.getAsTree(meta.getNativeMetadataFormatName());
                IIOMetadataNode gce = find(root, "GraphicControlExtension");
                IIOMetadataNode desc = find(root, "ImageDescriptor");
                int left = attr(desc, "imageLeftPosition", 0);
                int top = attr(desc, "imageTopPosition", 0);
                int descW = attr(desc, "imageWidth", 0);
                int descH = attr(desc, "imageHeight", 0);
                int readerW = reader.getWidth(i);
                int readerH = reader.getHeight(i);
                int preW = Math.max(descW, readerW);
                int preH = Math.max(descH, readerH);
                String frameErr = validateFrameBounds(preW, preH, left, top, cumulativePixels);
                if (frameErr != null) {
                    return PreviewPng.Result.fail(frameErr);
                }
                cumulativePixels += (long) preW * (long) preH;
                String disposal = gce == null ? "none" : gce.getAttribute("disposalMethod");
                int delayCs = attr(gce, "delayTime", 0);
                BufferedImage restore = "restoreToPrevious".equals(disposal) ? copy(canvas) : null;
                BufferedImage frame = reader.read(i);
                int fw = frame == null ? descW : frame.getWidth();
                int fh = frame == null ? descH : frame.getHeight();
                if (desc != null && !desc.getAttribute("imageWidth").isBlank()) {
                    fw = attr(desc, "imageWidth", fw);
                    fh = attr(desc, "imageHeight", fh);
                }
                if (frame != null) {
                    g.drawImage(frame, left, top, null);
                }
                byte[] png = PreviewPng.writeUnscaled(PreviewPng.scaleCopy(canvas, edge));
                if (png == null) {
                    return PreviewPng.encodeStill(raw);
                }
                long ms = (long) delayCs * 10L;
                if (ms > Integer.MAX_VALUE) {
                    ms = Integer.MAX_VALUE;
                }
                frames.add(new AnimPng.Frame(FrameBudget.clampDelay((int) ms), png));
                applyDisposal(g, disposal, restore, left, top, Math.max(1, fw), Math.max(1, fh));
            }
        } finally {
            g.dispose();
        }
        return packOrStill(raw, frames);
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
