package dev.fugu.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.state.ControllerDesiredState;
import org.junit.jupiter.api.Test;

class ControllerStoreTest {
    @Test
    void epochIsMonotonic() {
        try (ControllerStore store = ControllerStore.openInMemory()) {
            assertEquals(0L, store.epochHighWatermark());
            long e1 = store.nextEpoch();
            long e2 = store.nextEpoch();
            assertEquals(1L, e1);
            assertEquals(2L, e2);
            assertEquals(2L, store.epochHighWatermark());
            assertTrue(e2 > e1);
        }
    }

    @Test
    void refusesGameRestoreEvidence() {
        try (ControllerStore store = ControllerStore.openInMemory()) {
            store.setDesiredState(ControllerDesiredState.MAINTENANCE, new DeploymentId("dep-1"));
            assertThrows(UnsupportedOperationException.class, store::refuseApplyGameRestoreEvidence);
        }
    }
}
