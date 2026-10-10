package dev.fugu.rpg.hunt;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;

/**
 * Persistent circular pit plus barrier box. Air only; never restored to the old square.
 */
final class HuntCage {
    private static final Material WALL = Material.POLISHED_DEEPSLATE;
    private static final Material LAMP = Material.SHROOMLIGHT;
    private static final Material LIGHT = Material.LIGHT;

    void ensure(Location arena, double radius, double height) {
        if (arena == null || arena.getWorld() == null) {
            return;
        }
        World world = arena.getWorld();
        int cx = arena.getBlockX();
        int cy = arena.getBlockY();
        int cz = arena.getBlockZ();
        int bound = Math.max(5, (int) Math.round(radius));
        int wallR = Math.max(4, bound - 1);
        int box = bound + 1;
        int h = Math.max(8, (int) Math.round(height));
        for (int y = 0; y <= h; y++) {
            for (int x = -box; x <= box; x++) {
                for (int z = -box; z <= box; z++) {
                    double dist = Math.hypot(x, z);
                    boolean roof = y == h && Math.abs(x) <= box && Math.abs(z) <= box;
                    boolean outer = y < h && (Math.abs(x) == box || Math.abs(z) == box);
                    boolean inside = Math.abs(x) <= bound && Math.abs(z) <= bound;
                    boolean circleWall = y < h && inside && dist <= wallR && dist > wallR - 1.42;
                    boolean corner = y < h && inside && dist > wallR;
                    if (roof || outer) {
                        put(world, cx + x, cy + y, cz + z, Material.BARRIER);
                    } else if (circleWall || corner) {
                        put(world, cx + x, cy + y, cz + z, WALL);
                    }
                }
            }
        }
        lights(world, cx, cy, cz, wallR, h);
        posts(world, cx, cy, cz, wallR);
    }

    private void lights(World world, int cx, int cy, int cz, int wallR, int h) {
        int step = 6;
        for (int x = -wallR; x <= wallR; x += step) {
            for (int z = -wallR; z <= wallR; z += step) {
                if (Math.hypot(x, z) <= wallR - 2) {
                    putLight(world, cx + x, cy, cz + z);
                }
            }
        }
        int mid = Math.max(3, h / 2);
        int n = 32;
        for (int i = 0; i < n; i++) {
            double a = i * (Math.PI * 2 / n);
            int x = (int) Math.round(Math.cos(a) * (wallR - 1));
            int z = (int) Math.round(Math.sin(a) * (wallR - 1));
            putLight(world, cx + x, cy + 2, cz + z);
            putLight(world, cx + x, cy + mid, cz + z);
        }
    }

    private void posts(World world, int cx, int cy, int cz, int wallR) {
        int dist = Math.max(4, wallR - 3);
        for (int i = 0; i < 8; i++) {
            double a = i * (Math.PI / 4.0);
            int x = cx + (int) Math.round(Math.cos(a) * dist);
            int z = cz + (int) Math.round(Math.sin(a) * dist);
            put(world, x, cy, z, WALL);
            put(world, x, cy + 1, z, WALL);
            put(world, x, cy + 2, z, LAMP);
        }
    }

    private void putLight(World world, int x, int y, int z) {
        Block block = world.getBlockAt(x, y, z);
        if (!block.getType().isAir()) {
            return;
        }
        BlockData data = LIGHT.createBlockData();
        if (data instanceof Levelled levelled) {
            levelled.setLevel(levelled.getMaximumLevel());
            block.setBlockData(levelled, false);
        } else {
            block.setType(LIGHT, false);
        }
    }

    private void put(World world, int x, int y, int z, Material type) {
        Block block = world.getBlockAt(x, y, z);
        if (!block.getType().isAir()) {
            return;
        }
        block.setType(type, false);
    }
}
