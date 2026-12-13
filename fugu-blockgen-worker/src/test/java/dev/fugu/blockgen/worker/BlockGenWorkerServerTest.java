package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.net.httpserver.HttpServer;
import dev.fugu.contracts.blocks.BlockFace6;
import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockScriptAst;
import dev.fugu.contracts.blocks.BlockTextureAst;
import dev.fugu.contracts.blocks.FaceRect;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BlockGenWorkerServerTest {
    private static final String SECRET = "test-secret-123456789";

    @TempDir Path tempDir;

    private MockAiServer mockAi;
    private RunningWorker worker;
    private HttpClient http;

    // ----- mock AI bridge -----

    static final class MockAiServer implements AutoCloseable {
        enum Mode { NORMAL, DELAY, REDIRECT }
        volatile Mode mode = Mode.NORMAL;
        volatile BlockResolution resolution = BlockResolution.R16;
        final ConcurrentLinkedQueue<String> bodies = new ConcurrentLinkedQueue<>();
        volatile CountDownLatch entered = new CountDownLatch(1);
        volatile CountDownLatch release = new CountDownLatch(1);
        private final HttpServer server;

        MockAiServer() throws IOException {
            server = HttpServer.create(new InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", this::handle);
            server.setExecutor(Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "mock-ai");
                t.setDaemon(true);
                return t;
            }));
            server.start();
        }

        int port() { return server.getAddress().getPort(); }

        static BlockTextureAst mockAst(BlockResolution res) {
            List<BlockTextureAst.FaceOps> faces = new ArrayList<>();
            for (BlockFace6 face : BlockFace6.stripOrder()) {
                int c = 0x202020 + face.index() * 0x101010;
                faces.add(new BlockTextureAst.FaceOps(face, List.of(BlockTextureAst.TextureOp.fill(c))));
            }
            return BlockTextureAst.of(res, faces);
        }

        private void handle(com.sun.net.httpserver.HttpExchange ex) {
            try {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                bodies.add(body);
                if (mode == Mode.REDIRECT) {
                    ex.getResponseHeaders().set("Location", "http://127.0.0.1:1/elsewhere");
                    byte[] b = "redirect".getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(302, b.length);
                    ex.getResponseBody().write(b);
                    return;
                }
                if (mode == Mode.DELAY) {
                    entered.countDown();
                    try {
                        release.await(15, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                String content = StrictJson.stringify(BlockGenWorkerServer.astJson(mockAst(resolution)));
                Map<String, Object> message = new LinkedHashMap<>(Map.of("role", "assistant", "content", content));
                Map<String, Object> choice = new LinkedHashMap<>(Map.of("message", message));
                Map<String, Object> outer = new LinkedHashMap<>(Map.of("choices", List.of(choice)));
                byte[] resp = StrictJson.stringify(outer).getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, resp.length);
                ex.getResponseBody().write(resp);
            } catch (IOException ignored) {
                // test mock: client may have been cancelled
            } finally {
                ex.close();
            }
        }

        @Override public void close() { server.stop(0); }
    }

    @BeforeEach
    void setUp() throws Exception {
        mockAi = new MockAiServer();
        http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        worker = startWorker(tempDir.resolve("work"), mockAi);
    }

    @AfterEach
    void tearDown() {
        if (worker != null) worker.close();
        if (mockAi != null) mockAi.close();
    }

    private RunningWorker startWorker(Path workDir, MockAiServer mock) throws Exception {
        WorkerConfig config = new WorkerConfig(
                "127.0.0.1", 0, SECRET,
                URI.create("http://127.0.0.1:" + mock.port() + "/v1"),
                "test-model", workDir, false);
        return BlockGenWorkerMain.start(config,
                new AgLocalChatClient(config.aiBaseUrl(), config.aiModel()));
    }

    private String base() { return "http://127.0.0.1:" + worker.port(); }

    private HttpResponse<String> send(String path, String json, String secret) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base() + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        if (secret != null) b.header("X-Fugu-Blockgen-Secret", secret);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> get(String path, String secret) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base() + path)).GET();
        if (secret != null) b.header("X-Fugu-Blockgen-Secret", secret);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String generateJson(String id, String playerKey, String prompt, BlockResolution res) {
        Map<String, Object> physics = new LinkedHashMap<>();
        physics.put("renderLayer", "SOLID");
        physics.put("lightLevel", 0L);
        physics.put("redstoneConductive", false);
        physics.put("toolKind", "PICKAXE");
        physics.put("hardnessTier", "NORMAL");
        physics.put("blastTier", "NORMAL");
        physics.put("pistonPolicy", "MOVABLE");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("requestId", id);
        m.put("draftId", "draft-1");
        m.put("playerKey", playerKey);
        m.put("draftRev", 0L);
        m.put("prompt", prompt);
        m.put("resolution", res.name());
        m.put("physics", physics);
        m.put("deadlineEpochMs", System.currentTimeMillis() + 60_000);
        return StrictJson.stringify(m);
    }

    private static String hex(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }

    // ----- tests -----

    @Test
    void healthAndReady() throws Exception {
        var h = get("/healthz", null);
        assertEquals(200, h.statusCode());
        assertEquals("private, no-store", h.headers().firstValue("Cache-Control").orElse(""));
        assertEquals("nosniff", h.headers().firstValue("X-Content-Type-Options").orElse(""));
        assertTrue(h.body().contains("\"ok\":true"));
        assertTrue(h.body().contains("FuguBlockGenWorker"));
        var r = get("/readyz", null);
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("\"ready\":true"));
    }

    @Test
    void generateSuccessContractAndNoDownstreamLeak() throws Exception {
        String promptMarker = "PROMPTMARKER-stone-42";
        var resp = send("/v1/blockgen/generate",
                generateJson("srv-gen-1", "playerkey123456", promptMarker, BlockResolution.R16), SECRET);
        assertEquals(200, resp.statusCode(), resp.body());
        assertTrue(resp.body().contains("\"status\":\"SUCCEEDED\""));
        assertFalse(resp.body().contains(promptMarker), "prompt must not be echoed in response");

        Map<String, Object> parsed = StrictJson.parseObject(resp.body());
        String pngB64 = StrictJson.asString(parsed.get("pngBase64"), "pngBase64");
        byte[] png = Base64.getDecoder().decode(pngB64);
        assertEquals(parsed.get("textureSha256"), hex(png));
        var decoded = DeterministicPngCodec.decode(png);
        assertEquals(96, decoded.width());
        assertEquals(16, decoded.height());

        String aiBody = mockAi.bodies.peek();
        assertTrue(aiBody != null && aiBody.contains(promptMarker), "prompt is the only forwarded user content");
        assertFalse(aiBody.contains("playerkey123456"), "playerKey must never reach AI downstream");
        assertFalse(aiBody.contains(SECRET), "secret must never reach AI downstream");
        assertFalse(aiBody.toLowerCase().contains("authorization"), "no Authorization downstream");
        assertFalse(aiBody.contains("Bearer"), "no Bearer downstream");
    }

    @Test
    void resolutionMismatchFromAiRejected422() throws Exception {
        // Mock AI answers with an R64 AST although the request asks for R16.
        mockAi.resolution = BlockResolution.R64;
        var resp = send("/v1/blockgen/generate",
                generateJson("srv-res-mismatch", "playerkey123456", "stone", BlockResolution.R16), SECRET);
        assertEquals(422, resp.statusCode(), resp.body());
        assertTrue(resp.body().contains("TEXTURE_AST_INVALID"), resp.body());
    }

    private String rawHttp(String request) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", worker.port())) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().flush();
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void hostHeaderValidationRejectsMissingMultipleAndNonLoopback() throws Exception {
        // Missing Host entirely.
        String missing = rawHttp("GET /healthz HTTP/1.1\r\nConnection: close\r\n\r\n");
        assertTrue(missing.startsWith("HTTP/1.1 403"), missing);
        assertTrue(missing.contains("FORBIDDEN") || missing.contains("403"), missing);

        // Non-loopback Host.
        String evil = rawHttp("GET /healthz HTTP/1.1\r\nHost: example.com\r\nConnection: close\r\n\r\n");
        assertTrue(evil.startsWith("HTTP/1.1 403"), evil);

        // Duplicate Host headers.
        String dup = rawHttp("GET /healthz HTTP/1.1\r\nHost: 127.0.0.1:" + worker.port()
                + "\r\nHost: 127.0.0.1:" + worker.port() + "\r\nConnection: close\r\n\r\n");
        assertTrue(dup.startsWith("HTTP/1.1 403"), dup);

        // Out-of-range port in Host.
        String badPort = rawHttp("GET /healthz HTTP/1.1\r\nHost: 127.0.0.1:99999\r\nConnection: close\r\n\r\n");
        assertTrue(badPort.startsWith("HTTP/1.1 403"), badPort);

        // Valid loopback forms are accepted (healthz is also Host-checked).
        String okLocal = rawHttp("GET /healthz HTTP/1.1\r\nHost: localhost:" + worker.port()
                + "\r\nConnection: close\r\n\r\n");
        assertTrue(okLocal.startsWith("HTTP/1.1 200"), okLocal);
        String okV6 = rawHttp("GET /healthz HTTP/1.1\r\nHost: [::1]:" + worker.port()
                + "\r\nConnection: close\r\n\r\n");
        assertTrue(okV6.startsWith("HTTP/1.1 200"), okV6);
    }

    @Test
    void multipleSecretHeadersRejected401() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base() + "/v1/blockgen/generate"))
                .header("Content-Type", "application/json")
                .header("X-Fugu-Blockgen-Secret", SECRET)
                .header("X-Fugu-Blockgen-Secret", SECRET)
                .POST(HttpRequest.BodyPublishers.ofString(
                        generateJson("srv-multi-secret", "playerkey123456", "stone", BlockResolution.R16),
                        StandardCharsets.UTF_8))
                .build();
        var resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(401, resp.statusCode(), resp.body());
    }

    @Test
    void unauthorizedRejectedWithoutLeak() throws Exception {
        String promptMarker = "SECRET-PROMPT-MARKER";
        var noSecret = send("/v1/blockgen/generate",
                generateJson("srv-auth-1", "playerkey123456", promptMarker, BlockResolution.R16), null);
        assertEquals(401, noSecret.statusCode());
        var wrong = send("/v1/blockgen/generate",
                generateJson("srv-auth-2", "playerkey123456", promptMarker, BlockResolution.R16), "wrong-secret-value");
        assertEquals(401, wrong.statusCode());
        assertFalse(wrong.body().contains("wrong-secret-value"));
        assertFalse(wrong.body().contains(promptMarker));
        assertFalse(wrong.body().contains(SECRET));
    }

    @Test
    void editRegionSuccessZeroBitOutsideMask() throws Exception {
        BlockResolution res = BlockResolution.R16;
        int[] basePixels = AstTestFixtures.patternedStrip(res);
        byte[] basePng = DeterministicPngCodec.encode(basePixels, res.stripWidth(), res.stripHeight());
        String sha = hex(basePng);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("requestId", "srv-edit-1");
        m.put("draftId", "draft-1");
        m.put("playerKey", "playerkey123456");
        m.put("draftRev", 0L);
        m.put("baseSha256", sha);
        m.put("basePngBase64", Base64.getEncoder().encodeToString(basePng));
        m.put("face", "NORTH");
        m.put("x0", 2L); m.put("y0", 3L); m.put("x1", 4L); m.put("y1", 5L);
        m.put("resolution", "R16");
        m.put("prompt", "make region blue");
        m.put("deadlineEpochMs", System.currentTimeMillis() + 60_000);
        var resp = send("/v1/blockgen/edit-region", StrictJson.stringify(m), SECRET);
        assertEquals(200, resp.statusCode(), resp.body());
        Map<String, Object> parsed = StrictJson.parseObject(resp.body());
        byte[] png = Base64.getDecoder().decode(StrictJson.asString(parsed.get("pngBase64"), "pngBase64"));
        int[] out = DeterministicPngCodec.decode(png).argb();
        int[] mockFace = BlockTextureRasterizer.extractFace(
                BlockTextureRasterizer.rasterize(MockAiServer.mockAst(res)), res, BlockFace6.NORTH);
        int w = res.stripWidth();
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < w; x++) {
                int local = x - BlockFace6.NORTH.index() * 16;
                boolean inside = local >= 2 && local <= 4 && y >= 3 && y <= 5;
                assertEquals(inside ? mockFace[y * 16 + local] : basePixels[y * w + x], out[y * w + x],
                        "at " + x + "," + y);
            }
        }
        // Transparent-RGB pixel of the base pattern (index 0, UP face) survives bit-exactly.
        assertEquals(0x00123456, out[0]);
    }

    @Test
    void editRegionShaMismatchRejected() throws Exception {
        BlockResolution res = BlockResolution.R16;
        byte[] basePng = DeterministicPngCodec.encode(
                AstTestFixtures.patternedStrip(res), res.stripWidth(), res.stripHeight());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("requestId", "srv-edit-bad");
        m.put("draftId", "draft-1");
        m.put("playerKey", "playerkey123456");
        m.put("draftRev", 0L);
        m.put("baseSha256", "0".repeat(64));
        m.put("basePngBase64", Base64.getEncoder().encodeToString(basePng));
        m.put("face", "UP");
        m.put("x0", 0L); m.put("y0", 0L); m.put("x1", 1L); m.put("y1", 1L);
        m.put("resolution", "R16");
        m.put("prompt", "edit");
        m.put("deadlineEpochMs", System.currentTimeMillis() + 60_000);
        var resp = send("/v1/blockgen/edit-region", StrictJson.stringify(m), SECRET);
        assertEquals(422, resp.statusCode(), resp.body());
        assertTrue(resp.body().contains("PNG_HASH_MISMATCH"), resp.body());
    }

    @Test
    void cancelInFlightThenSlotsRecover() throws Exception {
        mockAi.mode = MockAiServer.Mode.DELAY;
        mockAi.entered = new CountDownLatch(1);
        mockAi.release = new CountDownLatch(1);
        var clientPool = Executors.newSingleThreadExecutor();
        try {
            CompletableFuture<HttpResponse<String>> pending = CompletableFuture.supplyAsync(() -> {
                try {
                    return send("/v1/blockgen/generate",
                            generateJson("srv-cancel-1", "playerkey123456", "slow stone", BlockResolution.R16), SECRET);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }, clientPool);
            assertTrue(mockAi.entered.await(10, TimeUnit.SECONDS), "mock AI must be entered");
            Map<String, Object> cancelBody = new LinkedHashMap<>(Map.of("requestId", "srv-cancel-1", "reason", "user"));
            var cancelResp = send("/v1/blockgen/cancel", StrictJson.stringify(cancelBody), SECRET);
            assertEquals(200, cancelResp.statusCode(), cancelResp.body());
            var genResp = pending.get(15, TimeUnit.SECONDS);
            assertTrue(genResp.body().contains("\"CANCELLED\""), genResp.body());

            mockAi.mode = MockAiServer.Mode.NORMAL;
            var ready = get("/readyz", null);
            assertEquals(200, ready.statusCode());
            var next = send("/v1/blockgen/generate",
                    generateJson("srv-cancel-2", "playerkey123456", "fast stone", BlockResolution.R16), SECRET);
            assertEquals(200, next.statusCode(), next.body());
        } finally {
            mockAi.release.countDown();
            clientPool.shutdownNow();
        }
    }

    @Test
    void validateScriptValidAndFailClosedCases() throws Exception {
        String valid = """
                {"requestId":"vs-ok","script":{"scriptVersion":1,"nodes":[
                  {"trigger":"ON_PLACE","condition":"ALWAYS","action":"MESSAGE","message":"hello"}]}}
                """;
        var ok = send("/v1/blockgen/validate-script", valid, SECRET);
        assertEquals(200, ok.statusCode(), ok.body());
        assertTrue(ok.body().contains("\"valid\":true"));

        String forbiddenCommand = """
                {"requestId":"vs-bad1","script":{"scriptVersion":1,"nodes":[
                  {"trigger":"ON_PLACE","condition":"ALWAYS","action":"MESSAGE","message":"/stop the server"}]}}
                """;
        var bad1 = send("/v1/blockgen/validate-script", forbiddenCommand, SECRET);
        assertEquals(422, bad1.statusCode(), bad1.body());
        assertTrue(bad1.body().contains("\"valid\":false"));
        assertFalse(bad1.body().contains("/stop"), "forbidden text must not be echoed");

        String unknownKey = """
                {"requestId":"vs-bad2","script":{"scriptVersion":1,"nodes":[
                  {"trigger":"ON_PLACE","condition":"ALWAYS","action":"MESSAGE","message":"hi","command":"stop"}]}}
                """;
        var bad2 = send("/v1/blockgen/validate-script", unknownKey, SECRET);
        assertEquals(422, bad2.statusCode(), bad2.body());
        assertFalse(bad2.body().contains("stop"), bad2.body());

        String periodicTooSmall = """
                {"requestId":"vs-bad3","script":{"scriptVersion":1,"nodes":[
                  {"trigger":"ON_PERIODIC","condition":"ALWAYS","action":"MESSAGE","message":"hi","periodicIntervalTicks":5}]}}
                """;
        var bad3 = send("/v1/blockgen/validate-script", periodicTooSmall, SECRET);
        assertEquals(422, bad3.statusCode(), bad3.body());

        StringBuilder many = new StringBuilder("{\"requestId\":\"vs-bad4\",\"script\":{\"scriptVersion\":1,\"nodes\":[");
        for (int i = 0; i < 33; i++) {
            if (i > 0) many.append(',');
            many.append("{\"trigger\":\"ON_PLACE\",\"condition\":\"ALWAYS\",\"action\":\"MESSAGE\",\"message\":\"hi\"}");
        }
        many.append("]}}");
        var bad4 = send("/v1/blockgen/validate-script", many.toString(), SECRET);
        assertEquals(422, bad4.statusCode(), bad4.body());

        String dupKey = """
                {"requestId":"vs-bad5","script":{"scriptVersion":1,"scriptVersion":1,"nodes":[]}}
                """;
        var bad5 = send("/v1/blockgen/validate-script", dupKey, SECRET);
        assertEquals(422, bad5.statusCode(), bad5.body());
    }

    @Test
    void bodyTooLargeRejected413() throws Exception {
        String huge = "{\"requestId\":\"" + "x".repeat(600_000) + "\"}";
        var resp = send("/v1/blockgen/generate", huge, SECRET);
        assertEquals(413, resp.statusCode(), resp.body().substring(0, Math.min(200, resp.body().length())));
        assertTrue(resp.body().contains("BODY_TOO_LARGE"));
    }

    @Test
    void redirectFromAiIsRefusedFailClosed() throws Exception {
        mockAi.mode = MockAiServer.Mode.REDIRECT;
        var resp = send("/v1/blockgen/generate",
                generateJson("srv-redir-1", "playerkey123456", "stone please", BlockResolution.R16), SECRET);
        assertEquals(503, resp.statusCode(), resp.body());
        assertTrue(resp.body().contains("WORKER_UNAVAILABLE"), resp.body());
        assertFalse(resp.body().contains("SUCCEEDED"));
    }

    @Test
    void invalidUtf8BodyRejected400() throws Exception {
        byte[] bad = {(byte) 0xFF, (byte) 0xFE, 0x7B, (byte) 0x80};
        HttpRequest req = HttpRequest.newBuilder(URI.create(base() + "/v1/blockgen/generate"))
                .header("Content-Type", "application/json")
                .header("X-Fugu-Blockgen-Secret", SECRET)
                .POST(HttpRequest.BodyPublishers.ofByteArray(bad))
                .build();
        var resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(400, resp.statusCode(), resp.body());
        assertTrue(resp.body().contains("INVALID_ARGUMENT"), resp.body());
    }

    @Test
    void strictJsonRejectsNonAsciiDigits() {
        // Fullwidth digits must not be accepted as JSON numbers.
        assertThrows(IllegalArgumentException.class, () -> StrictJson.parse("１２３"));
        assertThrows(IllegalArgumentException.class, () -> StrictJson.parse("０１"));
        assertThrows(IllegalArgumentException.class, () -> StrictJson.parse("[1２]"));
        assertThrows(IllegalArgumentException.class, () -> StrictJson.parse("{\"a\":１}"));
        // ASCII digits still parse normally.
        assertEquals(Long.valueOf(123L), StrictJson.parse("123"));
    }

    @Test
    void directWorkerConfigDevSecretRefused() {
        // Bypassing parse(): production + dev placeholder must be refused by the constructor.
        assertThrows(IllegalArgumentException.class, () ->
                new WorkerConfig("127.0.0.1", 0, "dev-only-change-me",
                        URI.create("http://127.0.0.1:28895/v1"), "m", tempDir.resolve("w-direct"), true));
        // Production + too-short secret likewise.
        assertThrows(IllegalArgumentException.class, () ->
                new WorkerConfig("127.0.0.1", 0, "short-secret",
                        URI.create("http://127.0.0.1:28895/v1"), "m", tempDir.resolve("w-direct2"), true));
    }

    @Test
    void agLocalClientRejectsRedirectFollowingHttpClient() {
        HttpClient redirecting = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        assertThrows(IllegalArgumentException.class, () ->
                new AgLocalChatClient(URI.create("http://127.0.0.1:28895/v1"), "m",
                        redirecting, java.time.Duration.ofSeconds(5)));
    }

    @Test
    void productionDevSecretAndNonLoopbackAiRefused() {
        // --production + dev placeholder secret
        IllegalArgumentException devEx = assertThrows(IllegalArgumentException.class, () ->
                WorkerConfig.parse(new String[] {
                        "--production", "--secret", "dev-only-change-me",
                        "--work-dir", tempDir.resolve("w-prod").toString()}));
        assertTrue(devEx.getMessage().contains("DEV_SECRET_REFUSED"), devEx.getMessage());
        // --production + short secret
        assertThrows(IllegalArgumentException.class, () ->
                WorkerConfig.parse(new String[] {
                        "--production", "--secret", "short",
                        "--work-dir", tempDir.resolve("w-prod2").toString()}));
        // Non-ASCII secret
        assertThrows(IllegalArgumentException.class, () ->
                WorkerSecret.resolveOrThrow(false, "s\u00e9cret-value-123456", null, true));

        // Non-loopback AI urls / wrong scheme / userinfo / query
        assertThrows(IllegalArgumentException.class, () ->
                WorkerConfig.validateAiBaseUrl(URI.create("http://8.8.8.8:28895/v1")));
        assertThrows(IllegalArgumentException.class, () ->
                WorkerConfig.validateAiBaseUrl(URI.create("https://127.0.0.1:28895/v1")));
        assertThrows(IllegalArgumentException.class, () ->
                WorkerConfig.validateAiBaseUrl(URI.create("http://user@127.0.0.1:28895/v1")));
        assertThrows(IllegalArgumentException.class, () ->
                WorkerConfig.validateAiBaseUrl(URI.create("http://127.0.0.1:28895/v1?x=1")));
        assertThrows(IllegalArgumentException.class, () ->
                WorkerConfig.validateAiBaseUrl(URI.create("http://0.0.0.0:28895/v1")));
        // Loopback forms are accepted.
        WorkerConfig.validateAiBaseUrl(URI.create("http://127.0.0.1:28895/v1"));
        WorkerConfig.validateAiBaseUrl(URI.create("http://localhost:28895/v1"));

        // Non-loopback bind refused.
        assertThrows(IllegalArgumentException.class, () ->
                new WorkerConfig("8.8.8.8", 0, SECRET, URI.create("http://127.0.0.1:1/v1"),
                        "m", tempDir.resolve("w-bind"), false));
    }

    @Test
    void workDirProtectedMarkerAndSymlinkRefused() throws Exception {
        Path repoLike = tempDir.resolve("repo-like");
        Files.createDirectories(repoLike.resolve("work"));
        Files.writeString(repoLike.resolve("settings.gradle.kts"), "rootProject.name=\"x\"");
        assertThrows(IllegalArgumentException.class, () ->
                WorkDirValidator.validateAndCreate(repoLike.resolve("work")));

        Path withSecrets = tempDir.resolve("with-secrets");
        Files.createDirectories(withSecrets);
        Files.createDirectories(withSecrets.resolve("secrets"));
        assertThrows(IllegalArgumentException.class, () ->
                WorkDirValidator.validateAndCreate(withSecrets));

        Path target = tempDir.resolve("link-target");
        Files.createDirectories(target);
        Path link = tempDir.resolve("link-dir");
        boolean linked;
        try {
            Files.createSymbolicLink(link, target);
            linked = true;
        } catch (Exception e) {
            // Fall back to a Windows directory junction (reparse point), no privilege needed.
            try {
                Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J",
                        link.toString(), target.toString()).redirectErrorStream(true).start();
                p.getInputStream().readAllBytes();
                linked = p.waitFor() == 0 && Files.exists(link);
            } catch (Exception e2) {
                linked = false;
            }
        }
        assumeTrue(linked, "symlink/junction creation unavailable in this environment");
        assertThrows(IllegalArgumentException.class, () ->
                WorkDirValidator.validateAndCreate(link.resolve("work")));
    }

    @Test
    void secretAndPromptNeverReachStdout() throws Exception {
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream capturedOut = new ByteArrayOutputStream();
        ByteArrayOutputStream capturedErr = new ByteArrayOutputStream();
        String promptMarker = "STDOUT-PROMPT-MARKER-777";
        try {
            System.setOut(new PrintStream(capturedOut, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(capturedErr, true, StandardCharsets.UTF_8));
            send("/v1/blockgen/generate",
                    generateJson("srv-leak-1", "playerkey123456", promptMarker, BlockResolution.R16), SECRET);
            send("/v1/blockgen/generate",
                    generateJson("srv-leak-2", "playerkey123456", promptMarker, BlockResolution.R16), "bad-secret-999");
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
        String all = capturedOut.toString(StandardCharsets.UTF_8) + capturedErr.toString(StandardCharsets.UTF_8);
        assertFalse(all.contains(SECRET));
        assertFalse(all.contains("bad-secret-999"));
        assertFalse(all.contains(promptMarker));
    }

    @Test
    void gracefulShutdownStopsWorkerIdempotently() throws Exception {
        RunningWorker extra = startWorker(tempDir.resolve("work-shutdown"), mockAi);
        String extraBase = "http://127.0.0.1:" + extra.port();
        var h = http.send(HttpRequest.newBuilder(URI.create(extraBase + "/healthz")).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, h.statusCode());
        extra.close();
        extra.close(); // idempotent
        assertThrows(IOException.class, () ->
                http.send(HttpRequest.newBuilder(URI.create(extraBase + "/healthz")).GET().build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)));
    }

    @Test
    void scriptAstDirectValidationSanity() {
        // Placeholder guard: AST-level forbidden operation check used by the validator.
        var ast = BlockScriptAst.of(List.of(new BlockScriptAst.ScriptNode(
                BlockScriptAst.Trigger.ON_PLACE, BlockScriptAst.Condition.ALWAYS, BlockScriptAst.ActionKind.MESSAGE,
                null, null, null, "see https://example.invalid/x", null, null, null, null, null, null, null, null, 0)));
        assertThrows(IllegalArgumentException.class, ast::validate);
    }
}
