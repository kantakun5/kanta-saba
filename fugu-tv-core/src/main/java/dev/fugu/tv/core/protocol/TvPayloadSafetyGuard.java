package dev.fugu.tv.core.protocol;

import java.net.URI;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Second-layer defense for shared TV payloads. Shared DTOs structurally carry no
 * secrets; this guard additionally rejects forbidden keys, URL userinfo and
 * signed/credential URL parameters on both encode and decode.
 *
 * <p>String values are classified by key context: dedicated URL keys
 * ({@code thumbnailUrl}, {@code url}, {@code canonicalUrl}, {@code href},
 * {@code endpoint}, ...) must be whole, strictly parseable URLs, while free-text
 * fields (titles, shelf names) may legitimately mention an ordinary
 * {@code https://} URL and are only rejected when an embedded URL candidate
 * carries userinfo or a signed/credential parameter. Free-text scanning
 * inspects <em>every</em> {@code "://"} occurrence, including multiple URLs
 * packed against delimiter characters without whitespace (P2 regression).</p>
 *
 * <p>Fields whose contract forbids any URL scheme (structured ids,
 * {@code detailOrEmpty}, hints, queries) use the strict helper
 * {@link #rejectAnyUrlSchemeInFreeText(String)} instead.</p>
 */
public final class TvPayloadSafetyGuard {
    private static final Set<String> FORBIDDEN_KEY_SUBSTRINGS = Set.of(
            "password", "passwd", "secret", "accesstoken", "refreshtoken", "idtoken",
            "apikey", "authorization", "cookie", "credential", "oauth", "privatekey",
            "sessiontoken", "sessionid", "bearertoken", "clientsecret");
    /** Dedicated URL-typed keys (normalized: lowercase, `_`/`-`/`.` removed). */
    private static final Set<String> URL_KEYS = Set.of(
            "url", "urls", "uri", "canonicalurl", "href", "endpoint",
            "thumbnailurl", "thumbnailurlorempty", "imageurl", "videourl",
            "sourceurl", "downloadurl", "link");
    /** Signed-URL / credential query & fragment parameter names (percent-decoded, lowercase). */
    private static final Set<String> FORBIDDEN_SIGNED_PARAMS = Set.of(
            // AWS / S3
            "signature", "sig", "awsaccesskeyid", "x-amz-signature", "x-amz-credential",
            "x-amz-security-token", "x-amz-signedheaders", "x-amz-algorithm", "x-amz-date", "x-amz-expires",
            // CloudFront
            "policy", "key-pair-id", "expires",
            // GCS
            "x-goog-signature", "x-goog-credential", "x-goog-security-token", "x-goog-algorithm",
            "googleaccessid",
            // OAuth / auth families
            "access_token", "accesstoken", "refresh_token", "refreshtoken", "id_token", "idtoken",
            "client_secret", "clientsecret", "session_token", "sessiontoken", "token",
            "api_key", "apikey", "auth", "authorization", "cookie", "credential",
            "password", "passwd", "secret", "key");

    private TvPayloadSafetyGuard() {
    }

    public static void validateForEncode(Object payload) {
        validate(payload, "encode");
    }

    public static void validateForDecode(Object payload) {
        validate(payload, "decode");
    }

    public static void validatePayload(Object payload) {
        validate(payload, "validate");
    }

    public static void assertSafe(Object payload) {
        validate(payload, "validate");
    }

    /** Convenience used by tests/diagnostics to inspect a decoded payload graph. */
    public static void validate(Object payload) {
        validateValue(payload, "validate", 0, Collections.newSetFromMap(new IdentityHashMap<>()), null);
    }

    /**
     * Strict free-text rule for fields that must never carry a URL scheme at
     * all: any {@code "://"} occurrence (even a bare scheme mention) is
     * rejected. Used for structured media ids, {@code detailOrEmpty},
     * {@code titleHintOrEmpty}, shelf/query fields.
     */
    public static void rejectAnyUrlSchemeInFreeText(String value) {
        rejectAnyUrlSchemeInFreeText(value, "value");
    }

    public static void rejectAnyUrlSchemeInFreeText(String value, String field) {
        if (value == null) {
            throw new IllegalArgumentException(field + " must not be null");
        }
        if (value.contains("://")) {
            throw new IllegalArgumentException(field + " must not contain a URL scheme (\"://\")");
        }
    }

    private static void validate(Object payload, String phase) {
        validateValue(payload, phase, 0, Collections.newSetFromMap(new IdentityHashMap<>()), null);
    }

    private static void validateValue(Object value, String phase, int depth, Set<Object> seen, String keyContext) {
        if (depth > TvStrictJson.MAX_DEPTH) {
            throw new IllegalArgumentException("Payload nesting depth exceeds limit on " + phase);
        }
        if (value == null || value instanceof Number || value instanceof Boolean) {
            return;
        }
        if (value instanceof String s) {
            validateStringValue(s, phase, keyContext);
            return;
        }
        if (value instanceof TvRedactedSecret) {
            throw new IllegalArgumentException("Redacted secret wrapper must not appear in a shared payload");
        }
        if (value instanceof Map<?, ?> map) {
            if (!seen.add(map)) {
                throw new IllegalArgumentException("Payload contains a cycle on " + phase);
            }
            try {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!(entry.getKey() instanceof String key)) {
                        throw new IllegalArgumentException("Payload keys must be strings");
                    }
                    validateKey(key, phase);
                    validateValue(entry.getValue(), phase, depth + 1, seen, key);
                }
            } finally {
                seen.remove(map);
            }
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            if (!seen.add(iterable)) {
                throw new IllegalArgumentException("Payload contains a cycle on " + phase);
            }
            try {
                for (Object item : iterable) {
                    validateValue(item, phase, depth + 1, seen, keyContext);
                }
            } finally {
                seen.remove(iterable);
            }
            return;
        }
        throw new IllegalArgumentException(
                "Unsupported payload value type on " + phase + ": " + value.getClass().getName());
    }

    private static void validateKey(String key, String phase) {
        String normalized = key.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "").replace(".", "");
        for (String forbidden : FORBIDDEN_KEY_SUBSTRINGS) {
            if (normalized.contains(forbidden)) {
                throw new IllegalArgumentException("Forbidden payload key on " + phase + ": " + key);
            }
        }
        if (normalized.equals("sig") || normalized.equals("signature")) {
            throw new IllegalArgumentException("Forbidden payload key on " + phase + ": " + key);
        }
    }

    private static boolean isUrlKey(String keyContext) {
        if (keyContext == null) {
            return false;
        }
        String normalized = keyContext.toLowerCase(Locale.ROOT)
                .replace("_", "").replace("-", "").replace(".", "");
        return URL_KEYS.contains(normalized);
    }

    private static void validateStringValue(String value, String phase, String keyContext) {
        if (isUrlKey(keyContext)) {
            if (value.isBlank()) {
                return;
            }
            URI uri;
            try {
                uri = URI.create(value);
            } catch (Exception e) {
                throw new IllegalArgumentException("Malformed URL value in payload on " + phase, e);
            }
            if (uri.getRawUserInfo() != null) {
                throw new IllegalArgumentException("URL userinfo is forbidden in payload on " + phase);
            }
            rejectForbiddenParams(uri.getRawQuery(), false, phase, value);
            rejectForbiddenParams(uri.getRawFragment(), true, phase, value);
            return;
        }
        // Free text: inspect every embedded URL candidate. Every "://"
        // occurrence is examined independently (including several URLs packed
        // against delimiter characters with no whitespace between them);
        // ordinary harmless mentions still pass.
        int idx = 0;
        while (true) {
            int schemeEnd = value.indexOf("://", idx);
            if (schemeEnd < 0) {
                return;
            }
            int candidateStart = schemeStart(value, schemeEnd);
            int candidateEnd = candidateEnd(value, schemeEnd + 3);
            if (candidateEnd > schemeEnd + 3) {
                // A bare "http://" mention (nothing after the scheme) carries
                // nothing to authorize and is left alone, as before.
                validateUrlCandidate(value.substring(candidateStart, candidateEnd), phase);
            }
            idx = schemeEnd + 3;
        }
    }

    /** Start of the URL scheme immediately preceding the {@code "://"} at {@code schemeEnd}. */
    private static int schemeStart(String value, int schemeEnd) {
        int start = schemeEnd;
        while (start > 0) {
            char c = value.charAt(start - 1);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '+' || c == '-' || c == '.') {
                start--;
            } else {
                break;
            }
        }
        return start;
    }

    /** End of a URL candidate: the first prose delimiter at or after {@code from}. */
    private static int candidateEnd(String value, int from) {
        for (int i = from; i < value.length(); i++) {
            if (isUrlTerminator(value.charAt(i))) {
                return i;
            }
        }
        return value.length();
    }

    private static boolean isUrlTerminator(char c) {
        if (c <= 0x20 || c == 0x7F) {
            return true;
        }
        return switch (c) {
            case '"', '\'', '`', '<', '>', '\\', '|', '(', ')', '[', ']', '{', '}',
                    '「', '『', '【', '」', '』', '】', '（', '）', '。', '、', '，', '．',
                    '：', '；', '！', '？', '«', '»' -> true;
            default -> false;
        };
    }

    private static void validateUrlCandidate(String candidate, String phase) {
        int schemeEnd = candidate.indexOf("://");
        String rest = candidate.substring(schemeEnd + 3);
        int authorityEnd = rest.length();
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                authorityEnd = i;
                break;
            }
        }
        String authority = rest.substring(0, authorityEnd);
        if (authority.contains("@")) {
            throw new IllegalArgumentException("URL userinfo is forbidden in payload on " + phase);
        }
        String query = null;
        String fragment = null;
        int hash = candidate.indexOf('#');
        int question = candidate.indexOf('?');
        if (hash >= 0) {
            fragment = candidate.substring(hash + 1);
        }
        if (question >= 0 && (hash < 0 || question < hash)) {
            query = candidate.substring(question + 1, hash >= 0 ? hash : candidate.length());
        }
        rejectForbiddenParams(query, false, phase, candidate);
        rejectForbiddenParams(fragment, true, phase, candidate);
    }

    private static void rejectForbiddenParams(String rawParams, boolean isFragment, String phase, String source) {
        if (rawParams == null || rawParams.isEmpty()) {
            return;
        }
        String combined = isFragment ? rawParams.replace('?', '&') : rawParams;
        for (String pair : combined.split("[&;]")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String name = eq >= 0 ? pair.substring(0, eq) : pair;
            String decoded = percentDecodeOnce(name).toLowerCase(Locale.ROOT);
            if (FORBIDDEN_SIGNED_PARAMS.contains(decoded)) {
                throw new IllegalArgumentException(
                        "Signed/credential URL parameter '" + decoded + "' in payload on " + phase);
            }
        }
    }

    private static String percentDecodeOnce(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '%' && i + 2 < value.length()) {
                int hi = Character.digit(value.charAt(i + 1), 16);
                int lo = Character.digit(value.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    sb.append((char) ((hi << 4) | lo));
                    i += 2;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
