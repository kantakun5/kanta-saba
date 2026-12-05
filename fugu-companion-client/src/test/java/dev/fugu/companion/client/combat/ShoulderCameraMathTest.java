package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.ShoulderCameraMath.ConvergenceAngles;
import dev.fugu.companion.client.combat.ShoulderCameraMath.LocalOffset;
import org.junit.jupiter.api.Test;

final class ShoulderCameraMathTest {
    @Test
    void smoothsSideSignTowardTargetShoulder() {
        double sign = 1.0;
        for (int i = 0; i < 60; i++) {
            double next = ShoulderCameraMath.smoothSideSign(sign, false, 1.0 / 60.0);
            assertTrue(next <= sign);
            assertTrue(next >= -1.0 && next <= 1.0);
            sign = next;
        }
        assertTrue(sign < -0.99);

        assertEquals(0.5, ShoulderCameraMath.smoothSideSign(0.5, true, 0.0), 1e-6);
        assertEquals(1.0, ShoulderCameraMath.smoothSideSign(-1.0, true, 10.0), 1e-4);
    }

    @Test
    void computesLocalOffsetForRightAndLeftShouldersAndCameraFx() {
        LocalOffset right = ShoulderCameraMath.computeLocalOffset(1.0, 0.68, 0.22, 2.6);
        assertEquals(0.68, right.right(), 1e-6);
        assertEquals(0.22, right.up(), 1e-6);
        assertEquals(2.6, right.back(), 1e-6);

        LocalOffset left = ShoulderCameraMath.computeLocalOffset(-1.0, 0.68, 0.22, 2.6);
        assertEquals(-0.68, left.right(), 1e-6);
        assertEquals(0.22, left.up(), 1e-6);
        assertEquals(2.6, left.back(), 1e-6);

        LocalOffset withFx =
                ShoulderCameraMath.computeLocalOffset(1.0, 0.68, 0.22, 2.6, 0.35, 0.15, -0.7);
        assertEquals(1.03, withFx.right(), 1e-6);
        assertEquals(0.37, withFx.up(), 1e-6);
        assertEquals(1.9, withFx.back(), 1e-6);
    }

    @Test
    void computesConvergenceAnglesWithSignConventionAndClampedDistance() {
        ConvergenceAngles rightUp = ShoulderCameraMath.computeConvergenceAngles(0.68, 0.22, 10.0);
        assertTrue(rightUp.yawDelta() < 0.0, "+right offset must produce negative yaw delta");
        assertTrue(rightUp.pitchDelta() > 0.0, "+up offset must produce positive pitch delta");
        assertEquals(-Math.toDegrees(Math.atan2(0.68, 10.0)), rightUp.yawDelta(), 1e-6);
        assertEquals(
                Math.toDegrees(Math.atan2(0.22, Math.hypot(10.0, 0.68))),
                rightUp.pitchDelta(),
                1e-6);

        ConvergenceAngles leftZero = ShoulderCameraMath.computeConvergenceAngles(-0.68, 0.0, 10.0);
        assertTrue(leftZero.yawDelta() > 0.0);
        assertEquals(0.0, leftZero.pitchDelta(), 1e-6);

        // Distance below 3.0 clamps to 3.0; distance above 32.0 clamps to 32.0.
        ConvergenceAngles tooClose = ShoulderCameraMath.computeConvergenceAngles(0.68, 0.22, 0.5);
        ConvergenceAngles atMin = ShoulderCameraMath.computeConvergenceAngles(0.68, 0.22, 3.0);
        assertEquals(atMin, tooClose);

        ConvergenceAngles tooFar = ShoulderCameraMath.computeConvergenceAngles(0.68, 0.22, 128.0);
        ConvergenceAngles atMax = ShoulderCameraMath.computeConvergenceAngles(0.68, 0.22, 32.0);
        assertEquals(atMax, tooFar);
    }

    @Test
    void smoothsConvergenceDistanceAndComputesDeterministicShake() {
        double d = 32.0;
        for (int i = 0; i < 60; i++) {
            d = ShoulderCameraMath.smoothConvergenceDistance(d, 1.0, 1.0 / 60.0);
        }
        assertTrue(d >= 3.0 && d <= 32.0);
        assertEquals(3.0, d, 0.05);
        assertEquals(32.0, ShoulderCameraMath.smoothConvergenceDistance(Double.NaN, 100.0, 0.016), 1e-6);

        assertEquals(LocalOffset.ZERO, ShoulderCameraMath.shakeOffset(0.0, 1.2));
        assertEquals(LocalOffset.ZERO, ShoulderCameraMath.shakeOffset(-0.5, 1.2));
        LocalOffset s1 = ShoulderCameraMath.shakeOffset(0.35, 0.5);
        LocalOffset s2 = ShoulderCameraMath.shakeOffset(0.35, 0.5);
        assertEquals(s1, s2);
        assertTrue(Math.abs(s1.right()) <= 0.35);
        assertTrue(Math.abs(s1.up()) <= 0.35);
    }
}
