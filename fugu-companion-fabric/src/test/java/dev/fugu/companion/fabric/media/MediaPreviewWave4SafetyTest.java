package dev.fugu.companion.fabric.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Regression tests for W4-E fugu-companion-fabric fixes (BUG-129, BUG-130). */
final class MediaPreviewWave4SafetyTest {
    private static final String ASSET_ID = "11111111-1111-4111-8111-111111111111";

    /** PNG magic + 8 filler bytes: enough bytes for the magic sniff to pass if the client accepted them. */
    private static final byte[] TRUNCATED_PNG_HEAD = {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
    };

    @Test
    void bug129SlowTrickleStreamHitsOverallDeadlineAndNeverHangs() throws Exception {
        HttpServer trickle = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        trickle.setExecutor(Executors.newCachedThreadPool());
        trickle.createContext(
                "/v1/assets/" + ASSET_ID + "/bytes",
                ex -> {
                    ex.getResponseHeaders().set("Content-Type", "image/png");
                    ex.sendResponseHeaders(200, 0);
                    try (OutputStream os = ex.getResponseBody()) {
                        for (int i = 0; i < 100; i++) {
                            os.write(0x89);
                            os.flush();
                            Thread.sleep(50L);
                        }
                    } catch (Exception ignored) {
                    }
                });
        trickle.start();
        try {
            long start = System.nanoTime();
            var res =
                    MediaPreviewClient.fetch(
                            "http://127.0.0.1:" + trickle.getAddress().getPort(),
                            ASSET_ID,
                            "tok",
                            1000,
                            5000,
                            200L,
                            false,
                            0);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            assertFalse(res.ok());
            assertEquals("BODY_TIMEOUT", res.code());
            assertFalse(MediaPreviewClient.retryable(res));
            assertTrue(elapsedMs < 2000L, "overall deadline should abort trickle quickly, took " + elapsedMs + "ms");
        } finally {
            trickle.stop(0);
        }
    }

    @Test
    void bug130Post200BodyTruncationIsNotRetryableSoFallbackDoesNotReplayToken() throws Exception {
        // A raw ServerSocket is required: com.sun.net.httpserver only emits the status line once the whole
        // declared body (or a flush) is written, so a short write would fail before the client ever saw 200.
        // Here the client is guaranteed to read "HTTP/1.1 200 OK" + a few body bytes, and only then hit EOF.
        AtomicInteger fallbackHits = new AtomicInteger();
        HttpServer fallback = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fallback.createContext(
                "/v1/assets/" + ASSET_ID + "/bytes",
                ex -> {
                    fallbackHits.incrementAndGet();
                    ex.sendResponseHeaders(401, -1);
                    ex.close();
                });
        fallback.start();
        try (ServerSocket truncating = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int truncatingPort = truncating.getLocalPort();
            Thread.ofVirtual()
                    .start(
                            () -> {
                                try (Socket socket = truncating.accept()) {
                                    socket.setSoTimeout(5000);
                                    readRequestHeaders(socket.getInputStream());
                                    OutputStream out = socket.getOutputStream();
                                    out.write(
                                            ("HTTP/1.1 200 OK\r\n"
                                                            + "Content-Type: image/png\r\n"
                                                            + "Content-Length: 1000\r\n"
                                                            + "Connection: close\r\n"
                                                            + "\r\n")
                                                    .getBytes(StandardCharsets.US_ASCII));
                                    out.write(TRUNCATED_PNG_HEAD);
                                    out.flush();
                                    // try-with-resources closes the socket right after this flush, so the
                                    // declared 1000-byte body ends after 16 bytes: an early EOF for the client.
                                } catch (Exception ignored) {
                                }
                            });

            List<String> triedFallback = new ArrayList<>();
            var res =
                    MediaPreviewClient.fetchWithFallback(
                            List.of(
                                    "http://127.0.0.1:" + truncatingPort,
                                    "http://127.0.0.1:" + fallback.getAddress().getPort()),
                            ASSET_ID,
                            "one-time-tok",
                            1000,
                            2000,
                            false,
                            0,
                            triedFallback::add);
            assertFalse(res.ok(), "a truncated 200 body must not be accepted as a valid PNG");
            assertEquals("BODY_IO", res.code());
            assertFalse(
                    MediaPreviewClient.retryable(res),
                    "a body error after the status line must never be retried: the one-time token is spent");
            assertTrue(triedFallback.isEmpty(), "the fallback gateway must not be announced");
            assertEquals(0, fallbackHits.get(), "the fallback gateway must not receive any HTTP request");
        } finally {
            fallback.stop(0);
        }
    }

    private static void readRequestHeaders(InputStream in) throws Exception {
        // 0: start, 1: saw CR, 2: saw CRLF, 3: saw CRLFCR
        int state = 0;
        while (true) {
            int b = in.read();
            if (b < 0) {
                return;
            }
            if (state == 0) {
                state = b == '\r' ? 1 : 0;
            } else if (state == 1) {
                state = b == '\n' ? 2 : (b == '\r' ? 1 : 0);
            } else if (state == 2) {
                state = b == '\r' ? 3 : 0;
            } else if (b == '\n') {
                return;
            } else {
                state = b == '\r' ? 1 : 0;
            }
        }
    }
}
