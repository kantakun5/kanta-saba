package dev.fugu.companion.fabric.media;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** Access-order cache. {@link #put} drops the least recently used value past {@code capacity}. */
public final class ThumbLru<T> {
    private final int capacity;
    private final LinkedHashMap<String, T> map;

    public ThumbLru(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity");
        }
        this.capacity = capacity;
        this.map = new LinkedHashMap<>(capacity, 0.75f, true);
    }

    public int size() {
        return map.size();
    }

    public boolean contains(String key) {
        return key != null && map.containsKey(key);
    }

    /** Refreshes recency. Null when absent or the key is null. */
    public T get(String key) {
        return key == null ? null : map.get(key);
    }

    public T remove(String key) {
        return key == null ? null : map.remove(key);
    }

    /**
     * Inserts and refreshes recency. The list is the previous value for this key (when replaced)
     * and then any entries past the cap, oldest first.
     */
    public List<T> put(String key, T value) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("key");
        }
        List<T> dropped = new ArrayList<>();
        T previous = map.put(key, value);
        if (previous != null && previous != value) {
            dropped.add(previous);
        }
        while (map.size() > capacity) {
            var iterator = map.entrySet().iterator();
            dropped.add(iterator.next().getValue());
            iterator.remove();
        }
        return dropped;
    }

    /** Drops keys that are not in {@code liveKeys}. A null set drops everything. */
    public List<T> retain(Set<String> liveKeys) {
        List<T> dropped = new ArrayList<>();
        var iterator = map.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (liveKeys == null || !liveKeys.contains(entry.getKey())) {
                dropped.add(entry.getValue());
                iterator.remove();
            }
        }
        return dropped;
    }
}
