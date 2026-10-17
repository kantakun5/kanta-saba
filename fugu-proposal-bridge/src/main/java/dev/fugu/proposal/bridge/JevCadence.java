package dev.fugu.proposal.bridge;

/** When an automatic JEV pass may start. */
public final class JevCadence {
    /** Minimum time between automatic JEV calls. */
    public static final long MIN_GAP_MILLIS = 600_000L;

    private JevCadence() {}

    public static boolean paused(long nowEpochSec, long pausedUntilEpochSec) {
        return pausedUntilEpochSec > nowEpochSec;
    }

    public static boolean gapOpen(long nowMillis, long lastMillis, long minGapMillis) {
        return lastMillis <= 0L || nowMillis - lastMillis >= minGapMillis;
    }
}
