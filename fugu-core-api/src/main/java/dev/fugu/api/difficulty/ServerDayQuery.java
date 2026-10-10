package dev.fugu.api.difficulty;

/**
 * Read-only operating-day difficulty for bridges (I-063).
 *
 * <p>Day 1 = +0%. Each later operating day adds {@link #percentPerDay()} (currently 8). No percent
 * cap.
 */
public interface ServerDayQuery {
    /** 1-based operating day (Paper uptime only). */
    int currentDay();

    /** {@code (currentDay - 1) * percentPerDay()}, never negative. */
    int difficultyPercent();

    /** Points added per day after Day 1. */
    int percentPerDay();

    /** {@code 1.0 + difficultyPercent()/100.0}. */
    default double difficultyMultiplier() {
        return 1.0 + (difficultyPercent() / 100.0);
    }
}
