package dev.fugu.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.state.ControllerDesiredState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

/**
 * Thin local-file controller snapshot used for Paper boot adopt (S1 server-side finish).
 *
 * <p>Not a dual-approval production controller — fail-closed boot handshake only.
 */
public final class DesiredStateSnapshot {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record Snapshot(DeploymentId deploymentId, long controlEpoch, ControllerDesiredState desiredState) {}

    public record LoadResult(boolean ok, Optional<Snapshot> snapshot, String message) {
        public static LoadResult ok(Snapshot snapshot) {
            return new LoadResult(true, Optional.of(snapshot), "ok");
        }

        public static LoadResult fail(String message) {
            return new LoadResult(false, Optional.empty(), message);
        }
    }

    private DesiredStateSnapshot() {}

    public static LoadResult load(Path file) {
        Objects.requireNonNull(file, "file");
        if (!Files.isRegularFile(file)) {
            return LoadResult.fail("controller snapshot missing: " + file);
        }
        try {
            String raw = Files.readString(file);
            // PowerShell Set-Content -Encoding utf8 writes a UTF-8 BOM on Windows.
            if (!raw.isEmpty() && raw.charAt(0) == '\uFEFF') {
                raw = raw.substring(1);
            }
            JsonNode root = MAPPER.readTree(raw);
            String deploymentId = text(root, "deploymentId");
            long epoch = root.path("controlEpoch").asLong(0L);
            String desired = text(root, "desiredState");
            if (deploymentId == null || deploymentId.isBlank()) {
                return LoadResult.fail("deploymentId required");
            }
            if (epoch < 1L) {
                return LoadResult.fail("controlEpoch must be >= 1");
            }
            if (desired == null || desired.isBlank()) {
                return LoadResult.fail("desiredState required");
            }
            ControllerDesiredState state = ControllerDesiredState.parseExact(desired);
            return LoadResult.ok(new Snapshot(new DeploymentId(deploymentId), epoch, state));
        } catch (IOException | RuntimeException ex) {
            return LoadResult.fail("invalid controller snapshot: " + ex.getMessage());
        }
    }

    public static void write(Path file, Snapshot snapshot) throws IOException {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(snapshot, "snapshot");
        Files.createDirectories(file.getParent());
        String json =
                """
                {
                  "deploymentId": "%s",
                  "controlEpoch": %d,
                  "desiredState": "%s"
                }
                """
                        .formatted(
                                snapshot.deploymentId().value(),
                                snapshot.controlEpoch(),
                                snapshot.desiredState().name());
        // Write UTF-8 without BOM so Jackson accepts the file on Windows.
        Files.writeString(file, json, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String text(JsonNode root, String field) {
        JsonNode n = root.get(field);
        return n == null || n.isNull() ? null : n.asText();
    }
}
