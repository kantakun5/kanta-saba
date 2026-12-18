package dev.fugu.proposal.bridge;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.bukkit.plugin.java.JavaPlugin;

public final class WorkerClient {
    private final JavaPlugin plugin;
    private final String baseUrl;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final int proposeTimeoutMs;
    private final String secret;

    /**
     * Uses the secret already resolved by the plugin (external file wins over inline). There is
     * deliberately no single-argument constructor reading the inline {@code shared-secret}
     * config value without resolution policy checks.
     */
    public WorkerClient(JavaPlugin plugin, String resolvedSecret) {
        if (resolvedSecret == null || resolvedSecret.isBlank()) {
            throw new IllegalStateException("RESOLVED_SECRET_REQUIRED");
        }
        this.plugin = plugin;
        String base = plugin.getConfig().getString("worker-base-url", "http://127.0.0.1:8788");
        this.baseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        if (!isLoopback(baseUrl)
                && !plugin.getConfig().getBoolean("allow-remote-worker", false)) {
            throw new IllegalStateException("WORKER_BASE_URL_NOT_LOOPBACK");
        }
        this.connectTimeoutMs = plugin.getConfig().getInt("connect-timeout-ms", 1500);
        this.readTimeoutMs = plugin.getConfig().getInt("read-timeout-ms", 5000);
        this.proposeTimeoutMs = plugin.getConfig().getInt("propose-timeout-ms", 120_000);
        this.secret = resolvedSecret == null ? "" : resolvedSecret;
    }

    public CompletableFuture<Optional<String>> healthAsync() {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        String body = get("/health");
                        if (body != null && body.contains("\"ok\":true")) {
                            return Optional.of(body);
                        }
                        return Optional.empty();
                    } catch (Exception ex) {
                        return Optional.empty();
                    }
                });
    }

    public CompletableFuture<Optional<String>> proposeAsync() {
        return proposeAsync("{}");
    }

    public CompletableFuture<Optional<String>> proposeAsync(String aggregateJson) {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        String body =
                                postJson(
                                        "/v1/propose",
                                        aggregateJson == null || aggregateJson.isBlank()
                                                ? "{}"
                                                : aggregateJson,
                                        proposeTimeoutMs);
                        if (!body.contains("\"ok\":true")) {
                            plugin.getLogger()
                                    .warning("propose non-ok body: " + truncate(body, 200));
                            return Optional.empty();
                        }
                        int i = body.indexOf("\"proposal\":");
                        if (i < 0) {
                            return Optional.empty();
                        }
                        int start = body.indexOf('{', i);
                        if (start < 0) {
                            return Optional.empty();
                        }
                        return Optional.of(extractObject(body, start));
                    } catch (Exception ex) {
                        plugin.getLogger().warning("propose failed: " + ex.getMessage());
                        return Optional.empty();
                    }
                });
    }

    public String baseUrl() {
        return baseUrl;
    }

    static boolean isLoopback(String url) {
        try {
            String host = URI.create(url).getHost();
            return host != null
                    && ("127.0.0.1".equals(host)
                            || "localhost".equalsIgnoreCase(host)
                            || "::1".equals(host)
                            || "[::1]".equals(host));
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public int proposeTimeoutMs() {
        return proposeTimeoutMs;
    }

    private String get(String path) throws Exception {
        HttpURLConnection conn =
                (HttpURLConnection) URI.create(baseUrl + path).toURL().openConnection();
        conn.setConnectTimeout(connectTimeoutMs);
        conn.setReadTimeout(readTimeoutMs);
        conn.setRequestMethod("GET");
        try (InputStream in =
                conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream()) {
            return in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private String postJson(String path, String json, int readTimeout) throws Exception {
        HttpURLConnection conn =
                (HttpURLConnection) URI.create(baseUrl + path).toURL().openConnection();
        conn.setConnectTimeout(connectTimeoutMs);
        conn.setReadTimeout(readTimeout);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        if (secret != null && !secret.isBlank()) {
            conn.setRequestProperty("X-Fugu-Proposal-Secret", secret);
        }
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream out = conn.getOutputStream()) {
            out.write(bytes);
        }
        try (InputStream in =
                conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream()) {
            return in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    static String extractObject(String json, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escape = false;
        for (int i = start; i < json.length(); i++) {
            char c = json.charAt(i);
            if (inString) {
                if (escape) {
                    escape = false;
                    continue;
                }
                if (c == '\\') {
                    escape = true;
                    continue;
                }
                if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
                continue;
            }
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return json.substring(start, i + 1);
                }
            }
        }
        return json.substring(start);
    }
}
