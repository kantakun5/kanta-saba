package dev.fugu.life.activity;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * In-memory anti-farm guard for architect placements (B-245b Slice 3):
 * (1) placing the material the same player just broke in the same world
 * within 60 seconds is denied, (2) re-placing at the same coordinate
 * within 15 minutes is denied, and (3) at most 35 rewarded placements per
 * player per trailing 60 seconds. Every placement attempt refreshes the
 * coordinate history, so denied coordinates stay blocked. The clock is
 * injected; stale entries are pruned on access and {@code null} inputs
 * fail closed.
 */
public final class LifeArchitectGuard {

    public static final long BREAK_WINDOW_MS = 60_000L;
    public static final long COORD_WINDOW_MS = 900_000L;
    public static final long REWARD_WINDOW_MS = 60_000L;
    public static final int MAX_REWARDED_PER_WINDOW = 35;

    private record BreakKey(String worldId, String materialName) {
    }

    private record CoordKey(String worldId, int x, int y, int z) {
    }

    private static final class PlayerState {
        private final Map<BreakKey, Long> lastBreakByWorldMaterial = new HashMap<>();
        private final Map<CoordKey, Long> lastPlacementByCoord = new HashMap<>();
        private final Deque<Long> rewardedPlacements = new ArrayDeque<>();
    }

    private final LongSupplier clockMs;
    private final Map<UUID, PlayerState> states = new HashMap<>();

    public LifeArchitectGuard(LongSupplier clockMs) {
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs");
    }

    /** Convenience guard on the system clock. */
    public LifeArchitectGuard() {
        this(System::currentTimeMillis);
    }

    /**
     * Decides whether a placement may be rewarded, in this order: recent
     * self-break of the same material in the same world (60 s), recent
     * placement attempt at the same coordinate (15 min), then the
     * rewarded-placement cap (35 per trailing minute). Coordinate history
     * is refreshed on every attempt, allowed or denied.
     */
    public synchronized boolean allowPlacement(UUID playerId, String worldId, int x, int y,
                                               int z, String materialName) {
        if (playerId == null || worldId == null || materialName == null) {
            return false;
        }
        String material = materialName.trim().toUpperCase(Locale.ROOT);
        if (material.isEmpty()) {
            return false;
        }
        long now = clockMs.getAsLong();
        PlayerState state = states.computeIfAbsent(playerId, ignored -> new PlayerState());
        prune(state, now);
        CoordKey coord = new CoordKey(worldId, x, y, z);
        if (state.lastBreakByWorldMaterial.containsKey(new BreakKey(worldId, material))) {
            state.lastPlacementByCoord.put(coord, now);
            return false;
        }
        if (state.lastPlacementByCoord.containsKey(coord)) {
            state.lastPlacementByCoord.put(coord, now);
            return false;
        }
        if (state.rewardedPlacements.size() >= MAX_REWARDED_PER_WINDOW) {
            state.lastPlacementByCoord.put(coord, now);
            return false;
        }
        state.lastPlacementByCoord.put(coord, now);
        state.rewardedPlacements.addLast(now);
        return true;
    }

    /** Records a self break for the same-material cancellation window. */
    public synchronized void recordBreak(UUID playerId, String worldId, String materialName) {
        if (playerId == null || worldId == null || materialName == null) {
            return;
        }
        String material = materialName.trim().toUpperCase(Locale.ROOT);
        if (material.isEmpty()) {
            return;
        }
        long now = clockMs.getAsLong();
        PlayerState state = states.computeIfAbsent(playerId, ignored -> new PlayerState());
        prune(state, now);
        state.lastBreakByWorldMaterial.put(new BreakKey(worldId, material), now);
    }

    /** Drops every guard record for {@code playerId} (logout cleanup). */
    public synchronized void clear(UUID playerId) {
        if (playerId != null) {
            states.remove(playerId);
        }
    }

    public synchronized void clearAll() {
        states.clear();
    }

    private static void prune(PlayerState state, long now) {
        state.lastBreakByWorldMaterial.values().removeIf(ts -> now - ts >= BREAK_WINDOW_MS);
        state.lastPlacementByCoord.values().removeIf(ts -> now - ts >= COORD_WINDOW_MS);
        state.rewardedPlacements.removeIf(ts -> now - ts >= REWARD_WINDOW_MS);
    }
}
