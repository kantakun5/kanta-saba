package dev.fugu.media.gateway;

import dev.fugu.contracts.blocks.CustomBlockContract;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Short-lived HMAC-SHA256 read token for Block Studio textures ({@code /v1/blocks/textures/*}).
 *
 * <p>Key separation from Jukebox / MediaGrant tokens via
 * {@code HmacSHA256(masterSecretUtf8, "fugu-block-texture-read-v1")} and a distinct audience
 * ({@code block-texture-read}). Wire format mirrors {@code JukeboxReadToken}:
 * {@code base64url(payloadJson) + "." + base64url(HmacSHA256(derivedKey, payloadB64Utf8))}.
 *
 * <p><b>Wave 2 authority note:</b> {@link #issueWorld} / {@link #issueDraft} in this class are
 * Wave-1 test issuers only. From Wave 2 the Paper plugin ({@code fugu-blocks}) is the sole
 * authoritative issuer and must emit exactly this format (same derivation label, audience,
 * claim names and strict flat-JSON rules) so the gateway verification here is unchanged.
 */
public final class BlockTextureReadToken {
    public static final String AUDIENCE = "block-texture-read";
    public static final String KEY_DERIVATION_LABEL = "fugu-block-texture-read-v1";
    public static final String SCOPE_WORLD = "world";
    public static final String SCOPE_DRAFT = "draft";
    public static final long DEFAULT_TTL_SECONDS = 300L;
    private static final int MAX_TOKEN_LENGTH = 4096;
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

    private BlockTextureReadToken() {}

    /** Derives the dedicated block-texture read signing key from the shared gateway master secret. */
    public static byte[] deriveKey(String masterSecret) {
        if (masterSecret == null || masterSecret.isEmpty()) {
            throw new IllegalArgumentException("masterSecret must not be empty");
        }
        return hmac(
                masterSecret.getBytes(StandardCharsets.UTF_8),
                KEY_DERIVATION_LABEL.getBytes(StandardCharsets.UTF_8));
    }

    /** Wave-1 test issuer for a world-scope token (Wave 2: Paper issues authoritatively). */
    public static String issueWorld(
            String masterSecret, String deploymentId, String subjectUuid, String sha256, long expEpochSec) {
        return issueWorld(
                masterSecret, deploymentId, subjectUuid, sha256, expEpochSec, UUID.randomUUID().toString());
    }

    public static String issueWorld(
            String masterSecret,
            String deploymentId,
            String subjectUuid,
            String sha256,
            long expEpochSec,
            String jti) {
        return issueWorldWithDerivedKey(
                deriveKey(masterSecret), deploymentId, subjectUuid, sha256, expEpochSec, jti);
    }

    public static String issueWorldWithDerivedKey(
            byte[] derivedKey,
            String deploymentId,
            String subjectUuid,
            String sha256,
            long expEpochSec,
            String jti) {
        return issueInternal(derivedKey, deploymentId, subjectUuid, SCOPE_WORLD, "", sha256, expEpochSec, jti);
    }

    /** Wave-1 test issuer for a draft-scope token (Wave 2: Paper issues authoritatively). */
    public static String issueDraft(
            String masterSecret,
            String deploymentId,
            String subjectUuid,
            String draftId,
            String sha256,
            long expEpochSec) {
        return issueDraft(
                masterSecret,
                deploymentId,
                subjectUuid,
                draftId,
                sha256,
                expEpochSec,
                UUID.randomUUID().toString());
    }

    public static String issueDraft(
            String masterSecret,
            String deploymentId,
            String subjectUuid,
            String draftId,
            String sha256,
            long expEpochSec,
            String jti) {
        return issueDraftWithDerivedKey(
                deriveKey(masterSecret), deploymentId, subjectUuid, draftId, sha256, expEpochSec, jti);
    }

    public static String issueDraftWithDerivedKey(
            byte[] derivedKey,
            String deploymentId,
            String subjectUuid,
            String draftId,
            String sha256,
            long expEpochSec,
            String jti) {
        if (!isValidDraftId(draftId)) {
            throw new IllegalArgumentException("draftId must match [a-z0-9_-]{3,64}");
        }
        return issueInternal(
                derivedKey, deploymentId, subjectUuid, SCOPE_DRAFT, draftId, sha256, expEpochSec, jti);
    }

    private static String issueInternal(
            byte[] derivedKey,
            String deploymentId,
            String subjectUuid,
            String scope,
            String draftId,
            String sha256,
            long expEpochSec,
            String jti) {
        Objects.requireNonNull(derivedKey, "derivedKey");
        if (deploymentId == null || deploymentId.isBlank()) {
            throw new IllegalArgumentException("deploymentId must not be blank");
        }
        String canonicalSub = canonicalUuid(subjectUuid);
        if (canonicalSub == null) {
            throw new IllegalArgumentException("subjectUuid must be a canonical UUID");
        }
        if (!isValidSha256(sha256)) {
            throw new IllegalArgumentException("sha256 must be 64 lowercase hex chars");
        }
        if (jti == null || jti.isBlank() || jti.length() > 64) {
            throw new IllegalArgumentException("jti must be non-blank and <= 64 chars");
        }
        String payload =
                "{\"sub\":\""
                        + escape(canonicalSub)
                        + "\",\"aud\":\""
                        + AUDIENCE
                        + "\",\"dep\":\""
                        + escape(deploymentId)
                        + "\",\"scope\":\""
                        + scope
                        + "\",\"draftId\":\""
                        + escape(draftId)
                        + "\",\"sha256\":\""
                        + sha256
                        + "\",\"exp\":"
                        + expEpochSec
                        + ",\"jti\":\""
                        + escape(jti)
                        + "\"}";
        return signRawPayload(derivedKey, payload);
    }

    static String signRawPayload(byte[] key, String payloadJson) {
        String encoded = b64(payloadJson.getBytes(StandardCharsets.UTF_8));
        String sig = b64(hmac(key, encoded.getBytes(StandardCharsets.UTF_8)));
        return encoded + "." + sig;
    }

    public static Result verify(
            String masterSecret,
            String token,
            String expectedDeployment,
            String expectedScope,
            String expectedDraftId,
            String expectedSha256,
            long nowEpochSec) {
        if (masterSecret == null || masterSecret.isEmpty()) {
            return Result.fail("bad_secret");
        }
        return verify(
                deriveKey(masterSecret),
                token,
                expectedDeployment,
                expectedScope,
                expectedDraftId,
                expectedSha256,
                nowEpochSec);
    }

    /**
     * Verifies signature (constant-time), audience, deployment, scope/target binding and expiry.
     * Error codes: {@code scope_mismatch} / {@code target_mismatch} signal a 403-class binding
     * failure; {@code expired} and signature/format failures signal 401-class authentication
     * failures. Callers must run this before any existence, metadata, cache or 304 lookup.
     */
    public static Result verify(
            byte[] derivedKey,
            String token,
            String expectedDeployment,
            String expectedScope,
            String expectedDraftId,
            String expectedSha256,
            long nowEpochSec) {
        if (derivedKey == null || derivedKey.length == 0) {
            return Result.fail("bad_secret");
        }
        if (expectedDeployment == null
                || expectedDeployment.isBlank()
                || !isValidScope(expectedScope)
                || !isValidSha256(expectedSha256)) {
            return Result.fail("invalid_expected");
        }
        if (SCOPE_DRAFT.equals(expectedScope) && !isValidDraftId(expectedDraftId)) {
            return Result.fail("invalid_expected");
        }
        if (SCOPE_WORLD.equals(expectedScope)
                && expectedDraftId != null
                && !expectedDraftId.isEmpty()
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
            CharBuffer chars =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(payloadBytes));
            json = chars.toString();
        } catch (CharacterCodingException ex) {
            return Result.fail("bad_utf8");
        }
        Map<String, Object> fields = parseFlatObject(json);
        if (fields == null) {
            return Result.fail("malformed_json");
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
        // Expiry/jti are evaluated before scope/target binding so an expired token always
        // surfaces as 401 (expired), even when presented for a mismatched resource (403).
        Long exp = longField(fields, "exp");
        if (exp == null) {
            return Result.fail("missing_claims");
        }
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
        if (!isValidSha256(sha256) || !expectedSha256.equals(sha256)) {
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
            // World scope: draftId must be empty or absent.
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

    public static boolean isValidSha256(String value) {
        return CustomBlockContract.isValidSha256(value);
    }

    /** Draft id: {@code [a-z0-9_-]{3,64}}. */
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

    /** Returns canonical lowercase 36-char UUID string, or null if not strictly canonical. */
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
            boolean ok =
                    (c >= 'A' && c <= 'Z')
                            || (c >= 'a' && c <= 'z')
                            || (c >= '0' && c <= '9')
                            || c == '-'
                            || c == '_';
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

    /**
     * Strict parser for a flat JSON object containing string or integer scalar fields.
     * Rejects duplicate keys, nested structures, floats, invalid escapes, and trailing tokens.
     */
    private static Map<String, Object> parseFlatObject(String json) {
        if (json == null || json.length() > MAX_TOKEN_LENGTH) {
            return null;
        }
        int[] idx = {0};
        skipWs(json, idx);
        if (idx[0] >= json.length() || json.charAt(idx[0]) != '{') {
            return null;
        }
        idx[0]++;
        Map<String, Object> result = new HashMap<>();
        skipWs(json, idx);
        if (idx[0] < json.length() && json.charAt(idx[0]) == '}') {
            idx[0]++;
            skipWs(json, idx);
            return idx[0] == json.length() ? result : null;
        }
        while (true) {
            skipWs(json, idx);
            String key = readJsonString(json, idx);
            if (key == null || result.containsKey(key)) {
                return null;
            }
            skipWs(json, idx);
            if (idx[0] >= json.length() || json.charAt(idx[0]) != ':') {
                return null;
            }
            idx[0]++;
            skipWs(json, idx);
            if (idx[0] >= json.length()) {
                return null;
            }
            char c = json.charAt(idx[0]);
            Object value;
            if (c == '"') {
                value = readJsonString(json, idx);
            } else if (c == '-' || (c >= '0' && c <= '9')) {
                value = readJsonLong(json, idx);
            } else {
                return null;
            }
            if (value == null) {
                return null;
            }
            result.put(key, value);
            skipWs(json, idx);
            if (idx[0] >= json.length()) {
                return null;
            }
            char sep = json.charAt(idx[0]);
            if (sep == ',') {
                idx[0]++;
                continue;
            }
            if (sep == '}') {
                idx[0]++;
                skipWs(json, idx);
                return idx[0] == json.length() ? result : null;
            }
            return null;
        }
    }

    private static void skipWs(String s, int[] idx) {
        while (idx[0] < s.length()) {
            char c = s.charAt(idx[0]);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                idx[0]++;
            } else {
                break;
            }
        }
    }

    private static String readJsonString(String s, int[] idx) {
        if (idx[0] >= s.length() || s.charAt(idx[0]) != '"') {
            return null;
        }
        idx[0]++;
        StringBuilder sb = new StringBuilder();
        while (idx[0] < s.length()) {
            char c = s.charAt(idx[0]++);
            if (c == '"') {
                return sb.toString();
            }
            if (c < 0x20) {
                return null;
            }
            if (c == '\\') {
                if (idx[0] >= s.length()) {
                    return null;
                }
                char esc = s.charAt(idx[0]++);
                switch (esc) {
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    case '/' -> sb.append('/');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (idx[0] + 4 > s.length()) {
                            return null;
                        }
                        String hex = s.substring(idx[0], idx[0] + 4);
                        idx[0] += 4;
                        // Strict ASCII hex only: Integer.parseInt would also accept a leading
                        // '+' or '-' sign (e.g. +001 / -001), which JSON forbids here.
                        for (int i = 0; i < 4; i++) {
                            char h = hex.charAt(i);
                            boolean hexDigit =
                                    (h >= '0' && h <= '9')
                                            || (h >= 'a' && h <= 'f')
                                            || (h >= 'A' && h <= 'F');
                            if (!hexDigit) {
                                return null;
                            }
                        }
                        try {
                            sb.append((char) Integer.parseInt(hex, 16));
                        } catch (NumberFormatException ex) {
                            return null;
                        }
                    }
                    default -> {
                        return null;
                    }
                }
            } else {
                sb.append(c);
            }
        }
        return null;
    }

    private static Long readJsonLong(String s, int[] idx) {
        int start = idx[0];
        if (s.charAt(idx[0]) == '-') {
            idx[0]++;
            if (idx[0] >= s.length()) {
                return null;
            }
        }
        int digitsStart = idx[0];
        if (s.charAt(idx[0]) == '0') {
            idx[0]++;
            if (idx[0] < s.length() && Character.isDigit(s.charAt(idx[0]))) {
                return null;
            }
        } else if (s.charAt(idx[0]) >= '1' && s.charAt(idx[0]) <= '9') {
            while (idx[0] < s.length() && s.charAt(idx[0]) >= '0' && s.charAt(idx[0]) <= '9') {
                idx[0]++;
            }
        } else {
            return null;
        }
        if (idx[0] == digitsStart) {
            return null;
        }
        if (idx[0] < s.length()) {
            char next = s.charAt(idx[0]);
            if (next == '.' || next == 'e' || next == 'E') {
                return null;
            }
        }
        try {
            return Long.parseLong(s.substring(start, idx[0]));
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
