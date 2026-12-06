package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class GatewayClientTest {
    @Test
    void extractsTokenField() {
        assertEquals(
                "abc.def",
                GatewayClient.extractJsonString("{\"ok\":true,\"token\":\"abc.def\"}", "token"));
    }

    @Test
    void missingField() {
        assertNull(GatewayClient.extractJsonString("{\"ok\":true}", "token"));
    }

    @Test
    void controlUrlMustBeLoopback() {
        assertTrue(GatewayClient.isLoopback("http://127.0.0.1:8787"));
        assertTrue(GatewayClient.isLoopback("http://localhost:8787"));
        assertFalse(GatewayClient.isLoopback("http://practically-terrier.tun.ply.gg:58136"));
        assertFalse(GatewayClient.isLoopback("not a url"));
    }

    @Test
    void buildEmojiCatalogJsonFiltersInvalidIdsAndOmitsGuildAndUrls() {
        Map<String, Boolean> input = new LinkedHashMap<>();
        input.put("12345678901234567", false);
        input.put("12345678901234567890", true);
        input.put("short123", false);
        input.put("123456789012345678901", false);
        input.put("https://cdn.discordapp.com/emojis/123456789012345678.png", false);
        input.put("abc123456789012345", true);

        String json = GatewayClient.buildEmojiCatalogJson("v1\"\\test", input);
        assertEquals(
                "{\"version\":\"v1\\\"\\\\test\",\"emojis\":[{\"id\":\"12345678901234567\",\"animated\":false},{\"id\":\"12345678901234567890\",\"animated\":true}]}",
                json);
        assertFalse(json.contains("guild"));
        assertFalse(json.contains("https://"));
        assertFalse(json.contains("short123"));
    }

    @Test
    void syncEmojiCatalogPostsWithSecretHeaderAndHandlesErrorsNonFatally() throws Exception {
        AtomicReference<String> receivedMethod = new AtomicReference<>();
        AtomicReference<String> receivedPath = new AtomicReference<>();
        AtomicReference<String> receivedSecret = new AtomicReference<>();
        AtomicReference<String> receivedBody = new AtomicReference<>();

        HttpServer server =
                HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext(
                "/v1/emoji/catalog",
                exchange -> {
                    receivedMethod.set(exchange.getRequestMethod());
                    receivedPath.set(exchange.getRequestURI().getPath());
                    receivedSecret.set(exchange.getRequestHeaders().getFirst("X-Fugu-Media-Secret"));
                    receivedBody.set(
                            new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    byte[] resp = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, resp.length);
                    exchange.getResponseBody().write(resp);
                    exchange.close();
                });
        server.start();
        try {
            int port = server.getAddress().getPort();
            String url = "http://127.0.0.1:" + port;
            GatewayClient client =
                    new GatewayClient(url, url, "secret-xyz", Logger.getLogger("test"));
            Map<String, Boolean> emojis = new LinkedHashMap<>();
            emojis.put("123456789012345678", true);
            boolean ok = client.syncEmojiCatalogAsync("ver-42", emojis).get(5, TimeUnit.SECONDS);
            assertTrue(ok);
            assertEquals("POST", receivedMethod.get());
            assertEquals("/v1/emoji/catalog", receivedPath.get());
            assertEquals("secret-xyz", receivedSecret.get());
            assertEquals(
                    "{\"version\":\"ver-42\",\"emojis\":[{\"id\":\"123456789012345678\",\"animated\":true}]}",
                    receivedBody.get());
        } finally {
            server.stop(0);
        }

        // Server returning 500 -> returns false without throwing.
        HttpServer errServer =
                HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        errServer.createContext(
                "/v1/emoji/catalog",
                exchange -> {
                    exchange.getRequestBody().readAllBytes();
                    byte[] resp = "{\"ok\":false}".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(500, resp.length);
                    exchange.getResponseBody().write(resp);
                    exchange.close();
                });
        errServer.start();
        try {
            int port = errServer.getAddress().getPort();
            String url = "http://127.0.0.1:" + port;
            GatewayClient client =
                    new GatewayClient(url, url, "secret-xyz", Logger.getLogger("test"));
            assertFalse(
                    client.syncEmojiCatalogAsync("ver-42", Map.of("123456789012345678", false))
                            .get(5, TimeUnit.SECONDS));
        } finally {
            errServer.stop(0);
        }

        // Unreachable port -> returns false without throwing.
        int closedPort = unusedPort();
        String deadUrl = "http://127.0.0.1:" + closedPort;
        GatewayClient deadClient =
                new GatewayClient(deadUrl, deadUrl, "secret-xyz", Logger.getLogger("test"));
        assertFalse(
                deadClient.syncEmojiCatalogAsync("ver-42", Map.of("123456789012345678", false))
                        .get(5, TimeUnit.SECONDS));
    }

    private static int unusedPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}
