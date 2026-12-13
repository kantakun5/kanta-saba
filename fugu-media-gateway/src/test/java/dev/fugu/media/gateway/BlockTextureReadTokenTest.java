package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.media.MediaGrant;
import org.junit.jupiter.api.Test;

class BlockTextureReadTokenTest {
    private static final String SECRET = "test-block-master-secret-0123456789abcdef";
    private static final String DEPLOYMENT = "deploy-block-test";
    private static final String SUB_1 = "11111111-2222-3333-4444-555555555555";
    private static final String SUB_2 = "66666666-7777-8888-9999-aaaaaaaaaaaa";
    private static final String SHA_A =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String SHA_B =
            "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210";
    private static final long NOW = 1_700_000_000L;

    @Test
    void issueWorldVerifiesWithWorldScope() {
        String token =
                BlockTextureReadToken.issueWorld(SECRET, DEPLOYMENT, SUB_1, SHA_A, NOW + 300);
        BlockTextureReadToken.Result result =
                BlockTextureReadToken.verify(
                        SECRET, token, DEPLOYMENT, BlockTextureReadToken.SCOPE_WORLD, null, SHA_A, NOW);
        assertTrue(result.ok());
        var claims = result.claims().orElseThrow();
        assertEquals(SUB_1, claims.subject());
        assertEquals(BlockTextureReadToken.AUDIENCE, claims.audience());
        assertEquals(DEPLOYMENT, claims.deployment());
        assertEquals(BlockTextureReadToken.SCOPE_WORLD, claims.scope());
        assertEquals("", claims.draftId());
        assertEquals(SHA_A, claims.sha256());
    }

    @Test
    void issueDraftVerifiesWithDraftScope() {
        String token =
                BlockTextureReadToken.issueDraft(
                        SECRET, DEPLOYMENT, SUB_1, "draft-001", SHA_A, NOW + 300);
        BlockTextureReadToken.Result result =
                BlockTextureReadToken.verify(
                        SECRET,
                        token,
                        DEPLOYMENT,
                        BlockTextureReadToken.SCOPE_DRAFT,
                        "draft-001",
                        SHA_A,
                        NOW);
        assertTrue(result.ok());
        assertEquals("draft-001", result.claims().orElseThrow().draftId());
    }

    @Test
    void scopeMismatchIsRejectedBothWays() {
        String worldToken =
                BlockTextureReadToken.issueWorld(SECRET, DEPLOYMENT, SUB_1, SHA_A, NOW + 300);
        assertEquals(
                "scope_mismatch",
                BlockTextureReadToken.verify(
                                SECRET,
                                worldToken,
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_DRAFT,
                                "draft-001",
                                SHA_A,
                                NOW)
                        .error()
                        .orElse(""));

        String draftToken =
                BlockTextureReadToken.issueDraft(
                        SECRET, DEPLOYMENT, SUB_1, "draft-001", SHA_A, NOW + 300);
        assertEquals(
                "scope_mismatch",
                BlockTextureReadToken.verify(
                                SECRET,
                                draftToken,
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_WORLD,
                                null,
                                SHA_A,
                                NOW)
                        .error()
                        .orElse(""));
    }

    @Test
    void targetMismatchIsRejected() {
        String draftToken =
                BlockTextureReadToken.issueDraft(
                        SECRET, DEPLOYMENT, SUB_1, "draft-001", SHA_A, NOW + 300);
        assertEquals(
                "target_mismatch",
                BlockTextureReadToken.verify(
                                SECRET,
                                draftToken,
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_DRAFT,
                                "draft-002",
                                SHA_A,
                                NOW)
                        .error()
                        .orElse(""));
        assertEquals(
                "target_mismatch",
                BlockTextureReadToken.verify(
                                SECRET,
                                draftToken,
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_DRAFT,
                                "draft-001",
                                SHA_B,
                                NOW)
                        .error()
                        .orElse(""));
    }

    @Test
    void jukeboxAndMediaGrantTokensAreRejectedByKeySeparation() {
        String jukeboxToken =
                JukeboxReadToken.issue(
                        SECRET, DEPLOYMENT, SUB_1, SHA_A, JukeboxReadToken.KIND_COVER, NOW + 300);
        assertFalse(
                BlockTextureReadToken.verify(
                                SECRET,
                                jukeboxToken,
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_WORLD,
                                null,
                                SHA_A,
                                NOW)
                        .ok());

        String grantToken = MediaGrant.issue(SECRET, DEPLOYMENT, SUB_1, 300);
        assertFalse(
                BlockTextureReadToken.verify(
                                SECRET,
                                grantToken,
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_WORLD,
                                null,
                                SHA_A,
                                NOW)
                        .ok());

        // And the reverse direction: a block token must not verify as a Jukebox token.
        String blockToken =
                BlockTextureReadToken.issueWorld(SECRET, DEPLOYMENT, SUB_1, SHA_A, NOW + 300);
        assertFalse(
                JukeboxReadToken.verify(
                                SECRET,
                                blockToken,
                                DEPLOYMENT,
                                SHA_A,
                                JukeboxReadToken.KIND_COVER,
                                NOW)
                        .ok());
    }

    @Test
    void expiryAndTamperingAreRejected() {
        String expired =
                BlockTextureReadToken.issueWorld(SECRET, DEPLOYMENT, SUB_1, SHA_A, NOW - 1);
        assertEquals(
                "expired",
                BlockTextureReadToken.verify(
                                SECRET,
                                expired,
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_WORLD,
                                null,
                                SHA_A,
                                NOW)
                        .error()
                        .orElse(""));

        // exp == now is still valid (mirrors JukeboxReadToken boundary).
        String boundary =
                BlockTextureReadToken.issueWorld(SECRET, DEPLOYMENT, SUB_1, SHA_A, NOW);
        assertTrue(
                BlockTextureReadToken.verify(
                                SECRET,
                                boundary,
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_WORLD,
                                null,
                                SHA_A,
                                NOW)
                        .ok());

        String valid =
                BlockTextureReadToken.issueWorld(SECRET, DEPLOYMENT, SUB_1, SHA_A, NOW + 300);
        int dot = valid.indexOf('.');
        String payload = valid.substring(0, dot);
        char flipped = payload.charAt(0) == 'A' ? 'B' : 'A';
        String tampered = flipped + payload.substring(1) + valid.substring(dot);
        assertFalse(
                BlockTextureReadToken.verify(
                                SECRET,
                                tampered,
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_WORLD,
                                null,
                                SHA_A,
                                NOW)
                        .ok());

        assertFalse(
                BlockTextureReadToken.verify(
                                "wrong-secret-wrong-secret-wrong-secret",
                                valid,
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_WORLD,
                                null,
                                SHA_A,
                                NOW)
                        .ok());
        assertFalse(
                BlockTextureReadToken.verify(
                                SECRET,
                                valid,
                                "other-deployment",
                                BlockTextureReadToken.SCOPE_WORLD,
                                null,
                                SHA_A,
                                NOW)
                        .ok());
    }

    @Test
    void duplicateUnknownAndFloatClaimsAreRejectedWhenSigned() {
        byte[] key = BlockTextureReadToken.deriveKey(SECRET);
        String baseTail = ",\"jti\":\"j1\"}";
        String dupPayload =
                "{\"sub\":\""
                        + SUB_1
                        + "\",\"aud\":\"block-texture-read\",\"dep\":\""
                        + DEPLOYMENT
                        + "\",\"scope\":\"world\",\"draftId\":\"\",\"sha256\":\""
                        + SHA_A
                        + "\",\"exp\":"
                        + (NOW + 300)
                        + baseTail.replace("\"}", "\",\"jti\":\"j2\"}");
        // Build explicitly to avoid clever string surgery surprises.
        dupPayload =
                "{\"sub\":\""
                        + SUB_1
                        + "\",\"aud\":\"block-texture-read\",\"dep\":\""
                        + DEPLOYMENT
                        + "\",\"scope\":\"world\",\"draftId\":\"\",\"sha256\":\""
                        + SHA_A
                        + "\",\"exp\":"
                        + (NOW + 300)
                        + ",\"jti\":\"j1\",\"jti\":\"j2\"}";
        String dupToken = BlockTextureReadToken.signRawPayload(key, dupPayload);
        assertFalse(
                BlockTextureReadToken.verify(
                                SECRET,
                                dupToken,
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_WORLD,
                                null,
                                SHA_A,
                                NOW)
                        .ok());

        String unknownPayload =
                "{\"sub\":\""
                        + SUB_1
                        + "\",\"aud\":\"block-texture-read\",\"dep\":\""
                        + DEPLOYMENT
                        + "\",\"scope\":\"world\",\"draftId\":\"\",\"sha256\":\""
                        + SHA_A
                        + "\",\"exp\":"
                        + (NOW + 300)
                        + ",\"jti\":\"j1\",\"extra\":\"x\"}";
        assertFalse(
                BlockTextureReadToken.verify(
                                SECRET,
                                BlockTextureReadToken.signRawPayload(key, unknownPayload),
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_WORLD,
                                null,
                                SHA_A,
                                NOW)
                        .ok());

        String floatPayload =
                "{\"sub\":\""
                        + SUB_1
                        + "\",\"aud\":\"block-texture-read\",\"dep\":\""
                        + DEPLOYMENT
                        + "\",\"scope\":\"world\",\"draftId\":\"\",\"sha256\":\""
                        + SHA_A
                        + "\",\"exp\":"
                        + (NOW + 300)
                        + ".5,\"jti\":\"j1\"}";
        assertFalse(
                BlockTextureReadToken.verify(
                                SECRET,
                                BlockTextureReadToken.signRawPayload(key, floatPayload),
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_WORLD,
                                null,
                                SHA_A,
                                NOW)
                        .ok());
    }

    @Test
    void expiredTokenReportsExpiredEvenOnScopeOrTargetMismatch() {
        // Expiry is evaluated before scope/target binding: an expired token presented for the
        // wrong scope (or wrong sha) must surface as "expired" (401), not a 403-class mismatch.
        String expiredWorld =
                BlockTextureReadToken.issueWorld(SECRET, DEPLOYMENT, SUB_1, SHA_A, NOW - 10);
        assertEquals(
                "expired",
                BlockTextureReadToken.verify(
                                SECRET,
                                expiredWorld,
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_DRAFT,
                                "draft-001",
                                SHA_A,
                                NOW)
                        .error()
                        .orElse(""));
        assertEquals(
                "expired",
                BlockTextureReadToken.verify(
                                SECRET,
                                expiredWorld,
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_WORLD,
                                null,
                                SHA_B,
                                NOW)
                        .error()
                        .orElse(""));

        String expiredDraft =
                BlockTextureReadToken.issueDraft(
                        SECRET, DEPLOYMENT, SUB_1, "draft-001", SHA_A, NOW - 10);
        assertEquals(
                "expired",
                BlockTextureReadToken.verify(
                                SECRET,
                                expiredDraft,
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_DRAFT,
                                "draft-002",
                                SHA_A,
                                NOW)
                        .error()
                        .orElse(""));
    }

    @Test
    void unicodeEscapeRequiresStrictAsciiHex() {
        // Integer.parseInt("+030", 16) would accept a sign; the JSON parser must reject
        // any backslash-u escape whose 4 chars are not all ASCII [0-9a-fA-F].
        byte[] key = BlockTextureReadToken.deriveKey(SECRET);
        String payload =
                "{\"sub\":\""
                        + SUB_1
                        + "\",\"aud\":\"block-texture-read\",\"dep\":\""
                        + DEPLOYMENT
                        + "\",\"scope\":\"world\",\"draftId\":\"\",\"sha256\":\""
                        + SHA_A
                        + "\",\"exp\":"
                        + (NOW + 300)
                        + ",\"jti\":\"\\u+030\"}";
        assertFalse(
                BlockTextureReadToken.verify(
                                SECRET,
                                BlockTextureReadToken.signRawPayload(key, payload),
                                DEPLOYMENT,
                                BlockTextureReadToken.SCOPE_WORLD,
                                null,
                                SHA_A,
                                NOW)
                        .ok());
    }

    @Test
    void issuerValidatesInputs() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        BlockTextureReadToken.issueDraft(
                                SECRET, DEPLOYMENT, SUB_1, "ab", SHA_A, NOW + 300));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        BlockTextureReadToken.issueWorld(
                                SECRET, DEPLOYMENT, "not-a-uuid", SHA_A, NOW + 300));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        BlockTextureReadToken.issueWorld(
                                SECRET, DEPLOYMENT, SUB_1, "ABCDEF", NOW + 300));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        BlockTextureReadToken.issueWorld(
                                SECRET, DEPLOYMENT, SUB_2, SHA_A, NOW + 300, "x".repeat(65)));
    }
}
