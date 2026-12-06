package dev.fugu.fishing;

/**
 * Minecraft world-time window (0..23999 ticks per day) required for catching a fish species.
 */
public enum TimeWindow {
    ANY("常時"),
    DAY("昼"),
    NIGHT("夜"),
    DUSK_DAWN("朝夕");

    public static final long TICKS_PER_DAY = 24_000L;

    private final String jaLabel;

    TimeWindow(String jaLabel) {
        this.jaLabel = jaLabel;
    }

    public String jaLabel() {
        return jaLabel;
    }

    public boolean matches(long worldTime) {
        long t = Math.floorMod(worldTime, TICKS_PER_DAY);
        return switch (this) {
            case ANY -> true;
            case DAY -> t <= 12_000L;
            case NIGHT -> t >= 12_000L;
            case DUSK_DAWN -> (t >= 11_500L && t <= 13_500L) || t >= 22_500L || t <= 1_000L;
        };
    }
}
