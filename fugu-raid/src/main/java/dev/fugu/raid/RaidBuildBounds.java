package dev.fugu.raid;

import java.util.List;

/** Inclusive 3D axis-aligned bounding box for synthesized raid regions. */
public record RaidBuildBounds(int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
    public RaidBuildBounds {
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("Invalid bounds: min must be <= max");
        }
    }

    public static RaidBuildBounds forLayout(
            int width, int depth, int moduleSize, int floorY, int interiorHeight) {
        return forFloor(0, width, depth, moduleSize, floorY, interiorHeight);
    }

    public static RaidBuildBounds forFloor(
            int floorOriginX,
            int width,
            int depth,
            int cellStride,
            int floorY,
            int interiorHeight) {
        if (width < 1 || depth < 1 || cellStride < 1 || interiorHeight < 0) {
            throw new IllegalArgumentException("Invalid layout dimensions for bounds");
        }
        return new RaidBuildBounds(
                floorOriginX,
                floorOriginX + width * cellStride - 1,
                floorY,
                floorY + interiorHeight + 1,
                0,
                depth * cellStride - 1);
    }

    public static RaidBuildBounds initialClearBounds(
            int width,
            int depth,
            int moduleSize,
            int floorY,
            int interiorHeight,
            int worldMinY,
            int worldMaxY) {
        return floorClearBounds(
                0, width, depth, moduleSize, floorY, interiorHeight, worldMinY, worldMaxY);
    }

    public static RaidBuildBounds floorClearBounds(
            int floorOriginX,
            int width,
            int depth,
            int cellStride,
            int floorY,
            int interiorHeight,
            int worldMinY,
            int worldMaxY) {
        if (width < 1 || depth < 1 || cellStride < 1 || interiorHeight < 0) {
            throw new IllegalArgumentException("Invalid layout dimensions for clear bounds");
        }
        if (worldMinY > worldMaxY) {
            throw new IllegalArgumentException("worldMinY must be <= worldMaxY");
        }
        int minY = Math.max(worldMinY, floorY - 4);
        int maxY = Math.min(worldMaxY, floorY + interiorHeight + 5);
        return new RaidBuildBounds(
                floorOriginX - 4,
                floorOriginX + width * cellStride + 4,
                minY,
                maxY,
                -4,
                depth * cellStride + 4);
    }

    public static RaidBuildBounds unionAll(List<RaidBuildBounds> regions) {
        if (regions == null || regions.isEmpty()) {
            throw new IllegalArgumentException("regions must not be empty");
        }
        RaidBuildBounds acc = regions.get(0);
        for (int i = 1; i < regions.size(); i++) {
            acc = acc.union(regions.get(i));
        }
        return acc;
    }

    public boolean intersects(RaidBuildBounds other) {
        if (other == null) {
            return false;
        }
        return minX <= other.maxX
                && maxX >= other.minX
                && minY <= other.maxY
                && maxY >= other.minY
                && minZ <= other.maxZ
                && maxZ >= other.minZ;
    }

    public RaidBuildBounds union(RaidBuildBounds other) {
        if (other == null) {
            return this;
        }
        return new RaidBuildBounds(
                Math.min(minX, other.minX),
                Math.max(maxX, other.maxX),
                Math.min(minY, other.minY),
                Math.max(maxY, other.maxY),
                Math.min(minZ, other.minZ),
                Math.max(maxZ, other.maxZ));
    }

    public boolean contains(int x, int y, int z) {
        return x >= minX
                && x <= maxX
                && y >= minY
                && y <= maxY
                && z >= minZ
                && z <= maxZ;
    }
}
