package dev.fugu.lounge.blackjack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.blackjack.BlackjackWorldGeometry.HitZone;
import dev.fugu.lounge.blackjack.BlackjackWorldGeometry.HitZoneType;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec2;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class BlackjackWorldGeometryTest {
    private static final double EPS = 1e-6;
    private static final BlockPos ORIGIN = new BlockPos(12, 64, -20);

    @ParameterizedTest
    @EnumSource(Facing.class)
    void localToWorldAndWorldToLocalRoundTripAcrossAllFourFacings(Facing facing) {
        double[][] samples = {
            {0.0, 0.0, 0.0},
            {-1.05, 0.06, -0.58},
            {1.05, 0.004, -0.58},
            {-1.02, 0.0, 0.18},
            {0.0, 0.01, 0.62},
            {1.02, 0.02, 0.18},
            {-0.45, 0.006, -0.45},
            {1.49, 0.0, 0.99}
        };
        for (double[] s : samples) {
            Vec3 world = BlackjackWorldGeometry.localToWorld(ORIGIN, facing, s[0], s[1], s[2]);
            Vec3 back = BlackjackWorldGeometry.worldToLocal(ORIGIN, facing, world);
            assertEquals(s[0], back.x(), EPS, "localX mismatch for " + facing);
            assertEquals(s[1], back.y(), EPS, "localY mismatch for " + facing);
            assertEquals(s[2], back.z(), EPS, "localZ mismatch for " + facing);
            assertEquals(
                    ORIGIN.y() + BlackjackWorldGeometry.TABLE_SURFACE_Y + s[1],
                    world.y(),
                    EPS);
        }
    }

    @ParameterizedTest
    @EnumSource(Facing.class)
    void raycastHitsAllZonesAccuratelyAcrossAllFourFacings(Facing facing) {
        // 5 seats
        for (int seatIdx = 0; seatIdx < BlackjackTableEngine.MAX_SEATS; seatIdx++) {
            Vec2 seat = BlackjackWorldGeometry.seatLocalXZ(seatIdx);
            HitZone hit = castAtLocalPoint(facing, seat.u(), seat.v());
            assertTrue(hit.isHit());
            assertEquals(HitZoneType.SEAT, hit.type(), "Expected SEAT for seat " + seatIdx + " facing " + facing);
            assertEquals(seatIdx, hit.seatIndex());
            assertEquals(seat.u(), hit.localX(), EPS);
            assertEquals(seat.v(), hit.localZ(), EPS);
        }

        // Shoe
        HitZone shoeHit = castAtLocalPoint(
                facing,
                BlackjackWorldGeometry.SHOE_LOCAL_XZ.u(),
                BlackjackWorldGeometry.SHOE_LOCAL_XZ.v());
        assertEquals(HitZoneType.SHOE, shoeHit.type());
        assertEquals(-1, shoeHit.seatIndex());

        // Chip tray
        HitZone trayHit = castAtLocalPoint(
                facing,
                BlackjackWorldGeometry.CHIP_TRAY_LOCAL_XZ.u(),
                BlackjackWorldGeometry.CHIP_TRAY_LOCAL_XZ.v());
        assertEquals(HitZoneType.CHIP_TRAY, trayHit.type());
        assertEquals(-1, trayHit.seatIndex());

        // Dealer area
        HitZone dealerHit = castAtLocalPoint(facing, 0.0, BlackjackWorldGeometry.DEALER_CARDS_LOCAL_Z);
        assertEquals(HitZoneType.DEALER_AREA, dealerHit.type());

        // Table rim (inside 3x2 bounds, outside specific zones)
        HitZone rimHit = castAtLocalPoint(facing, 1.42, 0.90);
        assertEquals(HitZoneType.TABLE_RIM, rimHit.type());

        // Outside table bounds -> NONE
        HitZone outsideHit = castAtLocalPoint(facing, 1.70, 0.0);
        assertEquals(HitZoneType.NONE, outsideHit.type());
        assertFalse(outsideHit.isHit());
    }

    @Test
    void raycastRejectsParallelBehindAndOutOfRangeRays() {
        Vec3 center = BlackjackWorldGeometry.tableCenter(ORIGIN, Facing.SOUTH);
        Vec3 eye = new Vec3(center.x(), center.y() + 1.2, center.z() + 1.5);

        // Parallel to table surface (dy = 0)
        assertEquals(
                HitZoneType.NONE,
                BlackjackWorldGeometry.raycastTableSurface(
                        ORIGIN, Facing.SOUTH, eye, new Vec3(0.0, 0.0, -1.0), 6.0).type());

        // Pointing away (upward)
        assertEquals(
                HitZoneType.NONE,
                BlackjackWorldGeometry.raycastTableSurface(
                        ORIGIN, Facing.SOUTH, eye, new Vec3(0.0, 1.0, -1.0), 6.0).type());

        // Too far (maxDistance < actual distance)
        Vec3 toCenter = new Vec3(center.x() - eye.x(), center.y() - eye.y(), center.z() - eye.z());
        assertEquals(
                HitZoneType.NONE,
                BlackjackWorldGeometry.raycastTableSurface(
                        ORIGIN, Facing.SOUTH, eye, toCenter, 0.5).type());
    }

    @Test
    void playerSplitAndDealerCardAndShoePositionsAreWellFormed() {
        // Single-hand card fan offsets and monotonically increasing Y lift
        Vec3 c0 = BlackjackWorldGeometry.playerCardLocalPos(2, 0, 1, 0);
        Vec3 c1 = BlackjackWorldGeometry.playerCardLocalPos(2, 0, 1, 1);
        Vec3 c2 = BlackjackWorldGeometry.playerCardLocalPos(2, 0, 1, 2);
        assertEquals(0.0, c0.x(), EPS);
        assertEquals(0.62 + BlackjackWorldGeometry.SEAT_CARD_DELTA_Z, c0.z(), EPS);
        assertTrue(c1.x() > c0.x() && c2.x() > c1.x());
        assertTrue(c1.y() > c0.y() && c2.y() > c1.y());
        assertTrue(c1.z() < c0.z() && c2.z() < c1.z());

        // Split hands separate symmetrically left/right of seat center
        Vec3 h0 = BlackjackWorldGeometry.playerCardLocalPos(2, 0, 2, 0);
        Vec3 h1 = BlackjackWorldGeometry.playerCardLocalPos(2, 1, 2, 0);
        assertEquals(-BlackjackWorldGeometry.SPLIT_HAND_OFFSET_X, h0.x(), EPS);
        assertEquals(BlackjackWorldGeometry.SPLIT_HAND_OFFSET_X, h1.x(), EPS);

        // Dealer cards centered at x=0, z=-0.45
        Vec3 d0 = BlackjackWorldGeometry.dealerCardLocalPos(0, 2);
        Vec3 d1 = BlackjackWorldGeometry.dealerCardLocalPos(1, 2);
        assertEquals(-d1.x(), d0.x(), EPS);
        assertEquals(BlackjackWorldGeometry.DEALER_CARDS_LOCAL_Z, d0.z(), EPS);
        assertTrue(d1.y() > d0.y());

        // Shoe launch position & 3x2 footprint size
        Vec3 shoe = BlackjackWorldGeometry.shoeLaunchLocalPos();
        assertEquals(-1.05, shoe.x(), EPS);
        assertEquals(-0.58, shoe.z(), EPS);
        assertTrue(shoe.y() > 0.0);
        assertEquals(6, BlackjackWorldGeometry.footprint(ORIGIN, Facing.NORTH).size());
        assertEquals(6, BlackjackWorldGeometry.supportFloor(ORIGIN, Facing.EAST).size());
        assertEquals(12, BlackjackWorldGeometry.bodyAir(ORIGIN, Facing.WEST).size());
    }

    private static HitZone castAtLocalPoint(Facing facing, double targetLocalX, double targetLocalZ) {
        Vec3 targetWorld = BlackjackWorldGeometry.localToWorld(ORIGIN, facing, targetLocalX, 0.0, targetLocalZ);
        Vec3 eye = new Vec3(targetWorld.x() + 0.8, targetWorld.y() + 1.4, targetWorld.z() + 0.6);
        Vec3 dir = new Vec3(
                targetWorld.x() - eye.x(),
                targetWorld.y() - eye.y(),
                targetWorld.z() - eye.z());
        return BlackjackWorldGeometry.raycastTableSurface(ORIGIN, facing, eye, dir, 6.0);
    }
}
