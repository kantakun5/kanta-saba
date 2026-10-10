package dev.fugu.rpg.hunt;

import org.bukkit.Location;

/** Cylinder keep-in around `/hunt arena here`. */
public final class HuntArena {
    public static final double DEFAULT_RADIUS = 24.0;
    public static final double DEFAULT_HEIGHT = 24.0;
    /** Keep the scaled boss out of the 1-block barrier wall. */
    public static final double BOSS_INSET = 3.0;

    private HuntArena() {}

    public static boolean inside(Location arena, Location at, double radius, double height) {
        if (arena == null || at == null) {
            return false;
        }
        if (arena.getWorld() != null
                && at.getWorld() != null
                && !arena.getWorld().getUID().equals(at.getWorld().getUID())) {
            return false;
        }
        double dx = at.getX() - arena.getX();
        double dz = at.getZ() - arena.getZ();
        if (dx * dx + dz * dz > radius * radius) {
            return false;
        }
        double y = at.getY();
        return y <= arena.getY() + height && y >= arena.getY() - 1.5;
    }

    /** Pull a location back onto the cylinder. Same yaw/pitch. */
    public static Location clamp(Location arena, Location at, double radius, double height) {
        double dx = at.getX() - arena.getX();
        double dz = at.getZ() - arena.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);
        double x = at.getX();
        double z = at.getZ();
        if (dist > radius && dist > 1.0e-6) {
            double scale = (radius - 0.35) / dist;
            x = arena.getX() + dx * scale;
            z = arena.getZ() + dz * scale;
        }
        double y = at.getY();
        double maxY = arena.getY() + height;
        if (y > maxY) {
            y = maxY;
        }
        if (y < arena.getY()) {
            y = arena.getY() + 0.1;
        }
        return new Location(arena.getWorld(), x, y, z, at.getYaw(), at.getPitch());
    }

    public static Location clampBoss(Location arena, Location at, double radius, double height) {
        return clamp(arena, at, Math.max(4.0, radius - BOSS_INSET), height);
    }
}
