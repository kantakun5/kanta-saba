package dev.fugu.preflight;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArtifactHashVerifierTest {
    @TempDir Path temp;

    @Test
    void matchesPinnedShaAndSkipsUnverified() throws Exception {
        Path paper = temp.resolve("paper.jar");
        Files.writeString(paper, "paper-bytes", StandardCharsets.UTF_8);
        String sha = ArtifactHashVerifier.sha256Hex(paper);

        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put(
                "artifacts",
                List.of(
                        Map.of("id", "paper-server", "sha256", sha),
                        Map.of("id", "fabric-loader", "sha256", "UNVERIFIED_PLACEHOLDER")));

        ArtifactHashVerifier.Result result =
                new ArtifactHashVerifier()
                        .verify(manifest, Map.of("paper-server", paper));
        assertTrue(result.passed());
    }

    @Test
    void failsOnMismatch() throws Exception {
        Path paper = temp.resolve("paper.jar");
        Files.writeString(paper, "x", StandardCharsets.UTF_8);
        Map<String, Object> manifest =
                Map.of(
                        "artifacts",
                        List.of(
                                Map.of(
                                        "id",
                                        "paper-server",
                                        "sha256",
                                        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")));
        ArtifactHashVerifier.Result result =
                new ArtifactHashVerifier().verify(manifest, Map.of("paper-server", paper));
        assertFalse(result.passed());
    }
}
