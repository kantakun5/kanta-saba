package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.MapEventProvider;
import dev.fugu.api.map.MapEventProvider.MapEventCategory;
import dev.fugu.api.map.MapEventProvider.MapEventMarker;
import dev.fugu.rpg.hunt.HuntService.HuntMapSnapshot;
import dev.fugu.rpg.jobskill.EncounterGate;
import dev.fugu.rpg.jobskill.JobSkillModes;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HuntMapEventProviderTest {
    @TempDir
    Path tempDir;

    private static final class TestPlugin extends JavaPlugin {
        private YamlConfiguration config;
        private Logger logger;

        @Override
        public YamlConfiguration getConfig() {
            return config;
        }

        @Override
        public Logger getLogger() {
            return logger;
        }
    }

    private JavaPlugin allocateTestPlugin() {
        try {
            Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
            Field field = unsafeType.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            Object unsafe = field.get(null);
            Method allocate = unsafeType.getMethod("allocateInstance", Class.class);
            TestPlugin plugin = (TestPlugin) allocate.invoke(unsafe, TestPlugin.class);
            Field dataFolderField = JavaPlugin.class.getDeclaredField("dataFolder");
            dataFolderField.setAccessible(true);
            dataFolderField.set(plugin, tempDir.toFile());
            plugin.config = new YamlConfiguration();
            plugin.logger = Logger.getLogger("HuntMapEventProviderTest");
            return plugin;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Failed to allocate TestPlugin", ex);
        }
    }

    @Test
    void inactiveHuntReturnsEmptyImmutableList() {
        JavaPlugin plugin = allocateTestPlugin();
        HuntService huntService =
                new HuntService(plugin, new EncounterGate(), new JobSkillModes(plugin));
        assertTrue(huntService.mapSnapshot().isEmpty());

        HuntMapEventProvider provider = new HuntMapEventProvider(huntService);
        assertEquals("fugu-rpg-hunt", provider.providerId());
        assertEquals(MapEventCategory.BOSS_RAID, provider.category());

        List<MapEventMarker> markers = provider.snapshotEvents(1_000L);
        assertTrue(markers.isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> markers.add(null));
    }

    @Test
    void colosseumHuntEmitsHiddenLocationBannerWithHuntGuide() {
        HuntMapSnapshot colosseumSnap =
                new HuntMapSnapshot(
                        "hunt-123",
                        "灰燼の覇王・アシュヴァルド",
                        "fugu_hunt_arena",
                        0.5d,
                        64.0d,
                        0.5d,
                        24.0d,
                        4,
                        1_000L,
                        1_201_000L,
                        true);
        MapEventProvider provider =
                new HuntMapEventProvider(() -> Optional.of(colosseumSnap), "fugu_hunt_arena");

        List<MapEventMarker> markers = provider.snapshotEvents(5_000L);
        assertEquals(1, markers.size());
        assertThrows(UnsupportedOperationException.class, () -> markers.remove(0));

        MapEventMarker marker = markers.get(0);
        assertEquals("hunt:hunt-123", marker.eventId());
        assertEquals(MapEventCategory.BOSS_RAID, marker.category());
        assertTrue(marker.title().contains("アシュヴァルド"));
        assertTrue(marker.description().contains("コロシアム"));
        assertTrue(marker.description().contains("/hunt"));
        assertTrue(marker.description().contains("4人"));
        assertEquals("", marker.worldName());
        assertEquals(0.0d, marker.x());
        assertEquals(0.0d, marker.y());
        assertEquals(0.0d, marker.z());
        assertEquals(0.0d, marker.radius());
        assertEquals(1_000L, marker.startsAtMs());
        assertEquals(1_201_000L, marker.expiresAtMs());
        assertFalse(marker.locationVisible());

        // Even if colosseumMode flag is false, matching colosseum world name still hides location.
        HuntMapSnapshot nameOnlyColosseum =
                new HuntMapSnapshot(
                        "hunt-456",
                        "紅蓮竜帝・イグニスレックス",
                        "FUGU_HUNT_ARENA",
                        100.0d,
                        70.0d,
                        200.0d,
                        24.0d,
                        2,
                        2_000L,
                        1_202_000L,
                        false);
        HuntMapEventProvider byNameProvider =
                new HuntMapEventProvider(() -> Optional.of(nameOnlyColosseum), "fugu_hunt_arena");
        List<MapEventMarker> byNameMarkers = byNameProvider.snapshotEvents(5_000L);
        assertEquals(1, byNameMarkers.size());
        assertFalse(byNameMarkers.get(0).locationVisible());
        assertEquals("", byNameMarkers.get(0).worldName());
    }

    @Test
    void normalWorldArenaEmitsVisibleLocationPinAndRadius() {
        HuntMapSnapshot overworldSnap =
                new HuntMapSnapshot(
                        "hunt-789",
                        "氷結機神・グラキエス",
                        "world",
                        120.5d,
                        68.0d,
                        -340.25d,
                        24.0d,
                        3,
                        10_000L,
                        1_210_000L,
                        false);
        HuntMapEventProvider provider =
                new HuntMapEventProvider(() -> Optional.of(overworldSnap), "fugu_hunt_arena");

        List<MapEventMarker> markers = provider.snapshotEvents(20_000L);
        assertEquals(1, markers.size());
        MapEventMarker marker = markers.get(0);
        assertEquals("hunt:hunt-789", marker.eventId());
        assertEquals(MapEventCategory.BOSS_RAID, marker.category());
        assertTrue(marker.title().contains("グラキエス"));
        assertTrue(marker.description().contains("アリーナ"));
        assertTrue(marker.description().contains("3人"));
        assertTrue(marker.description().contains("/hunt"));
        assertEquals("world", marker.worldName());
        assertEquals(120.5d, marker.x());
        assertEquals(68.0d, marker.y());
        assertEquals(-340.25d, marker.z());
        assertEquals(24.0d, marker.radius());
        assertEquals(10_000L, marker.startsAtMs());
        assertEquals(1_210_000L, marker.expiresAtMs());
        assertTrue(marker.locationVisible());

        // Expired at nowMs returns empty list
        assertTrue(provider.snapshotEvents(1_210_000L).isEmpty());
    }
}
