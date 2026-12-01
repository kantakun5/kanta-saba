package dev.fugu.villager;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Serializes in-flight purchases per (villager, recipeIndex) so concurrent buyers cannot race on
 * the last remaining stock and drive {@code uses > maxUses} (BUG-041).
 */
final class RecipeLockTable {
    record Key(UUID villagerId, int recipeIndex) {}

    enum AcquireResult {
        ACQUIRED,
        SOLD_OUT,
        BUSY
    }

    private final ConcurrentHashMap<Key, UUID> locks = new ConcurrentHashMap<>();

    AcquireResult tryAcquire(UUID villagerId, int recipeIndex, UUID playerId, int uses, int maxUses) {
        Objects.requireNonNull(villagerId, "villagerId");
        Objects.requireNonNull(playerId, "playerId");
        if (maxUses > 0 && uses >= maxUses) {
            return AcquireResult.SOLD_OUT;
        }
        Key key = new Key(villagerId, recipeIndex);
        UUID existing = locks.putIfAbsent(key, playerId);
        if (existing != null) {
            return AcquireResult.BUSY;
        }
        return AcquireResult.ACQUIRED;
    }

    void release(UUID villagerId, int recipeIndex, UUID playerId) {
        if (villagerId == null || playerId == null) {
            return;
        }
        locks.remove(new Key(villagerId, recipeIndex), playerId);
    }

    boolean isLocked(UUID villagerId, int recipeIndex) {
        return locks.containsKey(new Key(villagerId, recipeIndex));
    }
}
