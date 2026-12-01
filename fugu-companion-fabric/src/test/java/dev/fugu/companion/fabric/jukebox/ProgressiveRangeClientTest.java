package dev.fugu.companion.fabric.jukebox;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProgressiveRangeClientTest {
    private static final String HASH = "e".repeat(64);

    @Test
    void streamsProgressiveRangeWithBearerOnlyAndCachesForZeroByteReplay(@TempDir Path dir) throws Exception {
        byte[] fullPayload = new byte[20_000];
        for (int i = 0; i < fullPayload.length; i++) {
            fullPayload[i] = (byte) ((i * 31) & 0xFF);
        }

        List<String> seenRanges = Collections.synchronizedList(new ArrayList<>());
        List<String> seenAuth = Collections.synchronizedList(new ArrayList<>());
        List<String> seenQueries = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger requests = new AtomicInteger(0);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/jukebox/audio/" + HASH,
                ex -> {
                    requests.incrementAndGet();
                    seenAuth.add(ex.getRequestHeaders().getFirst("Authorization"));
                    seenQueries.add(ex.getRequestURI().getRawQuery());
                    String range = ex.getRequestHeaders().getFirst("Range");
                    seenRanges.add(range);
                    long start = 0;
                    long end = fullPayload.length - 1;
                    if (range != null && range.startsWith("bytes=")) {
                        String[] parts = range.substring(6).split("-", -1);
                        start = Long.parseLong(parts[0]);
                        if (!parts[1].isEmpty()) {
                            end = Math.min(fullPayload.length - 1, Long.parseLong(parts[1]));
                        }
                    }
                    int len = (int) (end - start + 1);
                    ex.getResponseHeaders().add("Accept-Ranges", "bytes");
                    ex.getResponseHeaders()
                            .add("Content-Range", "bytes " + start + "-" + end + "/" + fullPayload.length);
                    ex.sendResponseHeaders(206, len);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(fullPayload, (int) start, len);
                    }
                });
        server.start();
        try {
            ClientAudioCache cache = new ClientAudioCache(dir, 1024 * 1024);
            // Small chunk sizes to force multiple progressive Range requests
            ProgressiveRangeAudioSource source = new ProgressiveRangeAudioSource(cache, 4096, 8192);
            URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/jukebox/audio/" + HASH);

            byte[] downloaded;
            try (ProgressiveRangeAudioSource.StreamHandle handle = source.openAudio(HASH, uri, () -> "secret-bearer-1")) {
                assertFalse(handle.fromCache());
                downloaded = handle.stream().readAllBytes();
            }

            assertArrayEquals(fullPayload, downloaded);
            assertTrue(requests.get() >= 3, "Expected multiple progressive Range requests, got " + requests.get());
            assertTrue(seenRanges.get(0).startsWith("bytes=0-"));
            for (String auth : seenAuth) {
                assertEquals("Bearer secret-bearer-1", auth);
            }
            for (String q : seenQueries) {
                assertNull(q, "Must never append ?token= query parameter");
            }

            // Replay MUST hit disk cache with ZERO additional HTTP requests
            int beforeReplay = requests.get();
            assertTrue(cache.hasAudio(HASH));
            try (ProgressiveRangeAudioSource.StreamHandle replay = source.openAudio(HASH, uri, () -> "secret-bearer-1")) {
                assertTrue(replay.fromCache());
                assertArrayEquals(fullPayload, replay.stream().readAllBytes());
            }
            assertEquals(beforeReplay, requests.get(), "Cached replay must make zero network requests");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void refusesToForwardAuthorizationAcrossCrossOriginRedirectAndBlocksUnsafeUris(@TempDir Path dir)
            throws Exception {
        AtomicInteger targetHits = new AtomicInteger(0);
        HttpServer evilOrigin = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        evilOrigin.createContext(
                "/steal",
                ex -> {
                    targetHits.incrementAndGet();
                    ex.sendResponseHeaders(200, 0);
                    ex.close();
                });
        evilOrigin.start();

        HttpServer origin = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        origin.createContext(
                "/v1/jukebox/audio/" + HASH,
                ex -> {
                    ex.getResponseHeaders()
                            .add("Location", "http://127.0.0.1:" + evilOrigin.getAddress().getPort() + "/steal");
                    ex.sendResponseHeaders(302, -1);
                    ex.close();
                });
        origin.start();
        try {
            ProgressiveRangeAudioSource source = new ProgressiveRangeAudioSource(new ClientAudioCache(dir, 1024 * 1024));
            URI redirectUri = URI.create("http://127.0.0.1:" + origin.getAddress().getPort() + "/v1/jukebox/audio/" + HASH);

            assertThrows(
                    ProgressiveRangeAudioSource.CrossOriginRedirectException.class,
                    () -> source.sendAuthenticatedGet(redirectUri, "secret-token", "bytes=0-1023"));
            assertEquals(0, targetHits.get(), "Cross-origin redirect target must NEVER receive request or token");

            // Rejects non-loopback HTTP and ?token= query parameter
            assertThrows(
                    IOException.class,
                    () -> ProgressiveRangeAudioSource.validateMediaUri(URI.create("http://example.com/v1/jukebox/audio/" + HASH)));
            assertThrows(
                    IOException.class,
                    () -> ProgressiveRangeAudioSource.validateMediaUri(
                            URI.create("https://example.com/v1/jukebox/audio/" + HASH + "?token=abc")));
            assertThrows(
                    IOException.class,
                    () -> ProgressiveRangeAudioSource.validateMediaUri(URI.create("file:///etc/passwd")));
        } finally {
            origin.stop(0);
            evilOrigin.stop(0);
        }
    }

    @Test
    void retries429WithBackoffAndFailsImmediatelyOn404(@TempDir Path dir) throws Exception {
        AtomicInteger attempts429 = new AtomicInteger(0);
        AtomicInteger attempts404 = new AtomicInteger(0);
        byte[] payload = new byte[] {10, 20, 30, 40, 50};
        String hash429 = "f".repeat(64);
        String hash404 = "0".repeat(64);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/jukebox/audio/" + hash429,
                ex -> {
                    if (attempts429.incrementAndGet() == 1) {
                        ex.getResponseHeaders().add("Retry-After", "0");
                        ex.sendResponseHeaders(429, -1);
                        ex.close();
                        return;
                    }
                    ex.getResponseHeaders().add("Content-Range", "bytes 0-4/5");
                    ex.sendResponseHeaders(206, payload.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(payload);
                    }
                });
        server.createContext(
                "/v1/jukebox/audio/" + hash404,
                ex -> {
                    attempts404.incrementAndGet();
                    ex.sendResponseHeaders(404, -1);
                    ex.close();
                });
        server.start();
        try {
            ProgressiveRangeAudioSource source = new ProgressiveRangeAudioSource(new ClientAudioCache(dir, 1024 * 1024));
            URI uri429 = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/jukebox/audio/" + hash429);
            try (ProgressiveRangeAudioSource.StreamHandle handle = source.openAudio(hash429, uri429, () -> "tok")) {
                assertArrayEquals(payload, handle.stream().readAllBytes());
            }
            assertEquals(2, attempts429.get(), "429 must retry once and succeed");

            URI uri404 = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/jukebox/audio/" + hash404);
            assertThrows(
                    IOException.class,
                    () -> {
                        try (ProgressiveRangeAudioSource.StreamHandle handle =
                                source.openAudio(hash404, uri404, () -> "tok")) {
                            handle.stream().readAllBytes();
                        }
                    });
            assertEquals(1, attempts404.get(), "404 must NOT retry");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void streaming200ExceedingMaxBoundAbortsCleanlyWithoutCaching(@TempDir Path dir) throws Exception {
        String hashStreaming = "a".repeat(64);
        String hashHeader = "b".repeat(64);
        String hashValid = "c".repeat(64);
        byte[] valid200Payload = new byte[6_000];
        for (int i = 0; i < valid200Payload.length; i++) {
            valid200Payload[i] = (byte) ((i * 17 + 3) & 0xFF);
        }

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // Chunked 200 (unknown Content-Length) that streams far more than maxAudioBytes (8192)
        server.createContext(
                "/v1/jukebox/audio/" + hashStreaming,
                ex -> {
                    ex.sendResponseHeaders(200, 0);
                    byte[] chunk = new byte[4096];
                    try (OutputStream os = ex.getResponseBody()) {
                        for (int i = 0; i < 64; i++) {
                            os.write(chunk);
                            os.flush();
                        }
                    } catch (IOException ignored) {
                        // Expected when client aborts oversized stream early
                    }
                });
        // 200 with Content-Length explicitly exceeding maxAudioBytes
        server.createContext(
                "/v1/jukebox/audio/" + hashHeader,
                ex -> {
                    byte[] big = new byte[12_000];
                    ex.sendResponseHeaders(200, big.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(big);
                    } catch (IOException ignored) {
                    }
                });
        // Valid 200 at offset 0 within maxAudioBytes
        server.createContext(
                "/v1/jukebox/audio/" + hashValid,
                ex -> {
                    ex.sendResponseHeaders(200, valid200Payload.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(valid200Payload);
                    }
                });
        server.start();
        try {
            ClientAudioCache cache = new ClientAudioCache(dir, 1024 * 1024);
            ProgressiveRangeAudioSource source = new ProgressiveRangeAudioSource(cache, 4096, 8192, 8192L);
            int port = server.getAddress().getPort();

            URI uriStreaming = URI.create("http://127.0.0.1:" + port + "/v1/jukebox/audio/" + hashStreaming);
            assertThrows(
                    IOException.class,
                    () -> {
                        try (ProgressiveRangeAudioSource.StreamHandle h =
                                source.openAudio(hashStreaming, uriStreaming, () -> "tok")) {
                            h.stream().readAllBytes();
                        }
                    });
            assertFalse(cache.hasAudio(hashStreaming), "Oversized streaming 200 must never be committed to cache");

            URI uriHeader = URI.create("http://127.0.0.1:" + port + "/v1/jukebox/audio/" + hashHeader);
            assertThrows(
                    IOException.class,
                    () -> {
                        try (ProgressiveRangeAudioSource.StreamHandle h =
                                source.openAudio(hashHeader, uriHeader, () -> "tok")) {
                            h.stream().readAllBytes();
                        }
                    });
            assertFalse(cache.hasAudio(hashHeader), "Oversized Content-Length 200 must never be committed to cache");

            URI uriValid = URI.create("http://127.0.0.1:" + port + "/v1/jukebox/audio/" + hashValid);
            byte[] downloaded;
            try (ProgressiveRangeAudioSource.StreamHandle h = source.openAudio(hashValid, uriValid, () -> "tok")) {
                downloaded = h.stream().readAllBytes();
            }
            assertArrayEquals(valid200Payload, downloaded);
            assertTrue(cache.hasAudio(hashValid), "Valid bounded 200 at offset 0 should commit to cache");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejects206WithMismatchedContentRangeStartLengthOrTotalAndNeverCaches(@TempDir Path dir) throws Exception {
        String hashBadStart = "1".repeat(64);
        String hashShortBody = "2".repeat(64);
        String hashLongBody = "3".repeat(64);
        String hashExceedsChunk = "4".repeat(64);
        String hashTotalDrift = "5".repeat(64);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // Mismatched start (100 instead of 0)
        server.createContext(
                "/v1/jukebox/audio/" + hashBadStart,
                ex -> {
                    byte[] body = new byte[4096];
                    ex.getResponseHeaders().add("Content-Range", "bytes 100-4195/10000");
                    ex.sendResponseHeaders(206, body.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(body);
                    } catch (IOException ignored) {
                    }
                });
        // Declared 0-4095 (4096 bytes) via chunked 206, but only sends 2048 bytes
        server.createContext(
                "/v1/jukebox/audio/" + hashShortBody,
                ex -> {
                    ex.getResponseHeaders().add("Content-Range", "bytes 0-4095/10000");
                    ex.sendResponseHeaders(206, 0);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(new byte[2048]);
                    } catch (IOException ignored) {
                    }
                });
        // Declared 0-1023 (1024 bytes) via chunked 206, but sends 2048 bytes
        server.createContext(
                "/v1/jukebox/audio/" + hashLongBody,
                ex -> {
                    ex.getResponseHeaders().add("Content-Range", "bytes 0-1023/10000");
                    ex.sendResponseHeaders(206, 0);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(new byte[2048]);
                    } catch (IOException ignored) {
                    }
                });
        // Content-Range length (8192) exceeds requested firstChunkBytes (4096)
        server.createContext(
                "/v1/jukebox/audio/" + hashExceedsChunk,
                ex -> {
                    byte[] body = new byte[8192];
                    ex.getResponseHeaders().add("Content-Range", "bytes 0-8191/10000");
                    ex.sendResponseHeaders(206, body.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(body);
                    } catch (IOException ignored) {
                    }
                });
        // Total changes from 10000 on chunk 1 to 12000 on chunk 2
        AtomicInteger driftCall = new AtomicInteger(0);
        server.createContext(
                "/v1/jukebox/audio/" + hashTotalDrift,
                ex -> {
                    int n = driftCall.incrementAndGet();
                    if (n == 1) {
                        byte[] body = new byte[4096];
                        ex.getResponseHeaders().add("Content-Range", "bytes 0-4095/10000");
                        ex.sendResponseHeaders(206, body.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(body);
                        }
                    } else {
                        byte[] body = new byte[4096];
                        ex.getResponseHeaders().add("Content-Range", "bytes 4096-8191/12000");
                        ex.sendResponseHeaders(206, body.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(body);
                        } catch (IOException ignored) {
                        }
                    }
                });
        server.start();
        try {
            ClientAudioCache cache = new ClientAudioCache(dir, 1024 * 1024);
            ProgressiveRangeAudioSource source = new ProgressiveRangeAudioSource(cache, 4096, 4096, 65_536L);
            int port = server.getAddress().getPort();

            for (String badHash : List.of(hashBadStart, hashShortBody, hashLongBody, hashExceedsChunk, hashTotalDrift)) {
                URI uri = URI.create("http://127.0.0.1:" + port + "/v1/jukebox/audio/" + badHash);
                assertThrows(
                        IOException.class,
                        () -> {
                            try (ProgressiveRangeAudioSource.StreamHandle h = source.openAudio(badHash, uri, () -> "tok")) {
                                h.stream().readAllBytes();
                            }
                        },
                        "Expected rejection for malformed 206 hash=" + badHash);
                assertFalse(cache.hasAudio(badHash), "Malformed 206 must never be cached for hash=" + badHash);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void early416FailsWithoutCachingWhileValid416MatchingOffsetCompletesCleanly(@TempDir Path dir) throws Exception {
        String hashEarly416 = "6".repeat(64);
        String hashMissingCr416 = "7".repeat(64);
        String hashValid416 = "8".repeat(64);
        byte[] first500 = new byte[500];
        for (int i = 0; i < first500.length; i++) {
            first500[i] = (byte) ((i * 13 + 7) & 0xFF);
        }

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger earlyCalls = new AtomicInteger(0);
        server.createContext(
                "/v1/jukebox/audio/" + hashEarly416,
                ex -> {
                    if (earlyCalls.incrementAndGet() == 1) {
                        ex.getResponseHeaders().add("Content-Range", "bytes 0-499/*");
                        ex.sendResponseHeaders(206, first500.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(first500);
                        }
                    } else {
                        ex.getResponseHeaders().add("Content-Range", "bytes */1000");
                        ex.sendResponseHeaders(416, -1);
                        ex.close();
                    }
                });
        AtomicInteger missingCrCalls = new AtomicInteger(0);
        server.createContext(
                "/v1/jukebox/audio/" + hashMissingCr416,
                ex -> {
                    if (missingCrCalls.incrementAndGet() == 1) {
                        ex.getResponseHeaders().add("Content-Range", "bytes 0-499/*");
                        ex.sendResponseHeaders(206, first500.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(first500);
                        }
                    } else {
                        ex.sendResponseHeaders(416, -1);
                        ex.close();
                    }
                });
        AtomicInteger validCalls = new AtomicInteger(0);
        server.createContext(
                "/v1/jukebox/audio/" + hashValid416,
                ex -> {
                    if (validCalls.incrementAndGet() == 1) {
                        ex.getResponseHeaders().add("Content-Range", "bytes 0-499/*");
                        ex.sendResponseHeaders(206, first500.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(first500);
                        }
                    } else {
                        ex.getResponseHeaders().add("Content-Range", "bytes */500");
                        ex.sendResponseHeaders(416, -1);
                        ex.close();
                    }
                });
        server.start();
        try {
            ClientAudioCache cache = new ClientAudioCache(dir, 1024 * 1024);
            ProgressiveRangeAudioSource source = new ProgressiveRangeAudioSource(cache, 4096, 4096);
            int port = server.getAddress().getPort();

            // Early 416 (bytes */1000 at offset 500) must fail and NOT commit partial file
            URI uriEarly = URI.create("http://127.0.0.1:" + port + "/v1/jukebox/audio/" + hashEarly416);
            assertThrows(
                    IOException.class,
                    () -> {
                        try (ProgressiveRangeAudioSource.StreamHandle h = source.openAudio(hashEarly416, uriEarly, () -> "tok")) {
                            h.stream().readAllBytes();
                        }
                    });
            assertFalse(cache.hasAudio(hashEarly416), "Early 416 must NOT commit partial file to cache");

            // 416 without Content-Range at offset 500 must also fail and NOT commit partial file
            URI uriMissingCr = URI.create("http://127.0.0.1:" + port + "/v1/jukebox/audio/" + hashMissingCr416);
            assertThrows(
                    IOException.class,
                    () -> {
                        try (ProgressiveRangeAudioSource.StreamHandle h =
                                source.openAudio(hashMissingCr416, uriMissingCr, () -> "tok")) {
                            h.stream().readAllBytes();
                        }
                    });
            assertFalse(cache.hasAudio(hashMissingCr416), "416 without Content-Range must NOT commit partial file");

            // Valid 416 (bytes */500 at offset 500) proves EOF and commits cleanly
            URI uriValid = URI.create("http://127.0.0.1:" + port + "/v1/jukebox/audio/" + hashValid416);
            byte[] downloaded;
            try (ProgressiveRangeAudioSource.StreamHandle h = source.openAudio(hashValid416, uriValid, () -> "tok")) {
                downloaded = h.stream().readAllBytes();
            }
            assertArrayEquals(first500, downloaded);
            assertTrue(cache.hasAudio(hashValid416), "Valid 416 proving offset == N should commit to cache");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejects200AtNonZeroOffsetWithoutCaching(@TempDir Path dir) throws Exception {
        String hash200AfterOffset = "9".repeat(64);
        byte[] chunk1 = new byte[500];
        byte[] full200 = new byte[1000];
        AtomicInteger calls = new AtomicInteger(0);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/jukebox/audio/" + hash200AfterOffset,
                ex -> {
                    if (calls.incrementAndGet() == 1) {
                        ex.getResponseHeaders().add("Content-Range", "bytes 0-499/1000");
                        ex.sendResponseHeaders(206, chunk1.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(chunk1);
                        }
                    } else {
                        ex.sendResponseHeaders(200, full200.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(full200);
                        } catch (IOException ignored) {
                        }
                    }
                });
        server.start();
        try {
            ClientAudioCache cache = new ClientAudioCache(dir, 1024 * 1024);
            ProgressiveRangeAudioSource source = new ProgressiveRangeAudioSource(cache, 4096, 4096);
            URI uri =
                    URI.create(
                            "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/jukebox/audio/" + hash200AfterOffset);

            assertThrows(
                    IOException.class,
                    () -> {
                        try (ProgressiveRangeAudioSource.StreamHandle h =
                                source.openAudio(hash200AfterOffset, uri, () -> "tok")) {
                            h.stream().readAllBytes();
                        }
                    });
            assertEquals(2, calls.get());
            assertFalse(cache.hasAudio(hash200AfterOffset), "HTTP 200 at offset > 0 must never commit cache");
        } finally {
            server.stop(0);
        }
    }
}
