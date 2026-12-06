package dev.fugu.jukebox.http;

import dev.fugu.jukebox.core.security.JukeboxToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StandaloneMediaServerTest {
    private static final String SECRET = "super-secret-standalone-test-key-123456";
    private static final String DEP = "deploy-test";
    private static final String AUDIO_HASH = "0123456789abcdef".repeat(4);
    private static final String COVER_HASH = "fedcba9876543210".repeat(4);

    @Test
    void enforcesHeaderOnlyBearerRejectsQueryTokenServesRange206And416WithNoStoreHeaders(@TempDir Path tempDir) throws Exception {
        Files.createDirectories(tempDir.resolve("audio"));
        Files.createDirectories(tempDir.resolve("covers"));
        byte[] audioBytes = new byte[1000];
        for (int i = 0; i < audioBytes.length; i++) {
            audioBytes[i] = (byte) (i & 0xFF);
        }
        Files.write(tempDir.resolve("audio").resolve(AUDIO_HASH + ".ogg"), audioBytes);
        Files.write(tempDir.resolve("covers").resolve(COVER_HASH + ".png"), new byte[]{1, 2, 3, 4});

        long nowSec = 1_700_000_000L;
        String sub = UUID.randomUUID().toString();
        String audioToken = JukeboxToken.mint(SECRET, sub, DEP, AUDIO_HASH, JukeboxToken.KIND_AUDIO, nowSec + 900L);
        String coverToken = JukeboxToken.mint(SECRET, sub, DEP, COVER_HASH, JukeboxToken.KIND_COVER, nowSec + 900L);

        try (StandaloneMediaServer server = new StandaloneMediaServer(
                "127.0.0.1", 0, tempDir, SECRET, DEP, 512L, () -> nowSec
        )) {
            HttpClient client = HttpClient.newHttpClient();
            String base = server.baseUrl();

            // 1. Query ?token= MUST be rejected with 401 (JB-05)
            HttpResponse<String> queryResp = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/v1/jukebox/audio/" + AUDIO_HASH + "?token=" + audioToken))
                            .header("Authorization", "Bearer " + audioToken)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(401, queryResp.statusCode());
            assertTrue(queryResp.body().contains("QUERY_TOKEN_FORBIDDEN"));

            // 2. Missing Authorization header -> 401
            HttpResponse<String> noAuth = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/v1/jukebox/audio/" + AUDIO_HASH)).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(401, noAuth.statusCode());

            // 3. Wrong kind/hash token (cover token on audio endpoint) -> 401
            HttpResponse<String> wrongKind = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/v1/jukebox/audio/" + AUDIO_HASH))
                            .header("Authorization", "Bearer " + coverToken)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(401, wrongKind.statusCode());

            // 4. Valid Range request -> 206 Partial Content with no-store headers & exact slice
            HttpResponse<byte[]> rangeResp = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/v1/jukebox/audio/" + AUDIO_HASH))
                            .header("Authorization", "Bearer " + audioToken)
                            .header("Range", "bytes=100-199")
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray()
            );
            assertEquals(206, rangeResp.statusCode());
            assertEquals("bytes 100-199/1000", rangeResp.headers().firstValue("Content-Range").orElse(""));
            assertEquals("audio/ogg", rangeResp.headers().firstValue("Content-Type").orElse(""));
            assertEquals("private, no-store", rangeResp.headers().firstValue("Cache-Control").orElse(""));
            assertEquals("no-store", rangeResp.headers().firstValue("CDN-Cache-Control").orElse(""));
            assertEquals("no-store", rangeResp.headers().firstValue("Cloudflare-CDN-Cache-Control").orElse(""));
            assertEquals("nosniff", rangeResp.headers().firstValue("X-Content-Type-Options").orElse(""));
            assertEquals(100, rangeResp.body().length);
            assertEquals((byte) 100, rangeResp.body()[0]);
            assertEquals((byte) 199, rangeResp.body()[99]);

            // 5. Unsatisfiable range -> 416 with Content-Range: bytes */1000
            HttpResponse<String> r416 = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/v1/jukebox/audio/" + AUDIO_HASH))
                            .header("Authorization", "Bearer " + audioToken)
                            .header("Range", "bytes=5000-")
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(416, r416.statusCode());
            assertEquals("bytes */1000", r416.headers().firstValue("Content-Range").orElse(""));

            // 6. Valid cover endpoint -> 200 image/png with no-store
            HttpResponse<byte[]> coverResp = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/v1/jukebox/cover/" + COVER_HASH))
                            .header("Authorization", "Bearer " + coverToken)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray()
            );
            assertEquals(200, coverResp.statusCode());
            assertEquals("image/png", coverResp.headers().firstValue("Content-Type").orElse(""));
            assertArrayEquals(new byte[]{1, 2, 3, 4}, coverResp.body());
        }
    }
}
