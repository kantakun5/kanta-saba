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

        // Clamps extreme offsets to [-MAX_ROOT_WORLD_OFFSET, MAX_ROOT_WORLD_OFFSET] ([-3.2, 3.2] in V2)
        BonePose extreme = new BonePose(new Vec3f(5.0f, -4.5f, 4.0f), Vec3f.ZERO);
        Vec3f clamped = RigPoseMapper.toRootWorldOffset(extreme, 0f, 1.0f);
        assertEquals(RigPoseMapper.MAX_ROOT_WORLD_OFFSET, clamped.x(), 1e-5f);
        assertEquals(-RigPoseMapper.MAX_ROOT_WORLD_OFFSET, clamped.y(), 1e-5f);
        assertEquals(RigPoseMapper.MAX_ROOT_WORLD_OFFSET, clamped.z(), 1e-5f);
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

    @Test
    void supportsWeaponSweptRibbonTiltedCrescentRingThrustAndCap() {
        Map<String, List<BoneKeyframe>> swingBones = Map.of(
                "body",
                List.of(
                        new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(0, -20, 0), Easing.LINEAR),
                        new BoneKeyframe(12, new Vec3f(0, 0, 0.2f), new Vec3f(0, 30, 0), Easing.LINEAR)),
                "rightArm",
                List.of(
                        new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(30, -30, 20), Easing.LINEAR),
                        new BoneKeyframe(12, Vec3f.ZERO, new Vec3f(-100, 40, -30), Easing.LINEAR)),
                "leftArm",
                List.of(
                        new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(-20, 20, -15), Easing.LINEAR),
                        new BoneKeyframe(12, Vec3f.ZERO, new Vec3f(45, -35, 25), Easing.LINEAR)),
                "weapon",
                List.of(
                        new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(10, 0, 10), Easing.LINEAR),
                        new BoneKeyframe(12, Vec3f.ZERO, new Vec3f(50, -15, -20), Easing.LINEAR)));

        // 1. Weapon and leftArm swept ribbons
        MotionTimeline ribbonClip = new MotionTimeline(
                1, "vfx_ribbon", "Ribbon", "hunter", 60, 20, "SWORD", List.of(0, 12),
                swingBones,
                List.of(
                        new TrailEvent("r_main", 0, 16, 0.5f, "#06B6D4", "#67E8F9", 8, "weapon", 120f, Float.NaN, 0f, "ribbon", 1.0f),
                        new TrailEvent("r_off", 0, 16, 0.45f, "#F472B6", "#FBCFE8", 8, "leftArm", 120f, Float.NaN, 0f, "ribbon", 1.0f)),
                List.of(), List.of(), List.of(), List.of(), List.of());
        List<TrailQuad> ribbonQuads = PixelVfxMath.buildTrailQuads(ribbonClip, 10.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> ribbonReduced = PixelVfxMath.buildTrailQuads(ribbonClip, 10.0, 0f, 64f, 0f, 0f, true);
        assertFalse(ribbonQuads.isEmpty());
        assertTrue(ribbonQuads.stream().anyMatch(q -> !q.additive()));
        assertTrue(ribbonQuads.stream().anyMatch(TrailQuad::additive));
        assertTrue(ribbonReduced.size() < ribbonQuads.size());

        // Degenerate stationary ribbon skips all segments
        MotionTimeline staticRibbon = new MotionTimeline(
                1, "vfx_static_ribbon", "Static", "hunter", 60, 20, "SWORD", List.of(0),
                Map.of("body", List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))),
                List.of(new TrailEvent("r_static", 0, 16, 0.5f, "#06B6D4", "#67E8F9", 8, "weapon", 120f, Float.NaN, 0f, "ribbon", 1.0f)),
                List.of(), List.of(), List.of(), List.of(), List.of());
        assertTrue(PixelVfxMath.buildTrailQuads(staticRibbon, 10.0, 0f, 64f, 0f, 0f, false).isEmpty());

        // 2. Tilted crescent + scaled radius (> 1.95 legacy max)
        MotionTimeline tiltedCrescent = new MotionTimeline(
                1, "vfx_tilted", "Tilted", "hunter", 60, 20, "SWORD", List.of(0),
                Map.of("body", List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))),
                List.of(new TrailEvent("c_vert", 0, 16, 0.6f, "#38BDF8", "#E0F7FF", 8, "body", 160f, 80f, 15f, "crescent", 1.5f)),
                List.of(), List.of(), List.of(), List.of(), List.of());
        List<TrailQuad> tiltedQuads = PixelVfxMath.buildTrailQuads(tiltedCrescent, 10.0, 0f, 64f, 0f, 0f, false);
        assertEquals(48, tiltedQuads.size());
        double minY = tiltedQuads.stream().mapToDouble(q -> q.v0().y()).min().orElseThrow();
        double maxY = tiltedQuads.stream().mapToDouble(q -> q.v0().y()).max().orElseThrow();
        assertTrue(maxY - minY > 2.0, "Vertical tilted crescent should span vertically, got " + (maxY - minY));

        // 3. Ring style
        MotionTimeline ringClip = new MotionTimeline(
                1, "vfx_ring", "Ring", "mage", 60, 20, "STAFF", List.of(0),
                Map.of("body", List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))),
                List.of(new TrailEvent("ring1", 0, 16, 0.5f, "#A855F7", "#F3E8FF", 8, "body", 360f, 10f, 0f, "ring", 1.3f)),
                List.of(), List.of(), List.of(), List.of(), List.of());
        List<TrailQuad> ringQuads = PixelVfxMath.buildTrailQuads(ringClip, 12.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> ringReduced = PixelVfxMath.buildTrailQuads(ringClip, 12.0, 0f, 64f, 0f, 0f, true);
        assertEquals(48, ringQuads.size());
        assertEquals(24, ringReduced.size());
        assertTrue(ringQuads.stream().anyMatch(q -> q.v0().z() > 1.5f));
        assertTrue(ringQuads.stream().anyMatch(q -> q.v0().z() < -1.5f));

        // 4. Thrust style (extends along +Z at yaw=0)
        MotionTimeline thrustClip = new MotionTimeline(
                1, "vfx_thrust", "Thrust", "hunter", 60, 20, "SPEAR", List.of(0),
                Map.of("body", List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))),
                List.of(new TrailEvent("th1", 0, 16, 0.4f, "#FB7185", "#FFE4E6", 8, "body", 0f, 45f, 0f, "thrust", 1.2f)),
                List.of(), List.of(), List.of(), List.of(), List.of());
        List<TrailQuad> thrustQuads = PixelVfxMath.buildTrailQuads(thrustClip, 12.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> thrustReduced = PixelVfxMath.buildTrailQuads(thrustClip, 12.0, 0f, 64f, 0f, 0f, true);
        assertFalse(thrustQuads.isEmpty());
        assertTrue(thrustReduced.size() < thrustQuads.size());
        double maxZ = thrustQuads.stream().mapToDouble(q -> Math.max(q.v0().z(), q.v1().z())).max().orElseThrow();
        assertTrue(maxZ > 2.5, "Thrust lance should extend along +Z, maxZ=" + maxZ);

        // 5. MAX_TRAIL_QUADS_PER_ACTOR cap
        List<TrailEvent> manyTrails = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            manyTrails.add(new TrailEvent("m_" + i, 0, 20, 0.5f, "#38BDF8", "#E0F7FF", 8, "body", 140f, 0f, 0f, "crescent", 1.0f));
        }
        MotionTimeline cappedClip = new MotionTimeline(
                1, "vfx_capped", "Capped", "hunter", 60, 20, "SWORD", List.of(0),
                Map.of("body", List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))),
                manyTrails, List.of(), List.of(), List.of(), List.of(), List.of());
        List<TrailQuad> capped = PixelVfxMath.buildTrailQuads(cappedClip, 10.0, 0f, 64f, 0f, 0f, false);
        assertEquals(PixelVfxMath.MAX_TRAIL_QUADS_PER_ACTOR, capped.size());
    }

    @Test
    void buildsFourNewParticleKindsAndLeftArmFeetAnchors() {
        MotionTimeline v2Particles = new MotionTimeline(
                1, "vfx_particles_v2", "V2 Particles", "mage", 60, 30, "STAFF", List.of(0, 15),
                Map.of(
                        "body", List.of(new BoneKeyframe(0, new Vec3f(0, 0.1f, 0), Vec3f.ZERO, Easing.LINEAR)),
                        "leftArm", List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))),
                List.of(),
                List.of(
                        new ParticleEvent("p_sw", 0, 30, "pixel_shockwave", "feet", Vec3f.ZERO, 16, 3.0f, 0.14f, "#38BDF8", 0.0f),
                        new ParticleEvent("p_pil_up", 0, 30, "pixel_pillar", "feet", Vec3f.ZERO, 12, 2.5f, 0.12f, "#FACC15", 0.2f),
                        new ParticleEvent("p_pil_dn", 0, 30, "pixel_pillar", "feet", Vec3f.ZERO, 12, 2.5f, 0.12f, "#F472B6", -0.2f),
                        new ParticleEvent("p_vor", 0, 30, "pixel_vortex", "leftArm", Vec3f.ZERO, 60, 2.0f, 0.14f, "#A855F7", 0.0f),
                        new ParticleEvent("p_dust", 0, 30, "pixel_trail_dust", "feet", Vec3f.ZERO, 10, 2.2f, 0.15f, "#E2E8F0", 0.1f)),
                List.of(), List.of(), List.of(), List.of());

        List<ParticleSprite> atStart = PixelVfxMath.buildParticles(v2Particles, 0.0, 10f, 64f, -5f, 0f, false);
        List<ParticleSprite> atMidA = PixelVfxMath.buildParticles(v2Particles, 12.0, 10f, 64f, -5f, 0f, false);
        List<ParticleSprite> atMidB = PixelVfxMath.buildParticles(v2Particles, 12.0, 10f, 64f, -5f, 0f, false);
        assertEquals(atMidA, atMidB);
        assertEquals(16 + 12 + 12 + 60 + 10, atMidA.size());
        for (ParticleSprite s : atMidA) {
            assertTrue(Float.isFinite(s.worldPos().x()));
            assertTrue(Float.isFinite(s.worldPos().y()));
            assertTrue(Float.isFinite(s.worldPos().z()));
            assertTrue(s.size() >= 0.09f);
        }

        // Shockwave expands horizontally from feet anchor (y ~ 64.1)
        double rStart = Math.hypot(atStart.get(0).worldPos().x() - 10f, atStart.get(0).worldPos().z() + 5f);
        double rMid = Math.hypot(atMidA.get(0).worldPos().x() - 10f, atMidA.get(0).worldPos().z() + 5f);
        assertEquals(0.30, rStart, 0.02);
        assertTrue(rMid > rStart + 0.3);
        assertTrue(Math.abs(atStart.get(0).worldPos().y() - 64.10f) < 0.15f);

        // Vortex anchored at leftArm (+0.375, 0.75+0.1+0.68-0.58=0.95, 0.08) + spiral radius
        int vortexOffset = 16 + 12 + 12;
        ParticleSprite v0 = atStart.get(vortexOffset);
        ParticleSprite v12 = atMidA.get(vortexOffset);
        assertTrue(v0.worldPos().x() > 10f, "leftArm anchor is on +X side at yaw=0");
        assertTrue(v12.worldPos().y() > v0.worldPos().y(), "vortex rises over time");

        // Trail dust moves backward (-Z at yaw=0)
        int dustOffset = vortexOffset + 60;
        assertTrue(atMidA.get(dustOffset).worldPos().z() < -5f);

        // ReduceMotion halves & caps at 24
        List<ParticleSprite> reduced = PixelVfxMath.buildParticles(v2Particles, 12.0, 10f, 64f, -5f, 0f, true);
        assertEquals(8 + 6 + 6 + PixelVfxMath.REDUCE_MOTION_PARTICLE_CAP + 5, reduced.size());
    }

    @Test
    void rendersNonEmptyFiniteBodyRibbonsForDodgeMotionsAndVerticalHalfHeight() throws Exception {
        for (String motionId : List.of("assassin_dodge", "warrior_dodge", "necromancer_dodge")) {
            try (InputStream in =
                    RigPoseAndPixelVfxTest.class.getResourceAsStream(
                            "/fugu-companion/motions/" + motionId + ".json")) {
                MotionTimeline clip =
                        MotionTimelineJson.parse(
                                new String(in.readAllBytes(), StandardCharsets.UTF_8));
                List<TrailQuad> quads =
                        PixelVfxMath.buildTrailQuads(clip, 9.0, 0f, 64f, 0f, 0f, false);
                List<TrailQuad> reduced =
                        PixelVfxMath.buildTrailQuads(clip, 9.0, 0f, 64f, 0f, 0f, true);

                assertFalse(quads.isEmpty(), motionId + " should emit body ribbon quads");
                assertTrue(quads.stream().anyMatch(q -> !q.additive()), motionId + " outer layer");
                assertTrue(quads.stream().anyMatch(TrailQuad::additive), motionId + " core layer");
                assertTrue(
                        reduced.size() < quads.size(),
                        motionId + " reduceMotion should reduce ribbon segments");
                for (TrailQuad q : quads) {
                    assertFiniteVec(q.v0());
                    assertFiniteVec(q.v1());
                    assertFiniteVec(q.v2());
                    assertFiniteVec(q.v3());
                }
            }
        }

        // Verify vertical half-height and tail taper on moving body anchor
        MotionTimeline movingBody =
                new MotionTimeline(
                        1,
                        "vfx_body_ribbon_move",
                        "Body Ribbon",
                        "assassin",
                        60,
                        20,
                        "DAGGER",
                        List.of(0, 10),
                        Map.of(
                                "body",
                                List.of(
                                        new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR),
                                        new BoneKeyframe(
                                                10, new Vec3f(0f, 0f, 1.0f), Vec3f.ZERO, Easing.LINEAR))),
                        List.of(
                                new TrailEvent(
                                        "rb_body", 0, 12, 0.6f, "#7C3AED", "#C4B5FD", 10, "body", 0f, 0f, 0f, "ribbon", 1.5f)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        List<TrailQuad> bodyQuads =
                PixelVfxMath.buildTrailQuads(movingBody, 10.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> outer =
                bodyQuads.stream().filter(q -> !q.additive()).toList();
        List<TrailQuad> core =
                bodyQuads.stream().filter(TrailQuad::additive).toList();
        assertFalse(outer.isEmpty());
        assertEquals(outer.size(), core.size());
        double expectedHalfH = Math.max(0.18, 0.6 * 0.55) * 1.5;
        TrailQuad lastOuter = outer.get(outer.size() - 1);
        TrailQuad lastCore = core.get(core.size() - 1);
        assertEquals(2.0 * expectedHalfH, lastOuter.v1().y() - lastOuter.v2().y(), 1e-4);
        assertEquals(
                2.0 * 0.42 * expectedHalfH, lastCore.v1().y() - lastCore.v2().y(), 1e-4);
        TrailQuad firstOuter = outer.get(0);
        assertEquals(2.0 * expectedHalfH * 0.25, firstOuter.v0().y() - firstOuter.v3().y(), 1e-4);

        // Stationary body ribbon skips degenerate segments
        MotionTimeline staticBody =
                new MotionTimeline(
                        1,
                        "vfx_body_ribbon_static",
                        "Static Body Ribbon",
                        "assassin",
                        60,
                        20,
                        "DAGGER",
                        List.of(0),
                        Map.of("body", List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))),
                        List.of(
                                new TrailEvent(
                                        "rb_static", 0, 12, 0.6f, "#7C3AED", "#C4B5FD", 10, "body", 0f, 0f, 0f, "ribbon", 1.0f)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        assertTrue(PixelVfxMath.buildTrailQuads(staticBody, 10.0, 0f, 64f, 0f, 0f, false).isEmpty());
    }

    @Test
    void crescentAppliesYawAfterTiltAndRoll() {
        // tiltDeg=90 puts arc into YZ plane first; then R_y(baseYaw=30deg) rotates it out of x=0
        MotionTimeline verticalYawed =
                new MotionTimeline(
                        1,
                        "vfx_crescent_yaw_order",
                        "Crescent Yaw Order",
                        "hunter",
                        60,
                        20,
                        "SWORD",
                        List.of(0),
                        Map.of(
                                "body",
                                List.of(
                                        new BoneKeyframe(
                                                0, Vec3f.ZERO, new Vec3f(0f, 120f, 0f), Easing.LINEAR))),
                        List.of(
                                new TrailEvent(
                                        "c_yaw", 0, 10, 0.48f, "#38BDF8", "#E0F7FF", 8, "body", 120f, 90f, 0f, "crescent", 1.0f)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        List<TrailQuad> quads =
                PixelVfxMath.buildTrailQuads(verticalYawed, 10.0, 0f, 64f, 0f, 0f, false);
        assertEquals(48, quads.size());
        // Under old buggy order (ang = baseYaw + ..., then R_z(90)), v0.x stayed 0 for all quads.
        assertTrue(
                quads.stream().anyMatch(q -> Math.abs(q.v0().x()) > 0.5f),
                "R_y(baseYaw) after R_z(90) must rotate the vertical arc along X");
        // At i=12 (u=0.5, ang=0), (0, 0, rOut) -> R_z(90) -> (0,0,rOut) -> R_y(30) -> (rOut*sin30, 0, rOut*cos30)
        double outerR = Math.max(1.50, Math.min(1.95, 1.48 + 0.48 * 0.68));
        double yaw30 = Math.toRadians(30.0);
        Vec3f midOuter = quads.get(12).v0();
        assertEquals(outerR * Math.sin(yaw30), midOuter.x(), 1e-4);
        assertEquals(64.0 + 1.34, midOuter.y(), 1e-4);
        assertEquals(0.30 + outerR * Math.cos(yaw30), midOuter.z(), 1e-4);

        // Combine tiltDeg=45, rollDeg=30, body.rot.y=80 (baseYaw=20deg), radiusScale=1.5
        MotionTimeline combo =
                new MotionTimeline(
                        1,
                        "vfx_crescent_combo",
                        "Crescent Combo",
                        "hunter",
                        60,
                        20,
                        "SWORD",
                        List.of(0),
                        Map.of(
                                "body",
                                List.of(
                                        new BoneKeyframe(
                                                0, Vec3f.ZERO, new Vec3f(0f, 80f, 0f), Easing.LINEAR))),
                        List.of(
                                new TrailEvent(
                                        "c_combo", 0, 10, 0.48f, "#38BDF8", "#E0F7FF", 8, "body", 120f, 45f, 30f, "crescent", 1.5f)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        List<TrailQuad> comboQuads =
                PixelVfxMath.buildTrailQuads(combo, 10.0, 0f, 64f, 0f, 0f, false);
        double comboR = Math.max(0.95, Math.min(2.85, (1.48 + 0.48 * 0.68) * 1.5));
        double roll30 = Math.toRadians(30.0);
        double yaw20 = Math.toRadians(20.0);
        Vec3f comboMid = comboQuads.get(12).v0();
        assertEquals(comboR * Math.cos(roll30) * Math.sin(yaw20), comboMid.x(), 1e-4);
        assertEquals(64.0 + 1.34 - comboR * Math.sin(roll30), comboMid.y(), 1e-4);
        assertEquals(0.30 + comboR * Math.cos(roll30) * Math.cos(yaw20), comboMid.z(), 1e-4);
    }

    @Test
    void thrustRotatesAlongBaseYawAndUsesExactLengthAndTaper() {
        MotionTimeline thrustYawed =
                new MotionTimeline(
                        1,
                        "vfx_thrust_yaw",
                        "Thrust Yaw",
                        "hunter",
                        60,
                        20,
                        "SPEAR",
                        List.of(0),
                        Map.of(
                                "body",
                                List.of(
                                        new BoneKeyframe(
                                                0, Vec3f.ZERO, new Vec3f(0f, 120f, 0f), Easing.LINEAR))),
                        List.of(
                                new TrailEvent(
                                        "th_yaw", 0, 10, 0.5f, "#FB7185", "#FFE4E6", 8, "body", 0f, 0f, 0f, "thrust", 1.5f)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        List<TrailQuad> quads =
                PixelVfxMath.buildTrailQuads(thrustYawed, 10.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> reduced =
                PixelVfxMath.buildTrailQuads(thrustYawed, 10.0, 0f, 64f, 0f, 0f, true);
        assertEquals(48, quads.size());
        assertEquals(24, reduced.size());

        List<TrailQuad> outer = quads.stream().filter(q -> !q.additive()).toList();
        List<TrailQuad> core = quads.stream().filter(TrailQuad::additive).toList();
        assertEquals(24, outer.size());
        assertEquals(24, core.size());

        double baseYaw = Math.toRadians(30.0);
        double thrustLen = 2.35 * 1.5;
        double zTip = 0.25 + thrustLen;
        // Plane 1 (vertical) is the second block of 12 outer quads (indices 12..23)
        TrailQuad tipQuad = outer.get(23);
        double tipCenterX = 0.5 * (tipQuad.v1().x() + tipQuad.v2().x());
        double tipCenterY = 0.5 * (tipQuad.v1().y() + tipQuad.v2().y());
        double tipCenterZ = 0.5 * (tipQuad.v1().z() + tipQuad.v2().z());
        assertEquals(zTip * Math.sin(baseYaw), tipCenterX, 1e-4);
        assertEquals(64.0 + 1.34, tipCenterY, 1e-4);
        assertEquals(0.30 + zTip * Math.cos(baseYaw), tipCenterZ, 1e-4);

        // Midpoint u=0.5 (segment index 6 on vertical plane -> index 18)
        double baseHalfW = Math.max(0.20, 0.5 * 0.60) * 1.5;
        double midTaper = Math.max(0.03, Math.sin(Math.pow(0.5, 0.7) * Math.PI) * (1.0 - 0.5 * 0.22));
        TrailQuad midOuterVert = outer.get(18);
        TrailQuad midCoreVert = core.get(18);
        assertEquals(2.0 * baseHalfW * midTaper, midOuterVert.v0().y() - midOuterVert.v3().y(), 1e-4);
        assertEquals(
                2.0 * baseHalfW * 0.42 * midTaper,
                midCoreVert.v0().y() - midCoreVert.v3().y(),
                1e-4);

        // At prog=0 (frame=0), sweepFrac = 0.35 -> thrustLen = 2.35 * 1.5 * 0.35
        List<TrailQuad> startQuads =
                PixelVfxMath.buildTrailQuads(thrustYawed, 0.0, 0f, 64f, 0f, 0f, false);
        TrailQuad startTip =
                startQuads.stream().filter(q -> !q.additive()).toList().get(23);
        double zStartTip = 0.25 + 2.35 * 1.5 * 0.35;
        assertEquals(zStartTip * Math.sin(baseYaw), 0.5 * (startTip.v1().x() + startTip.v2().x()), 1e-4);
        assertEquals(0.30 + zStartTip * Math.cos(baseYaw), 0.5 * (startTip.v1().z() + startTip.v2().z()), 1e-4);
    }

    @Test
    void weaponSweptRibbonRespectsRadiusScale() {
        Map<String, List<BoneKeyframe>> swingBones =
                Map.of(
                        "body",
                        List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR)),
                        "rightArm",
                        List.of(
                                new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(30f, 0f, 0f), Easing.LINEAR),
                                new BoneKeyframe(10, Vec3f.ZERO, new Vec3f(-90f, 0f, 0f), Easing.LINEAR)),
                        "weapon",
                        List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR)));

        MotionTimeline smallClip =
                new MotionTimeline(
                        1,
                        "vfx_ribbon_small",
                        "Small Ribbon",
                        "hunter",
                        60,
                        20,
                        "SWORD",
                        List.of(0, 10),
                        swingBones,
                        List.of(
                                new TrailEvent(
                                        "r_small", 0, 14, 0.5f, "#38BDF8", "#E0F7FF", 8, "weapon", 120f, Float.NaN, 0f, "ribbon", 0.6f)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        MotionTimeline largeClip =
                new MotionTimeline(
                        1,
                        "vfx_ribbon_large",
                        "Large Ribbon",
                        "hunter",
                        60,
                        20,
                        "SWORD",
                        List.of(0, 10),
                        swingBones,
                        List.of(
                                new TrailEvent(
                                        "r_large", 0, 14, 0.5f, "#38BDF8", "#E0F7FF", 8, "weapon", 120f, Float.NaN, 0f, "ribbon", 1.8f)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());

        List<TrailQuad> smallOuter =
                PixelVfxMath.buildTrailQuads(smallClip, 10.0, 0f, 64f, 0f, 0f, false).stream()
                        .filter(q -> !q.additive())
                        .toList();
        List<TrailQuad> largeOuter =
                PixelVfxMath.buildTrailQuads(largeClip, 10.0, 0f, 64f, 0f, 0f, false).stream()
                        .filter(q -> !q.additive())
                        .toList();
        assertFalse(smallOuter.isEmpty());
        assertEquals(smallOuter.size(), largeOuter.size());

        TrailQuad sLast = smallOuter.get(smallOuter.size() - 1);
        TrailQuad lLast = largeOuter.get(largeOuter.size() - 1);
        double smallSpan = distance(sLast.v1(), sLast.v2());
        double largeSpan = distance(lLast.v1(), lLast.v2());
        // Weapon tip-base length is 0.78 * radiusScale -> 1.8 / 0.6 = 3.0x wider span
        assertEquals(3.0, largeSpan / smallSpan, 1e-4);
    }

    @Test
    void buildsV3TrailStylesHelixDomeGridAndRainBarsWithReduceMotionAndDeterminism() {
        assertEquals(
                "helix",
                new TrailEvent("n1", 0, 10, 0.4f, "#38BDF8", "#E0F7FF", 8, "body", 60f, 0f, 0f, "  HELIX ", 1.0f)
                        .style());
        assertEquals(
                "dome",
                new TrailEvent("n2", 0, 10, 0.4f, "#38BDF8", "#E0F7FF", 8, "body", 90f, 0f, 0f, "Dome", 1.0f)
                        .style());
        assertEquals(
                "grid",
                new TrailEvent("n3", 0, 10, 0.4f, "#38BDF8", "#E0F7FF", 8, "body", 90f, 0f, 0f, "GRID", 1.0f)
                        .style());
        assertEquals(
                "rain_bars",
                new TrailEvent("n4", 0, 10, 0.4f, "#38BDF8", "#E0F7FF", 8, "target", 90f, 0f, 0f, "rain_bars", 1.0f)
                        .style());

        Map<String, List<BoneKeyframe>> flatBody =
                Map.of("body", List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR)));

        // 1. Helix (forward arcDeg <= 90 vs vertical tornado arcDeg > 90)
        MotionTimeline helixFwd =
                new MotionTimeline(
                        1, "vfx_helix_fwd", "Helix Fwd", "hunter", 60, 20, "CROSSBOW", List.of(0),
                        flatBody,
                        List.of(new TrailEvent("hf", 0, 20, 0.4f, "#38BDF8", "#E0F7FF", 8, "body", 60f, 0f, 0f, "helix", 1.1f)),
                        List.of(), List.of(), List.of(), List.of(), List.of());
        List<TrailQuad> hfA = PixelVfxMath.buildTrailQuads(helixFwd, 16.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> hfB = PixelVfxMath.buildTrailQuads(helixFwd, 16.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> hfRed = PixelVfxMath.buildTrailQuads(helixFwd, 16.0, 0f, 64f, 0f, 0f, true);
        assertEquals(hfA, hfB);
        assertEquals(144, hfA.size());
        assertEquals(72, hfRed.size());
        assertTrue(hfA.stream().anyMatch(q -> !q.additive()));
        assertTrue(hfA.stream().anyMatch(TrailQuad::additive));
        for (TrailQuad q : hfA) {
            assertFiniteVec(q.v0());
            assertFiniteVec(q.v1());
            assertFiniteVec(q.v2());
            assertFiniteVec(q.v3());
        }
        double hfMaxZ = hfA.stream().mapToDouble(q -> Math.max(q.v0().z(), q.v1().z())).max().orElseThrow();
        assertTrue(hfMaxZ > 2.5, "Forward helix must extend along +Z, got " + hfMaxZ);

        MotionTimeline helixVert =
                new MotionTimeline(
                        1, "vfx_helix_vert", "Helix Vert", "mage", 60, 20, "STAFF", List.of(0),
                        flatBody,
                        List.of(new TrailEvent("hv", 0, 20, 0.45f, "#A855F7", "#F3E8FF", 8, "body", 180f, 0f, 0f, "helix", 1.1f)),
                        List.of(), List.of(), List.of(), List.of(), List.of());
        List<TrailQuad> hvA = PixelVfxMath.buildTrailQuads(helixVert, 16.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> hvRed = PixelVfxMath.buildTrailQuads(helixVert, 16.0, 0f, 64f, 0f, 0f, true);
        assertEquals(144, hvA.size());
        assertEquals(72, hvRed.size());
        double hvMinY = hvA.stream().mapToDouble(q -> q.v0().y()).min().orElseThrow();
        double hvMaxY = hvA.stream().mapToDouble(q -> q.v0().y()).max().orElseThrow();
        assertTrue(hvMaxY - hvMinY > 2.2, "Vertical helix should climb along +Y, span=" + (hvMaxY - hvMinY));

        // 2. Dome (body-centered vs target-offset +2.4)
        MotionTimeline domeBody =
                new MotionTimeline(
                        1, "vfx_dome_body", "Dome Body", "priest", 60, 20, "MACE", List.of(0),
                        flatBody,
                        List.of(new TrailEvent("db", 0, 20, 0.5f, "#FACC15", "#FEF9C3", 8, "body", 90f, 0f, 0f, "dome", 1.1f)),
                        List.of(), List.of(), List.of(), List.of(), List.of());
        MotionTimeline domeTarget =
                new MotionTimeline(
                        1, "vfx_dome_target", "Dome Target", "priest", 60, 20, "MACE", List.of(0),
                        flatBody,
                        List.of(new TrailEvent("dt", 0, 20, 0.5f, "#FACC15", "#FEF9C3", 8, "target", 90f, 0f, 0f, "dome", 1.1f)),
                        List.of(), List.of(), List.of(), List.of(), List.of());
        List<TrailQuad> dbA = PixelVfxMath.buildTrailQuads(domeBody, 16.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> dbB = PixelVfxMath.buildTrailQuads(domeBody, 16.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> dbRed = PixelVfxMath.buildTrailQuads(domeBody, 16.0, 0f, 64f, 0f, 0f, true);
        List<TrailQuad> dtA = PixelVfxMath.buildTrailQuads(domeTarget, 16.0, 0f, 64f, 0f, 0f, false);
        assertEquals(dbA, dbB);
        assertEquals(248, dbA.size());
        assertEquals(124, dbRed.size());
        assertEquals(248, dtA.size());
        assertTrue(dbA.stream().anyMatch(q -> !q.additive()));
        assertTrue(dbA.stream().anyMatch(TrailQuad::additive));
        for (TrailQuad q : dtA) {
            assertFiniteVec(q.v0());
            assertFiniteVec(q.v1());
            assertFiniteVec(q.v2());
            assertFiniteVec(q.v3());
        }
        double avgZBody = dbA.stream().mapToDouble(q -> q.v0().z()).average().orElseThrow();
        double avgZTarget = dtA.stream().mapToDouble(q -> q.v0().z()).average().orElseThrow();
        assertEquals(2.4, avgZTarget - avgZBody, 0.05);

        // 3. Grid (cylindrical cage vs forward net)
        MotionTimeline gridCage =
                new MotionTimeline(
                        1, "vfx_grid_cage", "Grid Cage", "necromancer", 60, 20, "SCYTHE", List.of(0),
                        flatBody,
                        List.of(new TrailEvent("gc", 0, 20, 0.45f, "#34D399", "#A7F3D0", 8, "feet", 90f, 0f, 0f, "grid", 1.0f)),
                        List.of(), List.of(), List.of(), List.of(), List.of());
        MotionTimeline gridTiltCage =
                new MotionTimeline(
                        1, "vfx_grid_tilt_cage", "Grid Tilt Cage", "necromancer", 60, 20, "SCYTHE", List.of(0),
                        flatBody,
                        List.of(new TrailEvent("gtc", 0, 20, 0.45f, "#34D399", "#A7F3D0", 8, "target", 90f, 75f, 0f, "grid", 1.0f)),
                        List.of(), List.of(), List.of(), List.of(), List.of());
        MotionTimeline gridNet =
                new MotionTimeline(
                        1, "vfx_grid_net", "Grid Net", "hunter", 60, 20, "CROSSBOW", List.of(0),
                        flatBody,
                        List.of(new TrailEvent("gn", 0, 20, 0.45f, "#38BDF8", "#E0F7FF", 8, "body", 90f, 15f, 0f, "grid", 1.0f)),
                        List.of(), List.of(), List.of(), List.of(), List.of());
        List<TrailQuad> gcA = PixelVfxMath.buildTrailQuads(gridCage, 16.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> gcRed = PixelVfxMath.buildTrailQuads(gridCage, 16.0, 0f, 64f, 0f, 0f, true);
        List<TrailQuad> gtcA = PixelVfxMath.buildTrailQuads(gridTiltCage, 16.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> gnA = PixelVfxMath.buildTrailQuads(gridNet, 16.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> gnB = PixelVfxMath.buildTrailQuads(gridNet, 16.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> gnRed = PixelVfxMath.buildTrailQuads(gridNet, 16.0, 0f, 64f, 0f, 0f, true);
        assertEquals(gnA, gnB);
        assertEquals(192, gcA.size());
        assertEquals(96, gcRed.size());
        assertEquals(192, gtcA.size());
        assertEquals(192, gnA.size());
        assertEquals(96, gnRed.size());
        double cageMinY = gcA.stream().mapToDouble(q -> q.v0().y()).min().orElseThrow();
        double cageMaxY = gcA.stream().mapToDouble(q -> q.v0().y()).max().orElseThrow();
        assertTrue(cageMaxY - cageMinY > 1.8, "Cage should stand tall vertically, span=" + (cageMaxY - cageMinY));
        double netAvgZ = gnA.stream().mapToDouble(q -> q.v0().z()).average().orElseThrow();
        assertTrue(netAvgZ > 1.5, "Forward net should project along +Z, avgZ=" + netAvgZ);

        // 4. Rain bars (target forward descent vs feet surround)
        MotionTimeline rainFwd =
                new MotionTimeline(
                        1, "vfx_rain_fwd", "Rain Fwd", "hunter", 60, 20, "CROSSBOW", List.of(0),
                        flatBody,
                        List.of(new TrailEvent("rf", 0, 20, 0.45f, "#38BDF8", "#E0F7FF", 8, "target", 90f, 20f, 0f, "rain_bars", 1.0f)),
                        List.of(), List.of(), List.of(), List.of(), List.of());
        MotionTimeline rainFeet =
                new MotionTimeline(
                        1, "vfx_rain_feet", "Rain Feet", "priest", 60, 20, "MACE", List.of(0),
                        flatBody,
                        List.of(new TrailEvent("rft", 0, 20, 0.45f, "#FACC15", "#FEF9C3", 8, "feet", 90f, 0f, 0f, "rain_bars", 1.2f)),
                        List.of(), List.of(), List.of(), List.of(), List.of());
        List<TrailQuad> rfStart = PixelVfxMath.buildTrailQuads(rainFwd, 0.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> rfEndA = PixelVfxMath.buildTrailQuads(rainFwd, 20.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> rfEndB = PixelVfxMath.buildTrailQuads(rainFwd, 20.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> rfRed = PixelVfxMath.buildTrailQuads(rainFwd, 10.0, 0f, 64f, 0f, 0f, true);
        List<TrailQuad> rftMid = PixelVfxMath.buildTrailQuads(rainFeet, 10.0, 0f, 64f, 0f, 0f, false);
        assertEquals(rfEndA, rfEndB);
        assertEquals(120, rfStart.size());
        assertEquals(120, rfEndA.size());
        assertEquals(36, rfRed.size());
        assertEquals(120, rftMid.size());
        assertTrue(rfEndA.stream().anyMatch(q -> !q.additive()));
        assertTrue(rfEndA.stream().anyMatch(TrailQuad::additive));
        for (TrailQuad q : rfEndA) {
            assertFiniteVec(q.v0());
            assertFiniteVec(q.v1());
            assertFiniteVec(q.v2());
            assertFiniteVec(q.v3());
        }
        double avgYStart = rfStart.stream().mapToDouble(q -> q.v0().y()).average().orElseThrow();
        double avgYEnd = rfEndA.stream().mapToDouble(q -> q.v0().y()).average().orElseThrow();
        assertTrue(avgYStart - avgYEnd > 2.5, "Rain bars must fall rapidly from sky to ground");
    }

    @Test
    void buildsV3SixNewParticleKindsDeterministicallyWithReduceMotion() {
        MotionTimeline v3Particles =
                new MotionTimeline(
                        1,
                        "vfx_particles_v3",
                        "V3 Particles",
                        "hunter",
                        60,
                        30,
                        "CROSSBOW",
                        List.of(0, 15),
                        Map.of("body", List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))),
                        List.of(),
                        List.of(
                                new ParticleEvent("p_arr_fwd", 0, 30, "pixel_arrows", "weapon", Vec3f.ZERO, 12, 3.0f, 0.14f, "#38BDF8", 0.0f),
                                new ParticleEvent("p_arr_rain", 0, 30, "pixel_arrows", "target", Vec3f.ZERO, 12, 2.5f, 0.14f, "#67E8F9", -0.5f),
                                new ParticleEvent("p_chains", 0, 30, "pixel_chains", "weapon", Vec3f.ZERO, 16, 2.4f, 0.13f, "#FACC15", 0.0f),
                                new ParticleEvent("p_petals_up", 0, 30, "pixel_petals", "body", Vec3f.ZERO, 14, 1.8f, 0.12f, "#FBCFE8", 0.2f),
                                new ParticleEvent("p_petals_dn", 0, 30, "pixel_petals", "body", Vec3f.ZERO, 14, 1.8f, 0.12f, "#FDE68A", -0.2f),
                                new ParticleEvent("p_skulls", 0, 30, "pixel_skulls", "body", Vec3f.ZERO, 12, 2.0f, 0.16f, "#34D399", 0.0f),
                                new ParticleEvent("p_runes_h", 0, 30, "pixel_runes", "feet", Vec3f.ZERO, 16, 2.0f, 0.13f, "#A855F7", 0.0f),
                                new ParticleEvent("p_runes_v", 0, 30, "pixel_runes", "target", Vec3f.ZERO, 16, 2.0f, 0.13f, "#FB7185", -0.5f),
                                new ParticleEvent("p_shards", 0, 30, "pixel_shards", "body", Vec3f.ZERO, 60, 3.2f, 0.15f, "#7DD3FC", 0.4f)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());

        List<ParticleSprite> atStart = PixelVfxMath.buildParticles(v3Particles, 0.0, 10f, 64f, -5f, 0f, false);
        List<ParticleSprite> atMidA = PixelVfxMath.buildParticles(v3Particles, 15.0, 10f, 64f, -5f, 0f, false);
        List<ParticleSprite> atMidB = PixelVfxMath.buildParticles(v3Particles, 15.0, 10f, 64f, -5f, 0f, false);
        assertEquals(atMidA, atMidB);
        int expectedTotal = 12 + 12 + 16 + 14 + 14 + 12 + 16 + 16 + 60;
        assertEquals(expectedTotal, atMidA.size());
        for (ParticleSprite s : atMidA) {
            assertFiniteVec(s.worldPos());
            assertTrue(Float.isFinite(s.size()) && s.size() >= 0.09f);
            assertTrue(Float.isFinite(s.rotRad()));
        }

        // pixel_arrows forward (+Z flight) vs rain (falls from sky)
        double arrFwdZ0 = atStart.subList(0, 12).stream().mapToDouble(p -> p.worldPos().z()).average().orElseThrow();
        double arrFwdZ15 = atMidA.subList(0, 12).stream().mapToDouble(p -> p.worldPos().z()).average().orElseThrow();
        assertTrue(arrFwdZ15 > arrFwdZ0 + 1.2, "Forward pixel_arrows must fly along +Z");
        double arrRainY0 = atStart.subList(12, 24).stream().mapToDouble(p -> p.worldPos().y()).average().orElseThrow();
        double arrRainY15 = atMidA.subList(12, 24).stream().mapToDouble(p -> p.worldPos().y()).average().orElseThrow();
        assertTrue(arrRainY0 - arrRainY15 > 1.5, "Negative-gravity pixel_arrows must descend from sky");

        // pixel_chains extends along +Z from i=0 to i=count-1
        List<ParticleSprite> chains = atMidA.subList(24, 40);
        assertTrue(chains.get(chains.size() - 1).worldPos().z() > chains.get(0).worldPos().z() + 1.0);

        // pixel_petals rises (gravity >= 0) vs drifts down (gravity < 0)
        double petUpY0 = atStart.subList(40, 54).stream().mapToDouble(p -> p.worldPos().y()).average().orElseThrow();
        double petUpY15 = atMidA.subList(40, 54).stream().mapToDouble(p -> p.worldPos().y()).average().orElseThrow();
        assertTrue(petUpY15 > petUpY0 + 0.5);
        double petDnY0 = atStart.subList(54, 68).stream().mapToDouble(p -> p.worldPos().y()).average().orElseThrow();
        double petDnY15 = atMidA.subList(54, 68).stream().mapToDouble(p -> p.worldPos().y()).average().orElseThrow();
        assertTrue(petDnY0 > petDnY15 + 0.8);

        // pixel_skulls rises around body
        double skullY0 = atStart.subList(68, 80).stream().mapToDouble(p -> p.worldPos().y()).average().orElseThrow();
        double skullY15 = atMidA.subList(68, 80).stream().mapToDouble(p -> p.worldPos().y()).average().orElseThrow();
        assertTrue(skullY15 > skullY0 + 0.5);

        // pixel_runes horizontal circle (gravity >= 0) vs vertical reticle (gravity < 0)
        List<ParticleSprite> runesH = atMidA.subList(80, 96);
        double runesHYRange =
                runesH.stream().mapToDouble(p -> p.worldPos().y()).max().orElseThrow()
                        - runesH.stream().mapToDouble(p -> p.worldPos().y()).min().orElseThrow();
        assertTrue(runesHYRange < 0.08, "Horizontal pixel_runes should stay flat on ground");
        List<ParticleSprite> runesV = atMidA.subList(96, 112);
        double runesVYRange =
                runesV.stream().mapToDouble(p -> p.worldPos().y()).max().orElseThrow()
                        - runesV.stream().mapToDouble(p -> p.worldPos().y()).min().orElseThrow();
        double runesVZRange =
                runesV.stream().mapToDouble(p -> p.worldPos().z()).max().orElseThrow()
                        - runesV.stream().mapToDouble(p -> p.worldPos().z()).min().orElseThrow();
        assertTrue(runesVYRange > 1.2, "Vertical pixel_runes should span vertically");
        assertTrue(runesVZRange < 0.10, "Vertical pixel_runes should lie in XY plane");

        // pixel_shards disperses radially
        List<ParticleSprite> shards = atMidA.subList(112, 172);
        double avgShardRadius =
                shards.stream()
                        .mapToDouble(p -> Math.hypot(p.worldPos().x() - 10f, p.worldPos().z() + 5f))
                        .average()
                        .orElseThrow();
        assertTrue(avgShardRadius > 0.4, "pixel_shards must disperse radially");

        // ReduceMotion halves each emitter and caps 60 -> REDUCE_MOTION_PARTICLE_CAP (24)
        List<ParticleSprite> reduced = PixelVfxMath.buildParticles(v3Particles, 15.0, 10f, 64f, -5f, 0f, true);
        assertEquals(6 + 6 + 8 + 7 + 7 + 6 + 8 + 8 + PixelVfxMath.REDUCE_MOTION_PARTICLE_CAP, reduced.size());
    }

    @Test
    void matchesMotionEvalJsCoordinatesOneToOneForAllSixV3ParticleKinds() {
        // Reference values computed by distribution/combat-studio/public/motion-eval.js
        // at frame=15, fps=60, anchor=body ([0, 1.1, 0]), count=6, speed=2.4, size=0.14, index=2
        Object[][] cases = {
            {"pixel_arrows", 0.4f, 0.197124, 1.038996, 1.843784, 5.838361},
            {"pixel_arrows", -0.5f, 0.788498, 2.839561, 0.241760, 5.838361},
            {"pixel_chains", 0.4f, 0.462351, 1.003465, 1.172000, 5.454533},
            {"pixel_petals", 0.4f, -0.506644, 2.622481, -0.370004, 4.667371},
            {"pixel_petals", -0.5f, -0.506644, 2.468734, -0.370004, 4.667371},
            {"pixel_skulls", 0.4f, -0.838911, 2.212542, 0.493142, 4.836250},
            {"pixel_runes", 0.4f, -0.986889, 1.157715, 1.062333, 3.603000},
            {"pixel_runes", -0.5f, -0.986889, 2.162333, -0.003428, 3.603000},
            {"pixel_shards", 0.4f, -0.335533, 1.545243, 0.427793, 5.982638},
        };
        Map<String, List<BoneKeyframe>> flatBody =
                Map.of("body", List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR)));
        for (Object[] c : cases) {
            String kind = (String) c[0];
            float gravity = (Float) c[1];
            MotionTimeline clip =
                    new MotionTimeline(
                            1, "vfx_parity_js", "Parity", "hunter", 60, 30, "CROSSBOW", List.of(0),
                            flatBody,
                            List.of(),
                            List.of(new ParticleEvent("parity_" + kind, 0, 30, kind, "body", Vec3f.ZERO, 6, 2.4f, 0.14f, "#38BDF8", gravity)),
                            List.of(), List.of(), List.of(), List.of());
            List<ParticleSprite> sprites =
                    PixelVfxMath.buildParticles(clip, 15.0, 0f, 0f, 0f, 0f, false);
            assertEquals(6, sprites.size(), kind);
            ParticleSprite p2 = sprites.get(2);
            assertEquals((Double) c[2], p2.worldPos().x(), 1e-4, kind + " g=" + gravity + " x");
            assertEquals((Double) c[3], p2.worldPos().y(), 1e-4, kind + " g=" + gravity + " y");
            assertEquals((Double) c[4], p2.worldPos().z(), 1e-4, kind + " g=" + gravity + " z");
            assertEquals((Double) c[5], p2.rotRad(), 1e-4, kind + " g=" + gravity + " rot");
        }
    }

    @Test
    void buildsZigzagLightningThrustWhenArcDegAtLeast180() {
        Map<String, List<BoneKeyframe>> flatBody =
                Map.of("body", List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR)));
        MotionTimeline lightningClip =
                new MotionTimeline(
                        1,
                        "vfx_thrust_zigzag",
                        "Zigzag Lightning",
                        "mage",
                        60,
                        36,
                        "STAFF",
                        List.of(0),
                        flatBody,
                        List.of(
                                new TrailEvent(
                                        "bolt_main",
                                        12,
                                        29,
                                        0.28f,
                                        "#38E8FF",
                                        "#FFFFFF",
                                        10,
                                        "weapon",
                                        240f,
                                        0f,
                                        0f,
                                        "thrust",
                                        1.30f)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());

        List<TrailQuad> normalA =
                PixelVfxMath.buildTrailQuads(lightningClip, 18.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> normalB =
                PixelVfxMath.buildTrailQuads(lightningClip, 18.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> reduced =
                PixelVfxMath.buildTrailQuads(lightningClip, 18.0, 0f, 64f, 0f, 0f, true);

        assertEquals(normalA, normalB);
        assertEquals(56, normalA.size());
        assertEquals(32, reduced.size());
        assertTrue(normalA.stream().anyMatch(q -> !q.additive()));
        assertTrue(normalA.stream().anyMatch(TrailQuad::additive));

        double maxAbsX = 0.0;
        for (TrailQuad q : normalA) {
            assertFiniteVec(q.v0());
            assertFiniteVec(q.v1());
            assertFiniteVec(q.v2());
            assertFiniteVec(q.v3());
            maxAbsX = Math.max(maxAbsX, Math.abs(q.v0().x()));
            maxAbsX = Math.max(maxAbsX, Math.abs(q.v1().x()));
            maxAbsX = Math.max(maxAbsX, Math.abs(q.v2().x()));
            maxAbsX = Math.max(maxAbsX, Math.abs(q.v3().x()));
        }
        assertTrue(maxAbsX > 0.15, "Zigzag lightning must deviate laterally, max |x|=" + maxAbsX);
        for (TrailQuad q : reduced) {
            assertFiniteVec(q.v0());
            assertFiniteVec(q.v1());
            assertFiniteVec(q.v2());
            assertFiniteVec(q.v3());
        }
    }

    private static void assertFiniteVec(Vec3f v) {
        assertTrue(Float.isFinite(v.x()) && Float.isFinite(v.y()) && Float.isFinite(v.z()));
    }

    private static double distance(Vec3f a, Vec3f b) {
        double dx = a.x() - b.x();
        double dy = a.y() - b.y();
        double dz = a.z() - b.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
