package dev.fugu.combat.core;

import java.util.ArrayDeque;
import java.util.Deque;

/** Pure rolling DPS/total/max-hit tracker for training dummies. */
public final class TrainingDummyMetrics {
    public static final long WINDOW_MS = 5_000L;
    public static final long IDLE_RESET_MS = 10_000L;

    public enum DummyProfile {
        NORMAL("normal", "通常", 1.0),
        ELITE("elite", "精英", 1.0),
        BOSS("boss", "ボス", 0.70);

        private final String id;
        private final String display;
        private final double damageMultiplier;

        DummyProfile(String id, String display, double damageMultiplier) {
            this.id = id;
            this.display = display;
            this.damageMultiplier = damageMultiplier;
        }

        public String id() {
            return id;
        }

        public String display() {
            return display;
        }

        public double damageMultiplier() {
            return damageMultiplier;
        }

        public DummyProfile next() {
            DummyProfile[] values = values();
            return values[(ordinal() + 1) % values.length];
        }

        public static DummyProfile fromId(String raw) {
            if (raw == null || raw.isBlank()) {
                return NORMAL;
            }
            for (DummyProfile p : values()) {
                if (p.id.equalsIgnoreCase(raw.trim()) || p.name().equalsIgnoreCase(raw.trim())) {
                    return p;
                }
            }
            return NORMAL;
        }
    }

    private record Hit(long timestampMs, double damage) {}

    private final Deque<Hit> window = new ArrayDeque<>();
    private double windowSum;
    private double total;
    private double maxHit;
    private int hits;
    private int reactions;
    private long lastHitAtMs;

    public synchronized void recordHit(double damage, long nowMs) {
        if (damage <= 0.0 || !Double.isFinite(damage)) {
            return;
        }
        if (lastHitAtMs > 0L && nowMs - lastHitAtMs > IDLE_RESET_MS) {
            reset();
        }
        prune(nowMs);
        window.addLast(new Hit(nowMs, damage));
        windowSum += damage;
        total += damage;
        if (damage > maxHit) {
            maxHit = damage;
        }
        hits++;
        lastHitAtMs = nowMs;
    }

    /** Prunes stale hits and resets everything after 10s of inactivity. Returns true if reset occurred. */
    public synchronized boolean refresh(long nowMs) {
        if ((hits > 0 || reactions > 0) && lastHitAtMs > 0L && nowMs - lastHitAtMs > IDLE_RESET_MS) {
            reset();
            return true;
        }
        prune(nowMs);
        return false;
    }

    public synchronized void recordReaction() {
        reactions++;
    }

    public synchronized void recordReaction(long nowMs) {
        if (lastHitAtMs > 0L && nowMs - lastHitAtMs > IDLE_RESET_MS) {
            reset();
        }
        reactions++;
        lastHitAtMs = nowMs;
    }

    public synchronized int reactions() {
        return reactions;
    }

    public synchronized double dps5s(long nowMs) {
        refresh(nowMs);
        return Math.max(0.0, windowSum) / 5.0;
    }

    public synchronized double total() {
        return total;
    }

    public synchronized double maxHit() {
        return maxHit;
    }

    public synchronized int hits() {
        return hits;
    }

    public synchronized boolean active(long nowMs) {
        refresh(nowMs);
        return hits > 0;
    }

    public synchronized void reset() {
        window.clear();
        windowSum = 0.0;
        total = 0.0;
        maxHit = 0.0;
        hits = 0;
        reactions = 0;
        lastHitAtMs = 0L;
    }

    private void prune(long nowMs) {
        long cutoff = nowMs - WINDOW_MS;
        while (!window.isEmpty() && window.peekFirst().timestampMs() < cutoff) {
            windowSum -= window.removeFirst().damage();
        }
        if (windowSum < 0.0 || window.isEmpty()) {
            windowSum = 0.0;
        }
    }
}
