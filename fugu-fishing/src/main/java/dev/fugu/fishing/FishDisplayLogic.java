package dev.fugu.fishing;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.block.BlockFace;

/**
 * Pure math, coordinate protection, ray-AABB hit testing, and orbit/scale rules for
 * living aquariums and size-proportional gyotaku wall displays.
 */
public final class FishDisplayLogic {
    public static final float GYOTAKU_MIN_SCALE = 0.45f;
    public static final float GYOTAKU_MAX_SCALE = 1.45f;
    public static final double GYOTAKU_MAX_SIZE_CM = 450.0;
    private static final Set<String> VALID_CARDINALS = Set.of("NORTH", "SOUTH", "EAST", "WEST");

    public record OrbitPose(float offsetX, float offsetY, float offsetZ, float yawRad, float scale) {}

    public record BlockPos(String world, int x, int y, int z) {}

    static final class ProtectionIndex {
        private final Map<BlockPos, String> occupiedCellToDisplayId = new ConcurrentHashMap<>();
        private final Map<BlockPos, Set<String>> protectedBlockToDisplayIds = new ConcurrentHashMap<>();

        synchronized void index(FishingDatabase.DisplayRecord rec) {
            if (rec == null) {
                return;
            }
            BlockPos cell = new BlockPos(rec.world(), rec.x(), rec.y(), rec.z());
            occupiedCellToDisplayId.put(cell, rec.id());
            protectedBlockToDisplayIds
                    .computeIfAbsent(cell, k -> ConcurrentHashMap.newKeySet())
                    .add(rec.id());
            BlockPos backing = backingBlockPos(rec);
            if (backing != null) {
                protectedBlockToDisplayIds
                        .computeIfAbsent(backing, k -> ConcurrentHashMap.newKeySet())
                        .add(rec.id());
            }
        }

        synchronized void unindex(FishingDatabase.DisplayRecord rec) {
            if (rec == null) {
                return;
            }
            BlockPos cell = new BlockPos(rec.world(), rec.x(), rec.y(), rec.z());
            occupiedCellToDisplayId.remove(cell, rec.id());
            removeProtectedRef(cell, rec.id());
            BlockPos backing = backingBlockPos(rec);
            if (backing != null) {
                removeProtectedRef(backing, rec.id());
            }
        }

        synchronized void clear() {
            occupiedCellToDisplayId.clear();
            protectedBlockToDisplayIds.clear();
        }

        boolean isOccupiedCell(BlockPos pos) {
            return pos != null && occupiedCellToDisplayId.containsKey(pos);
        }

        String displayIdAtCell(BlockPos pos) {
            return pos == null ? null : occupiedCellToDisplayId.get(pos);
        }

        boolean isProtectedBlock(BlockPos pos) {
            if (pos == null) {
                return false;
            }
            Set<String> ids = protectedBlockToDisplayIds.get(pos);
            return ids != null && !ids.isEmpty();
        }

        Set<String> protectingDisplayIds(BlockPos pos) {
            if (pos == null) {
                return Set.of();
            }
            Set<String> ids = protectedBlockToDisplayIds.get(pos);
            return ids == null ? Set.of() : Collections.unmodifiableSet(Set.copyOf(ids));
        }

        private void removeProtectedRef(BlockPos pos, String displayId) {
            Set<String> ids = protectedBlockToDisplayIds.get(pos);
            if (ids != null) {
                ids.remove(displayId);
                if (ids.isEmpty()) {
                    protectedBlockToDisplayIds.remove(pos);
                }
            }
        }
    }

    private FishDisplayLogic() {}

    /** Forbidden = raid/protected world, or unknown (fail-closed; B-257). */
    public static boolean isForbiddenWorld(String worldName) {
        return !FishingBoundaryGuard.isAllowed(FishingBoundaryGuard.evaluateWorldName(worldName));
    }

    public static float gyotakuScale(double sizeCm) {
        if (!Double.isFinite(sizeCm) || sizeCm <= 0.0) {
            return GYOTAKU_MIN_SCALE;
        }
        double raw = GYOTAKU_MIN_SCALE + (sizeCm / GYOTAKU_MAX_SIZE_CM) * (GYOTAKU_MAX_SCALE - GYOTAKU_MIN_SCALE);
        return (float) Math.max(GYOTAKU_MIN_SCALE, Math.min(GYOTAKU_MAX_SCALE, raw));
    }

    public static double gyotakuPlaqueYOffset(float displayScale) {
        float clamped = Float.isFinite(displayScale) ? Math.max(0f, displayScale) : 0f;
        return Math.max(0.62, clamped * 0.52 + 0.18);
    }

    public static float aquariumFishScale(double sizeCm) {
        if (!Double.isFinite(sizeCm) || sizeCm <= 0.0) {
            return 0.28f;
        }
        double raw = 0.28 + (sizeCm / GYOTAKU_MAX_SIZE_CM) * 0.28;
        return (float) Math.max(0.28, Math.min(0.56, raw));
    }

    public static OrbitPose aquariumOrbitPose(int fishIndex, int totalFish, long animStep, double sizeCm) {
        int idx = Math.max(0, fishIndex);
        double rx = 0.36 + (idx % 3) * 0.09;
        double rz = 0.20 + (idx % 2) * 0.06;
        double baseY = -0.14 + ((idx % 5) * 0.07);
        double speed = (idx % 2 == 0 ? 1.0 : -1.0) * (0.26 + (idx % 3) * 0.05);
        double phase = idx * (Math.PI * 2.0 / Math.max(1, totalFish));
        double theta = animStep * speed + phase;

        float ox = (float) (Math.cos(theta) * rx);
        float oz = (float) (Math.sin(theta) * rz);
        float oy = (float) (baseY + Math.sin(theta * 2.0 + idx) * 0.05);

        // Tangent vector (dx/dtheta, dz/dtheta) in direction of motion
        double vx = -Math.sin(theta) * rx * speed;
        double vz = Math.cos(theta) * rz * speed;
        float yawRad = (float) Math.atan2(vx, vz);
        return new OrbitPose(ox, oy, oz, yawRad, aquariumFishScale(sizeCm));
    }

    public static boolean canAddFish(DisplayKitKind kind, List<StoredFish> current, int maxPerAquarium) {
        if (kind == null || current == null) {
            return false;
        }
        int cap = kind == DisplayKitKind.AQUARIUM ? Math.max(1, maxPerAquarium) : 1;
        return current.size() < cap;
    }

    public static String normalizeCardinalFacing(String raw, String fallback) {
        if (raw != null) {
            String up = raw.trim().toUpperCase(Locale.ROOT);
            if (VALID_CARDINALS.contains(up)) {
                return up;
            }
        }
        if (fallback != null) {
            String upFb = fallback.trim().toUpperCase(Locale.ROOT);
            if (VALID_CARDINALS.contains(upFb)) {
                return upFb;
            }
        }
        return "SOUTH";
    }

    public static BlockFace cardinalFace(String facing) {
        return switch (normalizeCardinalFacing(facing, "SOUTH")) {
            case "NORTH" -> BlockFace.NORTH;
            case "EAST" -> BlockFace.EAST;
            case "WEST" -> BlockFace.WEST;
            default -> BlockFace.SOUTH;
        };
    }

    public static float facingYawRad(String facing) {
        return switch (normalizeCardinalFacing(facing, "SOUTH")) {
            case "NORTH" -> (float) Math.PI;
            case "EAST" -> (float) (Math.PI * 0.5);
            case "WEST" -> (float) (-Math.PI * 0.5);
            default -> 0.0f;
        };
    }

    public static BlockPos backingBlockPos(FishingDatabase.DisplayRecord rec) {
        if (rec == null) {
            return null;
        }
        if (rec.kind() == DisplayKitKind.AQUARIUM) {
            return new BlockPos(rec.world(), rec.x(), rec.y() - 1, rec.z());
        }
        BlockFace face = cardinalFace(rec.facing());
        return new BlockPos(
                rec.world(),
                rec.x() - face.getModX(),
                rec.y() - face.getModY(),
                rec.z() - face.getModZ());
    }

    public static double rayIntersectsAabb(
            double ox, double oy, double oz,
            double dx, double dy, double dz,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ,
            double maxDist) {
        double tmin = 0.0;
        double tmax = maxDist;
        double[] o = {ox, oy, oz};
        double[] d = {dx, dy, dz};
        double[] bmin = {minX, minY, minZ};
        double[] bmax = {maxX, maxY, maxZ};
        for (int axis = 0; axis < 3; axis++) {
            if (Math.abs(d[axis]) < 1e-8) {
                if (o[axis] < bmin[axis] || o[axis] > bmax[axis]) {
                    return Double.POSITIVE_INFINITY;
                }
            } else {
                double invD = 1.0 / d[axis];
                double t1 = (bmin[axis] - o[axis]) * invD;
                double t2 = (bmax[axis] - o[axis]) * invD;
                if (t1 > t2) {
                    double tmp = t1;
                    t1 = t2;
                    t2 = tmp;
                }
                tmin = Math.max(tmin, t1);
                tmax = Math.min(tmax, t2);
                if (tmin > tmax) {
                    return Double.POSITIVE_INFINITY;
                }
            }
        }
        return tmin;
    }
}
