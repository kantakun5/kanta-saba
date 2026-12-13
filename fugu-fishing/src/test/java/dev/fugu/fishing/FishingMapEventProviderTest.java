package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.MapEventProvider;
import dev.fugu.api.map.MapEventProvider.MapEventCategory;
import dev.fugu.api.map.MapEventProvider.MapEventMarker;
import dev.fugu.fishing.FishingTournamentService.ActiveTourneySnapshot;
import dev.fugu.fishing.FishingTournamentService.Mode;
import dev.fugu.fishing.FishingTournamentService.PureSession;
import dev.fugu.fishing.FishingTournamentService.TourneyStatus;
import dev.fugu.fishing.NaburaService.NaburaSpot;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FishingMapEventProviderTest {
    @TempDir
    Path tempDir;

    private static final class TestPlugin extends JavaPlugin {
        private final Logger logger = Logger.getLogger("FishingMapEventProviderTest");

        @Override
        public Logger getLogger() {
            return logger;
        }
    }

    @SuppressWarnings("unchecked")
    private static JavaPlugin allocateTestPlugin() {
        try {
            Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
            Field field = unsafeType.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            Object unsafe = field.get(null);
            Method allocate = unsafeType.getMethod("allocateInstance", Class.class);
            return (JavaPlugin) allocate.invoke(unsafe, TestPlugin.class);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Failed to allocate TestPlugin", ex);
        }
    }

    @Test
    void returnsEmptyImmutableListWhenNothingActive() throws Exception {
        FishingConfig config = FishingConfig.defaults();
        try (FishingDatabase db = new FishingDatabase(tempDir.resolve("fishing.db"))) {
            FishingTournamentService tourney =
                    new FishingTournamentService(
                            allocateTestPlugin(), config, db, new FishingEconomy(config));
            NaburaService nabura = new NaburaService(allocateTestPlugin(), config);
            FishingMapEventProvider provider = new FishingMapEventProvider(tourney, nabura);

            assertEquals("fugu-fishing", provider.providerId());
            assertEquals(MapEventCategory.FISHING, provider.category());
            TourneyStatus status = tourney.currentStatus();
            assertFalse(status.active());
            assertTrue(tourney.activeTourneySnapshot().isEmpty());
            assertTrue(nabura.activeSpots().isEmpty());

            List<MapEventMarker> markers = provider.snapshotEvents(1_000L);
            assertTrue(markers.isEmpty());
            assertThrows(UnsupportedOperationException.class, () -> markers.add(null));
        }
    }

    @Test
    void activeTournamentAndNaburaSpotsProduceExpectedImmutableMarkers() throws Exception {
        FishingConfig config = FishingConfig.defaults();
        try (FishingDatabase db = new FishingDatabase(tempDir.resolve("fishing2.db"))) {
            FishingTournamentService tourney =
                    new FishingTournamentService(
                            allocateTestPlugin(), config, db, new FishingEconomy(config));
            NaburaService nabura = new NaburaService(allocateTestPlugin(), config);

            long now = System.currentTimeMillis();
            PureSession session = new PureSession(Mode.TARGET_SPECIES, "funa", "フナ", now - 5_000L, 600);
            UUID alice = UUID.fromString("11111111-1111-1111-1111-111111111111");
            FishSpecies funa = FishCatalog.find("funa").orElseThrow();
            session.recordCatch(
                    alice,
                    "Alice",
                    new StoredFish("funa", FishRarity.COMMON, 25.0, 0.2, alice, "Alice", now - 1_000L, false),
                    funa,
                    now - 1_000L);
            tourney.setActiveSessionForTest(session);

            TourneyStatus status = tourney.currentStatus();
            assertTrue(status.active());
            assertEquals(Mode.TARGET_SPECIES.name(), status.modeId());
            assertEquals("フナ", status.targetFishName());

            ActiveTourneySnapshot snap = tourney.activeTourneySnapshot().orElseThrow();
            assertEquals("Alice", snap.topName());
            assertEquals("1 匹", snap.topScoreText());
            assertEquals(1, snap.participantCount());

            UUID waterId = UUID.fromString("22222222-2222-2222-2222-222222222222");
            UUID lavaId = UUID.fromString("33333333-3333-3333-3333-333333333333");
            UUID expiredId = UUID.fromString("44444444-4444-4444-4444-444444444444");
            nabura.addSpotForTest(new NaburaSpot(waterId, "world", 12.5, 63.0, -48.5, false, now + 60_000L));
            nabura.addSpotForTest(new NaburaSpot(lavaId, "world_nether", -20.0, 32.0, 40.0, true, now + 45_000L));
            nabura.addSpotForTest(new NaburaSpot(expiredId, "world", 0.0, 64.0, 0.0, false, now - 1_000L));

            assertEquals(2, nabura.activeSpots().size());
            assertEquals(config.naburaRadiusBlocks(), nabura.naburaRadiusBlocks(), 1e-9);

            MapEventProvider provider = new FishingMapEventProvider(tourney, nabura);
            List<MapEventMarker> markers = provider.snapshotEvents(now);
            assertEquals(3, markers.size());
            assertThrows(UnsupportedOperationException.class, () -> markers.remove(0));

            MapEventMarker tourneyMarker = markers.get(0);
            assertEquals("fishing:tourney:" + snap.startedAtMs(), tourneyMarker.eventId());
            assertEquals(MapEventCategory.FISHING, tourneyMarker.category());
            assertEquals("釣り大会: 指定魚種ハント", tourneyMarker.title());
            assertTrue(tourneyMarker.description().contains("フナ"));
            assertTrue(tourneyMarker.description().contains("1人"));
            assertTrue(tourneyMarker.description().contains("Alice"));
            assertEquals("", tourneyMarker.worldName());
            assertEquals(0.0d, tourneyMarker.x());
            assertEquals(0.0d, tourneyMarker.y());
            assertEquals(0.0d, tourneyMarker.z());
            assertEquals(0.0d, tourneyMarker.radius());
            assertEquals(snap.startedAtMs(), tourneyMarker.startsAtMs());
            assertEquals(snap.endsAtMs(), tourneyMarker.expiresAtMs());
            assertFalse(tourneyMarker.locationVisible());

            MapEventMarker waterMarker = markers.get(1);
            assertEquals("fishing:nabura:" + waterId, waterMarker.eventId());
            assertEquals("水面ナブラ発生", waterMarker.title());
            assertEquals("レア魚率+10% / 待ち時間-25%", waterMarker.description());
            assertEquals("world", waterMarker.worldName());
            assertEquals(12.5, waterMarker.x());
            assertEquals(63.0, waterMarker.y());
            assertEquals(-48.5, waterMarker.z());
            assertEquals(config.naburaRadiusBlocks(), waterMarker.radius(), 1e-9);
            assertEquals(0L, waterMarker.startsAtMs());
            assertTrue(waterMarker.locationVisible());

            MapEventMarker lavaMarker = markers.get(2);
            assertEquals("fishing:nabura:" + lavaId, lavaMarker.eventId());
            assertEquals("溶岩ナブラ発生", lavaMarker.title());
            assertEquals("world_nether", lavaMarker.worldName());
            assertTrue(lavaMarker.locationVisible());
        }
    }

    @Test
    void filtersExpiredAndSanitizesNegativeOrNonFiniteValues() {
        FishingMapEventProvider provider =
                new FishingMapEventProvider(
                        () -> Optional.of(
                                new ActiveTourneySnapshot(
                                        "BIGGEST_SIZE",
                                        "最大サイズ部門",
                                        "",
                                        "",
                                        -10L,
                                        200L,
                                        0,
                                        "",
                                        "")),
                        () -> List.of(
                                new NaburaSpot(
                                        UUID.fromString("55555555-5555-5555-5555-555555555555"),
                                        "world",
                                        Double.NaN,
                                        64.0,
                                        0.0,
                                        false,
                                        500L),
                                new NaburaSpot(
                                        UUID.fromString("66666666-6666-6666-6666-666666666666"),
                                        "world",
                                        10.0,
                                        64.0,
                                        10.0,
                                        false,
                                        500L)),
                        () -> -3.0d);

        List<MapEventMarker> markers = provider.snapshotEvents(100L);
        assertEquals(2, markers.size());
        assertEquals(0L, markers.get(0).startsAtMs());
        assertEquals(0.0d, markers.get(1).radius());
        assertTrue(provider.snapshotEvents(600L).isEmpty());
    }
}
