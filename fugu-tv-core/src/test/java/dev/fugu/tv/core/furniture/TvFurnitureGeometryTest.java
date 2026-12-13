package dev.fugu.tv.core.furniture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TvFurnitureGeometryTest {
    private static final double EPS = 1e-9d;

    @Test
    void facingMatchesSharedRightHandedConvention() {
        assertFacing(TvFacing.NORTH, 0, -1, -1, 0, 180.0f);
        assertFacing(TvFacing.SOUTH, 0, 1, 1, 0, 0.0f);
        assertFacing(TvFacing.EAST, 1, 0, 0, -1, -90.0f);
        assertFacing(TvFacing.WEST, -1, 0, 0, 1, 90.0f);
        for (TvFacing facing : TvFacing.values()) {
            assertEquals(facing.opposite().opposite(), facing);
            assertEquals(facing.opposite().yawDegrees(), facing.itemDisplayYawDegrees());
            // explicit right-handed basis: (rightX, rightZ) rotated -90deg in XZ gives (modX, modZ) per table
            assertEquals(facing.modX(), -facing.rightZ());
            assertEquals(facing.modZ(), facing.rightX());
        }
        assertEquals(TvFacing.NORTH, TvFacing.parse("north"));
        assertEquals(TvFacing.WEST, TvFacing.fromLookDirection(1.0d, 0.0d));
        assertEquals(TvFacing.EAST, TvFacing.fromLookDirection(-1.0d, 0.0d));
        assertEquals(TvFacing.NORTH, TvFacing.fromLookDirection(0.0d, 1.0d));
        assertEquals(TvFacing.SOUTH, TvFacing.fromLookDirection(0.0d, -1.0d));
    }

    private static void assertFacing(TvFacing facing, int modX, int modZ, int rightX, int rightZ, float yaw) {
        assertEquals(modX, facing.modX());
        assertEquals(modZ, facing.modZ());
        assertEquals(rightX, facing.rightX());
        assertEquals(rightZ, facing.rightZ());
        assertEquals(yaw, facing.yawDegrees());
    }

    @Test
    void localToWorldUsesCanonicalFormulaForAllFacings() {
        TvFurnitureGeometry.BlockPos origin = new TvFurnitureGeometry.BlockPos(10, 64, 20);
        // SOUTH: right=+X, normal=+Z, center=(10.5,20.5)
        TvFurnitureGeometry.Vec3 south = TvFurnitureGeometry.localToWorld(origin, TvFacing.SOUTH, 1.0d, 2.0d, 3.0d);
        assertEquals(11.5d, south.x(), EPS);
        assertEquals(66.0d, south.y(), EPS);
        assertEquals(23.5d, south.z(), EPS);
        // NORTH: right=-X, normal=-Z
        TvFurnitureGeometry.Vec3 north = TvFurnitureGeometry.localToWorld(origin, TvFacing.NORTH, 1.0d, 2.0d, 3.0d);
        assertEquals(9.5d, north.x(), EPS);
        assertEquals(66.0d, north.y(), EPS);
        assertEquals(17.5d, north.z(), EPS);
        // EAST: right=-Z, normal=+X
        TvFurnitureGeometry.Vec3 east = TvFurnitureGeometry.localToWorld(origin, TvFacing.EAST, 1.0d, 2.0d, 3.0d);
        assertEquals(13.5d, east.x(), EPS);
        assertEquals(19.5d, east.z(), EPS);
        // WEST: right=+Z, normal=-X
        TvFurnitureGeometry.Vec3 west = TvFurnitureGeometry.localToWorld(origin, TvFacing.WEST, 1.0d, 2.0d, 3.0d);
        assertEquals(7.5d, west.x(), EPS);
        assertEquals(21.5d, west.z(), EPS);
        // zero offsets land on the origin block center at floor height
        TvFurnitureGeometry.Vec3 center = TvFurnitureGeometry.localToWorld(origin, TvFacing.EAST, 0, 0, 0);
        assertEquals(10.5d, center.x(), EPS);
        assertEquals(64.0d, center.y(), EPS);
        assertEquals(20.5d, center.z(), EPS);
    }

    @Test
    void smallStandPartsScreenAndHitbox() {
        List<TvFurnitureGeometry.PartSpec> parts = TvFurnitureGeometry.parts(TvSizeType.SMALL_1X1, TvMountType.STAND);
        assertEquals(1, parts.size());
        assertEquals("fugu_tv:tv_small_1x1_stand", parts.get(0).partId());
        assertEquals(0.0d, parts.get(0).right(), EPS);
        assertEquals(0.5d, parts.get(0).up(), EPS);
        assertEquals(0.0d, parts.get(0).normal(), EPS);

        TvFurnitureGeometry.ScreenRect screen = TvFurnitureGeometry.screenRect(TvSizeType.SMALL_1X1, TvMountType.STAND);
        assertEquals(-0.40625d, screen.rightMin(), EPS);
        assertEquals(0.40625d, screen.rightMax(), EPS);
        assertEquals(0.28125d, screen.upMin(), EPS);
        assertEquals(0.8125d, screen.upMax(), EPS);
        assertEquals(0.09375d, screen.bezelFrontNormal(), EPS);
        assertEquals(0.09775d, screen.screenFrontNormal(), EPS);
        assertEquals(0.004d, screen.screenFrontNormal() - screen.bezelFrontNormal(), EPS);

        TvFurnitureGeometry.Hitbox hitbox = TvFurnitureGeometry.hitbox(TvSizeType.SMALL_1X1, TvMountType.STAND);
        assertEquals(-0.5d, hitbox.rightMin(), EPS);
        assertEquals(0.5d, hitbox.rightMax(), EPS);
        assertEquals(0.0d, hitbox.upMin(), EPS);
        assertEquals(1.0d, hitbox.upMax(), EPS);
        assertEquals(-0.1875d, hitbox.normalMin(), EPS);
        assertEquals(0.125d, hitbox.normalMax(), EPS);

        TvFurnitureGeometry.BlockPos origin = new TvFurnitureGeometry.BlockPos(0, 64, 0);
        assertEquals(List.of(new TvFurnitureGeometry.BlockPos(0, 63, 0)),
                TvFurnitureGeometry.supportBlocks(origin, TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND));
        assertThrows(IllegalArgumentException.class,
                () -> TvFurnitureGeometry.parts(TvSizeType.SMALL_1X1, TvMountType.WALL));
    }

    @Test
    void wideStandAndWallPartsScreenHitboxAndSupports() {
        List<TvFurnitureGeometry.PartSpec> stand = TvFurnitureGeometry.parts(TvSizeType.WIDE_3X2, TvMountType.STAND);
        assertEquals(2, stand.size());
        assertEquals("fugu_tv:tv_wide_3x2_stand_left", stand.get(0).partId());
        assertEquals(0.25d, stand.get(0).right(), EPS);
        assertEquals(1.0d, stand.get(0).up(), EPS);
        assertEquals(0.0d, stand.get(0).normal(), EPS);
        assertEquals("fugu_tv:tv_wide_3x2_stand_right", stand.get(1).partId());
        assertEquals(1.75d, stand.get(1).right(), EPS);

        TvFurnitureGeometry.ScreenRect standScreen = TvFurnitureGeometry.screenRect(TvSizeType.WIDE_3X2,
                TvMountType.STAND);
        assertEquals(-0.375d, standScreen.rightMin(), EPS);
        assertEquals(2.375d, standScreen.rightMax(), EPS);
        assertEquals(0.34375d, standScreen.upMin(), EPS);
        assertEquals(1.84375d, standScreen.upMax(), EPS);
        assertEquals(0.09375d, standScreen.bezelFrontNormal(), EPS);
        assertEquals(0.09775d, standScreen.screenFrontNormal(), EPS);

        TvFurnitureGeometry.BlockPos origin = new TvFurnitureGeometry.BlockPos(0, 64, 0);
        // Occupied is the full W x H plane for both mounts; STAND support is the bottom row shifted down.
        assertEquals(6, TvFurnitureGeometry.footprint(origin, TvFacing.SOUTH, TvSizeType.WIDE_3X2,
                TvMountType.STAND).size());
        assertEquals(List.of(
                new TvFurnitureGeometry.BlockPos(0, 63, 0),
                new TvFurnitureGeometry.BlockPos(1, 63, 0),
                new TvFurnitureGeometry.BlockPos(2, 63, 0)),
                TvFurnitureGeometry.supportBlocks(origin, TvFacing.SOUTH, TvSizeType.WIDE_3X2, TvMountType.STAND));
        TvFurnitureGeometry.Hitbox standHit = TvFurnitureGeometry.hitbox(TvSizeType.WIDE_3X2, TvMountType.STAND);
        assertEquals(-0.5d, standHit.rightMin(), EPS);
        assertEquals(2.5d, standHit.rightMax(), EPS);
        assertEquals(0.0d, standHit.upMin(), EPS);
        assertEquals(2.0d, standHit.upMax(), EPS);
        assertEquals(-0.1875d, standHit.normalMin(), EPS);
        assertEquals(0.125d, standHit.normalMax(), EPS);

        List<TvFurnitureGeometry.PartSpec> wall = TvFurnitureGeometry.parts(TvSizeType.WIDE_3X2, TvMountType.WALL);
        assertEquals("fugu_tv:tv_wide_3x2_wall_left", wall.get(0).partId());
        assertEquals(0.25d, wall.get(0).right(), EPS);
        assertEquals(1.0d, wall.get(0).up(), EPS);
        assertEquals(-0.28125d, wall.get(0).normal(), EPS);
        assertEquals("fugu_tv:tv_wide_3x2_wall_right", wall.get(1).partId());
        assertEquals(1.75d, wall.get(1).right(), EPS);
        assertEquals(-0.28125d, wall.get(1).normal(), EPS);

        TvFurnitureGeometry.ScreenRect wallScreen = TvFurnitureGeometry.screenRect(TvSizeType.WIDE_3X2,
                TvMountType.WALL);
        assertEquals(-0.375d, wallScreen.rightMin(), EPS);
        assertEquals(2.375d, wallScreen.rightMax(), EPS);
        assertEquals(0.21875d, wallScreen.upMin(), EPS);
        assertEquals(1.78125d, wallScreen.upMax(), EPS);
        assertEquals(-0.1875d, wallScreen.bezelFrontNormal(), EPS);
        assertEquals(-0.1835d, wallScreen.screenFrontNormal(), EPS);
        assertEquals(0.004d, wallScreen.screenFrontNormal() - wallScreen.bezelFrontNormal(), EPS);

        List<TvFurnitureGeometry.BlockPos> wallSupport = TvFurnitureGeometry.supportBlocks(origin, TvFacing.SOUTH,
                TvSizeType.WIDE_3X2, TvMountType.WALL);
        assertEquals(6, wallSupport.size());
        assertTrue(wallSupport.contains(new TvFurnitureGeometry.BlockPos(0, 64, -1)));
        assertTrue(wallSupport.contains(new TvFurnitureGeometry.BlockPos(2, 65, -1)));
        TvFurnitureGeometry.Hitbox wallHit = TvFurnitureGeometry.hitbox(TvSizeType.WIDE_3X2, TvMountType.WALL);
        assertEquals(-0.5d, wallHit.normalMin(), EPS);
        assertEquals(-0.15625d, wallHit.normalMax(), EPS);
    }

    @Test
    void theaterWallFourPartsScreenSupportsAndHitbox() {
        List<TvFurnitureGeometry.PartSpec> parts = TvFurnitureGeometry.parts(TvSizeType.THEATER_4X3, TvMountType.WALL);
        assertEquals(4, parts.size());
        assertPart(parts.get(0), "fugu_tv:tv_theater_4x3_wall_bottom_left", 0.5d, 0.75d, -0.28125d);
        assertPart(parts.get(1), "fugu_tv:tv_theater_4x3_wall_bottom_right", 2.5d, 0.75d, -0.28125d);
        assertPart(parts.get(2), "fugu_tv:tv_theater_4x3_wall_top_left", 0.5d, 2.25d, -0.28125d);
        assertPart(parts.get(3), "fugu_tv:tv_theater_4x3_wall_top_right", 2.5d, 2.25d, -0.28125d);
        assertThrows(IllegalArgumentException.class,
                () -> TvFurnitureGeometry.parts(TvSizeType.THEATER_4X3, TvMountType.STAND));

        TvFurnitureGeometry.ScreenRect screen = TvFurnitureGeometry.screenRect(TvSizeType.THEATER_4X3,
                TvMountType.WALL);
        assertEquals(-0.375d, screen.rightMin(), EPS);
        assertEquals(3.375d, screen.rightMax(), EPS);
        assertEquals(0.25d, screen.upMin(), EPS);
        assertEquals(2.875d, screen.upMax(), EPS);
        assertEquals(-0.1875d, screen.bezelFrontNormal(), EPS);
        assertEquals(-0.1835d, screen.screenFrontNormal(), EPS);

        TvFurnitureGeometry.BlockPos origin = new TvFurnitureGeometry.BlockPos(0, 64, 0);
        List<TvFurnitureGeometry.BlockPos> support = TvFurnitureGeometry.supportBlocks(origin, TvFacing.EAST,
                TvSizeType.THEATER_4X3, TvMountType.WALL);
        assertEquals(12, support.size());
        assertEquals(12, Set.copyOf(support).size());
        // EAST: right = -Z, so columns extend toward -Z; behind is -X.
        assertTrue(support.contains(new TvFurnitureGeometry.BlockPos(-1, 64, 0)));
        assertTrue(support.contains(new TvFurnitureGeometry.BlockPos(-1, 66, -3)));

        TvFurnitureGeometry.Hitbox hitbox = TvFurnitureGeometry.hitbox(TvSizeType.THEATER_4X3, TvMountType.WALL);
        assertEquals(-0.5d, hitbox.rightMin(), EPS);
        assertEquals(3.5d, hitbox.rightMax(), EPS);
        assertEquals(0.0d, hitbox.upMin(), EPS);
        assertEquals(3.0d, hitbox.upMax(), EPS);
        assertEquals(-0.5d, hitbox.normalMin(), EPS);
        assertEquals(-0.15625d, hitbox.normalMax(), EPS);
    }

    private static void assertPart(TvFurnitureGeometry.PartSpec part, String id, double right, double up,
            double normal) {
        assertEquals(id, part.partId());
        assertEquals(right, part.right(), EPS);
        assertEquals(up, part.up(), EPS);
        assertEquals(normal, part.normal(), EPS);
    }

    @Test
    void screenCornersConvertThroughCanonicalFormula() {
        TvFurnitureGeometry.BlockPos origin = new TvFurnitureGeometry.BlockPos(10, 64, 20);
        List<TvFurnitureGeometry.Vec3> corners = TvFurnitureGeometry.screenCornersWorld(origin, TvFacing.SOUTH,
                TvSizeType.SMALL_1X1, TvMountType.STAND);
        assertEquals(4, corners.size());
        // bottom-left at screen front (+0.09775 normal = +Z for SOUTH)
        assertEquals(10.5d - 0.40625d, corners.get(0).x(), EPS);
        assertEquals(64.0d + 0.28125d, corners.get(0).y(), EPS);
        assertEquals(20.5d + 0.09775d, corners.get(0).z(), EPS);
        // top-right
        assertEquals(10.5d + 0.40625d, corners.get(2).x(), EPS);
        assertEquals(64.0d + 0.8125d, corners.get(2).y(), EPS);
        assertEquals(20.5d + 0.09775d, corners.get(2).z(), EPS);
    }

    @Test
    void allGeneratedModelIdsAreExactlyTwelve() {
        List<String> ids = TvFurnitureGeometry.allModelIds();
        assertEquals(12, ids.size());
        assertEquals(Set.copyOf(ids).size(), ids.size());
        assertEquals(List.of(
                "fugu_tv:tv_small_1x1_stand",
                "fugu_tv:tv_small_1x1_item",
                "fugu_tv:tv_wide_3x2_stand_left",
                "fugu_tv:tv_wide_3x2_stand_right",
                "fugu_tv:tv_wide_3x2_wall_left",
                "fugu_tv:tv_wide_3x2_wall_right",
                "fugu_tv:tv_wide_3x2_item",
                "fugu_tv:tv_theater_4x3_wall_bottom_left",
                "fugu_tv:tv_theater_4x3_wall_bottom_right",
                "fugu_tv:tv_theater_4x3_wall_top_left",
                "fugu_tv:tv_theater_4x3_wall_top_right",
                "fugu_tv:tv_theater_4x3_item"), ids);
    }
}
