package dev.fugu.life.activity;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure-Java anti-AFK fishing guard mirroring the existing
 * {@code fugu-fishing} {@code AfkFishingGuard} rule (B-245b Slice 3):
 * block position plus 5-degree yaw/pitch buckets define one spot; the
 * streak suspends rewards once it exceeds the limit (default
 * {@value #DEFAULT_STREAK_LIMIT}) and resets when the angler moves at
 * least one block or rotates at least one 5-degree bucket.
 */
public final class LifeAnglerGuard {

    public static final int DEFAULT_STREAK_LIMIT = 15;
    public static final float ANGLE_BUCKET_DEG = 5.0f;
    private static final int YAW_BUCKETS = 72;

    /** Outcome of {@link #recordCatch}: whether rewards are suspended and the streak. */
    public record Decision(boolean suspended, int streak) {
    }

    private static final class AnglerSpot {
        private String world;
        private int blockX;
        private int blockY;
        private int blockZ;
        private int yawBucket;
        private int pitchBucket;
        private int streak;
    }

    private final int streakLimit;
    private final Map<UUID, AnglerSpot> spots = new ConcurrentHashMap<>();

    public LifeAnglerGuard() {
        this(DEFAULT_STREAK_LIMIT);
    }

    public LifeAnglerGuard(int streakLimit) {
        this.streakLimit = Math.max(1, streakLimit);
    }

    public int streakLimit() {
        return streakLimit;
    }

    /**
     * Records one catch at the given spot. A different world/block/angle
     * bucket starts a fresh streak of 1; the same spot increments the
     * streak and suspends once it exceeds the limit.
     */
    public Decision recordCatch(UUID playerId, String worldName, int blockX, int blockY,
                                int blockZ, float yaw, float pitch) {
        Objects.requireNonNull(playerId, "playerId");
        String safeWorld = worldName == null ? "" : worldName;
        int yawBucket = toYawBucket(yaw);
        int pitchBucket = toPitchBucket(pitch);
        AnglerSpot spot = spots.computeIfAbsent(playerId, ignored -> new AnglerSpot());
        synchronized (spot) {
            boolean sameSpot = isSameSpot(spot, safeWorld, blockX, blockY, blockZ,
                    yawBucket, pitchBucket);
            if (!sameSpot) {
                spot.world = safeWorld;
                spot.blockX = blockX;
                spot.blockY = blockY;
                spot.blockZ = blockZ;
                spot.yawBucket = yawBucket;
                spot.pitchBucket = pitchBucket;
                spot.streak = 1;
                return new Decision(false, 1);
            }
            spot.streak++;
            return new Decision(spot.streak > streakLimit, spot.streak);
        }
    }

    /**
     * Resets the streak to 0 when the player is no longer at the recorded
     * spot (moved &gt;= 1 block, changed world, or rotated &gt;= 5 degrees).
     *
     * @return {@code true} when an existing streak was reset
     */
    public boolean checkMovement(UUID playerId, String worldName, int blockX, int blockY,
                                 int blockZ, float yaw, float pitch) {
        if (playerId == null) {
            return false;
        }
        AnglerSpot spot = spots.get(playerId);
        if (spot == null) {
            return false;
        }
        String safeWorld = worldName == null ? "" : worldName;
        int yawBucket = toYawBucket(yaw);
        int pitchBucket = toPitchBucket(pitch);
        synchronized (spot) {
            if (isSameSpot(spot, safeWorld, blockX, blockY, blockZ, yawBucket, pitchBucket)) {
                return false;
            }
            boolean hadStreak = spot.streak > 0;
            spot.world = safeWorld;
            spot.blockX = blockX;
            spot.blockY = blockY;
            spot.blockZ = blockZ;
            spot.yawBucket = yawBucket;
            spot.pitchBucket = pitchBucket;
            spot.streak = 0;
            return hadStreak;
        }
    }

    public boolean isSuspended(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        AnglerSpot spot = spots.get(playerId);
        if (spot == null) {
            return false;
        }
        synchronized (spot) {
            return spot.streak > streakLimit;
        }
    }

    public int streak(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        AnglerSpot spot = spots.get(playerId);
        if (spot == null) {
            return 0;
        }
        synchronized (spot) {
            return spot.streak;
        }
    }

    public void clear(UUID playerId) {
        if (playerId != null) {
            spots.remove(playerId);
        }
    }

    public void clearAll() {
        spots.clear();
    }

    private static boolean isSameSpot(AnglerSpot spot, String world, int blockX, int blockY,
                                      int blockZ, int yawBucket, int pitchBucket) {
        return spot.world != null
                && spot.world.equals(world)
                && spot.blockX == blockX
                && spot.blockY == blockY
                && spot.blockZ == blockZ
                && spot.yawBucket == yawBucket
                && spot.pitchBucket == pitchBucket;
    }

    static int toYawBucket(float yaw) {
        float norm = ((yaw % 360.0f) + 360.0f) % 360.0f;
        return Math.floorMod(Math.round(norm / ANGLE_BUCKET_DEG), YAW_BUCKETS);
    }

    static int toPitchBucket(float pitch) {
        float clamped = Math.max(-90.0f, Math.min(90.0f, pitch));
        return Math.round(clamped / ANGLE_BUCKET_DEG);
    }
}
