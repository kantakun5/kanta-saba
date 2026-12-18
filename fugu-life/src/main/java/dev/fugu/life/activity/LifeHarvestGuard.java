package dev.fugu.life.activity;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * In-memory anti-farm guard for harvester/chef activities (B-245b Slice 3):
 * a 60-second sliding window for bamboo breaks (40 successes per player)
 * and a 30-second per-player/per-entity cooldown for milking. The clock is
 * injected so unit tests control time; all mutable state is guarded by
 * {@code synchronized} methods and stale entries are pruned on access.
 * {@code null} inputs fail closed (no consumption recorded).
 */
public final class LifeHarvestGuard {

    public static final long BAMBOO_WINDOW_MS = 60_000L;
    public static final int BAMBOO_MAX_PER_WINDOW = 40;
    public static final long MILK_COOLDOWN_MS = 30_000L;

    private record MilkKey(UUID playerId, UUID entityId) {
    }

    private final LongSupplier clockMs;
    private final Map<UUID, Deque<Long>> bambooSuccesses = new ConcurrentHashMap<>();
    private final Map<MilkKey, Long> lastMilkSuccess = new ConcurrentHashMap<>();

    public LifeHarvestGuard(LongSupplier clockMs) {
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs");
    }

    /** Convenience guard on the system clock. */
    public LifeHarvestGuard() {
        this(System::currentTimeMillis);
    }

    /**
     * Consumes one bamboo-break slot for {@code playerId} when fewer than
     * {@value #BAMBOO_MAX_PER_WINDOW} successes lie in the trailing
     * {@value #BAMBOO_WINDOW_MS} ms window. The 41st call in the window
     * returns {@code false} and records nothing.
     */
    public synchronized boolean tryConsumeBamboo(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        long now = clockMs.getAsLong();
        Deque<Long> successes = bambooSuccesses.computeIfAbsent(playerId, ignored -> new ArrayDeque<>());
        successes.removeIf(ts -> now - ts >= BAMBOO_WINDOW_MS);
        if (successes.size() >= BAMBOO_MAX_PER_WINDOW) {
            return false;
        }
        successes.addLast(now);
        return true;
    }

    /**
     * Returns {@code true} (and starts the cooldown) only when the same
     * player has not milked the same entity within
     * {@value #MILK_COOLDOWN_MS} ms.
     */
    public synchronized boolean tryMilk(UUID playerId, UUID entityId) {
        if (playerId == null || entityId == null) {
            return false;
        }
        long now = clockMs.getAsLong();
        lastMilkSuccess.entrySet().removeIf(entry -> now - entry.getValue() >= MILK_COOLDOWN_MS);
        MilkKey key = new MilkKey(playerId, entityId);
        Long last = lastMilkSuccess.get(key);
        if (last != null && now - last < MILK_COOLDOWN_MS) {
            return false;
        }
        lastMilkSuccess.put(key, now);
        return true;
    }

    /** Drops every bamboo/milk record for {@code playerId} (logout cleanup). */
    public synchronized void clear(UUID playerId) {
        if (playerId == null) {
            return;
        }
        bambooSuccesses.remove(playerId);
        lastMilkSuccess.keySet().removeIf(key -> key.playerId().equals(playerId));
    }

    public synchronized void clearAll() {
        bambooSuccesses.clear();
        lastMilkSuccess.clear();
    }
}
