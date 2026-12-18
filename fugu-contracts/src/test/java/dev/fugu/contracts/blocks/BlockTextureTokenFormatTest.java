package dev.fugu.contracts.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class BlockTextureTokenFormatTest {
    private static final String SECRET = "test-master-secret-do-not-use";
    private static final String DEPLOYMENT = "deploy-test-1";
    private static final String SUB = "123e4567-e89b-42d3-a456-426614174000";
    private static final String SHA = "a".repeat(64);
    private static final long NOW = 1_700_000_000L;

    /** Independent reference computation (does not call the class under test for signing). */
    private static String referenceToken(String payloadJson) throws Exception {
        Mac derive = Mac.getInstance("HmacSHA256");
        derive.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] key = derive.doFinal("fugu-block-texture-read-v1".getBytes(StandardCharsets.UTF_8));
        String payloadB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        String sig = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(mac.doFinal(payloadB64.getBytes(StandardCharsets.UTF_8)));
        return payloadB64 + "." + sig;
    }

    @Test
    void worldTokenIsByteIdenticalToReference() throws Exception {
        String payload = "{\"sub\":\"" + SUB + "\",\"aud\":\"block-texture-read\",\"dep\":\"" + DEPLOYMENT
                + "\",\"scope\":\"world\",\"draftId\":\"\",\"sha256\":\"" + SHA
                + "\",\"exp\":" + (NOW + 300) + ",\"jti\":\"jti-world-1\"}";
        String issued = BlockTextureTokenFormat.issueWorld(SECRET, DEPLOYMENT, SUB, SHA, NOW + 300, "jti-world-1");
        assertEquals(referenceToken(payload), issued);
    }

    @Test
    void draftTokenIsByteIdenticalToReference() throws Exception {
        String payload = "{\"sub\":\"" + SUB + "\",\"aud\":\"block-texture-read\",\"dep\":\"" + DEPLOYMENT
                + "\",\"scope\":\"draft\",\"draftId\":\"draft-abc-123\",\"sha256\":\"" + SHA
                + "\",\"exp\":" + (NOW + 60) + ",\"jti\":\"jti-draft-1\"}";
        String issued = BlockTextureTokenFormat.issueDraft(
                SECRET, DEPLOYMENT, SUB, "draft-abc-123", SHA, NOW + 60, "jti-draft-1");
        assertEquals(referenceToken(payload), issued);
    }

    @Test
    void verifyRoundTripsWorldAndDraft() {
        String world = BlockTextureTokenFormat.issueWorld(SECRET, DEPLOYMENT, SUB, SHA, NOW + 300, "j1");
        BlockTextureTokenFormat.Result wr =
                BlockTextureTokenFormat.verify(SECRET, world, DEPLOYMENT, "world", null, SHA, NOW);
        assertTrue(wr.ok());
        assertEquals(SUB, wr.claims().orElseThrow().subject());
        assertEquals("", wr.claims().orElseThrow().draftId());
        assertEquals(NOW + 300, wr.claims().orElseThrow().exp());

        String draft = BlockTextureTokenFormat.issueDraft(SECRET, DEPLOYMENT, SUB, "draft-xyz", SHA, NOW + 300, "j2");
        BlockTextureTokenFormat.Result dr = BlockTextureTokenFormat.verify(
                SECRET, draft, DEPLOYMENT, "draft", "draft-xyz", SHA, NOW);
        assertTrue(dr.ok());
        assertEquals("draft-xyz", dr.claims().orElseThrow().draftId());
    }

    @Test
    void expiryBoundaryMirrorsGatewayButPaperFreshnessIsStricter() {
        String atExpiry = BlockTextureTokenFormat.issueWorld(SECRET, DEPLOYMENT, SUB, SHA, NOW, "j-exp");
        // Gateway rule: exp == now still verifies.
        assertTrue(BlockTextureTokenFormat.verify(SECRET, atExpiry, DEPLOYMENT, "world", null, SHA, NOW).ok());
        // Paper freshness rule: now >= exp is stale.
        assertTrue(BlockWireSyncRules.isTokenExpired(NOW, NOW));
        String expired = BlockTextureTokenFormat.issueWorld(SECRET, DEPLOYMENT, SUB, SHA, NOW - 1, "j-exp2");
        assertEquals("expired",
                BlockTextureTokenFormat.verify(SECRET, expired, DEPLOYMENT, "world", null, SHA, NOW).error().orElseThrow());
    }

    @Test
    void tamperWrongSecretAndBindingMismatchesFail() {
        String token = BlockTextureTokenFormat.issueWorld(SECRET, DEPLOYMENT, SUB, SHA, NOW + 300, "j1");
        String tampered = (token.charAt(0) == 'A' ? 'B' : 'A') + token.substring(1);
        assertEquals("bad_signature",
                BlockTextureTokenFormat.verify(SECRET, tampered, DEPLOYMENT, "world", null, SHA, NOW).error().orElseThrow());
        assertEquals("bad_signature",
                BlockTextureTokenFormat.verify("other-secret", token, DEPLOYMENT, "world", null, SHA, NOW).error().orElseThrow());
        assertEquals("scope_mismatch",
                BlockTextureTokenFormat.verify(SECRET, token, DEPLOYMENT, "draft", "draft-xyz", SHA, NOW).error().orElseThrow());
        assertEquals("target_mismatch",
                BlockTextureTokenFormat.verify(SECRET, token, DEPLOYMENT, "world", null, "b".repeat(64), NOW).error().orElseThrow());
        assertEquals("bad_deployment",
                BlockTextureTokenFormat.verify(SECRET, token, "deploy-other", "world", null, SHA, NOW).error().orElseThrow());
        assertEquals("malformed",
                BlockTextureTokenFormat.verify(SECRET, "no-dot-here", DEPLOYMENT, "world", null, SHA, NOW).error().orElseThrow());
        assertFalse(BlockTextureTokenFormat.verify(SECRET, token, DEPLOYMENT, "world", null, SHA, NOW).error().isPresent());
    }

    @Test
    void unknownAndDuplicateClaimsAreRejected() {
        byte[] key = BlockTextureTokenFormat.deriveKey(SECRET);
        String unknownPayload = "{\"sub\":\"" + SUB + "\",\"aud\":\"block-texture-read\",\"dep\":\"" + DEPLOYMENT
                + "\",\"scope\":\"world\",\"draftId\":\"\",\"sha256\":\"" + SHA
                + "\",\"exp\":" + (NOW + 300) + ",\"jti\":\"j1\",\"extra\":\"x\"}";
        String unknown = BlockTextureTokenFormat.signRawPayload(key, unknownPayload);
        assertEquals("unknown_claim",
                BlockTextureTokenFormat.verify(SECRET, unknown, DEPLOYMENT, "world", null, SHA, NOW).error().orElseThrow());

        String dupPayload = "{\"sub\":\"" + SUB + "\",\"sub\":\"" + SUB + "\",\"aud\":\"block-texture-read\",\"dep\":\""
                + DEPLOYMENT + "\",\"scope\":\"world\",\"draftId\":\"\",\"sha256\":\"" + SHA
                + "\",\"exp\":" + (NOW + 300) + ",\"jti\":\"j1\"}";
        String dup = BlockTextureTokenFormat.signRawPayload(key, dupPayload);
        assertEquals("malformed_json",
                BlockTextureTokenFormat.verify(SECRET, dup, DEPLOYMENT, "world", null, SHA, NOW).error().orElseThrow());
    }

    @Test
    void issuanceValidationRejectsBadInputs() {
        assertThrows(IllegalArgumentException.class,
                () -> BlockTextureTokenFormat.issueWorld(SECRET, DEPLOYMENT, "not-a-uuid", SHA, NOW + 1, "j"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockTextureTokenFormat.issueWorld(SECRET, DEPLOYMENT, SUB, "A".repeat(64), NOW + 1, "j"));
        assertThrows(IllegalArgumentException.class,
                () -> BlockTextureTokenFormat.issueWorld(SECRET, DEPLOYMENT, SUB, SHA, NOW + 1, " "));
        assertThrows(IllegalArgumentException.class,
                () -> BlockTextureTokenFormat.issueDraft(SECRET, DEPLOYMENT, SUB, "Bad_Draft!", SHA, NOW + 1, "j"));
        assertThrows(IllegalArgumentException.class, () -> BlockTextureTokenFormat.deriveKey(""));
        assertThrows(IllegalArgumentException.class, () -> BlockTextureTokenFormat.deriveKey(null));
    }
}
