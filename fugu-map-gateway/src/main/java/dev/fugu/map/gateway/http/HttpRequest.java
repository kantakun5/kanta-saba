package dev.fugu.map.gateway.http;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable parsed HTTP/1.1 request.
 */
public final class HttpRequest {
    private final String method;
    private final String rawTarget;
    private final String path;
    private final String rawPathAndQuery;
    private final String queryString;
    private final Map<String, String> queryParams;
    private final String httpVersion;
    private final Map<String, String> headersLowercase;
    private final byte[] body;
    private final String remoteAddress;

    public HttpRequest(
            String method,
            String rawTarget,
            String path,
            String rawPathAndQuery,
            String queryString,
            Map<String, String> queryParams,
            String httpVersion,
            Map<String, String> headersLowercase,
            byte[] body,
            String remoteAddress) {
        this.method = Objects.requireNonNull(method, "method").toUpperCase(Locale.ROOT);
        this.rawTarget = Objects.requireNonNull(rawTarget, "rawTarget");
        this.path = Objects.requireNonNull(path, "path");
        this.rawPathAndQuery = Objects.requireNonNull(rawPathAndQuery, "rawPathAndQuery");
        this.queryString = queryString == null ? "" : queryString;
        this.queryParams = queryParams == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(queryParams));
        this.httpVersion = Objects.requireNonNull(httpVersion, "httpVersion");
        this.headersLowercase = headersLowercase == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(headersLowercase));
        this.body = body == null ? new byte[0] : body.clone();
        this.remoteAddress = remoteAddress == null ? "" : remoteAddress;
    }

    public String method() {
        return method;
    }

    public String rawTarget() {
        return rawTarget;
    }

    public String path() {
        return path;
    }

    public String rawPathAndQuery() {
        return rawPathAndQuery;
    }

    public String queryString() {
        return queryString;
    }

    public Map<String, String> queryParams() {
        return queryParams;
    }

    public String queryParam(String name) {
        return name == null ? null : queryParams.get(name);
    }

    public String httpVersion() {
        return httpVersion;
    }

    public Map<String, String> headersLowercase() {
        return headersLowercase;
    }

    public String header(String lowercaseName) {
        if (lowercaseName == null) {
            return null;
        }
        return headersLowercase.get(lowercaseName.toLowerCase(Locale.ROOT));
    }

    public String cookieHeader() {
        return header("cookie");
    }

    public byte[] body() {
        return body.clone();
    }

    public String bodyUtf8() {
        return new String(body, StandardCharsets.UTF_8);
    }

    public String remoteAddress() {
        return remoteAddress;
    }

    /**
     * Returns the client IP prioritizing Cloudflare's {@code CF-Connecting-IP} header
     * and falling back to the TCP peer address.
     */
    public String clientIp() {
        String cf = header("cf-connecting-ip");
        if (cf != null && !cf.isBlank()) {
            return cf.trim();
        }
        return remoteAddress;
    }

    /**
     * Extracts the lowercase {@code Host} header without port (handles IPv4, hostnames, and [IPv6]).
     */
    public String hostWithoutPort() {
        String host = header("host");
        if (host == null) {
            return "";
        }
        String trimmed = host.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return "";
        }
        if (trimmed.startsWith("[")) {
            int close = trimmed.indexOf(']');
            if (close > 0) {
                return trimmed.substring(0, close + 1);
            }
            return trimmed;
        }
        int colon = trimmed.indexOf(':');
        return colon >= 0 ? trimmed.substring(0, colon) : trimmed;
    }

    public boolean isWebSocketUpgrade() {
        String upgrade = header("upgrade");
        String connection = header("connection");
        if (upgrade == null || connection == null) {
            return false;
        }
        boolean hasWs = false;
        for (String token : upgrade.split(",")) {
            if ("websocket".equalsIgnoreCase(token.trim())) {
                hasWs = true;
                break;
            }
        }
        if (!hasWs) {
            return false;
        }
        for (String token : connection.split(",")) {
            if ("upgrade".equalsIgnoreCase(token.trim())) {
                return true;
            }
        }
        return false;
    }

    public boolean hasValidWebSocketVersion13() {
        String ver = header("sec-websocket-version");
        return ver != null && "13".equals(ver.trim());
    }

    public boolean hasValidWebSocketKey() {
        String key = header("sec-websocket-key");
        if (key == null || key.isBlank()) {
            return false;
        }
        try {
            byte[] decoded = java.util.Base64.getDecoder().decode(key.trim());
            return decoded.length == 16;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
