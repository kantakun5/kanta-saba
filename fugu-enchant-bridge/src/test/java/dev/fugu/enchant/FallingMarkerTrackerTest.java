package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * B-131 S4/S5: the source->air event must not delete the placed marker; the landing event moves it,
 * and the following entity removal must keep the landing marker. Natural falling blocks never get a
 * marker.
 */
final class FallingMarkerTrackerTest {
    private static final String SRC = "w:34:102:-36";
    private static final String DST = "w:34:100:-36";

    @Test
    void sourceClearingKeepsMarkerUntilLanding() {
        PlacedBlockTracker markers = new PlacedBlockTracker(16);
        markers.add(SRC);
        FallingMarkerTracker falling = new FallingMarkerTracker(markers);
        UUID id = UUID.randomUUID();

        // Event #1: source block turns to air (origin still null).
        falling.noteSource(id, SRC);
        assertTrue(markers.contains(SRC), "source event must not delete the marker");
        assertEquals(1, falling.pendingSources());

        // Event #2: landing event with the real origin.
        falling.land(id, SRC, DST);
        assertFalse(markers.contains(SRC));
        assertTrue(markers.contains(DST), "landing must own the marker");

        // Entity removal after landing must not remove the landing marker.
        falling.remove(id, SRC);
        assertTrue(markers.contains(DST), "landing marker must survive entity removal");
        assertEquals(0, falling.pendingSources());
        assertEquals(0, falling.landedCount());
    }

    @Test
    void landingUsesRecordedSourceWhenOriginIsNull() {
        PlacedBlockTracker markers = new PlacedBlockTracker(16);
        markers.add(SRC);
        FallingMarkerTracker falling = new FallingMarkerTracker(markers);
        UUID id = UUID.randomUUID();

        falling.noteSource(id, SRC);
        falling.land(id, null, DST);

        assertFalse(markers.contains(SRC));
        assertTrue(markers.contains(DST));
    }

    @Test
    void failedFallRemovesSourceMarker() {
        PlacedBlockTracker markers = new PlacedBlockTracker(16);
        markers.add(SRC);
        FallingMarkerTracker falling = new FallingMarkerTracker(markers);
        UUID id = UUID.randomUUID();

        falling.noteSource(id, SRC);
        falling.remove(id, SRC);

        assertFalse(markers.contains(SRC), "a dead falling block must not leave its stale marker");
        assertEquals(0, falling.pendingSources());
        assertEquals(0, falling.landedCount());
    }

    @Test
    void removalFallsBackToTheEntityOriginWhenSourceEventWasMissed() {
        PlacedBlockTracker markers = new PlacedBlockTracker(16);
        markers.add(SRC);
        FallingMarkerTracker falling = new FallingMarkerTracker(markers);

        falling.remove(UUID.randomUUID(), SRC);

        assertFalse(markers.contains(SRC));
    }

    @Test
    void naturalFallingBlockNeverMintsAMarker() {
        PlacedBlockTracker markers = new PlacedBlockTracker(16);
        FallingMarkerTracker falling = new FallingMarkerTracker(markers);
        UUID id = UUID.randomUUID();

        // Natural sand: no source marker, landing must not create one.
        falling.land(id, SRC, DST);
        assertFalse(markers.contains(DST));
        assertEquals(0, markers.size());

        // And its removal must not touch any unrelated marker.
        markers.add(SRC);
        falling.remove(id, SRC);
        assertTrue(markers.contains(SRC));
    }

    @Test
    void multipleFallingBlocksKeepIndependentMarkers() {
        PlacedBlockTracker markers = new PlacedBlockTracker(16);
        String src1 = "w:34:102:-40";
        String dst1 = "w:34:100:-40";
        String src2 = "w:35:102:-40";
        String dst2 = "w:35:100:-40";
        markers.add(src1);
        markers.add(src2);
        FallingMarkerTracker falling = new FallingMarkerTracker(markers);
        UUID id1 = UUID.randomUUID();
        UUID id2 = UUID.randomUUID();

        falling.noteSource(id1, src1);
        falling.noteSource(id2, src2);
        falling.land(id1, src1, dst1);
        falling.land(id2, src2, dst2);
        falling.remove(id1, src1);
        falling.remove(id2, src2);

        assertTrue(markers.contains(dst1));
        assertTrue(markers.contains(dst2));
        assertFalse(markers.contains(src1));
        assertFalse(markers.contains(src2));
    }

    @Test
    void sourceEventAfterLandingIsIgnored() {
        PlacedBlockTracker markers = new PlacedBlockTracker(16);
        markers.add(SRC);
        FallingMarkerTracker falling = new FallingMarkerTracker(markers);
        UUID id = UUID.randomUUID();

        falling.land(id, SRC, DST);
        falling.noteSource(id, SRC); // late/duplicate source event
        falling.remove(id, SRC);

        assertTrue(markers.contains(DST));
        assertEquals(0, falling.pendingSources());
    }
}
