package dev.fugu.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.state.ControlTransitionStatus;
import dev.fugu.contracts.state.ControllerDesiredState;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for W4-D fugu-controller fixes (BUG-063, BUG-064, BUG-066, BUG-142, BUG-143). */
final class ControllerWave4SafetyTest {
    @Test
    void bug063MarkTransitionRejectsStaleControlEpoch(@TempDir Path dir) {
        try (LifecycleController ctrl = new LifecycleController(dir.resolve("ctrl.db"))) {
            assertEquals(FuguErrorCode.OK, ctrl.advanceEpoch(new DeploymentId("d1"), ControllerDesiredState.ACTIVE));
            long epoch2 = ctrl.snapshot().controlEpoch();
            assertEquals(FuguErrorCode.OK, ctrl.advanceEpoch(new DeploymentId("d2"), ControllerDesiredState.MAINTENANCE));
            long epoch3 = ctrl.snapshot().controlEpoch();

            // Stale epoch2 update must fail with STALE_CONTROL_EPOCH and leave epoch3 untouched.
            assertEquals(
                    FuguErrorCode.STALE_CONTROL_EPOCH,
                    ctrl.markTransition(epoch2, ControlTransitionStatus.ACTIVE_READY));
            assertEquals(ControlTransitionStatus.REQUESTED, ctrl.snapshot().transitionStatus());

            // Matching epoch3 update succeeds.
            assertEquals(
                    FuguErrorCode.OK,
                    ctrl.markTransition(epoch3, ControlTransitionStatus.MAINTENANCE_READY));
            assertEquals(ControlTransitionStatus.MAINTENANCE_READY, ctrl.snapshot().transitionStatus());
        }
    }

    @Test
    void bug064ConcurrentAdvanceEpochIsThreadSafe(@TempDir Path dir) throws Exception {
        try (LifecycleController ctrl = new LifecycleController(dir.resolve("conc.db"))) {
            ExecutorService pool = Executors.newFixedThreadPool(4);
            try {
                List<Callable<FuguErrorCode>> tasks = new ArrayList<>();
                for (int i = 0; i < 20; i++) {
                    final int idx = i;
                    tasks.add(() -> ctrl.advanceEpoch(new DeploymentId("d-" + idx), ControllerDesiredState.ACTIVE));
                }
                for (Future<FuguErrorCode> f : pool.invokeAll(tasks)) {
                    assertEquals(FuguErrorCode.OK, f.get());
                }
                assertEquals(21L, ctrl.snapshot().controlEpoch());
                assertEquals(21L, ctrl.snapshot().highWatermark());
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void bug066PartiallySeededDbRepairsWatermarkIdempotently(@TempDir Path dir) throws Exception {
        Path db = dir.resolve("half-seed.db");
        try (LifecycleController ctrl = new LifecycleController(db)) {
            assertEquals(1L, ctrl.snapshot().controlEpoch());
        }
        // Simulate crash leaving controller_state present but watermark row missing.
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement st = c.createStatement()) {
            st.execute("DELETE FROM controller_epoch_watermark");
        }
        // Reopening must repair watermark idempotently instead of throwing 'controller_state missing'.
        try (LifecycleController ctrl = new LifecycleController(db)) {
            assertEquals(1L, ctrl.snapshot().controlEpoch());
            assertEquals(1L, ctrl.snapshot().highWatermark());
        }
    }

    @Test
    void bug142And143DesiredStateSnapshotAtomicWriteAndStrictIntegerEpoch(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("desired-state.json");
        var snap =
                new DesiredStateSnapshot.Snapshot(
                        new DeploymentId("dep-1"), 2L, ControllerDesiredState.ACTIVE);
        DesiredStateSnapshot.write(file, snap);
        var loaded = DesiredStateSnapshot.load(file);
        assertTrue(loaded.ok());
        assertEquals(2L, loaded.snapshot().orElseThrow().controlEpoch());

        // Decimal epoch 1.9 must be rejected, not truncated to 1.
        Path badDecimal = dir.resolve("bad-decimal.json");
        Files.writeString(
                badDecimal,
                "{\"deploymentId\":\"dep-1\",\"controlEpoch\":1.9,\"desiredState\":\"ACTIVE\"}",
                StandardCharsets.UTF_8);
        assertFalse(DesiredStateSnapshot.load(badDecimal).ok());

        // String epoch "2" must be rejected.
        Path badString = dir.resolve("bad-str.json");
        Files.writeString(
                badString,
                "{\"deploymentId\":\"dep-1\",\"controlEpoch\":\"2\",\"desiredState\":\"ACTIVE\"}",
                StandardCharsets.UTF_8);
        assertFalse(DesiredStateSnapshot.load(badString).ok());
    }
}
