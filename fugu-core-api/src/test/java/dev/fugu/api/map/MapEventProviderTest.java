package dev.fugu.api.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class MapEventProviderTest {
    private static MapEventProvider.MapEventMarker marker(
            double x, double y, double z, double radius) {
        return new MapEventProvider.MapEventMarker(
                "evt-1",
                MapEventProvider.MapEventCategory.FISHING,
                "Fishing spot",
                "desc",
                "world",
                x,
                y,
                z,
                radius,
                1_000L,
                2_000L,
                true);
    }

    @Test
    void categoryEnumShape() {
        assertEquals(4, MapEventProvider.MapEventCategory.values().length);
        assertEquals(
                MapEventProvider.MapEventCategory.BOSS_RAID,
                MapEventProvider.MapEventCategory.valueOf("BOSS_RAID"));
        assertEquals(
                MapEventProvider.MapEventCategory.MOB_KOMA,
                MapEventProvider.MapEventCategory.valueOf("MOB_KOMA"));
        assertEquals(
                MapEventProvider.MapEventCategory.LANDMARK_ADMIN,
                MapEventProvider.MapEventCategory.valueOf("LANDMARK_ADMIN"));
    }

    @Test
    void markerValidatesFiniteCoordinatesAndRadius() {
        MapEventProvider.MapEventMarker ok = marker(0.0, 64.0, 0.0, 0.0);
        assertEquals(0.0, ok.radius());
        assertThrows(IllegalArgumentException.class, () -> marker(Double.NaN, 0, 0, 1));
        assertThrows(
                IllegalArgumentException.class, () -> marker(0, Double.POSITIVE_INFINITY, 0, 1));
        assertThrows(
                IllegalArgumentException.class, () -> marker(0, 0, Double.NEGATIVE_INFINITY, 1));
        assertThrows(IllegalArgumentException.class, () -> marker(0, 0, 0, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> marker(0, 0, 0, -0.5));
    }

    @Test
    void markerRejectsNullFields() {
        assertThrows(
                NullPointerException.class,
                () ->
                        new MapEventProvider.MapEventMarker(
                                null,
                                MapEventProvider.MapEventCategory.FISHING,
                                "t",
                                "d",
                                "w",
                                0,
                                0,
                                0,
                                1,
                                0,
                                0,
                                true));
        assertThrows(
                NullPointerException.class,
                () ->
                        new MapEventProvider.MapEventMarker(
                                "e",
                                null,
                                "t",
                                "d",
                                "w",
                                0,
                                0,
                                0,
                                1,
                                0,
                                0,
                                true));
        assertThrows(
                NullPointerException.class,
                () ->
                        new MapEventProvider.MapEventMarker(
                                "e",
                                MapEventProvider.MapEventCategory.FISHING,
                                null,
                                "d",
                                "w",
                                0,
                                0,
                                0,
                                1,
                                0,
                                0,
                                true));
        assertThrows(
                NullPointerException.class,
                () ->
                        new MapEventProvider.MapEventMarker(
                                "e",
                                MapEventProvider.MapEventCategory.FISHING,
                                "t",
                                null,
                                "w",
                                0,
                                0,
                                0,
                                1,
                                0,
                                0,
                                true));
        assertThrows(
                NullPointerException.class,
                () ->
                        new MapEventProvider.MapEventMarker(
                                "e",
                                MapEventProvider.MapEventCategory.FISHING,
                                "t",
                                "d",
                                null,
                                0,
                                0,
                                0,
                                1,
                                0,
                                0,
                                true));
    }

    @Test
    void markerTimestampsMustBeNonNegative() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new MapEventProvider.MapEventMarker(
                                "e",
                                MapEventProvider.MapEventCategory.FISHING,
                                "t", "d", "w",
                                0, 0, 0, 1,
                                -1L, 0L, true));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new MapEventProvider.MapEventMarker(
                                "e",
                                MapEventProvider.MapEventCategory.FISHING,
                                "t", "d", "w",
                                0, 0, 0, 1,
                                0L, -1L, true));
        // 0/0 is the allowed lower boundary.
        MapEventProvider.MapEventMarker boundary =
                new MapEventProvider.MapEventMarker(
                        "e",
                        MapEventProvider.MapEventCategory.FISHING,
                        "t", "d", "w",
                        0, 0, 0, 1,
                        0L, 0L, true);
        assertEquals(0L, boundary.startsAtMs());
        assertEquals(0L, boundary.expiresAtMs());
    }

    @Test
    void providerStubReturnsSnapshot() {
        MapEventProvider.MapEventMarker expected = marker(1, 2, 3, 4);
        MapEventProvider provider =
                new MapEventProvider() {
                    @Override
                    public String providerId() {
                        return "stub-fishing";
                    }

                    @Override
                    public MapEventCategory category() {
                        return MapEventProvider.MapEventCategory.FISHING;
                    }

                    @Override
                    public List<MapEventMarker> snapshotEvents(long nowMs) {
                        return List.of(expected);
                    }
                };

        assertEquals("stub-fishing", provider.providerId());
        assertEquals(MapEventProvider.MapEventCategory.FISHING, provider.category());
        assertEquals(List.of(expected), provider.snapshotEvents(1_500L));
        assertTrue(provider.snapshotEvents(1_500L).get(0).locationVisible());
    }
}
