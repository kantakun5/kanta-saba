package dev.fugu.tv.core.furniture;

import java.util.Locale;

/**
 * Cardinal facing with the same right-handed convention as the other Fugu 3D furniture:
 * outward normal {@code (modX, modZ)} and viewer-right {@code (rightX, rightZ)} satisfy
 * {@code right x up = normal}. ItemDisplay yaw is {@code opposite().yawDegrees()}.
 */
public enum TvFacing {
    NORTH(0, -1, -1, 0, 180.0f),
    SOUTH(0, 1, 1, 0, 0.0f),
    EAST(1, 0, 0, -1, -90.0f),
    WEST(-1, 0, 0, 1, 90.0f);

    private final int modX;
    private final int modZ;
    private final int rightX;
    private final int rightZ;
    private final float yawDegrees;

    TvFacing(int modX, int modZ, int rightX, int rightZ, float yawDegrees) {
        this.modX = modX;
        this.modZ = modZ;
        this.rightX = rightX;
        this.rightZ = rightZ;
        this.yawDegrees = yawDegrees;
    }

    public int modX() {
        return modX;
    }

    public int modZ() {
        return modZ;
    }

    public int rightX() {
        return rightX;
    }

    public int rightZ() {
        return rightZ;
    }

    public float yawDegrees() {
        return yawDegrees;
    }

    public float itemDisplayYawDegrees() {
        return opposite().yawDegrees();
    }

    public TvFacing opposite() {
        return switch (this) {
            case NORTH -> SOUTH;
            case SOUTH -> NORTH;
            case EAST -> WEST;
            case WEST -> EAST;
        };
    }

    public static TvFacing parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "NORTH" -> NORTH;
            case "SOUTH" -> SOUTH;
            case "EAST" -> EAST;
            case "WEST" -> WEST;
            default -> null;
        };
    }

    public static TvFacing fromLookDirection(double dirX, double dirZ) {
        if (Math.abs(dirX) >= Math.abs(dirZ)) {
            return dirX >= 0.0d ? WEST : EAST;
        }
        return dirZ >= 0.0d ? NORTH : SOUTH;
    }
}
