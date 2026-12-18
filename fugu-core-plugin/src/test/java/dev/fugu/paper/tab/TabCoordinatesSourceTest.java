package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabQuery;
import dev.fugu.api.tab.TabState;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Coordinate provider: snapshot-only, TTL-safe, target-only. */
class TabCoordinatesSourceTest {
    private static final UUID VIEWER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final UUID TARGET = UUID.fromString("00000000-0000-4000-8000-0000000000bb");
    private static final long TTL = 5_000L;

    private static TabSnapshot snapshot(boolean concealed) {
        long now = System.currentTimeMillis();
        return new TabSnapshot(
                Map.of(
                        TARGET,
                        new TabSnapshot.Row(
                                TARGET,
                                "Target",
                                concealed,
                                concealed
                                        ? TabFieldValue.hidden(TabFieldKind.COORDINATES, now)
                                        : TabFieldValue.visibleText(
                                                TabFieldKind.COORDINATES, "world 1 2 3", now))),
                now,
                1L);
    }

    private static TabFieldValue coords(TabCoordinatesSource source) {
        return source.read(new TabQuery(VIEWER, TARGET))
                .field(TabFieldKind.COORDINATES)
                .orElseThrow();
    }

    @Test
    void aFreshSnapshotIsServedFromMemory() {
        TabCoordinatesSource source = new TabCoordinatesSource(() -> snapshot(false), TTL);
        TabFieldValue value = coords(source);
        assertEquals(TabState.VISIBLE, value.state());
        assertEquals("world 1 2 3", value.textValue());
    }

    @Test
    void aStaleSnapshotBecomesUnknownInsteadOfShowingAnOldPosition() {
        long old = System.currentTimeMillis() - (TTL + 1_000L);
        TabSnapshot stale =
                new TabSnapshot(
                        Map.of(
                                TARGET,
                                new TabSnapshot.Row(
                                        TARGET,
                                        "Target",
                                        false,
                                        TabFieldValue.visibleText(
                                                TabFieldKind.COORDINATES, "world 1 2 3", old))),
                        old,
                        1L);
        TabCoordinatesSource source = new TabCoordinatesSource(() -> stale, TTL);
        TabFieldValue value = coords(source);
        assertEquals(TabState.UNKNOWN, value.state());
        assertFalse(value.hasValue());
    }

    @Test
    void hiddenStaysHiddenAndCarriesNoValue() {
        TabCoordinatesSource source = new TabCoordinatesSource(() -> snapshot(true), TTL);
        TabFieldValue value = coords(source);
        assertEquals(TabState.HIDDEN, value.state());
        assertFalse(value.hasValue());
    }

    @Test
    void unknownTargetIsUnknownNeverTheViewerValue() {
        TabCoordinatesSource source =
                new TabCoordinatesSource(() -> TabSnapshot.EMPTY, TTL);
        assertEquals(TabState.UNKNOWN, coords(source).state());
    }

    @Test
    void aBrokenSnapshotViewDegradesToUnavailable() {
        TabCoordinatesSource source =
                new TabCoordinatesSource(
                        () -> {
                            throw new IllegalStateException("snapshot unavailable");
                        },
                        TTL);
        TabFieldValue value = coords(source);
        assertEquals(TabState.UNAVAILABLE, value.state());
        assertFalse(value.hasValue());
    }
}
