package dev.fugu.preflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PreflightVerifierTest {
    @Test
    void acceptsValidManifest() {
        PreflightVerifier.PreflightResult result = new PreflightVerifier().verify(validManifest());
        assertTrue(result.passed());
    }

    @Test
    void failsClosedOnMissingPolicy() {
        Map<String, Object> manifest = validManifest();
        manifest.remove("productionPolicies");
        assertEquals(
                FuguErrorCode.POLICY_MISSING, new PreflightVerifier().verify(manifest).errorCode());
    }

    @Test
    void rejectsUnknownSchema() {
        Map<String, Object> manifest = validManifest();
        manifest.remove("schemaVersion");
        PreflightVerifier.PreflightResult result = new PreflightVerifier().verify(manifest);
        assertFalse(result.passed());
        assertEquals(FuguErrorCode.UNKNOWN_SCHEMA, result.errorCode());
    }

    private static Map<String, Object> validManifest() {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("schemaVersion", 1);
        manifest.put("deploymentId", "dep");
        manifest.put("clientContractId", "client");
        manifest.put("artifacts", List.of(Map.of("id", "paper-server")));
        manifest.put("productionPolicies", Map.of("approval_policy_id", "default"));
        return manifest;
    }
}
