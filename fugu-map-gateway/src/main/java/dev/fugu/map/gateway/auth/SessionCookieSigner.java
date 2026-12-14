package dev.fugu.map.gateway.auth;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * HMAC-SHA256 signer and parser for the {@code fugu_map_sid} session cookie.
 */
public final class SessionCookieSigner {
    public static final String COOKIE_NAME = "fugu_map_sid";
    public static final int MIN_KEY_BYTES = 32;
    private static final int MAC_BYTES = 32;
    private static final byte[] DOMAIN_PREFIX = "fugu_map_sid:v1:".getBytes(StandardCharsets.UTF_8);

    private final byte[] signingKey;

    public SessionCookieSigner(byte[] signingKey) {
        Objects.requireNonNull(signingKey, "signingKey");
        if (signingKey.length < MIN_KEY_BYTES) {
            throw new IllegalArgumentException("cookie signing key must be at least " + MIN_KEY_BYTES + " bytes");
        }
        this.signingKey = signingKey.clone();
    }

    public String sign(String sessionId) {
        if (!isValidTokenComponent(sessionId)) {
            throw new IllegalArgumentException("invalid sessionId for cookie signing");
        }
        byte[] mac = computeMac(sessionId);
        return sessionId + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(mac);
    }

    public Optional<String> verifyAndExtract(String cookieValue) {
        if (cookieValue == null || cookieValue.isBlank()) {
            return Optional.empty();
        }
        int dot = cookieValue.indexOf('.');
        if (dot <= 0 || dot != cookieValue.lastIndexOf('.') || dot == cookieValue.length() - 1) {
            return Optional.empty();
        }
        String sessionId = cookieValue.substring(0, dot);
        String encodedMac = cookieValue.substring(dot + 1);
        if (!isValidTokenComponent(sessionId) || !isValidTokenComponent(encodedMac)) {
            return Optional.empty();
        }
        byte[] providedMac;
        try {
            providedMac = Base64.getUrlDecoder().decode(encodedMac);
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
        if (providedMac.length != MAC_BYTES) {
            return Optional.empty();
        }
        byte[] expectedMac = computeMac(sessionId);
        if (!MessageDigest.isEqual(expectedMac, providedMac)) {
            return Optional.empty();
        }
        return Optional.of(sessionId);
    }

    public String buildSetCookieHeader(String signedValue, boolean secure, int maxAgeSeconds) {
        if (signedValue == null || signedValue.isBlank() || hasUnsafeHeaderChars(signedValue)) {
            throw new IllegalArgumentException("invalid signed cookie value");
        }
        int safeMaxAge = Math.max(0, maxAgeSeconds);
        StringBuilder sb = new StringBuilder(128);
        sb.append(COOKIE_NAME).append('=').append(signedValue)
                .append("; Path=/map; HttpOnly; SameSite=Lax; Max-Age=").append(safeMaxAge);
        if (secure) {
            sb.append("; Secure");
        }
        return sb.toString();
    }

    public String buildClearCookieHeader(boolean secure) {
        return COOKIE_NAME + "=; Path=/map; HttpOnly; SameSite=Lax; Max-Age=0" + (secure ? "; Secure" : "");
    }

    public static Map<String, String> parseCookies(String cookieHeader) {
        if (cookieHeader == null || cookieHeader.isBlank()) {
            return Map.of();
        }
        Map<String, String> cookies = new LinkedHashMap<>();
        String[] parts = cookieHeader.split(";");
        for (String part : parts) {
            int eq = part.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String name = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();
            if (name.isEmpty()) {
                continue;
            }
            if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length() - 1);
            }
            cookies.putIfAbsent(name, value);
        }
        return Collections.unmodifiableMap(cookies);
    }

    private byte[] computeMac(String sessionId) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signingKey, "HmacSHA256"));
            mac.update(DOMAIN_PREFIX);
            mac.update(sessionId.getBytes(StandardCharsets.UTF_8));
            return mac.doFinal();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HmacSHA256 unavailable", ex);
        }
    }

    private static boolean isValidTokenComponent(String s) {
        if (s == null || s.length() < 16 || s.length() > 256) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasUnsafeHeaderChars(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F || c == ';' || c == ',') {
                return true;
            }
        }
        return false;
    }
}
