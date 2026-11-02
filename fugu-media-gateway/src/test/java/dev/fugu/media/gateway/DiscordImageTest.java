package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiscordCdnUrlsTest {
    @Test
    void acceptsDiscordCdnHttps() {
        assertTrue(
                DiscordCdnUrls.reject("https://cdn.discordapp.com/attachments/1/2/a.png?ex=1").isEmpty());
        assertTrue(
                DiscordCdnUrls.reject("https://media.discordapp.net/attachments/1/2/b.jpg").isEmpty());
    }

    @Test
    void rejectsNonDiscordAndUnsafeUrls() {
        assertEquals("BAD_HOST", DiscordCdnUrls.reject("https://evil.example/a.png").orElseThrow());
        assertEquals(
                "BAD_HOST", DiscordCdnUrls.reject("https://cdn.discordapp.com.evil.com/a.png").orElseThrow());
        assertEquals("BAD_SCHEME", DiscordCdnUrls.reject("http://cdn.discordapp.com/attachments/1/2/a.png").orElseThrow());
        assertEquals("BAD_HOST", DiscordCdnUrls.reject("https://127.0.0.1/a.png").orElseThrow());
        assertEquals("USERINFO", DiscordCdnUrls.reject("https://user@cdn.discordapp.com/attachments/1/2/a.png").orElseThrow());
        assertEquals("BAD_PORT", DiscordCdnUrls.reject("https://cdn.discordapp.com:8443/attachments/1/2/a.png").orElseThrow());
        assertEquals("BAD_PATH", DiscordCdnUrls.reject("https://cdn.discordapp.com/attachments/../secret").orElseThrow());
        assertEquals("BAD_URL", DiscordCdnUrls.reject("https://cdn.discordapp.com/a.png?q=\"x\"").orElseThrow());
    }

    @Test
    void publicAddressCheckDoesNotUseDns() throws Exception {
        assertFalse(DiscordCdnUrls.isPublicAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1})));
        assertFalse(DiscordCdnUrls.isPublicAddress(InetAddress.getByAddress(new byte[] {10, 1, 2, 3})));
        assertFalse(DiscordCdnUrls.isPublicAddress(InetAddress.getByAddress(new byte[] {(byte) 192, (byte) 168, 1, 1})));
        assertFalse(DiscordCdnUrls.isPublicAddress(InetAddress.getByAddress(new byte[] {(byte) 172, 16, 0, 1})));
        assertFalse(DiscordCdnUrls.isPublicAddress(InetAddress.getByAddress(new byte[] {(byte) 169, (byte) 254, 1, 1})));
        assertFalse(DiscordCdnUrls.isPublicAddress(InetAddress.getByAddress(new byte[] {100, 64, 0, 1})));
        assertTrue(DiscordCdnUrls.isPublicAddress(InetAddress.getByAddress(new byte[] {8, 8, 8, 8})));
        byte[] loopback6 = new byte[16];
        loopback6[15] = 1;
        assertFalse(DiscordCdnUrls.isPublicAddress(InetAddress.getByAddress(loopback6)));
        byte[] ula = new byte[16];
        ula[0] = (byte) 0xfd;
        assertFalse(DiscordCdnUrls.isPublicAddress(InetAddress.getByAddress(ula)));
    }
}

class DiscordCdnFetcherTest {
    @Test
    void doesNotFollowRedirectOffDiscord() {
        URI start = URI.create("https://cdn.discordapp.com/attachments/1/2/a.png");
        DiscordCdnFetcher.Transport transport =
                uri -> new DiscordCdnFetcher.Exchange(302, "https://127.0.0.1/secret.png", new byte[0], null);
        DiscordCdnFetcher.CdnRejected rejected =
                assertThrows(
                        DiscordCdnFetcher.CdnRejected.class,
                        () -> DiscordCdnFetcher.follow(start, transport, 1000, 3));
        assertEquals("BAD_HOST", rejected.code());
    }

    @Test
    void followsRedirectThatStaysOnDiscord() throws Exception {
        URI start = URI.create("https://cdn.discordapp.com/attachments/1/2/a.png");
        AtomicInteger hops = new AtomicInteger();
        DiscordCdnFetcher.Transport transport =
                uri -> {
                    if (hops.getAndIncrement() == 0) {
                        return new DiscordCdnFetcher.Exchange(
                                302, "https://media.discordapp.net/attachments/9/9/b.png", new byte[0], null);
                    }
                    return new DiscordCdnFetcher.Exchange(200, null, InspectService.tinyPng(), "image/png");
                };
        DiscordCdnFetcher.Download download = DiscordCdnFetcher.follow(start, transport, 1_000_000, 3);
        assertEquals(InspectService.tinyPng().length, download.body().length);
        assertEquals(2, hops.get());
    }

    @Test
    void rejectsOversizedBody() {
        URI start = URI.create("https://cdn.discordapp.com/attachments/1/2/a.png");
        DiscordCdnFetcher.Transport transport =
                uri -> new DiscordCdnFetcher.Exchange(200, null, new byte[50], "image/png");
        DiscordCdnFetcher.CdnRejected rejected =
                assertThrows(
                        DiscordCdnFetcher.CdnRejected.class,
                        () -> DiscordCdnFetcher.follow(start, transport, 10, 1));
        assertEquals("OVERSIZED", rejected.code());
    }
}

class PreviewPngTest {
    @Test
    void reencodesRealPng() throws Exception {
        PreviewPng.Result result = PreviewPng.encode(GatewayActionsTest.realPng());
        assertTrue(result.ok(), result.code());
        assertEquals((byte) 0x89, result.png()[0]);
        assertEquals((byte) 0x50, result.png()[1]);
    }

    @Test
    void magicOnlyFixtureDoesNotThrow() {
        PreviewPng.Result result = PreviewPng.encode(InspectService.tinyPng());
        assertFalse(result.ok());
        assertTrue("BAD_IMAGE".equals(result.code()) || "PREVIEW_UNSUPPORTED".equals(result.code()));
    }

    @Test
    void gifBecomesStillPng() throws Exception {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream gif = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "gif", gif));
        PreviewPng.Result result = PreviewPng.encode(gif.toByteArray());
        assertTrue(result.ok(), result.code());
        assertEquals((byte) 0x89, result.png()[0]);
    }

    @Test
    void scalesLongEdge() throws Exception {
        BufferedImage image = new BufferedImage(3000, 20, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", png));
        PreviewPng.Result result = PreviewPng.encode(png.toByteArray());
        assertTrue(result.ok(), result.code());
        BufferedImage out = ImageIO.read(new ByteArrayInputStream(result.png()));
        assertTrue(out.getWidth() <= PreviewPng.PREVIEW_EDGE);
        assertTrue(out.getWidth() >= 2000);
    }

    @Test
    void shrinksNoisyJpegPreviewUntilItFitsTheLimit() throws Exception {
        BufferedImage image = new BufferedImage(1600, 1200, BufferedImage.TYPE_INT_RGB);
        Random random = new Random(7);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, random.nextInt(0x1000000));
            }
        }
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "jpg", jpeg));
        assertTrue(jpeg.size() <= InspectService.DEFAULT_MAX_BYTES);

        PreviewPng.Result result = PreviewPng.encode(jpeg.toByteArray());

        assertTrue(result.ok(), result.code());
        assertTrue(result.png().length <= InspectService.DEFAULT_MAX_BYTES);
        BufferedImage out = ImageIO.read(new ByteArrayInputStream(result.png()));
        assertTrue(Math.max(out.getWidth(), out.getHeight()) <= PreviewPng.PREVIEW_EDGE);
    }

    @Test
    void thumbnailResizeCapsTheLongEdge() throws Exception {
        BufferedImage image = new BufferedImage(1000, 500, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", png));

        PreviewPng.Result result = PreviewPng.resize(png.toByteArray(), 512);

        assertTrue(result.ok(), result.code());
        BufferedImage out = ImageIO.read(new ByteArrayInputStream(result.png()));
        assertEquals(512, Math.max(out.getWidth(), out.getHeight()));
    }

    @Test
    void rejectsWebpAndHugeDimensions() {
        byte[] webp = new byte[16];
        webp[0] = 'R';
        webp[1] = 'I';
        webp[2] = 'F';
        webp[3] = 'F';
        webp[8] = 'W';
        webp[9] = 'E';
        webp[10] = 'B';
        webp[11] = 'P';
        assertEquals("BAD_IMAGE", PreviewPng.encode(webp).code());
        assertEquals("EDGE", PreviewPng.dimensionCode(8193, 10));
        assertEquals("TOO_MANY_PIXELS", PreviewPng.dimensionCode(4000, 4000));
        assertEquals(null, PreviewPng.dimensionCode(64, 64));
    }
}

class GatewayActionsTest {
    static byte[] realPng() throws Exception {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xFF3366);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", out)) {
            throw new IllegalStateException("png");
        }
        return out.toByteArray();
    }

    @TempDir
    java.nio.file.Path tmp;

    @Test
    void importThenPreviewIsOneTimePng() throws Exception {
        TokenService tokens = new TokenService("secret", "dep-test", 60);
        AssetStore store = new AssetStore(tmp, 3600);
        InspectService inspect = new InspectService(InspectService.DEFAULT_MAX_BYTES);
        byte[] png = realPng();
        DiscordCdnFetcher.Transport transport =
                uri -> new DiscordCdnFetcher.Exchange(200, null, png, "image/png");
        GatewayActions.Reply imported =
                GatewayActions.importUrl(
                        tokens,
                        store,
                        inspect,
                        "https://cdn.discordapp.com/attachments/1/2/a.png",
                        "player-1",
                        transport,
                        InspectService.DEFAULT_MAX_BYTES);
        assertEquals(200, imported.status());
        String json = new String(imported.body(), StandardCharsets.UTF_8);
        String assetId = TokenService.extractString(json, "assetId");
        String token = TokenService.extractString(json, "readToken");
        GatewayActions.Reply preview =
                GatewayActions.previewBytes(tokens, store, "dep-test", assetId, "Bearer " + token);
        assertEquals(200, preview.status());
        assertEquals("image/png", preview.contentType());
        assertEquals((byte) 0x89, preview.body()[0]);
        GatewayActions.Reply replay =
                GatewayActions.previewBytes(tokens, store, "dep-test", assetId, "Bearer " + token);
        assertEquals(401, replay.status());
        assertTrue(new String(replay.body(), StandardCharsets.UTF_8).contains("TOKEN_REPLAY"));
    }

    @Test
    void importRejectsEvilHostWithoutCallingTransport() {
        TokenService tokens = new TokenService("secret", "dep-test", 60);
        DiscordCdnFetcher.Transport transport =
                uri -> {
                    throw new AssertionError("transport called");
                };
        GatewayActions.Reply reply =
                GatewayActions.importUrl(
                        tokens,
                        null,
                        new InspectService(1024),
                        "https://evil.example/a.png",
                        "player-1",
                        transport,
                        1024);
        assertEquals(400, reply.status());
        assertTrue(new String(reply.body(), StandardCharsets.UTF_8).contains("BAD_HOST"));
    }

    @Test
    void readTokenThenPreview() throws Exception {
        TokenService tokens = new TokenService("secret", "dep-test", 60);
        AssetStore store = new AssetStore(tmp, 3600);
        AssetStore.AssetMeta meta = store.put(realPng(), "image/png", "uploader");
        GatewayActions.Reply minted = GatewayActions.readToken(tokens, store, meta.assetId(), "viewer-2");
        assertEquals(200, minted.status());
        String token = TokenService.extractString(new String(minted.body(), StandardCharsets.UTF_8), "readToken");
        GatewayActions.Reply preview =
                GatewayActions.previewBytes(tokens, store, "dep-test", meta.assetId(), "Bearer " + token);
        assertEquals(200, preview.status());
    }
}
