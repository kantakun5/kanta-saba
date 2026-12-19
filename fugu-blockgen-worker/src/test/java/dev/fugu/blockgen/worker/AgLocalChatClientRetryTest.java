package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.blocks.CustomModelAst;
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

    @Test
    void nonPositiveRequestTimeoutIsRejected() {
        URI base = URI.create("http://127.0.0.1:28895/v1");
        assertThrows(IllegalArgumentException.class, () -> new AgLocalChatClient(
                base, "m", AgLocalChatClient.defaultClient(), Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> new AgLocalChatClient(
                base, "m", AgLocalChatClient.defaultClient(), Duration.ofSeconds(-1)));
    }
}
