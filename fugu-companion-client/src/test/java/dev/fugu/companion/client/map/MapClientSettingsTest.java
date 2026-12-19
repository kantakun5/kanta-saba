package dev.fugu.companion.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MapClientSettingsTest {
    @TempDir
    Path tempDir;

    @Test
    void singletonAndDefaults() {
        assertSame(MapClientSettings.get(), MapClientSettings.get());

        MapClientSettings settings = new MapClientSettings();
        assertEquals(MapClientSettings.Shape.CIRCLE, settings.shape());
        assertEquals(MapClientSettings.Rotation.PLAYER_FOLLOW, settings.rotation());
        assertEquals(MapClientSettings.CaveMode.AUTO, settings.caveMode());
        assertEquals(MapClientSettings.ZoomLevel.MEDIUM, settings.zoomLevel());
        assertEquals(MapClientSettings.ZoomLevel.MEDIUM, settings.zoom());
        assertTrue(settings.minimapVisible());
    }

    @Test
    void enumLabelsAndZoomRadiiMatchSpec() {
        assertEquals("丸", MapClientSettings.Shape.CIRCLE.displayName());
        assertEquals("四角", MapClientSettings.Shape.SQUARE.displayName());
        assertEquals("丸", MapClientSettings.Shape.CIRCLE.label());

        assertEquals("追従", MapClientSettings.Rotation.PLAYER_FOLLOW.displayName());
        assertEquals("北固定", MapClientSettings.Rotation.NORTH_LOCKED.displayName());

        assertEquals("自動", MapClientSettings.CaveMode.AUTO.displayName());
        assertEquals("地上", MapClientSettings.CaveMode.SURFACE.displayName());

        assertEquals("近", MapClientSettings.ZoomLevel.NEAR.displayName());
        assertEquals("中", MapClientSettings.ZoomLevel.MEDIUM.displayName());
        assertEquals("遠", MapClientSettings.ZoomLevel.FAR.displayName());

        assertEquals(3, MapClientSettings.ZoomLevel.NEAR.chunksRadius());
        assertEquals(5, MapClientSettings.ZoomLevel.MEDIUM.chunksRadius());
        assertEquals(8, MapClientSettings.ZoomLevel.FAR.chunksRadius());

        assertEquals(48, MapClientSettings.ZoomLevel.NEAR.blockRadius());
        assertEquals(80, MapClientSettings.ZoomLevel.MEDIUM.blockRadius());
        assertEquals(128, MapClientSettings.ZoomLevel.FAR.blockRadius());
        assertEquals(80, MapClientSettings.ZoomLevel.MEDIUM.blocksRadius());
        assertEquals(160, MapClientSettings.ZoomLevel.MEDIUM.diameterBlocks());
        assertEquals(1.0, MapClientSettings.ZoomLevel.MEDIUM.blocksPerPixel(160), 1e-9);
        assertEquals(160.0, MapClientSettings.ZoomLevel.MEDIUM.blocksPerPixel(0), 1e-9);
    }

    @Test
    void cyclesWrapAndToggleFlips() {
        MapClientSettings settings = new MapClientSettings();

        assertEquals(MapClientSettings.Shape.SQUARE, settings.cycleShape());
        assertEquals(MapClientSettings.Shape.CIRCLE, settings.cycleShape());

        assertEquals(MapClientSettings.Rotation.NORTH_LOCKED, settings.cycleRotation());
        assertEquals(MapClientSettings.Rotation.PLAYER_FOLLOW, settings.cycleRotation());

        assertEquals(MapClientSettings.CaveMode.SURFACE, settings.cycleCaveMode());
        assertEquals(MapClientSettings.CaveMode.AUTO, settings.cycleCaveMode());

        assertEquals(MapClientSettings.ZoomLevel.FAR, settings.cycleZoom());
        assertEquals(MapClientSettings.ZoomLevel.NEAR, settings.cycleZoom());
        assertEquals(MapClientSettings.ZoomLevel.MEDIUM, settings.cycleZoomLevel());

        assertFalse(settings.toggleMinimapVisible());
        assertFalse(settings.minimapVisible());
        assertTrue(settings.toggleMinimapVisible());
    }

    @Test
    void settersIgnoreNullAndPersistRoundTrip() throws Exception {
        MapClientSettings settings = new MapClientSettings();
        settings.ensureLoaded(tempDir);
        Path file = tempDir.resolve("config").resolve("fugu-companion").resolve("map.properties");
        assertTrue(Files.isRegularFile(file), "ensureLoaded should create map.properties with defaults");

        settings.setShape(null);
        settings.setRotation(null);
        settings.setCaveMode(null);
        settings.setZoomLevel(null);
        assertEquals(MapClientSettings.Shape.CIRCLE, settings.shape());

        settings.setShape(MapClientSettings.Shape.SQUARE);
        settings.setRotation(MapClientSettings.Rotation.NORTH_LOCKED);
        settings.setCaveMode(MapClientSettings.CaveMode.SURFACE);
        settings.setZoom(MapClientSettings.ZoomLevel.FAR);
        settings.setMinimapVisible(false);
        settings.flush();

        assertFalse(Files.exists(file.resolveSibling("map.properties.tmp")), "atomic temp file must not linger");
        String body = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(body.contains("shape=SQUARE"), body);
        assertTrue(body.contains("rotation=NORTH_LOCKED"), body);
        assertTrue(body.contains("caveMode=SURFACE"), body);
        assertTrue(body.contains("zoomLevel=FAR"), body);
        assertTrue(body.contains("minimapVisible=false"), body);

        MapClientSettings reloaded = new MapClientSettings();
        reloaded.ensureLoaded(tempDir);
        assertEquals(MapClientSettings.Shape.SQUARE, reloaded.shape());
        assertEquals(MapClientSettings.Rotation.NORTH_LOCKED, reloaded.rotation());
        assertEquals(MapClientSettings.CaveMode.SURFACE, reloaded.caveMode());
        assertEquals(MapClientSettings.ZoomLevel.FAR, reloaded.zoomLevel());
        assertFalse(reloaded.minimapVisible());
    }

    @Test
    void resetToDefaultsRestoresAndPersists() {
        MapClientSettings settings = new MapClientSettings();
        settings.loadFromFile(tempDir.resolve("map.properties"));
        settings.setShape(MapClientSettings.Shape.SQUARE);
        settings.setRotation(MapClientSettings.Rotation.NORTH_LOCKED);
        settings.setCaveMode(MapClientSettings.CaveMode.SURFACE);
        settings.setZoomLevel(MapClientSettings.ZoomLevel.NEAR);
        settings.toggleMinimapVisible();

        settings.resetToDefaults();
        assertEquals(MapClientSettings.Shape.CIRCLE, settings.shape());
        assertEquals(MapClientSettings.Rotation.PLAYER_FOLLOW, settings.rotation());
        assertEquals(MapClientSettings.CaveMode.AUTO, settings.caveMode());
        assertEquals(MapClientSettings.ZoomLevel.MEDIUM, settings.zoomLevel());
        assertTrue(settings.minimapVisible());

        MapClientSettings reloaded = new MapClientSettings();
        reloaded.loadFromFile(tempDir.resolve("map.properties"));
        assertEquals(MapClientSettings.Shape.CIRCLE, reloaded.shape());
        assertEquals(MapClientSettings.ZoomLevel.MEDIUM, reloaded.zoomLevel());
        assertTrue(reloaded.minimapVisible());
    }

    @Test
    void corruptOrUnknownValuesFallBackToDefaults() throws Exception {
        Path file = tempDir.resolve("broken.properties");
        Files.writeString(
                file,
                "shape=NOPE\nrotation=\ncaveMode=???\nzoomLevel=FAR\nminimapVisible=notabool\n",
                StandardCharsets.UTF_8);
        MapClientSettings settings = new MapClientSettings();
        settings.loadFromFile(file);
        assertEquals(MapClientSettings.Shape.CIRCLE, settings.shape());
        assertEquals(MapClientSettings.Rotation.PLAYER_FOLLOW, settings.rotation());
        assertEquals(MapClientSettings.CaveMode.AUTO, settings.caveMode());
        assertEquals(MapClientSettings.ZoomLevel.FAR, settings.zoomLevel(), "valid zoom survives");
        assertTrue(settings.minimapVisible(), "invalid boolean falls back to default true");
    }

    @Test
    void japaneseLabelsAreAcceptedOnLoad() throws Exception {
        Path file = tempDir.resolve("labels.properties");
        Files.writeString(
                file,
                "shape=四角\nrotation=北固定\ncaveMode=地上\nzoomLevel=近\nminimapVisible=false\n",
                StandardCharsets.UTF_8);
        MapClientSettings settings = new MapClientSettings();
        settings.loadFromFile(file);
        assertEquals(MapClientSettings.Shape.SQUARE, settings.shape());
        assertEquals(MapClientSettings.Rotation.NORTH_LOCKED, settings.rotation());
        assertEquals(MapClientSettings.CaveMode.SURFACE, settings.caveMode());
        assertEquals(MapClientSettings.ZoomLevel.NEAR, settings.zoomLevel());
        assertFalse(settings.minimapVisible());
    }
}
