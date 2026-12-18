package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabState;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Snapshot invariants and TTL behaviour without a running server. */
class TabSnapshotTest {
    private static final UUID VIEWER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final UUID TARGET = UUID.fromString("00000000-0000-4000-8000-0000000000bb");
    private static final long NOW = 1_700_000_000_000L;

    private static TabSnapshot snapshotWith(TabSnapshot.Row target, long builtAt) {
        return new TabSnapshot(Map.of(target.playerId(), target), builtAt, 7L);
    }

    private static TabSnapshot.Row row(
            UUID id, boolean concealed, TabFieldValue coordinates) {
        return new TabSnapshot.Row(id, "P" + id.toString().substring(0, 4), concealed, coordinates);
    }

    @Test
    void emptySnapshotIsStaleAndHasNoRows() {
        assertTrue(TabSnapshot.EMPTY.isStale(NOW, 5_000));
        assertTrue(TabSnapshot.EMPTY.online(TARGET) == false);
        assertEquals(0, TabSnapshot.EMPTY.rows().size());
    }

    @Test
    void visibleCoordinatesGoUnknownAfterTheTtlButHiddenStaysHidden() {
        TabFieldValue visible =
                TabCoordinatePolicy.evaluate(
                        new TabCoordinatePolicy.Input(
                                false,
                                false,
                                true,
                                TabCoordinatePolicy.Mode.PUBLIC,
                                "world",
                                1,
                                2,
                                3),
                        NOW);
        TabSnapshot fresh = snapshotWith(row(TARGET, false, visible), NOW);
        assertFalse(fresh.isStale(NOW + 4_000, 5_000));
        assertEquals(TabState.VISIBLE, fresh.coordinates(TARGET, NOW + 4_000, 5_000).state());
        assertEquals(TabState.UNKNOWN, fresh.coordinates(TARGET, NOW + 6_000, 5_000).state());

        TabFieldValue hidden = TabFieldValue.hidden(TabFieldKind.COORDINATES, NOW);
        TabSnapshot stale = snapshotWith(row(TARGET, false, hidden), NOW);
        assertEquals(TabState.HIDDEN, stale.coordinates(TARGET, NOW + 6_000, 5_000).state());
    }

    @Test
    void unknownTargetCoordinatesAreUnknownNotAViewerValue() {
        TabFieldValue viewerCoords =
                TabCoordinatePolicy.evaluate(
                        new TabCoordinatePolicy.Input(
                                false,
                                false,
                                true,
                                TabCoordinatePolicy.Mode.PUBLIC,
                                "world",
                                9,
                                9,
                                9),
                        NOW);
        TabSnapshot snapshot =
                new TabSnapshot(
                        Map.of(VIEWER, row(VIEWER, false, viewerCoords)),
                        NOW,
                        1L);
        TabFieldValue target = snapshot.coordinates(TARGET, NOW, 5_000);
        assertEquals(TabState.UNKNOWN, target.state());
        assertFalse(target.hasValue());
        assertTrue(snapshot.nameOf(TARGET).isEmpty());
    }

    @Test
    void concealedRowCannotCarryCoordinates() {
        TabFieldValue visible =
                TabCoordinatePolicy.evaluate(
                        new TabCoordinatePolicy.Input(
                                false,
                                false,
                                true,
                                TabCoordinatePolicy.Mode.PUBLIC,
                                "world",
                                1,
                                2,
                                3),
                        NOW);
        assertThrows(
                IllegalArgumentException.class,
                () -> row(TARGET, true, visible));
    }

    @Test
    void futureBuiltAtIsStaleInsteadOfTrusted() {
        TabSnapshot snapshot = snapshotWith(row(TARGET, false, TabFieldValue.hidden(TabFieldKind.COORDINATES, NOW)), NOW + 60_000);
        assertTrue(snapshot.isStale(NOW, 5_000));
    }
}
