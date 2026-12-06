package dev.fugu.enchant;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deduplicating queue for explosion-restored items. One snapshot key may be queued once; draining
 * returns the batch exactly once. The listener drains it on the following tick so the explosion
 * cannot destroy the dropped item.
 */
final class ExplosionDropQueue<T> {
    private final Map<String, T> entries = new LinkedHashMap<>();

    boolean offer(String key, T value) {
        if (key == null || key.isEmpty() || entries.containsKey(key)) {
            return false;
        }
        entries.put(key, value);
        return true;
    }

    boolean contains(String key) {
        return key != null && entries.containsKey(key);
    }

    List<T> drain() {
        List<T> batch = new ArrayList<>(entries.values());
        entries.clear();
        return batch;
    }

    int size() {
        return entries.size();
    }
}
