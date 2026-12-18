package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import javax.imageio.ImageIO;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JukeboxGatewayTest {
    private static final String SECRET = "test-jukebox-master-secret-0123456789";
    private static final String DEPLOYMENT = "deploy-jukebox-test";
    private static final String HASH_A =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String HASH_B =
            "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210";
    private static final String HASH_EMPTY =
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String HASH_LARGE =
            "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final String HASH_FLAC =
            "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc";
    private static final String SUB_1 = "11111111-2222-3333-4444-555555555555";
    private static final String SUB_2 = "66666666-7777-8888-9999-aaaaaaaaaaaa";

    @TempDir Path tmp;

    private HttpClient newClient() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    private MediaGatewayMain.ServerConfig config(Path jukeboxRoot) {
        MediaGatewayMain.ServerConfig base =
                MediaGatewayMain.ServerConfig.defaults(
                        0, SECRET, DEPLOYMENT, tmp.resolve("assets"), tmp.resolve("packs"), null);
        // B-221 §3.6: a non-null jukebox root must be built atomically with a split port;
        // defaults(..., root) alone now fails with JUKEBOX_SPLIT_PORT_REQUIRED.
        return jukeboxRoot == null ? base : base.withSplitJukebox(jukeboxRoot, 0);
    }

    private static byte[] deterministicBytes(int len) {
        byte[] data = new byte[len];
        for (int i = 0; i < len; i++) {
            data[i] = (byte) ((i * 31 + 17) & 0xFF);
        }
        return data;
    }

    private static byte[] slice(byte[] src, int fromInclusive, int toInclusive) {
        int len = toInclusive - fromInclusive + 1;
        byte[] out = new byte[len];
        System.arraycopy(src, fromInclusive, out, 0, len);
        return out;
    }

    private static void assertSecurityHeaders(HttpResponse<?> rsp) {
        assertEquals("private, no-store", rsp.headers().firstValue("Cache-Control").orElse(""));
        assertEquals("no-store", rsp.headers().firstValue("CDN-Cache-Control").orElse(""));
        assertEquals(
                "no-store", rsp.headers().firstValue("Cloudflare-CDN-Cache-Control").orElse(""));
        assertEquals("nosniff", rsp.headers().firstValue("X-Content-Type-Options").orElse(""));
    }

    @Test
    void tokenUnitTestsCoverKeySeparationAndClaims() {
        long now = 1_700_000_000L;
        String valid =
                JukeboxReadToken.issue(
                        SECRET, DEPLOYMENT, SUB_1, HASH_A, JukeboxReadToken.KIND_AUDIO, now + 60);
        JukeboxReadToken.Result ok =
                JukeboxReadToken.verify(
                        SECRET, valid, DEPLOYMENT, HASH_A, JukeboxReadToken.KIND_AUDIO, now);
        assertTrue(ok.ok());
        assertEquals(SUB_1, ok.claims().orElseThrow().subject());
        assertEquals(HASH_A, ok.claims().orElseThrow().hash());
        assertEquals(JukeboxReadToken.KIND_AUDIO, ok.claims().orElseThrow().kind());

        // Boundary exp == now succeeds, exp == now - 1 fails.
        String exactExp =
                JukeboxReadToken.issue(
                        SECRET, DEPLOYMENT, SUB_1, HASH_A, JukeboxReadToken.KIND_AUDIO, now);
        assertTrue(
                JukeboxReadToken.verify(
                                SECRET,
                                exactExp,
                                DEPLOYMENT,
                                HASH_A,
                                JukeboxReadToken.KIND_AUDIO,
                                now)
                        .ok());
        assertEquals(
                "expired",
                JukeboxReadToken.verify(
                                SECRET,
                                exactExp,
                                DEPLOYMENT,
                                HASH_A,
                                JukeboxReadToken.KIND_AUDIO,
                                now + 1)
                        .error()
                        .orElseThrow());

        // Key separation: payload signed with raw masterSecret instead of derivedKey MUST fail.
        String rawPayload =
                "{\"sub\":\""
                        + SUB_1
                        + "\",\"aud\":\"jukebox-read\",\"dep\":\""
                        + DEPLOYMENT
                        + "\",\"hash\":\""
                        + HASH_A
                        + "\",\"kind\":\"audio\",\"exp\":"
                        + (now + 60)
                        + ",\"jti\":\""
                        + UUID.randomUUID()
                        + "\"}";
        String rawKeySigned =
                JukeboxReadToken.signRawPayload(
                        SECRET.getBytes(StandardCharsets.UTF_8), rawPayload);
        assertEquals(
                "bad_signature",
                JukeboxReadToken.verify(
                                SECRET,
                                rawKeySigned,
                                DEPLOYMENT,
                                HASH_A,
                                JukeboxReadToken.KIND_AUDIO,
                                now)
                        .error()
                        .orElseThrow());

        // Non-canonical sub rejected even with valid derived-key signature.
        byte[] derived = JukeboxReadToken.deriveKey(SECRET);
        for (String badSub : List.of("not-a-uuid", "1-2-3-4-5", SUB_2.toUpperCase(), "")) {
            String badSubPayload =
                    "{\"sub\":\""
                            + badSub
                            + "\",\"aud\":\"jukebox-read\",\"dep\":\""
                            + DEPLOYMENT
                            + "\",\"hash\":\""
                            + HASH_A
                            + "\",\"kind\":\"audio\",\"exp\":"
                            + (now + 60)
                            + ",\"jti\":\""
                            + UUID.randomUUID()
                            + "\"}";
            String tok = JukeboxReadToken.signRawPayload(derived, badSubPayload);
            assertEquals(
                    "bad_sub",
                    JukeboxReadToken.verify(
                                    derived,
                                    tok,
                                    DEPLOYMENT,
                                    HASH_A,
                                    JukeboxReadToken.KIND_AUDIO,
                                    now)
                            .error()
                            .orElseThrow());
        }

        // Duplicate JSON keys rejected.
        String dupKeyPayload =
                "{\"sub\":\""
                        + SUB_1
                        + "\",\"sub\":\""
                        + SUB_2
                        + "\",\"aud\":\"jukebox-read\",\"dep\":\""
                        + DEPLOYMENT
                        + "\",\"hash\":\""
                        + HASH_A
                        + "\",\"kind\":\"audio\",\"exp\":"
                        + (now + 60)
                        + ",\"jti\":\""
                        + UUID.randomUUID()
                        + "\"}";
        String dupTok = JukeboxReadToken.signRawPayload(derived, dupKeyPayload);
        assertEquals(
                "malformed_json",
                JukeboxReadToken.verify(
                                derived,
                                dupTok,
                                DEPLOYMENT,
                                HASH_A,
                                JukeboxReadToken.KIND_AUDIO,
                                now)
                        .error()
                        .orElseThrow());
    }

    @Test
    void rangeParserHandlesAllValidAndInvalidEdgeCases() {
        String etag = "\"" + HASH_A + "\"";

        // bytes=0-10
        HttpRangeParser.Result r1 = HttpRangeParser.parse(List.of("bytes=0-10"), null, etag, 100);
        assertEquals(HttpRangeParser.Kind.PARTIAL, r1.kind());
        assertEquals(0L, r1.range().start());
        assertEquals(10L, r1.range().end());
        assertEquals(11L, r1.range().contentLength());
        assertEquals("bytes 0-10/100", r1.range().contentRangeHeader());

        // bytes=10-
        HttpRangeParser.Result r2 = HttpRangeParser.parse(List.of("bytes=10-"), null, etag, 100);
        assertEquals(HttpRangeParser.Kind.PARTIAL, r2.kind());
        assertEquals(10L, r2.range().start());
        assertEquals(99L, r2.range().end());
        assertEquals(90L, r2.range().contentLength());

        // bytes=-16
        HttpRangeParser.Result r3 = HttpRangeParser.parse(List.of("bytes=-16"), null, etag, 100);
        assertEquals(HttpRangeParser.Kind.PARTIAL, r3.kind());
        assertEquals(84L, r3.range().start());
        assertEquals(99L, r3.range().end());
        assertEquals(16L, r3.range().contentLength());

        // bytes=-0 -> 416
        HttpRangeParser.Result r4 = HttpRangeParser.parse(List.of("bytes=-0"), null, etag, 100);
        assertEquals(HttpRangeParser.Kind.RANGE_NOT_SATISFIABLE, r4.kind());
        assertEquals("bytes */100", r4.contentRangeHeader());

        // start >= fileSize -> 416
        HttpRangeParser.Result r5 = HttpRangeParser.parse(List.of("bytes=100-"), null, etag, 100);
        assertEquals(HttpRangeParser.Kind.RANGE_NOT_SATISFIABLE, r5.kind());
        assertEquals("bytes */100", r5.contentRangeHeader());

        // start > end -> 416
        HttpRangeParser.Result r6 = HttpRangeParser.parse(List.of("bytes=20-10"), null, etag, 100);
        assertEquals(HttpRangeParser.Kind.RANGE_NOT_SATISFIABLE, r6.kind());
        assertEquals("bytes */100", r6.contentRangeHeader());

        // empty file -> 416
        HttpRangeParser.Result r7 = HttpRangeParser.parse(List.of("bytes=0-0"), null, etag, 0);
        assertEquals(HttpRangeParser.Kind.RANGE_NOT_SATISFIABLE, r7.kind());
        assertEquals("bytes */0", r7.contentRangeHeader());
        HttpRangeParser.Result r7b = HttpRangeParser.parse(null, null, etag, 0);
        assertEquals(HttpRangeParser.Kind.RANGE_NOT_SATISFIABLE, r7b.kind());
        assertEquals("bytes */0", r7b.contentRangeHeader());

        // multi-range comma list & multiple Range headers -> 400
        assertEquals(
                HttpRangeParser.Kind.BAD_REQUEST,
                HttpRangeParser.parse(List.of("bytes=0-5,10-15"), null, etag, 100).kind());
        assertEquals(
                HttpRangeParser.Kind.BAD_REQUEST,
                HttpRangeParser.parse(List.of("bytes=0-5", "bytes=10-15"), null, etag, 100).kind());

        // negative / non-numeric / overflowing longs -> 400
        for (String bad :
                List.of(
                        "items=0-10",
                        "bytes=",
                        "bytes=-",
                        "bytes=-5-10",
                        "bytes=0--5",
                        "bytes=abc-def",
                        "bytes=+0-5",
                        "bytes=99999999999999999999999999-",
                        "bytes=0-99999999999999999999999999",
                        "bytes=-99999999999999999999999999")) {
            assertEquals(
                    HttpRangeParser.Kind.BAD_REQUEST,
                    HttpRangeParser.parse(List.of(bad), null, etag, 100).kind(),
                    "expected BAD_REQUEST for " + bad);
        }

        // > 2 MiB clamp
        long threeMiB = 3L * 1024L * 1024L;
        long twoMiB = 2L * 1024L * 1024L;
        HttpRangeParser.Result noRangeLarge = HttpRangeParser.parse(null, null, etag, threeMiB);
        assertEquals(HttpRangeParser.Kind.PARTIAL, noRangeLarge.kind());
        assertEquals(0L, noRangeLarge.range().start());
        assertEquals(twoMiB - 1L, noRangeLarge.range().end());
        assertEquals(twoMiB, noRangeLarge.range().contentLength());

        // If-Range mismatch -> 412 (including weak ETag)
        assertEquals(
                HttpRangeParser.Kind.PRECONDITION_FAILED,
                HttpRangeParser.parse(List.of("bytes=0-10"), List.of("\"wrong\""), etag, 100)
                        .kind());
        assertEquals(
                HttpRangeParser.Kind.PRECONDITION_FAILED,
                HttpRangeParser.parse(List.of("bytes=0-10"), List.of("W/" + etag), etag, 100)
                        .kind());
        assertEquals(
                HttpRangeParser.Kind.PARTIAL,
                HttpRangeParser.parse(List.of("bytes=0-10"), List.of(etag), etag, 100).kind());
    }

    @Test
    void jukeboxDisabledByDefaultReportsHealthAndReturns404() throws Exception {
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(config(null))) {
            assertFalse(server.jukeboxEnabled());
            assertEquals(8, server.controlExecutor().getMaximumPoolSize());
            assertEquals(128, server.controlExecutor().getQueue().remainingCapacity());
            assertEquals(24, server.streamExecutor().getMaximumPoolSize());
            assertEquals(64, server.streamExecutor().getQueue().remainingCapacity());
            assertEquals(24, server.jukeboxStreamExecutor().getMaximumPoolSize());
            assertEquals(64, server.jukeboxStreamExecutor().getQueue().remainingCapacity());

            HttpClient client = newClient();
            HttpResponse<String> health =
                    client.send(
                            HttpRequest.newBuilder(URI.create(server.baseUrl() + "/health"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(200, health.statusCode());
            assertTrue(health.body().contains("\"jukebox\":false"));
            assertTrue(health.body().contains("\"jukeboxMode\":\"disabled\""));
            assertEquals(-1, server.jukeboxPort());
            assertNull(server.jukeboxBaseUrl());
            assertEquals("disabled", server.jukeboxMode());

            String tok =
                    JukeboxReadToken.issue(
                            SECRET,
                            DEPLOYMENT,
                            SUB_1,
                            HASH_A,
                            JukeboxReadToken.KIND_AUDIO,
                            Instant.now().getEpochSecond() + 300);
            HttpResponse<String> jb =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.baseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + tok)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(404, jb.statusCode());
            assertTrue(jb.body().contains("JUKEBOX_PATH_ISOLATED"));
        }
    }

    @Test
    void headerOnlyAuthRejectsQueryTokenAndInvalidClaims() throws Exception {
        Path jbRoot = tmp.resolve("jukebox");
        Files.createDirectories(jbRoot.resolve("audio"));
        Files.createDirectories(jbRoot.resolve("covers"));
        byte[] audioBytes = deterministicBytes(1024);
        byte[] flacBytes = deterministicBytes(512);
        byte[] coverBytes = InspectService.tinyPng();
        Files.write(jbRoot.resolve("audio").resolve(HASH_A + ".ogg"), audioBytes);
        Files.write(jbRoot.resolve("audio").resolve(HASH_FLAC + ".flac"), flacBytes);
        Files.write(jbRoot.resolve("covers").resolve(HASH_A + ".png"), coverBytes);

        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(config(jbRoot))) {
            HttpClient client = newClient();
            long now = Instant.now().getEpochSecond();

            // /health reports jukebox:true
            HttpResponse<String> health =
                    client.send(
                            HttpRequest.newBuilder(URI.create(server.baseUrl() + "/health"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(200, health.statusCode());
            assertTrue(health.body().contains("\"jukebox\":true"));
            assertTrue(health.body().contains("\"jukeboxMode\":\"split-loopback\""));
            assertTrue(server.jukeboxEnabled());
            assertTrue(server.jukeboxPort() > 0);
            assertNotNull(server.jukeboxBaseUrl());
            // The main listener must never serve jukebox media in split mode.
            HttpResponse<String> mainIsolated =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.baseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(404, mainIsolated.statusCode());
            assertTrue(mainIsolated.body().contains("JUKEBOX_PATH_ISOLATED"));

            String audioToken =
                    JukeboxReadToken.issue(
                            SECRET, DEPLOYMENT, SUB_1, HASH_A, JukeboxReadToken.KIND_AUDIO, now + 300);
            String flacToken =
                    JukeboxReadToken.issue(
                            SECRET,
                            DEPLOYMENT,
                            SUB_1,
                            HASH_FLAC,
                            JukeboxReadToken.KIND_AUDIO,
                            now + 300);
            String coverToken =
                    JukeboxReadToken.issue(
                            SECRET, DEPLOYMENT, SUB_1, HASH_A, JukeboxReadToken.KIND_COVER, now + 300);

            // Valid audio (.ogg)
            HttpResponse<byte[]> okAudio =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + audioToken)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, okAudio.statusCode());
            assertArrayEquals(audioBytes, okAudio.body());
            assertEquals("audio/ogg", okAudio.headers().firstValue("Content-Type").orElse(""));
            assertEquals("bytes", okAudio.headers().firstValue("Accept-Ranges").orElse(""));
            assertEquals("\"" + HASH_A + "\"", okAudio.headers().firstValue("ETag").orElse(""));
            assertSecurityHeaders(okAudio);

            // Valid audio (.flac fallback)
            HttpResponse<byte[]> okFlac =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_FLAC))
                                    .header("Authorization", "Bearer " + flacToken)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, okFlac.statusCode());
            assertArrayEquals(flacBytes, okFlac.body());
            assertEquals("audio/flac", okFlac.headers().firstValue("Content-Type").orElse(""));
            assertSecurityHeaders(okFlac);

            // Valid cover (.png)
            HttpResponse<byte[]> okCover =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/cover/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + coverToken)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, okCover.statusCode());
            assertArrayEquals(coverBytes, okCover.body());
            assertEquals("image/png", okCover.headers().firstValue("Content-Type").orElse(""));
            assertSecurityHeaders(okCover);

            // ?token=... rejected 401 QUERY_TOKEN_FORBIDDEN (alone and even with Bearer header)
            HttpResponse<String> qTokOnly =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A
                                                            + "?token="
                                                            + audioToken))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, qTokOnly.statusCode());
            assertTrue(qTokOnly.body().contains("QUERY_TOKEN_FORBIDDEN"));
            assertSecurityHeaders(qTokOnly);

            HttpResponse<String> qTokWithHeader =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A
                                                            + "?foo=1&token="
                                                            + audioToken))
                                    .header("Authorization", "Bearer " + audioToken)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, qTokWithHeader.statusCode());
            assertTrue(qTokWithHeader.body().contains("QUERY_TOKEN_FORBIDDEN"));

            // Missing Authorization header -> 401
            HttpResponse<String> noAuth =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, noAuth.statusCode());

            // Audio token used on cover -> 401
            HttpResponse<String> wrongKind =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/cover/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + audioToken)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, wrongKind.statusCode());

            // Wrong hash -> 401
            String hashBToken =
                    JukeboxReadToken.issue(
                            SECRET, DEPLOYMENT, SUB_1, HASH_B, JukeboxReadToken.KIND_AUDIO, now + 300);
            HttpResponse<String> wrongHash =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + hashBToken)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, wrongHash.statusCode());

            // Wrong deployment -> 401
            String wrongDepToken =
                    JukeboxReadToken.issue(
                            SECRET,
                            "other-deployment",
                            SUB_1,
                            HASH_A,
                            JukeboxReadToken.KIND_AUDIO,
                            now + 300);
            HttpResponse<String> wrongDep =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + wrongDepToken)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, wrongDep.statusCode());

            // Expired token -> 401
            String expiredToken =
                    JukeboxReadToken.issue(
                            SECRET, DEPLOYMENT, SUB_1, HASH_A, JukeboxReadToken.KIND_AUDIO, now - 5);
            HttpResponse<String> expired =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + expiredToken)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, expired.statusCode());

            // Tampered token -> 401
            StringBuilder tampered = new StringBuilder(audioToken);
            int sigIdx = audioToken.indexOf('.') + 1;
            tampered.setCharAt(sigIdx, tampered.charAt(sigIdx) == 'a' ? 'b' : 'a');
            HttpResponse<String> tamperedRsp =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + tampered)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, tamperedRsp.statusCode());

            // Malformed sub inside signed token -> 401
            String badSubToken =
                    JukeboxReadToken.signRawPayload(
                            JukeboxReadToken.deriveKey(SECRET),
                            "{\"sub\":\"player-not-uuid\",\"aud\":\"jukebox-read\",\"dep\":\""
                                    + DEPLOYMENT
                                    + "\",\"hash\":\""
                                    + HASH_A
                                    + "\",\"kind\":\"audio\",\"exp\":"
                                    + (now + 300)
                                    + ",\"jti\":\""
                                    + UUID.randomUUID()
                                    + "\"}");
            HttpResponse<String> badSubRsp =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + badSubToken)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, badSubRsp.statusCode());

            // Upload token from TokenService (wrong key & audience) -> 401
            TokenService uploadTokens = new TokenService(SECRET, DEPLOYMENT, 300);
            String uploadToken = uploadTokens.issue(SUB_1, "media-upload");
            HttpResponse<String> uploadTokRsp =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + uploadToken)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, uploadTokRsp.statusCode());

            // POST -> 405
            HttpResponse<String> postRsp =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + audioToken)
                                    .POST(HttpRequest.BodyPublishers.noBody())
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(405, postRsp.statusCode());
            assertEquals("GET, HEAD", postRsp.headers().firstValue("Allow").orElse(""));
        }
    }

    @Test
    void httpRangeLargeFileClampIfRangeAndHeadBehavior() throws Exception {
        Path jbRoot = tmp.resolve("jukebox-range");
        Files.createDirectories(jbRoot.resolve("audio"));
        byte[] small = deterministicBytes(256);
        byte[] large = deterministicBytes(3 * 1024 * 1024);
        Files.write(jbRoot.resolve("audio").resolve(HASH_A + ".ogg"), small);
        Files.write(jbRoot.resolve("audio").resolve(HASH_EMPTY + ".ogg"), new byte[0]);
        Files.write(jbRoot.resolve("audio").resolve(HASH_LARGE + ".ogg"), large);

        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(config(jbRoot))) {
            HttpClient client = newClient();
            long exp = Instant.now().getEpochSecond() + 300;
            String tokSmall =
                    JukeboxReadToken.issue(
                            SECRET, DEPLOYMENT, SUB_1, HASH_A, JukeboxReadToken.KIND_AUDIO, exp);
            String tokEmpty =
                    JukeboxReadToken.issue(
                            SECRET, DEPLOYMENT, SUB_1, HASH_EMPTY, JukeboxReadToken.KIND_AUDIO, exp);
            String tokLarge =
                    JukeboxReadToken.issue(
                            SECRET, DEPLOYMENT, SUB_1, HASH_LARGE, JukeboxReadToken.KIND_AUDIO, exp);

            // bytes=0-10
            HttpResponse<byte[]> r010 =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + tokSmall)
                                    .header("Range", "bytes=0-10")
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(206, r010.statusCode());
            assertEquals("bytes 0-10/256", r010.headers().firstValue("Content-Range").orElse(""));
            assertEquals("11", r010.headers().firstValue("Content-Length").orElse(""));
            assertArrayEquals(slice(small, 0, 10), r010.body());
            assertSecurityHeaders(r010);

            // bytes=10-
            HttpResponse<byte[]> r10Open =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + tokSmall)
                                    .header("Range", "bytes=10-")
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(206, r10Open.statusCode());
            assertEquals(
                    "bytes 10-255/256", r10Open.headers().firstValue("Content-Range").orElse(""));
            assertArrayEquals(slice(small, 10, 255), r10Open.body());

            // bytes=-16
            HttpResponse<byte[]> rSuffix =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + tokSmall)
                                    .header("Range", "bytes=-16")
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(206, rSuffix.statusCode());
            assertEquals(
                    "bytes 240-255/256", rSuffix.headers().firstValue("Content-Range").orElse(""));
            assertArrayEquals(slice(small, 240, 255), rSuffix.body());

            // bytes=-0 -> 416
            HttpResponse<String> rZero =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + tokSmall)
                                    .header("Range", "bytes=-0")
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(416, rZero.statusCode());
            assertEquals("bytes */256", rZero.headers().firstValue("Content-Range").orElse(""));

            // bytes=999999- -> 416
            HttpResponse<String> rOob =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + tokSmall)
                                    .header("Range", "bytes=999999-")
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(416, rOob.statusCode());
            assertEquals("bytes */256", rOob.headers().firstValue("Content-Range").orElse(""));

            // multi-range bytes=0-5,10-15 -> 400
            HttpResponse<String> rMulti =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + tokSmall)
                                    .header("Range", "bytes=0-5,10-15")
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(400, rMulti.statusCode());

            // Empty file -> 416 with bytes */0
            HttpResponse<String> rEmpty =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_EMPTY))
                                    .header("Authorization", "Bearer " + tokEmpty)
                                    .header("Range", "bytes=0-10")
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(416, rEmpty.statusCode());
            assertEquals("bytes */0", rEmpty.headers().firstValue("Content-Range").orElse(""));

            // > 2 MiB file clamped to exact 2 MiB with and without Range header
            int twoMiB = 2 * 1024 * 1024;
            HttpResponse<byte[]> largeNoRange =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_LARGE))
                                    .header("Authorization", "Bearer " + tokLarge)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(206, largeNoRange.statusCode());
            assertEquals(
                    "bytes 0-" + (twoMiB - 1) + "/" + large.length,
                    largeNoRange.headers().firstValue("Content-Range").orElse(""));
            assertEquals(
                    Integer.toString(twoMiB),
                    largeNoRange.headers().firstValue("Content-Length").orElse(""));
            assertArrayEquals(slice(large, 0, twoMiB - 1), largeNoRange.body());

            HttpResponse<byte[]> largeTail =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_LARGE))
                                    .header("Authorization", "Bearer " + tokLarge)
                                    .header("Range", "bytes=" + twoMiB + "-")
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(206, largeTail.statusCode());
            assertEquals(
                    "bytes " + twoMiB + "-" + (large.length - 1) + "/" + large.length,
                    largeTail.headers().firstValue("Content-Range").orElse(""));
            assertArrayEquals(slice(large, twoMiB, large.length - 1), largeTail.body());

            // If-Range mismatch -> 412 (no unbounded 200 fallback)
            HttpResponse<String> ifRangeBad =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + tokSmall)
                                    .header("Range", "bytes=0-10")
                                    .header("If-Range", "\"" + HASH_B + "\"")
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(412, ifRangeBad.statusCode());
            assertSecurityHeaders(ifRangeBad);

            // If-Range matching ETag -> 206
            HttpResponse<byte[]> ifRangeOk =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + tokSmall)
                                    .header("Range", "bytes=0-10")
                                    .header("If-Range", "\"" + HASH_A + "\"")
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(206, ifRangeOk.statusCode());
            assertArrayEquals(slice(small, 0, 10), ifRangeOk.body());

            // HEAD returns headers and 0-byte empty body
            HttpResponse<byte[]> headRsp =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + tokSmall)
                                    .method("HEAD", HttpRequest.BodyPublishers.noBody())
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, headRsp.statusCode());
            assertEquals(0, headRsp.body().length);
            assertEquals("256", headRsp.headers().firstValue("Content-Length").orElse(""));
            assertEquals("audio/ogg", headRsp.headers().firstValue("Content-Type").orElse(""));
            assertEquals("bytes", headRsp.headers().firstValue("Accept-Ranges").orElse(""));
            assertEquals("\"" + HASH_A + "\"", headRsp.headers().firstValue("ETag").orElse(""));
            assertSecurityHeaders(headRsp);

            // HEAD with Range returns 206, exact Content-Range/Content-Length, and 0-byte body
            HttpResponse<byte[]> headRange =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + tokSmall)
                                    .header("Range", "bytes=0-10")
                                    .method("HEAD", HttpRequest.BodyPublishers.noBody())
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(206, headRange.statusCode());
            assertEquals(0, headRange.body().length);
            assertEquals(
                    "bytes 0-10/256", headRange.headers().firstValue("Content-Range").orElse(""));
            assertEquals("11", headRange.headers().firstValue("Content-Length").orElse(""));
            assertSecurityHeaders(headRange);

            // Cover with Range returns 206 with image/png and exact PNG magic slice
            Files.createDirectories(jbRoot.resolve("covers"));
            byte[] png = InspectService.tinyPng();
            Files.write(jbRoot.resolve("covers").resolve(HASH_A + ".png"), png);
            String tokCover =
                    JukeboxReadToken.issue(
                            SECRET, DEPLOYMENT, SUB_1, HASH_A, JukeboxReadToken.KIND_COVER, exp);
            HttpResponse<byte[]> coverRange =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/cover/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + tokCover)
                                    .header("Range", "bytes=0-7")
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(206, coverRange.statusCode());
            assertEquals("image/png", coverRange.headers().firstValue("Content-Type").orElse(""));
            assertEquals(
                    "bytes 0-7/" + png.length,
                    coverRange.headers().firstValue("Content-Range").orElse(""));
            assertArrayEquals(slice(png, 0, 7), coverRange.body());
            assertSecurityHeaders(coverRange);
        }
    }

    @Test
    void pathTraversalAndSymlinkOrNonRegularFileRejected() throws Exception {
        Path jbRoot = tmp.resolve("jukebox-sec");
        Path audioDir = jbRoot.resolve("audio");
        Files.createDirectories(audioDir);
        Path outside = tmp.resolve("outside-secret.ogg");
        Files.writeString(outside, "SECRET_OUTSIDE_DATA", StandardCharsets.UTF_8);

        // Non-regular target (directory named <hash>.ogg) must be rejected 403
        Files.createDirectories(audioDir.resolve(HASH_B + ".ogg"));

        // Try symlink creation; if OS lacks symlink privilege, also verify NTFS junction or unit policy
        Path linkPath = audioDir.resolve(HASH_A + ".ogg");
        boolean symlinkCreated = false;
        try {
            Files.createSymbolicLink(linkPath, outside);
            symlinkCreated = true;
        } catch (IOException | UnsupportedOperationException ignored) {
            // Windows without SeCreateSymbolicLinkPrivilege falls through to junction test below.
        }

        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(config(jbRoot))) {
            HttpClient client = newClient();
            long exp = Instant.now().getEpochSecond() + 300;
            String tokA =
                    JukeboxReadToken.issue(
                            SECRET, DEPLOYMENT, SUB_1, HASH_A, JukeboxReadToken.KIND_AUDIO, exp);
            String tokB =
                    JukeboxReadToken.issue(
                            SECRET, DEPLOYMENT, SUB_1, HASH_B, JukeboxReadToken.KIND_AUDIO, exp);

            // Path traversal via raw HTTP socket (avoids URI client normalization)
            for (String rawTarget :
                    List.of(
                            "/v1/jukebox/audio/..%2f..%2foutside-secret.ogg",
                            "/v1/jukebox/audio/../outside-secret.ogg",
                            "/v1/jukebox/audio/not-64-hex",
                            "/v1/jukebox/audio/" + HASH_A.toUpperCase())) {
                int status = sendRawGetStatus(server.jukeboxPort(), rawTarget, tokA);
                assertEquals(400, status, "expected 400 for " + rawTarget);
            }

            // Directory disguised as <hash>.ogg -> 403
            HttpResponse<String> dirAsFile =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_B))
                                    .header("Authorization", "Bearer " + tokB)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(403, dirAsFile.statusCode());

            if (symlinkCreated) {
                HttpResponse<String> symRsp =
                        client.send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        server.jukeboxBaseUrl()
                                                                + "/v1/jukebox/audio/"
                                                                + HASH_A))
                                        .header("Authorization", "Bearer " + tokA)
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                assertEquals(403, symRsp.statusCode());
                assertTrue(symRsp.body().contains("SYMLINK_REJECTED"));
            }

            // Direct policy test on escaped fileName
            JukeboxMediaHandler.OpenOutcome escaped =
                    JukeboxMediaHandler.openSafeRegularFile(
                            jbRoot, "audio", "../outside-secret.ogg", "audio/ogg");
            assertEquals(403, escaped.status());
        }

        // On Windows, also verify NTFS directory junction escape (works without admin rights).
        if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
            Path junctionRoot = tmp.resolve("jukebox-junction");
            Path outsideDir = tmp.resolve("outside-dir");
            Files.createDirectories(junctionRoot);
            Files.createDirectories(outsideDir);
            Files.writeString(
                    outsideDir.resolve(HASH_A + ".ogg"), "OUTSIDE", StandardCharsets.UTF_8);
            Path junctionAudio = junctionRoot.resolve("audio");
            Process p =
                    new ProcessBuilder(
                                    "cmd",
                                    "/c",
                                    "mklink",
                                    "/J",
                                    junctionAudio.toAbsolutePath().toString(),
                                    outsideDir.toAbsolutePath().toString())
                            .redirectErrorStream(true)
                            .start();
            int exit = p.waitFor();
            if (exit == 0) {
                JukeboxMediaHandler.OpenOutcome junctionOutcome =
                        JukeboxMediaHandler.openMediaFile(
                                junctionRoot, JukeboxReadToken.KIND_AUDIO, HASH_A);
                assertEquals(403, junctionOutcome.status());
            }
        }
    }

    @Test
    void fairPerSubjectRateAndConcurrencyLimitsIsolateSubjects() throws Exception {
        Path jbRoot = tmp.resolve("jukebox-fair");
        Files.createDirectories(jbRoot.resolve("audio"));
        Files.write(jbRoot.resolve("audio").resolve(HASH_A + ".ogg"), deterministicBytes(128));

        AtomicLong nowSec = new AtomicLong(1_700_000_000L);
        AtomicLong nowMs = new AtomicLong(1_700_000_000_000L);
        JukeboxMediaHandler customHandler =
                new JukeboxMediaHandler(
                        jbRoot,
                        JukeboxReadToken.deriveKey(SECRET),
                        DEPLOYMENT,
                        3,
                        10_000L,
                        2,
                        4,
                        HttpRangeParser.DEFAULT_MAX_CHUNK_BYTES,
                        nowSec::get,
                        nowMs::get);
        try (MediaGatewayMain.RunningServer server =
                MediaGatewayMain.startServer(config(jbRoot), customHandler)) {
            HttpClient client = newClient();
            String tok1 =
                    JukeboxReadToken.issue(
                            SECRET,
                            DEPLOYMENT,
                            SUB_1,
                            HASH_A,
                            JukeboxReadToken.KIND_AUDIO,
                            nowSec.get() + 300);
            String tok2 =
                    JukeboxReadToken.issue(
                            SECRET,
                            DEPLOYMENT,
                            SUB_2,
                            HASH_A,
                            JukeboxReadToken.KIND_AUDIO,
                            nowSec.get() + 300);

            // Subject 1 exhausts its 3 req/10s bucket -> 4th returns 429 + Retry-After: 1
            for (int i = 0; i < 3; i++) {
                HttpResponse<byte[]> ok =
                        client.send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        server.jukeboxBaseUrl()
                                                                + "/v1/jukebox/audio/"
                                                                + HASH_A))
                                        .header("Authorization", "Bearer " + tok1)
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, ok.statusCode());
            }
            HttpResponse<String> limited =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + tok1)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(429, limited.statusCode());
            assertEquals("1", limited.headers().firstValue("Retry-After").orElse(""));

            // Subject 2 is completely unaffected by Subject 1's rate limit!
            HttpResponse<byte[]> sub2Ok =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_A))
                                    .header("Authorization", "Bearer " + tok2)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, sub2Ok.statusCode());

            // Advance window and test per-subject active concurrency cap (2)
            nowMs.addAndGet(11_000L);
            CountDownLatch twoEntered = new CountDownLatch(2);
            CountDownLatch release = new CountDownLatch(1);
            customHandler.setBeforeStreamHook(
                    () -> {
                        twoEntered.countDown();
                        try {
                            release.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        }
                    });
            ExecutorService callers = Executors.newFixedThreadPool(4);
            try {
                Future<HttpResponse<byte[]>> f1 =
                        callers.submit(
                                () ->
                                        client.send(
                                                HttpRequest.newBuilder(
                                                                URI.create(
                                                                        server.jukeboxBaseUrl()
                                                                                + "/v1/jukebox/audio/"
                                                                                + HASH_A))
                                                        .header("Authorization", "Bearer " + tok1)
                                                        .GET()
                                                        .build(),
                                                HttpResponse.BodyHandlers.ofByteArray()));
                Future<HttpResponse<byte[]>> f2 =
                        callers.submit(
                                () ->
                                        client.send(
                                                HttpRequest.newBuilder(
                                                                URI.create(
                                                                        server.jukeboxBaseUrl()
                                                                                + "/v1/jukebox/audio/"
                                                                                + HASH_A))
                                                        .header("Authorization", "Bearer " + tok1)
                                                        .GET()
                                                        .build(),
                                                HttpResponse.BodyHandlers.ofByteArray()));
                assertTrue(twoEntered.await(5, TimeUnit.SECONDS));

                // Subject 1's 3rd concurrent stream hits per-subject active limit -> 429
                HttpResponse<String> sub1Busy =
                        client.send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        server.jukeboxBaseUrl()
                                                                + "/v1/jukebox/audio/"
                                                                + HASH_A))
                                        .header("Authorization", "Bearer " + tok1)
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                assertEquals(429, sub1Busy.statusCode());
                assertEquals("1", sub1Busy.headers().firstValue("Retry-After").orElse(""));
                assertTrue(sub1Busy.body().contains("SUBJECT_BUSY"));

                release.countDown();
                assertEquals(200, f1.get(5, TimeUnit.SECONDS).statusCode());
                assertEquals(200, f2.get(5, TimeUnit.SECONDS).statusCode());
            } finally {
                release.countDown();
                callers.shutdownNow();
            }
            assertEquals(0, customHandler.activeGlobalStreams());
            assertEquals(0, customHandler.activeSubjectStreams(SUB_1));
        }
    }

    @Test
    void executorSeparationKeepsHealthAndTokenFastAndReturns503OnStreamOverflow() throws Exception {
        Path jbRoot = tmp.resolve("jukebox-exec");
        Files.createDirectories(jbRoot.resolve("audio"));
        Files.write(jbRoot.resolve("audio").resolve(HASH_A + ".ogg"), deterministicBytes(256));

        // Small stream pool (2 threads, queue 2 => capacity 4) with normal control pool (8, 128)
        // so saturating streamExecutor is fast and deterministic.
        MediaGatewayMain.ServerConfig smallStream =
                config(jbRoot).withPoolSizes(8, 128, 2, 2);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(smallStream)) {
            CountDownLatch workersBusy = new CountDownLatch(2);
            CountDownLatch releaseStreams = new CountDownLatch(1);
            server.jukeboxHandler()
                    .setBeforeStreamHook(
                            () -> {
                                workersBusy.countDown();
                                try {
                                    releaseStreams.await(10, TimeUnit.SECONDS);
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                }
                            });

            HttpClient client = newClient();
            long exp = Instant.now().getEpochSecond() + 300;
            // Use distinct subjects so per-subject active cap (3) does not interfere with pool saturation.
            List<String> tokens = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                tokens.add(
                        JukeboxReadToken.issue(
                                SECRET,
                                DEPLOYMENT,
                                UUID.randomUUID().toString(),
                                HASH_A,
                                JukeboxReadToken.KIND_AUDIO,
                                exp));
            }

            ExecutorService callers = Executors.newFixedThreadPool(8);
            List<Future<HttpResponse<String>>> inFlight = new ArrayList<>();
            try {
                // Saturate both worker threads first.
                for (int i = 0; i < 2; i++) {
                    String tok = tokens.get(i);
                    inFlight.add(
                            callers.submit(
                                    () ->
                                            client.send(
                                                    HttpRequest.newBuilder(
                                                                    URI.create(
                                                                            server.jukeboxBaseUrl()
                                                                                    + "/v1/jukebox/audio/"
                                                                                    + HASH_A))
                                                            .header("Authorization", "Bearer " + tok)
                                                            .GET()
                                                            .build(),
                                                    HttpResponse.BodyHandlers.ofString())));
                }
                assertTrue(workersBusy.await(5, TimeUnit.SECONDS));

                // Fill the 2-slot streamExecutor queue.
                for (int i = 2; i < 4; i++) {
                    String tok = tokens.get(i);
                    inFlight.add(
                            callers.submit(
                                    () ->
                                            client.send(
                                                    HttpRequest.newBuilder(
                                                                    URI.create(
                                                                            server.jukeboxBaseUrl()
                                                                                    + "/v1/jukebox/audio/"
                                                                                    + HASH_A))
                                                            .header("Authorization", "Bearer " + tok)
                                                            .GET()
                                                            .build(),
                                                    HttpResponse.BodyHandlers.ofString())));
                }
                // Wait until the dedicated bounded Jukebox stream queue is full.
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (server.jukeboxStreamExecutor().getQueue().size() < 2
                        && System.nanoTime() < deadline) {
                    Thread.sleep(10);
                }
                assertEquals(2, server.jukeboxStreamExecutor().getQueue().size());
                // Pack/upload streamExecutor stays completely untouched by Jukebox saturation.
                assertEquals(0, server.streamExecutor().getActiveCount());
                assertEquals(0, server.streamExecutor().getQueue().size());

                // Next streaming request MUST immediately get 503 OVERLOADED + Retry-After: 2!
                HttpResponse<String> overflow =
                        client.send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        server.jukeboxBaseUrl()
                                                                + "/v1/jukebox/audio/"
                                                                + HASH_A))
                                        .header("Authorization", "Bearer " + tokens.get(4))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                assertEquals(503, overflow.statusCode());
                assertEquals("2", overflow.headers().firstValue("Retry-After").orElse(""));
                assertTrue(overflow.body().contains("OVERLOADED"));

                // Meanwhile /health MUST still respond 200 within 500ms!
                long healthStart = System.nanoTime();
                HttpResponse<String> health =
                        client.send(
                                HttpRequest.newBuilder(URI.create(server.baseUrl() + "/health"))
                                        .timeout(Duration.ofMillis(500))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                long healthElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - healthStart);
                assertEquals(200, health.statusCode());
                assertTrue(
                        healthElapsedMs < 500,
                        "/health took too long under stream saturation: " + healthElapsedMs + "ms");

                // And /v1/token MUST also respond 200 within 500ms!
                long tokStart = System.nanoTime();
                HttpResponse<String> minted =
                        client.send(
                                HttpRequest.newBuilder(URI.create(server.baseUrl() + "/v1/token"))
                                        .timeout(Duration.ofMillis(500))
                                        .header("X-Fugu-Media-Secret", SECRET)
                                        .POST(
                                                HttpRequest.BodyPublishers.ofString(
                                                        "{\"sub\":\"" + SUB_1 + "\"}"))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                long tokElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - tokStart);
                assertEquals(200, minted.statusCode());
                assertTrue(minted.body().contains("\"ok\":true"));
                assertTrue(
                        tokElapsedMs < 500,
                        "/v1/token took too long under stream saturation: " + tokElapsedMs + "ms");

                // Release blocked streams; queued requests finish cleanly.
                releaseStreams.countDown();
                AtomicInteger okCount = new AtomicInteger();
                for (Future<HttpResponse<String>> f : inFlight) {
                    if (f.get(5, TimeUnit.SECONDS).statusCode() == 200) {
                        okCount.incrementAndGet();
                    }
                }
                assertEquals(4, okCount.get());
                assertEquals(0, server.jukeboxHandler().activeGlobalStreams());
            } finally {
                releaseStreams.countDown();
                callers.shutdownNow();
            }
        }
    }

    @Test
    void globalActiveStreamLimitAndAbruptDisconnectReleasePermitsCleanly() throws Exception {
        Path jbRoot = tmp.resolve("jukebox-global");
        Files.createDirectories(jbRoot.resolve("audio"));
        byte[] large = deterministicBytes(2 * 1024 * 1024);
        Files.write(jbRoot.resolve("audio").resolve(HASH_LARGE + ".ogg"), large);

        AtomicLong nowSec = new AtomicLong(1_700_000_000L);
        AtomicLong nowMs = new AtomicLong(1_700_000_000_000L);
        JukeboxMediaHandler customHandler =
                new JukeboxMediaHandler(
                        jbRoot,
                        JukeboxReadToken.deriveKey(SECRET),
                        DEPLOYMENT,
                        60,
                        10_000L,
                        3,
                        2,
                        HttpRangeParser.DEFAULT_MAX_CHUNK_BYTES,
                        nowSec::get,
                        nowMs::get);
        try (MediaGatewayMain.RunningServer server =
                MediaGatewayMain.startServer(config(jbRoot), customHandler)) {
            HttpClient client = newClient();
            String tok1 =
                    JukeboxReadToken.issue(
                            SECRET,
                            DEPLOYMENT,
                            SUB_1,
                            HASH_LARGE,
                            JukeboxReadToken.KIND_AUDIO,
                            nowSec.get() + 300);
            String tok2 =
                    JukeboxReadToken.issue(
                            SECRET,
                            DEPLOYMENT,
                            SUB_2,
                            HASH_LARGE,
                            JukeboxReadToken.KIND_AUDIO,
                            nowSec.get() + 300);
            String tok3 =
                    JukeboxReadToken.issue(
                            SECRET,
                            DEPLOYMENT,
                            UUID.randomUUID().toString(),
                            HASH_LARGE,
                            JukeboxReadToken.KIND_AUDIO,
                            nowSec.get() + 300);

            CountDownLatch twoActive = new CountDownLatch(2);
            CountDownLatch release = new CountDownLatch(1);
            customHandler.setBeforeStreamHook(
                    () -> {
                        twoActive.countDown();
                        try {
                            release.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        }
                    });
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<HttpResponse<byte[]>> f1 =
                        pool.submit(
                                () ->
                                        client.send(
                                                HttpRequest.newBuilder(
                                                                URI.create(
                                                                        server.jukeboxBaseUrl()
                                                                                + "/v1/jukebox/audio/"
                                                                                + HASH_LARGE))
                                                        .header("Authorization", "Bearer " + tok1)
                                                        .header("Range", "bytes=0-15")
                                                        .GET()
                                                        .build(),
                                                HttpResponse.BodyHandlers.ofByteArray()));
                Future<HttpResponse<byte[]>> f2 =
                        pool.submit(
                                () ->
                                        client.send(
                                                HttpRequest.newBuilder(
                                                                URI.create(
                                                                        server.jukeboxBaseUrl()
                                                                                + "/v1/jukebox/audio/"
                                                                                + HASH_LARGE))
                                                        .header("Authorization", "Bearer " + tok2)
                                                        .header("Range", "bytes=0-15")
                                                        .GET()
                                                        .build(),
                                                HttpResponse.BodyHandlers.ofByteArray()));
                assertTrue(twoActive.await(5, TimeUnit.SECONDS));

                // Third subject hits global active stream cap (2) -> 429 GLOBAL_BUSY
                HttpResponse<String> globalBusy =
                        client.send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        server.jukeboxBaseUrl()
                                                                + "/v1/jukebox/audio/"
                                                                + HASH_LARGE))
                                        .header("Authorization", "Bearer " + tok3)
                                        .header("Range", "bytes=0-15")
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                assertEquals(429, globalBusy.statusCode());
                assertEquals("1", globalBusy.headers().firstValue("Retry-After").orElse(""));
                assertTrue(globalBusy.body().contains("GLOBAL_BUSY"));

                release.countDown();
                assertEquals(206, f1.get(5, TimeUnit.SECONDS).statusCode());
                assertEquals(206, f2.get(5, TimeUnit.SECONDS).statusCode());
            } finally {
                release.countDown();
                pool.shutdownNow();
            }
            customHandler.setBeforeStreamHook(null);

            // Abrupt mid-stream client disconnect releases both global and subject permits
            try (Socket raw = new Socket("127.0.0.1", server.jukeboxPort())) {
                raw.setSoTimeout(3000);
                String req =
                        "GET /v1/jukebox/audio/"
                                + HASH_LARGE
                                + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                + server.jukeboxPort()
                                + "\r\nAuthorization: Bearer "
                                + tok1
                                + "\r\nConnection: close\r\n\r\n";
                raw.getOutputStream().write(req.getBytes(StandardCharsets.US_ASCII));
                raw.getOutputStream().flush();
                byte[] firstChunk = new byte[128];
                int n = raw.getInputStream().read(firstChunk);
                assertTrue(n > 0);
                // Close abruptly before reading the 2 MiB payload!
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while ((customHandler.activeGlobalStreams() != 0
                            || customHandler.activeSubjectStreams(SUB_1) != 0)
                    && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(0, customHandler.activeGlobalStreams());
            assertEquals(0, customHandler.activeSubjectStreams(SUB_1));
        }
    }

    @Test
    void existingMediaGatewayEndpointsRemainIntactAcrossSeparatedExecutors() throws Exception {
        Path packDir = tmp.resolve("packs-compat");
        Files.createDirectories(packDir);
        byte[] zipBytes = new byte[] {'P', 'K', 3, 4, 1, 2, 3, 4};
        Files.write(packDir.resolve("sample.zip"), zipBytes);

        MediaGatewayMain.ServerConfig cfg =
                MediaGatewayMain.ServerConfig.defaults(
                        0, SECRET, DEPLOYMENT, tmp.resolve("assets-compat"), packDir, null);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(cfg)) {
            HttpClient client = newClient();

            // 1. /v1/token (controlExecutor)
            HttpResponse<String> tokRsp =
                    client.send(
                            HttpRequest.newBuilder(URI.create(server.baseUrl() + "/v1/token"))
                                    .header("X-Fugu-Media-Secret", SECRET)
                                    .POST(
                                            HttpRequest.BodyPublishers.ofString(
                                                    "{\"sub\":\"" + SUB_1 + "\"}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(200, tokRsp.statusCode());
            String uploadToken = TokenService.extractString(tokRsp.body(), "token");

            // 2. /v1/token/validate (controlExecutor)
            HttpResponse<String> valRsp =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(server.baseUrl() + "/v1/token/validate"))
                                    .header("X-Fugu-Media-Secret", SECRET)
                                    .POST(
                                            HttpRequest.BodyPublishers.ofString(
                                                    "{\"token\":\"" + uploadToken + "\"}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(200, valRsp.statusCode());

            byte[] validPng = realPng();

            // 3. /v1/inspect (controlExecutor)
            HttpResponse<String> inspectRsp =
                    client.send(
                            HttpRequest.newBuilder(URI.create(server.baseUrl() + "/v1/inspect"))
                                    .header("X-Fugu-Media-Secret", SECRET)
                                    .header("Content-Type", "image/png")
                                    .POST(HttpRequest.BodyPublishers.ofByteArray(validPng))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(200, inspectRsp.statusCode());

            // 4. /v1/upload (streamExecutor)
            HttpResponse<String> uploadRsp =
                    client.send(
                            HttpRequest.newBuilder(URI.create(server.baseUrl() + "/v1/upload"))
                                    .header("Authorization", "Bearer " + uploadToken)
                                    .header("Content-Type", "image/png")
                                    .POST(HttpRequest.BodyPublishers.ofByteArray(validPng))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(200, uploadRsp.statusCode());
            String assetId = TokenService.extractString(uploadRsp.body(), "assetId");

            // 5. /v1/assets/{id}/meta (controlExecutor)
            HttpResponse<String> metaRsp =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.baseUrl()
                                                            + "/v1/assets/"
                                                            + assetId
                                                            + "/meta"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(200, metaRsp.statusCode());
            assertTrue(metaRsp.body().contains(assetId));

            // 6. /v1/assets/{id}/read-token (controlExecutor)
            HttpResponse<String> readTokRsp =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.baseUrl()
                                                            + "/v1/assets/"
                                                            + assetId
                                                            + "/read-token"))
                                    .header("X-Fugu-Media-Secret", SECRET)
                                    .POST(
                                            HttpRequest.BodyPublishers.ofString(
                                                    "{\"sub\":\"" + SUB_1 + "\"}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(200, readTokRsp.statusCode());
            String readToken = TokenService.extractString(readTokRsp.body(), "readToken");

            // 7. /v1/assets/{id}/bytes (streamExecutor)
            HttpResponse<byte[]> bytesRsp =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.baseUrl()
                                                            + "/v1/assets/"
                                                            + assetId
                                                            + "/bytes"))
                                    .header("Authorization", "Bearer " + readToken)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, bytesRsp.statusCode());
            assertEquals("image/png", bytesRsp.headers().firstValue("Content-Type").orElse(""));

            // 8. /packs/sample.zip (streamExecutor)
            HttpResponse<byte[]> packRsp =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(server.baseUrl() + "/packs/sample.zip"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, packRsp.statusCode());
            assertArrayEquals(zipBytes, packRsp.body());
        }
    }

    @Test
    void suffixRangeExceedingMaxChunkReturnsActualFileTailBytes() throws Exception {
        long threeMiB = 3L * 1024L * 1024L;
        long twoMiB = 2L * 1024L * 1024L;
        String etag = "\"" + HASH_LARGE + "\"";

        // Unit checks on HttpRangeParser (JB-35): suffix > maxChunkBytes clamps start, keeps end = fileSize - 1
        HttpRangeParser.Result suffix3m =
                HttpRangeParser.parse(List.of("bytes=-3000000"), null, etag, threeMiB);
        assertEquals(HttpRangeParser.Kind.PARTIAL, suffix3m.kind());
        assertEquals(threeMiB - twoMiB, suffix3m.range().start());
        assertEquals(threeMiB - 1L, suffix3m.range().end());
        assertEquals(twoMiB, suffix3m.range().contentLength());
        assertEquals(
                "bytes " + (threeMiB - twoMiB) + "-" + (threeMiB - 1L) + "/" + threeMiB,
                suffix3m.range().contentRangeHeader());

        // Suffix exceeding fileSize > maxChunkBytes still returns exact last 2 MiB
        HttpRangeParser.Result suffixOverflow =
                HttpRangeParser.parse(List.of("bytes=-5000000"), null, etag, threeMiB);
        assertEquals(HttpRangeParser.Kind.PARTIAL, suffixOverflow.kind());
        assertEquals(threeMiB - twoMiB, suffixOverflow.range().start());
        assertEquals(threeMiB - 1L, suffixOverflow.range().end());

        // Suffix near Long.MAX_VALUE does not overflow and returns exact tail
        HttpRangeParser.Result suffixMaxLong =
                HttpRangeParser.parse(
                        List.of("bytes=-" + Long.MAX_VALUE), null, etag, threeMiB);
        assertEquals(HttpRangeParser.Kind.PARTIAL, suffixMaxLong.kind());
        assertEquals(threeMiB - twoMiB, suffixMaxLong.range().start());
        assertEquals(threeMiB - 1L, suffixMaxLong.range().end());

        // Live HTTP check: Range: bytes=-3000000 on 3 MiB file returns exact tail bytes [fileSize - 2MiB, fileSize - 1]
        Path jbRoot = tmp.resolve("jukebox-suffix-tail");
        Files.createDirectories(jbRoot.resolve("audio"));
        byte[] large = deterministicBytes((int) threeMiB);
        Files.write(jbRoot.resolve("audio").resolve(HASH_LARGE + ".ogg"), large);

        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(config(jbRoot))) {
            HttpClient client = newClient();
            long exp = Instant.now().getEpochSecond() + 300;
            String tokLarge =
                    JukeboxReadToken.issue(
                            SECRET, DEPLOYMENT, SUB_1, HASH_LARGE, JukeboxReadToken.KIND_AUDIO, exp);
            HttpResponse<byte[]> rsp =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH_LARGE))
                                    .header("Authorization", "Bearer " + tokLarge)
                                    .header("Range", "bytes=-3000000")
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(206, rsp.statusCode());
            assertEquals(
                    "bytes " + (threeMiB - twoMiB) + "-" + (threeMiB - 1L) + "/" + threeMiB,
                    rsp.headers().firstValue("Content-Range").orElse(""));
            assertEquals(
                    Long.toString(twoMiB),
                    rsp.headers().firstValue("Content-Length").orElse(""));
            assertArrayEquals(
                    slice(large, (int) (threeMiB - twoMiB), (int) (threeMiB - 1L)), rsp.body());
        }
    }

    @Test
    void packEndpointRejectsSymlinksJunctionsAndNonRegularFilesAndValidatorChecksConsistency()
            throws Exception {
        Path packDir = tmp.resolve("packs-sec");
        Files.createDirectories(packDir);
        byte[] validZip = new byte[] {'P', 'K', 3, 4, 9, 8, 7, 6};
        Files.write(packDir.resolve("good.zip"), validZip);
        Files.createDirectories(packDir.resolve("dirpack.zip"));

        Path outsideZip = tmp.resolve("outside-secret-pack.zip");
        Files.writeString(outsideZip, "SECRET_OUTSIDE_PACK", StandardCharsets.UTF_8);
        Path symlinkZip = packDir.resolve("escape.zip");
        boolean symlinkCreated = false;
        try {
            Files.createSymbolicLink(symlinkZip, outsideZip);
            symlinkCreated = true;
        } catch (IOException | UnsupportedOperationException ignored) {
            // Windows without SeCreateSymbolicLinkPrivilege falls through to junction + unit checks.
        }

        MediaGatewayMain.ServerConfig cfg =
                MediaGatewayMain.ServerConfig.defaults(
                        0, SECRET, DEPLOYMENT, tmp.resolve("assets-sec"), packDir, null);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(cfg)) {
            HttpClient client = newClient();

            // Valid regular .zip succeeds
            HttpResponse<byte[]> ok =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(server.baseUrl() + "/packs/good.zip"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, ok.statusCode());
            assertArrayEquals(validZip, ok.body());

            // Directory named *.zip -> 404
            HttpResponse<String> dirRsp =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(server.baseUrl() + "/packs/dirpack.zip"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(404, dirRsp.statusCode());

            // Symlink .zip pointing outside packs/ -> 404 (never leaks outside bytes)
            if (symlinkCreated) {
                HttpResponse<String> symRsp =
                        client.send(
                                HttpRequest.newBuilder(
                                                URI.create(server.baseUrl() + "/packs/escape.zip"))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                assertEquals(404, symRsp.statusCode());
                assertFalse(symRsp.body().contains("SECRET_OUTSIDE_PACK"));
            }
        }

        // On Windows, verify NTFS directory junction as packs root is rejected with 404 (no admin needed).
        if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
            Path outsidePackDir = tmp.resolve("outside-pack-dir");
            Files.createDirectories(outsidePackDir);
            Files.writeString(
                    outsidePackDir.resolve("escaped.zip"),
                    "SECRET_JUNCTION_PACK",
                    StandardCharsets.UTF_8);
            Path junctionPackRoot = tmp.resolve("packs-junction");
            Process p =
                    new ProcessBuilder(
                                    "cmd",
                                    "/c",
                                    "mklink",
                                    "/J",
                                    junctionPackRoot.toAbsolutePath().toString(),
                                    outsidePackDir.toAbsolutePath().toString())
                            .redirectErrorStream(true)
                            .start();
            if (p.waitFor() == 0) {
                assertEquals(
                        403,
                        MediaGatewayMain.openSafePackFile(junctionPackRoot, "escaped.zip")
                                .status());
                MediaGatewayMain.ServerConfig juncCfg =
                        MediaGatewayMain.ServerConfig.defaults(
                                0,
                                SECRET,
                                DEPLOYMENT,
                                tmp.resolve("assets-junc"),
                                junctionPackRoot,
                                null);
                try (MediaGatewayMain.RunningServer juncServer =
                        MediaGatewayMain.startServer(juncCfg)) {
                    HttpResponse<String> rsp =
                            newClient()
                                    .send(
                                            HttpRequest.newBuilder(
                                                            URI.create(
                                                                    juncServer.baseUrl()
                                                                            + "/packs/escaped.zip"))
                                                    .GET()
                                                    .build(),
                                            HttpResponse.BodyHandlers.ofString());
                    assertEquals(404, rsp.statusCode());
                    assertFalse(rsp.body().contains("SECRET_JUNCTION_PACK"));
                }
            }
        }

        // Unit tests for symlink / junction / TOCTOU opened-handle attribute validator (JB-34)
        FileTime t1 = FileTime.fromMillis(1_700_000_000_000L);
        FileTime t2 = FileTime.fromMillis(1_700_000_005_000L);
        BasicFileAttributes reg1 = fakeAttrs(true, false, false, false, 128L, t1, t1, "inode-1");
        BasicFileAttributes reg1Copy = fakeAttrs(true, false, false, false, 128L, t1, t1, "inode-1");
        BasicFileAttributes reg2Inode = fakeAttrs(true, false, false, false, 128L, t1, t1, "inode-2");
        BasicFileAttributes regNullKey = fakeAttrs(true, false, false, false, 128L, t1, t1, null);
        BasicFileAttributes regDiffMtime =
                fakeAttrs(true, false, false, false, 128L, t2, t1, "inode-1");
        BasicFileAttributes symAttr = fakeAttrs(false, false, true, false, 128L, t1, t1, "inode-1");
        BasicFileAttributes otherAttr =
                fakeAttrs(true, false, false, true, 128L, t1, t1, "inode-1");

        assertTrue(JukeboxMediaHandler.attributesConsistent(reg1, reg1Copy, 128L));
        assertTrue(JukeboxMediaHandler.attributesConsistent(regNullKey, regNullKey, 128L));
        assertFalse(JukeboxMediaHandler.attributesConsistent(reg1, reg2Inode, 128L));
        assertFalse(JukeboxMediaHandler.attributesConsistent(reg1, regNullKey, 128L));
        assertFalse(JukeboxMediaHandler.attributesConsistent(reg1, reg1Copy, 256L));
        assertFalse(JukeboxMediaHandler.attributesConsistent(reg1, regDiffMtime, 128L));
        assertFalse(JukeboxMediaHandler.attributesConsistent(symAttr, reg1, 128L));
        assertFalse(JukeboxMediaHandler.attributesConsistent(reg1, symAttr, 128L));
        assertFalse(JukeboxMediaHandler.attributesConsistent(otherAttr, reg1, 128L));
        assertFalse(JukeboxMediaHandler.attributesConsistent(reg1, otherAttr, 128L));
    }

    @Test
    void packEndpointPerClientRateAndConcurrencyLimitsIsolateClientsAndIgnoreForwardedFor()
            throws Exception {
        // 1. Direct unit test of PackAdmission per-client rate (10/10s) + concurrency (2/client, 8 global)
        AtomicLong clockMs = new AtomicLong(1_700_000_000_000L);
        MediaGatewayMain.PackAdmission admission =
                new MediaGatewayMain.PackAdmission(10, 10_000L, 2, 8, clockMs::get);
        for (int i = 0; i < 10; i++) {
            assertEquals(
                    MediaGatewayMain.PackAdmission.Decision.ALLOWED,
                    admission.tryAcquire("198.51.100.1"));
            admission.release("198.51.100.1");
        }
        // 11th request for client 1 is rate-limited
        assertEquals(
                MediaGatewayMain.PackAdmission.Decision.RATE_LIMIT,
                admission.tryAcquire("198.51.100.1"));
        // Client 2 is completely unaffected by client 1's exhausted rate bucket!
        assertEquals(
                MediaGatewayMain.PackAdmission.Decision.ALLOWED,
                admission.tryAcquire("198.51.100.2"));
        admission.release("198.51.100.2");

        // Advance window and verify per-client active concurrency cap (2) isolates clients
        clockMs.addAndGet(11_000L);
        assertEquals(
                MediaGatewayMain.PackAdmission.Decision.ALLOWED,
                admission.tryAcquire("198.51.100.1"));
        assertEquals(
                MediaGatewayMain.PackAdmission.Decision.ALLOWED,
                admission.tryAcquire("198.51.100.1"));
        assertEquals(
                MediaGatewayMain.PackAdmission.Decision.CLIENT_BUSY,
                admission.tryAcquire("198.51.100.1"));
        // Client 2 still admitted while client 1 holds its 2 active slots
        assertEquals(
                MediaGatewayMain.PackAdmission.Decision.ALLOWED,
                admission.tryAcquire("198.51.100.2"));
        admission.release("198.51.100.2");
        admission.release("198.51.100.1");
        admission.release("198.51.100.1");
        assertEquals(0, admission.activeGlobal());
        assertEquals(0, admission.activeForClient("198.51.100.1"));

        // 2. Live HTTP check: X-Forwarded-For spoofing cannot bypass per-client 10 req/10s limit,
        // and a second remote IP (127.0.0.2) is unaffected when 127.0.0.1 is saturated.
        Path packDir = tmp.resolve("packs-fair");
        Files.createDirectories(packDir);
        byte[] zipBytes = new byte[] {'P', 'K', 3, 4, 5, 6, 7, 8};
        Files.write(packDir.resolve("sample.zip"), zipBytes);

        MediaGatewayMain.ServerConfig cfg =
                MediaGatewayMain.ServerConfig.defaults(
                        0, SECRET, DEPLOYMENT, tmp.resolve("assets-fair"), packDir, null);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(cfg)) {
            HttpClient client = newClient();
            for (int i = 0; i < 10; i++) {
                HttpResponse<byte[]> ok =
                        client.send(
                                HttpRequest.newBuilder(
                                                URI.create(server.baseUrl() + "/packs/sample.zip"))
                                        .header("X-Forwarded-For", "203.0.113." + (i + 1))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, ok.statusCode(), "request #" + (i + 1) + " should succeed");
            }
            // 11th request from 127.0.0.1 with a fresh spoofed X-Forwarded-For MUST still get 429
            HttpResponse<String> throttled =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(server.baseUrl() + "/packs/sample.zip"))
                                    .header("X-Forwarded-For", "203.0.113.99")
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(429, throttled.statusCode());
            assertEquals("1", throttled.headers().firstValue("Retry-After").orElse(""));
            assertTrue(throttled.body().contains("RATE_LIMIT"));

            // Distinct remote IP (127.0.0.2) succeeds even while 127.0.0.1 is rate-limited
            int secondClientStatus = sendRawPackGetStatusFromLocalIp(server.port(), "127.0.0.2");
            if (secondClientStatus != -2) {
                assertEquals(200, secondClientStatus);
            }
            assertEquals(0, server.packAdmission().activeGlobal());
        }
    }

    @Test
    void jukeboxSlowClientDeadlineAbortsCleanlyAndReleasesConcurrencySlots() throws Exception {
        Path jbRoot = tmp.resolve("jukebox-deadline");
        Files.createDirectories(jbRoot.resolve("audio"));
        byte[] large = deterministicBytes(2 * 1024 * 1024);
        Files.write(jbRoot.resolve("audio").resolve(HASH_LARGE + ".ogg"), large);

        MediaGatewayMain.ServerConfig shortDeadline =
                config(jbRoot).withJukeboxStreamDeadlineMs(250L);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(shortDeadline)) {
            assertEquals(250L, server.jukeboxHandler().requestDeadlineMs());
            long exp = Instant.now().getEpochSecond() + 300;
            String tok1 =
                    JukeboxReadToken.issue(
                            SECRET, DEPLOYMENT, SUB_1, HASH_LARGE, JukeboxReadToken.KIND_AUDIO, exp);
            String tok2 =
                    JukeboxReadToken.issue(
                            SECRET, DEPLOYMENT, SUB_2, HASH_LARGE, JukeboxReadToken.KIND_AUDIO, exp);

            // Slow/stalled raw TCP client with tiny receive buffer stops reading mid-stream
            long startNanos = System.nanoTime();
            try (Socket slow = new Socket("127.0.0.1", server.jukeboxPort())) {
                slow.setReceiveBufferSize(4096);
                String req =
                        "GET /v1/jukebox/audio/"
                                + HASH_LARGE
                                + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                + server.jukeboxPort()
                                + "\r\nAuthorization: Bearer "
                                + tok1
                                + "\r\nConnection: close\r\n\r\n";
                slow.getOutputStream().write(req.getBytes(StandardCharsets.US_ASCII));
                slow.getOutputStream().flush();

                // Do NOT read from `slow`: server watchdog must abort at ~250ms and release all permits!
                long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
                while ((server.jukeboxHandler().deadlineAbortCount() < 1
                                || server.jukeboxHandler().activeGlobalStreams() != 0
                                || server.jukeboxHandler().activeSubjectStreams(SUB_1) != 0)
                        && System.nanoTime() < waitDeadline) {
                    Thread.sleep(20);
                }
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
                assertTrue(
                        server.jukeboxHandler().deadlineAbortCount() >= 1,
                        "Expected deadline abort to trigger for stalled client");
                assertEquals(0, server.jukeboxHandler().activeGlobalStreams());
                assertEquals(0, server.jukeboxHandler().activeSubjectStreams(SUB_1));
                assertTrue(
                        elapsedMs < 3_000L,
                        "Slow-client deadline took too long to release permits: " + elapsedMs + "ms");
            }

            // Healthy request immediately succeeds after slow-client abort
            HttpResponse<byte[]> ok =
                    newClient()
                            .send(
                                    HttpRequest.newBuilder(
                                                    URI.create(
                                                            server.jukeboxBaseUrl()
                                                                    + "/v1/jukebox/audio/"
                                                                    + HASH_LARGE))
                                            .header("Authorization", "Bearer " + tok2)
                                            .header("Range", "bytes=0-63")
                                            .GET()
                                            .build(),
                                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(206, ok.statusCode());
            assertArrayEquals(slice(large, 0, 63), ok.body());
            assertEquals(0, server.jukeboxHandler().activeGlobalStreams());
        }
    }

    @Test
    void slowPackDownloadsDoNotStarveDedicatedJukeboxStreamExecutor() throws Exception {
        Path jbRoot = tmp.resolve("jukebox-pack-isolation");
        Files.createDirectories(jbRoot.resolve("audio"));
        byte[] audio = deterministicBytes(512);
        Files.write(jbRoot.resolve("audio").resolve(HASH_A + ".ogg"), audio);

        Path packDir = tmp.resolve("packs-iso");
        Files.createDirectories(packDir);
        Files.write(packDir.resolve("sample.zip"), new byte[] {'P', 'K', 3, 4, 1, 2, 3, 4});

        // Saturate streamExecutor (2 threads, queue 2) via /packs/ while keeping dedicated jukeboxStreamExecutor healthy
        MediaGatewayMain.ServerConfig cfg =
                MediaGatewayMain.ServerConfig.defaults(
                                0, SECRET, DEPLOYMENT, tmp.resolve("assets-iso"), packDir, null)
                        .withSplitJukebox(jbRoot, 0)
                        .withPoolSizes(8, 128, 2, 2)
                        .withJukeboxPoolSizes(4, 4);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(cfg)) {
            CountDownLatch packsBusy = new CountDownLatch(2);
            CountDownLatch releasePacks = new CountDownLatch(1);
            server.packAdmission()
                    .setBeforeStreamHook(
                            () -> {
                                packsBusy.countDown();
                                try {
                                    releasePacks.await(10, TimeUnit.SECONDS);
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                }
                            });

            HttpClient client = newClient();
            ExecutorService callers = Executors.newFixedThreadPool(4);
            List<Future<HttpResponse<byte[]>>> packInFlight = new ArrayList<>();
            try {
                // Occupy both streamExecutor worker threads with slow /packs/ downloads
                for (int i = 0; i < 2; i++) {
                    packInFlight.add(
                            callers.submit(
                                    () ->
                                            client.send(
                                                    HttpRequest.newBuilder(
                                                                    URI.create(
                                                                            server.baseUrl()
                                                                                    + "/packs/sample.zip"))
                                                            .GET()
                                                            .build(),
                                                    HttpResponse.BodyHandlers.ofByteArray())));
                }
                assertTrue(packsBusy.await(5, TimeUnit.SECONDS));

                // Fill the 2-slot streamExecutor queue
                for (int i = 0; i < 2; i++) {
                    packInFlight.add(
                            callers.submit(
                                    () ->
                                            client.send(
                                                    HttpRequest.newBuilder(
                                                                    URI.create(
                                                                            server.baseUrl()
                                                                                    + "/packs/sample.zip"))
                                                            .GET()
                                                            .build(),
                                                    HttpResponse.BodyHandlers.ofByteArray())));
                }
                long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (server.streamExecutor().getQueue().size() < 2
                        && System.nanoTime() < waitDeadline) {
                    Thread.sleep(10);
                }
                assertEquals(2, server.streamExecutor().getQueue().size());

                // Next /packs/ hits 503 OVERLOADED on saturated streamExecutor
                HttpResponse<String> packOverflow =
                        client.send(
                                HttpRequest.newBuilder(
                                                URI.create(server.baseUrl() + "/packs/sample.zip"))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                assertEquals(503, packOverflow.statusCode());

                // Meanwhile /v1/jukebox/ runs on dedicated jukeboxStreamExecutor and responds fast!
                String tok =
                        JukeboxReadToken.issue(
                                SECRET,
                                DEPLOYMENT,
                                SUB_1,
                                HASH_A,
                                JukeboxReadToken.KIND_AUDIO,
                                Instant.now().getEpochSecond() + 300);
                long jbStart = System.nanoTime();
                HttpResponse<byte[]> jbRsp =
                        client.send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        server.jukeboxBaseUrl()
                                                                + "/v1/jukebox/audio/"
                                                                + HASH_A))
                                        .timeout(Duration.ofMillis(500))
                                        .header("Authorization", "Bearer " + tok)
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofByteArray());
                long jbElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - jbStart);
                assertEquals(200, jbRsp.statusCode());
                assertArrayEquals(audio, jbRsp.body());
                assertTrue(jbElapsedMs < 500, "Jukebox starved by packs: " + jbElapsedMs + "ms");

                releasePacks.countDown();
                for (Future<HttpResponse<byte[]>> f : packInFlight) {
                    f.get(5, TimeUnit.SECONDS);
                }
                assertEquals(0, server.packAdmission().activeGlobal());
            } finally {
                releasePacks.countDown();
                callers.shutdownNow();
            }
        }
    }

    private static BasicFileAttributes fakeAttrs(
            boolean regularFile,
            boolean directory,
            boolean symbolicLink,
            boolean other,
            long size,
            FileTime mtime,
            FileTime ctime,
            Object fileKey) {
        return new BasicFileAttributes() {
            @Override
            public FileTime lastModifiedTime() {
                return mtime;
            }

            @Override
            public FileTime lastAccessTime() {
                return mtime;
            }

            @Override
            public FileTime creationTime() {
                return ctime;
            }

            @Override
            public boolean isRegularFile() {
                return regularFile;
            }

            @Override
            public boolean isDirectory() {
                return directory;
            }

            @Override
            public boolean isSymbolicLink() {
                return symbolicLink;
            }

            @Override
            public boolean isOther() {
                return other;
            }

            @Override
            public long size() {
                return size;
            }

            @Override
            public Object fileKey() {
                return fileKey;
            }
        };
    }

    /** Returns HTTP status code, or -2 if OS does not permit binding the alternate loopback IP. */
    private static int sendRawPackGetStatusFromLocalIp(int port, String localIp) throws IOException {
        Socket socket;
        try {
            socket =
                    new Socket(
                            InetAddress.getByName("127.0.0.1"),
                            port,
                            InetAddress.getByName(localIp),
                            0);
        } catch (IOException bindNotSupported) {
            return -2;
        }
        try (Socket s = socket) {
            s.setSoTimeout(3000);
            String req =
                    "GET /packs/sample.zip HTTP/1.1\r\nHost: 127.0.0.1:"
                            + port
                            + "\r\nConnection: close\r\n\r\n";
            OutputStream out = s.getOutputStream();
            out.write(req.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            BufferedReader reader =
                    new BufferedReader(
                            new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
            String statusLine = reader.readLine();
            if (statusLine == null) {
                return -1;
            }
            String[] parts = statusLine.split(" ");
            return parts.length >= 2 ? Integer.parseInt(parts[1]) : -1;
        }
    }

    private static byte[] realPng() throws IOException {
        BufferedImage img = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, 0xFF0075DE);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    private static int sendRawGetStatus(int port, String rawTarget, String bearerToken)
            throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(3000);
            String req =
                    "GET "
                            + rawTarget
                            + " HTTP/1.1\r\nHost: 127.0.0.1:"
                            + port
                            + "\r\nAuthorization: Bearer "
                            + bearerToken
                            + "\r\nConnection: close\r\n\r\n";
            OutputStream out = socket.getOutputStream();
            out.write(req.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            BufferedReader reader =
                    new BufferedReader(
                            new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            String statusLine = reader.readLine();
            if (statusLine == null) {
                return -1;
            }
            String[] parts = statusLine.split(" ");
            return parts.length >= 2 ? Integer.parseInt(parts[1]) : -1;
        }
    }
}
