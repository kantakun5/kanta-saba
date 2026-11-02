package dev.fugu.contracts.manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PlatformManifestHasherTest {
    private static final String SHA_A = "a".repeat(64);
    private static final String SHA_B = "b".repeat(64);
    private static final String SHA_C = "c".repeat(64);

    @Test
    void deploymentIdIsStableAndIgnoresSelfFieldAndOrder() {
        Map<String, Object> a = serverBom(SHA_A);
        a.put("deploymentId", "should-be-ignored-a");
        Map<String, Object> b = serverBom(SHA_A);
        b.put("deployment_id", "should-be-ignored-b");

        String hashA = PlatformManifestHasher.deploymentId(a);
        String hashB = PlatformManifestHasher.deploymentId(b);
        assertEquals(hashA, hashB);
        assertEquals(64, hashA.length());
    }

    @Test
    void clientOptionalAndNotesDoNotChangeServerBomIdentity() {
        Map<String, Object> base = serverBom(SHA_A);
        String baseHash = PlatformManifestHasher.deploymentId(base);

        Map<String, Object> changed = serverBom(SHA_A);
        changed.put("notes", "different notes");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> artifacts = (List<Map<String, Object>>) changed.get("artifacts");
        artifacts.get(1).put("sha256", SHA_C); // REQUIRED_CLIENT
        artifacts.get(3).put("sha256", SHA_C); // OPTIONAL_BRIDGE

        assertEquals(baseHash, PlatformManifestHasher.deploymentId(changed));
    }

    @Test
    void requiredServerHashChangesIdentity() {
        assertNotEquals(
                PlatformManifestHasher.deploymentId(serverBom(SHA_A)),
                PlatformManifestHasher.deploymentId(serverBom(SHA_B)));
    }

    @Test
    void resolvedHashFillsComputeAtPreflight() {
        Map<String, Object> manifest = serverBom("COMPUTE_AT_PREFLIGHT");
        assertThrows(
                IllegalArgumentException.class,
                () -> PlatformManifestHasher.deploymentId(manifest));
        assertEquals(
                PlatformManifestHasher.deploymentId(serverBom(SHA_A)),
                PlatformManifestHasher.deploymentId(manifest, Map.of("fugu-core", SHA_A)));
    }

    @Test
    void clientContractIgnoresBothSelfFieldStyles() {
        Map<String, Object> a =
                Map.of(
                        "protocol", 1,
                        "features", List.of("hud", "coords"),
                        "client_contract_id", "same");
        Map<String, Object> b =
                Map.of(
                        "protocol", 1,
                        "features", List.of("hud", "coords"),
                        "clientContractId", "other");
        assertEquals(
                PlatformManifestHasher.clientContractId(a),
                PlatformManifestHasher.clientContractId(b));
    }

    private static Map<String, Object> serverBom(String requiredSha) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("schemaVersion", 1);
        manifest.put("apiVersions", Map.of("coreServiceApi", "0.1", "companionProtocol", 1));
        manifest.put("sqliteProfile", Map.of("journalMode", "WAL", "synchronous", "FULL"));
        manifest.put(
                "artifacts",
                List.of(
                        new LinkedHashMap<>(
                                Map.of(
                                        "id", "paper-server",
                                        "version", "26.2-87",
                                        "sha256", SHA_C,
                                        "bomParticipation", "REQUIRED_SERVER")),
                        new LinkedHashMap<>(
                                Map.of(
                                        "id", "fabric-loader",
                                        "version", "0.19.3",
                                        "sha256", SHA_B,
                                        "bomParticipation", "REQUIRED_CLIENT")),
                        new LinkedHashMap<>(
                                Map.of(
                                        "id", "fugu-core",
                                        "version", "0.1.0",
                                        "sha256", requiredSha,
                                        "bomParticipation", "REQUIRED_SERVER")),
                        new LinkedHashMap<>(
                                Map.of(
                                        "id", "vault-unlocked",
                                        "version", "2.20.2",
                                        "sha256", SHA_B,
                                        "bomParticipation", "OPTIONAL_BRIDGE"))));
        return manifest;
    }
}
