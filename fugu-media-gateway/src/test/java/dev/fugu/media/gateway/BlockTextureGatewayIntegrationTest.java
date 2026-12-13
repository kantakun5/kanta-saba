package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.codec.Sha256;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BlockTextureGatewayIntegrationTest {
    private static final String SECRET = "test-block-gateway-secret-0123456789";
    private static final String DEPLOYMENT = "deploy-block-it";
    private static final String OWNER = "11111111-2222-3333-4444-555555555555";
    private static final String OTHER = "66666666-7777-8888-9999-aaaaaaaaaaaa";

    @TempDir java.nio.file.Path tmp;

    private HttpClient client() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    private MediaGatewayMain.ServerConfig config() {
        return MediaGatewayMain.ServerConfig.defaults(
                        0,
                        SECRET,
                        DEPLOYMENT,
                        tmp.resolve("assets"),
                        tmp.resolve("packs"),
                        tmp.resolve("jukebox"))
                .withBlocksRoot(tmp.resolve("blocks"));
    }

    static byte[] validPng(int height, int seed) throws Exception {
        int width = 6 * height;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int v = (seed * 37 + x * 11 + y * 5) & 0xFF;
                image.setRGB(x, y, 0xFF000000 | (v << 16) | ((255 - v) << 8) | ((v * 5) & 0xFF));
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    static String sha(byte[] bytes) {
        return Sha256.hex(Sha256.digest(bytes));
    }

    private long nowSec() {
        return System.currentTimeMillis() / 1000L;
    }

    private String worldToken(String subject, String hash) {
        return BlockTextureReadToken.issueWorld(SECRET, DEPLOYMENT, subject, hash, nowSec() + 300);
    }

    private String draftToken(String subject, String draftId, String hash) {
        return BlockTextureReadToken.issueDraft(
                SECRET, DEPLOYMENT, subject, draftId, hash, nowSec() + 300);
    }

    private HttpResponse<byte[]> putWorld(String base, String hash, byte[] body, String secret)
            throws Exception {
        HttpRequest.Builder b =
                HttpRequest.newBuilder(URI.create(base + "/v1/blocks/textures/world/" + hash))
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
                        .header("Content-Type", "image/png");
        if (secret != null) {
            b.header("X-Fugu-Media-Secret", secret);
        }
        return client().send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> putDraft(
            String base, String draftId, String hash, byte[] body, String secret, String owner)
            throws Exception {
        HttpRequest.Builder b =
                HttpRequest.newBuilder(
                                URI.create(base + "/v1/blocks/textures/draft/" + draftId + "/" + hash))
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
                        .header("Content-Type", "image/png");
        if (secret != null) {
            b.header("X-Fugu-Media-Secret", secret);
        }
        if (owner != null) {
            b.header("X-Fugu-Owner-Uuid", owner);
        }
        return client().send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> get(
            String base, String path, String token, String ifNoneMatch) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).GET();
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        if (ifNoneMatch != null) {
            b.header("If-None-Match", ifNoneMatch);
        }
        return client().send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> head(
            String base, String path, String token, String ifNoneMatch) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).HEAD();
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        if (ifNoneMatch != null) {
            b.header("If-None-Match", ifNoneMatch);
        }
        return client().send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static String codeOf(HttpResponse<byte[]> rsp) {
        return new String(rsp.body(), StandardCharsets.UTF_8);
    }

    @Test
    void worldPutGetHeadIfNoneMatchAndAuthorizeFirst() throws Exception {
        byte[] png = validPng(16, 1);
        String hash = sha(png);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(config())) {
            String base = server.baseUrl();

            // PUT requires the control secret.
            assertEquals(401, putWorld(base, hash, png, null).statusCode());
            assertEquals(401, putWorld(base, hash, png, "wrong-secret").statusCode());
            var put = putWorld(base, hash, png, SECRET);
            assertEquals(200, put.statusCode(), codeOf(put));

            String token = worldToken(OWNER, hash);
            var got = get(base, "/v1/blocks/textures/world/" + hash, token, null);
            assertEquals(200, got.statusCode());
            assertArrayEquals(png, got.body());
            assertEquals("image/png", got.headers().firstValue("Content-Type").orElse(""));
            assertEquals(
                    "private, max-age=300, must-revalidate",
                    got.headers().firstValue("Cache-Control").orElse(""));
            assertEquals("\"" + hash + "\"", got.headers().firstValue("ETag").orElse(""));
            assertEquals(
                    "nosniff", got.headers().firstValue("X-Content-Type-Options").orElse(""));

            var headRsp = head(base, "/v1/blocks/textures/world/" + hash, token, null);
            assertEquals(200, headRsp.statusCode());
            assertEquals(0, headRsp.body().length);

            var notModified =
                    get(base, "/v1/blocks/textures/world/" + hash, token, "\"" + hash + "\"");
            assertEquals(304, notModified.statusCode());
            assertEquals(0, notModified.body().length);

            // Authorize-first: the bytes are in the LRU after PUT/GET, but a missing, forged or
            // expired token must never yield 304 (or 200) even with a matching If-None-Match.
            var noToken = get(base, "/v1/blocks/textures/world/" + hash, null, "\"" + hash + "\"");
            assertEquals(401, noToken.statusCode());
            var forged =
                    get(
                            base,
                            "/v1/blocks/textures/world/" + hash,
                            token.substring(0, token.length() - 2) + "AA",
                            "\"" + hash + "\"");
            assertEquals(401, forged.statusCode());
            String expired =
                    BlockTextureReadToken.issueWorld(
                            SECRET, DEPLOYMENT, OWNER, hash, nowSec() - 10);
            var expiredRsp =
                    get(base, "/v1/blocks/textures/world/" + hash, expired, "\"" + hash + "\"");
            assertEquals(401, expiredRsp.statusCode());

            // World-scope token presented on a draft URL is a binding (403) failure, and a
            // valid token for a different sha is likewise refused before existence checks.
            var scopeMisuse =
                    get(base, "/v1/blocks/textures/draft/draft-001/" + hash, token, null);
            assertEquals(403, scopeMisuse.statusCode());
            String otherHashToken = worldToken(OWNER, sha(validPng(16, 99)));
            var targetMismatch =
                    get(base, "/v1/blocks/textures/world/" + hash, otherHashToken, null);
            assertEquals(403, targetMismatch.statusCode());

            // Missing world texture with a correctly bound token is a plain 404.
            String missingHash = sha(validPng(16, 123));
            var missing =
                    get(
                            base,
                            "/v1/blocks/textures/world/" + missingHash,
                            worldToken(OWNER, missingHash),
                            null);
            assertEquals(404, missing.statusCode());
        }
    }

    @Test
    void draftLifecycleUniformForbiddenOwnerExpiryAndDelete() throws Exception {
        byte[] png = validPng(16, 2);
        String hash = sha(png);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(config())) {
            String base = server.baseUrl();

            // Draft PUT needs secret + owner header.
            assertEquals(401, putDraft(base, "draft-001", hash, png, null, OWNER).statusCode());
            assertEquals(
                    400, putDraft(base, "draft-001", hash, png, SECRET, null).statusCode());
            assertEquals(
                    400, putDraft(base, "draft-001", hash, png, SECRET, "not-a-uuid").statusCode());
            // Two X-Fugu-Owner-Uuid headers are ambiguous and must be rejected as invalid.
            HttpRequest duplicateOwner =
                    HttpRequest.newBuilder(
                                    URI.create(
                                            base + "/v1/blocks/textures/draft/draft-001/" + hash))
                            .PUT(HttpRequest.BodyPublishers.ofByteArray(png))
                            .header("Content-Type", "image/png")
                            .header("X-Fugu-Media-Secret", SECRET)
                            .header("X-Fugu-Owner-Uuid", OWNER)
                            .header("X-Fugu-Owner-Uuid", OWNER)
                            .build();
            var duplicateOwnerRsp =
                    client().send(duplicateOwner, HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(400, duplicateOwnerRsp.statusCode());
            assertTrue(
                    codeOf(duplicateOwnerRsp).contains("INVALID_UUID"),
                    codeOf(duplicateOwnerRsp));
            var put = putDraft(base, "draft-001", hash, png, SECRET, OWNER);
            assertEquals(200, put.statusCode(), codeOf(put));

            String ownerToken = draftToken(OWNER, "draft-001", hash);
            var got = get(base, "/v1/blocks/textures/draft/draft-001/" + hash, ownerToken, null);
            assertEquals(200, got.statusCode());
            assertArrayEquals(png, got.body());
            assertEquals(
                    "private, no-store", got.headers().firstValue("Cache-Control").orElse(""));
            assertEquals(
                    "nosniff", got.headers().firstValue("X-Content-Type-Options").orElse(""));
            assertTrue(got.headers().firstValue("ETag").isEmpty());

            var headRsp =
                    head(base, "/v1/blocks/textures/draft/draft-001/" + hash, ownerToken, null);
            assertEquals(200, headRsp.statusCode());
            assertEquals(0, headRsp.body().length);
            // Drafts ignore If-None-Match entirely (no 304 exists for drafts).
            var conditional =
                    get(
                            base,
                            "/v1/blocks/textures/draft/draft-001/" + hash,
                            ownerToken,
                            "\"" + hash + "\"");
            assertEquals(200, conditional.statusCode());

            // Non-owner sees one uniform 403 whether the draft exists, is missing, or the
            // revision is absent: identical status and identical JSON body.
            String otherToken = draftToken(OTHER, "draft-001", hash);
            var otherExisting =
                    get(base, "/v1/blocks/textures/draft/draft-001/" + hash, otherToken, null);
            assertEquals(403, otherExisting.statusCode());
            String ghostToken = draftToken(OTHER, "draft-ghost", hash);
            var otherMissing =
                    get(base, "/v1/blocks/textures/draft/draft-ghost/" + hash, ghostToken, null);
            assertEquals(403, otherMissing.statusCode());
            String absentHash = sha(validPng(16, 77));
            String otherAbsentRevToken = draftToken(OTHER, "draft-001", absentHash);
            var otherAbsent =
                    get(
                            base,
                            "/v1/blocks/textures/draft/draft-001/" + absentHash,
                            otherAbsentRevToken,
                            null);
            assertEquals(403, otherAbsent.statusCode());
            assertArrayEquals(otherExisting.body(), otherMissing.body());
            assertArrayEquals(otherMissing.body(), otherAbsent.body());
            assertEquals("{\"ok\":false,\"code\":\"FORBIDDEN\"}", codeOf(otherExisting));

            // Owner with a bound token for an absent revision gets 404 (after ownership check).
            String ownerAbsentToken = draftToken(OWNER, "draft-001", absentHash);
            var ownerMissing =
                    get(base, "/v1/blocks/textures/draft/draft-001/" + absentHash, ownerAbsentToken, null);
            assertEquals(404, ownerMissing.statusCode());

            // Expire the draft on disk (meta rewrite): owner -> 410, non-owner still uniform 403.
            java.nio.file.Path meta =
                    tmp.resolve("blocks").resolve("draft").resolve("draft-001").resolve("meta.properties");
            String metaText = java.nio.file.Files.readString(meta);
            java.nio.file.Files.writeString(
                    meta, metaText.replaceAll("expiresEpochSec=\\d+", "expiresEpochSec=1"));
            var ownerExpired =
                    get(base, "/v1/blocks/textures/draft/draft-001/" + hash, ownerToken, null);
            assertEquals(410, ownerExpired.statusCode());
            var otherExpired =
                    get(base, "/v1/blocks/textures/draft/draft-001/" + hash, otherToken, null);
            assertEquals(403, otherExpired.statusCode());
            assertArrayEquals(otherExpired.body(), otherMissing.body());

            // DELETE requires the secret; after deletion the owner also sees uniform 403-ish
            // behavior for a now-missing draft... token is bound to draftId, draft gone -> 403.
            HttpRequest noSecretDelete =
                    HttpRequest.newBuilder(
                                    URI.create(base + "/v1/blocks/textures/draft/draft-001"))
                            .DELETE()
                            .build();
            assertEquals(401, client().send(noSecretDelete, HttpResponse.BodyHandlers.ofByteArray()).statusCode());
            HttpRequest delete =
                    HttpRequest.newBuilder(
                                    URI.create(base + "/v1/blocks/textures/draft/draft-001"))
                            .DELETE()
                            .header("X-Fugu-Media-Secret", SECRET)
                            .build();
            assertEquals(200, client().send(delete, HttpResponse.BodyHandlers.ofByteArray()).statusCode());
            var afterDelete =
                    get(base, "/v1/blocks/textures/draft/draft-001/" + hash, ownerToken, null);
            assertEquals(403, afterDelete.statusCode());
        }
    }

    @Test
    void queryTokenIsForbiddenAndPutValidatesPng() throws Exception {
        byte[] png = validPng(16, 3);
        String hash = sha(png);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(config())) {
            String base = server.baseUrl();
            assertEquals(200, putWorld(base, hash, png, SECRET).statusCode());
            String token = worldToken(OWNER, hash);

            var queryToken =
                    get(base, "/v1/blocks/textures/world/" + hash + "?token=" + token, token, null);
            assertEquals(401, queryToken.statusCode());
            assertTrue(codeOf(queryToken).contains("QUERY_TOKEN_FORBIDDEN"), codeOf(queryToken));

            var upperQuery =
                    get(base, "/v1/blocks/textures/world/" + hash + "?TOKEN=abc", token, null);
            assertEquals(401, upperQuery.statusCode());

            // A hash-mismatched PUT body is refused even with the control secret.
            byte[] other = validPng(16, 4);
            var mismatch = putWorld(base, hash, other, SECRET);
            assertEquals(422, mismatch.statusCode());
            assertTrue(codeOf(mismatch).contains("PNG_HASH_MISMATCH"), codeOf(mismatch));
        }
    }

    @Test
    void readConcurrencyLimitsReturn429AndReleaseSlots() throws Exception {
        byte[] png = validPng(16, 5);
        String hash = sha(png);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(config())) {
            String base = server.baseUrl();
            assertEquals(200, putWorld(base, hash, png, SECRET).statusCode());
            BlockTextureHandler handler = server.blockTextureHandler();

            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch entered8 = new CountDownLatch(1);
            // Hold every read inside the handler (slot acquired) until released.
            handler.setBeforeServeHook(
                    () -> {
                        try {
                            if (handler.activeSubjectReads(OWNER) >= 8) {
                                entered8.countDown();
                            }
                            release.await(15, TimeUnit.SECONDS);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        }
                    });
            try {
                String token = worldToken(OWNER, hash);
                ExecutorService pool = Executors.newFixedThreadPool(12);
                List<Future<HttpResponse<byte[]>>> futures = new ArrayList<>();
                HttpClient shared = client();
                for (int i = 0; i < 8; i++) {
                    futures.add(
                            pool.submit(
                                    () -> {
                                        HttpRequest req =
                                                HttpRequest.newBuilder(
                                                                URI.create(
                                                                        base
                                                                                + "/v1/blocks/textures/world/"
                                                                                + hash))
                                                        .GET()
                                                        .header("Authorization", "Bearer " + token)
                                                        .build();
                                        return shared.send(
                                                req, HttpResponse.BodyHandlers.ofByteArray());
                                    }));
                }
                assertTrue(entered8.await(10, TimeUnit.SECONDS), "reads did not enter handler");
                assertEquals(8, handler.activeSubjectReads(OWNER));

                // 9th concurrent read for the same subject exceeds the per-subject cap of 8.
                var ninth =
                        get(base, "/v1/blocks/textures/world/" + hash, token, null);
                assertEquals(429, ninth.statusCode());
                assertTrue(codeOf(ninth).contains("READ_CONCURRENCY_LIMIT"), codeOf(ninth));

                release.countDown();
                for (Future<HttpResponse<byte[]>> f : futures) {
                    assertEquals(200, f.get(15, TimeUnit.SECONDS).statusCode());
                }
                pool.shutdownNow();
            } finally {
                release.countDown();
                handler.setBeforeServeHook(null);
            }
            // Slots were released exactly once: a fresh read succeeds immediately.
            var after = get(base, "/v1/blocks/textures/world/" + hash, worldToken(OWNER, hash), null);
            assertEquals(200, after.statusCode());
            assertEquals(0, handler.activeGlobalReads());
            assertEquals(0, handler.activeSubjectReads(OWNER));
        }
    }

    @Test
    void globalReadLimitReturns429AndReleases() throws Exception {
        byte[] png = validPng(16, 6);
        String hash = sha(png);
        BlockTextureStore store = new BlockTextureStore(tmp.resolve("blocks-global"));
        store.putWorld(hash, png);
        // Standalone server with a tiny global cap (2) to exercise the global gate without
        // needing 65 concurrent HTTP reads; the per-subject cap stays at the contract value.
        BlockTextureHandler handler =
                new BlockTextureHandler(
                        store,
                        BlockTextureReadToken.deriveKey(SECRET),
                        SECRET,
                        DEPLOYMENT,
                        2,
                        8,
                        () -> System.currentTimeMillis() / 1000L);
        com.sun.net.httpserver.HttpServer http =
                com.sun.net.httpserver.HttpServer.create(
                        new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/v1/blocks/textures/", handler);
        ExecutorService httpPool = Executors.newCachedThreadPool();
        http.setExecutor(httpPool);
        http.start();
        try {
            String base = "http://127.0.0.1:" + http.getAddress().getPort();
            String[] subjects = {
                "11111111-2222-3333-4444-555555555555",
                "66666666-7777-8888-9999-aaaaaaaaaaaa",
                "22222222-3333-4444-5555-666666666666"
            };
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch entered2 = new CountDownLatch(1);
            handler.setBeforeServeHook(
                    () -> {
                        try {
                            if (handler.activeGlobalReads() >= 2) {
                                entered2.countDown();
                            }
                            release.await(15, TimeUnit.SECONDS);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        }
                    });
            ExecutorService pool = Executors.newFixedThreadPool(4);
            List<Future<HttpResponse<byte[]>>> futures = new ArrayList<>();
            HttpClient shared = client();
            try {
                for (int i = 0; i < 2; i++) {
                    String token = worldToken(subjects[i], hash);
                    futures.add(
                            pool.submit(
                                    () -> {
                                        HttpRequest req =
                                                HttpRequest.newBuilder(
                                                                URI.create(
                                                                        base
                                                                                + "/v1/blocks/textures/world/"
                                                                                + hash))
                                                        .GET()
                                                        .header("Authorization", "Bearer " + token)
                                                        .build();
                                        return shared.send(
                                                req, HttpResponse.BodyHandlers.ofByteArray());
                                    }));
                }
                assertTrue(entered2.await(10, TimeUnit.SECONDS), "reads did not enter handler");
                var third =
                        get(
                                base,
                                "/v1/blocks/textures/world/" + hash,
                                worldToken(subjects[2], hash),
                                null);
                assertEquals(429, third.statusCode());
                assertTrue(codeOf(third).contains("READ_CONCURRENCY_LIMIT"), codeOf(third));
                release.countDown();
                for (Future<HttpResponse<byte[]>> f : futures) {
                    assertEquals(200, f.get(15, TimeUnit.SECONDS).statusCode());
                }
            } finally {
                release.countDown();
                handler.setBeforeServeHook(null);
                pool.shutdownNow();
            }
            assertEquals(0, handler.activeGlobalReads());
        } finally {
            http.stop(0);
            httpPool.shutdownNow();
        }
    }

    @Test
    void realServerSixtyFourthReadHoldsAnd65thReturns429Immediately() throws Exception {
        // Pool headroom regression (P1): the block-texture executor must have more threads
        // than the global read cap so the 65th read reaches tryAcquireReadSlot and fails fast
        // with 429 instead of queueing behind the 64 running reads.
        assertTrue(
                MediaGatewayMain.BLOCK_TEXTURE_THREADS
                        > CustomBlockContract.GATEWAY_MAX_CONCURRENT_READS_GLOBAL);
        int globalCap = CustomBlockContract.GATEWAY_MAX_CONCURRENT_READS_GLOBAL;

        byte[] png = validPng(16, 7);
        String hash = sha(png);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(config())) {
            String base = server.baseUrl();
            assertEquals(200, putWorld(base, hash, png, SECRET).statusCode());
            BlockTextureHandler handler = server.blockTextureHandler();

            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch enteredCap = new CountDownLatch(1);
            handler.setBeforeServeHook(
                    () -> {
                        try {
                            if (handler.activeGlobalReads() >= globalCap) {
                                enteredCap.countDown();
                            }
                            release.await(20, TimeUnit.SECONDS);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        }
                    });
            ExecutorService pool = Executors.newFixedThreadPool(globalCap + 8);
            HttpClient shared = client();
            List<Future<HttpResponse<byte[]>>> futures = new ArrayList<>();
            try {
                for (int i = 0; i < globalCap; i++) {
                    // Distinct subjects so only the global gate (not the per-subject cap) binds.
                    String subject = UUID.randomUUID().toString();
                    String token = worldToken(subject, hash);
                    futures.add(
                            pool.submit(
                                    () -> {
                                        HttpRequest req =
                                                HttpRequest.newBuilder(
                                                                URI.create(
                                                                        base
                                                                                + "/v1/blocks/textures/world/"
                                                                                + hash))
                                                        .GET()
                                                        .header("Authorization", "Bearer " + token)
                                                        .build();
                                        return shared.send(
                                                req, HttpResponse.BodyHandlers.ofByteArray());
                                    }));
                }
                assertTrue(enteredCap.await(15, TimeUnit.SECONDS), "64 reads did not enter");
                assertEquals(globalCap, handler.activeGlobalReads());

                // 65th read: a fresh subject, so it passes the per-subject gate on a spare
                // pool thread and must be rejected by the global gate right away.
                String sixtyFifthToken = worldToken(UUID.randomUUID().toString(), hash);
                var sixtyFifth =
                        get(base, "/v1/blocks/textures/world/" + hash, sixtyFifthToken, null);
                assertEquals(429, sixtyFifth.statusCode());
                assertTrue(
                        codeOf(sixtyFifth).contains("READ_CONCURRENCY_LIMIT"),
                        codeOf(sixtyFifth));

                release.countDown();
                for (Future<HttpResponse<byte[]>> f : futures) {
                    assertEquals(200, f.get(20, TimeUnit.SECONDS).statusCode());
                }
            } finally {
                release.countDown();
                handler.setBeforeServeHook(null);
                pool.shutdownNow();
            }
            assertEquals(0, handler.activeGlobalReads());
            var after =
                    get(
                            base,
                            "/v1/blocks/textures/world/" + hash,
                            worldToken(OWNER, hash),
                            null);
            assertEquals(200, after.statusCode());
        }
    }
}
