package dev.fugu.map.gateway.proxy;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * Thread-safe bounded LRU cache with optional per-entry TTL.
 */
public final class LruCache<K, V> {
    private record CacheEntry<V>(V value, long expiresAtMs) {
        boolean isExpired(long nowMs) {
            return expiresAtMs > 0L && nowMs >= expiresAtMs;
        }
    }

    private final int maxEntries;
    private final long ttlMs;
    private final LongSupplier clockMs;
    private final LinkedHashMap<K, CacheEntry<V>> map;

    public LruCache(int maxEntries) {
        this(maxEntries, 0L, System::currentTimeMillis);
    }

    public LruCache(int maxEntries, long ttlMs) {
        this(maxEntries, ttlMs, System::currentTimeMillis);
    }

    public LruCache(int maxEntries, long ttlMs, LongSupplier clockMs) {
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries must be > 0: " + maxEntries);
        }
        if (ttlMs < 0L) {
            throw new IllegalArgumentException("ttlMs must be >= 0: " + ttlMs);
        }
        this.maxEntries = maxEntries;
        this.ttlMs = ttlMs;
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs");
        this.map = new LinkedHashMap<>(Math.min(maxEntries, 64), 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, CacheEntry<V>> eldest) {
                return size() > LruCache.this.maxEntries;
            }
        };
    }

    public synchronized Optional<V> get(K key) {
        if (key == null) {
            return Optional.empty();
        }
        CacheEntry<V> entry = map.get(key);
        if (entry == null) {
            return Optional.empty();
        }
        if (entry.isExpired(clockMs.getAsLong())) {
            map.remove(key);
            return Optional.empty();
        }
        return Optional.of(entry.value());
    }

    public synchronized void put(K key, V value) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        long expiresAt = ttlMs > 0L ? clockMs.getAsLong() + ttlMs : 0L;
        map.put(key, new CacheEntry<>(value, expiresAt));
    }

    public synchronized void remove(K key) {
        if (key != null) {
            map.remove(key);
        }
    }

    public synchronized void clear() {
        map.clear();
    }

    public synchronized int size() {
        return map.size();
    }

    public int maxEntries() {
        return maxEntries;
    }
}
