package dev.fugu.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.state.ControllerDesiredState;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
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
            if (root == null || !root.isObject()) {
                return LoadResult.fail("controller snapshot must be a JSON object");
            }
            String deploymentId = text(root, "deploymentId");
            // BUG-143: Require strict integral long for controlEpoch (reject decimals like 1.9 or strings).
            JsonNode epochNode = root.get("controlEpoch");
            if (epochNode == null || !epochNode.isIntegralNumber() || !epochNode.canConvertToLong()) {
                return LoadResult.fail("controlEpoch must be an integer >= 1");
            }
            long epoch = epochNode.longValue();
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
        Path abs = file.toAbsolutePath();
        Path parent = abs.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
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
        // BUG-142: Write to sibling temp file, fsync, then atomically replace target.
        Path tmp = Files.createTempFile(parent, abs.getFileName().toString() + ".", ".tmp");
        try {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            try (FileChannel ch =
                    FileChannel.open(
                            tmp,
                            StandardOpenOption.WRITE,
                            StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buf = ByteBuffer.wrap(bytes);
                while (buf.hasRemaining()) {
                    ch.write(buf);
                }
                ch.force(true);
            }
            try {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String text(JsonNode root, String field) {
        JsonNode n = root.get(field);
        return n == null || n.isNull() ? null : n.asText();
    }
}
