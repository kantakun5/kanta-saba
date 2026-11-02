package dev.fugu.companion.fabric.media;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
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

    private static Fetch fetch(
            String gatewayBase,
            String assetId,
            String token,
            int connectMs,
            int readMs,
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
        try {
            conn = (HttpURLConnection) uri.toURL().openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Accept", acceptHeader(animation));
            int status = conn.getResponseCode();
            if (status >= 300 && status < 400) {
                return Fetch.fail("REDIRECT");
            }
            String type = conn.getContentType();
            InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            byte[] body = in == null ? new byte[0] : in.readNBytes(MAX_BYTES + 1);
            if (body.length > MAX_BYTES) {
                return Fetch.fail("OVERSIZED");
            }
            if (status != 200) {
                String code = extract(new String(body, StandardCharsets.UTF_8), "code");
                return Fetch.fail(safe(code));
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
            return Fetch.fail(PreviewMessages.ioCode(ex));
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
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
