package dev.fugu.paper.control;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.state.ControllerDesiredState;
import dev.fugu.controller.DesiredStateSnapshot;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ControllerBootGateTest {
    @TempDir Path temp;

    @Test
    void rejectsMissingSnapshot() {
        ControllerBootGate.Decision d =
                ControllerBootGate.evaluate(temp, Path.of("controller/desired-state.json"));
        assertFalse(d.allowActive());
    }

    @Test
    void acceptsActiveSnapshot() throws Exception {
        Path file = temp.resolve("controller").resolve("desired-state.json");
        DesiredStateSnapshot.write(
                file,
                new DesiredStateSnapshot.Snapshot(
                        new DeploymentId("deploy-s3-paper-26.2-87"), 1L, ControllerDesiredState.ACTIVE));
        ControllerBootGate.Decision d =
                ControllerBootGate.evaluate(temp, Path.of("controller/desired-state.json"));
        assertTrue(d.allowActive());
    }

    @Test
    void rejectsMaintenanceSnapshot() throws Exception {
        Path file = temp.resolve("controller").resolve("desired-state.json");
        DesiredStateSnapshot.write(
                file,
                new DesiredStateSnapshot.Snapshot(
                        new DeploymentId("deploy-s3-paper-26.2-87"),
                        1L,
                        ControllerDesiredState.MAINTENANCE));
        ControllerBootGate.Decision d =
                ControllerBootGate.evaluate(temp, Path.of("controller/desired-state.json"));
        assertFalse(d.allowActive());
    }
}
