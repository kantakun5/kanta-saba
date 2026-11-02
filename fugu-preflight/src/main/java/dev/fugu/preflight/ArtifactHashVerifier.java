package dev.fugu.preflight;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Verifies on-disk artifact SHA-256 against platform manifest entries.
 *
 * <p>Skips {@code UNVERIFIED_PLACEHOLDER} and {@code COMPUTE_AT_PREFLIGHT} expected hashes
 * (latter still requires the file to exist when a path is provided).
 */
public final class ArtifactHashVerifier {
    public record ArtifactCheck(String id, Path path, boolean matched, String message, String actualSha256) {}

    public record Result(boolean passed, List<ArtifactCheck> checks) {}

    /**
     * @param pathOverrides map artifact id → absolute/relative file path to hash
     */
    public Result verify(Map<String, Object> manifest, Map<String, Path> pathOverrides) {
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(pathOverrides, "pathOverrides");
        List<ArtifactCheck> checks = new ArrayList<>();
        Object artifacts = manifest.get("artifacts");
        if (!(artifacts instanceof List<?> list)) {
            return new Result(false, List.of(new ArtifactCheck("*", null, false, "artifacts missing", null)));
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> art)) {
                continue;
            }
            String id = String.valueOf(art.get("id"));
            String expected = art.get("sha256") == null ? "" : String.valueOf(art.get("sha256"));
            Path path = pathOverrides.get(id);
            if (path == null && art.get("source") instanceof String source && !source.isBlank()) {
                path = Path.of(source);
            }
            if ("UNVERIFIED_PLACEHOLDER".equals(expected)) {
                checks.add(new ArtifactCheck(id, path, true, "skipped UNVERIFIED_PLACEHOLDER", null));
                continue;
            }
            if (path == null) {
                if ("COMPUTE_AT_PREFLIGHT".equals(expected)) {
                    checks.add(new ArtifactCheck(id, null, true, "no path provided for COMPUTE_AT_PREFLIGHT", null));
                    continue;
                }
                checks.add(new ArtifactCheck(id, null, false, "no local path for required hash check", null));
                continue;
            }
            if (!Files.isRegularFile(path)) {
                checks.add(new ArtifactCheck(id, path, false, "file missing: " + path, null));
                continue;
            }
            try {
                String actual = sha256Hex(path);
                if ("COMPUTE_AT_PREFLIGHT".equals(expected)) {
                    checks.add(new ArtifactCheck(id, path, true, "present sha256=" + actual, actual));
                    continue;
                }
                boolean ok = expected.equalsIgnoreCase(actual);
                checks.add(
                        new ArtifactCheck(
                                id,
                                path,
                                ok,
                                ok ? "sha256 matched" : "expected " + expected + " got " + actual,
                                actual));
            } catch (IOException | NoSuchAlgorithmException ex) {
                checks.add(new ArtifactCheck(id, path, false, "hash failed: " + ex.getMessage(), null));
            }
        }
        boolean passed = checks.stream().allMatch(ArtifactCheck::matched);
        return new Result(passed, List.copyOf(checks));
    }

    public static String sha256Hex(Path file) throws IOException, NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                digest.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(digest.digest()).toLowerCase(Locale.ROOT);
    }
}
