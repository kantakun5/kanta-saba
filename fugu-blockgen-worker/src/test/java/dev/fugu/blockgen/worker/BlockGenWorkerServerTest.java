package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.net.httpserver.HttpServer;
import dev.fugu.contracts.blocks.BlockGenEffort;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockScriptAst;
import dev.fugu.contracts.blocks.CustomModelAst;
import dev.fugu.contracts.blocks.ModelItemHint;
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

        static CustomModelAst mockAst(BlockResolution res) {
            return AstTestFixtures.simpleAst(res, 0x202020);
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
                String content = ModelAstParser.toJson(mockAst(resolution));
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
        return sendTo(base(), path, json, secret);
    }

    private HttpResponse<String> sendTo(String baseUrl, String path, String json, String secret) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + path))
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

    /** Generate JSON with optional effort (any JSON value) and optional deadline. */
    private static String generateJsonWithEffort(String id, String playerKey, String prompt,
                                                 BlockResolution res, Object effort, boolean includeEffort,
                                                 Long deadlineEpochMs) {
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
        if (deadlineEpochMs != null) m.put("deadlineEpochMs", deadlineEpochMs);
        if (includeEffort) m.put("effort", effort);
        return StrictJson.stringify(m);
    }

    /** Edit JSON with optional effort (any JSON value) and optional deadline. */
    private static String editJsonWithEffort(String id, String sha, String baseModelJson,
                                             BlockResolution res, Object effort, boolean includeEffort,
                                             Long deadlineEpochMs) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("requestId", id);
        m.put("draftId", "draft-1");
        m.put("playerKey", "playerkey123456");
        m.put("draftRev", 0L);
        m.put("baseModelSha256", sha);
        m.put("baseModelJson", baseModelJson);
        m.put("resolution", res.name());
        m.put("prompt", "make it blueish");
        if (deadlineEpochMs != null) m.put("deadlineEpochMs", deadlineEpochMs);
        if (includeEffort) m.put("effort", effort);
        return StrictJson.stringify(m);
    }

    private static Map<String, Object> catalogEntry(String id, String name, long colorRgb) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("id", id);
        e.put("name", name);
        e.put("colorRgb", colorRgb);
        return e;
    }

    /** Generate JSON with an optional raw {@code itemCatalog} value (any JSON value). */
    private static String generateJsonWithCatalog(String id, Object catalog, boolean includeCatalog) {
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
        m.put("playerKey", "playerkey123456");
        m.put("draftRev", 0L);
        m.put("prompt", "stone");
        m.put("resolution", "R16");
        m.put("physics", physics);
        m.put("deadlineEpochMs", System.currentTimeMillis() + 60_000);
        if (includeCatalog) m.put("itemCatalog", catalog);
        return StrictJson.stringify(m);
    }

    /** Edit JSON with an optional raw {@code itemCatalog} value (any JSON value). */
    private static String editJsonWithCatalog(String id, String sha, String baseModelJson,
                                              Object catalog, boolean includeCatalog) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("requestId", id);
        m.put("draftId", "draft-1");
        m.put("playerKey", "playerkey123456");
        m.put("draftRev", 0L);
        m.put("baseModelSha256", sha);
        m.put("baseModelJson", baseModelJson);
        m.put("resolution", "R16");
        m.put("prompt", "make it blueish");
        m.put("deadlineEpochMs", System.currentTimeMillis() + 60_000);
        if (includeCatalog) m.put("itemCatalog", catalog);
        return StrictJson.stringify(m);
    }

    /** Captures the parsed request so deadline/effort defaults can be asserted exactly. */
    static final class CapturingGenerator implements BlockAstGenerator {
        volatile dev.fugu.contracts.blocks.BlockGenDtos.GenerateRequest lastGenerate;
        volatile dev.fugu.contracts.blocks.BlockGenDtos.EditRequest lastEdit;

        @Override
        public CustomModelAst generate(dev.fugu.contracts.blocks.BlockGenDtos.GenerateRequest req) {
            lastGenerate = req;
            return AstTestFixtures.simpleAst(req.resolution(), 0x334455);
        }

        @Override
        public CustomModelAst generateForEdit(dev.fugu.contracts.blocks.BlockGenDtos.EditRequest req) {
            lastEdit = req;
            return AstTestFixtures.simpleAst(req.resolution(), 0x556677);
        }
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
        assertEquals(parsed.get("previewSha256"), hex(png));
        assertFalse(resp.body().contains("\"textureSha256\""), "old key must be gone");
        assertFalse(resp.body().contains("\"textureAst\""), "old key must be gone");
        assertTrue(resp.body().contains("\"modelAst\""), resp.body());
        var decoded = DeterministicPngCodec.decode(png);
        assertEquals(384, decoded.width());
        assertEquals(384, decoded.height());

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
        assertTrue(resp.body().contains("MODEL_AST_INVALID"), resp.body());
    }

    @Test
    void effortFieldAcceptedOmittedNullAndRejectedInvalid() throws Exception {
        long deadline = System.currentTimeMillis() + 600_000;

        var high = send("/v1/blockgen/generate", generateJsonWithEffort(
                "srv-effort-high", "playerkey123456", "stone", BlockResolution.R16, "high", true, deadline), SECRET);
        assertEquals(200, high.statusCode(), high.body());
        assertTrue(high.body().contains("\"status\":\"SUCCEEDED\""), high.body());

        var explicitNull = send("/v1/blockgen/generate", generateJsonWithEffort(
                "srv-effort-null", "playerkey123456", "stone", BlockResolution.R16, null, true, deadline), SECRET);
        assertEquals(200, explicitNull.statusCode(), explicitNull.body());

        var omitted = send("/v1/blockgen/generate", generateJsonWithEffort(
                "srv-effort-omitted", "playerkey123456", "stone", BlockResolution.R16, null, false, deadline), SECRET);
        assertEquals(200, omitted.statusCode(), omitted.body());

        for (Object bad : new Object[] {"ultra-marker", "HIGH", 123L}) {
            var resp = send("/v1/blockgen/generate", generateJsonWithEffort(
                    "srv-effort-bad-" + bad, "playerkey123456", "stone", BlockResolution.R16, bad, true, deadline), SECRET);
            assertEquals(400, resp.statusCode(), "effort=" + bad + " body=" + resp.body());
            assertTrue(resp.body().contains("INVALID_ARGUMENT"), resp.body());
        }
        var badBody = send("/v1/blockgen/generate", generateJsonWithEffort(
                "srv-effort-bad-leak", "playerkey123456", "stone", BlockResolution.R16,
                "ultra-marker", true, deadline), SECRET);
        assertEquals(400, badBody.statusCode(), badBody.body());
        assertFalse(badBody.body().contains("ultra-marker"), "invalid effort input must not be echoed");

        // Edit path: valid effort accepted, uppercase rejected.
        String baseJson = ModelAstParser.toJson(AstTestFixtures.deskAst(BlockResolution.R16));
        String sha = Sha256.hex(baseJson);
        var editHigh = send("/v1/blockgen/edit", editJsonWithEffort(
                "srv-edit-effort-high", sha, baseJson, BlockResolution.R16, "xhigh", true, deadline), SECRET);
        assertEquals(200, editHigh.statusCode(), editHigh.body());
        var editBad = send("/v1/blockgen/edit", editJsonWithEffort(
                "srv-edit-effort-bad", sha, baseJson, BlockResolution.R16, "XHIGH", true, deadline), SECRET);
        assertEquals(400, editBad.statusCode(), editBad.body());
        assertTrue(editBad.body().contains("INVALID_ARGUMENT"), editBad.body());
    }

    private static void assertDeadlineWindow(long actual, long before, long after, long expectedMs) {
        assertTrue(actual >= before + expectedMs && actual <= after + expectedMs,
                "deadline " + actual + " not in [" + (before + expectedMs) + "," + (after + expectedMs) + "]");
    }

    @Test
    void omittedDeadlineUsesEffectiveEffortRequestDeadline() throws Exception {
        CapturingGenerator cap = new CapturingGenerator();
        WorkerConfig cfg = new WorkerConfig("127.0.0.1", 0, SECRET,
                URI.create("http://127.0.0.1:28895/v1"), "test-model", tempDir.resolve("work-cap"), false);
        try (RunningWorker extra = BlockGenWorkerMain.start(cfg, cap)) {
            String extraBase = "http://127.0.0.1:" + extra.port();

            // No effort, no deadline: config default (MEDIUM, 130s request deadline).
            long before = System.currentTimeMillis();
            var r1 = sendTo(extraBase, "/v1/blockgen/generate", generateJsonWithEffort(
                    "srv-cap-default", "playerkey123456", "stone", BlockResolution.R16, null, false, null), SECRET);
            long after = System.currentTimeMillis();
            assertEquals(200, r1.statusCode(), r1.body());
            assertEquals(null, cap.lastGenerate.effort());
            assertDeadlineWindow(cap.lastGenerate.deadlineEpochMs(), before, after,
                    BlockGenEffort.MEDIUM.requestDeadlineMs());

            // Effort low, no deadline: LOW request deadline (100s).
            before = System.currentTimeMillis();
            var r2 = sendTo(extraBase, "/v1/blockgen/generate", generateJsonWithEffort(
                    "srv-cap-low", "playerkey123456", "stone", BlockResolution.R16, "low", true, null), SECRET);
            after = System.currentTimeMillis();
            assertEquals(200, r2.statusCode(), r2.body());
            assertEquals(BlockGenEffort.LOW, cap.lastGenerate.effort());
            assertDeadlineWindow(cap.lastGenerate.deadlineEpochMs(), before, after,
                    BlockGenEffort.LOW.requestDeadlineMs());

            // Explicit deadline is preserved verbatim alongside an explicit effort.
            long explicit = System.currentTimeMillis() + 123_456;
            var r3 = sendTo(extraBase, "/v1/blockgen/generate", generateJsonWithEffort(
                    "srv-cap-explicit", "playerkey123456", "stone", BlockResolution.R16, "high", true, explicit), SECRET);
            assertEquals(200, r3.statusCode(), r3.body());
            assertEquals(BlockGenEffort.HIGH, cap.lastGenerate.effort());
            assertEquals(explicit, cap.lastGenerate.deadlineEpochMs());

            // Edit path: omitted effort+deadline uses the config default; xhigh uses 400s.
            String baseJson = ModelAstParser.toJson(AstTestFixtures.deskAst(BlockResolution.R16));
            String sha = Sha256.hex(baseJson);
            before = System.currentTimeMillis();
            var e1 = sendTo(extraBase, "/v1/blockgen/edit", editJsonWithEffort(
                    "srv-cap-edit-default", sha, baseJson, BlockResolution.R16, null, false, null), SECRET);
            after = System.currentTimeMillis();
            assertEquals(200, e1.statusCode(), e1.body());
            assertEquals(null, cap.lastEdit.effort());
            assertDeadlineWindow(cap.lastEdit.deadlineEpochMs(), before, after,
                    BlockGenEffort.MEDIUM.requestDeadlineMs());

            before = System.currentTimeMillis();
            var e2 = sendTo(extraBase, "/v1/blockgen/edit", editJsonWithEffort(
                    "srv-cap-edit-xhigh", sha, baseJson, BlockResolution.R16, "xhigh", true, null), SECRET);
            after = System.currentTimeMillis();
            assertEquals(200, e2.statusCode(), e2.body());
            assertEquals(BlockGenEffort.XHIGH, cap.lastEdit.effort());
            assertDeadlineWindow(cap.lastEdit.deadlineEpochMs(), before, after,
                    BlockGenEffort.XHIGH.requestDeadlineMs());
        }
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

    private static String editJson(String id, String sha, String baseModelJson, BlockResolution res) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("requestId", id);
        m.put("draftId", "draft-1");
        m.put("playerKey", "playerkey123456");
        m.put("draftRev", 0L);
        m.put("baseModelSha256", sha);
        m.put("baseModelJson", baseModelJson);
        m.put("resolution", res.name());
        m.put("prompt", "make it blueish");
        m.put("deadlineEpochMs", System.currentTimeMillis() + 60_000);
        return StrictJson.stringify(m);
    }

    @Test
    void editSuccessReturnsModelAstAndPreview() throws Exception {
        BlockResolution res = BlockResolution.R16;
        String baseJson = ModelAstParser.toJson(AstTestFixtures.deskAst(res));
        String sha = Sha256.hex(baseJson);
        var resp = send("/v1/blockgen/edit", editJson("srv-edit-1", sha, baseJson, res), SECRET);
        assertEquals(200, resp.statusCode(), resp.body());
        assertTrue(resp.body().contains("\"status\":\"SUCCEEDED\""));
        assertTrue(resp.body().contains("\"modelAst\""), resp.body());
        Map<String, Object> parsed = StrictJson.parseObject(resp.body());
        byte[] png = Base64.getDecoder().decode(StrictJson.asString(parsed.get("pngBase64"), "pngBase64"));
        assertEquals(parsed.get("previewSha256"), hex(png));
        var decoded = DeterministicPngCodec.decode(png);
        assertEquals(384, decoded.width());
        assertEquals(384, decoded.height());
        // The edit prompt was forwarded with the base model; no secret/playerKey leaks.
        String aiBody = mockAi.bodies.peek();
        assertTrue(aiBody != null && aiBody.contains("make it blueish"), "edit prompt forwarded");
        assertFalse(aiBody.contains(SECRET), "secret must never reach AI downstream");
        assertFalse(aiBody.contains("playerkey123456"), "playerKey must never reach AI downstream");
    }

    @Test
    void legacyEditPathReturns404() throws Exception {
        String baseJson = ModelAstParser.toJson(AstTestFixtures.deskAst(BlockResolution.R16));
        var resp = send("/v1/blockgen/edit-region",
                editJson("srv-edit-region-1", Sha256.hex(baseJson), baseJson, BlockResolution.R16), SECRET);
        assertEquals(404, resp.statusCode(), resp.body());
    }

    @Test
    void editShaMismatchRejected422BeforeAiCall() throws Exception {
        String baseJson = ModelAstParser.toJson(AstTestFixtures.deskAst(BlockResolution.R16));
        var resp = send("/v1/blockgen/edit",
                editJson("srv-edit-bad", "0".repeat(64), baseJson, BlockResolution.R16), SECRET);
        assertEquals(422, resp.statusCode(), resp.body());
        assertTrue(resp.body().contains("MODEL_HASH_MISMATCH"), resp.body());
        assertTrue(mockAi.bodies.isEmpty(), "AI must not be called when the base hash mismatches");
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

    // ----- B-268: itemCatalog wire field -----

    @Test
    void itemCatalogOmittedNullAndValidArrayAccepted() throws Exception {
        CapturingGenerator cap = new CapturingGenerator();
        WorkerConfig cfg = new WorkerConfig("127.0.0.1", 0, SECRET,
                URI.create("http://127.0.0.1:28895/v1"), "test-model", tempDir.resolve("work-cap-cat-ok"), false);
        try (RunningWorker extra = BlockGenWorkerMain.start(cfg, cap)) {
            String extraBase = "http://127.0.0.1:" + extra.port();

            // Omitted -> empty catalog (legacy compatibility).
            var omitted = sendTo(extraBase, "/v1/blockgen/generate",
                    generateJsonWithCatalog("srv-cat-omitted", null, false), SECRET);
            assertEquals(200, omitted.statusCode(), omitted.body());
            assertEquals(List.of(), cap.lastGenerate.itemCatalog());

            // Explicit null -> empty catalog.
            var explicitNull = sendTo(extraBase, "/v1/blockgen/generate",
                    generateJsonWithCatalog("srv-cat-null", null, true), SECRET);
            assertEquals(200, explicitNull.statusCode(), explicitNull.body());
            assertEquals(List.of(), cap.lastGenerate.itemCatalog());

            // Valid array -> DTO carries the exact hints.
            List<Object> catalog = List.of(
                    catalogEntry("fugu_raid:ruby_orb", "Ruby Orb", 16711680L),
                    catalogEntry("fugu_raid:lens", "Abyssal Lens", 10597059L));
            var valid = sendTo(extraBase, "/v1/blockgen/generate",
                    generateJsonWithCatalog("srv-cat-valid", catalog, true), SECRET);
            assertEquals(200, valid.statusCode(), valid.body());
            assertEquals(List.of(
                    new ModelItemHint("fugu_raid:ruby_orb", "Ruby Orb", 16711680),
                    new ModelItemHint("fugu_raid:lens", "Abyssal Lens", 10597059)),
                    cap.lastGenerate.itemCatalog());
            assertEquals(null, cap.lastGenerate.effort(), "effort stays unset when not sent");

            // Edit path: omitted -> empty, valid -> carried through.
            String baseJson = ModelAstParser.toJson(AstTestFixtures.deskAst(BlockResolution.R16));
            String sha = Sha256.hex(baseJson);
            var editOmitted = sendTo(extraBase, "/v1/blockgen/edit",
                    editJsonWithCatalog("srv-cat-edit-omitted", sha, baseJson, null, false), SECRET);
            assertEquals(200, editOmitted.statusCode(), editOmitted.body());
            assertEquals(List.of(), cap.lastEdit.itemCatalog());

            var editValid = sendTo(extraBase, "/v1/blockgen/edit",
                    editJsonWithCatalog("srv-cat-edit-valid", sha, baseJson, catalog, true), SECRET);
            assertEquals(200, editValid.statusCode(), editValid.body());
            assertEquals(2, cap.lastEdit.itemCatalog().size());
            assertEquals("fugu_raid:ruby_orb", cap.lastEdit.itemCatalog().get(0).id());
        }
    }

    @Test
    void itemCatalogInvalidValuesRejected400WithoutEcho() throws Exception {
        CapturingGenerator cap = new CapturingGenerator();
        WorkerConfig cfg = new WorkerConfig("127.0.0.1", 0, SECRET,
                URI.create("http://127.0.0.1:28895/v1"), "test-model", tempDir.resolve("work-cap-cat-bad"), false);
        try (RunningWorker extra = BlockGenWorkerMain.start(cfg, cap)) {
            String extraBase = "http://127.0.0.1:" + extra.port();
            String marker = "CATALOG-MARKER-XYZ";

            Map<String, Object> unknownKey = catalogEntry("fugu_raid:x", "X", 1L);
            unknownKey.put("extra", marker);
            Map<String, Object> missingName = new LinkedHashMap<>();
            missingName.put("id", "fugu_raid:x");
            missingName.put("colorRgb", 1L);
            Map<String, Object> badIdType = catalogEntry("fugu_raid:x", "X", 1L);
            badIdType.put("id", 7L);
            Map<String, Object> badNameType = catalogEntry("fugu_raid:x", "X", 1L);
            badNameType.put("name", 7L);
            Map<String, Object> badColorType = catalogEntry("fugu_raid:x", "X", 1L);
            badColorType.put("colorRgb", "1");
            Map<String, Object> floatColor = catalogEntry("fugu_raid:x", "X", 1L);
            floatColor.put("colorRgb", 1.5d);
            List<Object> many = new ArrayList<>();
            for (int i = 0; i < 33; i++) {
                many.add(catalogEntry("fugu_raid:item" + i, "Item " + i, 1L));
            }
            List<Object> withNull = new ArrayList<>();
            withNull.add(null);

            List<Object> badCatalogs = new ArrayList<>();
            badCatalogs.add(List.of(unknownKey)); // unknown key
            badCatalogs.add(List.of(missingName)); // missing key
            badCatalogs.add(List.of(badIdType)); // id type
            badCatalogs.add(List.of(badNameType)); // name type
            badCatalogs.add(List.of(badColorType)); // colorRgb type
            badCatalogs.add(List.of(floatColor)); // colorRgb non-integer
            badCatalogs.add(List.of( // duplicate id
                    catalogEntry("fugu_raid:dup", "One", 1L),
                    catalogEntry("fugu_raid:dup", "Two", 2L)));
            badCatalogs.add(many); // 33 entries
            badCatalogs.add(List.of(catalogEntry("BADID", "X", 1L))); // invalid id (no colon)
            badCatalogs.add(List.of(catalogEntry("Fugu_Raid:X", "X", 1L))); // invalid id (uppercase)
            badCatalogs.add(List.of(catalogEntry("fugu_raid:x", "Bad" + (char) 1 + "Name", 1L))); // control char in name
            badCatalogs.add(List.of(catalogEntry("fugu_raid:x", "", 1L))); // empty name
            badCatalogs.add(List.of(catalogEntry("fugu_raid:x", "X", -1L))); // color below range
            badCatalogs.add(List.of(catalogEntry("fugu_raid:x", "X", 16777216L))); // color above range
            badCatalogs.add(withNull); // null element
            badCatalogs.add(marker); // not an array (string)
            badCatalogs.add(catalogEntry("fugu_raid:x", "X", 1L)); // not an array (object)

            int index = 0;
            for (Object bad : badCatalogs) {
                cap.lastGenerate = null;
                var resp = sendTo(extraBase, "/v1/blockgen/generate",
                        generateJsonWithCatalog("srv-cat-bad-" + index, bad, true), SECRET);
                assertEquals(400, resp.statusCode(), "case " + index + " body=" + resp.body());
                assertTrue(resp.body().contains("INVALID_ARGUMENT"), resp.body());
                assertFalse(resp.body().contains(marker), "invalid catalog input must not be echoed");
                assertEquals(null, cap.lastGenerate, "generator must not be called for case " + index);
                index++;
            }

            // Edit path rejects the same way.
            String baseJson = ModelAstParser.toJson(AstTestFixtures.deskAst(BlockResolution.R16));
            String sha = Sha256.hex(baseJson);
            cap.lastEdit = null;
            var editBad = sendTo(extraBase, "/v1/blockgen/edit",
                    editJsonWithCatalog("srv-cat-edit-bad", sha, baseJson, List.of(unknownKey), true), SECRET);
            assertEquals(400, editBad.statusCode(), editBad.body());
            assertTrue(editBad.body().contains("INVALID_ARGUMENT"), editBad.body());
            assertFalse(editBad.body().contains(marker));
            assertEquals(null, cap.lastEdit);
        }
    }
}
