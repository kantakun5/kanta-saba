package dev.fugu.qol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChunkActivationGuardTest {

    private static ChunkActivationGuard.ChunkKey chunk(int x, int z) {
        return new ChunkActivationGuard.ChunkKey(UUID.fromString("00000000-0000-0000-0000-000000000001"), x, z);
    }

    @Test
    void resumeQueueDrainsAtMostFourPerTickInOrder() {
        var guard = new ChunkActivationGuard();
        for (int i = 0; i < 10; i++) {
            assertTrue(guard.enqueueResume(new ChunkActivationGuard.ActivationRequest("loader-" + i, chunk(i, 0), 1000L + i, 1L)));
        }
        var first = guard.drainResumeQueue();
        assertEquals(4, first.size());
        assertEquals(List.of("loader-0", "loader-1", "loader-2", "loader-3"), first.stream().map(ChunkActivationGuard.ActivationRequest::loaderId).toList());
        var second = guard.drainResumeQueue();
        assertEquals(4, second.size());
        var third = guard.drainResumeQueue();
        assertEquals(2, third.size());
        assertTrue(guard.drainResumeQueue().isEmpty());
        // duplicate enqueue rejected while queued
        assertTrue(guard.enqueueResume(new ChunkActivationGuard.ActivationRequest("dup", chunk(99, 0), 1L, 1L)));
        assertFalse(guard.enqueueResume(new ChunkActivationGuard.ActivationRequest("dup", chunk(99, 0), 2L, 1L)));
    }

    @Test
    void pendingTicketedActiveCountsStaySeparatedAndInvariantHolds() {
        var guard = new ChunkActivationGuard();
        assertTrue(guard.tryBeginPendingAsync("a", chunk(0, 0), 1L));
        assertTrue(guard.tryBeginPendingAsync("b", chunk(1, 0), 1L));
        assertEquals(2, guard.activatingPendingAsyncCount());
        assertEquals(0, guard.activatingTicketedCount());
        assertEquals(0, guard.actualPluginTickets());

        assertTrue(guard.markTicketIssued("a")); // 0->1 transition
        assertEquals(1, guard.activatingPendingAsyncCount());
        assertEquals(1, guard.activatingTicketedCount());
        assertEquals(1, guard.actualPluginTickets());
        assertTrue(guard.invariantHolds());

        assertTrue(guard.markActive("a"));
        assertEquals(1, guard.activeLoaderTickets());
        assertEquals(0, guard.activatingTicketedCount());
        assertEquals(1, guard.actualPluginTickets());
        assertEquals(1, guard.peakActiveLoaderTickets());
        assertEquals(1, guard.peakActualPluginTickets());

        assertFalse(guard.retire("missing"));
        assertTrue(guard.retire("a")); // 1->0 transition: caller would remove the Bukkit ticket
        assertEquals(0, guard.actualPluginTickets());
        assertTrue(guard.cancelPending("b"));
        assertEquals(0, guard.trackedLoaderCount());
    }

    @Test
    void referenceCountingSameChunkOnlyTransitionsOnce() {
        var guard = new ChunkActivationGuard();
        var key = chunk(3, 4);
        assertTrue(guard.acquireRef(key));
        assertFalse(guard.acquireRef(key));
        assertEquals(2, guard.refCount(key));
        assertFalse(guard.releaseRef(key));
        assertTrue(guard.releaseRef(key));
        assertEquals(0, guard.refCount(key));
        assertFalse(guard.releaseRef(key));
    }

    @Test
    void ticketCapIsTwentyFourAcrossAllPhases() {
        var guard = new ChunkActivationGuard();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < ChunkActivationGuard.MAX_TICKETS; i++) {
            String id = "loader-" + i;
            ids.add(id);
            assertTrue(guard.tryBeginPendingAsync(id, chunk(i, 0), 1L), "begin " + i);
        }
        assertEquals(ChunkActivationGuard.MAX_TICKETS, guard.activatingPendingAsyncCount());
        assertFalse(guard.tryBeginPendingAsync("one-too-many", chunk(99, 0), 1L));
        for (String id : ids) {
            assertTrue(guard.markTicketIssued(id));
            assertTrue(guard.markActive(id));
        }
        assertEquals(ChunkActivationGuard.MAX_TICKETS, guard.activeLoaderTickets());
        assertEquals(ChunkActivationGuard.MAX_TICKETS, guard.actualPluginTickets());
        assertEquals(ChunkActivationGuard.MAX_TICKETS, guard.peakActualPluginTickets());
        assertTrue(guard.invariantHolds());
        assertFalse(guard.tryBeginPendingAsync("still-too-many", chunk(100, 0), 1L));
    }

    @Test
    void sameChunkSecondLoaderIsRejectedInEveryPhase() {
        var guard = new ChunkActivationGuard();
        assertTrue(guard.tryBeginPendingAsync("a", chunk(5, 5), 1L));
        assertFalse(guard.tryBeginPendingAsync("b", chunk(5, 5), 1L), "pending loader already owns the chunk");
        assertTrue(guard.markTicketIssued("a"));
        assertFalse(guard.tryBeginPendingAsync("b", chunk(5, 5), 1L), "ticketed loader already owns the chunk");
        assertTrue(guard.markActive("a"));
        assertFalse(guard.tryBeginPendingAsync("b", chunk(5, 5), 1L), "active loader already owns the chunk");
        assertEquals(
                guard.actualPluginTickets(),
                guard.activeLoaderTickets() + guard.activatingTicketedCount());
        assertTrue(guard.invariantHolds());
        assertTrue(guard.retire("a"));
        assertTrue(guard.tryBeginPendingAsync("b", chunk(5, 5), 1L), "chunk is free again after retire");
    }

    @Test
    void drainResumeQueueIsClampedToFourPerTick() {
        var guard = new ChunkActivationGuard();
        for (int i = 0; i < 10; i++) {
            assertTrue(guard.enqueueResume(new ChunkActivationGuard.ActivationRequest("loader-" + i, chunk(i, 0), 1000L + i, 1L)));
        }
        assertEquals(4, guard.drainResumeQueue(100).size(), "explicit large limits clamp to RESUME_PER_TICK");
        assertEquals(2, guard.drainResumeQueue(2).size());
        assertTrue(guard.drainResumeQueue(0).isEmpty());
        assertTrue(guard.drainResumeQueue(-3).isEmpty());
        assertEquals(4, guard.drainResumeQueue(100).size());
    }

    @Test
    void trackedLoaderCannotEnqueueAndRetireOrCancelAlwaysDequeue() {
        var guard = new ChunkActivationGuard();
        assertTrue(guard.tryBeginPendingAsync("tracked", chunk(1, 1), 1L));
        assertFalse(
                guard.enqueueResume(new ChunkActivationGuard.ActivationRequest("tracked", chunk(1, 1), 1L, 1L)),
                "already-tracked loader must not enter the resume queue");

        // Queued first, then tracked: retire must always drop the queue entry.
        assertTrue(guard.enqueueResume(new ChunkActivationGuard.ActivationRequest("q1", chunk(2, 2), 1L, 1L)));
        assertTrue(guard.tryBeginPendingAsync("q1", chunk(2, 2), 1L));
        guard.retire("q1");
        assertFalse(guard.isQueued("q1"));
        assertEquals(0, guard.resumeQueueSize());

        // Queued first, then tracked: cancelPending must always drop the queue entry.
        assertTrue(guard.enqueueResume(new ChunkActivationGuard.ActivationRequest("q2", chunk(3, 3), 1L, 1L)));
        assertTrue(guard.tryBeginPendingAsync("q2", chunk(3, 3), 1L));
        assertTrue(guard.cancelPending("q2"));
        assertFalse(guard.isQueued("q2"));

        // cancelPending on an untracked loader still cleans a stray queue entry.
        assertTrue(guard.enqueueResume(new ChunkActivationGuard.ActivationRequest("q3", chunk(4, 4), 1L, 1L)));
        assertFalse(guard.cancelPending("q3"));
        assertFalse(guard.isQueued("q3"));
        assertTrue(guard.enqueueResume(new ChunkActivationGuard.ActivationRequest("q3", chunk(4, 4), 2L, 1L)));
    }
}
