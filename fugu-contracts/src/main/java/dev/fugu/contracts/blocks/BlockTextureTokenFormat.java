package dev.fugu.contracts.blocks;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Shared Paper-authoritative block-texture read-token format (B-233b design 5.3).
 *
 * <p>Byte-compatible with the existing Gateway verifier
 * ({@code dev.fugu.media.gateway.BlockTextureReadToken}, unchanged): key derivation
 * {@code HMAC-SHA256(masterSecretUtf8, "fugu-block-texture-read-v1")}, claim order
 * {@code sub, aud, dep, scope, draftId, sha256, exp, jti}, and
 * {@code base64url(payloadJson) + "." + base64url(HmacSHA256(derivedKey, payloadB64Utf8))}
 * without padding. From Wave 2 the Paper plugin is the sole authoritative issuer and
 * must emit exactly this format; the Gateway verification path stays unmodified.
 *
 * <p>Expiry boundary note: {@link #verify} intentionally mirrors the Gateway rule
 * ({@code exp < now} is expired, so {@code exp == now} still verifies) so Paper-side
 * verification agrees byte-for-byte with Gateway acceptance. Paper-side freshness
 * checks for <em>issuance</em> remain governed by {@link BlockWireSyncRules#isTokenExpired}
 * ({@code now >= exp}); the one-second difference is recorded separately (design 6.5).
 */
public final class BlockTextureTokenFormat {
    public static final String AUDIENCE = "block-texture-read";
    public static final String KEY_DERIVATION_LABEL = "fugu-block-texture-read-v1";
    public static final String SCOPE_WORLD = "world";
    public static final String SCOPE_DRAFT = "draft";
    public static final long DEFAULT_TTL_SECONDS = 300L;
    /** Gateway-side hard token length cap (chars). The {@code token_grant} wire cap is stricter (design 2.3). */
    public static final int MAX_TOKEN_LENGTH = 4096;
    /** {@code FBM1 token_grant} per-token cap in UTF-8 bytes (design 2.3). */
    public static final int MAX_TOKEN_GRANT_TOKEN_BYTES = 640;
    public static final List<String> CLAIM_ORDER =
            List.of("sub", "aud", "dep", "scope", "draftId", "sha256", "exp", "jti");

    private static final int HMAC_BYTES = 32;
    private static final Set<String> ALLOWED_KEYS =
            Set.of("sub", "aud", "dep", "scope", "draftId", "sha256", "exp", "jti");

    public record Claims(
            String subject,
            String audience,
            String deployment,
            String scope,
            String draftId,
            String sha256,
            long exp,
            String jti) {}

    public record Result(Optional<String> error, Optional<Claims> claims) {
        public boolean ok() {
            return error.isEmpty() && claims.isPresent();
        }

        static Result ok(Claims claims) {
            return new Result(Optional.empty(), Optional.of(claims));
        }

        static Result fail(String code) {
            return new Result(Optional.of(code), Optional.empty());
        }
    }

    private BlockTextureTokenFormat() {}

    /** Derives the dedicated block-texture read signing key from the shared master secret. */
    public static byte[] deriveKey(String masterSecret) {
        if (masterSecret == null || masterSecret.isEmpty()) {
            throw new IllegalArgumentException("masterSecret must not be empty");
        }
        return hmac(masterSecret.getBytes(StandardCharsets.UTF_8),
                KEY_DERIVATION_LABEL.getBytes(StandardCharsets.UTF_8));
    }

    public static String issueWorld(
            String masterSecret, String deploymentId, String subjectUuid, String sha256, long expEpochSec) {
        return issueWorld(masterSecret, deploymentId, subjectUuid, sha256, expEpochSec,
                UUID.randomUUID().toString());
    }

    public static String issueWorld(
            String masterSecret, String deploymentId, String subjectUuid, String sha256,
            long expEpochSec, String jti) {
        return issueWorldWithDerivedKey(deriveKey(masterSecret), deploymentId, subjectUuid, sha256, expEpochSec, jti);
    }

    public static String issueWorldWithDerivedKey(
            byte[] derivedKey, String deploymentId, String subjectUuid, String sha256,
            long expEpochSec, String jti) {
        return issueInternal(derivedKey, deploymentId, subjectUuid, SCOPE_WORLD, "", sha256, expEpochSec, jti);
    }

    public static String issueDraft(
            String masterSecret, String deploymentId, String subjectUuid, String draftId,
            String sha256, long expEpochSec) {
        return issueDraft(masterSecret, deploymentId, subjectUuid, draftId, sha256, expEpochSec,
                UUID.randomUUID().toString());
    }

    public static String issueDraft(
            String masterSecret, String deploymentId, String subjectUuid, String draftId,
            String sha256, long expEpochSec, String jti) {
        return issueDraftWithDerivedKey(deriveKey(masterSecret), deploymentId, subjectUuid, draftId, sha256, expEpochSec, jti);
    }

    public static String issueDraftWithDerivedKey(
            byte[] derivedKey, String deploymentId, String subjectUuid, String draftId,
            String sha256, long expEpochSec, String jti) {
        if (!isValidDraftId(draftId)) {
            throw new IllegalArgumentException("draftId must match [a-z0-9_-]{3,64}");
        }
        return issueInternal(derivedKey, deploymentId, subjectUuid, SCOPE_DRAFT, draftId, sha256, expEpochSec, jti);
    }

    private static String issueInternal(
            byte[] derivedKey, String deploymentId, String subjectUuid, String scope, String draftId,
            String sha256, long expEpochSec, String jti) {
        if (derivedKey == null || derivedKey.length == 0) {
            throw new IllegalArgumentException("derivedKey must not be empty");
        }
        if (deploymentId == null || deploymentId.isBlank()) {
            throw new IllegalArgumentException("deploymentId must not be blank");
        }
        String canonicalSub = canonicalUuid(subjectUuid);
        if (canonicalSub == null) {
            throw new IllegalArgumentException("subjectUuid must be a canonical UUID");
        }
        if (!CustomBlockContract.isValidSha256(sha256)) {
            throw new IllegalArgumentException("sha256 must be 64 lowercase hex chars");
        }
        if (jti == null || jti.isBlank() || jti.length() > 64) {
            throw new IllegalArgumentException("jti must be non-blank and <= 64 chars");
        }
        // Claim order is contractual (CLAIM_ORDER); do not reorder.
        String payload = "{\"sub\":\"" + escape(canonicalSub)
                + "\",\"aud\":\"" + AUDIENCE
                + "\",\"dep\":\"" + escape(deploymentId)
                + "\",\"scope\":\"" + scope
                + "\",\"draftId\":\"" + escape(draftId)
                + "\",\"sha256\":\"" + sha256
                + "\",\"exp\":" + expEpochSec
                + ",\"jti\":\"" + escape(jti)
                + "\"}";
        return signRawPayload(derivedKey, payload);
    }

    /** Signs an already-built payload JSON exactly as the Gateway verifier expects. */
    public static String signRawPayload(byte[] derivedKey, String payloadJson) {
        if (derivedKey == null || derivedKey.length == 0) {
            throw new IllegalArgumentException("derivedKey must not be empty");
        }
        if (payloadJson == null) {
            throw new IllegalArgumentException("payloadJson must not be null");
        }
        String encoded = b64(payloadJson.getBytes(StandardCharsets.UTF_8));
        String sig = b64(hmac(derivedKey, encoded.getBytes(StandardCharsets.UTF_8)));
        return encoded + "." + sig;
    }

    public static Result verify(
            String masterSecret, String token, String expectedDeployment, String expectedScope,
            String expectedDraftId, String expectedSha256, long nowEpochSec) {
        if (masterSecret == null || masterSecret.isEmpty()) {
            return Result.fail("bad_secret");
        }
        return verify(deriveKey(masterSecret), token, expectedDeployment, expectedScope,
                expectedDraftId, expectedSha256, nowEpochSec);
    }

    /**
     * Gateway-compatible verification (constant-time signature check, audience/deployment/
     * scope/target binding, Gateway expiry rule {@code exp < now}). Error codes mirror the
     * Gateway verifier: {@code scope_mismatch}/{@code target_mismatch} are 403-class,
     * {@code expired} and signature/format failures are 401-class.
     */
    public static Result verify(
            byte[] derivedKey, String token, String expectedDeployment, String expectedScope,
            String expectedDraftId, String expectedSha256, long nowEpochSec) {
        if (derivedKey == null || derivedKey.length == 0) {
            return Result.fail("bad_secret");
        }
        if (expectedDeployment == null || expectedDeployment.isBlank()
                || !isValidScope(expectedScope)
                || !CustomBlockContract.isValidSha256(expectedSha256)) {
            return Result.fail("invalid_expected");
        }
        if (SCOPE_DRAFT.equals(expectedScope) && !isValidDraftId(expectedDraftId)) {
            return Result.fail("invalid_expected");
        }
        if (SCOPE_WORLD.equals(expectedScope) && expectedDraftId != null && !expectedDraftId.isEmpty()
                && !isValidDraftId(expectedDraftId)) {
            return Result.fail("invalid_expected");
        }
        if (token == null || token.isEmpty() || token.length() > MAX_TOKEN_LENGTH) {
            return Result.fail("malformed");
        }
        int dot = token.indexOf('.');
        if (dot <= 0 || dot == token.length() - 1 || token.indexOf('.', dot + 1) >= 0) {
            return Result.fail("malformed");
        }
        String payloadB64 = token.substring(0, dot);
        String sigB64 = token.substring(dot + 1);
        if (!isBase64UrlUnpadded(payloadB64) || !isBase64UrlUnpadded(sigB64)) {
            return Result.fail("bad_encoding");
        }
        byte[] actualSig;
        try {
            actualSig = Base64.getUrlDecoder().decode(sigB64);
        } catch (IllegalArgumentException ex) {
            return Result.fail("bad_sig_encoding");
        }
        byte[] expectedSig = hmac(derivedKey, payloadB64.getBytes(StandardCharsets.UTF_8));
        if (actualSig.length != HMAC_BYTES || !MessageDigest.isEqual(expectedSig, actualSig)) {
            return Result.fail("bad_signature");
        }
        byte[] payloadBytes;
        try {
            payloadBytes = Base64.getUrlDecoder().decode(payloadB64);
        } catch (IllegalArgumentException ex) {
            return Result.fail("malformed");
        }
        String json;
        try {
            json = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(payloadBytes)).toString();
        } catch (java.nio.charset.CharacterCodingException ex) {
            return Result.fail("bad_utf8");
        }
        Map<String, Object> fields;
        try {
            Object parsed = BlockWireProtocol.parseStrictJson(json);
            if (!(parsed instanceof Map<?, ?> map)) {
                return Result.fail("malformed_json");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> cast = (Map<String, Object>) map;
            fields = cast;
        } catch (RuntimeException ex) {
            return Result.fail("malformed_json");
        }
        for (Object value : fields.values()) {
            if (!(value instanceof String) && !(value instanceof Long)) {
                return Result.fail("malformed_json");
            }
        }
        for (String key : fields.keySet()) {
            if (!ALLOWED_KEYS.contains(key)) {
                return Result.fail("unknown_claim");
            }
        }
        String aud = stringField(fields, "aud");
        if (!AUDIENCE.equals(aud)) {
            return Result.fail("bad_audience");
        }
        String dep = stringField(fields, "dep");
        if (!expectedDeployment.equals(dep)) {
            return Result.fail("bad_deployment");
        }
        String sub = stringField(fields, "sub");
        String canonicalSub = canonicalUuid(sub);
        if (canonicalSub == null) {
            return Result.fail("bad_sub");
        }
        String scope = stringField(fields, "scope");
        if (!isValidScope(scope)) {
            return Result.fail("bad_scope");
        }
        Long exp = longField(fields, "exp");
        if (exp == null) {
            return Result.fail("missing_claims");
        }
        // Gateway expiry rule (see class Javadoc): exp == now still verifies here.
        if (exp < nowEpochSec) {
            return Result.fail("expired");
        }
        String jti = stringField(fields, "jti");
        if (jti == null || jti.isBlank() || jti.length() > 64) {
            return Result.fail("missing_claims");
        }
        if (!expectedScope.equals(scope)) {
            return Result.fail("scope_mismatch");
        }
        String sha256 = stringField(fields, "sha256");
        if (!CustomBlockContract.isValidSha256(sha256) || !expectedSha256.equals(sha256)) {
            return Result.fail("target_mismatch");
        }
        String draftId = stringField(fields, "draftId");
        if (SCOPE_DRAFT.equals(scope)) {
            if (!isValidDraftId(draftId)) {
                return Result.fail("bad_draft");
            }
            if (!expectedDraftId.equals(draftId)) {
                return Result.fail("target_mismatch");
            }
        } else {
            if (draftId != null && !draftId.isEmpty()) {
                return Result.fail("target_mismatch");
            }
            draftId = "";
        }
        return Result.ok(new Claims(canonicalSub, aud, dep, scope, draftId, sha256, exp, jti));
    }

    public static boolean isValidScope(String scope) {
        return SCOPE_WORLD.equals(scope) || SCOPE_DRAFT.equals(scope);
    }

    /** Draft id: {@code [a-z0-9_-]{3,64}} (identical to the Gateway rule). */
    public static boolean isValidDraftId(String value) {
        if (value == null || value.length() < 3 || value.length() > 64) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** Canonical lowercase 36-char UUID string, or null if not strictly canonical. */
    public static String canonicalUuid(String value) {
        if (value == null || value.length() != 36) {
            return null;
        }
        try {
            String canonical = UUID.fromString(value).toString();
            return canonical.equals(value) ? canonical : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static boolean isBase64UrlUnpadded(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static String stringField(Map<String, Object> map, String key) {
        Object v = map.get(key);
        return v instanceof String s ? s : null;
    }

    private static Long longField(Map<String, Object> map, String key) {
        Object v = map.get(key);
        return v instanceof Long l ? l : null;
    }

    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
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
}
