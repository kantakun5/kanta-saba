package dev.fugu.media.bridge;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/** Sliding-window counter. One lock; keys are player ids or a global discord bucket. */
public final class RateGate {
    private final int limit;
    private final long windowMs;
    private final Map<String, Deque<Long>> hits = new HashMap<>();

    public RateGate(int limit, long windowMs) {
        if (limit <= 0 || windowMs <= 0) {
            throw new IllegalArgumentException("limit and window must be positive");
        }
        this.limit = limit;
        this.windowMs = windowMs;
    }

    public synchronized boolean allow(String key, long nowMs) {
        if (key == null || key.isBlank()) {
            return false;
        }
        Deque<Long> q = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        while (!q.isEmpty() && nowMs - q.peekFirst() > windowMs) {
            q.removeFirst();
        }
        if (q.size() >= limit) {
            return false;
        }
        q.addLast(nowMs);
        return true;
    }
}
