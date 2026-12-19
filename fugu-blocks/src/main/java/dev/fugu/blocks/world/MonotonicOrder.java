package dev.fugu.blocks.world;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Wall-clock-independent three-axis order (B-233b design 2.4): (1) main-thread monotonic
 * {@code serverTick}, (2) JVM monotonic {@code System.nanoTime()}, (3) a durable generation
 * sequence ({@code boundary_step_seq} / {@code mirror_gen} / {@code reserved_gen} /
 * {@code piston_exec_gen}, surfaced here as one {@code durableSeq}). Wall-clock epoch stamps
 * are audit-only and deliberately absent from ordering decisions.
 */
public record MonotonicOrder(long serverTick, long monotonicNanos, long durableSeq) {

    public MonotonicOrder {
        if (serverTick < 0) {
            throw new IllegalArgumentException("serverTick must be >= 0: " + serverTick);
        }
        if (durableSeq < 0) {
            throw new IllegalArgumentException("durableSeq must be >= 0: " + durableSeq);
        }
        // monotonicNanos is System.nanoTime(): any long value is legal (arbitrary origin).
    }

    public static MonotonicOrder of(long serverTick, long monotonicNanos, long durableSeq) {
        return new MonotonicOrder(serverTick, monotonicNanos, durableSeq);
    }

    /** True when every axis is at or after {@code other} (independent-axis dominance). */
    public boolean isNotBefore(MonotonicOrder other) {
        return other != null
                && serverTick >= other.serverTick
                && monotonicNanos >= other.monotonicNanos
                && durableSeq >= other.durableSeq;
    }

    /** True when every axis is strictly after {@code other}. */
    public boolean isAfter(MonotonicOrder other) {
        return other != null
                && serverTick > other.serverTick
                && monotonicNanos > other.monotonicNanos
                && durableSeq > other.durableSeq;
    }

    /** Lexicographic comparison (tick, then nanos, then durable seq) for stable sorting. */
    public int compareTo(MonotonicOrder other) {
        int byTick = Long.compare(serverTick, other.serverTick);
        if (byTick != 0) {
            return byTick;
        }
        int byNanos = Long.compare(monotonicNanos, other.monotonicNanos);
        if (byNanos != 0) {
            return byNanos;
        }
        return Long.compare(durableSeq, other.durableSeq);
    }

    public Map<String, Object> toJsonMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("serverTick", serverTick);
        map.put("monotonicNanos", monotonicNanos);
        map.put("durableSeq", durableSeq);
        return map;
    }
}
