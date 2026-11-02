package dev.fugu.contracts.media;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Short-lived Paper-issued grant for the MediaGateway {@code /v1/token} endpoint.
 *
 * <p>Wire format matches MediaGateway {@code TokenService}: base64url(payload) + "." +
 * base64url(HMAC-SHA256(payload)). The audience is always {@link #AUDIENCE}.
 */
public final class MediaGrant {
    public static final String AUDIENCE = "media-grant";

    public record Claims(String subject, String jti, long exp) {}

    public record Parsed(Optional<String> error, Optional<Claims> claims) {
        static Parsed ok(Claims claims) {
            return new Parsed(Optional.empty(), Optional.of(claims));
        }

        static Parsed fail(String code) {
            return new Parsed(Optional.of(code), Optional.empty());
        }
    }

    private MediaGrant() {}

    public static String issue(
            String secret, String deploymentId, String subject, long ttlSeconds) {
        return issue(
                secret,
                deploymentId,
                subject,
                ttlSeconds,
                System.currentTimeMillis() / 1000L,
                UUID.randomUUID().toString());
    }

    static String issue(
            String secret,
            String deploymentId,
            String subject,
            long ttlSeconds,
            long nowEpochSec,
            String jti) {
        Objects.requireNonNull(secret, "secret");
        Objects.requireNonNull(deploymentId, "deploymentId");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(jti, "jti");
        String payload =
                "{\"sub\":\""
                        + escape(subject)
                        + "\",\"aud\":\""
                        + AUDIENCE
                        + "\",\"dep\":\""
                        + escape(deploymentId)
                        + "\",\"exp\":"
                        + (nowEpochSec + Math.max(1L, ttlSeconds))
                        + ",\"jti\":\""
                        + escape(jti)
                        + "\"}";
        String encoded = b64(payload.getBytes(StandardCharsets.UTF_8));
        return encoded + "." + b64(hmac(secret, encoded.getBytes(StandardCharsets.UTF_8)));
    }

    public static Parsed parse(
            String secret, String token, String expectedDeployment, long nowEpochSec) {
        if (secret == null || token == null || !token.contains(".")) {
            return Parsed.fail("malformed");
        }
        int dot = token.indexOf('.');
        String encoded = token.substring(0, dot);
        String signature = token.substring(dot + 1);
        byte[] actual;
        try {
            actual = Base64.getUrlDecoder().decode(signature);
        } catch (IllegalArgumentException ex) {
            return Parsed.fail("bad_sig_encoding");
        }
        if (!MessageDigest.isEqual(
                hmac(secret, encoded.getBytes(StandardCharsets.UTF_8)), actual)) {
            return Parsed.fail("bad_signature");
        }
        String json;
        try {
            json = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return Parsed.fail("malformed");
        }
        String aud = extractString(json, "aud");
        String dep = extractString(json, "dep");
        String sub = extractString(json, "sub");
        String jti = extractString(json, "jti");
        long exp = extractLong(json, "exp");
        if (!AUDIENCE.equals(aud)) {
            return Parsed.fail("bad_audience");
        }
        if (expectedDeployment != null && !expectedDeployment.equals(dep)) {
            return Parsed.fail("bad_deployment");
        }
        if (exp < nowEpochSec) {
            return Parsed.fail("expired");
        }
        if (sub == null || sub.isBlank() || jti == null || jti.isBlank()) {
            return Parsed.fail("missing_claims");
        }
        return Parsed.ok(new Claims(sub, jti, exp));
    }

    private static byte[] hmac(String secret, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(data);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String b64(byte[] raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    static String extractString(String json, String key) {
        String needle = "\"" + key + "\":\"";
        int i = json.indexOf(needle);
        if (i < 0) {
            return null;
        }
        int start = i + needle.length();
        int end = json.indexOf('"', start);
        if (end < 0) {
            return null;
        }
        return json.substring(start, end);
    }

    static long extractLong(String json, String key) {
        String needle = "\"" + key + "\":";
        int i = json.indexOf(needle);
        if (i < 0) {
            return -1L;
        }
        int start = i + needle.length();
        int end = start;
        while (end < json.length() && Character.isDigit(json.charAt(end))) {
            end++;
        }
        if (end == start) {
            return -1L;
        }
        try {
            return Long.parseLong(json.substring(start, end));
        } catch (NumberFormatException ex) {
            return -1L;
        }
    }
}
