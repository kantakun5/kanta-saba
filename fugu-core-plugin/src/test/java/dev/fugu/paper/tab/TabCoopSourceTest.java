package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabQuery;
import dev.fugu.api.tab.TabState;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** B-215 co-op provider: same public world only, protecting vanish/spectator/private worlds. */
class TabCoopSourceTest {
    private static final UUID VIEWER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final UUID TARGET = UUID.fromString("00000000-0000-4000-8000-0000000000bb");
    private static final long TTL = 5_000L;

    private static TabSnapshot.Row row(UUID id, boolean concealed, String publicWorld) {
        // Production rows: coordinates are VISIBLE exactly when a public world is published.
        return row(id, concealed, publicWorld, !concealed && publicWorld != null);
    }

    private static TabSnapshot.Row row(
            UUID id, boolean concealed, String publicWorld, boolean coordsVisible) {
        long now = System.currentTimeMillis();
        String coords = coordsVisible ? (publicWorld != null ? publicWorld : "world") + " 0 64 0" : null;
        return new TabSnapshot.Row(
                id,
                "P" + id.toString().substring(0, 4),
                concealed,
                coords == null
                        ? TabFieldValue.hidden(TabFieldKind.COORDINATES, now)
                        : TabFieldValue.visibleText(TabFieldKind.COORDINATES, coords, now),
                publicWorld);
    }

    private static TabFieldValue read(TabSnapshot snapshot, UUID viewer, UUID target) {
        TabCoopSource source = new TabCoopSource(() -> snapshot, TTL);
        return source.read(new TabQuery(viewer, target))
                .field(TabFieldKind.COOP)
                .orElseThrow();
    }

    @Test
    void samePublicWorldShowsSameWorld() {
        long now = System.currentTimeMillis();
        TabSnapshot snapshot =
                new TabSnapshot(
                        Map.of(
                                VIEWER, row(VIEWER, false, "world"),
                                TARGET, row(TARGET, false, "world")),
                        now,
                        1L);

        TabFieldValue value = read(snapshot, VIEWER, TARGET);
        assertEquals(TabState.VISIBLE, value.state());
        assertEquals(TabCoopSource.SAME_WORLD, value.textValue());
    }

    @Test
    void differentPublicWorldIsUnknownAndHiddenFromDisplay() {
        long now = System.currentTimeMillis();
        TabSnapshot snapshot =
                new TabSnapshot(
                        Map.of(
                                VIEWER, row(VIEWER, false, "world"),
                                TARGET, row(TARGET, false, "world_resource")),
                        now,
                        1L);

        TabFieldValue value = read(snapshot, VIEWER, TARGET);
        assertEquals(TabState.UNKNOWN, value.state());
        assertFalse(value.hasValue());
    }

    @Test
    void privateWorldTargetOrViewerIsUnknown() {
        long now = System.currentTimeMillis();
        TabSnapshot targetPrivate =
                new TabSnapshot(
                        Map.of(
                                VIEWER, row(VIEWER, false, "world"),
                                TARGET, row(TARGET, false, null)),
                        now,
                        1L);
        assertEquals(TabState.UNKNOWN, read(targetPrivate, VIEWER, TARGET).state());

        TabSnapshot viewerPrivate =
                new TabSnapshot(
                        Map.of(
                                VIEWER, row(VIEWER, false, null),
                                TARGET, row(TARGET, false, "world")),
                        now,
                        1L);
        assertEquals(TabState.UNKNOWN, read(viewerPrivate, VIEWER, TARGET).state());
    }

    @Test
    void hiddenCoordsOptOutIsUnknownEvenIfAWorldNameIsPresent() {
        long now = System.currentTimeMillis();
        // A HIDDEN/PARTY coordinate opt-out publishes no public world in production; even if a
        // stale/foreign row carries one, co-op must stay UNKNOWN rather than SAME_WORLD.
        TabSnapshot targetHidden =
                new TabSnapshot(
                        Map.of(
                                VIEWER, row(VIEWER, false, "world"),
                                TARGET, row(TARGET, false, "world", false)),
                        now,
                        1L);
        assertEquals(TabState.UNKNOWN, read(targetHidden, VIEWER, TARGET).state());

        TabSnapshot viewerHidden =
                new TabSnapshot(
                        Map.of(
                                VIEWER, row(VIEWER, false, "world", false),
                                TARGET, row(TARGET, false, "world")),
                        now,
                        1L);
        assertEquals(TabState.UNKNOWN, read(viewerHidden, VIEWER, TARGET).state());
    }

    @Test
    void concealedTargetIsHiddenAndCannotCarryPublicWorld() {
        long now = System.currentTimeMillis();
        TabSnapshot snapshot =
                new TabSnapshot(
                        Map.of(
                                VIEWER, row(VIEWER, false, "world"),
                                TARGET, row(TARGET, true, null)),
                        now,
                        1L);

        TabFieldValue value = read(snapshot, VIEWER, TARGET);
        assertEquals(TabState.HIDDEN, value.state());
        assertFalse(value.hasValue());

        assertThrows(
                IllegalArgumentException.class,
                () -> row(TARGET, true, "world"));
    }

    @Test
    void selfQueryIsUnknown() {
        long now = System.currentTimeMillis();
        TabSnapshot snapshot =
                new TabSnapshot(Map.of(VIEWER, row(VIEWER, false, "world")), now, 1L);
        assertEquals(TabState.UNKNOWN, read(snapshot, VIEWER, VIEWER).state());
    }

    @Test
    void staleSnapshotIsUnknown() {
        long old = System.currentTimeMillis() - (TTL + 1_000L);
        TabSnapshot snapshot =
                new TabSnapshot(
                        Map.of(
                                VIEWER, row(VIEWER, false, "world"),
                                TARGET, row(TARGET, false, "world")),
                        old,
                        1L);
        assertEquals(TabState.UNKNOWN, read(snapshot, VIEWER, TARGET).state());
    }
}
