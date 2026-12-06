package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** B-131: an explosion batch is queued once and drained once on the following tick. */
final class ExplosionDropQueueTest {
    @Test
    void oneSnapshotCanBeQueuedOnlyOnce() {
        ExplosionDropQueue<String> queue = new ExplosionDropQueue<>();
        assertTrue(queue.offer("w:1:2:3", "dirt"));
        assertFalse(queue.offer("w:1:2:3", "duplicate"));
        assertEquals(1, queue.size());
        assertTrue(queue.contains("w:1:2:3"));
        assertFalse(queue.offer(null, "x"));
        assertFalse(queue.offer("", "x"));
    }

    @Test
    void drainReturnsTheBatchOnceAndClears() {
        ExplosionDropQueue<String> queue = new ExplosionDropQueue<>();
        queue.offer("a", "left");
        queue.offer("b", "right");
        List<String> first = queue.drain();
        assertEquals(2, first.size());
        assertEquals(0, queue.size());
        assertTrue(queue.drain().isEmpty());
        // A later explosion may queue the same key again as a new event.
        assertTrue(queue.offer("a", "again"));
    }
}
