package dev.fugu.life.skill;

/**
 * Isolated life clock (spec 3.6.5): server-side logical time only. Deadline checks
 * use {@link #effectiveNowMs()} so a once-observed deadline can never revive when
 * the wall clock moves backwards.
 */
public interface LifeClock {

    long nowMs();

    /** Whether a persisted clock regression is currently detected. */
    boolean isRegressionBlocked();

    /** Persisted maximum accepted instant; {@code 0} when none was accepted yet. */
    long maxAcceptedAtMs();

    default long effectiveNowMs() {
        return effectiveNowMs(nowMs());
    }

    default long effectiveNowMs(long nowMs) {
        return Math.max(nowMs, maxAcceptedAtMs());
    }
}
