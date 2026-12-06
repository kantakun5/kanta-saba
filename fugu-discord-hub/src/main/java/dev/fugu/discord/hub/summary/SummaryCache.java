package dev.fugu.discord.hub.summary;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Bounded LRU summary cache keyed by absence range, log tail timestamp, and line count. */
public final class SummaryCache {
    static final int DEFAULT_MAX_ENTRIES = 32;

    private final int maxEntries;
    private final Map<CacheKey, CacheEntry> entries;

    public SummaryCache() {
        this(DEFAULT_MAX_ENTRIES);
    }

    SummaryCache(int maxEntries) {
        this.maxEntries = Math.max(1, maxEntries);
        this.entries =
                new LinkedHashMap<>(16, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<CacheKey, CacheEntry> eldest) {
                        return size() > SummaryCache.this.maxEntries;
                    }
                };
    }

    public synchronized Optional<List<String>> get(
            long now, long rangeStart, long newestTs, int count, long windowMs) {
        if (windowMs <= 0) {
            return Optional.empty();
        }
        CacheKey key = new CacheKey(rangeStart, newestTs, count);
        CacheEntry current = entries.get(key);
        if (current == null) {
            return Optional.empty();
        }
        if (now - current.createdAt() > windowMs) {
            entries.remove(key);
            return Optional.empty();
        }
        return Optional.of(current.lines());
    }

    public synchronized void put(long now, long rangeStart, long newestTs, int count, List<String> lines) {
        entries.put(new CacheKey(rangeStart, newestTs, count), new CacheEntry(now, List.copyOf(lines)));
    }

    synchronized int size() {
        return entries.size();
    }

    private record CacheKey(long rangeStart, long newestTs, int count) {}

    private record CacheEntry(long createdAt, List<String> lines) {}
}
