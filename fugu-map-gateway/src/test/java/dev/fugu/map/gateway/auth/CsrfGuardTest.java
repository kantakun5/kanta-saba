package dev.fugu.map.gateway.auth;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class CsrfGuardTest {

    private final CsrfGuard guard = new CsrfGuard("https://knt5.com");

    @Test
    void rejectsGetAndReadMethods() {
        Map<String, String> validHeaders = Map.of(
                "origin", "https://knt5.com",
                "sec-fetch-site", "same-origin",
                "x-fugu-csrf", "1");
        assertFalse(guard.verifyStateChange("GET", validHeaders).allowed());
        assertFalse(guard.verifyStateChange("HEAD", validHeaders).allowed());
        assertFalse(guard.verifyStateChange("OPTIONS", validHeaders).allowed());
    }

    @Test
    void rejectsMissingOrMismatchedHeaders() {
        assertFalse(guard.verifyStateChange("POST", Map.of(
                "sec-fetch-site", "same-origin",
                "x-fugu-csrf", "1")).allowed());
        assertFalse(guard.verifyStateChange("POST", Map.of(
                "origin", "https://evil.example",
                "sec-fetch-site", "same-origin",
                "x-fugu-csrf", "1")).allowed());
        assertFalse(guard.verifyStateChange("POST", Map.of(
                "origin", "null",
                "sec-fetch-site", "same-origin",
                "x-fugu-csrf", "1")).allowed());

        assertFalse(guard.verifyStateChange("POST", Map.of(
                "origin", "https://knt5.com",
                "x-fugu-csrf", "1")).allowed());
        assertFalse(guard.verifyStateChange("POST", Map.of(
                "origin", "https://knt5.com",
                "sec-fetch-site", "cross-site",
                "x-fugu-csrf", "1")).allowed());
        assertFalse(guard.verifyStateChange("POST", Map.of(
                "origin", "https://knt5.com",
                "sec-fetch-site", "same-site",
                "x-fugu-csrf", "1")).allowed());

        assertFalse(guard.verifyStateChange("POST", Map.of(
                "origin", "https://knt5.com",
                "sec-fetch-site", "same-origin")).allowed());
        assertFalse(guard.verifyStateChange("POST", Map.of(
                "origin", "https://knt5.com",
                "sec-fetch-site", "same-origin",
                "x-fugu-csrf", "0")).allowed());
    }

    @Test
    void allowsPostPutDeleteWhenAllThreeMatch() {
        Map<String, String> headers = Map.of(
                "origin", "https://knt5.com",
                "sec-fetch-site", "same-origin",
                "x-fugu-csrf", "1");
        assertTrue(guard.verifyStateChange("POST", headers).allowed());
        assertTrue(guard.verifyStateChange("PUT", headers).allowed());
        assertTrue(guard.verifyStateChange("DELETE", headers).allowed());
    }
}
