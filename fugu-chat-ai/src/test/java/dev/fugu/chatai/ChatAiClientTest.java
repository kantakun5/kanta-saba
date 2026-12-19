package dev.fugu.chatai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/**
 * Client tests use a fake {@link ChatAiClient.Transport} only — no real HTTP, API or secrets.
 * {@link ChatJson} body/extraction behaviour is covered here as well (client seam).
 */
class ChatAiClientTest {

    private static final String SECRET = "test-secret-value-not-real";

    private static final class FakeTransport implements ChatAiClient.Transport {
        ChatAiClient.Result next = new ChatAiClient.Result(200, successBody("こんにちは", 3, 2, 5));
        Exception toThrow;
        String lastUrl;
        String lastBearer;
        String lastBody;
        Duration lastTimeout;
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public ChatAiClient.Result post(String url, String bearer, String body, Duration timeout)
                throws IOException, InterruptedException {
            calls.incrementAndGet();
            lastUrl = url;
            lastBearer = bearer;
            lastBody = body;
            lastTimeout = timeout;
            if (toThrow instanceof InterruptedException interrupted) {
                throw interrupted;
            }
            if (toThrow instanceof IOException io) {
                throw io;
            }
            if (toThrow instanceof RuntimeException runtime) {
                throw runtime;
            }
            return next;
        }
    }

    private static String successBody(String content, int prompt, int completion, int total) {
        return "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\""
                + ChatJson.escape(content)
                + "\"}}],\"usage\":{\"prompt_tokens\":"
                + prompt
                + ",\"completion_tokens\":"
                + completion
                + ",\"total_tokens\":"
                + total
                + "}}";
    }

    private static ChatAiConfig localConfig() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("provider", "local");
        cfg.set("local.api-key-env", "FUGU_CHATAI_TEST_KEY");
        return ChatAiConfig.from(cfg);
    }

    private static ChatAiClient clientWith(ChatAiConfig config, FakeTransport transport) {
        return new ChatAiClient(
                config, transport, null, name -> "FUGU_CHATAI_TEST_KEY".equals(name) ? SECRET : null);
    }

    @Test
    void successParsesContentAndUsageAndSendsExpectedRequest() {
        FakeTransport transport = new FakeTransport();
        ChatAiClient client = clientWith(localConfig(), transport);
        ChatAiClient.ChatResult result =
                client.completeAsync(List.of(ChatAiClient.Message.user("質問です"))).join();

        assertTrue(result.isSuccess());
        assertEquals("こんにちは", result.content());
        assertNotNull(result.usage());
        assertEquals(3, result.usage().promptTokens());
        assertEquals(2, result.usage().completionTokens());
        assertEquals(5, result.usage().totalTokens());

        assertEquals(1, transport.calls.get());
        assertEquals("http://127.0.0.1:28895/v1/chat/completions", transport.lastUrl);
        assertEquals(SECRET, transport.lastBearer);
        assertEquals(Duration.ofSeconds(30), transport.lastTimeout);
        assertTrue(transport.lastBody.contains("\"stream\":false"));
        assertTrue(transport.lastBody.contains("\"model\":\"gemini-4-hydrogen-high\""));
        assertTrue(transport.lastBody.contains("\"role\":\"user\""));
        assertFalse(transport.lastBody.contains(SECRET), "key must never enter the request body");
        assertFalse(result.errorCode().contains(SECRET));
    }

    @Test
    void endpointNormalization() {
        FakeTransport transport = new FakeTransport();
        assertEquals(
                "http://127.0.0.1:28895/v1/chat/completions",
                clientWith(localConfig(), transport).endpoint());

        YamlConfiguration slash = new YamlConfiguration();
        slash.set("provider", "local");
        slash.set("local.base-url", "http://127.0.0.1:28895/v1///");
        assertEquals(
                "http://127.0.0.1:28895/v1/chat/completions",
                clientWith(ChatAiConfig.from(slash), transport).endpoint());

        YamlConfiguration full = new YamlConfiguration();
        full.set("provider", "local");
        full.set("local.base-url", "http://127.0.0.1:28895/v1/chat/completions");
        assertEquals(
                "http://127.0.0.1:28895/v1/chat/completions",
                clientWith(ChatAiConfig.from(full), transport).endpoint());

        YamlConfiguration bad = new YamlConfiguration();
        bad.set("provider", "local");
        bad.set("local.base-url", "ftp://example.invalid/v1");
        assertEquals("", clientWith(ChatAiConfig.from(bad), transport).endpoint());
    }

    @Test
    void httpErrorsAreBillingUnknownAndNeverRetried() {
        FakeTransport transport = new FakeTransport();
        transport.next = new ChatAiClient.Result(500, "server error");
        ChatAiClient.ChatResult result =
                clientWith(localConfig(), transport)
                        .completeAsync(List.of(ChatAiClient.Message.user("q")))
                        .join();
        assertEquals(ChatAiClient.Status.FAILURE_BILLING_UNKNOWN, result.status());
        assertEquals("http-500", result.errorCode());
        assertEquals(1, transport.calls.get(), "exactly one attempt, no retry/fallback");
    }

    @Test
    void redirectsAreNotFollowedAndClassifiedBillingUnknown() {
        FakeTransport transport = new FakeTransport();
        transport.next = new ChatAiClient.Result(301, "", "2", "");
        ChatAiClient.ChatResult result =
                clientWith(localConfig(), transport)
                        .completeAsync(List.of(ChatAiClient.Message.user("q")))
                        .join();
        assertEquals(ChatAiClient.Status.FAILURE_BILLING_UNKNOWN, result.status());
        assertEquals("http-301", result.errorCode());
        assertEquals(1, transport.calls.get());
    }

    @Test
    void transportFailuresAreBillingUnknown() {
        FakeTransport timeout = new FakeTransport();
        timeout.toThrow = new HttpTimeoutException("timed out");
        assertEquals(
                "timeout",
                clientWith(localConfig(), timeout)
                        .completeAsync(List.of(ChatAiClient.Message.user("q")))
                        .join()
                        .errorCode());

        FakeTransport io = new FakeTransport();
        io.toThrow = new IOException("connection reset");
        var ioResult =
                clientWith(localConfig(), io)
                        .completeAsync(List.of(ChatAiClient.Message.user("q")))
                        .join();
        assertEquals(ChatAiClient.Status.FAILURE_BILLING_UNKNOWN, ioResult.status());
        assertEquals("io-error", ioResult.errorCode());

        FakeTransport interrupted = new FakeTransport();
        interrupted.toThrow = new InterruptedException("stop");
        assertEquals(
                "interrupted",
                clientWith(localConfig(), interrupted)
                        .completeAsync(List.of(ChatAiClient.Message.user("q")))
                        .join()
                        .errorCode());
        Thread.interrupted(); // clear any restored interrupt flag on this thread

        FakeTransport runtime = new FakeTransport();
        runtime.toThrow = new IllegalStateException("boom " + SECRET);
        var runtimeResult =
                clientWith(localConfig(), runtime)
                        .completeAsync(List.of(ChatAiClient.Message.user("q")))
                        .join();
        assertEquals("transport-error", runtimeResult.errorCode());
        assertFalse(runtimeResult.errorCode().contains(SECRET));
    }

    @Test
    void nonIdentityEncodingRejectedCaseInsensitively() {
        FakeTransport gzip = new FakeTransport();
        gzip.next = new ChatAiClient.Result(200, successBody("x", 1, 1, 2), "", "gzip");
        var result =
                clientWith(localConfig(), gzip)
                        .completeAsync(List.of(ChatAiClient.Message.user("q")))
                        .join();
        assertEquals(ChatAiClient.Status.FAILURE_BILLING_UNKNOWN, result.status());
        assertEquals("non-identity-encoding", result.errorCode());

        FakeTransport identity = new FakeTransport();
        identity.next = new ChatAiClient.Result(200, successBody("x", 1, 1, 2), "", "Identity");
        assertTrue(
                clientWith(localConfig(), identity)
                        .completeAsync(List.of(ChatAiClient.Message.user("q")))
                        .join()
                        .isSuccess());
    }

    @Test
    void malformedSuccessPayloadsAreBillingUnknown() {
        assertInvalidResponse("not json at all");
        assertInvalidResponse("{\"error\":{\"message\":\"boom\"}}");
        assertInvalidResponse("{\"choices\":[]}");
        assertInvalidResponse("{\"choices\":[{\"message\":{\"content\":\"\"}}]}");
        assertInvalidResponse("{\"choices\":[{\"message\":{}}]}");
        assertInvalidResponse(successBody("x", 1, 1, 2) + " trailing");
    }

    private static void assertInvalidResponse(String body) {
        FakeTransport transport = new FakeTransport();
        transport.next = new ChatAiClient.Result(200, body);
        var result =
                clientWith(localConfig(), transport)
                        .completeAsync(List.of(ChatAiClient.Message.user("q")))
                        .join();
        assertEquals(
                ChatAiClient.Status.FAILURE_BILLING_UNKNOWN, result.status(), body);
        assertEquals("invalid-response", result.errorCode(), body);
    }

    @Test
    void missingUsageStillSucceedsWithNullUsage() {
        FakeTransport transport = new FakeTransport();
        transport.next =
                new ChatAiClient.Result(
                        200, "{\"choices\":[{\"message\":{\"content\":\"回答\"}}]}");
        var result =
                clientWith(localConfig(), transport)
                        .completeAsync(List.of(ChatAiClient.Message.user("q")))
                        .join();
        assertTrue(result.isSuccess());
        assertEquals("回答", result.content());
        assertNull(result.usage());
    }

    @Test
    void emptyUsageObjectStillSucceedsWithNullUsage() {
        // A-10: {"usage":{}} carries no usable counts -> usage stays null (billing-unknown
        // side in the service/budget layers), but a usable 2xx content still succeeds here.
        FakeTransport transport = new FakeTransport();
        transport.next =
                new ChatAiClient.Result(
                        200,
                        "{\"choices\":[{\"message\":{\"content\":\"回答\"}}],\"usage\":{}}");
        var result =
                clientWith(localConfig(), transport)
                        .completeAsync(List.of(ChatAiClient.Message.user("q")))
                        .join();
        assertTrue(result.isSuccess());
        assertEquals("回答", result.content());
        assertNull(result.usage());
    }

    @Test
    void usageAliasesAndMalformedUsage() {
        ChatJson json = new ChatJson();
        var alias =
                json.extractUsage(
                        "{\"usage\":{\"input_tokens\":7,\"output_tokens\":8}}");
        assertTrue(alias.isPresent());
        assertEquals(7, alias.get().promptTokens());
        assertEquals(8, alias.get().completionTokens());
        assertNull(alias.get().totalTokens());

        assertTrue(json.extractUsage("{\"usage\":{\"prompt_tokens\":\"7\"}}").isEmpty());
        assertTrue(json.extractUsage("{\"usage\":{\"prompt_tokens\":-1}}").isEmpty());
        assertTrue(json.extractUsage("{\"usage\":{\"prompt_tokens\":1.5}}").isEmpty());
        assertTrue(json.extractUsage("{\"choices\":[]}").isEmpty());
        assertTrue(json.extractUsage("garbage").isEmpty());

        // No usable token field at all (A-10): empty object / every field null -> empty,
        // while a partially present usage stays present with nulls for the missing fields.
        assertTrue(json.extractUsage("{\"usage\":{}}").isEmpty());
        assertTrue(
                json.extractUsage(
                                "{\"usage\":{\"prompt_tokens\":null,"
                                        + "\"completion_tokens\":null,\"total_tokens\":null}}")
                        .isEmpty());
        var partial =
                json.extractUsage("{\"usage\":{\"prompt_tokens\":null,\"completion_tokens\":2}}");
        assertTrue(partial.isPresent());
        assertNull(partial.get().promptTokens());
        assertEquals(2, partial.get().completionTokens());
        assertNull(partial.get().totalTokens());
    }

    @Test
    void oversizeResponseBodyIsBillingUnknown() {
        FakeTransport transport = new FakeTransport();
        // Default cap is 65536 bytes (config.yml); a larger 2xx body must be rejected.
        String big = successBody("x".repeat(70_000), 1, 1, 2);
        assertTrue(big.getBytes(StandardCharsets.UTF_8).length > 65_536);
        transport.next = new ChatAiClient.Result(200, big);
        var result =
                clientWith(localConfig(), transport)
                        .completeAsync(List.of(ChatAiClient.Message.user("q")))
                        .join();
        assertEquals(ChatAiClient.Status.FAILURE_BILLING_UNKNOWN, result.status());
        assertEquals("response-too-large", result.errorCode());
    }

    @Test
    void emptyMessagesAndInvalidRouteAreNotBilledAndNeverSent() {
        FakeTransport transport = new FakeTransport();
        ChatAiClient client = clientWith(localConfig(), transport);
        assertEquals(
                ChatAiClient.Status.FAILURE_NOT_BILLED,
                client.completeAsync(List.of()).join().status());
        assertEquals(
                ChatAiClient.Status.FAILURE_NOT_BILLED,
                client.completeAsync(null).join().status());
        assertEquals("empty-messages", client.completeAsync(List.of()).join().errorCode());

        YamlConfiguration bad = new YamlConfiguration();
        bad.set("provider", "local");
        bad.set("local.base-url", "ftp://example.invalid/v1");
        var badClient = clientWith(ChatAiConfig.from(bad), transport);
        var badResult =
                badClient.completeAsync(List.of(ChatAiClient.Message.user("q"))).join();
        assertEquals(ChatAiClient.Status.FAILURE_NOT_BILLED, badResult.status());
        assertEquals("invalid-route", badResult.errorCode());
        assertEquals(0, transport.calls.get(), "provably-unsent requests must not be sent");
    }

    @Test
    void keyResolutionUsesOnlyConfiguredEnvName() {
        FakeTransport transport = new FakeTransport();
        Map<String, String> env = Map.of("FUGU_CHATAI_TEST_KEY", SECRET);
        ChatAiClient client =
                new ChatAiClient(localConfig(), transport, null, env::get);
        client.completeAsync(List.of(ChatAiClient.Message.user("q"))).join();
        assertEquals(SECRET, transport.lastBearer);

        // Env name configured but value absent: bearer stays empty, nothing fabricated.
        ChatAiClient noValue = new ChatAiClient(localConfig(), transport, null, name -> null);
        noValue.completeAsync(List.of(ChatAiClient.Message.user("q"))).join();
        assertEquals("", transport.lastBearer);

        // No env name configured at all (defaults): bearer empty.
        FakeTransport transport2 = new FakeTransport();
        new ChatAiClient(ChatAiConfig.defaults(), transport2, null, name -> SECRET)
                .completeAsync(List.of(ChatAiClient.Message.user("q")))
                .join();
        assertEquals("", transport2.lastBearer);
    }

    @Test
    void closedClientRejectsWithoutSending() {
        FakeTransport transport = new FakeTransport();
        ChatAiClient client = clientWith(localConfig(), transport);
        client.close();
        var result = client.completeAsync(List.of(ChatAiClient.Message.user("q"))).join();
        assertEquals(ChatAiClient.Status.FAILURE_NOT_BILLED, result.status());
        assertEquals("client-closed", result.errorCode());
        assertEquals(0, transport.calls.get());
    }

    @Test
    void shutdownRejectsWithoutSendingAndIsIdempotent() {
        FakeTransport transport = new FakeTransport();
        ChatAiClient client = clientWith(localConfig(), transport);
        client.shutdown();
        client.shutdown();
        client.close(); // repeated close/shutdown must be harmless no-ops
        var result = client.completeAsync(List.of(ChatAiClient.Message.user("q"))).join();
        assertEquals(ChatAiClient.Status.FAILURE_NOT_BILLED, result.status());
        assertEquals("client-closed", result.errorCode());
        assertEquals(0, transport.calls.get());
    }

    @Test
    void closeDoesNotBlockWhileTransportIsInFlight() throws Exception {
        // A-3: reload runs on the main thread; close()/shutdown() must return immediately
        // even while a request is still in flight (JDK HttpClient.close() would wait).
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ChatAiClient.Transport blocking =
                (url, bearer, body, timeout) -> {
                    started.countDown();
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        throw new IOException("test latch timeout");
                    }
                    return new ChatAiClient.Result(200, successBody("遅い回答", 1, 1, 2));
                };
        ChatAiClient client =
                new ChatAiClient(localConfig(), blocking, null, name -> SECRET);
        var future = client.completeAsync(List.of(ChatAiClient.Message.user("q")));
        try {
            assertTrue(started.await(10, TimeUnit.SECONDS), "transport should have started");
            long startNanos = System.nanoTime();
            client.close();
            client.shutdown();
            long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
            assertTrue(
                    elapsedMillis < 2_000L,
                    "close/shutdown must not wait for the in-flight request: "
                            + elapsedMillis
                            + "ms");
        } finally {
            release.countDown();
        }
        // The already-submitted request still settles normally in the background.
        assertTrue(future.join().isSuccess());
        // New completions are rejected locally without touching the transport again.
        assertEquals(
                ChatAiClient.Status.FAILURE_NOT_BILLED,
                client.completeAsync(List.of(ChatAiClient.Message.user("q2"))).join().status());
    }

    @Test
    void ownedHttpClientCloseIsPromptIdempotentAndRejecting() {
        // Builds the real JDK HttpClient internally (no network call is made).
        ChatAiClient client = new ChatAiClient(localConfig());
        long startNanos = System.nanoTime();
        client.close();
        client.shutdown();
        client.close();
        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
        assertTrue(elapsedMillis < 2_000L, "owned close/shutdown must be prompt");
        var result = client.completeAsync(List.of(ChatAiClient.Message.user("q"))).join();
        assertEquals(ChatAiClient.Status.FAILURE_NOT_BILLED, result.status());
        assertEquals("client-closed", result.errorCode());
    }

    @Test
    void externallySuppliedHttpClientIsNeverShutDownByThisClient() throws Exception {
        // ownsHttpClient=false when a caller supplies the HttpClient: close()/shutdown()
        // here must leave the caller's client alone (its lifecycle belongs to the caller).
        HttpClient external =
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(5))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
        try {
            FakeTransport transport = new FakeTransport();
            ChatAiClient client =
                    new ChatAiClient(localConfig(), transport, external, name -> SECRET);
            Field ownsField = ChatAiClient.class.getDeclaredField("ownsHttpClient");
            ownsField.setAccessible(true);
            assertFalse(ownsField.getBoolean(client));
            client.close();
            client.shutdown();
            assertEquals(
                    ChatAiClient.Status.FAILURE_NOT_BILLED,
                    client.completeAsync(List.of(ChatAiClient.Message.user("q"))).join().status());
            assertEquals(0, transport.calls.get());
        } finally {
            external.close(); // caller-owned cleanup on the test thread (no in-flight work)
        }
    }

    @Test
    void chatJsonBodyEscapingAndShape() {
        ChatJson json = new ChatJson();
        String body =
                json.chatCompletionsBody(
                        "model\"x",
                        List.of(
                                ChatAiClient.Message.system("指示\"引用\""),
                                ChatAiClient.Message.user("一行目\n二行目\\終わり")),
                        2048,
                        0.6,
                        " high ");
        assertTrue(body.contains("\"model\":\"model\\\"x\""));
        assertTrue(body.contains("\"stream\":false"));
        assertTrue(body.contains("指示\\\"引用\\\""));
        assertTrue(body.contains("一行目\\n二行目\\\\終わり"));
        assertTrue(body.contains("\"max_completion_tokens\":2048"));
        assertTrue(body.contains("\"temperature\":0.6"));
        assertTrue(body.contains("\"reasoning_effort\":\"high\""));

        String minimal = json.chatCompletionsBody("m", List.of(), 0, Double.NaN, " ");
        assertTrue(minimal.contains("\"messages\":[]"));
        assertFalse(minimal.contains("max_completion_tokens"));
        assertFalse(minimal.contains("temperature"));
        assertFalse(minimal.contains("reasoning_effort"));

        assertEquals("", ChatJson.escape(null));
        assertEquals("a\\u0001b", ChatJson.escape("a\u0001b"));
        assertEquals("\\t\\r\\n\\\"\\\\", ChatJson.escape("\t\r\n\"\\"));
    }

    @Test
    void chatJsonExtractContentHandlesUnicodeEscapes() {
        ChatJson json = new ChatJson();
        Optional<String> content =
                json.extractContent(
                        "{\"choices\":[{\"message\":{\"content\":\"\\u3042\\ud83d\\ude00\"}}]}");
        assertTrue(content.isPresent());
        assertEquals("あ😀", content.get());
        assertTrue(json.extractContent("{\"choices\":[{\"message\":{\"content\":42}}]}").isEmpty());
        assertTrue(json.extractContent(null).isEmpty());
    }
}
