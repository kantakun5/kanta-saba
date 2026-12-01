package dev.fugu.companion.fabric.media;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Fetches a still PNG or a bounded animation from the configured gateway. Never follows redirects. */
public final class MediaPreviewClient {
    public static final int MAX_BYTES = 2 * 1024 * 1024;

    public record Fetch(boolean ok, String code, byte[] body, String contentType) {
        public static Fetch fail(String code) {
            return new Fetch(false, code, null, null);
        }

        static Fetch png(byte[] body) {
            return new Fetch(true, "OK", body, "image/png");
        }

        static Fetch anim(byte[] body) {
            return new Fetch(true, "OK", body, AnimPayload.CONTENT_TYPE);
        }

        public boolean animation() {
            return ok && contentType != null && contentType.startsWith(AnimPayload.CONTENT_TYPE);
        }
    }

    private MediaPreviewClient() {}

    /** Null when the gateway base URL is an http(s) origin the client may call. */
    public static String rejectGateway(String base) {
        if (base == null || base.isBlank() || base.length() > 300) {
            return "BAD_GATEWAY";
        }
        URI uri;
        try {
            uri = new URI(base.trim());
        } catch (URISyntaxException ex) {
            return "BAD_GATEWAY";
        }
        if (uri.getUserInfo() != null) {
            return "BAD_GATEWAY";
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            return "BAD_GATEWAY";
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            return "BAD_GATEWAY";
        }
        String path = uri.getPath();
        if (path != null && !path.isEmpty() && !"/".equals(path)) {
            return "BAD_GATEWAY";
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            return "BAD_GATEWAY";
        }
        return null;
    }

    public static String rejectAssetId(String assetId) {
        if (assetId == null) {
            return "BAD_ASSET";
        }
        try {
            String canonical = UUID.fromString(assetId).toString();
            return canonical.equals(assetId) ? null : "BAD_ASSET";
        } catch (IllegalArgumentException ex) {
            return "BAD_ASSET";
        }
    }

    public static Fetch fetch(String gatewayBase, String assetId, String token, int connectMs, int readMs) {
        return fetch(gatewayBase, assetId, token, connectMs, readMs, true, 0);
    }

    /** Still PNG only. The gateway keeps animation for clients that ask for it. */
    public static Fetch fetchStill(String gatewayBase, String assetId, String token, int connectMs, int readMs) {
        return fetch(gatewayBase, assetId, token, connectMs, readMs, false, 0);
    }

    /** Still PNG, downscaled by the gateway for the chat thumbnail. */
    public static Fetch fetchStill(
            String gatewayBase,
            String assetId,
            String token,
            int connectMs,
            int readMs,
            int maxEdge) {
        return fetch(gatewayBase, assetId, token, connectMs, readMs, false, maxEdge);
    }

    public static String acceptHeader(boolean animation) {
        return animation ? AnimPayload.CONTENT_TYPE + ", image/png" : "image/png";
    }

    /**
     * A token is consumed when a gateway answers. Only retry failures that happened before an
     * HTTP response (connection refused, timeout); retrying TOKEN_REPLAY/OVERSIZED would hide the
     * real error and always fail on the next gateway.
     */
    public static boolean retryable(Fetch fetch) {
        return fetch != null
                && !fetch.ok()
                && ("IO".equals(fetch.code()) || "TIMEOUT".equals(fetch.code()));
    }

    public static Fetch fetchWithFallback(
            List<String> gateways,
            String assetId,
            String token,
            int connectMs,
            int readMs,
            boolean animation,
            int maxEdge,
            Consumer<String> onFallback) {
        if (gateways == null || gateways.isEmpty()) {
            return Fetch.fail("BAD_GATEWAY");
        }
        Fetch last = null;
        for (int i = 0; i < gateways.size(); i++) {
            String gateway = gateways.get(i);
            Fetch fetch = fetch(gateway, assetId, token, connectMs, readMs, animation, maxEdge);
            if (fetch.ok() || !retryable(fetch)) {
                return fetch;
            }
            last = fetch;
            if (i + 1 < gateways.size() && onFallback != null) {
                onFallback.accept(gateways.get(i + 1));
            }
        }
        return last == null ? Fetch.fail("BAD_GATEWAY") : last;
    }

    private static final ScheduledExecutorService DEADLINE_WATCHDOG =
            Executors.newSingleThreadScheduledExecutor(
                    r -> {
                        Thread t = new Thread(r, "fugu-preview-deadline");
                        t.setDaemon(true);
                        return t;
                    });

    private static Fetch fetch(
            String gatewayBase,
            String assetId,
            String token,
            int connectMs,
            int readMs,
            boolean animation,
            int maxEdge) {
        long overallDeadlineMs = Math.max(1_000L, (long) connectMs + (long) readMs);
        return fetch(gatewayBase, assetId, token, connectMs, readMs, overallDeadlineMs, animation, maxEdge);
    }

    static Fetch fetch(
            String gatewayBase,
            String assetId,
            String token,
            int connectMs,
            int readMs,
            long overallDeadlineMs,
            boolean animation,
            int maxEdge) {
        if (rejectGateway(gatewayBase) != null) {
            return Fetch.fail("BAD_GATEWAY");
        }
        if (rejectAssetId(assetId) != null) {
            return Fetch.fail("BAD_ASSET");
        }
        if (token == null || token.isBlank() || token.indexOf('\r') >= 0 || token.indexOf('\n') >= 0) {
            return Fetch.fail("NO_TOKEN");
        }
        if (maxEdge != 0 && (maxEdge < 64 || maxEdge > 2048)) {
            return Fetch.fail("BAD_MAX_EDGE");
        }
        String base = gatewayBase.endsWith("/") ? gatewayBase.substring(0, gatewayBase.length() - 1) : gatewayBase.trim();
        String suffix = maxEdge == 0 ? "" : "?maxEdge=" + maxEdge;
        URI uri = URI.create(base + "/v1/assets/" + assetId + "/bytes" + suffix);
        HttpURLConnection conn = null;
        ScheduledFuture<?> watchdog = null;
        AtomicBoolean deadlineHit = new AtomicBoolean(false);
        boolean responseReceived = false;
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, overallDeadlineMs));
        try {
            conn = (HttpURLConnection) uri.toURL().openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Accept", acceptHeader(animation));
            // BUG-129: Enforce total monotonic deadline so slow-trickle streams cannot wedge BUSY/thread forever.
            final HttpURLConnection activeConn = conn;
            watchdog =
                    DEADLINE_WATCHDOG.schedule(
                            () -> {
                                deadlineHit.set(true);
                                try {
                                    activeConn.disconnect();
                                } catch (RuntimeException ignored) {
                                }
                            },
                            Math.max(1L, overallDeadlineMs),
                            TimeUnit.MILLISECONDS);
            int status = conn.getResponseCode();
            // BUG-130: Once an HTTP status is received, one-time read token may already be consumed; never retry.
            responseReceived = true;
            if (status >= 300 && status < 400) {
                return Fetch.fail("REDIRECT");
            }
            long cl = conn.getContentLengthLong();
            if (cl > MAX_BYTES) {
                return Fetch.fail("OVERSIZED");
            }
            String type = conn.getContentType();
            InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            byte[] body = readBoundedWithDeadline(in, MAX_BYTES, deadlineNanos, deadlineHit);
            if (body == null) {
                return Fetch.fail("OVERSIZED");
            }
            if (status != 200) {
                String code = extract(new String(body, StandardCharsets.UTF_8), "code");
                return Fetch.fail(safe(code));
            }
            // BUG-130: A 200 whose declared Content-Length does not match the bytes actually read means the
            // gateway died mid-body. The status was already received (token consumed), so report a
            // non-retryable body error instead of accepting the truncated bytes as a valid PNG.
            if (cl >= 0 && body.length != cl) {
                return Fetch.fail("BODY_IO");
            }
            String lowered = type == null ? "" : type.toLowerCase(java.util.Locale.ROOT);
            boolean animType = lowered.startsWith(AnimPayload.CONTENT_TYPE);
            boolean pngType = lowered.startsWith("image/png");
            boolean animMagic = body.length >= 4 && body[0] == 'F' && body[1] == 'A' && body[2] == 'N' && body[3] == 'I';
            boolean pngMagic = body.length >= 8 && body[0] == (byte) 0x89 && body[1] == 0x50;
            if (animType || (type == null && animMagic)) {
                if (!animMagic) {
                    return Fetch.fail("BAD_IMAGE");
                }
                return Fetch.anim(body);
            }
            if (pngType || pngMagic) {
                if (!pngMagic) {
                    return Fetch.fail("BAD_IMAGE");
                }
                return Fetch.png(body);
            }
            return Fetch.fail("BAD_TYPE");
        } catch (Exception ex) {
            if (deadlineHit.get()) {
                return Fetch.fail(responseReceived ? "BODY_TIMEOUT" : "TIMEOUT");
            }
            if (responseReceived) {
                return Fetch.fail(ex instanceof SocketTimeoutException ? "BODY_TIMEOUT" : "BODY_IO");
            }
            return Fetch.fail(PreviewMessages.ioCode(ex));
        } finally {
            if (watchdog != null) {
                watchdog.cancel(false);
            }
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static byte[] readBoundedWithDeadline(
            InputStream in, int maxBytes, long deadlineNanos, AtomicBoolean deadlineHit)
            throws IOException {
        if (in == null) {
            return new byte[0];
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try (InputStream stream = in) {
            int n;
            while ((n = stream.read(buf)) >= 0) {
                if (deadlineHit.get() || System.nanoTime() > deadlineNanos) {
                    deadlineHit.set(true);
                    throw new SocketTimeoutException("overall preview deadline exceeded");
                }
                if (out.size() + n > maxBytes) {
                    return null;
                }
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }

    static String safe(String code) {
        if (code == null || code.isBlank() || code.length() > 40) {
            return "FAIL";
        }
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c != '_' && !Character.isLetterOrDigit(c)) {
                return "FAIL";
            }
        }
        return code;
    }

    private static String extract(String json, String key) {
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
