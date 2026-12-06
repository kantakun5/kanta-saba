package dev.fugu.companion.client.pet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.pet.PetBackAccessoryAnimMath.PetMotionSample;
import org.junit.jupiter.api.Test;

class PetBackAccessoryAnimMathTest {

    @Test
    void aquaticSwimOrbitStrictlyStaysInsideTankBoundsAndBubblesAreValid() {
        for (int t = -200; t <= 2000; t++) {
            PetMotionSample s =
                    PetBackAccessoryAnimMath.sample(
                            PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK, t * 0.5f, 0.8f, false, false);
            assertFinite(s);
            assertTrue(
                    Math.abs(s.swimX()) <= PetBackAccessoryAnimMath.MAX_SWIM_X_PIXELS,
                    "swimX out of tank bounds: " + s.swimX());
            assertTrue(
                    Math.abs(s.swimY()) <= PetBackAccessoryAnimMath.MAX_SWIM_Y_PIXELS,
                    "swimY out of tank bounds: " + s.swimY());
            assertTrue(
                    Math.abs(s.swimZ()) <= PetBackAccessoryAnimMath.MAX_SWIM_Z_PIXELS,
                    "swimZ out of tank bounds: " + s.swimZ());
            assertEquals(4, s.bubbleProgress().length);
            for (float bp : s.bubbleProgress()) {
                assertTrue(Float.isFinite(bp) && bp >= 0.0f && bp < 1.0f, "invalid bubbleProgress: " + bp);
            }
        }

        PetMotionSample zero =
                PetBackAccessoryAnimMath.sample(
                        PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK, 0.0f, 0.0f, false, false);
        assertEquals(0.0f, zero.bubbleProgress()[0], 1e-5f);
        assertEquals(0.27f, zero.bubbleProgress()[1], 1e-5f);
        assertEquals(0.54f, zero.bubbleProgress()[2], 1e-5f);
        assertEquals(0.81f, zero.bubbleProgress()[3], 1e-5f);
    }

    @Test
    void blinkPulseOccursEveryNinetyTicksAndRecovers() {
        PetMotionSample openBefore =
                PetBackAccessoryAnimMath.sample(
                        PetBackAccessorySnapshot.STYLE_BONESY_CRATE, 10.0f, 0.0f, false, false);
        PetMotionSample closedMid =
                PetBackAccessoryAnimMath.sample(
                        PetBackAccessorySnapshot.STYLE_BONESY_CRATE, 43.5f, 0.0f, false, false);
        PetMotionSample openAfter =
                PetBackAccessoryAnimMath.sample(
                        PetBackAccessorySnapshot.STYLE_BONESY_CRATE, 60.0f, 0.0f, false, false);
        PetMotionSample closedNextCycle =
                PetBackAccessoryAnimMath.sample(
                        PetBackAccessorySnapshot.STYLE_BONESY_CRATE, 133.5f, 0.0f, false, false);

        assertEquals(1.0f, openBefore.blinkScaleY(), 1e-5f);
        assertEquals(0.15f, closedMid.blinkScaleY(), 1e-4f);
        assertEquals(1.0f, openAfter.blinkScaleY(), 1e-5f);
        assertEquals(0.15f, closedNextCycle.blinkScaleY(), 1e-4f);
    }

    @Test
    void walkSpeedBoostsTailWagAndReduceMotionDampsAmplitudes() {
        float maxIdleTail = 0.0f;
        float maxRunTail = 0.0f;
        float maxNormalHeadYaw = 0.0f;
        float maxReducedHeadYaw = 0.0f;
        float maxReducedEar = 0.0f;

        for (int i = 0; i < 400; i++) {
            float t = i * 0.25f;
            PetMotionSample idle =
                    PetBackAccessoryAnimMath.sample(
                            PetBackAccessorySnapshot.STYLE_BONESY_CRATE, t, 0.0f, false, false);
            PetMotionSample run =
                    PetBackAccessoryAnimMath.sample(
                            PetBackAccessorySnapshot.STYLE_BONESY_CRATE, t, 1.0f, false, false);
            PetMotionSample reduced =
                    PetBackAccessoryAnimMath.sample(
                            PetBackAccessorySnapshot.STYLE_BONESY_CRATE, t, 1.0f, false, true);

            maxIdleTail = Math.max(maxIdleTail, Math.abs(idle.tailWagRad()));
            maxRunTail = Math.max(maxRunTail, Math.abs(run.tailWagRad()));
            maxNormalHeadYaw = Math.max(maxNormalHeadYaw, Math.abs(run.headYawRad()));
            maxReducedHeadYaw = Math.max(maxReducedHeadYaw, Math.abs(reduced.headYawRad()));
            maxReducedEar = Math.max(maxReducedEar, Math.abs(reduced.earTwitchRad()));
        }

        assertTrue(maxRunTail > maxIdleTail + 0.15f, "walkSpeed should boost tail wag amplitude");
        assertTrue(maxReducedHeadYaw <= maxNormalHeadYaw * 0.19f, "reduceMotion should damp head yaw");
        assertEquals(0.0f, maxReducedEar, 1e-6f, "reduceMotion should disable rapid ear twitch jitter");
    }

    @Test
    void handlesNanInfiniteNegativeAndExtremeAgeTicksSafely() {
        float[] trickyTicks = {
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            -12345.67f,
            -0.0f,
            0.0f,
            1_000_000.0f,
            Float.MAX_VALUE
        };
        String[] styles = {
            PetBackAccessorySnapshot.STYLE_BONESY_CRATE,
            PetBackAccessorySnapshot.STYLE_WOVEN_BASKET,
            PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK,
            PetBackAccessorySnapshot.STYLE_PERCH_CAGE,
            PetBackAccessorySnapshot.STYLE_FAIRY_LANTERN,
            null
        };

        for (String style : styles) {
            for (float ticks : trickyTicks) {
                for (float speed : new float[] {Float.NaN, -1.0f, 0.0f, 5.0f}) {
                    PetMotionSample s =
                            PetBackAccessoryAnimMath.sample(style, ticks, speed, true, false);
                    assertFinite(s);
                    assertTrue(Math.abs(s.swimX()) <= PetBackAccessoryAnimMath.MAX_SWIM_X_PIXELS);
                    assertTrue(Math.abs(s.swimY()) <= PetBackAccessoryAnimMath.MAX_SWIM_Y_PIXELS);
                    assertTrue(Math.abs(s.swimZ()) <= PetBackAccessoryAnimMath.MAX_SWIM_Z_PIXELS);
                    assertTrue(s.blinkScaleY() >= 0.14f && s.blinkScaleY() <= 1.0f);
                    for (float bp : s.bubbleProgress()) {
                        assertTrue(Float.isFinite(bp) && bp >= 0.0f && bp < 1.0f);
                    }
                }
            }
        }
    }

    private static void assertFinite(PetMotionSample s) {
        assertTrue(Float.isFinite(s.headYawRad()));
        assertTrue(Float.isFinite(s.headPitchRad()));
        assertTrue(Float.isFinite(s.earTwitchRad()));
        assertTrue(Float.isFinite(s.tailWagRad()));
        assertTrue(Float.isFinite(s.blinkScaleY()));
        assertTrue(Float.isFinite(s.swimX()));
        assertTrue(Float.isFinite(s.swimY()));
        assertTrue(Float.isFinite(s.swimZ()));
        assertTrue(Float.isFinite(s.swimYawRad()));
        assertTrue(Float.isFinite(s.finFlutterRad()));
        assertTrue(Float.isFinite(s.kelpSwayRad()));
        assertTrue(Float.isFinite(s.hoverY()));
        assertTrue(Float.isFinite(s.strapBounceY()));
    }
}
