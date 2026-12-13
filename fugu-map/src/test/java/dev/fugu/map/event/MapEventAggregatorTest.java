package dev.fugu.map.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.MapEventProvider;
import dev.fugu.map.config.FuguMapConfig;
import dev.fugu.map.db.MapDatabase;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MapEventAggregatorTest {
    private static final long T0 = 1_700_000_400_000L;

    @TempDir
    Path tempDir;

    private static MapEventProvider.MapEventMarker marker(
            String id, String world, boolean visible) {
        return new MapEventProvider.MapEventMarker(
                id, MapEventProvider.MapEventCategory.FISHING, "title-" + id, "desc",
                world, 1.0, 64.0, 2.0, 5.0, T0, T0 + 60_000L, visible);
    }

    private static MapEventProvider fixedProvider(String providerId, List<MapEventProvider.MapEventMarker> markers) {
        return new MapEventProvider() {
            @Override
            public String providerId() {
                return providerId;
            }

            @Override
            public MapEventCategory category() {
                return MapEventProvider.MapEventCategory.FISHING;
            }

            @Override
            public List<MapEventProvider.MapEventMarker> snapshotEvents(long nowMs) {
                return markers;
            }
        };
    }

    @Test
    void unmappedWorldMarkersBecomeBanners() {
        try (MapDatabase db = new MapDatabase(tempDir.resolve("map.db"))) {
            MapEventAggregator aggregator = new MapEventAggregator(db, FuguMapConfig.defaults());
            aggregator.registerProvider(fixedProvider("fishing", List.of(
                    marker("mapped-visible", "world", true),
                    marker("mapped-hidden", "world", false),
                    marker("raid-visible", "fugu_raid", true))));

            var snapshot = aggregator.snapshotAll(T0);
            assertEquals(3, snapshot.size());
            var byId = new java.util.HashMap<String, MapEventProvider.MapEventMarker>();
            snapshot.forEach(m -> byId.put(m.eventId(), m));

            assertTrue(byId.get("mapped-visible").locationVisible());
            assertEquals("world", byId.get("mapped-visible").worldName());
            assertFalse(byId.get("mapped-hidden").locationVisible(),
                    "provider-hidden markers stay hidden");
            assertEquals("", byId.get("mapped-hidden").worldName(),
                    "non-visible markers must not leak their world");
            assertFalse(byId.get("raid-visible").locationVisible(),
                    "restricted-world markers must become banners");
            // Banner conversion zeroes every location field: no raw coordinates survive.
            var raid = byId.get("raid-visible");
            assertEquals("", raid.worldName());
            assertEquals(0.0, raid.x());
            assertEquals(0.0, raid.y());
            assertEquals(0.0, raid.z());
            assertEquals(0.0, raid.radius());
        }
    }

    @Test
    void adminEventsArePersistedAggregatedAndRemovable() {
        try (MapDatabase db = new MapDatabase(tempDir.resolve("map.db"))) {
            MapEventAggregator aggregator = new MapEventAggregator(db, FuguMapConfig.defaults());
            var row = aggregator.createAdminEvent(
                    "運営イベント", "説明",
                    MapEventProvider.MapEventCategory.LANDMARK_ADMIN,
                    "world_nether", 10, 70, 20, 30.0, T0, T0 + 60_000L, "admin-player");
            assertEquals(1, db.loadActiveAdminEvents(T0).size());

            var snapshot = aggregator.snapshotAll(T0);
            assertEquals(1, snapshot.size());
            var marker = snapshot.get(0);
            assertEquals(row.eventId(), marker.eventId());
            assertEquals(MapEventProvider.MapEventCategory.LANDMARK_ADMIN, marker.category());
            assertEquals("運営イベント", marker.title());
            assertTrue(marker.locationVisible());

            assertTrue(aggregator.removeAdminEvent(row.eventId()));
            assertTrue(aggregator.snapshotAll(T0).isEmpty());
            assertFalse(aggregator.removeAdminEvent(row.eventId()));
            assertFalse(aggregator.removeAdminEvent(null));
        }
    }

    @Test
    void adminEventInRestrictedWorldBecomesBanner() {
        try (MapDatabase db = new MapDatabase(tempDir.resolve("map.db"))) {
            MapEventAggregator aggregator = new MapEventAggregator(db, FuguMapConfig.defaults());
            aggregator.createAdminEvent(
                    "レイド告知", "入場ゲートは通常ワールド",
                    MapEventProvider.MapEventCategory.BOSS_RAID,
                    "fugu_raid", 0, 64, 0, 50.0, T0, T0 + 60_000L, "admin");
            var snapshot = aggregator.snapshotAll(T0);
            assertEquals(1, snapshot.size());
            assertFalse(snapshot.get(0).locationVisible());
            assertEquals("", snapshot.get(0).worldName());
            assertEquals(0.0, snapshot.get(0).x());
            assertEquals(0.0, snapshot.get(0).radius());
        }
    }

    @Test
    void createAdminEventValidatesNumbersAndSanitizesText() {
        try (MapDatabase db = new MapDatabase(tempDir.resolve("map.db"))) {
            MapEventAggregator aggregator = new MapEventAggregator(db, FuguMapConfig.defaults());
            assertThrows(IllegalArgumentException.class, () -> aggregator.createAdminEvent(
                    "t", "d", MapEventProvider.MapEventCategory.LANDMARK_ADMIN,
                    "world", Double.NaN, 64, 0, 0.0, T0, T0 + 1, "admin"));
            assertThrows(IllegalArgumentException.class, () -> aggregator.createAdminEvent(
                    "t", "d", MapEventProvider.MapEventCategory.LANDMARK_ADMIN,
                    "world", 0, 64, 0, -1.0, T0, T0 + 1, "admin"));
            assertThrows(IllegalArgumentException.class, () -> aggregator.createAdminEvent(
                    "§a", "d", MapEventProvider.MapEventCategory.LANDMARK_ADMIN,
                    "world", 0, 64, 0, 0.0, T0, T0 + 1, "admin"));

            var row = aggregator.createAdminEvent(
                    "§a祭り\u001B[31m", "説明&lテキスト",
                    MapEventProvider.MapEventCategory.LANDMARK_ADMIN,
                    "world", 0, 64, 0, 1.0, T0, T0 + 60_000L, "admin");
            assertEquals("祭り", row.title());
            assertEquals("説明テキスト", row.description());

            var longRow = aggregator.createAdminEvent(
                    "t", "あ".repeat(300),
                    MapEventProvider.MapEventCategory.LANDMARK_ADMIN,
                    "world", 0, 64, 0, 1.0, T0, T0 + 60_000L, "admin");
            assertEquals(256, longRow.description().codePointCount(0, longRow.description().length()));
        }
    }

    @Test
    void corruptPersistedRowIsIsolatedFromSnapshot() {
        try (MapDatabase db = new MapDatabase(tempDir.resolve("map.db"))) {
            MapEventAggregator aggregator = new MapEventAggregator(db, FuguMapConfig.defaults());
            var good = aggregator.createAdminEvent(
                    "正常", "d", MapEventProvider.MapEventCategory.LANDMARK_ADMIN,
                    "world", 1, 64, 1, 1.0, T0, T0 + 60_000L, "admin");
            // Directly persisted corrupt row (negative radius): marker construction must
            // fail for this row only, not for the whole snapshot.
            db.upsertAdminEvent(new MapDatabase.AdminEventRow(
                    "evt-corrupt", "破損", "d", "LANDMARK_ADMIN", "world",
                    0, 64, 0, -5.0, T0, T0 + 60_000L, "admin"));
            db.flush();
            var snapshot = aggregator.snapshotAll(T0);
            assertEquals(1, snapshot.size());
            assertEquals(good.eventId(), snapshot.get(0).eventId());
        }
    }

    @Test
    void expiredAdminEventsAreExcluded() {
        try (MapDatabase db = new MapDatabase(tempDir.resolve("map.db"))) {
            MapEventAggregator aggregator = new MapEventAggregator(db, FuguMapConfig.defaults());
            aggregator.createAdminEvent(
                    "過去", "終了済み",
                    MapEventProvider.MapEventCategory.LANDMARK_ADMIN,
                    "world", 0, 64, 0, 0.0, T0 - 10_000L, T0 - 5_000L, "admin");
            assertTrue(aggregator.snapshotAll(T0).isEmpty());
        }
    }

    @Test
    void unregisterProviderStopsItsMarkers() {
        try (MapDatabase db = new MapDatabase(tempDir.resolve("map.db"))) {
            MapEventAggregator aggregator = new MapEventAggregator(db, FuguMapConfig.defaults());
            aggregator.registerProvider(fixedProvider("fishing", List.of(marker("m1", "world", true))));
            assertEquals(1, aggregator.snapshotAll(T0).size());
            aggregator.unregisterProvider("fishing");
            assertTrue(aggregator.snapshotAll(T0).isEmpty());
            aggregator.unregisterProvider("missing");
            aggregator.unregisterProvider(null);
        }
    }

    @Test
    void throwingProviderIsSkippedNotFatal() {
        try (MapDatabase db = new MapDatabase(tempDir.resolve("map.db"))) {
            MapEventAggregator aggregator = new MapEventAggregator(db, FuguMapConfig.defaults());
            aggregator.registerProvider(new MapEventProvider() {
                @Override
                public String providerId() {
                    return "broken";
                }

                @Override
                public MapEventCategory category() {
                    return MapEventProvider.MapEventCategory.MOB_KOMA;
                }

                @Override
                public List<MapEventMarker> snapshotEvents(long nowMs) {
                    throw new IllegalStateException("broken provider");
                }
            });
            aggregator.registerProvider(fixedProvider("ok", List.of(marker("m1", "world", true))));
            var snapshot = aggregator.snapshotAll(T0);
            assertEquals(1, snapshot.size());
            assertEquals("m1", snapshot.get(0).eventId());
        }
    }
}
