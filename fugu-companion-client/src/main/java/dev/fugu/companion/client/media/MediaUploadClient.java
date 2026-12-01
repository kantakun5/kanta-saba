package dev.fugu.companion.client.media;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Companion-side upload client (S9-1). Sends image bytes to MediaGateway only — never to Paper.
 * Fabric Companion (I-005) and CLI / tests use this path.
 */
public final class MediaUploadClient {
    public static final int MAX_UPLOAD_BYTES = 2 * 1024 * 1024;
    public static final int MAX_RESPONSE_BYTES = 64 * 1024;

    public record UploadResult(boolean ok, String code, String assetId, String detail) {}

    private final String baseUrl;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;

    public MediaUploadClient(String baseUrl) {
        this(baseUrl, 2000, 5000);
    }

    public MediaUploadClient(String baseUrl, int connectTimeoutMs, int readTimeoutMs) {
        String b = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.baseUrl = b;
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
    }

    public UploadResult upload(String bearerToken, Path file, String contentType) throws IOException {
        // BUG-131: Pre-check file size and read bounded bytes to prevent CLI OOM on oversized files.
        long size = Files.size(file);
        if (size > MAX_UPLOAD_BYTES) {
            return new UploadResult(false, "OVERSIZED", null, "file exceeds 2 MiB limit: " + size);
        }
        byte[] body;
        try (InputStream in = Files.newInputStream(file)) {
            body = in.readNBytes(MAX_UPLOAD_BYTES + 1);
        }
        if (body.length > MAX_UPLOAD_BYTES) {
            return new UploadResult(false, "OVERSIZED", null, "file exceeds 2 MiB limit");
        }
        return uploadBytes(bearerToken, body, contentType);
    }

    public UploadResult uploadBytes(String bearerToken, byte[] body, String contentType) throws IOException {
        HttpURLConnection conn =
                (HttpURLConnection) URI.create(baseUrl + "/v1/upload").toURL().openConnection();
        try {
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
            conn.setRequestProperty(
                    "Content-Type", contentType == null ? "application/octet-stream" : contentType);
            conn.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body);
            }
            int code = conn.getResponseCode();
            String json = readBoundedResponse(conn, code, MAX_RESPONSE_BYTES);
            if (json == null) {
                return new UploadResult(false, "RESPONSE_TOO_LARGE", null, "response exceeded limit");
            }
            if (code == 200 && json.contains("\"ok\":true")) {
                return new UploadResult(true, "OK", extract(json, "assetId"), json);
            }
            String err = extract(json, "code");
            return new UploadResult(false, err == null ? "HTTP_" + code : err, null, json);
        } finally {
            conn.disconnect();
        }
    }

    /** Mint a short-lived upload token from Gateway using a Paper-issued grant. */
    public Optional<String> issueToken(String subject, String grant) throws IOException {
        HttpURLConnection conn =
                (HttpURLConnection) URI.create(baseUrl + "/v1/token").toURL().openConnection();
        try {
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            if (grant != null && !grant.isBlank()) {
                conn.setRequestProperty("Authorization", "Bearer " + grant.trim());
            }
            String sub = subject == null || subject.isBlank() ? "" : subject.replace("\"", "");
            byte[] payload = ("{\"sub\":\"" + sub + "\"}").getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(payload.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(payload);
            }
            int code = conn.getResponseCode();
            String json = readBoundedResponse(conn, code, MAX_RESPONSE_BYTES);
            if (code != 200 || json == null) {
                return Optional.empty();
            }
            return Optional.ofNullable(extract(json, "token"));
        } finally {
            conn.disconnect();
        }
    }

    /** Legacy unauthenticated mint. Only a gateway started with --allow-anonymous-token accepts it. */
    public Optional<String> issueToken(String subject) throws IOException {
        return issueToken(subject, null);
    }

    public String baseUrl() {
        return baseUrl;
    }

    public Optional<String> fetchAssetMeta(String assetId) throws IOException {
        HttpURLConnection conn =
                (HttpURLConnection)
                        URI.create(baseUrl + "/v1/assets/" + assetId + "/meta").toURL().openConnection();
        try {
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestMethod("GET");
            int code = conn.getResponseCode();
            String json = readBoundedResponse(conn, code, MAX_RESPONSE_BYTES);
            if (code != 200 || json == null) {
                return Optional.empty();
            }
            return Optional.of(json);
        } finally {
            conn.disconnect();
        }
    }

    /** Bounded response reader preventing client OOM on malicious/oversized replies (BUG-128). */
    static String readBoundedResponse(HttpURLConnection conn, int code, int maxBytes) throws IOException {
        long cl = conn.getContentLengthLong();
        if (cl > maxBytes) {
            return null;
        }
        InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        if (stream == null) {
            return "";
        }
        try (InputStream in = stream) {
            byte[] bytes = in.readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) {
                return null;
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    static String extract(String json, String key) {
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
        return end < 0 ? null : json.substring(start, end);
    }
}
