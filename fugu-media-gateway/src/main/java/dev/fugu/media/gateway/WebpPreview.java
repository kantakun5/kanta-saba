package dev.fugu.media.gateway;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import org.glavo.webp.WebPFrame;
import org.glavo.webp.WebPImageLoadOptions;
import org.glavo.webp.WebPImageReader;

/** WebP preview via a pure-Java decoder. Overflow falls back to the first frame. */
final class WebpPreview {
    private WebpPreview() {}

    static PreviewPng.Result encode(byte[] raw, boolean allowAnim) {
        try (WebPImageReader reader = WebPImageReader.open(new ByteArrayInputStream(raw))) {
            int sw = reader.getSourceWidth();
            int sh = reader.getSourceHeight();
            int count = reader.getFrameCount();
            String dim = PreviewPng.dimensionCode(sw, sh);
            if (dim != null) {
                return PreviewPng.Result.fail(dim);
            }
            if (!allowAnim || count <= 1 || count > FrameBudget.MAX_FRAMES) {
                return still(reader);
            }
            return encodeAnim(raw, sw, sh, count);
        } catch (Exception ex) {
            return PreviewPng.Result.fail("BAD_IMAGE");
        }
    }

    private static PreviewPng.Result encodeAnim(byte[] raw, int sw, int sh, int count) {
        try {
            int edge = FrameBudget.previewEdge(sw, sh, count);
            while (true) {
                int[] fitted = PreviewPng.fit(sw, sh, edge);
                PreviewPng.Result packed = encodeAt(raw, count, fitted[0], fitted[1]);
                if (packed != null) {
                    return packed;
                }
                if (edge <= FrameBudget.MIN_EDGE) {
                    return stillFull(raw);
                }
                int next = Math.max(FrameBudget.MIN_EDGE, edge / 2);
                if (next == edge) {
                    return stillFull(raw);
                }
                edge = next;
            }
        } catch (Exception ex) {
            return PreviewPng.Result.fail("BAD_IMAGE");
        }
    }

    /** Null when the encoded clip does not fit in the byte cap and a smaller edge should be tried. */
    private static PreviewPng.Result encodeAt(byte[] raw, int count, int targetW, int targetH) throws Exception {
        WebPImageLoadOptions options =
                WebPImageLoadOptions.builder()
                        .requestedWidth(targetW)
                        .requestedHeight(targetH)
                        .preserveRatio(true)
                        .smooth(true)
                        .build();
        List<AnimPng.Frame> frames = new ArrayList<>(count);
        try (WebPImageReader reader = WebPImageReader.open(new ByteArrayInputStream(raw), options)) {
            for (int i = 0; i < count; i++) {
                WebPFrame frame = reader.readNextFrame();
                if (frame == null) {
                    return PreviewPng.Result.fail("BAD_IMAGE");
                }
                byte[] png = PreviewPng.writeUnscaled(argb(frame));
                if (png == null) {
                    return stillFull(raw);
                }
                frames.add(new AnimPng.Frame(FrameBudget.clampDelay(frame.getDurationMillis()), png));
            }
        }
        byte[] packed = AnimPng.encode(frames);
        if (packed == null) {
            return null;
        }
        return PreviewPng.Result.anim(packed);
    }

    private static PreviewPng.Result still(WebPImageReader reader) throws Exception {
        WebPFrame frame = reader.readNextFrame();
        if (frame == null) {
            return PreviewPng.Result.fail("BAD_IMAGE");
        }
        return PreviewPng.writeScaled(argb(frame), PreviewPng.PREVIEW_EDGE);
    }

    private static PreviewPng.Result stillFull(byte[] raw) {
        try (WebPImageReader reader = WebPImageReader.open(new ByteArrayInputStream(raw))) {
            return still(reader);
        } catch (Exception ex) {
            return PreviewPng.Result.fail("BAD_IMAGE");
        }
    }

    private static BufferedImage argb(WebPFrame frame) {
        int w = Math.max(1, frame.getWidth());
        int h = Math.max(1, frame.getHeight());
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int stride = Math.max(1, frame.getScanlineStride());
        image.setRGB(0, 0, w, h, frame.getArgbArray(), 0, stride);
        return image;
    }
}
