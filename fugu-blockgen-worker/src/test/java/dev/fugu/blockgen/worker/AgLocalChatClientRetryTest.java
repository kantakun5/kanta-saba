package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockGenEffort;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.blocks.CustomModelAst;
import dev.fugu.contracts.blocks.ModelItemHint;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;

/**
 * B-266: only a first-attempt {@code MODEL_AST_INVALID} (empty content,
 * malformed/schema-invalid JSON, resolution mismatch) is retried exactly once,
 * within the remaining {@code requestTimeout} budget. All other failures are
 * not retried. Driven by a scripted loopback HTTP server; no real AI bridge.
 */
class AgLocalChatClientRetryTest {

    // ----- scripted loopback AI server -----

    record Step(int status, String body, long delayMillis, String location) {}

    static final class ScriptedAiServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor;
        private final List<Step> steps;
        private final AtomicInteger requestCount = new AtomicInteger();
        final List<String> bodies = new CopyOnWriteArrayList<>();
        volatile Runnable onFirstRequest;

        ScriptedAiServer(List<Step> steps) throws IOException {
            this.steps = List.copyOf(steps);
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", this::handle);
            executor = Executors.newCachedThreadPool(runnable -> {
                Thread thread = new Thread(runnable, "scripted-ai-retry-test");
                thread.setDaemon(true);
                return thread;
            });
            server.setExecutor(executor);
            server.start();
        }

        int port() {
            return server.getAddress().getPort();
        }

        int requestCount() {
            return requestCount.get();
        }

        private void handle(HttpExchange exchange) {
            int index = requestCount.getAndIncrement();
            try {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                bodies.add(body);
                if (index == 0 && onFirstRequest != null) {
                    onFirstRequest.run();
                }
                Step step = steps.get(Math.min(index, steps.size() - 1));
                if (step.delayMillis() > 0) {
                    Thread.sleep(step.delayMillis());
                }
                byte[] response = step.body().getBytes(StandardCharsets.UTF_8);
                if (step.location() != null) {
                    exchange.getResponseHeaders().set("Location", step.location());
                }
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(step.status(), response.length);
                exchange.getResponseBody().write(response);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException ignored) {
                // Test server: the client may already have timed out / gone away.
            } finally {
                exchange.close();
            }
        }

        @Override
        public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    // ----- helpers -----

    private static String outerJson(String content) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        message.put("content", content);
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("message", message);
        Map<String, Object> outer = new LinkedHashMap<>();
        outer.put("choices", List.of(choice));
        return StrictJson.stringify(outer);
    }

    private static Step okWithContent(String content) {
        return new Step(200, outerJson(content), 0, null);
    }

    private static Step validStep(BlockResolution resolution) {
        return okWithContent(ModelAstParser.toJson(AstTestFixtures.simpleAst(resolution, 0x202020)));
    }

    private static Step emptyStep() {
        return okWithContent("");
    }

    private static AgLocalChatClient client(ScriptedAiServer server) {
        return client(server, Duration.ofSeconds(10));
    }

    private static AgLocalChatClient client(ScriptedAiServer server, Duration requestTimeout) {
        return new AgLocalChatClient(
                URI.create("http://127.0.0.1:" + server.port() + "/v1"), "test-model",
                AgLocalChatClient.defaultClient(), requestTimeout);
    }

    private static AgLocalChatClient client(ScriptedAiServer server, Duration requestTimeout,
                                            LongSupplier nanoClock) {
        return new AgLocalChatClient(
                URI.create("http://127.0.0.1:" + server.port() + "/v1"), "test-model",
                AgLocalChatClient.defaultClient(), requestTimeout, nanoClock);
    }

    private static BlockGenDtos.GenerateRequest generateRequest(BlockResolution resolution) {
        return AstTestFixtures.generateRequest("retry-req-1", "playerkey123456", resolution);
    }

    /** Both recorded request bodies must be byte-identical with the expected payload fields. */
    private static void assertIdenticalWellFormedPayloads(ScriptedAiServer server) {
        assertEquals(2, server.bodies.size());
        assertEquals(server.bodies.get(0), server.bodies.get(1), "retry payload must be identical");
        Map<String, Object> payload = StrictJson.parseObject(server.bodies.get(0));
        assertEquals("test-model", payload.get("model"));
        assertEquals(0L, payload.get("temperature"));
        List<Object> messages = StrictJson.asArray(payload.get("messages"), "messages");
        assertEquals(2, messages.size());
        assertEquals("system", StrictJson.asObject(messages.get(0), "system").get("role"));
        Map<String, Object> user = StrictJson.asObject(messages.get(1), "user");
        assertEquals("user", user.get("role"));
        assertTrue(StrictJson.asString(user.get("content"), "content").contains("make a stone block")
                        || StrictJson.asString(user.get("content"), "content").contains("make it blueish"),
                "user prompt forwarded");
    }

    private static void assertWorkerCode(CustomBlockErrorCode expected, WorkerException exception) {
        assertEquals(expected, exception.code());
    }

    // ----- retry succeeds -----

    @Test
    void emptyContentRetriesOnceThenSucceeds() throws Exception {
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(emptyStep(), validStep(BlockResolution.R16)))) {
            CustomModelAst ast = client(server).generate(generateRequest(BlockResolution.R16));
            assertEquals(BlockResolution.R16, ast.resolution());
            assertEquals(2, server.requestCount());
            assertIdenticalWellFormedPayloads(server);
        }
    }

    @Test
    void malformedJsonContentRetriesOnceThenSucceeds() throws Exception {
        try (ScriptedAiServer server = new ScriptedAiServer(
                List.of(okWithContent("{not json at all"), validStep(BlockResolution.R16)))) {
            CustomModelAst ast = client(server).generate(generateRequest(BlockResolution.R16));
            assertEquals(BlockResolution.R16, ast.resolution());
            assertEquals(2, server.requestCount());
        }
    }

    @Test
    void schemaInvalidJsonRetriesOnceThenSucceeds() throws Exception {
        try (ScriptedAiServer server = new ScriptedAiServer(
                List.of(okWithContent("{\"astVersion\":1}"), validStep(BlockResolution.R16)))) {
            CustomModelAst ast = client(server).generate(generateRequest(BlockResolution.R16));
            assertEquals(BlockResolution.R16, ast.resolution());
            assertEquals(2, server.requestCount());
        }
    }

    @Test
    void resolutionMismatchRetriesOnceThenSucceeds() throws Exception {
        try (ScriptedAiServer server = new ScriptedAiServer(
                List.of(validStep(BlockResolution.R32), validStep(BlockResolution.R16)))) {
            CustomModelAst ast = client(server).generate(generateRequest(BlockResolution.R16));
            assertEquals(BlockResolution.R16, ast.resolution());
            assertEquals(2, server.requestCount());
        }
    }

    @Test
    void generateForEditEmptyContentRetriesOnceThenSucceeds() throws Exception {
        CustomModelAst base = AstTestFixtures.simpleAst(BlockResolution.R16, 0x101010);
        BlockGenDtos.EditRequest request = AstTestFixtures.editRequest(
                "retry-edit-1", "playerkey123456", BlockResolution.R16, base,
                "make it blueish", System.currentTimeMillis() + 60_000);
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(emptyStep(), validStep(BlockResolution.R16)))) {
            CustomModelAst ast = client(server).generateForEdit(request);
            assertEquals(BlockResolution.R16, ast.resolution());
            assertEquals(2, server.requestCount());
            assertIdenticalWellFormedPayloads(server);
        }
    }

    @Test
    void firstAttemptSuccessIsNotRetried() throws Exception {
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(validStep(BlockResolution.R16)))) {
            CustomModelAst ast = client(server).generate(generateRequest(BlockResolution.R16));
            assertEquals(BlockResolution.R16, ast.resolution());
            assertEquals(1, server.requestCount());
        }
    }

    // ----- retry exhausted -----

    @Test
    void bothAttemptsInvalidThrowsModelAstInvalidAndStopsAtTwo() throws Exception {
        // The third step would succeed: it proves there is no third attempt.
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(
                emptyStep(), okWithContent("{broken"), validStep(BlockResolution.R16)))) {
            WorkerException exception = assertThrows(WorkerException.class,
                    () -> client(server).generate(generateRequest(BlockResolution.R16)));
            assertWorkerCode(CustomBlockErrorCode.MODEL_AST_INVALID, exception);
            assertEquals(2, server.requestCount());
        }
    }

    @Test
    void resolutionMismatchTwiceThrowsModelAstInvalidAndStopsAtTwo() throws Exception {
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(
                validStep(BlockResolution.R32), validStep(BlockResolution.R64), validStep(BlockResolution.R16)))) {
            WorkerException exception = assertThrows(WorkerException.class,
                    () -> client(server).generate(generateRequest(BlockResolution.R16)));
            assertWorkerCode(CustomBlockErrorCode.MODEL_AST_INVALID, exception);
            assertEquals(2, server.requestCount());
        }
    }

    // ----- non-retryable failures -----

    @Test
    void httpErrorAndRedirectStatusesAreNotRetried() throws Exception {
        for (int status : new int[] {500, 503, 302}) {
            String location = status == 302 ? "http://127.0.0.1:1/elsewhere" : null;
            try (ScriptedAiServer server = new ScriptedAiServer(List.of(
                    new Step(status, "boom", 0, location), validStep(BlockResolution.R16)))) {
                WorkerException exception = assertThrows(WorkerException.class,
                        () -> client(server).generate(generateRequest(BlockResolution.R16)));
                assertWorkerCode(CustomBlockErrorCode.WORKER_UNAVAILABLE, exception);
                assertEquals(1, server.requestCount(), "status " + status + " must not be retried");
            }
        }
    }

    @Test
    void oversizedResponseIsNotRetried() throws Exception {
        String hugeBody = outerJson("x".repeat(AgLocalChatClient.MAX_AI_RESPONSE_BYTES + 1024));
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(
                new Step(200, hugeBody, 0, null), validStep(BlockResolution.R16)))) {
            WorkerException exception = assertThrows(WorkerException.class,
                    () -> client(server).generate(generateRequest(BlockResolution.R16)));
            assertWorkerCode(CustomBlockErrorCode.WORKER_UNAVAILABLE, exception);
            assertEquals(1, server.requestCount());
        }
    }

    @Test
    void timeoutIsNotRetried() throws Exception {
        // 500ms client timeout against a 3s-delayed response: wide, stable margin.
        Step delayed = new Step(200,
                outerJson(ModelAstParser.toJson(AstTestFixtures.simpleAst(BlockResolution.R16, 0x202020))),
                3_000, null);
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(delayed, validStep(BlockResolution.R16)))) {
            WorkerException exception = assertThrows(WorkerException.class,
                    () -> client(server, Duration.ofMillis(500)).generate(generateRequest(BlockResolution.R16)));
            assertWorkerCode(CustomBlockErrorCode.TIMEOUT, exception);
            assertEquals(1, server.requestCount());
        }
    }

    // ----- budget -----

    @Test
    void budgetExhaustedAfterFirstAttemptIsNotRetried() throws Exception {
        Duration budget = Duration.ofSeconds(10);
        AtomicLong fakeNanos = new AtomicLong(0);
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(emptyStep(), validStep(BlockResolution.R16)))) {
            // Simulate the first attempt consuming more than the whole budget.
            server.onFirstRequest = () -> fakeNanos.addAndGet(budget.toNanos() + Duration.ofSeconds(1).toNanos());
            WorkerException exception = assertThrows(WorkerException.class,
                    () -> client(server, budget, fakeNanos::get).generate(generateRequest(BlockResolution.R16)));
            assertWorkerCode(CustomBlockErrorCode.MODEL_AST_INVALID, exception);
            assertEquals(1, server.requestCount());
        }
    }

    // ----- B-267 effort profiles -----

    private static AgLocalChatClient heliumClient(ScriptedAiServer server) {
        return new AgLocalChatClient(
                URI.create("http://127.0.0.1:" + server.port() + "/v1"), "gemini-helium-medium");
    }

    private static BlockGenDtos.GenerateRequest generateRequestWithEffort(BlockGenEffort effort) {
        return new BlockGenDtos.GenerateRequest(
                "retry-effort-1", "draft-1", "playerkey123456", 0, "make a stone block",
                BlockResolution.R16, AstTestFixtures.physics(), System.currentTimeMillis() + 600_000, effort);
    }

    private static String payloadModel(ScriptedAiServer server, int index) {
        return StrictJson.asString(StrictJson.parseObject(server.bodies.get(index)).get("model"), "model");
    }

    @Test
    void budgetAndModelSelectionForAllEfforts() {
        URI base = URI.create("http://127.0.0.1:28895/v1");

        AgLocalChatClient helium = new AgLocalChatClient(base, "gemini-helium-medium");
        assertEquals(BlockGenEffort.MEDIUM, helium.defaultEffort());
        assertEquals("gemini-helium-medium", helium.modelFor(null));
        assertEquals(Duration.ofMillis(120_000), helium.budgetFor(null));
        for (BlockGenEffort effort : BlockGenEffort.values()) {
            assertEquals(effort.modelId(), helium.modelFor(effort), effort.name());
            assertEquals(Duration.ofMillis(effort.aiBudgetMs()), helium.budgetFor(effort), effort.name());
        }

        AgLocalChatClient heliumHigh = new AgLocalChatClient(base, "gemini-helium-high");
        assertEquals(BlockGenEffort.HIGH, heliumHigh.defaultEffort());
        assertEquals("gemini-helium-high", heliumHigh.modelFor(null));
        assertEquals(Duration.ofMillis(240_000), heliumHigh.budgetFor(null));

        AgLocalChatClient custom = new AgLocalChatClient(base, "test-model");
        assertEquals(BlockGenEffort.MEDIUM, custom.defaultEffort());
        assertEquals("test-model", custom.modelFor(null));
        assertEquals("test-model", custom.modelFor(BlockGenEffort.HIGH));
        assertEquals(Duration.ofMillis(120_000), custom.budgetFor(null));
        assertEquals(Duration.ofMillis(240_000), custom.budgetFor(BlockGenEffort.HIGH));

        // Fixed-Duration test hooks: fixed value only when the request effort is unset.
        AgLocalChatClient fixed = new AgLocalChatClient(base, "test-model",
                AgLocalChatClient.defaultClient(), Duration.ofSeconds(5));
        assertEquals(Duration.ofSeconds(5), fixed.budgetFor(null));
        assertEquals(Duration.ofMillis(60_000), fixed.budgetFor(BlockGenEffort.LOW));
        assertEquals("test-model", fixed.modelFor(BlockGenEffort.XHIGH));

        // Legacy null Duration on the test hook keeps the old 60s fixed timeout.
        AgLocalChatClient fixedNull = new AgLocalChatClient(base, "test-model",
                AgLocalChatClient.defaultClient(), null, () -> 0L);
        assertEquals(Duration.ofSeconds(60), fixedNull.budgetFor(null));
        assertEquals(Duration.ofMillis(240_000), fixedNull.budgetFor(BlockGenEffort.HIGH));

        AgLocalChatClient fixedHelium = new AgLocalChatClient(base, "gemini-helium-low",
                AgLocalChatClient.defaultClient(), Duration.ofSeconds(5), () -> 0L);
        assertEquals(BlockGenEffort.LOW, fixedHelium.defaultEffort());
        assertEquals(Duration.ofSeconds(5), fixedHelium.budgetFor(null));
        assertEquals(Duration.ofMillis(240_000), fixedHelium.budgetFor(BlockGenEffort.HIGH));
        assertEquals("gemini-helium-low", fixedHelium.modelFor(null));
        assertEquals("gemini-helium-high", fixedHelium.modelFor(BlockGenEffort.HIGH));
    }

    @Test
    void requestEffortHighSwitchesHeliumModelAndRetryKeepsSameModelAndBody() throws Exception {
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(emptyStep(), validStep(BlockResolution.R16)))) {
            CustomModelAst ast = heliumClient(server).generate(generateRequestWithEffort(BlockGenEffort.HIGH));
            assertEquals(BlockResolution.R16, ast.resolution());
            assertEquals(2, server.requestCount());
            assertEquals(server.bodies.get(0), server.bodies.get(1), "retry payload must be identical");
            assertEquals("gemini-helium-high", payloadModel(server, 0));
            assertEquals("gemini-helium-high", payloadModel(server, 1));
        }
    }

    @Test
    void nullRequestEffortUsesConfiguredHeliumModel() throws Exception {
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(validStep(BlockResolution.R16)))) {
            CustomModelAst ast = heliumClient(server).generate(generateRequest(BlockResolution.R16));
            assertEquals(BlockResolution.R16, ast.resolution());
            assertEquals(1, server.requestCount());
            assertEquals("gemini-helium-medium", payloadModel(server, 0));
        }
    }

    @Test
    void requestEffortKeepsCustomModelFixed() throws Exception {
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(validStep(BlockResolution.R16)))) {
            CustomModelAst ast = client(server).generate(generateRequestWithEffort(BlockGenEffort.HIGH));
            assertEquals(BlockResolution.R16, ast.resolution());
            assertEquals(1, server.requestCount());
            assertEquals("test-model", payloadModel(server, 0));
        }
    }

    @Test
    void editRequestEffortSwitchesModelAndRetryKeepsSameModel() throws Exception {
        CustomModelAst base = AstTestFixtures.simpleAst(BlockResolution.R16, 0x101010);
        BlockGenDtos.EditRequest request = AstTestFixtures.editRequestWithEffort(
                "retry-edit-effort", "playerkey123456", BlockResolution.R16, base,
                "make it blueish", System.currentTimeMillis() + 600_000, BlockGenEffort.HIGH);
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(emptyStep(), validStep(BlockResolution.R16)))) {
            CustomModelAst ast = heliumClient(server).generateForEdit(request);
            assertEquals(BlockResolution.R16, ast.resolution());
            assertEquals(2, server.requestCount());
            assertEquals(server.bodies.get(0), server.bodies.get(1), "retry payload must be identical");
            assertEquals("gemini-helium-high", payloadModel(server, 0));
            assertEquals("gemini-helium-high", payloadModel(server, 1));
        }
    }

    @Test
    void requestEffortRetryUsesSelectedBudgetOverFixedTimeout() throws Exception {
        Duration fixed = Duration.ofSeconds(10);
        AtomicLong fakeNanos = new AtomicLong(0);
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(emptyStep(), validStep(BlockResolution.R16)))) {
            // First attempt "consumes" 20s of fake time: beyond the 10s fixed
            // timeout, but well inside the HIGH profile budget (240s).
            server.onFirstRequest = () -> fakeNanos.addAndGet(Duration.ofSeconds(20).toNanos());
            AgLocalChatClient client = new AgLocalChatClient(
                    URI.create("http://127.0.0.1:" + server.port() + "/v1"), "gemini-helium-medium",
                    AgLocalChatClient.defaultClient(), fixed, fakeNanos::get);
            CustomModelAst ast = client.generate(generateRequestWithEffort(BlockGenEffort.HIGH));
            assertEquals(BlockResolution.R16, ast.resolution());
            assertEquals(2, server.requestCount(), "HIGH budget must allow the retry past the fixed timeout");
            assertEquals("gemini-helium-high", payloadModel(server, 0));
            assertEquals("gemini-helium-high", payloadModel(server, 1));
        }
    }

    @Test
    void nonPositiveRequestTimeoutIsRejected() {
        URI base = URI.create("http://127.0.0.1:28895/v1");
        assertThrows(IllegalArgumentException.class, () -> new AgLocalChatClient(
                base, "m", AgLocalChatClient.defaultClient(), Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> new AgLocalChatClient(
                base, "m", AgLocalChatClient.defaultClient(), Duration.ofSeconds(-1)));
    }

    // ----- B-268: catalog itemId response validation -----

    private static final ModelItemHint RUBY = new ModelItemHint("fugu_raid:ruby_orb", "Ruby Orb", 0xFF0000);
    private static final ModelItemHint LENS = new ModelItemHint("fugu_raid:lens", "Abyssal Lens", 0xA1B2C3);
    private static final String UNLISTED_ITEM = "fugu_raid:not_listed";

    private static CustomModelAst astWithItemId(BlockResolution resolution, String itemId) {
        CustomModelAst base = AstTestFixtures.simpleAst(resolution, 0x202020);
        CustomModelAst.Material material = new CustomModelAst.Material(
                "mat", 0x202020, 0, 128,
                List.of(CustomModelAst.TextureOp.fill(0x202020)), 120, itemId);
        return new CustomModelAst(base.astVersion(), base.footprint(), base.resolution(),
                List.of(material), base.vertices(), base.polygons(), base.effects());
    }

    private static Step stepWithItemId(String itemId) {
        return okWithContent(ModelAstParser.toJson(astWithItemId(BlockResolution.R16, itemId)));
    }

    private static AgLocalChatClient clientWithCliCatalog(ScriptedAiServer server, List<ModelItemHint> catalog) {
        return new AgLocalChatClient(
                URI.create("http://127.0.0.1:" + server.port() + "/v1"), "test-model",
                AgLocalChatClient.defaultClient(), Duration.ofSeconds(10), System::nanoTime, null, catalog);
    }

    private static BlockGenDtos.GenerateRequest generateRequestWithCatalog(List<ModelItemHint> catalog) {
        return new BlockGenDtos.GenerateRequest(
                "retry-cat-1", "draft-1", "playerkey123456", 0, "make a stone block",
                BlockResolution.R16, AstTestFixtures.physics(), System.currentTimeMillis() + 600_000,
                null, catalog);
    }

    @Test
    void catalogItemIdInRequestCatalogIsAcceptedWithoutRetry() throws Exception {
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(stepWithItemId(RUBY.id())))) {
            CustomModelAst ast = client(server).generate(generateRequestWithCatalog(List.of(RUBY, LENS)));
            assertEquals(RUBY.id(), ast.materials().get(0).itemId());
            assertEquals(120, ast.materials().get(0).emissive());
            assertEquals(1, server.requestCount());
        }
    }

    @Test
    void catalogItemIdOutsideRequestCatalogRetriesOnceThenSucceeds() throws Exception {
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(
                stepWithItemId(UNLISTED_ITEM), stepWithItemId(RUBY.id())))) {
            CustomModelAst ast = client(server).generate(generateRequestWithCatalog(List.of(RUBY)));
            assertEquals(RUBY.id(), ast.materials().get(0).itemId());
            assertEquals(2, server.requestCount());
            assertEquals(server.bodies.get(0), server.bodies.get(1), "retry payload must be identical");
        }
    }

    @Test
    void itemIdWithEmptyCatalogRetriesOnceThenSucceeds() throws Exception {
        // Legacy request (no catalog) + legacy client (no CLI catalog): any itemId is invalid.
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(
                stepWithItemId(RUBY.id()), validStep(BlockResolution.R16)))) {
            CustomModelAst ast = client(server).generate(generateRequest(BlockResolution.R16));
            assertEquals(BlockResolution.R16, ast.resolution());
            assertEquals(2, server.requestCount());
        }
    }

    @Test
    void cliDefaultCatalogItemIdIsAcceptedWhenRequestCatalogEmpty() throws Exception {
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(stepWithItemId(RUBY.id())))) {
            CustomModelAst ast = clientWithCliCatalog(server, List.of(RUBY))
                    .generate(generateRequest(BlockResolution.R16));
            assertEquals(RUBY.id(), ast.materials().get(0).itemId());
            assertEquals(1, server.requestCount(), "CLI-default catalog must be the effective catalog");
        }
    }

    @Test
    void requestCatalogWinsOverCliCatalogForValidation() throws Exception {
        // Client CLI catalog knows RUBY, but the request catalog (LENS only) wins:
        // a RUBY itemId must be rejected and retried; a LENS itemId then succeeds.
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(
                stepWithItemId(RUBY.id()), stepWithItemId(LENS.id())))) {
            CustomModelAst ast = clientWithCliCatalog(server, List.of(RUBY))
                    .generate(generateRequestWithCatalog(List.of(LENS)));
            assertEquals(LENS.id(), ast.materials().get(0).itemId());
            assertEquals(2, server.requestCount());
        }
    }

    @Test
    void catalogOutsideItemIdTwiceThrowsModelAstInvalidAndStopsAtTwo() throws Exception {
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(
                stepWithItemId(UNLISTED_ITEM), stepWithItemId(UNLISTED_ITEM), validStep(BlockResolution.R16)))) {
            WorkerException exception = assertThrows(WorkerException.class,
                    () -> client(server).generate(generateRequestWithCatalog(List.of(RUBY))));
            assertWorkerCode(CustomBlockErrorCode.MODEL_AST_INVALID, exception);
            assertEquals(2, server.requestCount(), "catalog mismatch retries exactly once");
        }
    }

    @Test
    void editCatalogOutsideItemIdRetriesOnceThenSucceeds() throws Exception {
        CustomModelAst base = AstTestFixtures.simpleAst(BlockResolution.R16, 0x101010);
        String baseJson = ModelAstParser.toJson(base);
        BlockGenDtos.EditRequest request = new BlockGenDtos.EditRequest(
                "retry-edit-cat-1", "draft-1", "playerkey123456", 0,
                Sha256.hex(baseJson), baseJson, "make it blueish", BlockResolution.R16,
                System.currentTimeMillis() + 600_000, null, List.of(RUBY));
        try (ScriptedAiServer server = new ScriptedAiServer(List.of(
                stepWithItemId(UNLISTED_ITEM), stepWithItemId(RUBY.id())))) {
            CustomModelAst ast = client(server).generateForEdit(request);
            assertEquals(RUBY.id(), ast.materials().get(0).itemId());
            assertEquals(2, server.requestCount());
        }
    }
}
