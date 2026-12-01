package dev.fugu.playerux;

import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;

/** D-070: keep searching for safe overworld surface. */
public final class SafeGroundSearch {
    private SafeGroundSearch() {}

    public static Location find(World world, int minRadius, int maxRadius, int attempts) {
        if (world == null || world.getEnvironment() != World.Environment.NORMAL) {
            return null;
        }
        Location spawn = world.getSpawnLocation();
        int min = Math.max(0, minRadius);
        int max = Math.max(min + 1, maxRadius);
        for (int i = 0; i < Math.max(1, attempts); i++) {
            double angle = ThreadLocalRandom.current().nextDouble() * Math.PI * 2;
            int dist = ThreadLocalRandom.current().nextInt(min, max);
            int x = spawn.getBlockX() + (int) Math.round(Math.cos(angle) * dist);
            int z = spawn.getBlockZ() + (int) Math.round(Math.sin(angle) * dist);
            Block surface = world.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
            if (isSafe(surface)) {
                return surface.getLocation().add(0.5, 1.0, 0.5);
            }
        }
        return null;
    }

    static boolean isHazardousMaterial(Material type) {
        if (type == null) {
            return true;
        }
        return switch (type) {
            case LAVA,
                    MAGMA_BLOCK,
                    FIRE,
                    SOUL_FIRE,
                    CAMPFIRE,
                    SOUL_CAMPFIRE,
                    CACTUS,
                    SWEET_BERRY_BUSH,
                    WITHER_ROSE,
                    POWDER_SNOW,
                    POINTED_DRIPSTONE,
                    COBWEB -> true;
            default -> false;
        };
    }

    static boolean isSafe(Block ground) {
        if (ground == null) {
            return false;
        }
        Material type = ground.getType();
        if (!type.isSolid() || isHazardousMaterial(type)) {
            return false;
        }
        Block feet = ground.getRelative(0, 1, 0);
        Block head = ground.getRelative(0, 2, 0);
        if (!feet.isPassable() || !head.isPassable()) {
            return false;
        }
        if (feet.isLiquid() || head.isLiquid()) {
            return false;
        }
        if (isHazardousMaterial(feet.getType()) || isHazardousMaterial(head.getType())) {
            return false;
        }
        return true;
    }
}
