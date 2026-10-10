package dev.fugu.companion.client.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.ClipboardOwner;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;

class ClipboardImageReaderTest {
    @Test
    void encodesClipboardImageAsPng() {
        BufferedImage img = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, 0xFFFF0000);
        Clipboard clip = new Clipboard("test");
        clip.setContents(new ImageTransferable(img), null);
        ClipboardImageReader.Result r = ClipboardImageReader.readPng(clip);
        assertTrue(r.ok(), r.detail());
        assertTrue(r.pngBytes().length > 20);
        // PNG magic
        assertEquals((byte) 0x89, r.pngBytes()[0]);
        assertEquals((byte) 0x50, r.pngBytes()[1]);
    }

    @Test
    void rejectsEmptyClipboard() {
        Clipboard clip = new Clipboard("empty");
        clip.setContents(
                new Transferable() {
                    @Override
                    public DataFlavor[] getTransferDataFlavors() {
                        return new DataFlavor[0];
                    }

                    @Override
                    public boolean isDataFlavorSupported(DataFlavor flavor) {
                        return false;
                    }

                    @Override
                    public Object getTransferData(DataFlavor flavor)
                            throws UnsupportedFlavorException {
                        throw new UnsupportedFlavorException(flavor);
                    }
                },
                null);
        assertEquals("NO_IMAGE", ClipboardImageReader.readPng(clip).code());
    }

    @Test
    void parsesSessionBody() {
        var s =
                MediaSessionParse.parse(
                                "gateway=http://127.0.0.1:8787\ntoken=abc.def\nplayer=uuid\n")
                        .orElseThrow();
        assertEquals("http://127.0.0.1:8787", s.gatewayUrl());
        assertEquals("abc.def", s.token());
    }

    private static final class ImageTransferable implements Transferable, ClipboardOwner {
        private final BufferedImage image;

        ImageTransferable(BufferedImage image) {
            this.image = image;
        }

        @Override
        public DataFlavor[] getTransferDataFlavors() {
            return new DataFlavor[] {DataFlavor.imageFlavor};
        }

        @Override
        public boolean isDataFlavorSupported(DataFlavor flavor) {
            return DataFlavor.imageFlavor.equals(flavor);
        }

        @Override
        public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
            if (!isDataFlavorSupported(flavor)) {
                throw new UnsupportedFlavorException(flavor);
            }
            return image;
        }

        @Override
        public void lostOwnership(Clipboard clipboard, Transferable contents) {}
    }
}
