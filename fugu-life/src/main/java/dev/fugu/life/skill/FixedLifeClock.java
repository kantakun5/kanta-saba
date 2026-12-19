package dev.fugu.life.skill;

/** Mutable fixed-fixture clock for isolated tests. Never reads the system clock. */
public final class FixedLifeClock implements LifeClock {

    private long nowMs;
    private long maxAcceptedAtMs;
    private boolean regressionBlocked;

    public FixedLifeClock(long nowMs) {
        this(nowMs, nowMs, false);
    }

    public FixedLifeClock(long nowMs, long maxAcceptedAtMs, boolean regressionBlocked) {
        if (nowMs < 0 || maxAcceptedAtMs < 0) {
            throw new IllegalArgumentException("clock values must be >= 0");
        }
        this.nowMs = nowMs;
        this.maxAcceptedAtMs = maxAcceptedAtMs;
        this.regressionBlocked = regressionBlocked;
    }

    @Override
    public synchronized long nowMs() {
        return nowMs;
    }

    @Override
    public synchronized boolean isRegressionBlocked() {
        return regressionBlocked;
    }

    @Override
    public synchronized long maxAcceptedAtMs() {
        return maxAcceptedAtMs;
    }

    public synchronized void setNowMs(long nowMs) {
        if (nowMs < 0) {
            throw new IllegalArgumentException("nowMs must be >= 0");
        }
        this.nowMs = nowMs;
    }

    public synchronized void advanceTo(long nowMs) {
        setNowMs(nowMs);
    }

    public synchronized void setMaxAcceptedAtMs(long maxAcceptedAtMs) {
        if (maxAcceptedAtMs < 0) {
            throw new IllegalArgumentException("maxAcceptedAtMs must be >= 0");
        }
        this.maxAcceptedAtMs = maxAcceptedAtMs;
    }

    public synchronized void setRegressionBlocked(boolean regressionBlocked) {
        this.regressionBlocked = regressionBlocked;
    }
}
