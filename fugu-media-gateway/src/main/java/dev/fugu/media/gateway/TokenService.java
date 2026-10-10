package dev.fugu.media.gateway;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Short-lived upload token: payload.b64url + "." + hmac.b64url */
public final class TokenService {
    private final byte[] secret;
    private final String deploymentId;
    private final long ttlSeconds;

    public TokenService(String secret, String deploymentId, long ttlSeconds) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.deploymentId = deploymentId;
        this.ttlSeconds = ttlSeconds;
    }

    public String issue(String subjectPlayerId, String audience) {
        long exp = Instant.now().getEpochSecond() + ttlSeconds;
        String jti = UUID.randomUUID().toString();
        String payload =
                "{\"sub\":\""
                        + escape(subjectPlayerId)
                        + "\",\"aud\":\""
                        + escape(audience)
                        + "\",\"dep\":\""
                        + escape(deploymentId)
                        + "\",\"exp\":"
                        + exp
                        + ",\"jti\":\""
                        + jti
                        + "\"}";
        String p = b64(payload.getBytes(StandardCharsets.UTF_8));
        String sig = b64(hmac(p.getBytes(StandardCharsets.UTF_8)));
        return p + "." + sig;
    }

    public record Claims(String subject, String jti, long exp) {}

    public Optional<String> validate(String token, String expectedAudience, String expectedDeployment) {
        return parse(token, expectedAudience, expectedDeployment).error();
    }

    public ParsedToken parse(String token, String expectedAudience, String expectedDeployment) {
        if (token == null || !token.contains(".")) {
            return ParsedToken.fail("malformed");
        }
        int dot = token.indexOf('.');
        String p = token.substring(0, dot);
        String sig = token.substring(dot + 1);
        byte[] expected = hmac(p.getBytes(StandardCharsets.UTF_8));
        byte[] actual;
        try {
            actual = unb64(sig);
        } catch (IllegalArgumentException ex) {
            return ParsedToken.fail("bad_sig_encoding");
        }
        if (!MessageDigest.isEqual(expected, actual)) {
            return ParsedToken.fail("bad_signature");
        }
        String json = new String(unb64(p), StandardCharsets.UTF_8);
        String aud = extractString(json, "aud");
        String dep = extractString(json, "dep");
        String sub = extractString(json, "sub");
        String jti = extractString(json, "jti");
        long exp = extractLong(json, "exp");
        if (aud == null || !aud.equals(expectedAudience)) {
            return ParsedToken.fail("bad_audience");
        }
        if (dep == null || !dep.equals(expectedDeployment)) {
            return ParsedToken.fail("bad_deployment");
        }
        if (exp < Instant.now().getEpochSecond()) {
            return ParsedToken.fail("expired");
        }
        if (sub == null || jti == null) {
            return ParsedToken.fail("missing_claims");
        }
        return ParsedToken.ok(new Claims(sub, jti, exp));
    }

    public record ParsedToken(Optional<String> error, Optional<Claims> claims) {
        static ParsedToken ok(Claims claims) {
            return new ParsedToken(Optional.empty(), Optional.of(claims));
        }

        static ParsedToken fail(String code) {
            return new ParsedToken(Optional.of(code), Optional.empty());
        }
    }

    private byte[] hmac(byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String b64(byte[] raw) {
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    private static byte[] unb64(String s) {
        return java.util.Base64.getUrlDecoder().decode(s);
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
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
            return -1;
        }
        int start = i + needle.length();
        int end = start;
        while (end < json.length() && Character.isDigit(json.charAt(end))) {
            end++;
        }
        if (end == start) {
            return -1;
        }
        return Long.parseLong(json.substring(start, end));
    }

    /** Test helper: fingerprint without leaking secret. */
    public String secretFingerprint() {
        return HexFormat.of().formatHex(hmac("fingerprint".getBytes(StandardCharsets.UTF_8))).substring(0, 8)
                .toUpperCase(Locale.ROOT);
    }
}
