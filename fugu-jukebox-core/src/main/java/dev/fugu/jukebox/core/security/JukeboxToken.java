package dev.fugu.jukebox.core.security;

import dev.fugu.jukebox.core.protocol.StrictJson;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Key-separated short-lived HMAC-SHA256 read token for Jukebox audio and cover endpoints (JB-05).
 *
 * Key derivation: derivedKey = HmacSHA256(masterSecretUtf8, "fugu-jukebox-read-v1")
 * Wire format:    base64url(payloadJson) + "." + base64url(HmacSHA256(derivedKey, payloadB64Utf8))
 */
public final class JukeboxToken {
    public static final String KEY_DERIVATION_LABEL = "fugu-jukebox-read-v1";
    public static final String AUDIENCE = "jukebox-read";
    public static final String KIND_AUDIO = "audio";
    public static final String KIND_COVER = "cover";
    public static final long DEFAULT_TTL_SECONDS = 900L;

    private static final String HMAC_ALG = "HmacSHA256";
    private static final Pattern SHA256_HEX = Pattern.compile("^[a-f0-9]{64}$");
    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"
    );
    private static final Pattern BASE64URL_NO_PAD = Pattern.compile("^[A-Za-z0-9_-]+$");

    public record Claims(
            String sub,
            String aud,
            String dep,
            String hash,
            String kind,
            long exp,
            String jti
    ) {
    }

    public record VerificationResult(boolean valid, Claims claims, String error) {
        public static VerificationResult ok(Claims claims) {
            return new VerificationResult(true, claims, "");
        }

        public static VerificationResult fail(String error) {
            return new VerificationResult(false, null, error);
        }
    }

    private JukeboxToken() {
    }

    public static byte[] deriveReadKey(String masterSecret) {
        if (masterSecret == null || masterSecret.isEmpty()) {
            throw new IllegalArgumentException("masterSecret must not be null or empty");
        }
        return hmacSha256(
                masterSecret.getBytes(StandardCharsets.UTF_8),
                KEY_DERIVATION_LABEL.getBytes(StandardCharsets.UTF_8)
        );
    }

    public static String mint(
            String masterSecret,
            String subUuid,
            String dep,
            String hash64Hex,
            String kind,
            long expEpochSec
    ) {
        return mint(masterSecret, subUuid, dep, hash64Hex, kind, expEpochSec, UUID.randomUUID().toString());
    }

    public static String mint(
            String masterSecret,
            String subUuid,
            String dep,
            String hash64Hex,
            String kind,
            long expEpochSec,
            String jti
    ) {
        byte[] derivedKey = deriveReadKey(masterSecret);
        String canonicalSub = canonicalizeUuid(subUuid, "sub");
        if (dep == null || dep.isBlank()) {
            throw new IllegalArgumentException("dep must not be blank");
        }
        if (hash64Hex == null || !SHA256_HEX.matcher(hash64Hex).matches()) {
            throw new IllegalArgumentException("hash must be 64 lowercase hex characters");
        }
        if (!KIND_AUDIO.equals(kind) && !KIND_COVER.equals(kind)) {
            throw new IllegalArgumentException("kind must be 'audio' or 'cover': " + kind);
        }
        if (expEpochSec <= 0L) {
            throw new IllegalArgumentException("exp must be > 0");
        }
        String canonicalJti = canonicalizeUuid(jti, "jti");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sub", canonicalSub);
        payload.put("aud", AUDIENCE);
        payload.put("dep", dep);
        payload.put("hash", hash64Hex);
        payload.put("kind", kind);
        payload.put("exp", expEpochSec);
        payload.put("jti", canonicalJti);

        byte[] payloadJson = StrictJson.stringifyUtf8(payload);
        String payloadB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(payloadJson);
        byte[] sig = hmacSha256(derivedKey, payloadB64.getBytes(StandardCharsets.UTF_8));
        String sigB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(sig);
        return payloadB64 + "." + sigB64;
    }

    /**
     * Verifies a token against expected deployment, hash, kind, and current epoch seconds.
     */
    public static VerificationResult verify(
            String masterSecret,
            String token,
            String expectedDep,
            String expectedHash,
            String expectedKind,
            long nowEpochSec
    ) {
        return verifyForSubject(masterSecret, token, null, expectedDep, expectedHash, expectedKind, nowEpochSec);
    }

    /**
     * Verifies a token including optional strict subject UUID match (pass non-null expectedSub to bind subject).
     */
    public static VerificationResult verifyForSubject(
            String masterSecret,
            String token,
            String expectedSub,
            String expectedDep,
            String expectedHash,
            String expectedKind,
            long nowEpochSec
    ) {
        if (masterSecret == null || masterSecret.isEmpty()) {
            return VerificationResult.fail("missing_secret");
        }
        if (token == null || token.isEmpty() || token.length() > 4096) {
            return VerificationResult.fail("invalid_token_length");
        }
        int dot = token.indexOf('.');
        if (dot <= 0 || dot != token.lastIndexOf('.') || dot >= token.length() - 1) {
            return VerificationResult.fail("malformed_token_structure");
        }
        String payloadB64 = token.substring(0, dot);
        String sigB64 = token.substring(dot + 1);
        if (!BASE64URL_NO_PAD.matcher(payloadB64).matches() || !BASE64URL_NO_PAD.matcher(sigB64).matches()) {
            return VerificationResult.fail("invalid_base64url");
        }

        byte[] actualSig;
        byte[] payloadBytes;
        try {
            actualSig = Base64.getUrlDecoder().decode(sigB64);
            payloadBytes = Base64.getUrlDecoder().decode(payloadB64);
        } catch (IllegalArgumentException e) {
            return VerificationResult.fail("base64_decode_error");
        }
        if (actualSig.length != 32) {
            return VerificationResult.fail("invalid_signature_length");
        }

        byte[] derivedKey = deriveReadKey(masterSecret);
        byte[] expectedSig = hmacSha256(derivedKey, payloadB64.getBytes(StandardCharsets.UTF_8));
        if (!MessageDigest.isEqual(expectedSig, actualSig)) {
            return VerificationResult.fail("invalid_signature");
        }

        Map<String, Object> map;
        try {
            map = StrictJson.parseObjectUtf8(payloadBytes);
        } catch (IllegalArgumentException e) {
            return VerificationResult.fail("invalid_payload_json");
        }

        String sub;
        String aud;
        String dep;
        String hash;
        String kind;
        long exp;
        String jti;
        try {
            sub = StrictJson.requireString(map, "sub");
            aud = StrictJson.requireString(map, "aud");
            dep = StrictJson.requireString(map, "dep");
            hash = StrictJson.requireString(map, "hash");
            kind = StrictJson.requireString(map, "kind");
            exp = StrictJson.requireLong(map, "exp");
            jti = StrictJson.requireString(map, "jti");
        } catch (IllegalArgumentException e) {
            return VerificationResult.fail("missing_or_invalid_claim");
        }

        if (!CANONICAL_UUID.matcher(sub).matches()) {
            return VerificationResult.fail("invalid_sub");
        }
        if (expectedSub != null && !sub.equals(expectedSub)) {
            return VerificationResult.fail("sub_mismatch");
        }
        if (!AUDIENCE.equals(aud)) {
            return VerificationResult.fail("invalid_aud");
        }
        if (expectedDep == null || !dep.equals(expectedDep)) {
            return VerificationResult.fail("dep_mismatch");
        }
        if (!SHA256_HEX.matcher(hash).matches()) {
            return VerificationResult.fail("invalid_hash_format");
        }
        if (expectedHash == null || !hash.equals(expectedHash)) {
            return VerificationResult.fail("hash_mismatch");
        }
        if (!KIND_AUDIO.equals(kind) && !KIND_COVER.equals(kind)) {
            return VerificationResult.fail("invalid_kind");
        }
        if (expectedKind == null || !kind.equals(expectedKind)) {
            return VerificationResult.fail("kind_mismatch");
        }
        if (exp < nowEpochSec) {
            return VerificationResult.fail("token_expired");
        }
        if (!CANONICAL_UUID.matcher(jti).matches()) {
            return VerificationResult.fail("invalid_jti");
        }

        return VerificationResult.ok(new Claims(sub, aud, dep, hash, kind, exp, jti));
    }

    public static boolean isValidSha256Hex(String hash) {
        return hash != null && SHA256_HEX.matcher(hash).matches();
    }

    private static String canonicalizeUuid(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        try {
            return UUID.fromString(raw.trim()).toString().toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(field + " must be a valid UUID: " + raw, e);
        }
    }

    private static byte[] hmacSha256(byte[] key, byte[] message) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALG);
            mac.init(new SecretKeySpec(key, HMAC_ALG));
            return mac.doFinal(message);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }
}
