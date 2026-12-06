package dev.fugu.lounge.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.core.BilliardPhysics.AimGuide;
import dev.fugu.lounge.core.BilliardPhysics.BallState;
import dev.fugu.lounge.core.BilliardPhysics.Pocket;
import dev.fugu.lounge.core.BilliardPhysics.ShotTelemetry;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class BilliardPhysicsTest {

    @Test
    void eightBallBreakSpreadsBallsWithoutTunnelingOrNan() {
        BilliardPhysics phys = BilliardPhysics.rackEightBall(new Random(7L));
        assertEquals(16, phys.balls().size());
        phys.strikeCuePower(0.0, 1.0);
        ShotTelemetry tel = phys.stepUntilSettled(400);
        assertFalse(phys.isMoving());
        assertEquals(1, tel.firstHitBallId() > 0 ? 1 : 0);
        for (BallState b : phys.balls()) {
            assertTrue(Double.isFinite(b.x()) && Double.isFinite(b.z()));
            assertTrue(Double.isFinite(b.qw()) && Double.isFinite(b.qx()));
            if (!b.pocketed()) {
                assertTrue(Math.abs(b.x()) <= BilliardPhysics.HALF_X);
                assertTrue(Math.abs(b.z()) <= BilliardPhysics.HALF_Z);
            }
        }
    }

    @Test
    void elasticHeadOnCollisionConservesMomentumAndSeparatesBalls() {
        List<BallState> init = List.of(
                new BallState(0, -0.40, 0.0, 0.0, 0.0, false, 0, 0, 0, 1),
                new BallState(1, 0.0, 0.0, 0.0, 0.0, false, 0, 0, 0, 1));
        BilliardPhysics phys = BilliardPhysics.fromBalls(init);
        phys.strikeCue(0.0, 3.0);
        for (int i = 0; i < 4; i++) {
            phys.stepTick();
        }
        BallState cue = phys.ball(0);
        BallState obj = phys.ball(1);
        assertEquals(1, phys.telemetry().firstHitBallId());
        assertTrue(obj.vx() > 2.0, "object ball should carry most forward velocity");
        assertTrue(cue.vx() < 0.3, "cue ball should nearly stop on head-on hit");
        assertTrue(Math.hypot(cue.x() - obj.x(), cue.z() - obj.z()) >= 2.0 * BilliardPhysics.BALL_RADIUS - 1e-4);
    }

    @Test
    void cushionBounceReflectsWithRestitutionAndRecordsTelemetry() {
        List<BallState> init = List.of(
                new BallState(0, 0.0, 0.0, 0.0, 0.0, false, 0, 0, 0, 1),
                new BallState(1, 0.30, 0.0, 0.0, 0.0, false, 0, 0, 0, 1));
        BilliardPhysics phys = BilliardPhysics.fromBalls(init);
        phys.strikeCue(0.0, 4.0);
        ShotTelemetry tel = phys.stepUntilSettled(300);
        assertEquals(1, tel.firstHitBallId());
        assertTrue(tel.hitCushionAfterContact());
        assertTrue(tel.collisionEvents().stream().anyMatch(e -> e.type() == BilliardPhysics.CollisionType.CUSHION));
    }

    @Test
    void allSixPocketsCaptureApproachingBalls() {
        for (int idx = 0; idx < BilliardPhysics.POCKETS.size(); idx++) {
            Pocket p = BilliardPhysics.POCKETS.get(idx);
            // Place ball 0.25m inward toward table center from pocket and shoot straight into pocket
            double dirX = p.x() == 0.0 ? 0.0 : Math.signum(p.x());
            double dirZ = Math.signum(p.z());
            double norm = Math.hypot(dirX, dirZ);
            dirX /= norm;
            dirZ /= norm;
            double startX = p.x() - dirX * 0.25;
            double startZ = p.z() - dirZ * 0.25;
            BilliardPhysics phys = BilliardPhysics.fromBalls(List.of(
                    new BallState(0, startX, startZ, 0.0, 0.0, false, 0, 0, 0, 1)));
            double angle = Math.atan2(p.z() - startZ, p.x() - startX);
            phys.strikeCue(angle, 2.2);
            ShotTelemetry tel = phys.stepUntilSettled(120);
            assertTrue(phys.ball(0).pocketed(), "Pocket " + idx + " failed to capture ball");
            assertTrue(tel.pocketedBallIds().contains(0));
        }
    }

    @Test
    void rollingUpdatesUnitQuaternionOrientation() {
        BilliardPhysics phys = BilliardPhysics.fromBalls(List.of(
                new BallState(0, -0.5, 0.0, 0.0, 0.0, false, 0, 0, 0, 1)));
        phys.strikeCue(0.0, 2.0);
        phys.stepTick();
        BallState cue = phys.ball(0);
        double qNorm = Math.sqrt(cue.qx() * cue.qx() + cue.qy() * cue.qy() + cue.qz() * cue.qz() + cue.qw() * cue.qw());
        assertEquals(1.0, qNorm, 1e-6);
        assertNotEquals(1.0, cue.qw(), 1e-4);
        assertTrue(Math.abs(cue.qz()) > 1e-4, "Rolling in +X must rotate around Z axis");
    }

    @Test
    void aimGuideDetectsObjectBallAndCushion() {
        BilliardPhysics phys = BilliardPhysics.fromBalls(List.of(
                new BallState(0, -0.5, 0.0, 0.0, 0.0, false, 0, 0, 0, 1),
                new BallState(3, 0.2, 0.0, 0.0, 0.0, false, 0, 0, 0, 1)));
        AimGuide hitGuide = phys.computeAimGuide(0.0);
        assertEquals(3, hitGuide.hitBallId());
        assertEquals(0.2 - 2.0 * BilliardPhysics.BALL_RADIUS, hitGuide.impactX(), 1e-4);

        AimGuide cushionGuide = phys.computeAimGuide(Math.PI / 2.0);
        assertEquals(-1, cushionGuide.hitBallId());
        assertEquals(BilliardPhysics.HALF_Z - BilliardPhysics.BALL_RADIUS, cushionGuide.impactZ(), 1e-4);
        assertTrue(cushionGuide.deflectionEndZ() < cushionGuide.impactZ());
    }

    @Test
    void cuePlacementValidatesBoundsKitchenAndOverlap() {
        BilliardPhysics phys = BilliardPhysics.fromBalls(List.of(
                new BallState(0, -0.61, 0.0, 0.0, 0.0, true, 0, 0, 0, 1),
                new BallState(1, -0.70, 0.10, 0.0, 0.0, false, 0, 0, 0, 1)));
        assertFalse(phys.isCuePlacementValid(0.0, 0.0, true), "kitchenOnly rejects x > -0.61");
        assertTrue(phys.isCuePlacementValid(0.0, 0.0, false));
        assertFalse(phys.isCuePlacementValid(-0.70, 0.12, false), "overlapping object ball");
        assertFalse(phys.isCuePlacementValid(1.20, 0.0, false), "out of rail bounds");
        assertTrue(phys.placeCueBall(-0.80, -0.20, true));
        assertFalse(phys.ball(0).pocketed());
    }

    @Test
    void respotBallFallsBackToZOffsetWhenCenterLineIsPacked() {
        java.util.ArrayList<BallState> init = new java.util.ArrayList<>();
        init.add(new BallState(8, 0.0, 0.0, 0.0, 0.0, true, 0, 0, 0, 1));
        int id = 1;
        for (double x = -1.14; x <= 1.15; x += 0.19) {
            int ballId = (id == 8) ? 15 : id;
            init.add(new BallState(ballId, x, 0.0, 0.0, 0.0, false, 0, 0, 0, 1));
            id++;
        }
        BilliardPhysics phys = BilliardPhysics.fromBalls(init);
        assertTrue(phys.respotBall(8, BilliardPhysics.FOOT_SPOT_X, 0.0));
        BallState eight = phys.ball(8);
        assertFalse(eight.pocketed());
        assertTrue(Math.abs(eight.z()) >= 0.04, "Expected fallback Z offset when center line is packed");
        assertTrue(Math.abs(eight.z()) <= BilliardPhysics.HALF_Z - BilliardPhysics.BALL_RADIUS);
        for (BallState other : phys.balls()) {
            if (other.id() != 8 && !other.pocketed()) {
                assertTrue(Math.hypot(eight.x() - other.x(), eight.z() - other.z()) >= 2.0 * BilliardPhysics.BALL_RADIUS - 1e-4);
            }
        }
    }
}
