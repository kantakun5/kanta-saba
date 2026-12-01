package dev.fugu.companion.fabric.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.fabric.client.jukebox.JukeboxVolumeSync;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import org.junit.jupiter.api.Test;

class JukeboxVolumeSyncTest {
    private record Sent(long seq, double own, double others) {}

    @Test
    void helloGateBlocksPreHelloSendsAndPreventsFeedbackLoop() {
        JukeboxVolumeController ctrl = new JukeboxVolumeController(75L);
        List<Sent> sent = new ArrayList<>();
        ctrl.setSender((seq, own, others) -> sent.add(new Sent(seq, own, others)));

        // Simulate an OptionInstance/UI slider whose callback re-enters setLocalOwnVolume when synced
        ctrl.addListener(
                (own, others, fromServer) -> {
                    // Re-entrant UI update MUST be suppressed (zero feedback loop)
                    boolean accepted = ctrl.setLocalOwnVolume(own, 1000L);
                    assertFalse(accepted, "Re-entrant listener callback must not re-emit local change");
                });

        // Before HELLO_ACK: local edits apply locally but do NOT send over network
        assertTrue(ctrl.isAwaitingHello());
        ctrl.setLocalOwnVolume(0.4, 100L);
        assertEquals(0.4, ctrl.ownVolume(), 1e-9);
        assertTrue(sent.isEmpty(), "No VOLUME_UPDATE allowed before HELLO_ACK");

        // HELLO_ACK unlocks transport and pushes authoritative values with zero echo
        ctrl.onHelloAck(1L, 5L, 0.8, 0.6);
        assertFalse(ctrl.isAwaitingHello());
        assertEquals(0.8, ctrl.ownVolume(), 1e-9);
        assertEquals(0.6, ctrl.othersVolume(), 1e-9);
        assertTrue(sent.isEmpty(), "HELLO_ACK must not echo VOLUME_UPDATE");
    }

    @Test
    void coalescesRapidEditsDropsStaleSyncAndFlushesFinalValue() {
        JukeboxVolumeController ctrl = new JukeboxVolumeController(75L);
        List<Sent> sent = new ArrayList<>();
        ctrl.setSender((seq, own, others) -> sent.add(new Sent(seq, own, others)));
        ctrl.onHelloAck(2L, 10L, 1.0, 0.7);

        // First edit emits immediately (seq=1)
        ctrl.setLocalOwnVolume(0.9, 1000L);
        assertEquals(1, sent.size());
        assertEquals(1L, sent.get(0).seq());
        assertEquals(0.9, sent.get(0).own(), 1e-9);

        // Rapid edits inside 75ms coalesce window do not spam packets
        ctrl.setLocalOwnVolume(0.8, 1020L);
        ctrl.setLocalOwnVolume(0.55, 1040L);
        assertEquals(1, sent.size());
        assertTrue(ctrl.isDirty());

        // Wrong epoch & stale revision are rejected
        assertFalse(ctrl.onServerSync(1L, 11L, 1L, 0.2, 0.2));
        assertFalse(ctrl.onServerSync(2L, 9L, 1L, 0.2, 0.2));
        // Delayed ACK for seq=1 while local dirty edit is pending must NOT clobber 0.55
        assertFalse(ctrl.onServerSync(2L, 11L, 1L, 0.9, 0.7));
        assertEquals(0.55, ctrl.ownVolume(), 1e-9);

        // Flush after 75ms emits final coalesced value (seq=2)
        ctrl.tickFlush(1080L);
        assertEquals(2, sent.size());
        assertEquals(2L, sent.get(1).seq());
        assertEquals(0.55, sent.get(1).own(), 1e-9);

        // Authoritative sync matching seq=2 is accepted
        assertTrue(ctrl.onServerSync(2L, 12L, 2L, 0.55, 0.7));
        // Subsequent server-side /jb volume update applies cleanly
        assertTrue(ctrl.onServerSync(2L, 13L, 0L, 0.35, 0.25));
        assertEquals(0.35, ctrl.ownVolume(), 1e-9);
        assertEquals(0.25, ctrl.othersVolume(), 1e-9);
    }

    @Test
    void masterZeroAlwaysMutesAndDisconnectReengagesHelloGate() {
        JukeboxVolumeController ctrl = new JukeboxVolumeController(75L);
        List<Sent> sent = new ArrayList<>();
        ctrl.setSender((seq, own, others) -> sent.add(new Sent(seq, own, others)));
        ctrl.onHelloAck(1L, 1L, 1.0, 0.8);

        assertEquals(0.0, ctrl.computeFinalGain(0.0, true, 1.0, 1.0), 1e-12);
        assertEquals(0.0, ctrl.computeFinalGain(0.0, false, 1.0, 1.0), 1e-12);
        assertEquals(0.0, ctrl.computeFinalGain(1.0, 0.0, true, 1.0, 1.0), 1e-12);
        assertEquals(0.4, ctrl.computeFinalGain(0.5, false, 1.0, 1.0), 1e-9);

        ctrl.onDisconnect();
        assertTrue(ctrl.isAwaitingHello());
        ctrl.setLocalOthersVolume(0.2, 2000L);
        assertTrue(sent.isEmpty(), "No packet sent after disconnect");
    }

    @Test
    void deferredUiSyncCoalescesAndReadsLatestControllerValuesWithoutStaleOverwrite() {
        record Applied(double own, double others) {}
        Queue<Runnable> uiQueue = new ArrayDeque<>();
        List<Applied> applied = new ArrayList<>();
        JukeboxVolumeSync.setTestHooks(uiQueue::add, (own, others) -> applied.add(new Applied(own, others)));
        try {
            JukeboxVolumeController ctrl = new JukeboxVolumeController(75L);
            JukeboxVolumeSync.bind(ctrl, null);
            ctrl.setSender((seq, own, others) -> {});
            assertEquals(1, uiQueue.size(), "Initial bind should schedule one UI sync");
            uiQueue.poll().run();
            applied.clear();

            // Server HELLO_ACK arrives off-thread with (0.30, 0.40), queuing one deferred UI apply
            ctrl.onHelloAck(1L, 1L, 0.30, 0.40);
            assertEquals(1, uiQueue.size(), "Off-thread sync should queue one deferred UI job");

            // Before the queued UI job runs, newer local updates arrive -> coalesced, no extra jobs queued
            ctrl.setLocalOwnVolume(0.85, 1000L);
            ctrl.setLocalOthersVolume(0.25, 1010L);
            assertEquals(1, uiQueue.size(), "Pending UI sync must coalesce into a single queued job");

            // User drags slider from UI while the earlier deferred job is still queued
            JukeboxVolumeSync.setOwnVolumeFromUi(0.92);
            assertEquals(0.92, ctrl.ownVolume(), 1e-9);
            assertEquals(1, uiQueue.size(), "Still coalesced while deferred job is pending");

            // Deferred job runs on client thread: MUST read latest (0.92, 0.25), NOT stale (0.30, 0.40)
            uiQueue.poll().run();
            assertEquals(1, applied.size());
            assertEquals(0.92, applied.get(0).own(), 1e-9);
            assertEquals(0.25, applied.get(0).others(), 1e-9);
            assertEquals(0.92, ctrl.ownVolume(), 1e-9);
            assertEquals(0.25, ctrl.othersVolume(), 1e-9);

            // After flush clears uiSyncPending, subsequent updates schedule a fresh deferred sync
            ctrl.forceFlush(1100L);
            assertTrue(ctrl.onServerSync(1L, 2L, ctrl.pendingSeq(), 0.92, 0.25));
            assertTrue(ctrl.onServerSync(1L, 3L, 0L, 0.60, 0.50));
            assertEquals(1, uiQueue.size(), "Next update after flush should schedule a new UI sync");
            uiQueue.poll().run();
            assertEquals(2, applied.size());
            assertEquals(0.60, applied.get(1).own(), 1e-9);
            assertEquals(0.50, applied.get(1).others(), 1e-9);
        } finally {
            JukeboxVolumeSync.setTestHooks(null, null);
        }
    }
}
