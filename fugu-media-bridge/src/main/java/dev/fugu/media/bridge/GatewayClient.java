package dev.fugu.media.bridge;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.bukkit.plugin.java.JavaPlugin;

/** HTTP client to external MediaGateway. Never sends/receives image payloads for gameplay. */
public final class GatewayClient {
    private final JavaPlugin plugin;
    private final String baseUrl;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final String secret;

    public GatewayClient(JavaPlugin plugin) {
        this.plugin = plugin;
        String base = plugin.getConfig().getString("gateway-base-url", "http://127.0.0.1:8787");
        this.baseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        this.connectTimeoutMs = plugin.getConfig().getInt("connect-timeout-ms", 1500);
        this.readTimeoutMs = plugin.getConfig().getInt("read-timeout-ms", 2000);
        MediaSecret.Decision decision =
                MediaSecret.fromConfig(
                        plugin.getConfig().getBoolean("production", false),
                        plugin.getConfig().getString("shared-secret", ""),
                        plugin.getConfig().getString("shared-secret-file", ""),
                        plugin.getDataFolder().toPath());
        if (!decision.ok()) {
            throw new IllegalStateException(decision.code());
        }
        this.secret = decision.secret();
        if (decision.warning() != null) {
            plugin.getLogger().warning(decision.warning());
        }
    }

    public CompletableFuture<Optional<String>> healthAsync() {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        String body = get("/health");
                        if (body != null && body.contains("\"ok\":true")) {
                            return Optional.of("UP");
                        }
                        return Optional.of("BAD_BODY");
                    } catch (Exception ex) {
                        return Optional.empty();
                    }
                });
    }

    public CompletableFuture<Optional<String>> issueTokenAsync(String playerId) {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        String json = "{\"sub\":\"" + playerId.replace("\"", "") + "\"}";
                        String body = postJson("/v1/token", json);
                        String token = extractJsonString(body, "token");
                        return Optional.ofNullable(token);
                    } catch (Exception ex) {
                        plugin.getLogger().warning("token issue failed: " + ex.getMessage());
                        return Optional.empty();
                    }
                });
    }

    /** Ask gateway to post inspected asset to Discord (Paper sends assetId only). */
    public CompletableFuture<DiscordPostResult> discordPostAsync(String assetId, String caption) {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        String json =
                                "{\"assetId\":\""
                                        + assetId.replace("\"", "")
                                        + "\",\"caption\":\""
                                        + (caption == null ? "" : caption.replace("\"", ""))
                                        + "\"}";
                        String body = postJsonWithSecret("/v1/discord/post", json, secret);
                        if (body.contains("\"ok\":true")) {
                            return DiscordPostResult.ok(
                                    extractJsonString(body, "messageUrl"),
                                    extractJsonString(body, "attachmentUrl"));
                        }
                        String code = extractJsonString(body, "code");
                        return DiscordPostResult.fail(code == null ? "FAIL" : code, body);
                    } catch (Exception ex) {
                        plugin.getLogger().warning("discord post failed: " + ex.getMessage());
                        return DiscordPostResult.fail("IO", ex.getMessage());
                    }
                });
    }

    public record DiscordPostResult(boolean ok, String code, String messageUrl, String attachmentUrl, String detail) {
        static DiscordPostResult ok(String messageUrl, String attachmentUrl) {
            return new DiscordPostResult(true, "OK", messageUrl, attachmentUrl, null);
        }

        static DiscordPostResult fail(String code, String detail) {
            return new DiscordPostResult(false, code, null, null, detail);
        }
    }

    /** Ask gateway to delete local asset copy (Paper never held bytes). */
    public CompletableFuture<DeleteResult> deleteAssetAsync(String assetId) {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        String body = deleteWithSecret("/v1/assets/" + assetId.replace("\"", ""), secret);
                        if (body.contains("\"ok\":true")) {
                            return DeleteResult.success();
                        }
                        String code = extractJsonString(body, "code");
                        return DeleteResult.fail(code == null ? "FAIL" : code, body);
                    } catch (Exception ex) {
                        plugin.getLogger().warning("asset delete failed: " + ex.getMessage());
                        return DeleteResult.fail("IO", ex.getMessage());
                    }
                });
    }

    public record ReadGrant(boolean ok, String code, String assetId, String mime, int bytes, String readToken) {
        static ReadGrant ok(String assetId, String mime, int bytes, String readToken) {
            return new ReadGrant(true, "OK", assetId, mime, bytes, readToken);
        }

        static ReadGrant fail(String code) {
            return new ReadGrant(false, code, null, null, 0, null);
        }
    }

    /** Ask the gateway to download a Discord CDN URL. The response is JSON only. */
    public CompletableFuture<ReadGrant> importDiscordAsync(String url, String subject) {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        String json =
                                "{\"url\":\""
                                        + jsonEscape(url)
                                        + "\",\"sub\":\""
                                        + jsonEscape(subject)
                                        + "\"}";
                        String body = postJsonWithSecret("/v1/discord/import", json, secret, 20_000);
                        return parseGrant(body);
                    } catch (Exception ex) {
                        plugin.getLogger().warning("discord import failed: " + ex.getClass().getSimpleName());
                        return ReadGrant.fail("IO");
                    }
                });
    }

    /** Mint a one-time preview token for an asset already stored on the gateway. */
    public CompletableFuture<ReadGrant> readTokenAsync(String assetId, String subject) {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        String json = "{\"sub\":\"" + jsonEscape(subject) + "\"}";
                        String body =
                                postJsonWithSecret(
                                        "/v1/assets/" + assetId + "/read-token", json, secret, 8_000);
                        return parseGrant(body);
                    } catch (Exception ex) {
                        plugin.getLogger().warning("read token failed: " + ex.getClass().getSimpleName());
                        return ReadGrant.fail("IO");
                    }
                });
    }

    private static ReadGrant parseGrant(String body) {
        if (body != null && body.contains("\"ok\":true")) {
            return ReadGrant.ok(
                    extractJsonString(body, "assetId"),
                    extractJsonString(body, "mime"),
                    extractJsonInt(body, "bytes"),
                    extractJsonString(body, "readToken"));
        }
        String code = extractJsonString(body, "code");
        return ReadGrant.fail(code == null || code.isBlank() ? "FAIL" : code);
    }

    private static String jsonEscape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public record DeleteResult(boolean ok, String code, String detail) {
        static DeleteResult success() {
            return new DeleteResult(true, "OK", null);
        }

        static DeleteResult fail(String code, String detail) {
            return new DeleteResult(false, code, detail);
        }
    }

    private String get(String path) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) URI.create(baseUrl + path).toURL().openConnection();
        conn.setConnectTimeout(connectTimeoutMs);
        conn.setReadTimeout(readTimeoutMs);
        conn.setRequestMethod("GET");
        try (InputStream in =
                conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream()) {
            if (in == null) {
                return "";
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private String postJson(String path, String json) throws IOException {
        return postJsonWithSecret(path, json, null, 15_000);
    }

    private String postJsonWithSecret(String path, String json, String secret) throws IOException {
        return postJsonWithSecret(path, json, secret, 15_000);
    }

    private String postJsonWithSecret(String path, String json, String secret, int readMs) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) URI.create(baseUrl + path).toURL().openConnection();
        conn.setConnectTimeout(connectTimeoutMs);
        conn.setReadTimeout(Math.max(readTimeoutMs, readMs));
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        if (secret != null && !secret.isBlank()) {
            conn.setRequestProperty("X-Fugu-Media-Secret", secret);
        }
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream out = conn.getOutputStream()) {
            out.write(bytes);
        }
        try (InputStream in =
                conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream()) {
            if (in == null) {
                return "";
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private String deleteWithSecret(String path, String secret) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) URI.create(baseUrl + path).toURL().openConnection();
        conn.setConnectTimeout(connectTimeoutMs);
        conn.setReadTimeout(Math.max(readTimeoutMs, 5000));
        conn.setRequestMethod("DELETE");
        if (secret != null && !secret.isBlank()) {
            conn.setRequestProperty("X-Fugu-Media-Secret", secret);
        }
        try (InputStream in =
                conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream()) {
            if (in == null) {
                return "";
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    static String extractJsonString(String json, String key) {
        if (json == null) {
            return null;
        }
        String needle = "\"" + key + "\":\"";
        int i = json.indexOf(needle);
        if (i < 0) {
            return null;
        }
        int start = i + needle.length();
        int end = json.indexOf('"', start);
        if (end < 0) {
            return null;
        }
        return json.substring(start, end);
    }

    static int extractJsonInt(String json, String key) {
        if (json == null) {
            return -1;
        }
        String needle = "\"" + key + "\":";
        int i = json.indexOf(needle);
        if (i < 0) {
            return -1;
        }
        int start = i + needle.length();
        int end = start;
        while (end < json.length() && (Character.isDigit(json.charAt(end)) || json.charAt(end) == '-')) {
            end++;
        }
        if (end == start) {
            return -1;
        }
        try {
            return Integer.parseInt(json.substring(start, end));
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    public String baseUrl() {
        return baseUrl;
    }
}
