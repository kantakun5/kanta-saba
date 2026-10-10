package dev.fugu.rpg.hunt;

import org.bukkit.Location;
import org.bukkit.entity.LivingEntity;
import org.bukkit.util.Vector;

/** Face the nearest player; land a blink short of them. Pure geometry. */
final class HuntAim {
    static final double BLINK_RANGE = 12.0;
    static final double LAND_GAP = 6.0;
    static final int TELEGRAPH_TICKS = 16;
    static final double LANDING_RADIUS = 3.5;

    private HuntAim() {}

    static boolean shouldBlink(double horizontalDist) {
        return horizontalDist > BLINK_RANGE;
    }

    static double horizontalDist(Location a, Location b) {
        if (a == null || b == null) {
            return Double.POSITIVE_INFINITY;
        }
        if (a.getWorld() != null && b.getWorld() != null && a.getWorld() != b.getWorld()) {
            return Double.POSITIVE_INFINITY;
        }
        double dx = a.getX() - b.getX();
        double dz = a.getZ() - b.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }

    static Location landing(Location from, Location target) {
        Vector to = target.toVector().subtract(from.toVector()).setY(0);
        if (to.lengthSquared() < 1.0e-4) {
            to = new Vector(0, 0, 1);
        } else {
            to.normalize();
        }
        Location land = target.clone().subtract(to.multiply(LAND_GAP));
        land.setY(target.getY());
        Vector face = target.toVector().subtract(land.toVector()).setY(0);
        if (face.lengthSquared() > 1.0e-4) {
            land.setDirection(face);
        }
        return land;
    }

    static void face(LivingEntity entity, Location target) {
        if (entity == null || target == null) {
            return;
        }
        Vector dir = target.toVector().subtract(entity.getLocation().toVector()).setY(0);
        if (dir.lengthSquared() < 1.0e-6) {
            return;
        }
        Location loc = entity.getLocation().setDirection(dir);
        entity.setRotation(loc.getYaw(), 0f);
    }
}
