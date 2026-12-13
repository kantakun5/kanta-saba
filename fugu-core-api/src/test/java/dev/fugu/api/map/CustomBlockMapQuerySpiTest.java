package dev.fugu.api.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.fugu.api.blocks.CustomBlockMapQuerySpi;
import dev.fugu.api.blocks.CustomBlockMapQuerySpi.BlockFacing;
import dev.fugu.api.blocks.CustomBlockMapQuerySpi.CustomBlockRenderLayer;
import dev.fugu.api.blocks.CustomBlockMapQuerySpi.PlacedCustomBlockVisual;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CustomBlockMapQuerySpiTest {
    private static final String SHA = "a".repeat(64);

    private static PlacedCustomBlockVisual visual(
            byte stateByte, String sha, int resolution, int lightLevel) {
        return new PlacedCustomBlockVisual(
                1, 64, -2, BlockFacing.NORTH, stateByte, sha, resolution,
                CustomBlockRenderLayer.SOLID, lightLevel);
    }

    @Test
    void enumShapes() {
        assertEquals(6, BlockFacing.values().length);
        assertEquals(BlockFacing.UP, BlockFacing.valueOf("UP"));
        assertEquals(BlockFacing.DOWN, BlockFacing.valueOf("DOWN"));
        assertEquals(3, CustomBlockRenderLayer.values().length);
        assertEquals(
                CustomBlockRenderLayer.CUTOUT, CustomBlockRenderLayer.valueOf("CUTOUT"));
        assertEquals(
                CustomBlockRenderLayer.TRANSLUCENT,
                CustomBlockRenderLayer.valueOf("TRANSLUCENT"));
    }

    @Test
    void validBoundariesAreAccepted() {
        PlacedCustomBlockVisual low = visual((byte) 0, SHA, 16, 0);
        assertEquals(0, low.stateByte());
        assertEquals(16, low.resolution());
        assertEquals(0, low.lightLevel());

        PlacedCustomBlockVisual high = visual((byte) 7, "0123456789abcdef".repeat(4), 64, 15);
        assertEquals(7, high.stateByte());
        assertEquals(64, high.resolution());
        assertEquals(15, high.lightLevel());
        assertEquals(BlockFacing.NORTH, high.facing());
        assertEquals(1, high.x());

        assertEquals(32, visual((byte) 3, SHA, 32, 7).resolution());
    }

    @Test
    void stateByteResolutionAndLightLevelRangesAreEnforced() {
        assertThrows(IllegalArgumentException.class, () -> visual((byte) -1, SHA, 16, 0));
        assertThrows(IllegalArgumentException.class, () -> visual((byte) 8, SHA, 16, 0));
        assertThrows(IllegalArgumentException.class, () -> visual((byte) 0, SHA, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> visual((byte) 0, SHA, 15, 0));
        assertThrows(IllegalArgumentException.class, () -> visual((byte) 0, SHA, 128, 0));
        assertThrows(IllegalArgumentException.class, () -> visual((byte) 0, SHA, 16, -1));
        assertThrows(IllegalArgumentException.class, () -> visual((byte) 0, SHA, 16, 16));
    }

    @Test
    void sha256MustBeExactly64LowercaseHexChars() {
        assertThrows(IllegalArgumentException.class, () -> visual((byte) 0, "", 16, 0));
        assertThrows(
                IllegalArgumentException.class, () -> visual((byte) 0, "a".repeat(63), 16, 0));
        assertThrows(
                IllegalArgumentException.class, () -> visual((byte) 0, "a".repeat(65), 16, 0));
        // Uppercase hex is rejected even though the length is right.
        assertThrows(
                IllegalArgumentException.class, () -> visual((byte) 0, "A".repeat(64), 16, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> visual((byte) 0, "a".repeat(63) + "G", 16, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> visual((byte) 0, "a".repeat(63) + " ", 16, 0));
        assertThrows(NullPointerException.class, () -> visual((byte) 0, null, 16, 0));
    }

    @Test
    void nullFacingAndLayerAreRejected() {
        assertThrows(
                NullPointerException.class,
                () ->
                        new PlacedCustomBlockVisual(
                                0, 0, 0, null, (byte) 0, SHA, 16,
                                CustomBlockRenderLayer.SOLID, 0));
        assertThrows(
                NullPointerException.class,
                () ->
                        new PlacedCustomBlockVisual(
                                0, 0, 0, BlockFacing.EAST, (byte) 0, SHA, 16, null, 0));
    }

    @Test
    void listenerLambdaAndSpiStubAreUsable() {
        List<String> events = new ArrayList<>();
        CustomBlockMapQuerySpi.CustomBlockVisualListener listener =
                (worldName, x, y, z) -> events.add(worldName + ":" + x + "," + y + "," + z);
        listener.onCustomBlockVisualChanged("world", 1, 64, -2);
        assertEquals(List.of("world:1,64,-2"), events);

        PlacedCustomBlockVisual expected = visual((byte) 1, SHA, 32, 4);
        CustomBlockMapQuerySpi spi =
                new CustomBlockMapQuerySpi() {
                    @Override
                    public List<PlacedCustomBlockVisual> snapshotChunkVisuals(
                            String worldName, int chunkX, int chunkZ) {
                        return List.of(expected);
                    }

                    @Override
                    public void addVisualListener(CustomBlockVisualListener listener) {}

                    @Override
                    public void removeVisualListener(CustomBlockVisualListener listener) {}
                };
        assertEquals(List.of(expected), spi.snapshotChunkVisuals("world", 0, 0));
        spi.addVisualListener(listener);
        spi.removeVisualListener(listener);
    }
}
