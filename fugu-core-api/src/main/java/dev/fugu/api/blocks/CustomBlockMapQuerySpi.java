package dev.fugu.api.blocks;

import java.util.List;
import java.util.Objects;

/**
 * Custom-block map query SPI (pure Java, no Bukkit/Paper types).
 *
 * <p>Read-only view over placed custom blocks for meshing/map rendering, plus change
 * notifications when a visual changes. This SPI is independent from the B-233
 * {@code CustomBlockService}: the blocks module implements it as a soft dependency and the map
 * fails safe (no overlays) when no implementation is registered.
 */
public interface CustomBlockMapQuerySpi {

    enum BlockFacing {
        NORTH,
        SOUTH,
        EAST,
        WEST,
        UP,
        DOWN
    }

    enum CustomBlockRenderLayer {
        SOLID,
        CUTOUT,
        TRANSLUCENT
    }

    /**
     * Immutable placed-block visual. {@code stateByte} is {@code 0..7}, {@code resolution} is one
     * of {@code 16/32/64}, {@code lightLevel} is {@code 0..15}, and {@code stateTextureSha256} is
     * exactly 64 lowercase hexadecimal characters.
     */
    record PlacedCustomBlockVisual(
            int x,
            int y,
            int z,
            BlockFacing facing,
            byte stateByte,
            String stateTextureSha256,
            int resolution,
            CustomBlockRenderLayer renderLayer,
            int lightLevel) {
        public PlacedCustomBlockVisual {
            Objects.requireNonNull(facing, "facing");
            if (stateByte < 0 || stateByte > 7) {
                throw new IllegalArgumentException("stateByte must be 0..7: " + stateByte);
            }
            Objects.requireNonNull(stateTextureSha256, "stateTextureSha256");
            if (!isLowerHexSha256(stateTextureSha256)) {
                throw new IllegalArgumentException(
                        "stateTextureSha256 must be 64 lowercase hex chars");
            }
            if (resolution != 16 && resolution != 32 && resolution != 64) {
                throw new IllegalArgumentException(
                        "resolution must be 16, 32 or 64: " + resolution);
            }
            Objects.requireNonNull(renderLayer, "renderLayer");
            if (lightLevel < 0 || lightLevel > 15) {
                throw new IllegalArgumentException("lightLevel must be 0..15: " + lightLevel);
            }
        }

        private static boolean isLowerHexSha256(String value) {
            if (value.length() != 64) {
                return false;
            }
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
                if (!hex) {
                    return false;
                }
            }
            return true;
        }
    }

    @FunctionalInterface
    interface CustomBlockVisualListener {
        void onCustomBlockVisualChanged(String worldName, int x, int y, int z);
    }

    /** Immutable snapshot of visuals in the chunk; empty when the chunk has none. */
    List<PlacedCustomBlockVisual> snapshotChunkVisuals(String worldName, int chunkX, int chunkZ);

    void addVisualListener(CustomBlockVisualListener listener);

    void removeVisualListener(CustomBlockVisualListener listener);
}
