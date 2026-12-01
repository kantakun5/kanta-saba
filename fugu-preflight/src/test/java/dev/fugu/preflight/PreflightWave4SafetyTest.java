package dev.fugu.preflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.manifest.PlatformManifestHasher;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for W4-D fugu-preflight / PlatformManifestHasher fixes (BUG-065, BUG-096, BUG-097). */
final class PreflightWave4SafetyTest {
    private static final String SHA_A = "a".repeat(64);
    private static final String SHA_B = "b".repeat(64);
    private static final String SHA_C = "c".repeat(64);

    @Test
    void bug065PinnedSha256CannotBeOverwrittenByResolvedMap() {
        Map<String, Object> manifest = baseManifest(1, SHA_A, "REQUIRED_SERVER");
        String pinnedId = PlatformManifestHasher.deploymentId(manifest, Map.of());
        // Supplying a conflicting resolved hash for an already-pinned artifact must fail closed.
        assertThrows(
                IllegalArgumentException.class,
                () -> PlatformManifestHasher.deploymentId(manifest, Map.of("paper", SHA_B)));
        // Supplying the identical hash is tolerated.
        assertTrue(pinnedId.equals(PlatformManifestHasher.deploymentId(manifest, Map.of("paper", SHA_A))));

        // Only COMPUTE_AT_PREFLIGHT adopts resolvedShaById.
        Map<String, Object> computed = baseManifest(1, "COMPUTE_AT_PREFLIGHT", "REQUIRED_SERVER");
        assertTrue(pinnedId.equals(PlatformManifestHasher.deploymentId(computed, Map.of("paper", SHA_A))));
    }

    @Test
    void bug065PreflightVerifierIntegratesResolvedComputeAndRejectsPinnedOverwriteOrUnresolved(
            @TempDir Path tempDir) throws Exception {
        Map<String, Object> mixed = mixedManifest(SHA_A, "COMPUTE_AT_PREFLIGHT");
        String canonicalId =
                PlatformManifestHasher.deploymentId(mixed, Map.of("fugu-core", SHA_B));
        mixed.put("deploymentId", canonicalId);

        PreflightVerifier verifier = new PreflightVerifier();

        // (a) Valid COMPUTE_AT_PREFLIGHT resolution with mixed pinned + computed artifacts passes.
        PreflightVerifier.PreflightResult valid =
                verifier.verify(mixed, canonicalId, "cc-v1", Map.of("fugu-core", SHA_B));
        assertTrue(valid.passed(), valid.findings().toString());
        assertEquals(FuguErrorCode.OK, valid.errorCode());

        // (b) Attempting to overwrite the pinned artifact hash via resolvedShaById is rejected.
        PreflightVerifier.PreflightResult overwritePinned =
                verifier.verify(
                        mixed,
                        canonicalId,
                        "cc-v1",
                        Map.of("paper", SHA_C, "fugu-core", SHA_B));
        assertFalse(overwritePinned.passed());
        assertEquals(FuguErrorCode.PREFLIGHT_FAILED, overwritePinned.errorCode());
        assertTrue(
                overwritePinned.findings().stream().anyMatch(f -> "DEPLOYMENT_ID".equals(f.code())));

        // (c) Unresolved COMPUTE_AT_PREFLIGHT (missing, blank, or non-hex64) is rejected.
        for (Map<String, String> badResolved : List.of(
                Map.<String, String>of(),
                Map.of("fugu-core", ""),
                Map.of("fugu-core", "not-hex"))) {
            PreflightVerifier.PreflightResult unresolved =
                    verifier.verify(mixed, canonicalId, "cc-v1", badResolved);
            assertFalse(unresolved.passed(), "expected rejection for " + badResolved);
            assertEquals(FuguErrorCode.PREFLIGHT_FAILED, unresolved.errorCode());
            assertTrue(
                    unresolved.findings().stream().anyMatch(f -> "DEPLOYMENT_ID".equals(f.code())));
        }

        // (d) verifyWithLocalArtifacts also passes resolved COMPUTE_AT_PREFLIGHT hashes.
        Path coreJar = tempDir.resolve("FuguCore.jar");
        Files.writeString(coreJar, "core-jar-bytes", StandardCharsets.UTF_8);
        String coreSha = ArtifactHashVerifier.sha256Hex(coreJar);
        Path paperJar = tempDir.resolve("paper.jar");
        Files.writeString(paperJar, "paper-jar-bytes", StandardCharsets.UTF_8);
        String paperSha = ArtifactHashVerifier.sha256Hex(paperJar);
        Map<String, Object> localManifest = mixedManifest(paperSha, "COMPUTE_AT_PREFLIGHT");
        localManifest.put(
                "deploymentId",
                PlatformManifestHasher.deploymentId(localManifest, Map.of("fugu-core", coreSha)));
        PreflightVerifier.PreflightResult localOk =
                verifier.verifyWithLocalArtifacts(
                        localManifest, Map.of("paper", paperJar, "fugu-core", coreJar));
        assertTrue(localOk.passed(), localOk.findings().toString());
    }

    @Test
    void bug096NonHex64CharSha256IsRejected() {
        String nonHex = "z".repeat(64);
        Map<String, Object> manifest = baseManifest(1, nonHex, "OPTIONAL_BRIDGE");
        PreflightVerifier.PreflightResult res = new PreflightVerifier().verify(manifest);
        assertFalse(res.passed());
        assertTrue(res.findings().stream().anyMatch(f -> "HASH".equals(f.code())));
    }

    @Test
    void bug097NonIntegerSchemaVersionIsRejected() {
        Map<String, Object> manifest = baseManifest(1.5d, SHA_A, "REQUIRED_SERVER");
        PreflightVerifier.PreflightResult res = new PreflightVerifier().verify(manifest);
        assertFalse(res.passed());
        assertTrue(res.findings().stream().anyMatch(f -> "SCHEMA".equals(f.code())));
        assertFalse(PreflightVerifier.isExactIntegralOne(1.5d));
        assertFalse(PreflightVerifier.isExactIntegralOne(1.0d));
        assertTrue(PreflightVerifier.isExactIntegralOne(1));
    }

    private static Map<String, Object> mixedManifest(String pinnedSha, String computeSha) {
        Map<String, Object> paper = new LinkedHashMap<>();
        paper.put("id", "paper");
        paper.put("version", "26.2");
        paper.put("bomParticipation", "REQUIRED_SERVER");
        paper.put("sha256", pinnedSha);

        Map<String, Object> core = new LinkedHashMap<>();
        core.put("id", "fugu-core");
        core.put("version", "1.0");
        core.put("bomParticipation", "REQUIRED_SERVER");
        core.put("sha256", computeSha);

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schemaVersion", 1);
        m.put("productionPolicies", Map.of("failClosed", true));
        m.put("artifacts", List.of(paper, core));
        m.put("clientContractId", "cc-v1");
        return m;
    }

    private static Map<String, Object> baseManifest(
            Object schemaVersion, String sha, String participation) {
        Map<String, Object> artifact = new LinkedHashMap<>();
        artifact.put("id", "paper");
        artifact.put("version", "26.2");
        artifact.put("bomParticipation", participation);
        artifact.put("sha256", sha);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schemaVersion", schemaVersion);
        m.put("productionPolicies", Map.of("failClosed", true));
        m.put("artifacts", List.of(artifact));
        m.put("clientContractId", "cc-v1");
        if ("REQUIRED_SERVER".equals(participation)
                && PreflightVerifier.isHex64(sha)
                && PreflightVerifier.isExactIntegralOne(schemaVersion)) {
            m.put("deploymentId", PlatformManifestHasher.deploymentId(m));
        } else {
            m.put("deploymentId", "dep-test");
        }
        return m;
    }
}
