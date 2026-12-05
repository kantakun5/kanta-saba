package dev.fugu.raid;

/** Validated per-module room footprint (8..25 inclusive). */
public record RaidRoomSize(int width, int depth) {
    public static final int MIN_SIZE = 8;
    public static final int MAX_SIZE = 25;

    public RaidRoomSize {
        if (width < MIN_SIZE || width > MAX_SIZE || depth < MIN_SIZE || depth > MAX_SIZE) {
            throw new IllegalArgumentException(
                    "Room size must be within 8..25: " + width + "x" + depth);
        }
    }
}
