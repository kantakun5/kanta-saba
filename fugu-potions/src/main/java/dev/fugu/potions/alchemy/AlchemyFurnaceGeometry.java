package dev.fugu.potions.alchemy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Pure-Java right-handed world geometry for the 2x2 Forbidden Alchemy Furnace.
 * Coordinates follow Minecraft right-handed axes (+X East, +Y Up, +Z South) and
 * the MC 26.2 ItemDisplayRenderer Y-180 deg convention ({@code facing.opposite().yawDegrees()}).
 */
public final class AlchemyFurnaceGeometry {
    public static final double DISPLAY_BODY_LOCAL_Y = 0.50d;
    public static final double CAULDRON_LOCAL_X = -0.3125d; // (3.0 - 8.0) / 16.0
    public static final double CAULDRON_LOCAL_Z = 0.03125d; // (8.5 - 8.0) / 16.0
    public static final double CAULDRON_RIM_LOCAL_Y = 1.15625d; // 18.5 / 16.0
    public static final double CAULDRON_LIQUID_LOCAL_Y = 1.025d; // 16.4 / 16.0
    public static final double FLOATING_ITEM_LOCAL_Y = 1.48d;
    public static final double LADLE_LOCAL_Y = 0.98d;
    public static final double HOLOGRAM_LOCAL_Y = 2.38d;
    public static final double LIQUID_PARTICLE_LOCAL_Y = 1.08d;
    public static final double FLAME_PARTICLE_LOCAL_Y = 0.30d;
    public static final float HITBOX_WIDTH = 2.0f;
    public static final float HITBOX_HEIGHT = 1.65f;

    private AlchemyFurnaceGeometry() {}

    /**
     * Cardinal facing directions matching {@code LoungeGeometry.Facing}.
     * Outward normal {@code (modX, 0, modZ)} and viewer-right {@code (rightX, 0, rightZ)} satisfy
     * {@code right x up = normal} (right-handed basis).
     */
    public enum Facing {
        NORTH(0, -1, -1, 0, 180.0f),
        SOUTH(0, 1, 1, 0, 0.0f),
        EAST(1, 0, 0, -1, -90.0f),
        WEST(-1, 0, 0, 1, 90.0f);

        private final int modX;
        private final int modZ;
        private final int rightX;
        private final int rightZ;
        private final float yawDegrees;

        Facing(int modX, int modZ, int rightX, int rightZ, float yawDegrees) {
            this.modX = modX;
            this.modZ = modZ;
            this.rightX = rightX;
            this.rightZ = rightZ;
            this.yawDegrees = yawDegrees;
        }

        public int modX() {
            return modX;
        }

        public int modZ() {
            return modZ;
        }

        public int rightX() {
            return rightX;
        }

        public int rightZ() {
            return rightZ;
        }

        /** Display entity yaw aligning model +Z with this facing normal. */
        public float yawDegrees() {
            return yawDegrees;
        }

        public Facing opposite() {
            return switch (this) {
                case NORTH -> SOUTH;
                case SOUTH -> NORTH;
                case EAST -> WEST;
                case WEST -> EAST;
            };
        }

        public static Facing parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            return switch (raw.trim().toUpperCase(Locale.ROOT)) {
                case "NORTH" -> NORTH;
                case "SOUTH" -> SOUTH;
                case "EAST" -> EAST;
                case "WEST" -> WEST;
                default -> null;
            };
        }

        /** Determines cardinal facing from player look direction (front faces toward the player). */
        public static Facing fromLookDirection(double dirX, double dirZ) {
            if (Math.abs(dirX) >= Math.abs(dirZ)) {
                return dirX >= 0.0d ? WEST : EAST;
            }
            return dirZ >= 0.0d ? NORTH : SOUTH;
        }
    }

    public record BlockPos(int x, int y, int z) {
        public BlockPos offset(int dx, int dy, int dz) {
            return new BlockPos(x + dx, y + dy, z + dz);
        }
    }

    public record Vec3(double x, double y, double z) {}

    /** Returns the 4 floor-level blocks (2 along right x 2 along normal) occupied by the furnace. */
    public static List<BlockPos> footprint(BlockPos origin, Facing facing) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        List<BlockPos> out = new ArrayList<>(4);
        for (int row = 0; row < 2; row++) {
            for (int col = 0; col < 2; col++) {
                out.add(new BlockPos(
                        origin.x() + col * facing.rightX() + row * facing.modX(),
                        origin.y(),
                        origin.z() + col * facing.rightZ() + row * facing.modZ()));
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** Returns the 4 solid floor blocks directly beneath the 2x2 footprint (y - 1). */
    public static List<BlockPos> supportFloor(BlockPos origin, Facing facing) {
        List<BlockPos> fp = footprint(origin, facing);
        List<BlockPos> out = new ArrayList<>(fp.size());
        for (BlockPos bp : fp) {
            out.add(bp.offset(0, -1, 0));
        }
        return Collections.unmodifiableList(out);
    }

    /** Returns all 8 blocks (y and y+1) required clear for placing the 2x2x2 furnace. */
    public static List<BlockPos> requiredAir(BlockPos origin, Facing facing) {
        List<BlockPos> fp = footprint(origin, facing);
        List<BlockPos> out = new ArrayList<>(8);
        for (BlockPos bp : fp) {
            out.add(bp);
            out.add(bp.offset(0, 1, 0));
        }
        return Collections.unmodifiableList(out);
    }

    /** Returns the 4 candidate origins when placing onto a clicked support block face UP. */
    public static List<BlockPos> candidateOrigins(BlockPos clickedSupport, Facing facing) {
        Objects.requireNonNull(clickedSupport, "clickedSupport");
        Objects.requireNonNull(facing, "facing");
        BlockPos c0 = clickedSupport.offset(0, 1, 0);
        BlockPos c1 = clickedSupport.offset(-facing.rightX(), 1, -facing.rightZ());
        BlockPos c2 = clickedSupport.offset(-facing.modX(), 1, -facing.modZ());
        BlockPos c3 = clickedSupport.offset(
                -facing.rightX() - facing.modX(), 1, -facing.rightZ() - facing.modZ());
        return List.of(c0, c1, c2, c3);
    }

    /** Returns the world-space base center of the 2x2 furnace at {@code y = origin.y()}. */
    public static Vec3 centerBase(BlockPos origin, Facing facing) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        double cx = origin.x() + 0.5d + 0.5d * facing.rightX() + 0.5d * facing.modX();
        double cy = origin.y();
        double cz = origin.z() + 0.5d + 0.5d * facing.rightZ() + 0.5d * facing.modZ();
        return new Vec3(cx, cy, cz);
    }

    /** Converts furnace-local (lx, lyAboveFloor, lz) coordinates into world coordinates. */
    public static Vec3 localToWorld(
            BlockPos origin, Facing facing, double localX, double localY, double localZ) {
        Vec3 center = centerBase(origin, facing);
        double wx = center.x() + localX * facing.rightX() + localZ * facing.modX();
        double wy = center.y() + localY;
        double wz = center.z() + localX * facing.rightZ() + localZ * facing.modZ();
        return new Vec3(wx, wy, wz);
    }

    /** Converts world coordinates into furnace-local (lx, lyAboveFloor, lz) coordinates. */
    public static Vec3 worldToLocal(BlockPos origin, Facing facing, Vec3 worldPos) {
        Objects.requireNonNull(worldPos, "worldPos");
        Vec3 center = centerBase(origin, facing);
        double dx = worldPos.x() - center.x();
        double dy = worldPos.y() - center.y();
        double dz = worldPos.z() - center.z();
        double lx = dx * facing.rightX() + dz * facing.rightZ();
        double lz = dx * facing.modX() + dz * facing.modZ();
        return new Vec3(lx, dy, lz);
    }

    /** World-space position of the cauldron mouth rim center. */
    public static Vec3 cauldronMouthWorld(BlockPos origin, Facing facing) {
        return localToWorld(origin, facing, CAULDRON_LOCAL_X, CAULDRON_RIM_LOCAL_Y, CAULDRON_LOCAL_Z);
    }

    /** World-space position for body, liquid, and flame ItemDisplays (y = origin.y + 0.50). */
    public static Vec3 displayBodyPos(BlockPos origin, Facing facing) {
        return localToWorld(origin, facing, 0.0d, DISPLAY_BODY_LOCAL_Y, 0.0d);
    }

    /** World-space anchor for floating ingredient ItemDisplays above the cauldron mouth. */
    public static Vec3 floatingItemPos(BlockPos origin, Facing facing) {
        return localToWorld(origin, facing, CAULDRON_LOCAL_X, FLOATING_ITEM_LOCAL_Y, CAULDRON_LOCAL_Z);
    }

    /** World-space position for a floating ingredient ItemDisplay with local offsets around the mouth. */
    public static Vec3 floatingItemPos(
            BlockPos origin, Facing facing, double offsetX, double offsetY, double offsetZ) {
        return localToWorld(
                origin,
                facing,
                CAULDRON_LOCAL_X + offsetX,
                FLOATING_ITEM_LOCAL_Y + offsetY,
                CAULDRON_LOCAL_Z + offsetZ);
    }

    /** World-space anchor for the 3D stirring ladle ItemDisplay. */
    public static Vec3 ladlePos(BlockPos origin, Facing facing) {
        return localToWorld(origin, facing, CAULDRON_LOCAL_X, LADLE_LOCAL_Y, CAULDRON_LOCAL_Z);
    }

    /** World-space position for the 3D stirring ladle with local offsets around the mouth. */
    public static Vec3 ladlePos(
            BlockPos origin, Facing facing, double offsetX, double offsetY, double offsetZ) {
        return localToWorld(
                origin,
                facing,
                CAULDRON_LOCAL_X + offsetX,
                LADLE_LOCAL_Y + offsetY,
                CAULDRON_LOCAL_Z + offsetZ);
    }

    /** World-space position for the 4-line status TextDisplay hologram (y = origin.y + 2.02). */
    public static Vec3 hologramPos(BlockPos origin, Facing facing) {
        return localToWorld(origin, facing, CAULDRON_LOCAL_X, HOLOGRAM_LOCAL_Y, CAULDRON_LOCAL_Z);
    }

    /** World-space base position for the 2x2 Interaction hitbox. */
    public static Vec3 hitboxPos(BlockPos origin, Facing facing) {
        return localToWorld(origin, facing, 0.0d, 0.0d, 0.0d);
    }

    /** World-space emission center for liquid surface particles. */
    public static Vec3 liquidParticlePos(BlockPos origin, Facing facing) {
        return localToWorld(origin, facing, CAULDRON_LOCAL_X, LIQUID_PARTICLE_LOCAL_Y, CAULDRON_LOCAL_Z);
    }

    /** World-space emission center for hearth purple flame particles. */
    public static Vec3 flameParticlePos(BlockPos origin, Facing facing) {
        return localToWorld(origin, facing, CAULDRON_LOCAL_X, FLAME_PARTICLE_LOCAL_Y, CAULDRON_LOCAL_Z);
    }
}
