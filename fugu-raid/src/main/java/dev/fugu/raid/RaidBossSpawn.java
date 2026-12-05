package dev.fugu.raid;

import java.util.Objects;

/** Immutable boss spawn anchor at the center {@code (M, floorY + 1, M)} of the {@code BOSS_ARENA} cell. */
public record RaidBossSpawn(int floor, int x, int y, int z, RaidCell cell) {
    public RaidBossSpawn {
        if (floor < 0) {
            throw new IllegalArgumentException("floor must be >= 0");
        }
        Objects.requireNonNull(cell, "cell");
    }

    public double centerX() {
        return x + 0.5;
    }

    public double centerY() {
        return y;
    }

    public double centerZ() {
        return z + 0.5;
    }
}
