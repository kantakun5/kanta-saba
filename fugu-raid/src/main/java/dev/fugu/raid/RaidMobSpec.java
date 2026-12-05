package dev.fugu.raid;

import java.util.Objects;

/** Pure-data mob spawn specification produced by P5 module synthesis. */
public record RaidMobSpec(
        int x,
        int y,
        int z,
        int floor,
        int cellX,
        int cellZ,
        int slotIndex,
        RaidMobArchetype archetype) {
    public RaidMobSpec {
        if (slotIndex < 0) {
            throw new IllegalArgumentException("slotIndex must be >= 0: " + slotIndex);
        }
        Objects.requireNonNull(archetype, "archetype");
    }

    /** Returns the 3D grid cell containing this mob spawn. */
    public RaidCell cell() {
        return new RaidCell(floor, cellX, cellZ);
    }
}
