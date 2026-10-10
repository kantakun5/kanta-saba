package dev.fugu.companion.client.media;

import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Optional;
import javax.imageio.ImageIO;

/**
 * Reads an image from the OS clipboard and encodes PNG bytes.
 * Used by Fabric Companion (I-005) and headless CLI; never touches Paper.
 */
public final class ClipboardImageReader {
    public record Result(boolean ok, String code, byte[] pngBytes, String detail) {
        static Result fail(String code, String detail) {
            return new Result(false, code, null, detail);
        }

        static Result ok(byte[] png) {
            return new Result(true, "OK", png, "image/png");
        }
    }

    private static volatile boolean awtReady;

    private ClipboardImageReader() {}

    /**
     * Call once from Fabric client init. Minecraft often starts with AWT headless=true;
     * clipboard image access needs a real toolkit.
     */
    public static void ensureAwtClipboardAllowed() {
        try {
            System.setProperty("java.awt.headless", "false");
            // Touch toolkit so HeadlessException surfaces here, not mid-tick.
            if (!GraphicsEnvironment.isHeadless()) {
                Toolkit.getDefaultToolkit();
                awtReady = true;
            }
        } catch (Throwable t) {
            awtReady = false;
        }
    }

    public static Result readPng() {
        try {
            ensureAwtClipboardAllowed();
            Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            return readPng(clipboard);
        } catch (Throwable t) {
            return Result.fail(
                    "HEADLESS",
                    t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
        }
    }

    /** Testable entry — inject clipboard. */
    public static Result readPng(Clipboard clipboard) {
        if (clipboard == null) {
            return Result.fail("NO_CLIPBOARD", "clipboard unavailable");
        }
        try {
            Transferable t = clipboard.getContents(null);
            if (t == null || !t.isDataFlavorSupported(DataFlavor.imageFlavor)) {
                return Result.fail("NO_IMAGE", "clipboard has no image");
            }
            Object data = t.getTransferData(DataFlavor.imageFlavor);
            if (!(data instanceof Image image)) {
                return Result.fail("BAD_FLAVOR", "not an Image");
            }
            BufferedImage buffered = toBuffered(image);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            if (!ImageIO.write(buffered, "png", bos)) {
                return Result.fail("ENCODE", "png encode failed");
            }
            byte[] png = bos.toByteArray();
            if (png.length == 0) {
                return Result.fail("EMPTY", "empty png");
            }
            return Result.ok(png);
        } catch (Throwable ex) {
            return Result.fail(
                    "CLIPBOARD_IO",
                    ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
        }
    }

    public static Optional<String> readText() {
        try {
            ensureAwtClipboardAllowed();
            return readText(Toolkit.getDefaultToolkit().getSystemClipboard());
        } catch (Throwable t) {
            return Optional.empty();
        }
    }

    public static Optional<String> readText(Clipboard clipboard) {
        if (clipboard == null) {
            return Optional.empty();
        }
        try {
            Transferable t = clipboard.getContents(null);
            if (t == null || !t.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                return Optional.empty();
            }
            Object data = t.getTransferData(DataFlavor.stringFlavor);
            if (data instanceof String s && !s.isBlank()) {
                return Optional.of(s);
            }
            return Optional.empty();
        } catch (Throwable ex) {
            return Optional.empty();
        }
    }

    public static boolean awtReady() {
        return awtReady;
    }

    private static BufferedImage toBuffered(Image image) {
        if (image instanceof BufferedImage bi) {
            return bi;
        }
        int w = Math.max(1, image.getWidth(null));
        int h = Math.max(1, image.getHeight(null));
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        var g = out.createGraphics();
        g.drawImage(image, 0, 0, null);
        g.dispose();
        return out;
    }
}
