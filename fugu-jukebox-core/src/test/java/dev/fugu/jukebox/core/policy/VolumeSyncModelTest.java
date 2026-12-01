package dev.fugu.jukebox.core.policy;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class VolumeSyncModelTest {

    @Test
    void helloGateBlocksOutgoingEditsUntilAck() {
        VolumeSyncModel model = new VolumeSyncModel();
        assertTrue(model.isAwaitingHello());

        // Pre-HELLO edits update local state immediately but emit no network packet
        assertTrue(model.onLocalChange(0.5, 0.4, 1000L).isEmpty());
        assertEquals(0.5, model.ownVolume(), 1e-9);
        assertTrue(model.flush(2000L).isEmpty());
        assertEquals(0L, model.pendingSeq());

        // Stale sync before HELLO ignored
        assertFalse(model.onServerSync(1L, 1L, 0L, 0.9, 0.9));

        // HELLO_ACK initializes authoritative snapshot
        model.onHelloAck(1L, 5L, 0.8, 0.6);
        assertFalse(model.isAwaitingHello());
        assertEquals(0.8, model.ownVolume(), 1e-9);
        assertEquals(0.6, model.othersVolume(), 1e-9);
        assertEquals(5L, model.serverRevision());
    }

    @Test
    void coalescesRapidEditsOver75msWindowAndFlushesFinalValue() {
        VolumeSyncModel model = new VolumeSyncModel(75L);
        model.onHelloAck(1L, 1L, 1.0, 0.7);

        // First edit emits immediately
        Optional<VolumeSyncModel.PendingUpdate> u1 = model.onLocalChange(0.9, 0.7, 1000L);
        assertTrue(u1.isPresent());
        assertEquals(1L, u1.get().seq());
        assertEquals(0.9, u1.get().ownVolume(), 1e-9);

        // Rapid slider drags within 75ms are coalesced
        assertTrue(model.onLocalChange(0.8, 0.7, 1020L).isEmpty());
        assertTrue(model.onLocalChange(0.7, 0.6, 1040L).isEmpty());
        assertTrue(model.onLocalChange(0.65, 0.55, 1060L).isEmpty());
        assertEquals(0.65, model.ownVolume(), 1e-9);
        assertEquals(0.55, model.othersVolume(), 1e-9);

        // Flush before window elapsed returns empty
        assertTrue(model.flush(1070L).isEmpty());

        // Flush at >= 75ms emits the coalesced latest values
        Optional<VolumeSyncModel.PendingUpdate> u2 = model.flush(1075L);
        assertTrue(u2.isPresent());
        assertEquals(2L, u2.get().seq());
        assertEquals(0.65, u2.get().ownVolume(), 1e-9);
        assertEquals(0.55, u2.get().othersVolume(), 1e-9);
        assertFalse(model.isDirty());
    }

    @Test
    void suppressesEchoWhileNewerLocalEditInFlightAndRejectsStaleRevisionOrEpoch() {
        VolumeSyncModel model = new VolumeSyncModel(75L);
        model.onHelloAck(2L, 10L, 1.0, 0.7);

        VolumeSyncModel.PendingUpdate u1 = model.onLocalChange(0.5, 0.7, 1000L).orElseThrow();
        assertEquals(1L, u1.seq());

        // Newer edit sent before u1 ACK returns
        VolumeSyncModel.PendingUpdate u2 = model.onLocalChange(0.3, 0.7, 1100L).orElseThrow();
        assertEquals(2L, u2.seq());

        // Delayed echo ACK for seq 1 arrives -> MUST NOT revert local volume to 0.5
        assertFalse(model.onServerSync(2L, 11L, 1L, 0.5, 0.7));
        assertEquals(0.3, model.ownVolume(), 1e-9);
        assertEquals(11L, model.serverRevision());

        // Wrong epoch dropped
        assertFalse(model.onServerSync(1L, 99L, 2L, 0.9, 0.9));
        assertEquals(0.3, model.ownVolume(), 1e-9);

        // Stale revision dropped
        assertFalse(model.onServerSync(2L, 10L, 2L, 0.9, 0.9));
        assertEquals(0.3, model.ownVolume(), 1e-9);

        // ACK for latest seq 2 accepted
        assertTrue(model.onServerSync(2L, 12L, 2L, 0.3, 0.7));
        assertEquals(0.3, model.ownVolume(), 1e-9);

        // Subsequent external /jb volume server push (ackSeq=0) applies cleanly
        assertTrue(model.onServerSync(2L, 13L, 0L, 0.45, 0.25));
        assertEquals(0.45, model.ownVolume(), 1e-9);
        assertEquals(0.25, model.othersVolume(), 1e-9);
    }

    @Test
    void masterZeroAlwaysMutesAllPaths() {
        assertEquals(0.0, VolumeSyncModel.computeFinalGain(0.0, true, 1.0, 1.0, 1.0, 1.0), 1e-12);
        assertEquals(0.0, VolumeSyncModel.computeFinalGain(0.0, false, 1.0, 1.0, 1.0, 1.0), 1e-12);
        assertEquals(0.0, VolumeSyncModel.computeFinalGain(-0.5, true, 1.0, 1.0, 1.0, 1.0), 1e-12);
        assertEquals(0.0, VolumeSyncModel.computeFinalGain(Double.NaN, true, 1.0, 1.0, 1.0, 1.0), 1e-12);

        assertEquals(0.24, VolumeSyncModel.computeFinalGain(0.8, true, 0.6, 0.2, 0.5, 1.0), 1e-9);
        assertEquals(0.08, VolumeSyncModel.computeFinalGain(0.8, false, 0.6, 0.2, 0.5, 1.0), 1e-9);
    }
}
