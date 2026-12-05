package dev.fugu.raid;

import java.util.Objects;

/** Pure-Java interior height mapping per {@link RaidModuleType}. */
public final class RaidRoomHeight {
    public static final int MIN_INTERIOR_HEIGHT = 5;
    public static final int DEFAULT_INTERIOR_HEIGHT = 6;
    public static final int MAX_INTERIOR_HEIGHT = 9;
    public static final int STUB_OPEN_HEIGHT = 3;
    public static final int STUB_CEILING_LY = 4;

    private RaidRoomHeight() {}

    /** Returns the interior ceiling height in blocks for {@code type}. */
    public static int interiorHeight(RaidModuleType type) {
        Objects.requireNonNull(type, "type");
        return switch (type) {
            case CORRIDOR -> 5;
            case ENTRANCE, ELEVATOR, LOOT, SECONDARY_EXIT, EXIT -> 6;
            case JUNCTION -> 7;
            case BOSS_ARENA -> 9;
        };
    }

    /** Returns the interior height for {@code cell} in {@code layout}, or {@code fallbackHeight} if legacy. */
    public static int interiorHeightForCell(
            RaidLayout layout, RaidCell cell, int fallbackHeight, boolean legacySingleFloor) {
        if (legacySingleFloor || layout == null || cell == null || layout.floorCount() < 2) {
            return fallbackHeight;
        }
        return interiorHeight(layout.type(cell));
    }
}
