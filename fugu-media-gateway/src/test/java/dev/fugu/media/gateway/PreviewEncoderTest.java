package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

class PreviewEncoderTest {
    @Test
    void animatedGifKeepsFramesAndDelays() throws Exception {
        byte[] gif = animatedGif(2, 12, 10, new int[] {50, 20}, new Color[] {Color.RED, Color.BLUE});
        PreviewPng.Result still = PreviewEncoder.encode(gif, false);
        assertTrue(still.ok(), still.code());
        assertFalse(still.animation());
        assertEquals("image/png", still.contentType());

        PreviewPng.Result anim = PreviewEncoder.encode(gif, true);
        assertTrue(anim.ok(), anim.code());
        assertTrue(anim.animation(), anim.code());
        List<AnimPng.Frame> frames = AnimPng.decode(anim.png());
        assertEquals(2, frames.size());
        assertEquals(500, frames.get(0).delayMs());
        assertEquals(200, frames.get(1).delayMs());
        BufferedImage first = ImageIO.read(new ByteArrayInputStream(frames.get(0).png()));
        BufferedImage second = ImageIO.read(new ByteArrayInputStream(frames.get(1).png()));
        assertEquals(0xFFFF0000, first.getRGB(1, 1));
        assertEquals(0xFF0000FF, second.getRGB(1, 1));
    }

    @Test
    void tooManyGifFramesFallsBackToFirst() throws Exception {
        byte[] gif = animatedGif(FrameBudget.MAX_FRAMES + 1, 2, 2, new int[] {10}, new Color[] {Color.GREEN, Color.YELLOW});
        PreviewPng.Result result = PreviewEncoder.encode(gif, true);
        assertTrue(result.ok(), result.code());
        assertFalse(result.animation());
        assertEquals((byte) 0x89, result.png()[0]);
    }

    @Test
    void byteOverflowFallsBackToStillGif() throws Exception {
        byte[] gif = animatedGif(2, 4, 4, new int[] {10}, new Color[] {Color.RED});
        byte[] png = new byte[700_000];
        png[0] = (byte) 0x89;
        png[1] = 0x50;
        png[2] = 0x4E;
        png[3] = 0x47;
        PreviewPng.Result result =
                GifPreview.packOrStill(
                        gif, List.of(new AnimPng.Frame(100, png), new AnimPng.Frame(100, png), new AnimPng.Frame(100, png)));
        assertTrue(result.ok(), result.code());
        assertFalse(result.animation());
        assertEquals((byte) 0x89, result.png()[0]);
        assertTrue(result.png().length < 700_000);
    }

    @Test
    void animPackRejectsByteOverflow() {
        byte[] png = new byte[700_000];
        png[0] = (byte) 0x89;
        png[1] = 0x50;
        png[2] = 0x4E;
        png[3] = 0x47;
        assertNull(AnimPng.encode(List.of(new AnimPng.Frame(100, png), new AnimPng.Frame(100, png), new AnimPng.Frame(100, png))));
    }

    @Test
    void staticWebpBecomesPng() throws Exception {
        byte[] webp = resource("static.webp");
        PreviewPng.Result result = PreviewEncoder.encode(webp, true);
        assertTrue(result.ok(), result.code());
        assertFalse(result.animation());
        assertEquals((byte) 0x89, result.png()[0]);
        assertEquals((byte) 0x50, result.png()[1]);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(result.png()));
        assertNotNull(image);
        assertTrue(image.getWidth() > 0);
        assertTrue(image.getWidth() <= PreviewPng.PREVIEW_EDGE);
    }

    @Test
    void animatedWebpKeepsFramesWhenAccepted() throws Exception {
        byte[] webp = resource("animated.webp");
        PreviewPng.Result still = PreviewEncoder.encode(webp, false);
        assertTrue(still.ok(), still.code());
        assertFalse(still.animation());

        PreviewPng.Result anim = PreviewEncoder.encode(webp, true);
        assertTrue(anim.ok(), anim.code());
        assertTrue(anim.animation(), anim.code());
        List<AnimPng.Frame> frames = AnimPng.decode(anim.png());
        assertTrue(frames.size() >= 2);
        assertTrue(frames.size() <= FrameBudget.MAX_FRAMES);
        for (AnimPng.Frame frame : frames) {
            assertTrue(frame.delayMs() >= FrameBudget.MIN_DELAY_MS);
            assertTrue(frame.delayMs() <= FrameBudget.MAX_DELAY_MS);
            assertEquals((byte) 0x89, frame.png()[0]);
        }
    }

    @Test
    void brokenWebpIsRejected() {
        byte[] webp = new byte[16];
        webp[0] = 'R';
        webp[1] = 'I';
        webp[2] = 'F';
        webp[3] = 'F';
        webp[8] = 'W';
        webp[9] = 'E';
        webp[10] = 'B';
        webp[11] = 'P';
        PreviewPng.Result result = PreviewEncoder.encode(webp, true);
        assertFalse(result.ok());
        assertEquals("BAD_IMAGE", result.code());
    }

    @Test
    void sourceLimitsStay() throws Exception {
        byte[] big = new byte[InspectService.DEFAULT_MAX_BYTES + 1];
        byte[] png = InspectService.tinyPng();
        System.arraycopy(png, 0, big, 0, png.length);
        assertEquals("OVERSIZED", PreviewEncoder.encode(big, true).code());

        BufferedImage wide = new BufferedImage(8193, 1, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(wide, "png", out));
        assertEquals("EDGE", PreviewEncoder.encode(out.toByteArray(), true).code());
        assertEquals("TOO_MANY_PIXELS", PreviewPng.dimensionCode(4000, 4000));
        assertEquals(128, FrameBudget.previewEdge(2048, 2048, FrameBudget.MAX_FRAMES));
    }

    @Test
    void acceptHeaderSelectsAnimation(@TempDir Path tmp) throws Exception {
        byte[] gif = animatedGif(2, 8, 8, new int[] {10, 10}, new Color[] {Color.BLACK, Color.WHITE});
        TokenService tokens = new TokenService("secret", "dep-test", 60);
        AssetStore store = new AssetStore(tmp, 3600);
        AssetStore.AssetMeta meta = store.put(gif, "image/gif", "uploader");
        String stillToken = token(tokens, store, meta.assetId());
        GatewayActions.Reply still =
                GatewayActions.previewBytes(tokens, store, "dep-test", meta.assetId(), "Bearer " + stillToken, "image/png");
        assertEquals(200, still.status());
        assertEquals("image/png", still.contentType());

        String animToken = token(tokens, store, meta.assetId());
        GatewayActions.Reply anim =
                GatewayActions.previewBytes(
                        tokens,
                        store,
                        "dep-test",
                        meta.assetId(),
                        "Bearer " + animToken,
                        "image/png, " + AnimPng.CONTENT_TYPE);
        assertEquals(200, anim.status());
        assertEquals(AnimPng.CONTENT_TYPE, anim.contentType());
        assertTrue(AnimPng.decode(anim.body()).size() >= 2);
        assertFalse(PreviewEncoder.wantsAnimation("image/png"));
        assertTrue(PreviewEncoder.wantsAnimation("image/png, " + AnimPng.CONTENT_TYPE));
    }

    @Test
    void gifWithSmallScreenAndOversizedFrameIsRejectedBeforeRead() {
        byte[] bombPixels = craftedGifWithOversizedSecondFrame(5000, 5000);
        PreviewPng.Result pixelsRes = PreviewEncoder.encode(bombPixels, true);
        assertFalse(pixelsRes.ok());
        assertEquals("TOO_MANY_PIXELS", pixelsRes.code());

        byte[] bombEdge = craftedGifWithOversizedSecondFrame(8193, 1);
        PreviewPng.Result edgeRes = PreviewEncoder.encode(bombEdge, true);
        assertFalse(edgeRes.ok());
        assertEquals("EDGE", edgeRes.code());

        PreviewPng.Result boundedRes = GifPreview.encodeBounded(bombPixels, true, 64, 32, 67);
        assertFalse(boundedRes.ok());
        assertEquals("TOO_MANY_PIXELS", boundedRes.code());
    }

    private static byte[] craftedGifWithOversizedSecondFrame(int secondW, int secondH) {
        return new byte[] {
            'G', 'I', 'F', '8', '9', 'a',
            16, 0, 16, 0, (byte) 0x80, 0, 0,
            0, 0, 0, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
            0x21, (byte) 0xF9, 4, 0, 10, 0, 0, 0,
            0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0,
            2, 2, 0x44, 0x01, 0,
            0x21, (byte) 0xF9, 4, 0, 10, 0, 0, 0,
            0x2C, 0, 0, 0, 0,
            (byte) (secondW & 0xFF), (byte) ((secondW >>> 8) & 0xFF),
            (byte) (secondH & 0xFF), (byte) ((secondH >>> 8) & 0xFF),
            0,
            2, 2, 0x44, 0x01, 0,
            0x3B
        };
    }

    private static String token(TokenService tokens, AssetStore store, String assetId) {
        GatewayActions.Reply minted = GatewayActions.readToken(tokens, store, assetId, "viewer");
        assertEquals(200, minted.status());
        return TokenService.extractString(new String(minted.body(), StandardCharsets.UTF_8), "readToken");
    }

    private static byte[] resource(String name) throws IOException {
        try (InputStream in = PreviewEncoderTest.class.getResourceAsStream("/webp/" + name)) {
            if (in == null) {
                throw new IOException("missing fixture");
            }
            return in.readAllBytes();
        }
    }

    private static byte[] animatedGif(int count, int w, int h, int[] delayCs, Color[] colors) throws Exception {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bos)) {
            writer.setOutput(out);
            writer.prepareWriteSequence(null);
            for (int i = 0; i < count; i++) {
                BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = image.createGraphics();
                try {
                    g.setColor(colors[i % colors.length]);
                    g.fillRect(0, 0, w, h);
                } finally {
                    g.dispose();
                }
                writeFrame(writer, image, delayCs[i % delayCs.length]);
            }
            writer.endWriteSequence();
        } finally {
            writer.dispose();
        }
        return bos.toByteArray();
    }

    private static void writeFrame(ImageWriter writer, BufferedImage image, int delayCs) throws Exception {
        ImageWriteParam param = writer.getDefaultWriteParam();
        IIOMetadata meta = writer.getDefaultImageMetadata(new ImageTypeSpecifier(image), param);
        String format = meta.getNativeMetadataFormatName();
        IIOMetadataNode root = (IIOMetadataNode) meta.getAsTree(format);
        IIOMetadataNode gce = child(root, "GraphicControlExtension");
        gce.setAttribute("disposalMethod", "none");
        gce.setAttribute("userInputFlag", "FALSE");
        gce.setAttribute("transparentColorFlag", "FALSE");
        gce.setAttribute("delayTime", Integer.toString(delayCs));
        gce.setAttribute("transparentColorIndex", "0");
        meta.setFromTree(format, root);
        writer.writeToSequence(new IIOImage(image, null, meta), param);
    }

    private static IIOMetadataNode child(IIOMetadataNode root, String name) {
        NodeList list = root.getChildNodes();
        for (int i = 0; i < list.getLength(); i++) {
            Node node = list.item(i);
            if (name.equals(node.getNodeName()) && node instanceof IIOMetadataNode meta) {
                return meta;
            }
        }
        IIOMetadataNode created = new IIOMetadataNode(name);
        root.appendChild(created);
        return created;
    }
}
