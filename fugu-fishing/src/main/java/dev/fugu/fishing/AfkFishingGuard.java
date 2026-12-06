package dev.fugu.fishing;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/**
 * Anti-AFK fishing guard tracking block position and 5-degree yaw/pitch buckets.
 * Suspends custom fish drops and tournament scoring once streak &gt; limit (default 15),
 * and immediately resets streak to 0 when the angler moves &gt;=1 block or turns &gt;=5 deg.
 */
public final class AfkFishingGuard {
    public static final float ANGLE_BUCKET_DEG = 5.0f;
    private static final int YAW_BUCKETS = 72;

    public record Decision(boolean suspended, int streak, boolean justSuspended, boolean resetByMovement) {}

    private static final class AnglerSpot {
        String world;
        int blockX;
        int blockY;
        int blockZ;
        int yawBucket;
        int pitchBucket;
        int streak;
    }

    private final int streakLimit;
    private final Map<UUID, AnglerSpot> spots = new ConcurrentHashMap<>();

    public AfkFishingGuard(int streakLimit) {
        this.streakLimit = Math.max(1, streakLimit);
    }

    public int streakLimit() {
        return streakLimit;
    }

    public Decision recordCatch(Player player) {
        Objects.requireNonNull(player, "player");
        Location loc = player.getLocation();
        String worldName = loc.getWorld() == null ? "" : loc.getWorld().getName();
        return recordCatch(
                player.getUniqueId(),
                worldName,
                loc.getBlockX(),
                loc.getBlockY(),
                loc.getBlockZ(),
                loc.getYaw(),
                loc.getPitch());
    }

    public Decision recordCatch(
            UUID playerId,
            String worldName,
            int blockX,
            int blockY,
            int blockZ,
            float yaw,
            float pitch) {
        Objects.requireNonNull(playerId, "playerId");
        String safeWorld = worldName == null ? "" : worldName;
        int yawBucket = toYawBucket(yaw);
        int pitchBucket = toPitchBucket(pitch);

        AnglerSpot spot = spots.computeIfAbsent(playerId, k -> new AnglerSpot());
        synchronized (spot) {
            boolean sameSpot =
                    spot.world != null
                            && spot.world.equals(safeWorld)
                            && spot.blockX == blockX
                            && spot.blockY == blockY
                            && spot.blockZ == blockZ
                            && spot.yawBucket == yawBucket
                            && spot.pitchBucket == pitchBucket;
            if (!sameSpot) {
                boolean hadSpot = spot.world != null;
                spot.world = safeWorld;
                spot.blockX = blockX;
                spot.blockY = blockY;
                spot.blockZ = blockZ;
                spot.yawBucket = yawBucket;
                spot.pitchBucket = pitchBucket;
                spot.streak = 1;
                return new Decision(false, 1, false, hadSpot);
            }
            spot.streak++;
            boolean suspended = spot.streak > streakLimit;
            boolean justSuspended = spot.streak == streakLimit + 1;
            return new Decision(suspended, spot.streak, justSuspended, false);
        }
    }

    /**
     * Resets streak immediately to 0 if the player moved &gt;= 1 block or rotated &gt;= 5 deg.
     * Returns true if an existing streak was reset.
     */
    public boolean checkMovement(
            UUID playerId,
            String worldName,
            int blockX,
            int blockY,
            int blockZ,
            float yaw,
            float pitch) {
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
            boolean sameSpot =
                    spot.world != null
                            && spot.world.equals(safeWorld)
                            && spot.blockX == blockX
                            && spot.blockY == blockY
                            && spot.blockZ == blockZ
                            && spot.yawBucket == yawBucket
                            && spot.pitchBucket == pitchBucket;
            if (sameSpot) {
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

    static int toYawBucket(float yaw) {
        float norm = ((yaw % 360.0f) + 360.0f) % 360.0f;
        return Math.floorMod(Math.round(norm / ANGLE_BUCKET_DEG), YAW_BUCKETS);
    }

    static int toPitchBucket(float pitch) {
        float clamped = Math.max(-90.0f, Math.min(90.0f, pitch));
        return Math.round(clamped / ANGLE_BUCKET_DEG);
    }
}
