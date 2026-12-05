package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimeline.BoneKeyframe;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Easing;
import dev.fugu.companion.client.combat.motion.MotionTimeline.ParticleEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.TrailEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.MotionTimelineJson;
import dev.fugu.companion.client.combat.motion.PixelVfxMath;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ParticleSprite;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.TrailQuad;
import dev.fugu.companion.client.combat.motion.RigPoseMapper;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.FirstPersonDelta;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.ModelPartDelta;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class RigPoseAndPixelVfxTest {
    @Test
    void convertsSo3ModelPartDeltasAndClampsRootWorldOffset() {
        BonePose pose = new BonePose(new Vec3f(0.25f, 0.5f, -0.125f), new Vec3f(30f, -45f, 90f));
        ModelPartDelta full = RigPoseMapper.toModelPartDelta(pose, 1.0f);
        assertEquals(4.0f, full.dx(), 1e-5f);
        assertEquals(-8.0f, full.dy(), 1e-5f);
        assertEquals(2.0f, full.dz(), 1e-5f);
        assertEquals((float) Math.toRadians(30.0), full.rxRad(), 1e-5f);
        assertEquals((float) Math.toRadians(45.0), full.ryRad(), 1e-5f);
        assertEquals((float) -Math.toRadians(90.0), full.rzRad(), 1e-5f);

        ModelPartDelta half = RigPoseMapper.toModelPartDelta(pose, 0.5f);
        assertEquals(2.0f, half.dx(), 1e-5f);
        assertEquals(-4.0f, half.dy(), 1e-5f);
        assertEquals(1.0f, half.dz(), 1e-5f);
        assertEquals(ModelPartDelta.ZERO, RigPoseMapper.toModelPartDelta(pose, 0.0f));

        // Yaw = 90 deg: forward = (-1, 0, 0), left = (0, 0, 1)
        BonePose lunge = new BonePose(new Vec3f(0.2f, 0.3f, 0.5f), Vec3f.ZERO);
        Vec3f worldYaw90 = RigPoseMapper.toRootWorldOffset(lunge, 90f, 1.0f);
        assertEquals(-0.5f, worldYaw90.x(), 1e-4f);
        assertEquals(0.3f, worldYaw90.y(), 1e-4f);
        assertEquals(0.2f, worldYaw90.z(), 1e-4f);

        // Clamps extreme offsets to [-0.8, 0.8]
        BonePose extreme = new BonePose(new Vec3f(5.0f, -3.0f, 4.0f), Vec3f.ZERO);
        Vec3f clamped = RigPoseMapper.toRootWorldOffset(extreme, 0f, 1.0f);
        assertEquals(0.8f, clamped.x(), 1e-5f);
        assertEquals(-0.8f, clamped.y(), 1e-5f);
        assertEquals(0.8f, clamped.z(), 1e-5f);
    }

    @Test
    void computesFirstPersonDeltaForMainAndOffHandAndRespectsReduceMotion() {
        EvaluatedFrame frame =
                new EvaluatedFrame(
                        5.0,
                        Map.of(
                                "rightArm",
                                new BonePose(new Vec3f(-0.1f, 0.2f, 0.3f), new Vec3f(-40f, 20f, -10f)),
                                "leftArm",
                                new BonePose(new Vec3f(0.15f, 0.05f, -0.1f), new Vec3f(20f, -30f, 15f)),
                                "weapon",
                                new BonePose(new Vec3f(0.0f, 0.1f, 0.05f), new Vec3f(10f, -5f, -15f))),
                        List.of(),
                        List.of(),
                        List.of(),
                        MotionTimelineEvaluator.CameraSample.ZERO,
                        false,
                        List.of());

        FirstPersonDelta mainNormal = RigPoseMapper.toFirstPersonDelta(frame, 1.0f, true, false);
        FirstPersonDelta mainReduced = RigPoseMapper.toFirstPersonDelta(frame, 1.0f, true, true);
        FirstPersonDelta offNormal = RigPoseMapper.toFirstPersonDelta(frame, 1.0f, false, false);

        assertEquals(mainNormal.tx() * 0.6f, mainReduced.tx(), 1e-5f);
        assertEquals(mainNormal.ty() * 0.6f, mainReduced.ty(), 1e-5f);
        assertEquals(mainNormal.tz() * 0.6f, mainReduced.tz(), 1e-5f);
        assertEquals(mainNormal.rxDeg() * 0.6f, mainReduced.rxDeg(), 1e-5f);
        assertEquals(mainNormal.ryDeg() * 0.6f, mainReduced.ryDeg(), 1e-5f);
        assertEquals(mainNormal.rzDeg() * 0.6f, mainReduced.rzDeg(), 1e-5f);
        assertFalse(mainNormal.equals(offNormal));
        assertEquals(FirstPersonDelta.ZERO, RigPoseMapper.toFirstPersonDelta(frame, 0.0f, true, false));
    }

    @Test
    void offHandIgnoresMainWeaponBoneAndUsesSoftLeftArmScale() {
        BonePose largeWeapon =
                new BonePose(new Vec3f(0.4f, 0.5f, -0.3f), new Vec3f(90f, -60f, 45f));
        EvaluatedFrame weaponOnly =
                new EvaluatedFrame(
                        5.0,
                        Map.of("weapon", largeWeapon),
                        List.of(),
                        List.of(),
                        List.of(),
                        MotionTimelineEvaluator.CameraSample.ZERO,
                        false,
                        List.of());
        assertEquals(
                FirstPersonDelta.ZERO,
                RigPoseMapper.toFirstPersonDelta(weaponOnly, 1.0f, false, false));

        BonePose leftArmPose = new BonePose(new Vec3f(0.2f, 0.1f, -0.1f), new Vec3f(20f, -10f, 8f));
        EvaluatedFrame withWeapon =
                new EvaluatedFrame(
                        5.0,
                        Map.of("leftArm", leftArmPose, "weapon", largeWeapon),
                        List.of(),
                        List.of(),
                        List.of(),
                        MotionTimelineEvaluator.CameraSample.ZERO,
                        false,
                        List.of());
        EvaluatedFrame withoutWeapon =
                new EvaluatedFrame(
                        5.0,
                        Map.of("leftArm", leftArmPose),
                        List.of(),
                        List.of(),
                        List.of(),
                        MotionTimelineEvaluator.CameraSample.ZERO,
                        false,
                        List.of());
        FirstPersonDelta offWithWeapon = RigPoseMapper.toFirstPersonDelta(withWeapon, 1.0f, false, false);
        FirstPersonDelta offWithoutWeapon =
                RigPoseMapper.toFirstPersonDelta(withoutWeapon, 1.0f, false, false);
        assertEquals(offWithoutWeapon, offWithWeapon);
        assertEquals(-0.2f * 0.35f, offWithWeapon.tx(), 1e-5f);
        assertEquals(20f * 0.35f, offWithWeapon.rxDeg(), 1e-5f);
    }

    @Test
    void transformsLocalToWorldAndParsesHexRgbStrictly() {
        Vec3f atZeroYaw = PixelVfxMath.localToWorld(10f, 64f, -5f, 0f, 1f, 2f, 3f);
        assertEquals(11f, atZeroYaw.x(), 1e-5f);
        assertEquals(66f, atZeroYaw.y(), 1e-5f);
        assertEquals(-2f, atZeroYaw.z(), 1e-5f);

        // Yaw = 90 -> forward=(-1,0,0), left=(0,0,1)
        Vec3f atYaw90 = PixelVfxMath.localToWorld(10f, 64f, -5f, 90f, 1f, 2f, 3f);
        assertEquals(7f, atYaw90.x(), 1e-4f);
        assertEquals(66f, atYaw90.y(), 1e-4f);
        assertEquals(-4f, atYaw90.z(), 1e-4f);

        assertEquals(0x38BDF8, PixelVfxMath.parseHexRgb("#38BDF8", 0xFFFFFF));
        assertEquals(0xE0F7FF, PixelVfxMath.parseHexRgb("e0f7ff", 0xFFFFFF));
        assertEquals(0x123456, PixelVfxMath.parseHexRgb("#ZZZZZZ", 0x123456));
        assertEquals(0x123456, PixelVfxMath.parseHexRgb("#12345", 0x123456));
        assertEquals(0x123456, PixelVfxMath.parseHexRgb(null, 0x123456));
    }

    @Test
    void buildsDualLayerTrailQuadsAndDeterministicParticlesForAllFiveKinds() throws Exception {
        try (InputStream in =
                RigPoseAndPixelVfxTest.class.getResourceAsStream(
                        "/fugu-companion/motions/hunter_basic_1.json")) {
            MotionTimeline basic1 =
                    MotionTimelineJson.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            List<TrailQuad> quads =
                    PixelVfxMath.buildTrailQuads(basic1, 12.0, 100f, 70f, -20f, 45f, false);
            List<TrailQuad> reducedQuads =
                    PixelVfxMath.buildTrailQuads(basic1, 12.0, 100f, 70f, -20f, 45f, true);

            assertFalse(quads.isEmpty());
            assertTrue(quads.stream().anyMatch(q -> !q.additive() && q.argb() == 0xEE06B6D4));
            assertTrue(quads.stream().anyMatch(q -> q.additive() && q.argb() == ((195 << 24) | 0x67E8F9)));
            assertTrue(reducedQuads.size() < quads.size());
            for (TrailQuad q : quads) {
                assertTrue(Math.abs(q.v0().x() - 100f) < 3.0f);
                assertTrue(Math.abs(q.v0().y() - 71.25f) < 2.0f);
                assertTrue(Math.abs(q.v0().z() - (-20f)) < 3.0f);
            }
        }

        MotionTimeline allKinds =
                new MotionTimeline(
                        1,
                        "vfx_all_kinds",
                        "VFX",
                        "hunter",
                        60,
                        30,
                        "DIAMOND_SWORD",
                        List.of(0, 15),
                        Map.of(
                                "body",
                                List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))),
                        List.of(
                                new TrailEvent(
                                        "t1", 0, 20, 0.4f, "#38BDF8", "#E0F7FF", 8, "weapon", 120f)),
                        List.of(
                                new ParticleEvent(
                                        "p_spark", 0, 20, "pixel_spark", "weapon", Vec3f.ZERO, 20, 2.0f, 0.1f, "#38BDF8", 0.2f),
                                new ParticleEvent(
                                        "p_slash", 0, 20, "pixel_slash", "body", Vec3f.ZERO, 10, 1.5f, 0.12f, "#67E8F9", 0.0f),
                                new ParticleEvent(
                                        "p_ring", 0, 20, "pixel_ring", "head", Vec3f.ZERO, 8, 1.8f, 0.11f, "#FFD166", 0.0f),
                                new ParticleEvent(
                                        "p_cross", 0, 20, "pixel_cross", "target", Vec3f.ZERO, 8, 2.2f, 0.13f, "#FFF3B0", 0.1f),
                                new ParticleEvent(
                                        "p_charge", 0, 20, "pixel_charge", "origin", Vec3f.ZERO, 80, 1.4f, 0.14f, "#FFB830", 0.0f)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());

        List<ParticleSprite> normalA =
                PixelVfxMath.buildParticles(allKinds, 10.0, 5f, 64f, 10f, 180f, false);
        List<ParticleSprite> normalB =
                PixelVfxMath.buildParticles(allKinds, 10.0, 5f, 64f, 10f, 180f, false);
        assertEquals(normalA, normalB);
        assertEquals(20 + 10 + 8 + 8 + 80, normalA.size());
        assertTrue(normalA.stream().allMatch(p -> p.size() >= 0.09f));

        List<ParticleSprite> reduced =
                PixelVfxMath.buildParticles(allKinds, 10.0, 5f, 64f, 10f, 180f, true);
        // Halves each emitter and caps at 24: 10 + 5 + 4 + 4 + 24 = 47
        assertEquals(10 + 5 + 4 + 4 + 24, reduced.size());
    }

    @Test
    void buildsDeterministicPixelBurstAndEnforcesReduceMotionCap() {
        MotionTimeline burstClip =
                new MotionTimeline(
                        1,
                        "vfx_pixel_burst",
                        "Pixel Burst",
                        "mage",
                        60,
                        30,
                        "STAFF",
                        List.of(0, 15),
                        Map.of(
                                "body",
                                List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))),
                        List.of(),
                        List.of(
                                new ParticleEvent(
                                        "burst_large", 0, 30, "pixel_burst", "origin", Vec3f.ZERO, 80, 3.0f, 0.16f, "#38BDF8", 0.25f),
                                new ParticleEvent(
                                        "burst_small", 0, 30, "pixel_burst", "body", Vec3f.ZERO, 20, 2.0f, 0.12f, "#FFF3B0", 0.0f)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());

        List<ParticleSprite> atStart =
                PixelVfxMath.buildParticles(burstClip, 0.0, 10f, 64f, -5f, 0f, false);
        List<ParticleSprite> burstA =
                PixelVfxMath.buildParticles(burstClip, 15.0, 10f, 64f, -5f, 0f, false);
        List<ParticleSprite> burstB =
                PixelVfxMath.buildParticles(burstClip, 15.0, 10f, 64f, -5f, 0f, false);

        assertEquals(burstA, burstB);
        assertEquals(80 + 20, burstA.size());
        assertEquals(80 + 20, atStart.size());
        for (int i = 0; i < 80; i++) {
            ParticleSprite s0 = atStart.get(i);
            ParticleSprite s15 = burstA.get(i);
            assertEquals(10f, s0.worldPos().x(), 1e-4f);
            assertEquals(65f, s0.worldPos().y(), 1e-4f);
            assertEquals(-5f, s0.worldPos().z(), 1e-4f);
            double dx = s15.worldPos().x() - s0.worldPos().x();
            double dy = s15.worldPos().y() - s0.worldPos().y();
            double dz = s15.worldPos().z() - s0.worldPos().z();
            assertTrue(Double.isFinite(dx) && Double.isFinite(dy) && Double.isFinite(dz));
            assertTrue(Math.sqrt(dx * dx + dy * dy + dz * dz) > 0.2);
            assertTrue(s15.size() >= 0.09f);
        }

        List<ParticleSprite> reduced =
                PixelVfxMath.buildParticles(burstClip, 15.0, 10f, 64f, -5f, 0f, true);
        // 80 -> capped at REDUCE_MOTION_PARTICLE_CAP (24), 20 -> halved to 10
        assertEquals(PixelVfxMath.REDUCE_MOTION_PARTICLE_CAP + 10, reduced.size());
    }
}
