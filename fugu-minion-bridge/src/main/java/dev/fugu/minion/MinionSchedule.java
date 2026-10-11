package dev.fugu.minion;

/** Batch interval. Values outside 1..1440 minutes are clamped. */
public final class MinionSchedule {
    public static final int MAX_MINUTES = 24 * 60;

    private MinionSchedule() {}

    public static int minutes(int configured) {
        if (configured < 1) {
            return 1;
        }
        return Math.min(configured, MAX_MINUTES);
    }

    public static long intervalTicks(int configured) {
        return minutes(configured) * 60L * 20L;
    }
}
