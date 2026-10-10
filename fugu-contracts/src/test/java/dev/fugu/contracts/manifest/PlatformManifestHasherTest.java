package dev.fugu.contracts.manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PlatformManifestHasherTest {
    @Test
    void deploymentIdIsStableAndIgnoresSelfField() {
        Map<String, Object> bomA = new LinkedHashMap<>();
        bomA.put("paper_build", "26.2-123");
        bomA.put("java", "25");
        bomA.put("artifacts", List.of("core", "bridge"));
        bomA.put("deployment_id", "should-be-ignored-a");

        Map<String, Object> bomB = new LinkedHashMap<>();
        bomB.put("artifacts", List.of("core", "bridge"));
        bomB.put("java", "25");
        bomB.put("paper_build", "26.2-123");
        bomB.put("deployment_id", "should-be-ignored-b");

        String hashA = PlatformManifestHasher.deploymentId(bomA);
        String hashB = PlatformManifestHasher.deploymentId(bomB);
        assertEquals(hashA, hashB);
        assertEquals(64, hashA.length());
    }

    @Test
    void clientContractIdChangesWhenContentChanges() {
        Map<String, Object> a = Map.of(
                "protocol", 1,
                "features", List.of("hud", "coords"),
                "client_contract_id", "x");
        Map<String, Object> b = Map.of(
                "protocol", 1,
                "features", List.of("hud"),
                "client_contract_id", "x");
        assertNotEquals(
                PlatformManifestHasher.clientContractId(a),
                PlatformManifestHasher.clientContractId(b));
    }
}
