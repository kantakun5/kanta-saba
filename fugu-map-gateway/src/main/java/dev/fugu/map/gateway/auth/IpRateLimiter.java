package dev.fugu.map.gateway.auth;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounded sliding-window per-IP rate limiter (default: 10 requests/minute, max 10,000 IPs).
 */
public final class IpRateLimiter {
    public static final int DEFAULT_MAX_REQUESTS = 10;
    public static final long DEFAULT_WINDOW_MS = 60_000L;
    public static final int DEFAULT_MAX_ENTRIES = 10_000;

    private final int maxRequests;
    private final long windowMs;
    private final int maxEntries;
    private final LinkedHashMap<String, ArrayDeque<Long>> buckets = new LinkedHashMap<>(16, 0.75f, true);
    private long ops;

    public IpRateLimiter() {
        this(DEFAULT_MAX_REQUESTS, DEFAULT_WINDOW_MS, DEFAULT_MAX_ENTRIES);
    }

    public IpRateLimiter(int maxRequests, long windowMs) {
        this(maxRequests, windowMs, DEFAULT_MAX_ENTRIES);
    }

    public IpRateLimiter(int maxRequests, long windowMs, int maxEntries) {
        if (maxRequests < 1) {
            throw new IllegalArgumentException("maxRequests must be >= 1");
        }
        if (windowMs < 1_000L) {
            throw new IllegalArgumentException("windowMs must be >= 1000");
        }
        if (maxEntries < 1) {
            throw new IllegalArgumentException("maxEntries must be >= 1");
        }
        this.maxRequests = maxRequests;
        this.windowMs = windowMs;
        this.maxEntries = maxEntries;
    }

    public synchronized boolean tryAcquire(String clientIp, long nowMs) {
        String key = normalizeIp(clientIp);
        long cutoff = nowMs - windowMs;
        ops++;
        if (buckets.size() >= maxEntries || (ops & 0xFFL) == 0L) {
            purgeIdleLocked(cutoff);
        }
        if (!buckets.containsKey(key) && buckets.size() >= maxEntries) {
            Iterator<Map.Entry<String, ArrayDeque<Long>>> it = buckets.entrySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
        ArrayDeque<Long> timestamps = buckets.computeIfAbsent(key, ignored -> new ArrayDeque<>(maxRequests));
        while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
            timestamps.pollFirst();
        }
        if (timestamps.size() >= maxRequests) {
            return false;
        }
        timestamps.addLast(nowMs);
        return true;
    }

    public synchronized int size() {
        return buckets.size();
    }

    public int maxRequests() {
        return maxRequests;
    }

    public long windowMs() {
        return windowMs;
    }

    public int maxEntries() {
        return maxEntries;
    }

    private void purgeIdleLocked(long cutoff) {
        Iterator<Map.Entry<String, ArrayDeque<Long>>> it = buckets.entrySet().iterator();
        while (it.hasNext()) {
            ArrayDeque<Long> q = it.next().getValue();
            while (!q.isEmpty() && q.peekFirst() <= cutoff) {
                q.pollFirst();
            }
            if (q.isEmpty()) {
                it.remove();
            }
        }
    }

    private static String normalizeIp(String clientIp) {
        if (clientIp == null || clientIp.isBlank()) {
            return "unknown";
        }
        return clientIp.trim();
    }
}
