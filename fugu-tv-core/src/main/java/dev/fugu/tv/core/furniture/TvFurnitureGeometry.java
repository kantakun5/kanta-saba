package dev.fugu.tv.core.furniture;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Shared right-handed geometry for the three Fugu TV furniture sizes.
 *
 * <p>Local coordinates are {@code right} (viewer-right, blocks), {@code up}
 * (blocks above the origin floor) and {@code normal} (blocks from the origin
 * block center toward the viewer). {@link #localToWorld} implements the canonical
 * conversion used by the generated models and by Lane A2's placement code.</p>
 */
public final class TvFurnitureGeometry {

    public record BlockPos(int x, int y, int z) {
        public BlockPos offset(int dx, int dy, int dz) {
            return new BlockPos(x + dx, y + dy, z + dz);
        }
    }

    public record Vec3(double x, double y, double z) {
    }

    /** One placed model part: a generated item/model id plus its local center offset. */
    public record PartSpec(String partId, TvSizeType sizeType, TvMountType mountType,
            double right, double up, double normal) {
        public PartSpec {
            Objects.requireNonNull(partId, "partId");
            Objects.requireNonNull(sizeType, "sizeType");
            Objects.requireNonNull(mountType, "mountType");
        }
    }

    /** Screen opening rectangle plus bezel/screen front depths (blocks, local normal axis). */
    public record ScreenRect(double rightMin, double rightMax, double upMin, double upMax,
            double bezelFrontNormal, double screenFrontNormal) {
        public double widthBlocks() {
            return rightMax - rightMin;
        }

        public double heightBlocks() {
            return upMax - upMin;
        }
    }

    public record Hitbox(double rightMin, double rightMax, double upMin, double upMax,
            double normalMin, double normalMax) {
    }

    private TvFurnitureGeometry() {
    }

    public static Vec3 localToWorld(BlockPos origin, TvFacing facing, double rightBlocks,
            double upFromOriginFloorBlocks, double normalFromBlockCenterBlocks) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        double wx = (origin.x() + 0.5d) + rightBlocks * facing.rightX()
                + normalFromBlockCenterBlocks * facing.modX();
        double wy = origin.y() + upFromOriginFloorBlocks;
        double wz = (origin.z() + 0.5d) + rightBlocks * facing.rightZ()
                + normalFromBlockCenterBlocks * facing.modZ();
        return new Vec3(wx, wy, wz);
    }

    /**
     * Occupied blocks: the full vertical width-by-height plane at the origin for
     * both STAND and WALL pieces (a stand television body occupies the same
     * {@code W x H} plane; only its support surface differs).
     */
    public static List<BlockPos> footprint(BlockPos origin, TvFacing facing, TvSizeType sizeType) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        Objects.requireNonNull(sizeType, "sizeType");
        return footprint(origin, facing, sizeType, defaultMountFor(sizeType));
    }

    public static List<BlockPos> footprint(BlockPos origin, TvFacing facing, TvSizeType sizeType,
            TvMountType mountType) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(facing, "facing");
        Objects.requireNonNull(sizeType, "sizeType");
        requireMount(sizeType, mountType);
        List<BlockPos> out = new ArrayList<>(sizeType.widthBlocks() * sizeType.heightBlocks());
        for (int row = 0; row < sizeType.heightBlocks(); row++) {
            for (int col = 0; col < sizeType.widthBlocks(); col++) {
                out.add(new BlockPos(origin.x() + col * facing.rightX(), origin.y() + row,
                        origin.z() + col * facing.rightZ()));
            }
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Deduplicated support surface: for a STAND piece only the bottom row's floor
     * blocks ({@code (col=0..width-1, origin.y-1)}); for a WALL piece the full plane
     * directly behind the piece (occupied shifted one block in {@code -normal}).
     */
    public static List<BlockPos> supportBlocks(BlockPos origin, TvFacing facing, TvSizeType sizeType,
            TvMountType mountType) {
        requireMount(sizeType, mountType);
        Set<BlockPos> deduped = new LinkedHashSet<>();
        if (mountType == TvMountType.STAND) {
            for (int col = 0; col < sizeType.widthBlocks(); col++) {
                deduped.add(new BlockPos(origin.x() + col * facing.rightX(), origin.y() - 1,
                        origin.z() + col * facing.rightZ()));
            }
        } else {
            for (BlockPos occupied : footprint(origin, facing, sizeType, mountType)) {
                deduped.add(occupied.offset(-facing.modX(), 0, -facing.modZ()));
            }
        }
        return List.copyOf(deduped);
    }

    public static List<BlockPos> supportSurface(BlockPos origin, TvFacing facing, TvSizeType sizeType,
            TvMountType mountType) {
        return supportBlocks(origin, facing, sizeType, mountType);
    }

    /** Blocks that must be air/replaceable for placement (the occupied plane/row itself). */
    public static List<BlockPos> requiredAir(BlockPos origin, TvFacing facing, TvSizeType sizeType,
            TvMountType mountType) {
        return footprint(origin, facing, sizeType, mountType);
    }

    public static List<PartSpec> parts(TvSizeType sizeType, TvMountType mountType) {
        Objects.requireNonNull(sizeType, "sizeType");
        requireMount(sizeType, mountType);
        return switch (sizeType) {
            case SMALL_1X1 -> List.of(new PartSpec(
                    "fugu_tv:tv_small_1x1_stand", sizeType, mountType, 0.0d, 0.5d, 0.0d));
            case WIDE_3X2 -> mountType == TvMountType.STAND
                    ? List.of(
                            new PartSpec("fugu_tv:tv_wide_3x2_stand_left", sizeType, mountType, 0.25d, 1.0d, 0.0d),
                            new PartSpec("fugu_tv:tv_wide_3x2_stand_right", sizeType, mountType, 1.75d, 1.0d, 0.0d))
                    : List.of(
                            new PartSpec("fugu_tv:tv_wide_3x2_wall_left", sizeType, mountType, 0.25d, 1.0d, -0.28125d),
                            new PartSpec("fugu_tv:tv_wide_3x2_wall_right", sizeType, mountType, 1.75d, 1.0d, -0.28125d));
            case THEATER_4X3 -> List.of(
                    new PartSpec("fugu_tv:tv_theater_4x3_wall_bottom_left", sizeType, mountType, 0.5d, 0.75d, -0.28125d),
                    new PartSpec("fugu_tv:tv_theater_4x3_wall_bottom_right", sizeType, mountType, 2.5d, 0.75d, -0.28125d),
                    new PartSpec("fugu_tv:tv_theater_4x3_wall_top_left", sizeType, mountType, 0.5d, 2.25d, -0.28125d),
                    new PartSpec("fugu_tv:tv_theater_4x3_wall_top_right", sizeType, mountType, 2.5d, 2.25d, -0.28125d));
        };
    }

    public static List<PartSpec> parts(TvFurnitureSpec spec, TvMountType mountType) {
        Objects.requireNonNull(spec, "spec");
        return parts(spec.sizeType(), mountType);
    }

    public static ScreenRect screenRect(TvSizeType sizeType, TvMountType mountType) {
        Objects.requireNonNull(sizeType, "sizeType");
        requireMount(sizeType, mountType);
        return switch (sizeType) {
            case SMALL_1X1 -> new ScreenRect(-0.40625d, 0.40625d, 0.28125d, 0.8125d, 0.09375d, 0.09775d);
            case WIDE_3X2 -> mountType == TvMountType.STAND
                    ? new ScreenRect(-0.375d, 2.375d, 0.34375d, 1.84375d, 0.09375d, 0.09775d)
                    : new ScreenRect(-0.375d, 2.375d, 0.21875d, 1.78125d, -0.1875d, -0.1835d);
            case THEATER_4X3 -> new ScreenRect(-0.375d, 3.375d, 0.25d, 2.875d, -0.1875d, -0.1835d);
        };
    }

    public static ScreenRect screenRect(TvFurnitureSpec spec, TvMountType mountType) {
        Objects.requireNonNull(spec, "spec");
        return screenRect(spec.sizeType(), mountType);
    }

    public static Hitbox hitbox(TvSizeType sizeType, TvMountType mountType) {
        Objects.requireNonNull(sizeType, "sizeType");
        requireMount(sizeType, mountType);
        return switch (sizeType) {
            case SMALL_1X1 -> new Hitbox(-0.5d, 0.5d, 0.0d, 1.0d, -0.1875d, 0.125d);
            case WIDE_3X2 -> mountType == TvMountType.STAND
                    ? new Hitbox(-0.5d, 2.5d, 0.0d, 2.0d, -0.1875d, 0.125d)
                    : new Hitbox(-0.5d, 2.5d, 0.0d, 2.0d, -0.5d, -0.15625d);
            case THEATER_4X3 -> new Hitbox(-0.5d, 3.5d, 0.0d, 3.0d, -0.5d, -0.15625d);
        };
    }

    public static Hitbox hitbox(TvFurnitureSpec spec, TvMountType mountType) {
        Objects.requireNonNull(spec, "spec");
        return hitbox(spec.sizeType(), mountType);
    }

    /** Four screen corners (bottom-left, bottom-right, top-right, top-left) at the screen front depth. */
    public static List<Vec3> screenCornersWorld(BlockPos origin, TvFacing facing, TvSizeType sizeType,
            TvMountType mountType) {
        ScreenRect rect = screenRect(sizeType, mountType);
        return screenCornersWorld(origin, facing, rect, rect.screenFrontNormal());
    }

    public static List<Vec3> screenCornersWorld(BlockPos origin, TvFacing facing, ScreenRect rect,
            double frontNormal) {
        Objects.requireNonNull(rect, "rect");
        return List.of(
                localToWorld(origin, facing, rect.rightMin(), rect.upMin(), frontNormal),
                localToWorld(origin, facing, rect.rightMax(), rect.upMin(), frontNormal),
                localToWorld(origin, facing, rect.rightMax(), rect.upMax(), frontNormal),
                localToWorld(origin, facing, rect.rightMin(), rect.upMax(), frontNormal));
    }

    public static float itemDisplayYawDegrees(TvFacing facing) {
        Objects.requireNonNull(facing, "facing");
        return facing.itemDisplayYawDegrees();
    }

    public static TvMountType defaultMountFor(TvSizeType sizeType) {
        Objects.requireNonNull(sizeType, "sizeType");
        return switch (sizeType) {
            case SMALL_1X1, WIDE_3X2 -> TvMountType.STAND;
            case THEATER_4X3 -> TvMountType.WALL;
        };
    }

    public static void requireMount(TvSizeType sizeType, TvMountType mountType) {
        Objects.requireNonNull(sizeType, "sizeType");
        Objects.requireNonNull(mountType, "mountType");
        if (!sizeType.spec().supportsMount(mountType)) {
            throw new IllegalArgumentException(
                    "Mount " + mountType + " is not supported for " + sizeType.skuId());
        }
    }

    /** All generated model ids (placed parts + GUI item models), in canonical order. */
    public static List<String> allModelIds() {
        List<String> ids = new ArrayList<>(12);
        for (PartSpec part : parts(TvSizeType.SMALL_1X1, TvMountType.STAND)) {
            ids.add(part.partId());
        }
        ids.add(TvFurnitureSpec.SMALL_1X1.guiItemId());
        for (PartSpec part : parts(TvSizeType.WIDE_3X2, TvMountType.STAND)) {
            ids.add(part.partId());
        }
        for (PartSpec part : parts(TvSizeType.WIDE_3X2, TvMountType.WALL)) {
            ids.add(part.partId());
        }
        ids.add(TvFurnitureSpec.WIDE_3X2.guiItemId());
        for (PartSpec part : parts(TvSizeType.THEATER_4X3, TvMountType.WALL)) {
            ids.add(part.partId());
        }
        ids.add(TvFurnitureSpec.THEATER_4X3.guiItemId());
        return Collections.unmodifiableList(ids);
    }

    /** All generated item-definition ids, mirroring {@link #allModelIds()} item/HUD definitions. */
    public static List<String> allItemDefinitionIds() {
        return allModelIds();
    }
}
