package dev.fugu.proposal.worker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import dev.fugu.proposal.ProposalSecretPolicy;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class EconomyProposalWorkerMainTest {
    @Test
    void secretFileStripsUtf8BomAndUsesBoundedPool() throws Exception {
        Path secretFile = Files.createTempFile("fugu-secret-bom", ".txt");
        Files.write(secretFile, "\uFEFFbom-real-secret-123456\r\n".getBytes(StandardCharsets.UTF_8));
        assertEquals("bom-real-secret-123456", EconomyProposalWorkerMain.readKeyFile(secretFile));
        HttpServer server = null;
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        try {
            server =
                    EconomyProposalWorkerMain.start(
                            new String[] {
                                "--port", "0",
                                "--secret-file", secretFile.toString(),
                                "--production"
                            });
            ThreadPoolExecutor pool =
                    assertInstanceOf(ThreadPoolExecutor.class, server.getExecutor());
            assertTrue(pool.getMaximumPoolSize() >= 4 && pool.getMaximumPoolSize() <= 16);

            int port = server.getAddress().getPort();
            HttpRequest okReq =
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/propose"))
                            .timeout(Duration.ofSeconds(10))
                            .header("Content-Type", "application/json")
                            .header("X-Fugu-Proposal-Secret", "bom-real-secret-123456")
                            .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8))
                            .build();
            assertEquals(
                    200,
                    http.send(okReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                            .statusCode());

            HttpRequest wrongReq =
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/propose"))
                            .timeout(Duration.ofSeconds(10))
                            .header("Content-Type", "application/json")
                            .header("X-Fugu-Proposal-Secret", "wrong-secret-123456")
                            .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8))
                            .build();
            assertEquals(
                    401,
                    http.send(wrongReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                            .statusCode());
        } finally {
            http.close();
            if (server != null) {
                server.stop(0);
            }
            Files.deleteIfExists(secretFile);
        }
    }

    @Test
    void rejectsMultiByteBodyExceedingOneMiBBytes() throws Exception {
        HttpServer server =
                EconomyProposalWorkerMain.start(
                        new String[] {"--port", "0", "--secret", "unit-test-secret-012345"});
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        try {
            int port = server.getAddress().getPort();
            // 400,000 UTF-16 chars < 1,048,576, but 1,200,000 UTF-8 bytes > 1,048,576.
            String multiByte = "\u3042".repeat(400_000);
            byte[] utf8Bytes = multiByte.getBytes(StandardCharsets.UTF_8);
            assertTrue(multiByte.length() < 1_048_576);
            assertTrue(utf8Bytes.length > 1_048_576);

            // Stream without Content-Length (chunked) so the body byte reader is exercised directly.
            HttpRequest chunkedReq =
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/propose"))
                            .timeout(Duration.ofSeconds(10))
                            .header("Content-Type", "application/json")
                            .header("X-Fugu-Proposal-Secret", "unit-test-secret-012345")
                            .POST(
                                    HttpRequest.BodyPublishers.ofInputStream(
                                            () -> new ByteArrayInputStream(utf8Bytes)))
                            .build();
            HttpResponse<String> res =
                    http.send(chunkedReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(413, res.statusCode());
            assertTrue(res.body().contains("BODY_TOO_LARGE"));
        } finally {
            http.close();
            server.stop(0);
        }
    }

    @Test
    void productionRejectsBlankAndDefaultSecretAndDevLogsWarning() throws Exception {
        Path missingSecretFile = Files.createTempFile("fugu-missing", ".txt");
        Files.deleteIfExists(missingSecretFile);
        Path blankSecretFile = Files.createTempFile("fugu-blank", ".txt");
        Files.writeString(blankSecretFile, "\uFEFF   \r\n", StandardCharsets.UTF_8);
        try {
            assertThrows(
                    IllegalStateException.class,
                    () ->
                            EconomyProposalWorkerMain.start(
                                    new String[] {
                                        "--port", "0",
                                        "--secret-file", missingSecretFile.toString(),
                                        "--production"
                                    }));
            assertThrows(
                    IllegalStateException.class,
                    () ->
                            EconomyProposalWorkerMain.start(
                                    new String[] {
                                        "--port", "0",
                                        "--secret", EconomyProposalWorkerMain.DEV_SECRET,
                                        "--production"
                                    }));
            assertThrows(
                    IllegalStateException.class,
                    () ->
                            EconomyProposalWorkerMain.start(
                                    new String[] {
                                        "--port", "0",
                                        "--secret", "",
                                        "--production"
                                    }));
            assertThrows(
                    IllegalStateException.class,
                    () ->
                            EconomyProposalWorkerMain.start(
                                    new String[] {
                                        "--port", "0",
                                        "--secret-file", blankSecretFile.toString(),
                                        "--production"
                                    }));

            PrintStream origErr = System.err;
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            try {
                System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
                EconomyProposalWorkerMain.validateSecret(EconomyProposalWorkerMain.DEV_SECRET, false);
            } finally {
                System.setErr(origErr);
            }
            assertTrue(captured.toString(StandardCharsets.UTF_8).contains("WARNING"));
        } finally {
            Files.deleteIfExists(blankSecretFile);
        }
    }

    @Test
    void deeplyNestedProposeBodyReturns500AndNextRequestSucceeds() throws Exception {
        HttpServer server =
                EconomyProposalWorkerMain.start(
                        new String[] {"--port", "0", "--secret", "unit-test-secret-012345"});
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        try {
            int port = server.getAddress().getPort();
            String deep = "[".repeat(1_000) + "1" + "]".repeat(1_000);
            HttpRequest deepReq =
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/propose"))
                            .timeout(Duration.ofSeconds(10))
                            .header("Content-Type", "application/json")
                            .header("X-Fugu-Proposal-Secret", "unit-test-secret-012345")
                            .POST(HttpRequest.BodyPublishers.ofString(deep, StandardCharsets.UTF_8))
                            .build();
            HttpResponse<String> deepRes =
                    http.send(deepReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(500, deepRes.statusCode());
            assertTrue(deepRes.body().contains("PROPOSE_FAIL"), deepRes.body());

            HttpRequest okReq =
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/propose"))
                            .timeout(Duration.ofSeconds(10))
                            .header("Content-Type", "application/json")
                            .header("X-Fugu-Proposal-Secret", "unit-test-secret-012345")
                            .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8))
                            .build();
            HttpResponse<String> okRes =
                    http.send(okReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, okRes.statusCode(), okRes.body());
        } finally {
            http.close();
            server.stop(0);
        }
    }

    @Test
    void brokenJsonBodyReturns500ProposeFail() throws Exception {
        HttpServer server =
                EconomyProposalWorkerMain.start(
                        new String[] {"--port", "0", "--secret", "unit-test-secret-012345"});
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        try {
            int port = server.getAddress().getPort();
            // General malformed JSON (not just over-deep) is rejected at the front parse.
            HttpRequest brokenReq =
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/propose"))
                            .timeout(Duration.ofSeconds(10))
                            .header("Content-Type", "application/json")
                            .header("X-Fugu-Proposal-Secret", "unit-test-secret-012345")
                            .POST(HttpRequest.BodyPublishers.ofString("not-json", StandardCharsets.UTF_8))
                            .build();
            HttpResponse<String> brokenRes =
                    http.send(brokenReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(500, brokenRes.statusCode(), brokenRes.body());
            assertTrue(brokenRes.body().contains("PROPOSE_FAIL"), brokenRes.body());

            // The "{}" fixture path stays a 200, so the 500 above is the malformed body.
            HttpRequest fixtureReq =
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/propose"))
                            .timeout(Duration.ofSeconds(10))
                            .header("Content-Type", "application/json")
                            .header("X-Fugu-Proposal-Secret", "unit-test-secret-012345")
                            .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8))
                            .build();
            HttpResponse<String> fixtureRes =
                    http.send(fixtureReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, fixtureRes.statusCode(), fixtureRes.body());
        } finally {
            http.close();
            server.stop(0);
        }
    }

    @Test
    void startRunningCloseShutsDownExecutor() throws Exception {
        EconomyProposalWorkerMain.Running running =
                EconomyProposalWorkerMain.startRunning(
                        new String[] {"--port", "0", "--secret", "unit-test-secret-012345"});
        assertFalse(running.pool().isShutdown());
        running.close();
        assertTrue(running.pool().isShutdown());
        assertTrue(
                ((java.util.concurrent.ExecutorService) running.server().getExecutor()).isShutdown());
    }

    @Test
    void runningCloseIsIdempotent() throws Exception {
        EconomyProposalWorkerMain.Running running =
                EconomyProposalWorkerMain.startRunning(
                        new String[] {"--port", "0", "--secret", "unit-test-secret-012345"});
        running.close();
        assertDoesNotThrow(running::close);
        assertDoesNotThrow(running::close);
        assertTrue(running.pool().isShutdown());
        assertTrue(
                ((java.util.concurrent.ExecutorService) running.server().getExecutor()).isShutdown());

        // The jev != null path closes the client on every call without throwing.
        JevClient jev = new JevClient("test-key", "http://127.0.0.1:9", "jev-1.16.0");
        EconomyProposalWorkerMain.Running withJev = new EconomyProposalWorkerMain.Running(null, null, jev);
        assertDoesNotThrow(withJev::close);
        assertDoesNotThrow(withJev::close);
    }

    @Test
    void healthReportsDefaultJevModelUnlessOverridden() throws Exception {
        Path jevKeyFile = Files.createTempFile("fugu-jev-health-key", ".txt");
        Files.writeString(jevKeyFile, "test-key\n");
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        try {
            try (EconomyProposalWorkerMain.Running running =
                    EconomyProposalWorkerMain.startRunning(
                            new String[] {
                                "--port", "0",
                                "--secret", "unit-test-secret-012345",
                                "--jev-key-file", jevKeyFile.toString()
                            })) {
                int port = running.server().getAddress().getPort();
                HttpRequest healthReq =
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health"))
                                .timeout(Duration.ofSeconds(10))
                                .GET()
                                .build();
                HttpResponse<String> health =
                        http.send(healthReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                assertEquals(200, health.statusCode());
                assertTrue(health.body().contains("\"model\":\"jev-1.16.0\""), health.body());
            }
            try (EconomyProposalWorkerMain.Running running =
                    EconomyProposalWorkerMain.startRunning(
                            new String[] {
                                "--port", "0",
                                "--secret", "unit-test-secret-012345",
                                "--jev-key-file", jevKeyFile.toString(),
                                "--jev-model", "jev-override-test"
                            })) {
                int port = running.server().getAddress().getPort();
                HttpRequest healthReq =
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health"))
                                .timeout(Duration.ofSeconds(10))
                                .GET()
                                .build();
                HttpResponse<String> health =
                        http.send(healthReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                assertEquals(200, health.statusCode());
                assertTrue(health.body().contains("\"model\":\"jev-override-test\""), health.body());
            }
        } finally {
            http.close();
            Files.deleteIfExists(jevKeyFile);
        }
    }

    @Test
    void metricsUsesRootNumberFieldsOnly() {
        JevAssembly.Metrics normal =
                EconomyProposalWorkerMain.metrics(
                        "{\"playerCount\":3,\"totalSupplyMinor\":400000,\"gini\":0.4,"
                                + "\"sourceVolumeMinor\":50000,\"sinkVolumeMinor\":10000,\"basketIndex\":1.25}");
        assertEquals(0.4, normal.gini(), 1e-12);
        assertEquals(3, normal.playerCount());
        assertEquals(400_000L, normal.totalSupplyMinor());
        assertEquals(50_000L, normal.sourceVolumeMinor());
        assertEquals(10_000L, normal.sinkVolumeMinor());
        assertEquals(1.25, normal.basketIndex(), 1e-12);

        // Fake keys inside a string field must not be picked up.
        JevAssembly.Metrics fake =
                EconomyProposalWorkerMain.metrics(
                        "{\"note\":\"\\\"totalSupplyMinor\\\":999999999,\\\"playerCount\\\":99\","
                                + "\"playerCount\":3,\"totalSupplyMinor\":123,\"gini\":0.4}");
        assertEquals(123L, fake.totalSupplyMinor());
        assertEquals(3, fake.playerCount());

        // Same-named keys in a nested object are not root fields.
        JevAssembly.Metrics nested =
                EconomyProposalWorkerMain.metrics(
                        "{\"nested\":{\"totalSupplyMinor\":999},\"totalSupplyMinor\":7}");
        assertEquals(7L, nested.totalSupplyMinor());
    }

    @Test
    void metricsFallsBackToDefaultsForMissingWrongTypeOrBrokenJson() {
        JevAssembly.Metrics missing = EconomyProposalWorkerMain.metrics("{}");
        assertDefaults(missing);

        JevAssembly.Metrics wrongType =
                EconomyProposalWorkerMain.metrics(
                        "{\"playerCount\":\"3\",\"totalSupplyMinor\":\"123\",\"gini\":\"0.4\","
                                + "\"basketIndex\":\"1.5\"}");
        assertDefaults(wrongType);

        JevAssembly.Metrics broken = EconomyProposalWorkerMain.metrics("{\"playerCount\":");
        assertDefaults(broken);

        JevAssembly.Metrics nonObject = EconomyProposalWorkerMain.metrics("[1,2,3]");
        assertDefaults(nonObject);

        JevAssembly.Metrics nullJson = EconomyProposalWorkerMain.metrics(null);
        assertDefaults(nullJson);
    }

    @Test
    void metricsClampsNegativeOverflowAndNonFiniteValues() {
        JevAssembly.Metrics clamped =
                EconomyProposalWorkerMain.metrics(
                        "{\"playerCount\":3.0e9,\"totalSupplyMinor\":-5,\"gini\":1e999,"
                                + "\"sourceVolumeMinor\":1.0e30}");
        assertEquals(Integer.MAX_VALUE, clamped.playerCount());
        assertEquals(0L, clamped.totalSupplyMinor());
        assertEquals(0.41, clamped.gini(), 1e-12);
        assertEquals(Long.MAX_VALUE, clamped.sourceVolumeMinor());
        assertEquals(1.0, clamped.basketIndex(), 1e-12);
    }

    @Test
    void productionSecretValidationRejectsWeakSecretsAndAcceptsLongAscii() {
        assertThrows(
                IllegalStateException.class,
                () -> EconomyProposalWorkerMain.validateSecret("short", true));
        assertThrows(
                IllegalStateException.class,
                () -> EconomyProposalWorkerMain.validateSecret("please-change-me-now-123", true));
        assertThrows(
                IllegalStateException.class,
                () ->
                        EconomyProposalWorkerMain.validateSecret(
                                "secret-\u3042\u3044\u3046\u3048\u304a\u304b\u304d\u304f\u3051\u3053", true));
        assertThrows(
                IllegalStateException.class,
                () ->
                        EconomyProposalWorkerMain.validateSecret(
                                EconomyProposalWorkerMain.DEV_SECRET.toUpperCase(java.util.Locale.ROOT),
                                true));
        assertDoesNotThrow(
                () -> EconomyProposalWorkerMain.validateSecret("0123456789abcdef-OK", true));
        assertDoesNotThrow(
                () -> EconomyProposalWorkerMain.validateSecret("1234567890abcdef", true));

        // Non-production keeps the existing lenient behaviour for ordinary secrets.
        assertDoesNotThrow(() -> EconomyProposalWorkerMain.validateSecret("secret", false));
        assertDoesNotThrow(() -> EconomyProposalWorkerMain.validateSecret("short", false));

        // The --production flag route through start() applies the same policy.
        assertThrows(
                IllegalStateException.class,
                () ->
                        EconomyProposalWorkerMain.start(
                                new String[] {"--port", "0", "--secret", "short", "--production"}));
    }

    @Test
    void cliFlagsMissingValuesThrowIllegalArgumentNotIndexError() {
        assertMissingValue(
                "--port",
                () -> EconomyProposalWorkerMain.start(new String[] {"--port"}));
        assertMissingValue(
                "--secret",
                () -> EconomyProposalWorkerMain.start(new String[] {"--secret"}));
        assertMissingValue(
                "--secret-file",
                () -> EconomyProposalWorkerMain.start(new String[] {"--secret-file"}));
        assertMissingValue(
                "--deployment-id",
                () -> EconomyProposalWorkerMain.start(new String[] {"--deployment-id"}));
        assertMissingValue(
                "--jev-key-file",
                () -> EconomyProposalWorkerMain.start(new String[] {"--jev-key-file"}));
        assertMissingValue(
                "--jev-base-url",
                () -> EconomyProposalWorkerMain.start(new String[] {"--jev-base-url"}));
        assertMissingValue(
                "--jev-model",
                () -> EconomyProposalWorkerMain.start(new String[] {"--jev-model"}));
        assertMissingValue(
                "--jev-diagnose",
                () -> EconomyProposalWorkerMain.runDiagnose(new String[] {"--jev-diagnose"}));
        assertMissingValue(
                "--aggregate-file",
                () ->
                        EconomyProposalWorkerMain.runDiagnose(
                                new String[] {"--jev-diagnose", "out.json", "--aggregate-file"}));
        assertMissingValue(
                "--aggregate-source",
                () ->
                        EconomyProposalWorkerMain.runDiagnose(
                                new String[] {"--jev-diagnose", "out.json", "--aggregate-source"}));
        assertMissingValue(
                "--jev-key-file",
                () ->
                        EconomyProposalWorkerMain.runDiagnose(
                                new String[] {"--jev-diagnose", "out.json", "--jev-key-file"}));
        assertMissingValue(
                "--jev-base-url",
                () ->
                        EconomyProposalWorkerMain.runDiagnose(
                                new String[] {"--jev-diagnose", "out.json", "--jev-base-url"}));
        assertMissingValue(
                "--jev-model",
                () ->
                        EconomyProposalWorkerMain.runDiagnose(
                                new String[] {"--jev-diagnose", "out.json", "--jev-model"}));
        // Trade-gate flags alone (through start and through runDiagnose).
        assertMissingValue(
                "--min-trades",
                () -> EconomyProposalWorkerMain.start(new String[] {"--min-trades"}));
        assertMissingValue(
                "--min-qty", () -> EconomyProposalWorkerMain.start(new String[] {"--min-qty"}));
        assertMissingValue(
                "--heavy-held",
                () -> EconomyProposalWorkerMain.start(new String[] {"--heavy-held"}));
        assertMissingValue(
                "--heavy-holders",
                () -> EconomyProposalWorkerMain.start(new String[] {"--heavy-holders"}));
        assertMissingValue(
                "--heavy-cut-max",
                () -> EconomyProposalWorkerMain.start(new String[] {"--heavy-cut-max"}));
        assertMissingValue(
                "--min-trades",
                () ->
                        EconomyProposalWorkerMain.runDiagnose(
                                new String[] {"--jev-diagnose", "out.json", "--min-trades"}));
        assertMissingValue(
                "--min-qty",
                () ->
                        EconomyProposalWorkerMain.runDiagnose(
                                new String[] {"--jev-diagnose", "out.json", "--min-qty"}));
        assertMissingValue(
                "--heavy-held",
                () ->
                        EconomyProposalWorkerMain.runDiagnose(
                                new String[] {"--jev-diagnose", "out.json", "--heavy-held"}));
        assertMissingValue(
                "--heavy-holders",
                () ->
                        EconomyProposalWorkerMain.runDiagnose(
                                new String[] {"--jev-diagnose", "out.json", "--heavy-holders"}));
        assertMissingValue(
                "--heavy-cut-max",
                () ->
                        EconomyProposalWorkerMain.runDiagnose(
                                new String[] {"--jev-diagnose", "out.json", "--heavy-cut-max"}));
    }

    /**
     * Production via environment variable (no {@code --production} flag) must reject a short
     * secret. The environment cannot be changed in this JVM, so the worker is launched as a
     * child process with the variable set; it must exit before serving instead of hanging.
     */
    @Test
    void productionEnvVarRejectsShortSecretInChildProcess() throws Exception {
        for (String envName : new String[] {"FUGU_PROPOSAL_PRODUCTION", "FUGU_PRODUCTION"}) {
            String output = runChildWorker(envName);
            assertTrue(output.contains("refusing proposal secret"), envName + ": " + output);
            assertTrue(output.contains("SECRET_TOO_SHORT"), envName + ": " + output);
        }
    }

    private static String runChildWorker(String productionEnvName) throws Exception {
        Path missing = Files.createTempFile("fugu-child-missing", ".txt");
        Files.deleteIfExists(missing);
        String javaBin =
                Path.of(System.getProperty("java.home"), "bin", javaExecutable()).toString();
        ProcessBuilder pb =
                new ProcessBuilder(
                        javaBin,
                        "-cp",
                        childClassPath(),
                        EconomyProposalWorkerMain.class.getName(),
                        "--port",
                        "0",
                        "--secret",
                        "short",
                        "--secret-file",
                        missing.toString(),
                        "--jev-key-file",
                        missing.toString());
        pb.environment().remove("FUGU_PROPOSAL_PRODUCTION");
        pb.environment().remove("FUGU_PRODUCTION");
        pb.environment().put(productionEnvName, "1");
        pb.redirectErrorStream(true);
        Process child = pb.start();
        boolean finished = child.waitFor(30, TimeUnit.SECONDS);
        if (!finished) {
            child.destroyForcibly();
            child.waitFor(10, TimeUnit.SECONDS);
        }
        String output = new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(finished, productionEnvName + " child did not exit promptly: " + output);
        assertNotEquals(0, child.exitValue(), productionEnvName + ": " + output);
        return output;
    }

    private static String javaExecutable() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")
                ? "java.exe"
                : "java";
    }

    private static String childClassPath() throws Exception {
        StringBuilder cp = new StringBuilder();
        appendCodeSource(cp, EconomyProposalWorkerMain.class);
        appendCodeSource(cp, ProposalSecretPolicy.class);
        if (cp.length() == 0) {
            cp.append(System.getProperty("java.class.path", ""));
        }
        return cp.toString();
    }

    private static void appendCodeSource(StringBuilder cp, Class<?> type) throws Exception {
        var source = type.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) {
            return;
        }
        if (cp.length() > 0) {
            cp.append(java.io.File.pathSeparator);
        }
        cp.append(Path.of(source.getLocation().toURI()).toString());
    }

    @Test
    void heuristicActivitySaturatesMaxQuantities() throws Exception {
        String max = Long.toString(Long.MAX_VALUE);
        String aggregate =
                "{\"playerCount\":1,\"totalSupplyMinor\":0,\"gini\":0.4,"
                        + "\"catalog\":[{\"id\":\"minecraft:bone\",\"p\":100.0,\"v\":1}],"
                        + "\"itemFlows\":[{\"id\":\"minecraft:bone\",\"buyQty\":"
                        + max
                        + ",\"sellQty\":"
                        + max
                        + ",\"buyMinor\":0,\"sellMinor\":0,\"trades\":10}]}";
        var doc =
                EconomyProposalWorkerMain.buildProposal(
                        "secret", "deploy-s3-paper-26.2-87", aggregate, null, false);
        assertEquals(1, doc.proposals().size());
        assertEquals("minecraft:bone", doc.proposals().get(0).targetId());
    }

    private static void assertDefaults(JevAssembly.Metrics m) {
        assertEquals(0.41, m.gini(), 1e-12);
        assertEquals(0, m.playerCount());
        assertEquals(0L, m.totalSupplyMinor());
        assertEquals(0L, m.sourceVolumeMinor());
        assertEquals(0L, m.sinkVolumeMinor());
        assertEquals(1.0, m.basketIndex(), 1e-12);
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static void assertMissingValue(String flag, ThrowingRunnable action) {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, action::run);
        assertEquals("missing value for " + flag, ex.getMessage());
    }
}
