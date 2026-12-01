package dev.fugu.preflight;

import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.manifest.BomParticipation;
import dev.fugu.contracts.manifest.MigrationClassification;
import dev.fugu.contracts.manifest.PlatformManifestHasher;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Paper-external release verifier. Failures do not mutate disk layout or start Paper.
 */
public final class PreflightVerifier {
    public record Finding(String code, String message) {}

    public record PreflightResult(FuguErrorCode errorCode, List<Finding> findings, String evidenceJson) {
        public boolean passed() {
            return errorCode == FuguErrorCode.OK;
        }
    }

    public PreflightResult verify(Map<String, Object> manifest) {
        return verify(manifest, null, null);
    }

    /**
     * Shape verification plus optional runtime identity checks.
     *
     * @param expectedDeploymentId value from the staged FuguCore config, or null
     * @param expectedClientContractId value from the staged FuguCore config, or null
     */
    public PreflightResult verify(
            Map<String, Object> manifest,
            String expectedDeploymentId,
            String expectedClientContractId) {
        return verify(manifest, expectedDeploymentId, expectedClientContractId, Map.of());
    }

    /**
     * Shape verification plus canonical server-BOM identity. {@code resolvedShaById} supplies
     * actual hashes for REQUIRED_SERVER artifacts marked COMPUTE_AT_PREFLIGHT.
     */
    public PreflightResult verify(
            Map<String, Object> manifest,
            String expectedDeploymentId,
            String expectedClientContractId,
            Map<String, String> resolvedShaById) {
        Objects.requireNonNull(manifest, "manifest");
        Map<String, String> resolved = resolvedShaById == null ? Map.of() : resolvedShaById;
        List<Finding> findings = new ArrayList<>();

        Object schemaVersion = first(manifest, "schema_version", "schemaVersion");
        if (schemaVersion == null) {
            return finish(FuguErrorCode.UNKNOWN_SCHEMA, List.of(new Finding("SCHEMA", "schemaVersion missing")));
        }
        // BUG-097: Accept only exact integral 1 (reject 1.5, 1.0 double, strings, etc.).
        if (!isExactIntegralOne(schemaVersion)) {
            findings.add(new Finding("SCHEMA", "schema_version must be integer 1"));
        }

        Object policies = first(manifest, "production_policies", "productionPolicies");
        if (policies == null) {
            return finish(FuguErrorCode.POLICY_MISSING, List.of(new Finding("POLICY", "productionPolicies missing")));
        }

        Object artifacts = manifest.get("artifacts");
        if (!(artifacts instanceof List<?> list) || list.isEmpty()) {
            findings.add(new Finding("ARTIFACTS", "artifacts must be a non-empty list"));
        } else {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> art)) {
                    findings.add(new Finding("ARTIFACTS", "artifact entries must be objects"));
                    continue;
                }
                Object id = art.get("id");
                if (!(id instanceof String idText) || idText.isBlank()) {
                    findings.add(new Finding("ARTIFACTS", "artifact id required"));
                }
                Object version = art.get("version");
                if (!(version instanceof String versionText) || versionText.isBlank()) {
                    findings.add(new Finding("ARTIFACTS", "artifact version required"));
                }
                Object participation = first(art, "bom_participation", "bomParticipation");
                if (participation == null) {
                    findings.add(new Finding("BOM", "bomParticipation required"));
                } else {
                    try {
                        BomParticipation.parseExact(String.valueOf(participation));
                    } catch (RuntimeException ex) {
                        findings.add(new Finding("BOM", "invalid bomParticipation: " + participation));
                    }
                }
                Object migration = first(art, "migration_classification", "migrationClassification");
                if (migration != null) {
                    try {
                        MigrationClassification.parseExact(String.valueOf(migration));
                    } catch (RuntimeException ex) {
                        findings.add(
                                new Finding(
                                        "MIGRATION",
                                        "invalid migrationClassification: " + migration));
                    }
                }
                Object sha = art.get("sha256");
                if (sha == null) {
                    findings.add(new Finding("HASH", "artifact sha256 required"));
                } else {
                    String s = String.valueOf(sha);
                    // BUG-096: Enforce strict 64-hex SHA-256 characters, not just length 64.
                    boolean ok =
                            isHex64(s)
                                    || "UNVERIFIED_PLACEHOLDER".equals(s)
                                    || "COMPUTE_AT_PREFLIGHT".equals(s);
                    if (!ok) {
                        findings.add(new Finding("HASH", "artifact sha256 must be 64 hex chars or placeholder"));
                    }
                    if ("REQUIRED_SERVER".equals(String.valueOf(participation))
                            && "UNVERIFIED_PLACEHOLDER".equals(s)) {
                        findings.add(
                                new Finding(
                                        "HASH",
                                        "REQUIRED_SERVER artifact cannot be UNVERIFIED_PLACEHOLDER: "
                                                + id));
                    }
                }
            }
        }

        Object claimedDeployment = first(manifest, PlatformManifestHasher.DEPLOYMENT_ID_FIELD, "deploymentId");
        if (!(claimedDeployment instanceof String claimed) || claimed.isBlank()) {
            findings.add(new Finding("DEPLOYMENT_ID", "deployment_id required"));
        } else {
            if (expectedDeploymentId != null && !expectedDeploymentId.equals(claimed)) {
                findings.add(
                        new Finding(
                                "DEPLOYMENT_ID",
                                "deployment_id " + claimed + " does not match runtime " + expectedDeploymentId));
            }
            try {
                String expected = PlatformManifestHasher.deploymentId(manifest, resolved);
                if (!expected.equals(claimed)) {
                    findings.add(new Finding("DEPLOYMENT_ID", "deployment_id does not match canonical server BOM hash"));
                }
            } catch (RuntimeException ex) {
                findings.add(
                        new Finding(
                                "DEPLOYMENT_ID",
                                "canonical server BOM hash unavailable: " + ex.getMessage()));
            }
        }

        Object claimedClient =
                first(
                        manifest,
                        PlatformManifestHasher.CLIENT_CONTRACT_ID_FIELD,
                        "clientContractId");
        if (!(claimedClient instanceof String client) || client.isBlank()) {
            findings.add(new Finding("CLIENT_CONTRACT_ID", "client_contract_id required"));
        } else if (expectedClientContractId != null && !expectedClientContractId.equals(client)) {
            findings.add(
                    new Finding(
                            "CLIENT_CONTRACT_ID",
                            "client_contract_id " + client + " does not match runtime " + expectedClientContractId));
        }

        FuguErrorCode code = findings.isEmpty() ? FuguErrorCode.OK : FuguErrorCode.PREFLIGHT_FAILED;
        return finish(code, findings);
    }

    /**
     * Shape verification plus on-disk SHA checks for pinned artifacts.
     *
     * @param pathOverrides artifact id → file to hash (Paper, Vault, FuguCore, …)
     */
    public PreflightResult verifyWithLocalArtifacts(
            Map<String, Object> manifest, Map<String, java.nio.file.Path> pathOverrides) {
        ArtifactHashVerifier.Result hashes = new ArtifactHashVerifier().verify(manifest, pathOverrides);
        Map<String, String> resolved = new LinkedHashMap<>();
        for (ArtifactHashVerifier.ArtifactCheck check : hashes.checks()) {
            if (check.matched()
                    && check.actualSha256() != null
                    && !check.actualSha256().isBlank()) {
                resolved.put(check.id(), check.actualSha256());
            }
        }
        PreflightResult shape = verify(manifest, null, null, resolved);
        if (!shape.passed()) {
            return shape;
        }
        List<Finding> findings = new ArrayList<>(shape.findings());
        for (ArtifactHashVerifier.ArtifactCheck check : hashes.checks()) {
            if (!check.matched()) {
                findings.add(new Finding("LOCAL_HASH", check.id() + ": " + check.message()));
            }
        }
        FuguErrorCode code = findings.isEmpty() ? FuguErrorCode.OK : FuguErrorCode.PREFLIGHT_FAILED;
        return finish(code, findings);
    }

    static boolean isExactIntegralOne(Object value) {
        if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
            return ((Number) value).longValue() == 1L;
        }
        if (value instanceof java.math.BigInteger bi) {
            return java.math.BigInteger.ONE.equals(bi);
        }
        return false;
    }

    static boolean isHex64(String s) {
        if (s == null || s.length() != 64) {
            return false;
        }
        for (int i = 0; i < 64; i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    private static Object first(Map<?, ?> manifest, String a, String b) {
        if (manifest.containsKey(a)) {
            return manifest.get(a);
        }
        return manifest.get(b);
    }

    private static PreflightResult finish(FuguErrorCode code, List<Finding> findings) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put(
                "findings",
                findings.stream().map(f -> Map.of("code", f.code(), "message", f.message())).toList());
        evidence.put("passed", code == FuguErrorCode.OK);
        return new PreflightResult(code, List.copyOf(findings), CanonicalJson.encode(evidence));
    }
}
