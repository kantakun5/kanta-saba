package dev.fugu.map.gateway.auth;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Strict CSRF guard for state-changing HTTP endpoints ({@code POST}/{@code PUT}/{@code DELETE}).
 *
 * <p>Requires all three checks simultaneously: {@code Origin == publicOrigin},
 * {@code Sec-Fetch-Site == same-origin}, and {@code X-Fugu-CSRF == 1}.
 */
public final class CsrfGuard {
    private static final Set<String> ALLOWED_METHODS = Set.of("POST", "PUT", "DELETE");

    public record CheckResult(boolean allowed, String reason) {
        public CheckResult {
            reason = reason == null ? "" : reason;
        }
    }

    private final String expectedOrigin;

    public CsrfGuard(String publicOrigin) {
        String trimmed = Objects.requireNonNull(publicOrigin, "publicOrigin").trim();
        if (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        this.expectedOrigin = normalizeOrigin(trimmed);
    }

    public String expectedOrigin() {
        return expectedOrigin;
    }

    public CheckResult verifyStateChange(String method, Map<String, String> headersLowercase) {
        if (method == null || !ALLOWED_METHODS.contains(method.trim().toUpperCase(Locale.ROOT))) {
            return new CheckResult(false, "method_not_allowed");
        }
        Map<String, String> headers = normalizeLowercaseKeys(headersLowercase);
        String rawOrigin = headers.get("origin");
        if (rawOrigin == null || rawOrigin.isBlank()) {
            return new CheckResult(false, "missing_origin");
        }
        String normalizedOrigin;
        try {
            normalizedOrigin = normalizeOrigin(rawOrigin);
        } catch (IllegalArgumentException ex) {
            return new CheckResult(false, "invalid_origin");
        }
        if (!expectedOrigin.equals(normalizedOrigin)) {
            return new CheckResult(false, "origin_mismatch");
        }
        String secFetchSite = headers.get("sec-fetch-site");
        if (secFetchSite == null || !"same-origin".equalsIgnoreCase(secFetchSite.trim())) {
            return new CheckResult(false, "invalid_sec_fetch_site");
        }
        String csrfHeader = headers.get("x-fugu-csrf");
        if (csrfHeader == null || !"1".equals(csrfHeader.trim())) {
            return new CheckResult(false, "invalid_csrf_header");
        }
        return new CheckResult(true, "ok");
    }

    private static String normalizeOrigin(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("origin must not be blank");
        }
        String trimmed = raw.trim();
        if ("null".equalsIgnoreCase(trimmed)) {
            throw new IllegalArgumentException("null origin is not allowed");
        }
        URI uri = URI.create(trimmed);
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null || host.isBlank()) {
            throw new IllegalArgumentException("origin must contain scheme and host: " + raw);
        }
        if ((uri.getRawPath() != null && !uri.getRawPath().isEmpty())
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("origin must not contain path, query, fragment, or userinfo");
        }
        String lowerScheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) {
            throw new IllegalArgumentException("unsupported origin scheme: " + scheme);
        }
        int port = uri.getPort();
        boolean defaultPort = ("http".equals(lowerScheme) && port == 80)
                || ("https".equals(lowerScheme) && port == 443);
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if (port < 0 || defaultPort) {
            return lowerScheme + "://" + lowerHost;
        }
        return lowerScheme + "://" + lowerHost + ":" + port;
    }

    private static Map<String, String> normalizeLowercaseKeys(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                out.put(entry.getKey().toLowerCase(Locale.ROOT), entry.getValue());
            }
        }
        return out;
    }
}
