package dev.fugu.map.gateway.proxy;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import dev.fugu.map.gateway.paper.GatewayWorldState;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class ProxiesSecurityTest {

    @Test
    void blockTextureProxyEnforcesLoopbackSha256SizeLimitPngAndCache() throws Exception {
        assertThrows(IllegalStateException.class, () -> new BlockTextureProxy("http://192.0.2.5:8787"));

        byte[] validPng = validPngBytes(4, 4);
        String validHash = sha256Hex(validPng);
        byte[] wrongBytes = validPngBytes(6, 6);
        String mismatchedHash = sha256Hex(wrongBytes);
        byte[] nonPng = "<html>not png</html>".getBytes(StandardCharsets.UTF_8);
        String nonPngHash = sha256Hex(nonPng);

        AtomicInteger calls = new AtomicInteger(0);
        ProxyHttpSupport.UpstreamFetcher fetcher = (uri, headers, maxBytes) -> {
            calls.incrementAndGet();
            String path = uri.getPath();
            if (path.endsWith(validHash)) {
                return new ProxyHttpSupport.UpstreamResult(200, "image/png", null, null, validPng);
            }
            if (path.endsWith(mismatchedHash)) {
                // Return validPng under mismatchedHash -> SHA-256 mismatch!
                return new ProxyHttpSupport.UpstreamResult(200, "image/png", null, null, validPng);
            }
            if (path.endsWith(nonPngHash)) {
                return new ProxyHttpSupport.UpstreamResult(200, "image/png", null, null, nonPng);
            }
            throw new ProxyHttpSupport.BodyTooLargeException("too large");
        };

        BlockTextureProxy proxy = new BlockTextureProxy("http://127.0.0.1:8787", fetcher);
        // Invalid hashes and invalid bearer tokens rejected without touching upstream.
        assertEquals(400, proxy.fetch("../etc/passwd", null).status());
        assertEquals(400, proxy.fetch(validHash.toUpperCase(), null).status());
        assertEquals(400, proxy.fetch(validHash, "bad\r\ntoken").status());
        assertEquals(400, proxy.fetch(validHash, "bad token").status());
        assertEquals(0, calls.get());

        // Valid fetch + LRU hit (cache key is sha256 only, independent of bearer token).
        ProxyResponse ok1 = proxy.fetch(validHash, "tok-1");
        assertEquals(200, ok1.status());
        assertArrayEquals(validPng, ok1.body());
        assertEquals(1, calls.get());
        ProxyResponse ok2 = proxy.fetch(validHash, "tok-2");
        assertEquals(200, ok2.status());
        assertEquals(1, calls.get(), "second fetch with different token must hit sha256 LRU cache");

        // SHA-256 mismatch rejected.
        ProxyResponse mismatch = proxy.fetch(mismatchedHash, null);
        assertEquals(502, mismatch.status());
        assertEquals("SHA256_MISMATCH", mismatch.errorCode());

        // Non-PNG magic rejected even if SHA-256 matches.
        ProxyResponse badMagic = proxy.fetch(nonPngHash, null);
        assertEquals(502, badMagic.status());
        assertEquals("INVALID_PNG", badMagic.errorCode());

        // > 64 KiB rejected.
        String otherHash = "a".repeat(64);
        ProxyResponse tooLarge = proxy.fetch(otherHash, null);
        assertEquals(502, tooLarge.status());
        assertEquals("BODY_TOO_LARGE", tooLarge.errorCode());
    }

    @Test
    void skinProxyBlocksUnknownUuidAndSsrfAndFallsBackToBuiltinPng() throws Exception {
        GatewayWorldState worldState = new GatewayWorldState();
        UUID unknownUuid = UUID.randomUUID();
        UUID botUuid = UUID.randomUUID();
        UUID ssrfUuid = UUID.randomUUID();
        UUID validUuid = UUID.randomUUID();
        UUID failingUuid = UUID.randomUUID();

        UUID httpUpgradeUuid = UUID.randomUUID();
        String validUrl = "https://textures.minecraft.net/texture/" + "ab".repeat(32);
        String httpSkinUrl = "http://textures.minecraft.net/texture/" + "ef".repeat(32);
        String httpsNormalizedUrl = "https://textures.minecraft.net/texture/" + "ef".repeat(32);
        String failingUrl = "https://textures.minecraft.net/texture/" + "cd".repeat(32);
        worldState.registerKnownProfile(botUuid, "fugubot1", "");
        worldState.registerKnownProfile(ssrfUuid, "Ssrf", "http://169.254.169.254/latest/meta-data");
        worldState.registerKnownProfile(validUuid, "Steve", validUrl);
        worldState.registerKnownProfile(httpUpgradeUuid, "Notch", httpSkinUrl);
        worldState.registerKnownProfile(failingUuid, "Alex", failingUrl);

        byte[] remotePng = validPngBytes(64, 64);
        AtomicInteger calls = new AtomicInteger(0);
        AtomicLong clock = new AtomicLong(10_000L);
        ProxyHttpSupport.UpstreamFetcher fetcher = (uri, headers, maxBytes) -> {
            calls.incrementAndGet();
            if (uri.toString().equals(validUrl) || uri.toString().equals(httpsNormalizedUrl)) {
                return new ProxyHttpSupport.UpstreamResult(200, "image/png", null, null, remotePng);
            }
            return new ProxyHttpSupport.UpstreamResult(500, "text/plain", null, null, new byte[0]);
        };

        SkinProxy proxy = new SkinProxy(worldState, fetcher, clock::get);

        // Unknown UUID -> 404, never calls Mojang/upstream.
        assertEquals(404, proxy.fetch(unknownUuid).status());
        // SSRF URL -> 403, never calls upstream.
        assertEquals(403, proxy.fetch(ssrfUuid).status());
        // Offline bot (blank URL) -> built-in 64x64 Steve/Alex PNG, never calls upstream.
        ProxyResponse botRes = proxy.fetch(botUuid);
        assertEquals(200, botRes.status());
        BufferedImage botImg = ImageIO.read(new ByteArrayInputStream(botRes.body()));
        assertEquals(64, botImg.getWidth());
        assertEquals(64, botImg.getHeight());
        assertEquals(0, calls.get());

        // Valid URL -> fetched & cached for 24h.
        ProxyResponse remoteRes = proxy.fetch(validUuid);
        assertEquals(200, remoteRes.status());
        assertArrayEquals(remotePng, remoteRes.body());
        assertEquals(1, calls.get());
        assertEquals(200, proxy.fetch(validUuid).status());
        assertEquals(1, calls.get(), "24h LRU must serve cached skin");
        clock.addAndGet(SkinProxy.CACHE_TTL_MS + 1L);
        assertEquals(200, proxy.fetch(validUuid).status());
        assertEquals(2, calls.get(), "expired LRU entry must re-fetch");

        // http://textures.minecraft.net/texture/... is upgraded to https:// before fetch.
        ProxyResponse upgradedRes = proxy.fetch(httpUpgradeUuid);
        assertEquals(200, upgradedRes.status());
        assertArrayEquals(remotePng, upgradedRes.body());
        assertEquals(3, calls.get());

        // Upstream failure on valid URL -> built-in PNG fallback.
        ProxyResponse failFallback = proxy.fetch(failingUuid);
        assertEquals(200, failFallback.status());
        BufferedImage failImg = ImageIO.read(new ByteArrayInputStream(failFallback.body()));
        assertEquals(64, failImg.getWidth());
        assertEquals(64, failImg.getHeight());
    }

    @Test
    void emojiProxyEnforcesAllowlistMagicSizeAndGifFallback() throws Exception {
        GatewayWorldState worldState = new GatewayWorldState();
        String pngEmoji = "123456789012345678";
        String gifEmoji = "223456789012345678";
        String badEmoji = "323456789012345678";
        String unlistedEmoji = "999999999999999999";
        worldState.setAllowedEmojiIds(List.of(pngEmoji, gifEmoji, badEmoji));

        byte[] pngBytes = validPngBytes(8, 8);
        byte[] gifBytes = new byte[] {'G', 'I', 'F', '8', '9', 'a', 1, 0, 1, 0, 0, 0, 0, ';'};
        AtomicInteger calls = new AtomicInteger(0);
        ProxyHttpSupport.UpstreamFetcher fetcher = (uri, headers, maxBytes) -> {
            calls.incrementAndGet();
            String s = uri.toString();
            if (s.equals("https://cdn.discordapp.com/emojis/" + pngEmoji + ".png?size=64")) {
                return new ProxyHttpSupport.UpstreamResult(200, "image/png", null, null, pngBytes);
            }
            if (s.equals("https://cdn.discordapp.com/emojis/" + gifEmoji + ".png?size=64")) {
                return new ProxyHttpSupport.UpstreamResult(404, "text/plain", null, null, new byte[0]);
            }
            if (s.equals("https://cdn.discordapp.com/emojis/" + gifEmoji + ".gif?size=64")) {
                return new ProxyHttpSupport.UpstreamResult(200, "image/gif", null, null, gifBytes);
            }
            if (s.equals("https://cdn.discordapp.com/emojis/" + badEmoji + ".png?size=64")) {
                return new ProxyHttpSupport.UpstreamResult(200, "text/html", null, null, "<svg/>".getBytes());
            }
            return new ProxyHttpSupport.UpstreamResult(404, "text/plain", null, null, new byte[0]);
        };

        EmojiProxy proxy = new EmojiProxy(worldState, fetcher);
        assertEquals(400, proxy.fetch("bad-id").status());
        assertEquals(404, proxy.fetch(unlistedEmoji).status());
        assertEquals(0, calls.get());

        ProxyResponse pngRes = proxy.fetch(pngEmoji);
        assertEquals(200, pngRes.status());
        assertEquals("image/png", pngRes.contentType());
        assertArrayEquals(pngBytes, pngRes.body());
        assertEquals(200, proxy.fetch(pngEmoji).status());
        assertEquals(1, calls.get(), "emoji LRU cache hit");

        ProxyResponse gifRes = proxy.fetch(gifEmoji);
        assertEquals(200, gifRes.status());
        assertEquals("image/gif", gifRes.contentType());
        assertArrayEquals(gifBytes, gifRes.body());

        ProxyResponse badMagic = proxy.fetch(badEmoji);
        assertEquals(502, badMagic.status());
        assertEquals("INVALID_PNG", badMagic.errorCode());
    }

    @Test
    void jukeboxProxyEnforcesPaperGateRangeClampOneStreamPerUserAndNoTokenLeak() throws Exception {
        assertThrows(IllegalStateException.class, () -> new JukeboxProxy(
                "http://203.0.113.1:8787", 512 * 1024, () -> true,
                (u, s, k) -> Map.of(), (uri, h, m) -> new ProxyHttpSupport.UpstreamResult(200, "", null, null, new byte[0])));

        UUID user1 = UUID.randomUUID();
        UUID user2 = UUID.randomUUID();
        String hash = "f".repeat(64);
        String secretToken = "SECRET-JB-TOKEN-NEVER-EXPOSE";

        AtomicBoolean established = new AtomicBoolean(false);
        AtomicReference<String> observedRange = new AtomicReference<>();
        AtomicReference<String> observedAuth = new AtomicReference<>();
        CountDownLatch user1InFlight = new CountDownLatch(1);
        CountDownLatch releaseUser1 = new CountDownLatch(1);

        JukeboxProxy.TokenMinter minter = (viewer, sessionId, kind) -> {
            if ("denied-session".equals(sessionId)) {
                return Map.of("ok", "true", "allowed", "false", "denialReason", "visibility_denied", "token", "");
            }
            return Map.of(
                    "ok", "true",
                    "allowed", "true",
                    "token", secretToken,
                    "targetHash", hash,
                    "expiresAtMs", "999999999");
        };

        ProxyHttpSupport.UpstreamFetcher fetcher = (uri, headers, maxBytes) -> {
            observedRange.set(headers.get("Range"));
            observedAuth.set(headers.get("Authorization"));
            if (uri.toString().contains(hash) && user1InFlight.getCount() > 0) {
                user1InFlight.countDown();
                try {
                    releaseUser1.await(3, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted");
                }
            }
            byte[] audioChunk = new byte[] {0x4F, 0x67, 0x67, 0x53};
            return new ProxyHttpSupport.UpstreamResult(
                    206, "audio/ogg", "bytes 0-3/1000000", "\"" + hash + "\"", audioChunk);
        };

        // Configure 512 KiB chunk limit.
        JukeboxProxy proxy = new JukeboxProxy(
                "http://127.0.0.1:8787", 512 * 1024, established::get, minter, fetcher);

        // Paper disconnected -> 503 Fail-Closed.
        ProxyResponse offline = proxy.fetch(user1, "sess-1", "AUDIO", "bytes=0-9999999");
        assertEquals(503, offline.status());
        assertFalse(new String(offline.body(), StandardCharsets.UTF_8).contains(secretToken));

        established.set(true);
        // Denied by Paper -> 403, token never leaked.
        ProxyResponse denied = proxy.fetch(user1, "denied-session", "AUDIO", null);
        assertEquals(403, denied.status());
        assertFalse(new String(denied.body(), StandardCharsets.UTF_8).contains(secretToken));

        // Start concurrent stream for user1 -> blocks on latch, user1 2nd stream gets 429, user2 succeeds.
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ProxyResponse> f1 = pool.submit(() ->
                    proxy.fetch(user1, "sess-1", "AUDIO", "bytes=0-5000000"));
            assertTrue(user1InFlight.await(2, TimeUnit.SECONDS));

            ProxyResponse concurrentSameUser = proxy.fetch(user1, "sess-1", "AUDIO", "bytes=0-100");
            assertEquals(429, concurrentSameUser.status());

            ProxyResponse otherUser = proxy.fetch(user2, "sess-1", "AUDIO", "bytes=0-5000000");
            assertEquals(206, otherUser.status());

            releaseUser1.countDown();
            ProxyResponse r1 = f1.get(3, TimeUnit.SECONDS);
            assertEquals(206, r1.status());
            assertTrue(r1.acceptRanges());
            assertEquals("private, no-store", r1.cacheControl());
            assertEquals("bytes 0-3/1000000", r1.contentRange());
            // Range was clamped to 512 KiB (0..524287).
            assertEquals("bytes=0-524287", observedRange.get());
            assertEquals("Bearer " + secretToken, observedAuth.get());
            assertFalse(new String(r1.body(), StandardCharsets.UTF_8).contains(secretToken));
            assertFalse(String.valueOf(r1.errorCode()).contains(secretToken));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void jukeboxCoverParallelismRangeErrors200AndSlotRelease() throws Exception {
        UUID user = UUID.randomUUID();
        String hash = "e".repeat(64);
        String secretToken = "SECRET-TOKEN-2";
        byte[] pngCover = validPngBytes(8, 8);
        byte[] jpegCover = new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16};
        byte[] oggChunk = new byte[] {0x4F, 0x67, 0x67, 0x53};

        CountDownLatch audioBlocked = new CountDownLatch(1);
        CountDownLatch releaseAudio = new CountDownLatch(1);
        AtomicReference<String> mode = new AtomicReference<>("OK");

        JukeboxProxy.TokenMinter minter = (v, s, k) -> {
            if ("THROW_MINT".equals(mode.get())) {
                throw new IOException("rpc error");
            }
            return Map.of("ok", "true", "allowed", "true", "token", secretToken, "targetHash", hash);
        };

        ProxyHttpSupport.UpstreamFetcher fetcher = (uri, headers, maxBytes) -> {
            String path = uri.getPath();
            String m = mode.get();
            if (path.contains("/cover/")) {
                if ("BAD_COVER".equals(m)) {
                    return new ProxyHttpSupport.UpstreamResult(200, "text/plain", null, null, "bad".getBytes());
                }
                if ("JPEG_COVER".equals(m)) {
                    return new ProxyHttpSupport.UpstreamResult(200, "image/jpeg", null, null, jpegCover);
                }
                return new ProxyHttpSupport.UpstreamResult(200, "image/png", null, null, pngCover);
            }
            if ("BLOCK_AUDIO".equals(m)) {
                audioBlocked.countDown();
                try {
                    releaseAudio.await(3, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                return new ProxyHttpSupport.UpstreamResult(206, "audio/ogg", "bytes 0-3/100", null, oggChunk);
            }
            if ("THROW_IO".equals(m)) {
                throw new IOException("boom");
            }
            if ("UPSTREAM_200".equals(m)) {
                return new ProxyHttpSupport.UpstreamResult(200, "audio/ogg", null, null, oggChunk);
            }
            if ("UPSTREAM_416".equals(m)) {
                return new ProxyHttpSupport.UpstreamResult(416, "text/plain", "bytes */100", null, new byte[0]);
            }
            return new ProxyHttpSupport.UpstreamResult(206, "audio/ogg", "bytes 0-3/100", null, oggChunk);
        };

        JukeboxProxy proxy = new JukeboxProxy("http://127.0.0.1:8787", 512 * 1024, () -> true, minter, fetcher);

        // Concurrent COVER succeeds even while AUDIO slot is held by the same user!
        mode.set("BLOCK_AUDIO");
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<ProxyResponse> audioFuture = pool.submit(() -> proxy.fetch(user, "s1", "AUDIO", "bytes=0-10"));
            assertTrue(audioBlocked.await(2, TimeUnit.SECONDS));

            ProxyResponse pngRes = proxy.fetch(user, "s1", "COVER", null);
            assertEquals(200, pngRes.status());
            assertEquals("image/png", pngRes.contentType());
            assertArrayEquals(pngCover, pngRes.body());

            releaseAudio.countDown();
            assertEquals(206, audioFuture.get(2, TimeUnit.SECONDS).status());
        } finally {
            pool.shutdownNow();
        }

        // JPEG cover and invalid cover magic check
        mode.set("JPEG_COVER");
        ProxyResponse jpgRes = proxy.fetch(user, "s1", "COVER", null);
        assertEquals(200, jpgRes.status());
        assertEquals("image/jpeg", jpgRes.contentType());

        mode.set("BAD_COVER");
        assertEquals(502, proxy.fetch(user, "s1", "COVER", null).status());

        // Upstream 200 on AUDIO: start=0 -> 200 without fabricated Content-Range; start>0 -> 502 BAD_UPSTREAM_RANGE
        mode.set("UPSTREAM_200");
        ProxyResponse ok200 = proxy.fetch(user, "s1", "AUDIO", "bytes=0-100");
        assertEquals(200, ok200.status());
        assertEquals(null, ok200.contentRange());
        assertTrue(ok200.acceptRanges());

        ProxyResponse bad200Offset = proxy.fetch(user, "s1", "AUDIO", "bytes=100-200");
        assertEquals(502, bad200Offset.status());
        assertEquals("BAD_UPSTREAM_RANGE", bad200Offset.errorCode());

        // 416 passthrough and malformed Range -> 400 BAD_RANGE
        mode.set("UPSTREAM_416");
        assertEquals(416, proxy.fetch(user, "s1", "AUDIO", "bytes=999-1000").status());
        for (String badRange : List.of("bytes=-10", "bytes=10-5", "bytes=0-1,2-3", "items=0-5")) {
            assertEquals(400, proxy.fetch(user, "s1", "AUDIO", badRange).status());
        }

        // Exception during mint or upstream IO always releases AUDIO stream slot
        mode.set("THROW_MINT");
        assertEquals(503, proxy.fetch(user, "s1", "AUDIO", "bytes=0-10").status());
        mode.set("THROW_IO");
        assertEquals(502, proxy.fetch(user, "s1", "AUDIO", "bytes=0-10").status());
        mode.set("OK");
        assertEquals(206, proxy.fetch(user, "s1", "AUDIO", "bytes=0-10").status());
    }

    @Test
    void defaultHttpFetcherRejectsRedirectsLimitsSizeAndTimesOutStalledBody() throws Exception {
        CountDownLatch releaseStall = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/redirect", ex -> {
            ex.getResponseHeaders().add("Location", "http://127.0.0.1:" + server.getAddress().getPort() + "/ok");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/chunked-big", ex -> {
            ex.getResponseHeaders().add("Content-Type", "image/png");
            ex.sendResponseHeaders(200, 0);
            try (OutputStream os = ex.getResponseBody()) {
                byte[] big = new byte[70 * 1024];
                os.write(big);
            }
        });
        server.createContext("/stall", ex -> {
            ex.getResponseHeaders().add("Content-Type", "image/png");
            ex.sendResponseHeaders(200, 1024);
            OutputStream os = ex.getResponseBody();
            os.write(new byte[] {(byte) 0x89, 'P', 'N', 'G'});
            os.flush();
            try {
                releaseStall.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            ex.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            ProxyHttpSupport.UpstreamFetcher fetcher = ProxyHttpSupport.defaultHttpFetcher();

            // 302 redirect is NOT followed
            ProxyHttpSupport.UpstreamResult redirect = fetcher.fetch(
                    URI.create("http://127.0.0.1:" + port + "/redirect"),
                    Map.of(),
                    ProxyHttpSupport.MAX_SMALL_MEDIA_BYTES);
            assertEquals(302, redirect.status());

            // Chunked > 64 KiB body is aborted mid-stream
            assertThrows(ProxyHttpSupport.BodyTooLargeException.class, () -> fetcher.fetch(
                    URI.create("http://127.0.0.1:" + port + "/chunked-big"),
                    Map.of(),
                    ProxyHttpSupport.MAX_SMALL_MEDIA_BYTES));

            // Stalled response body times out within total deadline (~3s)
            assertThrows(IOException.class, () -> fetcher.fetch(
                    URI.create("http://127.0.0.1:" + port + "/stall"),
                    Map.of(),
                    ProxyHttpSupport.MAX_SMALL_MEDIA_BYTES));
        } finally {
            releaseStall.countDown();
            server.stop(0);
        }
    }

    private static byte[] validPngBytes(int w, int h) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, 0xFF112233);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
