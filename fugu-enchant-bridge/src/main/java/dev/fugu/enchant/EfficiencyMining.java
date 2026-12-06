package dev.fugu.enchant;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;

/** Efficiency Bridge: mining attribute shape + scaled face AoE + bedrock unlock. */
public final class EfficiencyMining {
    private EfficiencyMining() {}

    /**
     * Half-extent of the dig square on the face plane. {@code 0} = primary only (1×1); {@code 1} =
     * 3×3; {@code 2} = 5×5. Unlocks at {@code startLevel}, then +1 every {@code step} levels.
     */
    public static int aoeHalfExtent(int soft, int startLevel, int step) {
        if (soft < startLevel || startLevel <= 0) {
            return 0;
        }
        int s = Math.max(1, step);
        return 1 + (soft - startLevel) / s;
    }

    /**
     * Scales face AoE linear dimension by {@code scale} (e.g. 0.25 → quarter side). Converts via
     * odd side length so 3×3 at scale 0.25 becomes 1×1 (half 0).
     */
    public static int scaledAoeHalfExtent(int soft, int startLevel, int step, double scale) {
        int base = aoeHalfExtent(soft, startLevel, step);
        if (base <= 0 || scale <= 0.0) {
            return 0;
        }
        int scaledSide = Math.max(1, (int) Math.round(aoeSide(base) * scale));
        if (scaledSide <= 1) {
            return 0;
        }
        return (scaledSide - 1) / 2;
    }

    /** Scales tunnel depth (Aqua-same formula input) by {@code scale}, floored. */
    public static int scaledTunnelDepth(int depth, double scale) {
        if (depth <= 0 || scale <= 0.0) {
            return 0;
        }
        return Math.max(0, (int) Math.floor(depth * scale));
    }

    /** Odd side length: 1, 3, 5, … */
    public static int aoeSide(int halfExtent) {
        if (halfExtent <= 0) {
            return 1;
        }
        if (halfExtent >= (Integer.MAX_VALUE - 1) / 2) {
            return Integer.MAX_VALUE;
        }
        return 1 + 2 * halfExtent;
    }

    /**
     * Number of candidate blocks the AoE loop can visit for a clamped half/depth. B-131 uses this
     * as the scan budget so air/excluded blocks are counted too (not only successful breaks).
     */
    public static long scanVolume(int halfExtent, int depth) {
        int half = Math.max(0, halfExtent);
        long side = 2L * half + 1L;
        long planes = Math.max(0, depth) + 1L;
        try {
            return Math.multiplyExact(Math.multiplyExact(side, side), planes);
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    public static boolean canBreakBedrock(int soft, int bedrockLevel) {
        return bedrockLevel > 0 && soft >= bedrockLevel;
    }

    /** Face the player is digging into (from eye toward block center). */
    public static BlockFace digFace(Player player, Block origin) {
        var eye = player.getEyeLocation().toVector();
        var center = origin.getLocation().add(0.5, 0.5, 0.5).toVector();
        var delta = center.subtract(eye);
        double ax = Math.abs(delta.getX());
        double ay = Math.abs(delta.getY());
        double az = Math.abs(delta.getZ());
        if (ax >= ay && ax >= az) {
            return delta.getX() >= 0 ? BlockFace.EAST : BlockFace.WEST;
        }
        if (ay >= ax && ay >= az) {
            return delta.getY() >= 0 ? BlockFace.UP : BlockFace.DOWN;
        }
        return delta.getZ() >= 0 ? BlockFace.SOUTH : BlockFace.NORTH;
    }

    /**
     * Whether {@code candidate} may be broken as Efficiency AoE (or forced bedrock). Skips air /
     * barrier / unbreakable hardness unless bedrock unlock applies.
     */
    public static boolean canAoeBreak(
            Player player, Block candidate, int soft, int bedrockLevel) {
        Material type = candidate.getType();
        if (type.isAir() || type == Material.BARRIER) {
            return false;
        }
        if (type == Material.BEDROCK) {
            return canBreakBedrock(soft, bedrockLevel);
        }
        if (type.getHardness() < 0.0f) {
            return false;
        }
        if (player.getGameMode() == org.bukkit.GameMode.CREATIVE) {
            return true;
        }
        return !candidate.getDrops(player.getInventory().getItemInMainHand()).isEmpty()
                || type.getHardness() == 0.0f;
    }
}
