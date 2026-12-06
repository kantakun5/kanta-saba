package dev.fugu.enchant;

import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory "player placed" block positions for the Silk ticket guard (B-131 PC-06).
 *
 * <p>Positions are world:x:y:z keys. Falling/piston movement transfers the marker to the new
 * position; fluid/burn/fade/explosion removes it. The set has a hard size ceiling; hitting it only
 * weakens the guard (a placed block may roll once), never blocks play.
 */
final class PlacedBlockTracker {
    private final int maxEntries;
    private final Set<String> keys = ConcurrentHashMap.newKeySet();

    PlacedBlockTracker(int maxEntries) {
        this.maxEntries = Math.max(1, maxEntries);
    }

    boolean add(String key) {
        if (key == null || key.isEmpty() || keys.contains(key)) {
            return false;
        }
        if (keys.size() >= maxEntries) {
            keys.clear();
        }
        return keys.add(key);
    }

    boolean remove(String key) {
        return key != null && keys.remove(key);
    }

    boolean contains(String key) {
        return key != null && keys.contains(key);
    }

    /**
     * Move a marker from {@code from} to {@code to}. Returns false (and adds nothing) when the old
     * position was not tracked, so natural blocks are never promoted to "player placed".
     */
    boolean transfer(String from, String to) {
        if (from == null || to == null || from.equals(to)) {
            return false;
        }
        if (!keys.remove(from)) {
            return false;
        }
        add(to);
        return true;
    }

    /** Apply piston movements atomically; markers not in the move map stay where they are. */
    void transferAll(Map<String, String> moves) {
        if (moves == null || moves.isEmpty()) {
            return;
        }
        Set<String> next = new HashSet<>(keys);
        Set<String> destinations = new HashSet<>();
        boolean changed = false;
        for (Map.Entry<String, String> move : moves.entrySet()) {
            String from = move.getKey();
            String to = move.getValue();
            if (from == null || to == null || from.equals(to)) {
                continue;
            }
            if (next.remove(from)) {
                // Do not remove `to` even when it was another moved marker: that position is the
                // new home of this block as well (piston chains / overlaps).
                destinations.add(to);
                changed = true;
            }
        }
        if (!changed) {
            return;
        }
        next.addAll(destinations);
        if (next.size() > maxEntries) {
            keys.clear();
            return;
        }
        keys.clear();
        keys.addAll(next);
    }

    void removeAll(Collection<String> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        for (String value : values) {
            remove(value);
        }
    }

    int size() {
        return keys.size();
    }

    void clear() {
        keys.clear();
    }
}
