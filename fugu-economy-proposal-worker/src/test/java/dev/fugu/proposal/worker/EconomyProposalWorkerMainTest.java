package dev.fugu.proposal.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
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
}
