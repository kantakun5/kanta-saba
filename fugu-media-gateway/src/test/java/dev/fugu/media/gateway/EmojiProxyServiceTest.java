package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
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

class EmojiProxyServiceTest {
    private static final String STATIC_ID = "123456789012345678";
    private static final String ANIM_ID = "223456789012345678";

    @Test
    void catalogSyncValidatesSchemaLimitsAndAllowlist(@TempDir Path tmp) throws Exception {
        EmojiCatalogStore store = new EmojiCatalogStore();
        EmojiProxyService svc = new EmojiProxyService(store, tmp.resolve("cache"), null, unusedTransport(), 64L * 1024L * 1024L);

        EmojiProxyService.EmojiReply ok = svc.handleCatalog((
                "{\"version\":\"v1\",\"emojis\":[{\"id\":\"" + STATIC_ID + "\",\"animated\":false},{\"id\":\"" + ANIM_ID + "\",\"animated\":true}]}")
                .getBytes(StandardCharsets.UTF_8));
        assertEquals(200, ok.status());
        assertTrue(new String(ok.body(), StandardCharsets.UTF_8).contains("\"count\":2"));
        assertEquals(2, store.size());
        assertEquals("v1", store.version());
        assertFalse(store.get(STATIC_ID).orElseThrow().animated());
        assertTrue(store.get(ANIM_ID).orElseThrow().animated());

        assertEquals(400, svc.handleCatalog("not-json".getBytes(StandardCharsets.UTF_8)).status());
        assertEquals(400, svc.handleCatalog("{\"version\":\"v1\",\"emojis\":[{\"id\":\"bad\",\"animated\":false}]}".getBytes(StandardCharsets.UTF_8)).status());
        assertEquals(400, svc.handleCatalog("{\"version\":\"v1\",\"guildId\":\"999\",\"emojis\":[]}".getBytes(StandardCharsets.UTF_8)).status());
        assertEquals(400, svc.handleCatalog((
                "{\"version\":\"v1\",\"emojis\":[{\"id\":\"" + STATIC_ID + "\",\"animated\":false,\"url\":\"https://evil\"}]}")
                .getBytes(StandardCharsets.UTF_8)).status());
        assertEquals(413, svc.handleCatalog(new byte[EmojiProxyService.MAX_CATALOG_BYTES + 1]).status());

        StringBuilder tooMany = new StringBuilder("{\"version\":\"v2\",\"emojis\":[");
        for (int i = 0; i <= EmojiCatalogStore.MAX_ENTRIES; i++) {
            if (i > 0) tooMany.append(',');
            tooMany.append("{\"id\":\"").append(100000000000000000L + i).append("\",\"animated\":false}");
        }
        tooMany.append("]}");
        assertEquals(400, svc.handleCatalog(tooMany.toString().getBytes(StandardCharsets.UTF_8)).status());

        assertEquals(404, svc.handleGet("999999999999999999", true, null, null).status());
        assertEquals(404, svc.handleGet("../escape", false, null, null).status());
    }

    @Test
    void transcodesStaticEmojiToMax64PngAndSupportsEtag304AndDiskCache(@TempDir Path tmp) throws Exception {
        byte[] largePng = png(256, 128, Color.CYAN);
        AtomicInteger fetches = new AtomicInteger();
        DiscordCdnFetcher.Transport transport = uri -> {
            fetches.incrementAndGet();
            assertEquals("https://cdn.discordapp.com/emojis/" + STATIC_ID + ".png?size=64", uri.toString());
            return new DiscordCdnFetcher.Exchange(200, null, largePng, "image/png");
        };
        EmojiCatalogStore store = new EmojiCatalogStore();
        Path cacheDir = tmp.resolve("cache");
        EmojiProxyService svc = new EmojiProxyService(store, cacheDir, null, transport, 64L * 1024L * 1024L);
        assertEquals(200, svc.handleCatalog((
                "{\"version\":\"v1\",\"emojis\":[{\"id\":\"" + STATIC_ID + "\",\"animated\":false}]}")
                .getBytes(StandardCharsets.UTF_8)).status());

        EmojiProxyService.EmojiReply first = svc.handleGet(STATIC_ID, false, null, null);
        assertEquals(200, first.status());
        assertEquals("image/png", first.contentType());
        assertEquals(EmojiProxyService.CACHE_CONTROL, first.cacheControl());
        assertNotNull(first.etag());
        assertTrue(first.etag().startsWith("\"") && first.etag().endsWith("\"") && first.etag().length() == 18);
        BufferedImage outImg = ImageIO.read(new ByteArrayInputStream(first.body()));
        assertNotNull(outImg);
        assertEquals(64, outImg.getWidth());
        assertEquals(32, outImg.getHeight());
        assertEquals(1, fetches.get());

        EmojiProxyService.EmojiReply notModified = svc.handleGet(STATIC_ID, false, null, first.etag());
        assertEquals(304, notModified.status());
        assertEquals(0, notModified.body().length);
        assertEquals(first.etag(), notModified.etag());
        assertEquals(1, fetches.get());

        // Reload from disk with a new service instance — still hits disk cache without CDN call
        EmojiProxyService reloaded = new EmojiProxyService(store, cacheDir, null, unusedTransport(), 64L * 1024L * 1024L);
        EmojiProxyService.EmojiReply cached = reloaded.handleGet(STATIC_ID, false, null, null);
        assertEquals(200, cached.status());
        assertArrayEquals(first.body(), cached.body());
        assertEquals(first.etag(), cached.etag());
    }

    @Test
    void transcodesAnimatedGifSubsamplingFramesAndClampingFps(@TempDir Path tmp) throws Exception {
        // 48 frames at 20ms (50 FPS) -> subsampled to <= 32 frames and clamped to >= 67ms (<= 15 FPS)
        byte[] gif = animatedGif(48, 96, 96, 2);
        AtomicInteger fetches = new AtomicInteger();
        DiscordCdnFetcher.Transport transport = uri -> {
            fetches.incrementAndGet();
            if (uri.toString().endsWith(".gif?size=64&quality=lossless")) {
                return new DiscordCdnFetcher.Exchange(200, null, gif, "image/gif");
            }
            return new DiscordCdnFetcher.Exchange(404, null, new byte[0], null);
        };
        EmojiCatalogStore store = new EmojiCatalogStore();
        EmojiProxyService svc = new EmojiProxyService(store, tmp.resolve("cache"), null, transport, 64L * 1024L * 1024L);
        svc.handleCatalog((
                "{\"version\":\"v1\",\"emojis\":[{\"id\":\"" + ANIM_ID + "\",\"animated\":true}]}")
                .getBytes(StandardCharsets.UTF_8));

        EmojiProxyService.EmojiReply anim = svc.handleGet(ANIM_ID, true, null, null);
        assertEquals(200, anim.status());
        assertEquals(AnimPng.CONTENT_TYPE, anim.contentType());
        List<AnimPng.Frame> frames = AnimPng.decode(anim.body());
        assertEquals(32, frames.size());
        for (AnimPng.Frame frame : frames) {
            assertTrue(frame.delayMs() >= 67, "delay=" + frame.delayMs());
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(frame.png()));
            assertEquals(64, img.getWidth());
            assertEquals(64, img.getHeight());
        }

        // anim=0 requests still PNG without calling .gif
        DiscordCdnFetcher.Transport pngOnlyTransport = uri -> {
            assertEquals("https://cdn.discordapp.com/emojis/" + ANIM_ID + ".png?size=64", uri.toString());
            return new DiscordCdnFetcher.Exchange(200, null, png(128, 128, Color.MAGENTA), "image/png");
        };
        EmojiProxyService stillSvc = new EmojiProxyService(store, tmp.resolve("cache2"), null, pngOnlyTransport, 64L * 1024L * 1024L);
        EmojiProxyService.EmojiReply still = stillSvc.handleGet(ANIM_ID, false, AnimPng.CONTENT_TYPE, null);
        assertEquals(200, still.status());
        assertEquals("image/png", still.contentType());
    }

    @Test
    void fallsBackToPngWhenAnimatedGifCdnFetchFails(@TempDir Path tmp) throws Exception {
        byte[] fallbackPng = png(64, 64, Color.ORANGE);
        DiscordCdnFetcher.Transport transport = uri -> {
            if (uri.toString().contains(".gif")) {
                return new DiscordCdnFetcher.Exchange(404, null, new byte[0], null);
            }
            return new DiscordCdnFetcher.Exchange(200, null, fallbackPng, "image/png");
        };
        EmojiCatalogStore store = new EmojiCatalogStore();
        EmojiProxyService svc = new EmojiProxyService(store, tmp.resolve("cache"), null, transport, 64L * 1024L * 1024L);
        svc.handleCatalog((
                "{\"version\":\"v1\",\"emojis\":[{\"id\":\"" + ANIM_ID + "\",\"animated\":true}]}")
                .getBytes(StandardCharsets.UTF_8));

        EmojiProxyService.EmojiReply reply = svc.handleGet(ANIM_ID, null, AnimPng.CONTENT_TYPE, null);
        assertEquals(200, reply.status());
        assertEquals("image/png", reply.contentType());
    }

    @Test
    void loadsFromFixtureDirAndRefusesFixtureDirInProduction(@TempDir Path tmp) throws Exception {
        Path fixtureDir = tmp.resolve("fixtures");
        Files.createDirectories(fixtureDir);
        Files.write(fixtureDir.resolve(STATIC_ID + ".png"), png(128, 128, Color.GREEN));
        Files.write(fixtureDir.resolve(ANIM_ID + ".gif"), animatedGif(4, 32, 32, 5));

        EmojiCatalogStore store = new EmojiCatalogStore();
        EmojiProxyService svc = new EmojiProxyService(store, tmp.resolve("cache"), fixtureDir, unusedTransport(), 64L * 1024L * 1024L);
        svc.handleCatalog((
                "{\"version\":\"v1\",\"emojis\":[{\"id\":\"" + STATIC_ID + "\",\"animated\":false},{\"id\":\"" + ANIM_ID + "\",\"animated\":true}]}")
                .getBytes(StandardCharsets.UTF_8));

        EmojiProxyService.EmojiReply staticReply = svc.handleGet(STATIC_ID, false, null, null);
        assertEquals(200, staticReply.status());
        assertEquals("image/png", staticReply.contentType());
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(staticReply.body()));
        assertEquals(64, img.getWidth());

        EmojiProxyService.EmojiReply animReply = svc.handleGet(ANIM_ID, true, null, null);
        assertEquals(200, animReply.status());
        assertEquals(AnimPng.CONTENT_TYPE, animReply.contentType());
        List<AnimPng.Frame> frames = AnimPng.decode(animReply.body());
        assertEquals(4, frames.size());
        for (AnimPng.Frame frame : frames) {
            assertEquals(67, frame.delayMs());
        }

        assertTrue(MediaGatewayMain.validateEmojiFixtureDir(true, fixtureDir).isPresent());
        assertTrue(MediaGatewayMain.validateEmojiFixtureDir(false, fixtureDir).isEmpty());
        assertTrue(MediaGatewayMain.validateEmojiFixtureDir(true, null).isEmpty());
    }

    @Test
    void evictsLeastRecentlyUsedEmojiCacheEntriesWhenBudgetExceeded(@TempDir Path tmp) throws Exception {
        String id1 = "100000000000000001";
        String id2 = "100000000000000002";
        String id3 = "100000000000000003";
        byte[] p1 = noisyPng(64, 64, 1);
        byte[] p2 = noisyPng(64, 64, 2);
        byte[] p3 = noisyPng(64, 64, 3);
        EmojiCatalogStore store = new EmojiCatalogStore();
        AtomicInteger fetches = new AtomicInteger();
        DiscordCdnFetcher.Transport transport = uri -> {
            fetches.incrementAndGet();
            String u = uri.toString();
            if (u.contains(id1)) return new DiscordCdnFetcher.Exchange(200, null, p1, "image/png");
            if (u.contains(id2)) return new DiscordCdnFetcher.Exchange(200, null, p2, "image/png");
            return new DiscordCdnFetcher.Exchange(200, null, p3, "image/png");
        };
        EmojiProxyService measure = new EmojiProxyService(store, tmp.resolve("m"), null, transport, 64L * 1024L * 1024L);
        measure.handleCatalog((
                "{\"version\":\"v1\",\"emojis\":[{\"id\":\"" + id1 + "\",\"animated\":false},{\"id\":\"" + id2 + "\",\"animated\":false},{\"id\":\"" + id3 + "\",\"animated\":false}]}")
                .getBytes(StandardCharsets.UTF_8));
        int s1 = measure.handleGet(id1, false, null, null).body().length;
        int s2 = measure.handleGet(id2, false, null, null).body().length;
        int s3 = measure.handleGet(id3, false, null, null).body().length;
        long maxOne = Math.max(s1, Math.max(s2, s3));
        long exactTwoBudget = maxOne * 2L;
        assertTrue(exactTwoBudget >= 1024L && exactTwoBudget < (long) s1 + s2 + s3);

        fetches.set(0);
        EmojiProxyService lru = new EmojiProxyService(store, tmp.resolve("lru"), null, transport, exactTwoBudget);
        assertEquals(200, lru.handleGet(id1, false, null, null).status());
        assertEquals(200, lru.handleGet(id2, false, null, null).status());
        assertEquals(200, lru.handleGet(id1, false, null, null).status()); // touch id1 so id2 is LRU
        assertEquals(2, fetches.get());
        assertEquals(200, lru.handleGet(id3, false, null, null).status()); // evicts id2
        assertEquals(3, fetches.get());
        assertTrue(lru.cacheBytes() <= exactTwoBudget);
        assertEquals(2, lru.cacheCount());
        assertEquals(200, lru.handleGet(id1, false, null, null).status()); // id1 still cached
        assertEquals(3, fetches.get());
        assertEquals(200, lru.handleGet(id2, false, null, null).status()); // id2 was evicted -> re-fetch
        assertEquals(4, fetches.get());
    }

    @Test
    void reloadFromDiskSweepsTempFilesAndReconcilesDuplicateExtensions(@TempDir Path tmp) throws Exception {
        Path cacheDir = tmp.resolve("cache");
        Files.createDirectories(cacheDir);
        Path strayTmp = cacheDir.resolve("emoji-12345.tmp");
        Files.write(strayTmp, new byte[] {1, 2, 3, 4});

        byte[] oldPng = png(16, 16, Color.RED);
        byte[] newFani = AnimPng.encode(List.of(
                new AnimPng.Frame(80, png(16, 16, Color.BLUE)),
                new AnimPng.Frame(80, png(16, 16, Color.GREEN))));
        assertNotNull(newFani);

        Path oldFile = cacheDir.resolve(ANIM_ID + "-anim.png");
        Path newFile = cacheDir.resolve(ANIM_ID + "-anim.fani");
        Files.write(oldFile, oldPng);
        Files.setLastModifiedTime(oldFile, java.nio.file.attribute.FileTime.fromMillis(1_000L));
        Files.write(newFile, newFani);
        Files.setLastModifiedTime(newFile, java.nio.file.attribute.FileTime.fromMillis(2_000L));

        EmojiCatalogStore store = new EmojiCatalogStore();
        EmojiProxyService svc = new EmojiProxyService(store, cacheDir, null, unusedTransport(), 64L * 1024L * 1024L);
        assertFalse(Files.exists(strayTmp));
        assertFalse(Files.exists(oldFile));
        assertTrue(Files.exists(newFile));
        assertEquals(1, svc.cacheCount());
        assertEquals((long) newFani.length, svc.cacheBytes());

        svc.handleCatalog((
                "{\"version\":\"v1\",\"emojis\":[{\"id\":\"" + ANIM_ID + "\",\"animated\":true}]}")
                .getBytes(StandardCharsets.UTF_8));
        EmojiProxyService.EmojiReply reply = svc.handleGet(ANIM_ID, true, null, null);
        assertEquals(200, reply.status());
        assertEquals(AnimPng.CONTENT_TYPE, reply.contentType());
        assertArrayEquals(newFani, reply.body());
    }

    private static byte[] noisyPng(int w, int h, int seed) throws Exception {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int x = seed * 0x9E3779B9;
        for (int py = 0; py < h; py++) {
            for (int px = 0; px < w; px++) {
                x ^= x << 13;
                x ^= x >>> 17;
                x ^= x << 5;
                image.setRGB(px, py, 0xFF000000 | (x & 0x00FFFFFF));
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", out));
        return out.toByteArray();
    }

    private static DiscordCdnFetcher.Transport unusedTransport() {
        return (URI uri) -> {
            throw new AssertionError("Unexpected CDN fetch: " + uri);
        };
    }

    private static byte[] png(int w, int h, Color color) throws IOException {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setColor(color);
            g.fillRect(0, 0, w, h);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", out));
        return out.toByteArray();
    }

    private static byte[] animatedGif(int count, int w, int h, int delayCs) throws Exception {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bos)) {
            writer.setOutput(out);
            writer.prepareWriteSequence(null);
            Color[] colors = {Color.RED, Color.BLUE, Color.GREEN, Color.YELLOW};
            for (int i = 0; i < count; i++) {
                BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = image.createGraphics();
                try {
                    g.setColor(colors[i % colors.length]);
                    g.fillRect(0, 0, w, h);
                } finally {
                    g.dispose();
                }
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
            writer.endWriteSequence();
        } finally {
            writer.dispose();
        }
        return bos.toByteArray();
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
