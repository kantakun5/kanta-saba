package dev.fugu.companion.client.combat.motion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.motion.MotionTimeline.HitboxEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.MeshQuad;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class GroundTelegraphMathTest {
    private static final MotionTimelineLibrary LIBRARY = new MotionTimelineLibrary();

    @Test
    void emitsBoundedGroundTelegraphsDuringWindupActiveAndFadeAcrossAllJobs() {
        String[] clips = {
            "warrior_cleave",
            "assassin_cull",
            "hunter_rain",
            "mage_frost_nova",
            "priest_smite",
            "necromancer_curse"
        };
        for (String id : clips) {
            MotionTimeline clip = LIBRARY.get(id).orElseThrow();
            HitboxEvent hb = clip.hitboxes().get(0);
            double activeFrame = hb.startFrame() + 0.5;
            float actorY = 64.0f;

            List<MeshQuad> full =
                    GroundTelegraphMath.buildGroundTelegraphs(
                            clip, activeFrame, 5f, actorY, -3f, 35f, List.of(), VfxDensity.FULL, false);
            assertFalse(full.isEmpty(), id + " should emit ground telegraph");
            assertTrue(full.size() <= GroundTelegraphMath.MAX_QUADS_PER_ACTOR);
            assertGroundYAndFinite(full, actorY + GroundTelegraphMath.GROUND_Y_OFFSET);

            // LOW density suppresses telegraphs
            assertTrue(
                    GroundTelegraphMath.buildGroundTelegraphs(
                                    clip, activeFrame, 5f, actorY, -3f, 35f, List.of(), VfxDensity.LOW, false)
                            .isEmpty());

            // CLEAN scales alpha cleanly below FULL
            List<MeshQuad> clean =
                    GroundTelegraphMath.buildGroundTelegraphs(
                            clip, activeFrame, 5f, actorY, -3f, 35f, List.of(), VfxDensity.CLEAN, false);
            assertEquals(full.size(), clean.size());
            int fullA = (full.get(0).argb() >>> 24) & 0xFF;
            int cleanA = (clean.get(0).argb() >>> 24) & 0xFF;
            assertTrue(cleanA <= fullA);

            // reduceMotion never exceeds normal quad count (and halves circle/fan segment count)
            List<MeshQuad> reduced =
                    GroundTelegraphMath.buildGroundTelegraphs(
                            clip, activeFrame, 5f, actorY, -3f, 35f, List.of(), VfxDensity.FULL, true);
            assertFalse(reduced.isEmpty());
            assertTrue(reduced.size() <= full.size());
            if ("mage_frost_nova".equals(id) || "warrior_cleave".equals(id)) {
                assertTrue(reduced.size() < full.size(), id + " reduceMotion should reduce arc/circle quads");
            }
        }
    }

    @Test
    void respectsLeadWindowFadeWindowAndMobilityOnlyClips() {
        MotionTimeline dodge = LIBRARY.get("warrior_dodge").orElseThrow();
        if (dodge.hitboxes().isEmpty()) {
            assertTrue(
                    GroundTelegraphMath.buildGroundTelegraphs(
                                    dodge, 4.0, 0f, 64f, 0f, 0f, List.of(), VfxDensity.FULL, false)
                            .isEmpty());
        }

        MotionTimeline synthetic =
                new MotionTimeline(
                        1,
                        "warrior_test_tele",
                        "Test",
                        "warrior",
                        60,
                        40,
                        "axe",
                        List.of(15),
                        Map.of(),
                        List.of(),
                        List.of(),
                        List.of(
                                new HitboxEvent("hb1", 15, 20, "cone", new Vec3f(0f, 0.5f, 1.5f), new Vec3f(4.2f, 1.5f, 1.8f), 4),
                                new HitboxEvent("hb2", 26, 32, "box", new Vec3f(0f, 0.5f, 2.5f), new Vec3f(1.2f, 1.5f, 4.0f), 4)),
                        List.of(),
                        List.of(),
                        List.of());

        // Too early before 8-frame lead
        assertTrue(
                GroundTelegraphMath.buildGroundTelegraphs(
                                synthetic, 5.0, 0f, 64f, 0f, 0f, List.of(), VfxDensity.FULL, false)
                        .isEmpty());
        // Windup lead active
        assertFalse(
                GroundTelegraphMath.buildGroundTelegraphs(
                                synthetic, 10.0, 0f, 64f, 0f, 0f, List.of(), VfxDensity.FULL, false)
                        .isEmpty());
        // Fade trail active (FADE_TRAIL_FRAMES = 14.0 -> active up to 32 + 14 = 46)
        assertFalse(
                GroundTelegraphMath.buildGroundTelegraphs(
                                synthetic, 38.0, 0f, 64f, 0f, 0f, List.of(), VfxDensity.FULL, false)
                        .isEmpty());
        // Expired past 14-frame fade trail
        assertTrue(
                GroundTelegraphMath.buildGroundTelegraphs(
                                synthetic, 47.0, 0f, 64f, 0f, 0f, List.of(), VfxDensity.FULL, false)
                        .isEmpty());
    }

    @Test
    void clampsRadiusAndFarTargetCoordinates() {
        MotionTimeline synthetic =
                new MotionTimeline(
                        1,
                        "mage_test_clamp",
                        "Test",
                        "mage",
                        60,
                        30,
                        "staff",
                        List.of(5),
                        Map.of(),
                        List.of(),
                        List.of(),
                        List.of(new HitboxEvent("hb_clamp", 5, 15, "sphere", new Vec3f(0f, 0f, 3.0f), new Vec3f(50.0f, 2.0f, 50.0f), 0)),
                        List.of(),
                        List.of(),
                        List.of());
        List<MeshQuad> quads =
                GroundTelegraphMath.buildGroundTelegraphs(
                        synthetic,
                        8.0,
                        0f,
                        64f,
                        0f,
                        0f,
                        List.of(new Vec3f(1000f, 64f, 0f)),
                        VfxDensity.FULL,
                        false);
        assertFalse(quads.isEmpty());
        assertGroundYAndFinite(quads, 64.0f + GroundTelegraphMath.GROUND_Y_OFFSET);
        for (MeshQuad q : quads) {
            assertTrue(q.v0().x() <= PixelVfxMath.MAX_TARGET_DISTANCE + GroundTelegraphMath.MAX_RADIUS_METERS + 0.1f);
        }
    }

    @Test
    void warriorCleaveForwardBoxEmitsWideFanAndTargetImpactRing() {
        MotionTimeline cleaveBox =
                new MotionTimeline(
                        1,
                        "warrior_cleave_box_test",
                        "Test",
                        "warrior",
                        60,
                        44,
                        "axe",
                        List.of(14),
                        Map.of(),
                        List.of(),
                        List.of(),
                        List.of(
                                new HitboxEvent(
                                        "hb_cleave",
                                        14,
                                        26,
                                        "box",
                                        new Vec3f(0f, 1.05f, 2.2f),
                                        new Vec3f(3.4f, 1.8f, 3.0f),
                                        4)),
                        List.of(),
                        List.of(),
                        List.of());
        float actorY = 150.0f;
        List<MeshQuad> fanOnly =
                GroundTelegraphMath.buildGroundTelegraphs(
                        cleaveBox, 18.0, 0f, actorY, 0f, 0f, List.of(), VfxDensity.FULL, false);
        assertFalse(fanOnly.isEmpty());
        assertTrue(fanOnly.size() <= GroundTelegraphMath.MAX_QUADS_PER_ACTOR);
        assertGroundYAndFinite(fanOnly, actorY + GroundTelegraphMath.GROUND_Y_OFFSET);

        double maxDistFromCaster = 0.0;
        for (MeshQuad q : fanOnly) {
            maxDistFromCaster = Math.max(maxDistFromCaster, Math.hypot(q.v0().x(), q.v0().z()));
            maxDistFromCaster = Math.max(maxDistFromCaster, Math.hypot(q.v1().x(), q.v1().z()));
            maxDistFromCaster = Math.max(maxDistFromCaster, Math.hypot(q.v2().x(), q.v2().z()));
            maxDistFromCaster = Math.max(maxDistFromCaster, Math.hypot(q.v3().x(), q.v3().z()));
        }
        assertTrue(
                maxDistFromCaster >= 3.4,
                "Expected wide forward fan reach >= 3.4m, got " + maxDistFromCaster);

        List<MeshQuad> withTarget =
                GroundTelegraphMath.buildGroundTelegraphs(
                        cleaveBox,
                        18.0,
                        0f,
                        actorY,
                        0f,
                        0f,
                        List.of(new Vec3f(0f, actorY, 3.2f)),
                        VfxDensity.FULL,
                        false);
        assertTrue(withTarget.size() > fanOnly.size(), "Expected compact target ring added to fan");
        assertTrue(withTarget.size() <= GroundTelegraphMath.MAX_QUADS_PER_ACTOR);
        assertGroundYAndFinite(withTarget, actorY + GroundTelegraphMath.GROUND_Y_OFFSET);

        List<MeshQuad> reduced =
                GroundTelegraphMath.buildGroundTelegraphs(
                        cleaveBox,
                        18.0,
                        0f,
                        actorY,
                        0f,
                        0f,
                        List.of(new Vec3f(0f, actorY, 3.2f)),
                        VfxDensity.FULL,
                        true);
        assertTrue(reduced.size() <= GroundTelegraphMath.MAX_QUADS_PER_ACTOR / 2);
        assertTrue(reduced.size() < withTarget.size());
        assertGroundYAndFinite(reduced, actorY + GroundTelegraphMath.GROUND_Y_OFFSET);
    }

    private static void assertGroundYAndFinite(List<MeshQuad> quads, float expectedY) {
        for (MeshQuad q : quads) {
            assertFiniteVec(q.v0(), expectedY);
            assertFiniteVec(q.v1(), expectedY);
            assertFiniteVec(q.v2(), expectedY);
            assertFiniteVec(q.v3(), expectedY);
            float e1x = q.v1().x() - q.v0().x();
            float e1y = q.v1().y() - q.v0().y();
            float e1z = q.v1().z() - q.v0().z();
            float e2x = q.v2().x() - q.v0().x();
            float e2y = q.v2().y() - q.v0().y();
            float e2z = q.v2().z() - q.v0().z();
            float nx = e1y * e2z - e1z * e2y;
            float ny = e1z * e2x - e1x * e2z;
            float nz = e1x * e2y - e1y * e2x;
            float lenSq = nx * nx + ny * ny + nz * nz;
            assertTrue(ny >= 0.0f, "Ground telegraph quad normal ny must be >= 0, got " + ny);
            if (lenSq > 1.0e-10f) {
                assertTrue(ny > 0.0f, "Non-degenerate ground telegraph quad normal must face +Y, got " + ny);
            }
        }
    }

    private static void assertFiniteVec(Vec3f v, float expectedY) {
        assertTrue(Float.isFinite(v.x()) && Float.isFinite(v.y()) && Float.isFinite(v.z()));
        assertTrue(
                v.y() >= expectedY - 0.005f && v.y() <= expectedY + 0.02f,
                "Ground Y out of [" + (expectedY - 0.005f) + ", " + (expectedY + 0.02f) + "]: " + v.y());
    }
}
