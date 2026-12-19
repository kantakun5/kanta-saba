package dev.fugu.companion.fabric.media;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Fetches raw voice Ogg bytes from the gateway (B-261), following the
 * {@link MediaPreviewClient} HTTP rules: Bearer read token, no redirects,
 * 2MB cap. For voice assets the gateway {@code /v1/assets/{id}/bytes}
 * endpoint returns the original Ogg ({@code audio/ogg}), not a PNG preview.
 */
public final class VoiceFetchClient {
    public static final int MAX_BYTES = MediaPreviewClient.MAX_BYTES;

    public record Fetch(boolean ok, String code, byte[] body) {
        public static Fetch fail(String code) {
            return new Fetch(false, code, null);
        }

        static Fetch ogg(byte[] body) {
            return new Fetch(true, "OK", body);
        }
    }

    private VoiceFetchClient() {}

    public static boolean isOgg(byte[] body) {
        return body != null
                && body.length >= 4
                && body[0] == 'O'
                && body[1] == 'g'
                && body[2] == 'g'
                && body[3] == 'S';
    }

    /** A read token is consumed when the gateway answers; only retry pre-response IO failures. */
    public static boolean retryable(Fetch fetch) {
        return MediaPreviewClient.retryable(
                new MediaPreviewClient.Fetch(
                        fetch != null && fetch.ok(), fetch == null ? null : fetch.code(), null, null));
    }

    public static Fetch fetchWithFallback(
            List<String> gateways, String assetId, String token, int connectMs, int readMs,
            Consumer<String> onFallback) {
        if (gateways == null || gateways.isEmpty()) {
            return Fetch.fail("BAD_GATEWAY");
        }
        Fetch last = null;
        for (int i = 0; i < gateways.size(); i++) {
            Fetch fetch = fetch(gateways.get(i), assetId, token, connectMs, readMs);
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

    public static Fetch fetch(String gatewayBase, String assetId, String token, int connectMs, int readMs) {
        if (MediaPreviewClient.rejectGateway(gatewayBase) != null) {
            return Fetch.fail("BAD_GATEWAY");
        }
        if (MediaPreviewClient.rejectAssetId(assetId) != null) {
            return Fetch.fail("BAD_ASSET");
        }
        if (token == null || token.isBlank() || token.indexOf('\r') >= 0 || token.indexOf('\n') >= 0) {
            return Fetch.fail("NO_TOKEN");
        }
        String trimmed = gatewayBase.trim();
        String base = trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        HttpURLConnection conn = null;
        try {
            URI uri = URI.create(base + "/v1/assets/" + assetId + "/bytes");
            conn = (HttpURLConnection) uri.toURL().openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Accept", "audio/ogg");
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
                return Fetch.fail(MediaPreviewClient.safe(code));
            }
            if (body.length == 0) {
                return Fetch.fail("EMPTY");
            }
            String lowered = type == null ? "" : type.toLowerCase(Locale.ROOT);
            boolean oggType = lowered.startsWith("audio/ogg") || lowered.startsWith("application/ogg");
            boolean octet = lowered.startsWith("application/octet-stream");
            if ((oggType || octet || type == null) && isOgg(body)) {
                return Fetch.ogg(body);
            }
            if (isOgg(body) && (type == null || lowered.isBlank())) {
                return Fetch.ogg(body);
            }
            return Fetch.fail("BAD_OGG");
        } catch (IllegalArgumentException ex) {
            // URI.create failures (malformed gateway/asset text) are a bad gateway, never a crash.
            return Fetch.fail("BAD_GATEWAY");
        } catch (Exception ex) {
            return Fetch.fail(PreviewMessages.ioCode(ex));
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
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
