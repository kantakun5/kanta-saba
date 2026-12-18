package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Real HTTP routing and authorization-boundary tests for {@code GET /v1/view/<assetId>?t=<readToken>}
 * and strict Bearer-header enforcement on {@code GET /v1/assets/<assetId>/bytes}.
 */
final class MediaGatewayViewEndpointTest {
    private static final String SECRET = "test-control-secret-0123456789abcdef";
    private static final String DEPLOYMENT = "deploy-view-test";

    @Test
    void viewEndpointValidatesTokenConsumesJtiSetsSecurityHeadersAndBytesRejectsQueryToken(
            @TempDir Path dir) throws Exception {
        MediaGatewayMain.ServerConfig cfg =
                MediaGatewayMain.ServerConfig.defaults(
                        0,
                        SECRET,
                        DEPLOYMENT,
                        dir.resolve("assets"),
                        dir.resolve("packs"),
                        null);
        // B-221 §3.6: defaults(...) is the disabled shape (sentinel port, no legacy flag).
        assertEquals(-1, cfg.jukeboxPort());
        assertFalse(cfg.allowLegacySharedJukeboxForTestOnly());
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(cfg)) {
            assertFalse(server.jukeboxEnabled());
            assertEquals(-1, server.jukeboxPort());
            assertNull(server.jukeboxBaseUrl());
            assertEquals("disabled", server.jukeboxMode());
            HttpClient http = HttpClient.newHttpClient();
            String base = server.baseUrl();

            String uploadToken = uploadToken(http, base, UUID.randomUUID().toString());
            String assetId = uploadRealPng(http, base, uploadToken);
            String otherAssetId = UUID.randomUUID().toString();

            // 1. /v1/assets/<id>/bytes?t=<valid> without Authorization header MUST still return 401
            // and MUST NOT consume the token.
            String token1 = mintReadToken(http, base, assetId, "viewer-1");
            HttpResponse<byte[]> bytesWithQuery =
                    http.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    base
                                                            + "/v1/assets/"
                                                            + assetId
                                                            + "/bytes?t="
                                                            + urlEnc(token1)))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(401, bytesWithQuery.statusCode());
            assertTrue(new String(bytesWithQuery.body(), StandardCharsets.UTF_8).contains("NO_TOKEN"));

            // 2. GET /v1/view/<assetId>?t=<valid> returns 200 + PNG + 4 required security headers.
            HttpResponse<byte[]> viewOk =
                    http.send(
                            HttpRequest.newBuilder(
                                            URI.create(base + "/v1/view/" + assetId + "?t=" + urlEnc(token1)))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, viewOk.statusCode());
            assertEquals("image/png", viewOk.headers().firstValue("Content-Type").orElse(""));
            assertEquals("no-referrer", viewOk.headers().firstValue("Referrer-Policy").orElse(""));
            assertEquals("private, no-store", viewOk.headers().firstValue("Cache-Control").orElse(""));
            assertEquals("nosniff", viewOk.headers().firstValue("X-Content-Type-Options").orElse(""));
            assertEquals(
                    "default-src 'none'; sandbox",
                    viewOk.headers().firstValue("Content-Security-Policy").orElse(""));
            byte[] pngBody = viewOk.body();
            assertTrue(pngBody.length >= 8);
            assertArrayEquals(
                    new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47},
                    new byte[] {pngBody[0], pngBody[1], pngBody[2], pngBody[3]});

            // 3. Replaying the same one-time readToken on /v1/view/ is rejected (401 TOKEN_REPLAY).
            HttpResponse<String> replay =
                    http.send(
                            HttpRequest.newBuilder(
                                            URI.create(base + "/v1/view/" + assetId + "?t=" + urlEnc(token1)))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, replay.statusCode());
            assertTrue(replay.body().contains("TOKEN_REPLAY"));

            // 4. Tampered token is rejected (401 bad_signature).
            String token2 = mintReadToken(http, base, assetId, "viewer-2");
            StringBuilder tampered = new StringBuilder(token2);
            int sigStart = token2.indexOf('.') + 1;
            tampered.setCharAt(sigStart, tampered.charAt(sigStart) == 'A' ? 'B' : 'A');
            HttpResponse<String> badSig =
                    http.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    base
                                                            + "/v1/view/"
                                                            + assetId
                                                            + "?t="
                                                            + urlEnc(tampered.toString())))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, badSig.statusCode());
            assertTrue(badSig.body().contains("bad_signature"));

            // 5. Token bound to assetId cannot view another assetId (403 ASSET_MISMATCH).
            HttpResponse<String> mismatch =
                    http.send(
                            HttpRequest.newBuilder(
                                            URI.create(base + "/v1/view/" + otherAssetId + "?t=" + urlEnc(token2)))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(403, mismatch.statusCode());
            assertTrue(mismatch.body().contains("ASSET_MISMATCH"));

            // 6. Missing or duplicate query token is rejected (401 NO_TOKEN).
            HttpResponse<String> missing =
                    http.send(
                            HttpRequest.newBuilder(URI.create(base + "/v1/view/" + assetId))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, missing.statusCode());
            assertTrue(missing.body().contains("NO_TOKEN"));

            HttpResponse<String> duplicate =
                    http.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    base
                                                            + "/v1/view/"
                                                            + assetId
                                                            + "?t="
                                                            + urlEnc(token2)
                                                            + "&t="
                                                            + urlEnc(token2)))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, duplicate.statusCode());
            assertTrue(duplicate.body().contains("NO_TOKEN"));

            // 7. Expired token and wrong deploymentId token are rejected (401).
            TokenService expiredTokens = new TokenService(SECRET, DEPLOYMENT, -10L);
            String expired = expiredTokens.issue("viewer-3|" + assetId, GatewayActions.READ_AUDIENCE);
            HttpResponse<String> expiredRsp =
                    http.send(
                            HttpRequest.newBuilder(
                                            URI.create(base + "/v1/view/" + assetId + "?t=" + urlEnc(expired)))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, expiredRsp.statusCode());
            assertTrue(expiredRsp.body().contains("expired"));

            TokenService wrongDepTokens = new TokenService(SECRET, "other-deploy", 60L);
            String wrongDep = wrongDepTokens.issue("viewer-3|" + assetId, GatewayActions.READ_AUDIENCE);
            HttpResponse<String> wrongDepRsp =
                    http.send(
                            HttpRequest.newBuilder(
                                            URI.create(base + "/v1/view/" + assetId + "?t=" + urlEnc(wrongDep)))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(401, wrongDepRsp.statusCode());
            assertTrue(wrongDepRsp.body().contains("bad_deployment"));

            // 8. Bearer header on /v1/assets/<id>/bytes still succeeds with a valid unconsumed token (200).
            HttpResponse<byte[]> bytesWithBearer =
                    http.send(
                            HttpRequest.newBuilder(
                                            URI.create(base + "/v1/assets/" + assetId + "/bytes"))
                                    .header("Authorization", "Bearer " + token2)
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, bytesWithBearer.statusCode());
        }
    }

    private static byte[] realPng() throws Exception {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xFF3366);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", out));
        return out.toByteArray();
    }

    private static String uploadToken(HttpClient http, String base, String sub) throws Exception {
        HttpResponse<String> rsp =
                http.send(
                        HttpRequest.newBuilder(URI.create(base + "/v1/token"))
                                .header("X-Fugu-Media-Secret", SECRET)
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString("{\"sub\":\"" + sub + "\"}"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertEquals(200, rsp.statusCode());
        return TokenService.extractString(rsp.body(), "token");
    }

    private static String uploadRealPng(HttpClient http, String base, String uploadToken) throws Exception {
        HttpResponse<String> rsp =
                http.send(
                        HttpRequest.newBuilder(URI.create(base + "/v1/upload"))
                                .header("Authorization", "Bearer " + uploadToken)
                                .header("Content-Type", "image/png")
                                .POST(HttpRequest.BodyPublishers.ofByteArray(realPng()))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertEquals(200, rsp.statusCode());
        return TokenService.extractString(rsp.body(), "assetId");
    }

    private static String mintReadToken(HttpClient http, String base, String assetId, String sub) throws Exception {
        HttpResponse<String> rsp =
                http.send(
                        HttpRequest.newBuilder(URI.create(base + "/v1/assets/" + assetId + "/read-token"))
                                .header("X-Fugu-Media-Secret", SECRET)
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString("{\"sub\":\"" + sub + "\"}"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertEquals(200, rsp.statusCode());
        return TokenService.extractString(rsp.body(), "readToken");
    }

    private static String urlEnc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
