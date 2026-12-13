package dev.fugu.map.gateway.proxy;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;

/**
 * Common response DTO returned by all gateway proxies (B-242d §3.2).
 */
public record ProxyResponse(
        int status,
        String contentType,
        byte[] body,
        String cacheControl,
        String etag,
        String contentRange,
        boolean acceptRanges,
        String errorCode) {

    public ProxyResponse {
        body = body == null ? new byte[0] : body.clone();
    }

    @Override
    public byte[] body() {
        return body.clone();
    }

    public static ProxyResponse ok(String contentType, byte[] body, String cacheControl, String etag) {
        return new ProxyResponse(200, contentType, body, cacheControl, etag, null, false, null);
    }

    public static ProxyResponse partial(
            String contentType, byte[] body, String cacheControl, String etag, String contentRange) {
        return new ProxyResponse(206, contentType, body, cacheControl, etag, contentRange, true, null);
    }

    public static ProxyResponse error(int status, String errorCode) {
        return error(status, errorCode, "private, no-store");
    }

    public static ProxyResponse error(int status, String errorCode, String cacheControl) {
        String safeCode = errorCode == null ? "ERROR" : errorCode;
        String json = "{\"ok\":false,\"error\":\"" + escapeJson(safeCode) + "\"}";
        return new ProxyResponse(
                status,
                "application/json; charset=utf-8",
                json.getBytes(StandardCharsets.UTF_8),
                cacheControl,
                null,
                null,
                false,
                safeCode);
    }

    private static String escapeJson(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '"') {
                sb.append('\\').append(c);
            } else if (c < 0x20) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ProxyResponse other)) {
            return false;
        }
        return status == other.status
                && acceptRanges == other.acceptRanges
                && Objects.equals(contentType, other.contentType)
                && Arrays.equals(body, other.body)
                && Objects.equals(cacheControl, other.cacheControl)
                && Objects.equals(etag, other.etag)
                && Objects.equals(contentRange, other.contentRange)
                && Objects.equals(errorCode, other.errorCode);
    }

    @Override
    public int hashCode() {
        int h = Objects.hash(status, contentType, cacheControl, etag, contentRange, acceptRanges, errorCode);
        return 31 * h + Arrays.hashCode(body);
    }
}
