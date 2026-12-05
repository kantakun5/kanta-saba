package dev.fugu.raid;

import java.util.Objects;

/** Immutable extraction anchor point (primary or secondary lodestone). */
public record RaidExtractPoint(
        String id,
        int floor,
        int x,
        int y,
        int z,
        RaidCell cell) {

    public static final String PRIMARY_ID = "primary";
    public static final String SECONDARY_ID = "secondary";

    public RaidExtractPoint {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        if (floor < 0) {
            throw new IllegalArgumentException("floor must be >= 0");
        }
        Objects.requireNonNull(cell, "cell");
    }

    public boolean isPrimary() {
        return PRIMARY_ID.equals(id);
    }

    public boolean isSecondary() {
        return SECONDARY_ID.equals(id);
    }

    /** Block X of the lodestone detector/marker. */
    public int detectorX() {
        return x;
    }

    /** Block Y of the lodestone detector/marker (floorY + 1). */
    public int detectorY() {
        return y;
    }

    /** Block Z of the lodestone detector/marker. */
    public int detectorZ() {
        return z;
    }

    /** World center X of the extraction anchor (x + 0.5). */
    public double centerX() {
        return x + 0.5;
    }

    /** Standing feet Y on top of the lodestone (y + 1.0 = floorY + 2.0). */
    public double centerY() {
        return RaidCoordinates.feetYFromDetectorY(y);
    }

    /** World center Z of the extraction anchor (z + 0.5). */
    public double centerZ() {
        return z + 0.5;
    }
}
