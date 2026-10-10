package dev.fugu.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.state.ControllerDesiredState;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DesiredStateSnapshotTest {
    @TempDir Path temp;

    @Test
    void roundTripsActiveSnapshot() throws Exception {
        Path file = temp.resolve("desired-state.json");
        DesiredStateSnapshot.Snapshot snap =
                new DesiredStateSnapshot.Snapshot(
                        new DeploymentId("deploy-s3-paper-26.2-87"), 1L, ControllerDesiredState.ACTIVE);
        DesiredStateSnapshot.write(file, snap);
        DesiredStateSnapshot.LoadResult loaded = DesiredStateSnapshot.load(file);
        assertTrue(loaded.ok());
        assertEquals(snap, loaded.snapshot().orElseThrow());
    }

    @Test
    void acceptsUtf8BomPrefix() throws Exception {
        Path file = temp.resolve("desired-state-bom.json");
        String body =
                """
                {
                  "deploymentId": "deploy-s3-paper-26.2-87",
                  "controlEpoch": 1,
                  "desiredState": "ACTIVE"
                }
                """;
        Files.writeString(file, "\uFEFF" + body);
        DesiredStateSnapshot.LoadResult loaded = DesiredStateSnapshot.load(file);
        assertTrue(loaded.ok(), loaded.message());
        assertEquals(ControllerDesiredState.ACTIVE, loaded.snapshot().orElseThrow().desiredState());
    }

    @Test
    void failsClosedWhenMissing() {
        DesiredStateSnapshot.LoadResult loaded = DesiredStateSnapshot.load(temp.resolve("missing.json"));
        assertFalse(loaded.ok());
    }
}
