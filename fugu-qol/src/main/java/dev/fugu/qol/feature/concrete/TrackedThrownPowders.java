package dev.fugu.qol.feature.concrete;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Bounded in-memory tracking of thrown concrete-powder drops (§3.1 Q-10): at most {@value #MAX_PER_PLAYER}
 * per player and a maximum lifetime of {@value #MAX_LIFETIME_TICKS} ticks. Only tracked entities are
 * polled by the 1-tick landing task; there is no world scan. Entries are invalidated immediately on
 * death, removal, or a merge with an untracked / different-owner item.
 */
public final class TrackedThrownPowders {

    public static final int MAX_PER_PLAYER = 32;
    public static final long MAX_LIFETIME_TICKS = 200L;

    public record Entry(UUID throwerUuid, UUID itemEntityUuid, long sourceGen, long registeredTick) {}

    public enum RegisterResult {
        REGISTERED,
        REJECTED_CAPACITY,
        REJECTED_DUPLICATE
    }

    private final Map<UUID, Entry> byEntity = new LinkedHashMap<>();

    public synchronized RegisterResult register(Entry entry) {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(entry.throwerUuid(), "throwerUuid");
        Objects.requireNonNull(entry.itemEntityUuid(), "itemEntityUuid");
        if (byEntity.containsKey(entry.itemEntityUuid())) {
            return RegisterResult.REJECTED_DUPLICATE;
        }
        long count = 0;
        for (Entry e : byEntity.values()) {
            if (e.throwerUuid().equals(entry.throwerUuid())) {
                count++;
            }
        }
        if (count >= MAX_PER_PLAYER) {
            return RegisterResult.REJECTED_CAPACITY;
        }
        byEntity.put(entry.itemEntityUuid(), entry);
        return RegisterResult.REGISTERED;
    }

    public synchronized boolean isTracked(UUID itemEntityUuid) {
        return itemEntityUuid != null && byEntity.containsKey(itemEntityUuid);
    }

    public synchronized Entry get(UUID itemEntityUuid) {
        return itemEntityUuid == null ? null : byEntity.get(itemEntityUuid);
    }

    public synchronized boolean remove(UUID itemEntityUuid) {
        return itemEntityUuid != null && byEntity.remove(itemEntityUuid) != null;
    }

    /** Death / logout invalidation: every tracked drop by this thrower is dropped. */
    public synchronized int invalidateThrower(UUID throwerUuid) {
        if (throwerUuid == null) {
            return 0;
        }
        List<UUID> doomed = new ArrayList<>();
        for (Entry e : byEntity.values()) {
            if (throwerUuid.equals(e.throwerUuid())) {
                doomed.add(e.itemEntityUuid());
            }
        }
        doomed.forEach(byEntity::remove);
        return doomed.size();
    }

    /**
     * Merge invalidation (§3.1 Q-10, symmetric): whichever side is tracked, tracking survives only
     * when BOTH sides are tracked by the same thrower with the same source generation. An untracked
     * or differently-owned counterpart immediately invalidates the tracked side (never transfers).
     */
    public synchronized boolean invalidateOnMerge(UUID sourceEntityUuid, UUID targetEntityUuid) {
        Entry source = sourceEntityUuid == null ? null : byEntity.get(sourceEntityUuid);
        Entry target = targetEntityUuid == null ? null : byEntity.get(targetEntityUuid);
        if (source == null && target == null) {
            return false;
        }
        boolean valid =
                source != null
                        && target != null
                        && target.throwerUuid().equals(source.throwerUuid())
                        && target.sourceGen() == source.sourceGen();
        if (valid) {
            return false;
        }
        if (source != null) {
            byEntity.remove(sourceEntityUuid);
        }
        if (target != null) {
            byEntity.remove(targetEntityUuid);
        }
        return true;
    }

    /** Removes entries whose age exceeds the lifetime; returns the removed entries. */
    public synchronized List<Entry> pruneExpired(long currentTick) {
        List<Entry> removed = new ArrayList<>();
        var it = byEntity.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (currentTick - e.registeredTick() > MAX_LIFETIME_TICKS) {
                removed.add(e);
                it.remove();
            }
        }
        return removed;
    }

    /** Snapshot for the 1-tick landing poll (tracked entities only, never a world scan). */
    public synchronized List<Entry> snapshot() {
        return List.copyOf(byEntity.values());
    }

    public synchronized int size() {
        return byEntity.size();
    }

    public synchronized int countFor(UUID throwerUuid) {
        if (throwerUuid == null) {
            return 0;
        }
        int n = 0;
        for (Entry e : byEntity.values()) {
            if (throwerUuid.equals(e.throwerUuid())) {
                n++;
            }
        }
        return n;
    }
}
