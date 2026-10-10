package dev.fugu.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.controller.ControllerStore;
import org.junit.jupiter.api.Test;

class RestoreAndFaultHelpersTest {
    @Test
    void restoreRehearsalRefusesGameEvidenceAndBumpsEpoch() {
        try (ControllerStore store = ControllerStore.openInMemory()) {
            store.nextEpoch();
            store.nextEpoch();
            RestoreRehearsal.RehearsalReport report =
                    new RestoreRehearsal()
                            .rehearse(store, new RestoreRehearsal.BackupEpochEvidence(1L, "cold-backup-epoch-a"));
            assertTrue(report.refusedGameRestore());
            assertEquals(2L, report.liveEpochBefore());
            assertTrue(report.liveEpochAfter() > report.liveEpochBefore());
            assertTrue(report.liveEpochAfter() > 1L);
        }
    }

    @Test
    void faultHelpersControlPlayerdataAndCrashInjection() {
        FaultHelpers faults = new FaultHelpers();
        assertTrue(faults.playerdataSaveObserved());
        faults.injectSkipPlayerdataSave(true);
        assertFalse(faults.playerdataSaveObserved());
        faults.injectCrashBeforeCommit(true);
        assertThrows(
                FaultHelpers.SimulatedCrashException.class, () -> faults.beforeCommitCheckpoint("claim"));
    }
}
