package dev.fugu.discord.hub.summary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KimiSummaryClientTest {
    @TempDir
    java.nio.file.Path dir;

    @Test
    void retriesOnceAndNeverLogsKeyOrPrompt() throws Exception {
        String key = "unit-test-key";
        String prompt = "PROMPT_MARKER_XYZ";
        List<String> logs = new ArrayList<>();
        Logger logger = logger(logs);
        List<String> bodies = new ArrayList<>();
        int[] calls = {0};
        KimiSummaryClient client =
                new KimiSummaryClient(
                        key,
                        "https://api.moonshot.ai/v1/",
                        "kimi-k2.6",
                        Duration.ofSeconds(120),
                        logger,
                        (url, bearer, body, timeout) -> {
                            calls[0]++;
                            bodies.add(body);
                            assertEquals(key, bearer);
                            assertTrue(url.endsWith("/chat/completions"));
                            if (calls[0] == 1) {
                                return new KimiSummaryClient.Result(500, "nope");
                            }
                            return new KimiSummaryClient.Result(
                                    200, "{\"choices\":[{\"message\":{\"content\":\"森で会う\"}}]}");
                        });
        assertEquals("森で会う", client.complete("system", prompt));
        assertEquals(2, calls[0]);
        assertFalse(bodies.get(0).contains(key));
        assertTrue(logs.stream().anyMatch(line -> line.contains("inputChars=")));
        assertTrue(logs.stream().noneMatch(line -> line.contains(key) || line.contains(prompt)));
    }

    @Test
    void doesNotRetryClientErrors() {
        List<String> logs = new ArrayList<>();
        int[] calls = {0};
        KimiSummaryClient client =
                client(
                        logs,
                        (url, bearer, body, timeout) -> {
                            calls[0]++;
                            return new KimiSummaryClient.Result(400, "bad " + bearer);
                        });
        SummaryModel.Failure failure =
                assertThrows(SummaryModel.Failure.class, () -> client.complete("s", "PROMPT_MARKER_XYZ"));
        assertEquals("http-400", failure.getMessage());
        assertEquals(1, calls[0]);
        assertTrue(logs.stream().noneMatch(line -> line.contains("unit-test-key") || line.contains("PROMPT_MARKER_XYZ")));
    }

    @Test
    void retriesTimeoutThenSucceeds() throws Exception {
        int[] calls = {0};
        KimiSummaryClient client =
                client(
                        new ArrayList<>(),
                        (url, bearer, body, timeout) -> {
                            calls[0]++;
                            if (calls[0] == 1) {
                                throw new HttpTimeoutException("timed out");
                            }
                            return new KimiSummaryClient.Result(
                                    200, "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}");
                        });
        assertEquals("ok", client.complete("s", "u"));
        assertEquals(2, calls[0]);
    }

    @Test
    void retriesConnectException() throws Exception {
        int[] calls = {0};
        KimiSummaryClient client =
                client(
                        new ArrayList<>(),
                        (url, bearer, body, timeout) -> {
                            calls[0]++;
                            if (calls[0] == 1) {
                                throw new ConnectException("refused");
                            }
                            return new KimiSummaryClient.Result(
                                    200, "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}");
                        });
        assertEquals("ok", client.complete("s", "u"));
        assertEquals(2, calls[0]);
    }

    @Test
    void jsonRoundTripDoesNotKeepRawBreaks() {
        String body = SummaryJson.request("kimi-k2.6", "sys", "a\"b\nc");
        assertFalse(body.contains("\n"));
        assertTrue(body.contains("\\n"));
        assertEquals("森で\"会う\"", SummaryJson.messageContent("{\"choices\":[{\"message\":{\"content\":\"森で\\\"会う\\\"\"}}]}"));
    }

    @Test
    void missingKeyFileIsEmpty() throws Exception {
        assertTrue(KimiKey.read(dir.resolve("kimi-api-key.txt")).isEmpty());
        Files.writeString(dir.resolve("kimi-api-key.txt"), "\n# comment\nunit-test-key\n");
        assertEquals("unit-test-key", KimiKey.read(dir.resolve("kimi-api-key.txt")).orElseThrow());
    }

    @Test
    void interruptedRetryBackoffRestoresInterruptFlagAndFailsSafely() {
        List<String> logs = new ArrayList<>();
        KimiSummaryClient client =
                new KimiSummaryClient(
                        "unit-test-key",
                        "https://api.moonshot.ai/v1",
                        "kimi-k2.6",
                        Duration.ofSeconds(120),
                        logger(logs),
                        (url, bearer, body, timeout) -> {
                            Thread.currentThread().interrupt();
                            return new KimiSummaryClient.Result(429, "rate limited");
                        },
                        5_000L);
        try {
            SummaryModel.Failure failure =
                    assertThrows(SummaryModel.Failure.class, () -> client.complete("s", "u"));
            assertEquals("interrupted", failure.getMessage());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void nullAndBlankModelFallBackToKimiK26() throws Exception {
        for (String model : new String[] {null, "   "}) {
            List<String> bodies = new ArrayList<>();
            KimiSummaryClient client =
                    new KimiSummaryClient(
                            "unit-test-key",
                            "https://api.moonshot.ai/v1",
                            model,
                            Duration.ofSeconds(120),
                            logger(new ArrayList<>()),
                            (url, bearer, body, timeout) -> {
                                bodies.add(body);
                                return new KimiSummaryClient.Result(
                                        200, "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}");
                            });
            assertEquals("ok", client.complete("s", "u"));
            assertEquals(1, bodies.size());
            assertTrue(bodies.get(0).contains("\"model\":\"kimi-k2.6\""));
        }
    }

    @Test
    void bundledConfigDefaultsToKimiK26() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
            assertNotNull(in);
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(text.contains("kimi-model: kimi-k2.6"));
            assertFalse(text.contains("kimi-k2.7-code"));
        }
    }

    private static KimiSummaryClient client(List<String> logs, KimiSummaryClient.Transport transport) {
        return new KimiSummaryClient(
                "unit-test-key",
                "https://api.moonshot.ai/v1",
                "kimi-k2.6",
                Duration.ofSeconds(120),
                logger(logs),
                transport);
    }

    private static Logger logger(List<String> logs) {
        Logger logger = Logger.getLogger("fugu-kimi-test-" + java.util.UUID.randomUUID());
        logger.setUseParentHandlers(false);
        logger.addHandler(
                new Handler() {
                    @Override
                    public void publish(LogRecord record) {
                        logs.add(record.getMessage());
                    }

                    @Override
                    public void flush() {}

                    @Override
                    public void close() {}
                });
        return logger;
    }
}
