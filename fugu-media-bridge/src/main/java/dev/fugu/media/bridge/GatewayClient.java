package dev.fugu.media.bridge;

import dev.fugu.contracts.media.MediaGrant;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.bukkit.plugin.java.JavaPlugin;

/** HTTP client to external MediaGateway. Never sends/receives image payloads for gameplay. */
public final class GatewayClient {
    private static final Pattern EMOJI_ID_PATTERN = Pattern.compile("^\\d{17,20}$");

    private final JavaPlugin plugin;
    private final Logger logger;
    private final String controlBaseUrl;
    private final String publicBaseUrl;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final String secret;
    private final String deploymentId;
    private final long grantTtlSeconds;

    public GatewayClient(JavaPlugin plugin) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        String control =
                plugin.getConfig().getString("control-base-url", "http://127.0.0.1:8787");
        String publicUrl = plugin.getConfig().getString("public-gateway-url", "");
        if (publicUrl == null || publicUrl.isBlank()) {
            publicUrl = plugin.getConfig().getString("gateway-base-url", control);
        }
        this.controlBaseUrl = normalize(control);
        this.publicBaseUrl = normalize(publicUrl);
        if (!isLoopback(controlBaseUrl)
                && !plugin.getConfig().getBoolean("allow-remote-control", false)) {
            throw new IllegalStateException("CONTROL_BASE_URL_NOT_LOOPBACK");
        }
        this.connectTimeoutMs = plugin.getConfig().getInt("connect-timeout-ms", 1500);
        this.readTimeoutMs = plugin.getConfig().getInt("read-timeout-ms", 2000);
        this.deploymentId =
                plugin.getConfig().getString("deployment-id", "deploy-s3-paper-26.2-87");
        this.grantTtlSeconds = Math.max(60L, plugin.getConfig().getLong("grant-ttl-seconds", 600L));
        MediaSecret.Decision decision =
                MediaSecret.fromConfig(
                        plugin.getConfig().getBoolean("production", false),
                        plugin.getConfig().getString("shared-secret", ""),
                        plugin.getConfig().getString("shared-secret-file", ""),
                        plugin.getDataFolder().toPath(),
                        plugin.getConfig().getBoolean("allow-dev-secret", false));
        if (!decision.ok()) {
            throw new IllegalStateException(decision.code());
        }
        this.secret = decision.secret();
        if (decision.warning() != null) {
            logger.warning(decision.warning());
        }
    }

    GatewayClient(String controlBaseUrl, String publicBaseUrl, String secret, Logger logger) {
        this.plugin = null;
        this.logger = logger == null ? Logger.getLogger("GatewayClient") : logger;
        this.controlBaseUrl = normalize(controlBaseUrl);
        this.publicBaseUrl = normalize(publicBaseUrl);
        if (!isLoopback(this.controlBaseUrl)) {
            throw new IllegalStateException("CONTROL_BASE_URL_NOT_LOOPBACK");
        }
        this.connectTimeoutMs = 1500;
        this.readTimeoutMs = 2000;
        this.deploymentId = "test-deploy";
        this.grantTtlSeconds = 600L;
        this.secret = secret == null ? "" : secret;
    }

    private static String normalize(String value) {
        String trimmed = value == null ? "" : value.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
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
                        String body = postJsonWithSecret("/v1/token", json, secret);
                        String token = extractJsonString(body, "token");
                        return Optional.ofNullable(token);
                    } catch (Exception ex) {
                        logger.warning("token issue failed: " + ex.getMessage());
                        return Optional.empty();
                    }
                });
    }

    /** Short-lived grant bound to one player UUID. The client sends it to /v1/token. */
    public String issueGrant(String playerId) {
        return MediaGrant.issue(secret, deploymentId, playerId, grantTtlSeconds);
    }

    public record AssetMetaResult(
            boolean ok,
            String code,
            String subject,
            int bytes,
            String mime,
            int durationMs,
            long expiresEpochSeconds) {
        static AssetMetaResult ok(String subject, int bytes, String mime) {
            return ok(subject, bytes, mime, 0, 0L);
        }

        static AssetMetaResult ok(
                String subject, int bytes, String mime, int durationMs, long expiresEpochSeconds) {
            return new AssetMetaResult(
                    true,
                    "OK",
                    subject,
                    bytes,
                    mime,
                    Math.max(0, durationMs),
                    Math.max(0L, expiresEpochSeconds));
        }

        static AssetMetaResult fail(String code) {
            return new AssetMetaResult(false, code, null, 0, null, 0, 0L);
        }
    }

    /** Ownership check for /media complete. Requires the control secret. */
    public CompletableFuture<AssetMetaResult> assetMetaAsync(String assetId) {
        String canonical = ImageIds.canonicalUuid(assetId);
        if (canonical == null) {
            return CompletableFuture.completedFuture(AssetMetaResult.fail("BAD_ASSET"));
        }
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        String body = getWithSecret("/v1/assets/" + canonical + "/meta", secret);
                        if (body.contains("\"ok\":true")) {
                            return AssetMetaResult.ok(
                                    extractJsonString(body, "sub"),
                                    extractJsonInt(body, "bytes"),
                                    extractJsonString(body, "mime"),
                                    Math.max(0, extractJsonInt(body, "durationMs")),
                                    extractJsonLong(body, "expires"));
                        }
                        String code = extractJsonString(body, "code");
                        return AssetMetaResult.fail(code == null ? "FAIL" : code);
                    } catch (Exception ex) {
                        logger.warning("asset meta failed: " + ex.getClass().getSimpleName());
                        return AssetMetaResult.fail("IO");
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
                        logger.warning("discord post failed: " + ex.getMessage());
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
        String canonical = ImageIds.canonicalUuid(assetId);
        if (canonical == null) {
            return CompletableFuture.completedFuture(DeleteResult.fail("BAD_ASSET", "invalid assetId"));
        }
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        String body = deleteWithSecret("/v1/assets/" + canonical, secret);
                        if (body.contains("\"ok\":true")) {
                            return DeleteResult.success();
                        }
                        String code = extractJsonString(body, "code");
                        return DeleteResult.fail(code == null ? "FAIL" : code, body);
                    } catch (Exception ex) {
                        logger.warning("asset delete failed: " + ex.getMessage());
                        return DeleteResult.fail("IO", ex.getMessage());
                    }
                });
    }

    public record ReadGrant(
            boolean ok, String code, String assetId, String mime, int bytes, String readToken, int durationMs) {
        static ReadGrant ok(String assetId, String mime, int bytes, String readToken) {
            return ok(assetId, mime, bytes, readToken, 0);
        }

        static ReadGrant ok(String assetId, String mime, int bytes, String readToken, int durationMs) {
            return new ReadGrant(
                    true, "OK", assetId, mime, bytes, readToken, Math.max(0, durationMs));
        }

        static ReadGrant fail(String code) {
            return new ReadGrant(false, code, null, null, 0, null, 0);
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
                        logger.warning("discord import failed: " + ex.getClass().getSimpleName());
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
                        logger.warning("read token failed: " + ex.getClass().getSimpleName());
                        return ReadGrant.fail("IO");
                    }
                });
    }

    static ReadGrant parseGrant(String body) {
        if (body != null && body.contains("\"ok\":true")) {
            return ReadGrant.ok(
                    extractJsonString(body, "assetId"),
                    extractJsonString(body, "mime"),
                    extractJsonInt(body, "bytes"),
                    extractJsonString(body, "readToken"),
                    Math.max(0, extractJsonInt(body, "durationMs")));
        }
        String code = extractJsonString(body, "code");
        return ReadGrant.fail(code == null || code.isBlank() ? "FAIL" : code);
    }

    /**
     * Syncs the allowed Discord guild emoji catalog (ID and animated flag only; no guild ID or URLs)
     * to MediaGateway. Non-fatal if MediaGateway is offline or returns an error.
     */
    public CompletableFuture<Boolean> syncEmojiCatalogAsync(
            String version, Map<String, Boolean> idToAnimated) {
        String json = buildEmojiCatalogJson(version, idToAnimated);
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        HttpResponseData res =
                                postJsonStatusWithSecret("/v1/emoji/catalog", json, secret, 5_000);
                        return res.status() >= 200
                                && res.status() < 300
                                && !res.body().contains("\"ok\":false");
                    } catch (Exception ex) {
                        logger.fine("emoji catalog sync skipped: " + ex.getClass().getSimpleName());
                        return false;
                    }
                });
    }

    static String buildEmojiCatalogJson(String version, Map<String, Boolean> idToAnimated) {
        StringBuilder sb = new StringBuilder(128);
        sb.append("{\"version\":\"").append(jsonEscape(version)).append("\",\"emojis\":[");
        if (idToAnimated != null && !idToAnimated.isEmpty()) {
            boolean first = true;
            for (Map.Entry<String, Boolean> entry : idToAnimated.entrySet()) {
                String id = entry.getKey();
                if (id == null || !EMOJI_ID_PATTERN.matcher(id).matches()) {
                    continue;
                }
                if (!first) {
                    sb.append(',');
                }
                first = false;
                boolean animated = Boolean.TRUE.equals(entry.getValue());
                sb.append("{\"id\":\"")
                        .append(id)
                        .append("\",\"animated\":")
                        .append(animated)
                        .append('}');
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    static String jsonEscape(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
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
        HttpURLConnection conn = (HttpURLConnection) URI.create(controlBaseUrl + path).toURL().openConnection();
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

    private String getWithSecret(String path, String secret) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) URI.create(controlBaseUrl + path).toURL().openConnection();
        conn.setConnectTimeout(connectTimeoutMs);
        conn.setReadTimeout(readTimeoutMs);
        conn.setRequestMethod("GET");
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

    private String postJsonWithSecret(String path, String json, String secret) throws IOException {
        return postJsonWithSecret(path, json, secret, 15_000);
    }

    private record HttpResponseData(int status, String body) {}

    private String postJsonWithSecret(String path, String json, String secret, int readMs) throws IOException {
        return postJsonStatusWithSecret(path, json, secret, Math.max(readTimeoutMs, readMs)).body();
    }

    private HttpResponseData postJsonStatusWithSecret(String path, String json, String secret, int timeoutMs)
            throws IOException {
        HttpURLConnection conn = (HttpURLConnection) URI.create(controlBaseUrl + path).toURL().openConnection();
        conn.setConnectTimeout(Math.min(connectTimeoutMs, timeoutMs));
        conn.setReadTimeout(timeoutMs);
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
        int status = conn.getResponseCode();
        try (InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream()) {
            String body = in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return new HttpResponseData(status, body);
        } finally {
            conn.disconnect();
        }
    }

    private String deleteWithSecret(String path, String secret) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) URI.create(controlBaseUrl + path).toURL().openConnection();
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

    /** Numeric or quoted-numeric long field (e.g. gateway {@code expires}); 0 when absent/invalid. */
    static long extractJsonLong(String json, String key) {
        int numeric = extractJsonInt(json, key);
        if (numeric > 0) {
            return numeric;
        }
        String quoted = extractJsonString(json, key);
        if (quoted == null) {
            return 0L;
        }
        try {
            return Math.max(0L, Long.parseLong(quoted.trim()));
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    public String baseUrl() {
        return publicBaseUrl;
    }

    public String publicBaseUrl() {
        return publicBaseUrl;
    }

    public String controlBaseUrl() {
        return controlBaseUrl;
    }
}
