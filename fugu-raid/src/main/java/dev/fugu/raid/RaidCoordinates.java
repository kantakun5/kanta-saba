package dev.fugu.raid;

import java.util.List;
import java.util.Objects;

/** Pure-Java single source of truth for multi-floor coordinates, separation, and world border math. */
public final class RaidCoordinates {
    private RaidCoordinates() {}

    public static int floorOriginX(int floor, int floorSeparationX) {
        return floor * floorSeparationX;
    }

    public static int slotOriginX(
            int floor, int cellX, int cellStride, int floorSeparationX) {
        return floorOriginX(floor, floorSeparationX) + cellX * cellStride;
    }

    public static int slotOriginZ(int cellZ, int cellStride) {
        return cellZ * cellStride;
    }

    public static double cellCenterX(
            RaidCell cell, int cellStride, int floorSeparationX) {
        Objects.requireNonNull(cell, "cell");
        return slotOriginX(cell.floor(), cell.x(), cellStride, floorSeparationX)
                + cellStride / 2
                + 0.5;
    }

    public static double cellCenterZ(RaidCell cell, int cellStride) {
        Objects.requireNonNull(cell, "cell");
        return slotOriginZ(cell.z(), cellStride) + cellStride / 2 + 0.5;
    }

    /**
     * Feet Y when standing on the room floor. Contract (B-230): the floor block itself is at
     * {@code floorY} (local Y 0 in {@code RaidRoomTemplate}), chests/mobs/detector blocks sit at
     * {@code floorY + 1}, so a player/entity standing on the floor surface has feet at
     * {@code floorY + 1.0}. Callers must not add another +1 (double correction).
     */
    public static double playerFeetY(int floorY) {
        return floorY + 1.0;
    }

    public static int detectorX(
            int floor, int cellX, int cellStride, int floorSeparationX) {
        return slotOriginX(floor, cellX, cellStride, floorSeparationX) + cellStride / 2;
    }

    public static int detectorX(RaidCell cell, int cellStride, int floorSeparationX) {
        Objects.requireNonNull(cell, "cell");
        return detectorX(cell.floor(), cell.x(), cellStride, floorSeparationX);
    }

    public static int detectorY(int floorY) {
        return floorY + 1;
    }

    public static int detectorZ(int cellZ, int cellStride) {
        return slotOriginZ(cellZ, cellStride) + cellStride / 2;
    }

    public static int detectorZ(RaidCell cell, int cellStride) {
        Objects.requireNonNull(cell, "cell");
        return detectorZ(cell.z(), cellStride);
    }

    /**
     * Feet Y when standing <em>on top of</em> a detector/lodestone block at {@code detectorY}
     * (the block occupies {@code detectorY}, its top surface is {@code detectorY + 1.0}).
     * This is intentionally one block above {@link #playerFeetY(int)} for the same floor
     * because {@code detectorY(floorY) == floorY + 1} is a solid block on the floor: extraction
     * and elevator destinations stand on that block, ordinary floor spawns do not.
     */
    public static double feetYFromDetectorY(int detectorY) {
        return detectorY + 1.0;
    }

    public static int effectiveFloorSeparationX(
            int configuredSepX, int floorSpanX, int viewDistanceChunks) {
        int minGap = Math.max(128, Math.max(2, viewDistanceChunks) * 16 + 16);
        int minSep = floorSpanX + minGap;
        int maxSep = Math.max(1024, minSep + 64);
        return Math.max(minSep, Math.min(maxSep, configuredSepX));
    }

    public static WorldBorderSpec worldBorderFor(List<RaidBuildBounds> regions) {
        if (regions == null || regions.isEmpty()) {
            throw new IllegalArgumentException("regions must not be empty");
        }
        RaidBuildBounds union = RaidBuildBounds.unionAll(regions);
        double spanX = (double) union.maxX() - union.minX() + 1.0;
        double spanZ = (double) union.maxZ() - union.minZ() + 1.0;
        double centerX = ((double) union.minX() + union.maxX() + 1.0) / 2.0;
        double centerZ = ((double) union.minZ() + union.maxZ() + 1.0) / 2.0;
        double size = Math.max(512.0, Math.max(spanX, spanZ) + 128.0);
        return new WorldBorderSpec(centerX, centerZ, size);
    }

    public record WorldBorderSpec(double centerX, double centerZ, double size) {}
}
