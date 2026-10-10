package dev.fugu.paper.claim;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** Writes last claim attempt JSON for Phase A evidence capture. */
public final class ClaimEvidenceWriter {
    private final Path file;

    public ClaimEvidenceWriter(Path dataFolder) {
        this.file =
                Objects.requireNonNull(dataFolder, "dataFolder")
                        .resolve("evidence")
                        .resolve("last-claim.json");
    }

    public void write(
            String claimStatus,
            String entitlementStatus,
            boolean saveObserved,
            boolean physicalDelivered,
            boolean forceNosave,
            String attemptId)
            throws IOException {
        Files.createDirectories(file.getParent());
        String json =
                "{\n"
                        + "  \"capturedAt\": \""
                        + java.time.Instant.now()
                        + "\",\n"
                        + "  \"claimStatus\": \""
                        + claimStatus
                        + "\",\n"
                        + "  \"entitlementStatus\": \""
                        + entitlementStatus
                        + "\",\n"
                        + "  \"saveObserved\": "
                        + saveObserved
                        + ",\n"
                        + "  \"physicalDelivered\": "
                        + physicalDelivered
                        + ",\n"
                        + "  \"forceNosave\": "
                        + forceNosave
                        + ",\n"
                        + "  \"attempt\": \""
                        + attemptId
                        + "\"\n"
                        + "}\n";
        Files.writeString(file, json, StandardCharsets.UTF_8);
    }
}
