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

    @Test
    void rejectsInvalidCamelCaseBomParticipation() {
        Map<String, Object> manifest = validManifest();
        manifest.put(
                "artifacts",
                List.of(
                        Map.of(
                                "id",
                                "paper-server",
                                "bomParticipation",
                                "NOT_A_BOM_VALUE")));
        PreflightVerifier.PreflightResult result = new PreflightVerifier().verify(manifest);
        assertFalse(result.passed());
        assertTrue(result.findings().stream().anyMatch(f -> "BOM".equals(f.code())));
    }

    @Test
    void rejectsInvalidCamelCaseMigrationClassification() {
        Map<String, Object> manifest = validManifest();
        manifest.put(
                "artifacts",
                List.of(
                        Map.of(
                                "id",
                                "paper-server",
                                "version",
                                "1",
                                "sha256",
                                "a".repeat(64),
                                "bomParticipation",
                                "REQUIRED_SERVER",
                                "migrationClassification",
                                "NOT_A_MIGRATION")));
        PreflightVerifier.PreflightResult result = new PreflightVerifier().verify(manifest);
        assertFalse(result.passed());
        assertTrue(result.findings().stream().anyMatch(f -> "MIGRATION".equals(f.code())));
    }

    @Test
    void rejectsRequiredServerPlaceholder() {
        Map<String, Object> manifest = validManifest();
        manifest.put(
                "artifacts",
                List.of(
                        Map.of(
                                "id",
                                "paper-server",
                                "version",
                                "1",
                                "sha256",
                                "UNVERIFIED_PLACEHOLDER",
                                "bomParticipation",
                                "REQUIRED_SERVER")));
        PreflightVerifier.PreflightResult result = new PreflightVerifier().verify(manifest);
        assertFalse(result.passed());
        assertTrue(result.findings().stream().anyMatch(f -> "HASH".equals(f.code())));
    }

    @Test
    void rejectsArtifactWithoutVersionOrHash() {
        Map<String, Object> manifest = validManifest();
        manifest.put(
                "artifacts",
                List.of(Map.of("id", "paper-server", "bomParticipation", "REQUIRED_SERVER")));
        PreflightVerifier.PreflightResult result = new PreflightVerifier().verify(manifest);
        assertFalse(result.passed());
        assertTrue(result.findings().stream().anyMatch(f -> "ARTIFACTS".equals(f.code())));
        assertTrue(result.findings().stream().anyMatch(f -> "HASH".equals(f.code())));
    }

    @Test
    void rejectsRuntimeIdentityMismatch() {
        Map<String, Object> manifest = validManifest();
        PreflightVerifier.PreflightResult result =
                new PreflightVerifier().verify(manifest, "other-deployment", "other-client");
        assertFalse(result.passed());
        assertTrue(result.findings().stream().anyMatch(f -> "DEPLOYMENT_ID".equals(f.code())));
        assertTrue(result.findings().stream().anyMatch(f -> "CLIENT_CONTRACT_ID".equals(f.code())));
    }

    @Test
    void acceptsMatchingRuntimeIdentity() {
        Map<String, Object> manifest = validManifest();
        PreflightVerifier.PreflightResult result =
                new PreflightVerifier()
                        .verify(
                                manifest,
                                String.valueOf(manifest.get("deploymentId")),
                                "client");
        assertTrue(result.passed());
    }

    @Test
    void rejectsStaticDeploymentId() {
        Map<String, Object> manifest = validManifest();
        manifest.put("deploymentId", "deploy-s3-paper-26.2-87");
        PreflightVerifier.PreflightResult result = new PreflightVerifier().verify(manifest);
        assertFalse(result.passed());
        assertTrue(result.findings().stream().anyMatch(f -> "DEPLOYMENT_ID".equals(f.code())));
    }

    @Test
    void acceptsResolvedComputeAtPreflight() {
        Map<String, Object> manifest = validManifest();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> artifacts =
                (List<Map<String, Object>>) manifest.get("artifacts");
        artifacts.get(0).put("sha256", "COMPUTE_AT_PREFLIGHT");
        String resolved = "c".repeat(64);
        String id =
                dev.fugu.contracts.manifest.PlatformManifestHasher.deploymentId(
                        manifest, Map.of("paper-server", resolved));
        manifest.put("deploymentId", id);
        PreflightVerifier.PreflightResult result =
                new PreflightVerifier()
                        .verify(manifest, null, null, Map.of("paper-server", resolved));
        assertTrue(result.passed(), result.findings().toString());
    }

    private static Map<String, Object> validManifest() {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("schemaVersion", 1);
        manifest.put("clientContractId", "client");
        manifest.put(
                "artifacts",
                List.of(
                        new LinkedHashMap<>(
                                Map.of(
                                        "id",
                                        "paper-server",
                                        "version",
                                        "1",
                                        "sha256",
                                        "a".repeat(64),
                                        "bomParticipation",
                                        "REQUIRED_SERVER",
                                        "migrationClassification",
                                        "backward-compatible"))));
        manifest.put("productionPolicies", Map.of("approval_policy_id", "default"));
        manifest.put(
                "deploymentId",
                dev.fugu.contracts.manifest.PlatformManifestHasher.deploymentId(manifest));
        return manifest;
    }
}
