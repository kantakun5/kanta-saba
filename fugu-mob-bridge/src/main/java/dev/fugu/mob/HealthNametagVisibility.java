package dev.fugu.mob;

import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Whether a player can actually see a mob (FOV + occluding LOS). */
public final class HealthNametagVisibility {
    private HealthNametagVisibility() {}

    public static boolean canPerceive(Player player, LivingEntity mob, double range, double fovHalfDeg) {
        if (player == null || mob == null) {
            return false;
        }
        if (!player.getWorld().equals(mob.getWorld())) {
            return false;
        }
        if (!player.canSee(mob) || mob.isInvisible() || mob.isDead() || !mob.isValid()) {
            return false;
        }
        if (player.getLocation().distanceSquared(mob.getLocation()) > range * range) {
            return false;
        }
        if (player.getGameMode() == GameMode.SPECTATOR) {
            return true;
        }
        Location eye = player.getEyeLocation();
        Location target = mob.getEyeLocation();
        Vector to = target.toVector().subtract(eye.toVector());
        if (!inFov(eye.getDirection(), to, fovHalfDeg)) {
            return false;
        }
        return hasVisualLos(eye, target);
    }

    /** True when {@code toTarget} is inside a cone of {@code halfAngleDeg} around {@code look}. */
    public static boolean inFov(Vector look, Vector toTarget, double halfAngleDeg) {
        if (look == null || toTarget == null) {
            return false;
        }
        if (toTarget.lengthSquared() < 1.0e-8) {
            return true;
        }
        Vector a = look.clone().normalize();
        Vector b = toTarget.clone().normalize();
        double dot = Math.max(-1.0, Math.min(1.0, a.dot(b)));
        return dot >= Math.cos(Math.toRadians(halfAngleDeg));
    }

    /** Solid cubes that hide the mob. Glass / leaves stay see-through. */
    public static boolean blocksVision(Material material) {
        return material != null && material.isOccluding();
    }

    static boolean hasVisualLos(Location from, Location to) {
        World world = from.getWorld();
        if (world == null || to.getWorld() == null || !world.equals(to.getWorld())) {
            return false;
        }
        Vector end = to.toVector();
        Vector dir = end.clone().subtract(from.toVector());
        double remaining = dir.length();
        if (remaining < 0.15) {
            return true;
        }
        dir.normalize();
        Location cursor = from.clone();
        for (int hop = 0; hop < 32 && remaining > 0.15; hop++) {
            RayTraceResult hit =
                    world.rayTraceBlocks(cursor, dir, remaining, FluidCollisionMode.NEVER, true);
            if (hit == null || hit.getHitBlock() == null) {
                return true;
            }
            Block block = hit.getHitBlock();
            if (blocksVision(block.getType())) {
                return false;
            }
            Vector hitPos = hit.getHitPosition();
            cursor = new Location(world, hitPos.getX(), hitPos.getY(), hitPos.getZ());
            cursor.add(dir.clone().multiply(0.21));
            remaining = end.distance(cursor.toVector());
        }
        return true;
    }
}
