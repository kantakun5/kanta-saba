package dev.fugu.preflight;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import dev.fugu.contracts.manifest.PlatformManifestHasher;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Release-gate entry point: real manifest + staged jars -> PreflightVerifier + ArtifactHashVerifier.
 *
 * <p>Exit codes: 0 pass, 1 preflight failed, 2 usage/IO error.
 */
public final class PreflightMain {
    private PreflightMain() {}

    public static void main(String[] args) {
        Map<String, String> options = parse(args);
        Path manifestPath = path(options, "--manifest");
        Path target = path(options, "--target");
        Path evidencePath = path(options, "--evidence");
        boolean printDeploymentId = options.containsKey("--print-deployment-id");
        if (manifestPath == null || target == null || (!printDeploymentId && evidencePath == null)) {
            System.err.println(
                    "usage: PreflightMain --manifest <json> --target <server-home> --evidence <json>"
                            + " [--expect-deployment-id <id>] [--expect-client-contract-id <id>]"
                            + " [--release-target <server-home>]"
                            + " | --manifest <json> --target <server-home> --print-deployment-id");
            System.exit(2);
            return;
        }

        try {
            ObjectMapper mapper = new ObjectMapper();
            mapper.enable(SerializationFeature.INDENT_OUTPUT);
            String manifestText = Files.readString(manifestPath);
            if (!manifestText.isEmpty() && manifestText.charAt(0) == '\uFEFF') {
                manifestText = manifestText.substring(1);
            }
            Map<String, Object> manifest =
                    mapper.readValue(
                            manifestText,
                            new TypeReference<Map<String, Object>>() {});

            Map<String, Path> overrides = new LinkedHashMap<>();
            List<PreflightVerifier.Finding> findings = new ArrayList<>();

            addOverride(findings, overrides, "paper-server", target.resolve("paper.jar"));
            addOverride(findings, overrides, "fugu-core-plugin", target.resolve("plugins/FuguCore.jar"));

            Path vault = target.resolve("plugins/VaultUnlocked-2.20.2.jar");
            if (!Files.isRegularFile(vault)) {
                vault = findFirst(target.resolve("plugins"), "VaultUnlocked*.jar");
            }
            addOverride(findings, overrides, "vault-unlocked", vault);

            ArtifactHashVerifier.Result hashes =
                    new ArtifactHashVerifier().verify(manifest, overrides);
            Map<String, String> resolved = resolvedHashes(hashes);

            if (printDeploymentId) {
                String id = PlatformManifestHasher.deploymentId(manifest, resolved);
                System.out.println(id);
                System.exit(0);
                return;
            }

            PreflightVerifier.PreflightResult shape =
                    new PreflightVerifier()
                            .verify(
                                    manifest,
                                    blankToNull(options.get("--expect-deployment-id")),
                                    blankToNull(options.get("--expect-client-contract-id")),
                                    resolved);
            findings.addAll(shape.findings());
            for (ArtifactHashVerifier.ArtifactCheck check : hashes.checks()) {
                if (!check.matched()) {
                    findings.add(
                            new PreflightVerifier.Finding(
                                    "LOCAL_HASH", check.id() + ": " + check.message()));
                }
            }

            boolean passed = findings.isEmpty() && shape.passed() && hashes.passed();
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("capturedAt", Instant.now().toString());
            evidence.put("manifest", manifestPath.toAbsolutePath().toString());
            String hashTarget = target.toAbsolutePath().toString();
            String releaseTarget = blankToNull(options.get("--release-target"));
            evidence.put("target", releaseTarget == null ? hashTarget : releaseTarget);
            evidence.put("hashTarget", hashTarget);
            evidence.put("releaseTarget", Objects.toString(releaseTarget, ""));
            evidence.put("deploymentId", text(manifest.get("deploymentId")));
            try {
                evidence.put(
                        "canonicalDeploymentId",
                        PlatformManifestHasher.deploymentId(manifest, resolved));
            } catch (RuntimeException ex) {
                evidence.put("canonicalDeploymentId", "");
            }
            evidence.put("clientContractId", text(manifest.get("clientContractId")));
            evidence.put("passed", passed);
            evidence.put("errorCode", passed ? "OK" : "PREFLIGHT_FAILED");
            evidence.put(
                    "findings",
                    findings.stream()
                            .map(f -> Map.of("code", f.code(), "message", f.message()))
                            .toList());
            evidence.put(
                    "artifacts",
                    hashes.checks().stream()
                            .map(
                                    c ->
                                            Map.of(
                                                    "id",
                                                    c.id(),
                                                    "path",
                                                    c.path() == null ? "" : c.path().toString(),
                                                    "matched",
                                                    c.matched(),
                                                    "message",
                                                    c.message()))
                            .toList());

            Path parent = evidencePath.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            mapper.writeValue(evidencePath.toFile(), evidence);

            for (PreflightVerifier.Finding finding : findings) {
                System.out.println("FAIL " + finding.code() + " " + finding.message());
            }
            for (ArtifactHashVerifier.ArtifactCheck check : hashes.checks()) {
                System.out.println(
                        (check.matched() ? "PASS " : "FAIL ")
                                + check.id()
                                + " "
                                + check.message());
            }
            System.out.println("PREFLIGHT passed=" + passed + " evidence=" + evidencePath);
            System.exit(passed ? 0 : 1);
        } catch (Exception ex) {
            System.err.println("PREFLIGHT ERROR: " + ex.getMessage());
            ex.printStackTrace(System.err);
            System.exit(2);
        }
    }

    private static void addOverride(
            List<PreflightVerifier.Finding> findings,
            Map<String, Path> overrides,
            String id,
            Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            findings.add(
                    new PreflightVerifier.Finding(
                            "LOCAL_HASH", id + ": file missing: " + path));
            return;
        }
        overrides.put(id, path);
    }

    private static Map<String, String> resolvedHashes(ArtifactHashVerifier.Result result) {
        Map<String, String> resolved = new LinkedHashMap<>();
        for (ArtifactHashVerifier.ArtifactCheck check : result.checks()) {
            if (check.matched() && check.actualSha256() != null && !check.actualSha256().isBlank()) {
                resolved.put(check.id(), check.actualSha256());
            }
        }
        return resolved;
    }

    private static Path findFirst(Path dir, String glob) {
        if (!Files.isDirectory(dir)) {
            return null;
        }
        var matcher = dir.getFileSystem().getPathMatcher("glob:" + glob);
        try (var stream = Files.list(dir)) {
            return stream
                    .filter(p -> matcher.matches(p.getFileName()))
                    .sorted()
                    .findFirst()
                    .orElse(null);
        } catch (Exception ex) {
            return null;
        }
    }

    private static Map<String, String> parse(String[] args) {
        Map<String, String> options = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String key = args[i];
            if (!key.startsWith("--")) {
                continue;
            }
            if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                options.put(key, args[++i]);
            } else {
                options.put(key, "");
            }
        }
        return options;
    }

    private static Path path(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null || value.isBlank()) {
            return null;
        }
        return Path.of(value);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String text(Object value) {
        return Objects.toString(value, "");
    }
}
