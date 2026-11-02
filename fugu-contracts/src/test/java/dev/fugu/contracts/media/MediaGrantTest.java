package dev.fugu.contracts.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MediaGrantTest {
    private static final String SECRET = "test-secret-0123456789";
    private static final String DEPLOYMENT = "deploy-test";

    @Test
    void issueAndParse() {
        String token =
                MediaGrant.issue(
                        SECRET, DEPLOYMENT, "11111111-1111-1111-1111-111111111111", 600, 1_000L, "jti-1");
        MediaGrant.Parsed parsed = MediaGrant.parse(SECRET, token, DEPLOYMENT, 1_001L);
        assertTrue(parsed.error().isEmpty());
        assertEquals(
                "11111111-1111-1111-1111-111111111111",
                parsed.claims().orElseThrow().subject());
        assertEquals(1_600L, parsed.claims().orElseThrow().exp());
    }

    @Test
    void rejectsTamper() {
        String token =
                MediaGrant.issue(SECRET, DEPLOYMENT, "sub", 600, 1_000L, "jti-1");
        StringBuilder tampered = new StringBuilder(token);
        int last = tampered.length() - 1;
        tampered.setCharAt(last, tampered.charAt(last) == 'a' ? 'b' : 'a');
        assertEquals(
                "bad_signature",
                MediaGrant.parse(SECRET, tampered.toString(), DEPLOYMENT, 1_001L)
                        .error()
                        .orElseThrow());
    }

    @Test
    void rejectsExpired() {
        String token = MediaGrant.issue(SECRET, DEPLOYMENT, "sub", 10, 1_000L, "jti-1");
        assertEquals(
                "expired",
                MediaGrant.parse(SECRET, token, DEPLOYMENT, 1_020L).error().orElseThrow());
    }

    @Test
    void rejectsWrongDeploymentAndSecret() {
        String token = MediaGrant.issue(SECRET, DEPLOYMENT, "sub", 600, 1_000L, "jti-1");
        assertEquals(
                "bad_deployment",
                MediaGrant.parse(SECRET, token, "other", 1_001L).error().orElseThrow());
        assertEquals(
                "bad_signature",
                MediaGrant.parse("other-secret", token, DEPLOYMENT, 1_001L)
                        .error()
                        .orElseThrow());
    }
}
