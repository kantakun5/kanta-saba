package dev.fugu.map.gateway.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class HttpDiscordOAuthClientTest {

    private static HttpDiscordOAuthClient newClient(HttpServer server) {
        return newClient(server, HttpDiscordOAuthClient.REQUEST_TIMEOUT);
    }

    private static HttpDiscordOAuthClient newClient(HttpServer server, Duration requestTimeout) {
        int port = server.getAddress().getPort();
        HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(requestTimeout)
                .build();
        return new HttpDiscordOAuthClient(
                "client-123",
                "client-secret-0123456789abcdef",
                http,
                URI.create("http://127.0.0.1:" + port + "/oauth2/token"),
                URI.create("http://127.0.0.1:" + port + "/users/@me"),
                requestTimeout);
    }

    private static void sendJson(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }

    @Test
    void exchangesCodeAndFetchesUserProfile() throws Exception {
        AtomicReference<String> authHeader = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/oauth2/token", ex -> {
            ex.getRequestBody().readAllBytes();
            byte[] json = "{\"access_token\":\"tok_abc123\",\"token_type\":\"Bearer\"}"
                    .getBytes(StandardCharsets.UTF_8);
            sendJson(ex, 200, json);
        });
        server.createContext("/users/@me", ex -> {
            authHeader.set(ex.getRequestHeaders().getFirst("Authorization"));
            byte[] json = "{\"id\":\"99887766\",\"username\":\"steve\",\"global_name\":null}"
                    .getBytes(StandardCharsets.UTF_8);
            sendJson(ex, 200, json);
        });
        server.start();
        try {
            HttpDiscordOAuthClient client = newClient(server);
            DiscordOAuthService.DiscordUserProfile profile = client.exchangeCodeAndFetchUser(
                    "code-1", "verifier-1", "https://knt5.com/map/auth/callback");
            assertEquals("Bearer tok_abc123", authHeader.get());
            assertEquals("99887766", profile.discordUserId());
            assertEquals("steve", profile.username());
            assertEquals("", profile.globalName());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsRedirectResponses() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/oauth2/token", ex -> {
            ex.getRequestBody().readAllBytes();
            ex.getResponseHeaders().set("Location", "http://127.0.0.1:" + server.getAddress().getPort() + "/other");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.start();
        try {
            HttpDiscordOAuthClient client = newClient(server);
            assertThrows(IOException.class, () ->
                    client.exchangeCodeAndFetchUser("c", "v", "https://knt5.com/map/auth/callback"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void abortsResponsesExceeding64KiB() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/oauth2/token", ex -> {
            ex.getRequestBody().readAllBytes();
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, 0);
            try (OutputStream os = ex.getResponseBody()) {
                byte[] chunk = "{\"access_token\":\"".getBytes(StandardCharsets.UTF_8);
                os.write(chunk);
                byte[] pad = new byte[4096];
                java.util.Arrays.fill(pad, (byte) 'a');
                for (int i = 0; i < 20; i++) {
                    os.write(pad);
                }
                os.write("\"}".getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // client closed early on size limit
            }
        });
        server.start();
        try {
            HttpDiscordOAuthClient client = newClient(server);
            IOException ex = assertThrows(IOException.class, () ->
                    client.exchangeCodeAndFetchUser("c", "v", "https://knt5.com/map/auth/callback"));
            assertTrue(ex.getMessage().contains("response_too_large"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsMalformedJsonNonTextualFieldsAndInvalidAccessToken() throws Exception {
        AtomicReference<String> tokenBody = new AtomicReference<>();
        AtomicReference<String> userBody = new AtomicReference<>("{\"id\":\"1\",\"username\":\"u\"}");

        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/oauth2/token", ex -> {
            ex.getRequestBody().readAllBytes();
            sendJson(ex, 200, tokenBody.get().getBytes(StandardCharsets.UTF_8));
        });
        server.createContext("/users/@me", ex -> {
            sendJson(ex, 200, userBody.get().getBytes(StandardCharsets.UTF_8));
        });
        server.start();
        try {
            HttpDiscordOAuthClient client = newClient(server);

            tokenBody.set("not-json");
            assertThrows(IOException.class, () ->
                    client.exchangeCodeAndFetchUser("c", "v", "https://knt5.com/map/auth/callback"));

            tokenBody.set("[\"array-root\"]");
            assertThrows(IOException.class, () ->
                    client.exchangeCodeAndFetchUser("c", "v", "https://knt5.com/map/auth/callback"));

            tokenBody.set("{\"access_token\":12345}");
            assertThrows(IOException.class, () ->
                    client.exchangeCodeAndFetchUser("c", "v", "https://knt5.com/map/auth/callback"));

            tokenBody.set("{\"access_token\":\"bad\\ntoken\"}");
            assertThrows(IOException.class, () ->
                    client.exchangeCodeAndFetchUser("c", "v", "https://knt5.com/map/auth/callback"));

            tokenBody.set("{\"access_token\":\"bad token\"}");
            assertThrows(IOException.class, () ->
                    client.exchangeCodeAndFetchUser("c", "v", "https://knt5.com/map/auth/callback"));

            tokenBody.set("{\"access_token\":\"valid_token_123\"}");
            userBody.set("{\"id\":12345,\"username\":\"steve\"}");
            assertThrows(IOException.class, () ->
                    client.exchangeCodeAndFetchUser("c", "v", "https://knt5.com/map/auth/callback"));

            userBody.set("{\"id\":\"12345\",\"username\":{\"nested\":true}}");
            assertThrows(IOException.class, () ->
                    client.exchangeCodeAndFetchUser("c", "v", "https://knt5.com/map/auth/callback"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void timesOutWhenResponseBodyStalls() throws Exception {
        CountDownLatch releaseServer = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/oauth2/token", ex -> {
            ex.getRequestBody().readAllBytes();
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, 100);
            ex.getResponseBody().flush();
            try {
                releaseServer.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                ex.close();
            }
        });
        server.start();
        try {
            HttpDiscordOAuthClient client = newClient(server, Duration.ofMillis(200));
            long startNs = System.nanoTime();
            IOException ex = assertThrows(IOException.class, () ->
                    client.exchangeCodeAndFetchUser("c", "v", "https://knt5.com/map/auth/callback"));
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
            assertTrue(elapsedMs < 2_000L, "expected timeout within 2000ms, took " + elapsedMs + "ms");
            assertTrue(ex.getMessage() != null && !ex.getMessage().isBlank());
        } finally {
            releaseServer.countDown();
            server.stop(0);
        }
    }
}
