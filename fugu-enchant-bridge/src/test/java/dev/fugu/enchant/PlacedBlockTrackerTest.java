package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** B-131 Silk: movement transfers the placed marker, absent sources never mint one. */
final class PlacedBlockTrackerTest {
    @Test
    void addRemoveContains() {
        PlacedBlockTracker tracker = new PlacedBlockTracker(8);
        assertTrue(tracker.add("w:1:2:3"));
        assertTrue(tracker.contains("w:1:2:3"));
        assertTrue(tracker.remove("w:1:2:3"));
        assertFalse(tracker.contains("w:1:2:3"));
        assertFalse(tracker.remove("w:1:2:3"));
        assertFalse(tracker.add(null));
    }

    @Test
    void transferMovesOnlyTrackedSource() {
        PlacedBlockTracker tracker = new PlacedBlockTracker(8);
        tracker.add("w:0:64:0");
        assertTrue(tracker.transfer("w:0:64:0", "w:0:10:0"));
        assertFalse(tracker.contains("w:0:64:0"));
        assertTrue(tracker.contains("w:0:10:0"));

        // Natural block: no old marker, so no new marker is created.
        assertFalse(tracker.transfer("w:5:64:5", "w:5:60:5"));
        assertFalse(tracker.contains("w:5:60:5"));
        assertFalse(tracker.transfer("w:1:1:1", "w:1:1:1"));
    }

    @Test
    void transferAllHandlesPistonChainsWithoutLosingOtherMarkers() {
        PlacedBlockTracker tracker = new PlacedBlockTracker(16);
        tracker.add("w:0:64:0");
        tracker.add("w:1:64:0");
        tracker.add("w:9:64:9"); // not moved
        // A two-block chain: x=0 -> x=1, x=1 -> x=2.
        tracker.transferAll(
                Map.of(
                        "w:0:64:0", "w:1:64:0",
                        "w:1:64:0", "w:2:64:0"));
        assertFalse(tracker.contains("w:0:64:0"));
        // The block from x=0 now lives at x=1; the block from x=1 now lives at x=2.
        assertTrue(tracker.contains("w:1:64:0"));
        assertTrue(tracker.contains("w:2:64:0"));
        assertTrue(tracker.contains("w:9:64:9"));
        assertEquals(3, tracker.size());
    }

    @Test
    void transferAllIgnoresUntrackedSources() {
        PlacedBlockTracker tracker = new PlacedBlockTracker(8);
        tracker.add("w:1:64:1");
        tracker.transferAll(Map.of("w:2:64:2", "w:3:64:3"));
        assertTrue(tracker.contains("w:1:64:1"));
        assertEquals(1, tracker.size());
    }

    @Test
    void sizeCeilingClearsInsteadOfGrowing() {
        PlacedBlockTracker tracker = new PlacedBlockTracker(2);
        tracker.add("a");
        tracker.add("b");
        tracker.add("c");
        assertEquals(1, tracker.size());
        assertTrue(tracker.contains("c"));
    }
}
