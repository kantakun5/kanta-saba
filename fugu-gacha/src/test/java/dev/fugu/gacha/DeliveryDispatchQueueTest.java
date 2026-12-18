package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DeliveryDispatchQueueTest {
    private static final UUID PLAYER_A = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID PLAYER_B = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");

    @Test
    void firstEnqueueStartsImmediatelyAndRestQueueFifo() {
        DeliveryDispatchQueue<String> queue = new DeliveryDispatchQueue<>();
        List<String> started = new ArrayList<>();

        assertTrue(queue.enqueue(PLAYER_A, "d1"));
        started.add("d1");
        assertTrue(queue.isDispatching(PLAYER_A));
        assertFalse(queue.enqueue(PLAYER_A, "d2"));
        assertFalse(queue.enqueue(PLAYER_A, "d3"));
        assertFalse(queue.enqueue(PLAYER_A, "d4"));
        assertFalse(queue.enqueue(PLAYER_A, "d5"));
        assertEquals(4, queue.queuedCount(PLAYER_A));

        String next;
        while ((next = queue.finish(PLAYER_A)) != null) {
            started.add(next);
        }
        assertEquals(List.of("d1", "d2", "d3", "d4", "d5"), started);
        assertFalse(queue.isDispatching(PLAYER_A));
        assertEquals(0, queue.queuedCount(PLAYER_A));
        assertNull(queue.finish(PLAYER_A));
    }

    @Test
    void finishKeepsDispatchingWhileQueueNonEmpty() {
        DeliveryDispatchQueue<String> queue = new DeliveryDispatchQueue<>();
        assertTrue(queue.enqueue(PLAYER_A, "d1"));
        assertFalse(queue.enqueue(PLAYER_A, "d2"));

        assertEquals("d2", queue.finish(PLAYER_A));
        assertTrue(queue.isDispatching(PLAYER_A));

        assertNull(queue.finish(PLAYER_A));
        assertFalse(queue.isDispatching(PLAYER_A));
    }

    @Test
    void playersDoNotBlockEachOther() {
        DeliveryDispatchQueue<String> queue = new DeliveryDispatchQueue<>();
        assertTrue(queue.enqueue(PLAYER_A, "a1"));
        assertTrue(queue.enqueue(PLAYER_B, "b1"));
        assertFalse(queue.enqueue(PLAYER_A, "a2"));
        assertFalse(queue.enqueue(PLAYER_B, "b2"));

        assertEquals("a2", queue.finish(PLAYER_A));
        assertNull(queue.finish(PLAYER_A));
        assertTrue(queue.isDispatching(PLAYER_B));
        assertEquals("b2", queue.finish(PLAYER_B));
        assertNull(queue.finish(PLAYER_B));
    }

    @Test
    void finishUnknownPlayerIsNoOp() {
        DeliveryDispatchQueue<String> queue = new DeliveryDispatchQueue<>();
        assertNull(queue.finish(PLAYER_A));
        assertFalse(queue.isDispatching(PLAYER_A));
        assertEquals(0, queue.queuedCount(PLAYER_A));
        queue.release(PLAYER_A);
        assertFalse(queue.isDispatching(PLAYER_A));
    }

    @Test
    void releaseClearsQueueAndDispatching() {
        DeliveryDispatchQueue<String> queue = new DeliveryDispatchQueue<>();
        assertTrue(queue.enqueue(PLAYER_A, "d1"));
        assertFalse(queue.enqueue(PLAYER_A, "d2"));
        assertFalse(queue.enqueue(PLAYER_A, "d3"));

        queue.release(PLAYER_A);

        assertFalse(queue.isDispatching(PLAYER_A));
        assertEquals(0, queue.queuedCount(PLAYER_A));
        assertNull(queue.finish(PLAYER_A));
        // A later enqueue starts immediately again (released items stay claimable via the ledger).
        assertTrue(queue.enqueue(PLAYER_A, "d4"));
    }
}
