package dev.fugu.tv.core.furniture;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Ray tests anchored on {@link TvFurnitureGeometry#screenCornersWorld}: for
 * SOUTH facing at origin (0,64,0) the small screen plane is at
 * z = 0.5 + 0.09775 = 0.59775, right = x - 0.5, up = y - 64.
 */
class TvScreenRayTest {

    private static final double EPS = 1e-6d;
    private static final TvFurnitureGeometry.BlockPos ORIGIN =
            new TvFurnitureGeometry.BlockPos(0, 64, 0);
    private static final double SMALL_PLANE_Z = 0.5d + 0.09775d;

    private static double ray(TvFacing facing, TvSizeType size, TvMountType mount,
            double eyeX, double eyeY, double eyeZ, double dx, double dy, double dz, double max) {
        return TvScreenRay.rayHitDistance(ORIGIN, facing, size, mount,
                eyeX, eyeY, eyeZ, dx, dy, dz, max);
    }

    @Test
    void smallStandSouthFrontalHit() {
        // centre of the 1x1 screen: right 0, up 0.5
        double d = ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, SMALL_PLANE_Z + 3.0, 0, 0, -1, 6.0);
        assertEquals(3.0, d, EPS);
    }

    @Test
    void wideStandSouthFrontalHit() {
        // WIDE STAND screen: right [-0.375, 2.375], up [0.34375, 1.84375], front 0.09775
        double d = ray(TvFacing.SOUTH, TvSizeType.WIDE_3X2, TvMountType.STAND,
                1.5, 65.09375, SMALL_PLANE_Z + 4.0, 0, 0, -1, 6.0);
        assertEquals(4.0, d, EPS);
    }

    @Test
    void wideWallSouthFrontalHit() {
        // WIDE WALL screen: up [0.21875, 1.78125], front -0.1835 -> plane z = 0.3165
        double planeZ = 0.5d - 0.1835d;
        double d = ray(TvFacing.SOUTH, TvSizeType.WIDE_3X2, TvMountType.WALL,
                1.5, 65.0, planeZ + 3.0, 0, 0, -1, 6.0);
        assertEquals(3.0, d, EPS);
    }

    @Test
    void theaterWallSouthFrontalHit() {
        // THEATER WALL screen: right [-0.375, 3.375], up [0.25, 2.875], front -0.1835
        double planeZ = 0.5d - 0.1835d;
        double d = ray(TvFacing.SOUTH, TvSizeType.THEATER_4X3, TvMountType.WALL,
                2.0, 65.5625, planeZ + 4.0, 0, 0, -1, 6.0);
        assertEquals(4.0, d, EPS);
    }

    @Test
    void theaterWidePointMissesSmallScreenButHitsWideScreen() {
        // right = 1.5 is inside WIDE (max 2.375) but outside SMALL (max 0.40625 + tol)
        double eyeX = 0.5 + 1.5;
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                eyeX, 64.5, SMALL_PLANE_Z + 3.0, 0, 0, -1, 6.0), EPS);
        assertEquals(3.0, ray(TvFacing.SOUTH, TvSizeType.WIDE_3X2, TvMountType.STAND,
                eyeX, 65.0, SMALL_PLANE_Z + 3.0, 0, 0, -1, 6.0), EPS);
    }

    @Test
    void allFacingsFrontalHit() {
        // NORTH: plane z = 0.5 - 0.09775, viewer further north looking +z
        assertEquals(3.0, ray(TvFacing.NORTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, (0.5 - 0.09775) - 3.0, 0, 0, 1, 6.0), EPS);
        // EAST: plane x = 0.5 + 0.09775, right axis is -z so centre is z=0.5
        assertEquals(3.0, ray(TvFacing.EAST, TvSizeType.SMALL_1X1, TvMountType.STAND,
                (0.5 + 0.09775) + 3.0, 64.5, 0.5, -1, 0, 0, 6.0), EPS);
        // WEST: plane x = 0.5 - 0.09775
        assertEquals(3.0, ray(TvFacing.WEST, TvSizeType.SMALL_1X1, TvMountType.STAND,
                (0.5 - 0.09775) - 3.0, 64.5, 0.5, 1, 0, 0, 6.0), EPS);
    }

    @Test
    void distanceBeyondMaxIsMissButWithinLargerMaxHits() {
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, SMALL_PLANE_Z + 7.0, 0, 0, -1, 6.0), EPS);
        assertEquals(7.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, SMALL_PLANE_Z + 7.0, 0, 0, -1, 10.0), EPS);
        // exactly at maxDistance is a hit
        assertEquals(6.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, SMALL_PLANE_Z + 6.0, 0, 0, -1, 6.0), EPS);
    }

    @Test
    void unnormalizedDirectionDistanceUsesEuclideanLength() {
        assertEquals(3.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, SMALL_PLANE_Z + 3.0, 0, 0, -2.0, 6.0), EPS);
        assertEquals(3.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, SMALL_PLANE_Z + 3.0, 0, 0, -0.25, 6.0), EPS);
        // a short direction must still be range-checked by real distance, not by t
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, SMALL_PLANE_Z + 7.0, 0, 0, -0.25, 6.0), EPS);
    }

    @Test
    void rearParallelAndAwayRaysMiss() {
        // behind the screen (south-facing TV, eye on the wall side) looking at the back
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, SMALL_PLANE_Z - 3.0, 0, 0, 1, 6.0), EPS);
        // in front but looking away from the screen
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, SMALL_PLANE_Z + 3.0, 0, 0, 1, 6.0), EPS);
        // parallel rays
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, SMALL_PLANE_Z + 3.0, 1, 0, 0, 6.0), EPS);
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, SMALL_PLANE_Z + 3.0, 0, 1, 0, 6.0), EPS);
        // eye exactly on the plane: t == 0
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, SMALL_PLANE_Z, 0, 0, -1, 6.0), EPS);
    }

    @Test
    void outsideScreenRectMisses() {
        // above the screen
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5 + 2.0, SMALL_PLANE_Z + 3.0, 0, 0, -1, 6.0), EPS);
        // below the screen
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5 - 2.0, SMALL_PLANE_Z + 3.0, 0, 0, -1, 6.0), EPS);
        // left of the screen
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5 - 2.0, 64.5, SMALL_PLANE_Z + 3.0, 0, 0, -1, 6.0), EPS);
    }

    @Test
    void edgeToleranceBoundary() {
        // SMALL rightMax = 0.40625; +0.04 inside the 0.05 tolerance, +0.06 outside
        assertEquals(3.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5 + 0.40625 + 0.04, 64.5, SMALL_PLANE_Z + 3.0, 0, 0, -1, 6.0), EPS);
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5 + 0.40625 + 0.06, 64.5, SMALL_PLANE_Z + 3.0, 0, 0, -1, 6.0), EPS);
        // SMALL upMin = 0.28125; -0.04 inside tolerance, -0.06 outside
        assertEquals(3.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.0 + 0.28125 - 0.04, SMALL_PLANE_Z + 3.0, 0, 0, -1, 6.0), EPS);
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.0 + 0.28125 - 0.06, SMALL_PLANE_Z + 3.0, 0, 0, -1, 6.0), EPS);
        // exactly at the corner is a hit
        assertEquals(3.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5 + 0.40625, 64.0 + 0.8125, SMALL_PLANE_Z + 3.0, 0, 0, -1, 6.0), EPS);
    }

    @Test
    void diagonalRayHitDistanceIsEuclidean() {
        // diagonal to hit point (2.0, 65.0, plane): delta (1.5, 0, -3), length sqrt(11.25);
        // right=1.5 / up=1.0 is inside WIDE but outside SMALL (rightMax 0.40625)
        double d = ray(TvFacing.SOUTH, TvSizeType.WIDE_3X2, TvMountType.STAND,
                0.5, 65.0, SMALL_PLANE_Z + 3.0, 1.5, 0, -3.0, 6.0);
        assertEquals(Math.sqrt(11.25), d, EPS);
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 65.0, SMALL_PLANE_Z + 3.0, 1.5, 0, -3.0, 6.0), EPS);
    }

    @Test
    void invalidInputsFailClosed() {
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, SMALL_PLANE_Z + 3.0, 0, 0, 0, 6.0), EPS); // zero dir
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                Double.NaN, 64.5, SMALL_PLANE_Z + 3.0, 0, 0, -1, 6.0), EPS);
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, SMALL_PLANE_Z + 3.0, 0, 0, -1, 0.0), EPS);
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                0.5, 64.5, SMALL_PLANE_Z + 3.0, 0, 0, -1, -1.0), EPS);
        // unsupported mount combinations follow TvFurnitureGeometry (THEATER is WALL only, SMALL is STAND only)
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.THEATER_4X3, TvMountType.STAND,
                2.0, 65.5625, SMALL_PLANE_Z + 3.0, 0, 0, -1, 6.0), EPS);
        assertEquals(-1.0, ray(TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.WALL,
                0.5, 64.5, SMALL_PLANE_Z + 3.0, 0, 0, -1, 6.0), EPS);
        assertEquals(-1.0, TvScreenRay.rayHitDistance(null, TvFacing.SOUTH,
                TvSizeType.SMALL_1X1, TvMountType.STAND, 0, 0, 0, 0, 0, -1, 6.0), EPS);
        assertEquals(-1.0, TvScreenRay.rayHitDistance(ORIGIN, null,
                TvSizeType.SMALL_1X1, TvMountType.STAND, 0, 0, 0, 0, 0, -1, 6.0), EPS);
        assertEquals(-1.0, TvScreenRay.rayHitDistance(ORIGIN, TvFacing.SOUTH,
                null, TvMountType.STAND, 0, 0, 0, 0, 0, -1, 6.0), EPS);
        assertEquals(-1.0, TvScreenRay.rayHitDistance(ORIGIN, TvFacing.SOUTH,
                TvSizeType.SMALL_1X1, null, 0, 0, 0, 0, 0, -1, 6.0), EPS);
    }

    @Test
    void matchesScreenCornersWorldPlane() {
        // The four corners from screenCornersWorld all lie on the ray plane:
        // aiming at each corner from 3 blocks in front must hit at >= 3.
        var corners = TvFurnitureGeometry.screenCornersWorld(ORIGIN, TvFacing.SOUTH,
                TvSizeType.WIDE_3X2, TvMountType.STAND);
        for (var c : corners) {
            double eyeX = c.x();
            double eyeZ = c.z() + 3.0;
            double d = ray(TvFacing.SOUTH, TvSizeType.WIDE_3X2, TvMountType.STAND,
                    eyeX, c.y(), eyeZ, 0, 0, -1, 6.0);
            assertEquals(3.0, d, EPS);
        }
    }
}
