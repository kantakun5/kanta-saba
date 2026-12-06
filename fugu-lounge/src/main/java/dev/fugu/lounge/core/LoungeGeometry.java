package dev.fugu.lounge.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java right-handed world geometry for Fugu Lounge installations.
 * Coordinates follow Minecraft right-handed axes (+X East, +Y Up, +Z South).
 */
public final class LoungeGeometry {
    public static final double BILLIARD_SURFACE_HEIGHT = 0.88;
    public static final double DART_FACE_WALL_OFFSET = 0.15;
    public static final double DART_BOARD_RADIUS_METERS = 4.6 / 16.0;

    private LoungeGeometry() {}

    /**
     * Cardinal facing directions matching {@code MarketBoardGeometry.Facing}.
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

        /** Determines cardinal facing from player look yaw (facing toward the player / room). */
        public static Facing fromLookDirection(double dirX, double dirZ) {
            if (Math.abs(dirX) >= Math.abs(dirZ)) {
                return dirX >= 0 ? WEST : EAST;
            }
            return dirZ >= 0 ? NORTH : SOUTH;
        }
    }

    public record BlockPos(int x, int y, int z) {
        public BlockPos offset(int dx, int dy, int dz) {
            return new BlockPos(x + dx, y + dy, z + dz);
        }
    }

    public record Vec3(double x, double y, double z) {}

    public record Vec2(double u, double v) {}

    // ---- Billiard Table (3x2 footprint; local +X = right, local +Y = up, local +Z = normal) ----

    /** Returns the 6 floor-level blocks (3 along right x 2 along normal) occupied by the table. */
    public static List<BlockPos> billiardFootprint(BlockPos origin, Facing facing) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        List<BlockPos> out = new ArrayList<>(6);
        for (int row = 0; row < 2; row++) {
            for (int col = 0; col < 3; col++) {
                out.add(new BlockPos(
                        origin.x() + col * facing.rightX() + row * facing.modX(),
                        origin.y(),
                        origin.z() + col * facing.rightZ() + row * facing.modZ()));
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** Returns the 6 solid floor blocks directly beneath the 3x2 table footprint (y - 1). */
    public static List<BlockPos> billiardSupportFloor(BlockPos origin, Facing facing) {
        List<BlockPos> footprint = billiardFootprint(origin, facing);
        List<BlockPos> out = new ArrayList<>(footprint.size());
        for (BlockPos bp : footprint) {
            out.add(bp.offset(0, -1, 0));
        }
        return Collections.unmodifiableList(out);
    }

    /** Returns all air blocks required for the 3x2 table body (y and y+1, 12 blocks). */
    public static List<BlockPos> billiardBodyAir(BlockPos origin, Facing facing) {
        List<BlockPos> footprint = billiardFootprint(origin, facing);
        List<BlockPos> out = new ArrayList<>(12);
        for (BlockPos bp : footprint) {
            out.add(bp);
            out.add(bp.offset(0, 1, 0));
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Returns the surrounding 1-block walkway/cue clearance ring around the 3x2 footprint
     * at y and y+1 (excluding the 3x2 table footprint itself).
     */
    public static List<BlockPos> billiardClearanceBlocks(BlockPos origin, Facing facing) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        Set<BlockPos> footprintSet = new LinkedHashSet<>(billiardFootprint(origin, facing));
        List<BlockPos> out = new ArrayList<>(28);
        for (int row = -1; row <= 2; row++) {
            for (int col = -1; col <= 3; col++) {
                BlockPos base = new BlockPos(
                        origin.x() + col * facing.rightX() + row * facing.modX(),
                        origin.y(),
                        origin.z() + col * facing.rightZ() + row * facing.modZ());
                if (!footprintSet.contains(base)) {
                    out.add(base);
                    out.add(base.offset(0, 1, 0));
                }
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** Returns the world-space center of the billiard playing felt surface (y = origin.y + 0.88). */
    public static Vec3 billiardTableCenter(BlockPos origin, Facing facing) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        double cx = origin.x() + 0.5 + 1.0 * facing.rightX() + 0.5 * facing.modX();
        double cy = origin.y() + BILLIARD_SURFACE_HEIGHT;
        double cz = origin.z() + 0.5 + 1.0 * facing.rightZ() + 0.5 * facing.modZ();
        return new Vec3(cx, cy, cz);
    }

    /** Converts table-local (lx, lyAboveFelt, lz) coordinates into world coordinates. */
    public static Vec3 billiardLocalToWorld(
            BlockPos origin, Facing facing, double localX, double localY, double localZ) {
        Vec3 center = billiardTableCenter(origin, facing);
        double wx = center.x() + localX * facing.rightX() + localZ * facing.modX();
        double wy = center.y() + localY;
        double wz = center.z() + localX * facing.rightZ() + localZ * facing.modZ();
        return new Vec3(wx, wy, wz);
    }

    /** Converts world coordinates into table-local (lx, lyAboveFelt, lz) coordinates. */
    public static Vec3 billiardWorldToLocal(BlockPos origin, Facing facing, Vec3 worldPos) {
        Objects.requireNonNull(worldPos, "worldPos");
        Vec3 center = billiardTableCenter(origin, facing);
        double dx = worldPos.x() - center.x();
        double dy = worldPos.y() - center.y();
        double dz = worldPos.z() - center.z();
        double lx = dx * facing.rightX() + dz * facing.rightZ();
        double lz = dx * facing.modX() + dz * facing.modZ();
        return new Vec3(lx, dy, lz);
    }

    // ---- Card Table (2x2 footprint; local +X = right, local +Y = up, local +Z = normal) ----

    /** Returns the 4 floor-level blocks (2 along right x 2 along normal) occupied by the card table. */
    public static List<BlockPos> cardTableFootprint(BlockPos origin, Facing facing) {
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

    /** Returns the 4 solid floor blocks directly beneath the 2x2 card table footprint (y - 1). */
    public static List<BlockPos> cardTableSupportFloor(BlockPos origin, Facing facing) {
        List<BlockPos> footprint = cardTableFootprint(origin, facing);
        List<BlockPos> out = new ArrayList<>(footprint.size());
        for (BlockPos bp : footprint) {
            out.add(bp.offset(0, -1, 0));
        }
        return Collections.unmodifiableList(out);
    }

    /** Returns all air blocks required for the 2x2 card table body (y and y+1, 8 blocks). */
    public static List<BlockPos> cardTableBodyAir(BlockPos origin, Facing facing) {
        List<BlockPos> footprint = cardTableFootprint(origin, facing);
        List<BlockPos> out = new ArrayList<>(8);
        for (BlockPos bp : footprint) {
            out.add(bp);
            out.add(bp.offset(0, 1, 0));
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Returns the surrounding 1-block walkway clearance ring around the 2x2 card table footprint
     * at y and y+1 (excluding the 2x2 table footprint itself).
     */
    public static List<BlockPos> cardTableClearanceBlocks(BlockPos origin, Facing facing) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        Set<BlockPos> footprintSet = new LinkedHashSet<>(cardTableFootprint(origin, facing));
        List<BlockPos> out = new ArrayList<>(24);
        for (int row = -1; row <= 2; row++) {
            for (int col = -1; col <= 2; col++) {
                BlockPos base = new BlockPos(
                        origin.x() + col * facing.rightX() + row * facing.modX(),
                        origin.y(),
                        origin.z() + col * facing.rightZ() + row * facing.modZ());
                if (!footprintSet.contains(base)) {
                    out.add(base);
                    out.add(base.offset(0, 1, 0));
                }
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** Returns the world-space center of the card table felt surface (y = origin.y + 0.88). */
    public static Vec3 cardTableCenter(BlockPos origin, Facing facing) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        double cx = origin.x() + 0.5 + 0.5 * facing.rightX() + 0.5 * facing.modX();
        double cy = origin.y() + BILLIARD_SURFACE_HEIGHT;
        double cz = origin.z() + 0.5 + 0.5 * facing.rightZ() + 0.5 * facing.modZ();
        return new Vec3(cx, cy, cz);
    }

    /** Converts card-table-local (lx, lyAboveFelt, lz) coordinates into world coordinates. */
    public static Vec3 cardTableLocalToWorld(
            BlockPos origin, Facing facing, double localX, double localY, double localZ) {
        Vec3 center = cardTableCenter(origin, facing);
        double wx = center.x() + localX * facing.rightX() + localZ * facing.modX();
        double wy = center.y() + localY;
        double wz = center.z() + localX * facing.rightZ() + localZ * facing.modZ();
        return new Vec3(wx, wy, wz);
    }

    /** Converts world coordinates into card-table-local (lx, lyAboveFelt, lz) coordinates. */
    public static Vec3 cardTableWorldToLocal(BlockPos origin, Facing facing, Vec3 worldPos) {
        Objects.requireNonNull(worldPos, "worldPos");
        Vec3 center = cardTableCenter(origin, facing);
        double dx = worldPos.x() - center.x();
        double dy = worldPos.y() - center.y();
        double dz = worldPos.z() - center.z();
        double lx = dx * facing.rightX() + dz * facing.rightZ();
        double lz = dx * facing.modX() + dz * facing.modZ();
        return new Vec3(lx, dy, lz);
    }

    // ---- Dedicated Poker Table (3x2 footprint identical to Billiards) ----

    public static List<BlockPos> pokerFootprint(BlockPos origin, Facing facing) {
        return billiardFootprint(origin, facing);
    }

    public static List<BlockPos> pokerSupportFloor(BlockPos origin, Facing facing) {
        return billiardSupportFloor(origin, facing);
    }

    public static List<BlockPos> pokerBodyAir(BlockPos origin, Facing facing) {
        return billiardBodyAir(origin, facing);
    }

    public static List<BlockPos> pokerClearanceBlocks(BlockPos origin, Facing facing) {
        return billiardClearanceBlocks(origin, facing);
    }

    public static Vec3 pokerTableCenter(BlockPos origin, Facing facing) {
        return billiardTableCenter(origin, facing);
    }

    public static Vec3 pokerLocalToWorld(
            BlockPos origin, Facing facing, double localX, double localY, double localZ) {
        return billiardLocalToWorld(origin, facing, localX, localY, localZ);
    }

    public static Vec3 pokerWorldToLocal(BlockPos origin, Facing facing, Vec3 worldPos) {
        return billiardWorldToLocal(origin, facing, worldPos);
    }

    // ---- Roulette Table (3x2 footprint identical to Billiards) ----

    public static List<BlockPos> rouletteFootprint(BlockPos origin, Facing facing) {
        return billiardFootprint(origin, facing);
    }

    public static List<BlockPos> rouletteSupportFloor(BlockPos origin, Facing facing) {
        return billiardSupportFloor(origin, facing);
    }

    public static List<BlockPos> rouletteBodyAir(BlockPos origin, Facing facing) {
        return billiardBodyAir(origin, facing);
    }

    public static List<BlockPos> rouletteClearanceBlocks(BlockPos origin, Facing facing) {
        return billiardClearanceBlocks(origin, facing);
    }

    public static Vec3 rouletteTableCenter(BlockPos origin, Facing facing) {
        return billiardTableCenter(origin, facing);
    }

    public static Vec3 rouletteLocalToWorld(
            BlockPos origin, Facing facing, double localX, double localY, double localZ) {
        return billiardLocalToWorld(origin, facing, localX, localY, localZ);
    }

    public static Vec3 rouletteWorldToLocal(BlockPos origin, Facing facing, Vec3 worldPos) {
        return billiardWorldToLocal(origin, facing, worldPos);
    }

    // ---- Dartboard (wall-mounted; board front faces +normal toward room) ----

    public static BlockPos dartBackingBlock(BlockPos wallBlock) {
        return Objects.requireNonNull(wallBlock, "wallBlock");
    }

    public static BlockPos dartFrontAirBlock(BlockPos wallBlock, Facing facing) {
        Objects.requireNonNull(wallBlock, "wallBlock");
        Objects.requireNonNull(facing, "facing");
        return wallBlock.offset(facing.modX(), 0, facing.modZ());
    }

    /**
     * Returns the 3x2 air clearance in front of the wall (3 blocks wide along right axis
     * centered on the board, 2 blocks high at y and y+1).
     */
    public static List<BlockPos> dartCabinetClearance(BlockPos wallBlock, Facing facing) {
        Objects.requireNonNull(wallBlock, "wallBlock");
        Objects.requireNonNull(facing, "facing");
        BlockPos front = dartFrontAirBlock(wallBlock, facing);
        List<BlockPos> out = new ArrayList<>(6);
        for (int dy = 0; dy <= 1; dy++) {
            for (int col = -1; col <= 1; col++) {
                out.add(new BlockPos(
                        front.x() + col * facing.rightX(),
                        front.y() + dy,
                        front.z() + col * facing.rightZ()));
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** World-space position of the wall attachment surface (flush with the backing block face). */
    public static Vec3 dartWallFaceCenter(BlockPos wallBlock, Facing facing) {
        Objects.requireNonNull(wallBlock, "wallBlock");
        Objects.requireNonNull(facing, "facing");
        return new Vec3(
                wallBlock.x() + 0.5 + 0.5 * facing.modX(),
                wallBlock.y() + 0.5,
                wallBlock.z() + 0.5 + 0.5 * facing.modZ());
    }

    /** World-space center of the dartboard target face at wallFace + 0.15m along outward normal. */
    public static Vec3 dartBoardFaceCenter(BlockPos wallBlock, Facing facing) {
        Vec3 wallFace = dartWallFaceCenter(wallBlock, facing);
        return new Vec3(
                wallFace.x() + DART_FACE_WALL_OFFSET * facing.modX(),
                wallFace.y(),
                wallFace.z() + DART_FACE_WALL_OFFSET * facing.modZ());
    }

    /**
     * Converts normalized dartboard coordinates (u = viewer-right, v = up; R_BOARD = 1.0)
     * to world coordinates on the board face plane.
     */
    public static Vec3 dartLocalToWorld(BlockPos wallBlock, Facing facing, double uNorm, double vNorm) {
        Vec3 faceCenter = dartBoardFaceCenter(wallBlock, facing);
        double um = uNorm * DART_BOARD_RADIUS_METERS;
        double vm = vNorm * DART_BOARD_RADIUS_METERS;
        return new Vec3(
                faceCenter.x() + um * facing.rightX(),
                faceCenter.y() + vm,
                faceCenter.z() + um * facing.rightZ());
    }

    /**
     * Projects a world coordinate onto the dartboard face plane in normalized units
     * (u = viewer-right, v = up; R_BOARD = 1.0).
     */
    public static Vec2 dartWorldToLocal(BlockPos wallBlock, Facing facing, Vec3 worldPos) {
        Objects.requireNonNull(worldPos, "worldPos");
        Vec3 faceCenter = dartBoardFaceCenter(wallBlock, facing);
        double dx = worldPos.x() - faceCenter.x();
        double dy = worldPos.y() - faceCenter.y();
        double dz = worldPos.z() - faceCenter.z();
        double uMeters = dx * facing.rightX() + dz * facing.rightZ();
        return new Vec2(uMeters / DART_BOARD_RADIUS_METERS, dy / DART_BOARD_RADIUS_METERS);
    }
}
