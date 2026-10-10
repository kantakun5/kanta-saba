package dev.fugu.gacha;

import org.bukkit.Location;
import org.bukkit.block.BlockFace;

/** Seat → cabinet geometry. Local axes: +right, +up, +forward (player look). */
public final class SlotMachineLayout {
    static final String TAG = "fugu_slot_machine";
    static final float VIEW_RANGE = 2.0f;

    public record Vec(double x, double y, double z) {}

    private SlotMachineLayout() {}

    public static BlockFace horizontalYaw(float yaw) {
        float wrapped = yaw % 360f;
        if (wrapped < 0f) {
            wrapped += 360f;
        }
        if (wrapped >= 315f || wrapped < 45f) {
            return BlockFace.SOUTH;
        }
        if (wrapped < 135f) {
            return BlockFace.WEST;
        }
        if (wrapped < 225f) {
            return BlockFace.NORTH;
        }
        return BlockFace.EAST;
    }

    public static float yawOf(BlockFace facing) {
        return switch (facing) {
            case SOUTH -> 0f;
            case WEST -> 90f;
            case NORTH -> 180f;
            case EAST -> -90f;
            default -> 0f;
        };
    }

    public static BlockFace leftOf(BlockFace facing) {
        return switch (facing) {
            case SOUTH -> BlockFace.EAST;
            case EAST -> BlockFace.NORTH;
            case NORTH -> BlockFace.WEST;
            case WEST -> BlockFace.SOUTH;
            default -> BlockFace.EAST;
        };
    }

    /** Stair open-face toward the player so the seat looks like a chair, not a wall. */
    public static BlockFace seatFacing(BlockFace machineFacing) {
        return machineFacing.getOppositeFace();
    }

    public static Vec worldOffset(BlockFace facing, double right, double up, double forward) {
        return switch (facing) {
            case NORTH -> new Vec(right, up, -forward);
            case SOUTH -> new Vec(-right, up, forward);
            case EAST -> new Vec(forward, up, right);
            case WEST -> new Vec(-forward, up, -right);
            default -> new Vec(-right, up, forward);
        };
    }

    /** Centered on the machine block (jukebox). */
    public static Location at(Location machineMin, BlockFace facing, double right, double up, double forward) {
        Vec o = worldOffset(facing, right, up, forward);
        Location loc = machineMin.clone().add(0.5 + o.x(), o.y(), 0.5 + o.z());
        loc.setYaw(yawOf(facing));
        loc.setPitch(0f);
        return loc;
    }

    public static double reelRight(int index) {
        return (index - 1) * 0.42;
    }
}
