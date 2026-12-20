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
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Companion-side upload client (S9-1). Sends image bytes to MediaGateway only — never to Paper.
 * Fabric Companion (I-005) and CLI / tests use this path.
 */
public final class MediaUploadClient {
    public record UploadResult(boolean ok, String code, String assetId, String detail) {}

    /** Test-only construction counter (see {@link #createdCountForTest()}). */
    private static final AtomicLong CREATED_COUNT = new AtomicLong(0L);

    private final String baseUrl;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private volatile HttpURLConnection activeConnection;
    private volatile boolean cancelled;

    public MediaUploadClient(String baseUrl) {
        this(baseUrl, 2000, 5000);
    }

    public MediaUploadClient(String baseUrl, int connectTimeoutMs, int readTimeoutMs) {
        String b = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.baseUrl = b;
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
        CREATED_COUNT.incrementAndGet();
    }

    /**
     * Instances created since the last {@link #resetCreatedCountForTest()}.
     * Test-only counter (simple increment, no other effect); L5 checks that
     * generation is 0 on paths that must not construct an upload client.
     */
    public static long createdCountForTest() {
        return CREATED_COUNT.get();
    }

    /** Resets the construction counter. Test-only. */
    public static void resetCreatedCountForTest() {
        CREATED_COUNT.set(0L);
    }

    public UploadResult upload(String bearerToken, Path file, String contentType) throws IOException {
        byte[] body = Files.readAllBytes(file);
        return uploadBytes(bearerToken, body, contentType);
    }

    /**
     * Latches cancellation for this instance and disconnects any in-flight
     * request. A disconnect from another thread aborts blocking socket IO
     * that thread interruption alone cannot stop. Instances are single-use
     * in practice (one per upload attempt), so the latch needs no reset.
     */
    public void cancel() {
        cancelled = true;
        HttpURLConnection conn = activeConnection;
        if (conn != null) {
            try {
                conn.disconnect();
            } catch (Throwable ignored) {
                // best-effort abort; the worker observes the failure and stops
            }
        }
    }

    public boolean isCancelled() {
        return cancelled;
    }

    private boolean isCancelled(BooleanSupplier signal) {
        return cancelled || (signal != null && signal.getAsBoolean());
    }

    private static IOException cancelledError() {
        return new IOException("upload cancelled");
    }

    public UploadResult uploadBytes(String bearerToken, byte[] body, String contentType) throws IOException {
        return uploadBytes(bearerToken, body, contentType, null);
    }

    /** Cancellable variant: throws {@link IOException} ("upload cancelled") when cancelled. */
    public UploadResult uploadBytes(
            String bearerToken, byte[] body, String contentType, BooleanSupplier cancelledSignal)
            throws IOException {
        if (isCancelled(cancelledSignal)) {
            throw cancelledError();
        }
        HttpURLConnection conn =
                (HttpURLConnection) URI.create(baseUrl + "/v1/upload").toURL().openConnection();
        activeConnection = conn;
        try {
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
            conn.setRequestProperty(
                    "Content-Type", contentType == null ? "application/octet-stream" : contentType);
            conn.setFixedLengthStreamingMode(body.length);
            if (isCancelled(cancelledSignal)) {
                throw cancelledError();
            }
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body);
            }
            if (isCancelled(cancelledSignal)) {
                throw cancelledError();
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String json = stream == null ? "" : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            if (isCancelled(cancelledSignal)) {
                throw cancelledError();
            }
            if (code == 200 && json.contains("\"ok\":true")) {
                return new UploadResult(true, "OK", extract(json, "assetId"), json);
            }
            String err = extract(json, "code");
            return new UploadResult(false, err == null ? "HTTP_" + code : err, null, json);
        } finally {
            conn.disconnect();
            if (activeConnection == conn) {
                activeConnection = null;
            }
        }
    }

    /** Mint a short-lived upload token from Gateway using a Paper-issued grant. */
    public Optional<String> issueToken(String subject, String grant) throws IOException {
        return issueToken(subject, grant, null);
    }

    /** Cancellable variant: throws {@link IOException} ("upload cancelled") when cancelled. */
    public Optional<String> issueToken(String subject, String grant, BooleanSupplier cancelledSignal)
            throws IOException {
        if (isCancelled(cancelledSignal)) {
            throw cancelledError();
        }
        HttpURLConnection conn =
                (HttpURLConnection) URI.create(baseUrl + "/v1/token").toURL().openConnection();
        activeConnection = conn;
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
            if (isCancelled(cancelledSignal)) {
                throw cancelledError();
            }
            try (OutputStream out = conn.getOutputStream()) {
                out.write(payload);
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String json = stream == null ? "" : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            if (isCancelled(cancelledSignal)) {
                throw cancelledError();
            }
            if (code != 200) {
                return Optional.empty();
            }
            return Optional.ofNullable(extract(json, "token"));
        } finally {
            conn.disconnect();
            if (activeConnection == conn) {
                activeConnection = null;
            }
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
        conn.setConnectTimeout(connectTimeoutMs);
        conn.setReadTimeout(readTimeoutMs);
        conn.setRequestMethod("GET");
        int code = conn.getResponseCode();
        InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String json = stream == null ? "" : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        conn.disconnect();
        if (code != 200) {
            return Optional.empty();
        }
        return Optional.of(json);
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
