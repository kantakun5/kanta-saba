package dev.fugu.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.state.ControllerDesiredState;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LifecycleControllerTest {
    @TempDir
    Path tempDir;

    @Test
    void controlEpochIsMonotonic() {
        try (LifecycleController controller = new LifecycleController(tempDir.resolve("ctrl.db"))) {
            assertEquals(1L, controller.snapshot().controlEpoch());
            assertEquals(
                    FuguErrorCode.OK,
                    controller.advanceEpoch(new DeploymentId("dep-a"), ControllerDesiredState.MAINTENANCE));
            assertEquals(2L, controller.snapshot().controlEpoch());
            assertEquals(2L, controller.snapshot().highWatermark());
            assertEquals(
                    FuguErrorCode.OK,
                    controller.advanceEpoch(new DeploymentId("dep-b"), ControllerDesiredState.ACTIVE));
            assertEquals(3L, controller.snapshot().highWatermark());
        }
    }

    @Test
    void rejectsGameRestoreEvidenceOverwriteOfLiveWatermark() {
        try (LifecycleController controller = new LifecycleController(tempDir.resolve("restore.db"))) {
            controller.advanceEpoch(new DeploymentId("live"), ControllerDesiredState.MAINTENANCE);
            controller.advanceEpoch(new DeploymentId("live-2"), ControllerDesiredState.MAINTENANCE);
            long live = controller.snapshot().highWatermark();
            assertTrue(live >= 3L);
            assertEquals(
                    FuguErrorCode.STALE_CONTROL_EPOCH,
                    controller.rejectGameRestoreOverwrite(live - 1, new DeploymentId("old-backup")));
            assertEquals(
                    FuguErrorCode.PERMISSION_DENIED,
                    controller.rejectGameRestoreOverwrite(live + 10, new DeploymentId("foreign")));
        }
    }
}
