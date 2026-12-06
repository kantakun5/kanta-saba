package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatActorMotionCodec.ActorMotionPacket;
import dev.fugu.companion.client.combat.CombatActorMotionCodec.TargetPoint;
import dev.fugu.companion.client.combat.motion.ActorMotionManager;
import dev.fugu.companion.client.combat.motion.ActorMotionManager.ActorSample;
import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimeline.BoneKeyframe;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Easing;
import dev.fugu.companion.client.combat.motion.MotionTimeline.ParticleEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.TrailEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator;
import dev.fugu.companion.client.combat.motion.MotionTimelineLibrary;
import dev.fugu.companion.client.combat.motion.PixelVfxMath;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.AfterimageGhost;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.BloomHalo;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.DecalQuad;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ImpactFlash;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.MeshQuad;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ParticleSprite;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.TrailQuad;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.TrailTextureBand;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

final class PixelVfxV4Test {
    private static final MotionTimelineLibrary LIB = new MotionTimelineLibrary();

    private static MotionTimeline clip(String id) {
        return LIB.get(id).orElseThrow(() -> new AssertionError("Missing clip: " + id));
    }

    @Test
    void mapsAllSixteenParticleKindsToAtlasIndicesVelocityDirAndStretch() {
        assertEquals(0, PixelVfxMath.atlasIndexForKind("pixel_spark"));
        assertEquals(1, PixelVfxMath.atlasIndexForKind("pixel_cross"));
        assertEquals(2, PixelVfxMath.atlasIndexForKind("pixel_slash"));
        assertEquals(3, PixelVfxMath.atlasIndexForKind("pixel_ring"));
        assertEquals(4, PixelVfxMath.atlasIndexForKind("pixel_arrows"));
        assertEquals(5, PixelVfxMath.atlasIndexForKind("pixel_chains"));
        assertEquals(6, PixelVfxMath.atlasIndexForKind("pixel_petals"));
        assertEquals(7, PixelVfxMath.atlasIndexForKind("pixel_skulls"));
        assertEquals(8, PixelVfxMath.atlasIndexForKind("pixel_runes"));
        assertEquals(9, PixelVfxMath.atlasIndexForKind("pixel_shards"));
        assertEquals(10, PixelVfxMath.atlasIndexForKind("pixel_trail_dust"));
        assertEquals(11, PixelVfxMath.atlasIndexForKind("pixel_charge"));
        assertEquals(11, PixelVfxMath.atlasIndexForKind("pixel_burst"));
        assertEquals(12, PixelVfxMath.atlasIndexForKind("pixel_pillar"));
        assertEquals(13, PixelVfxMath.atlasIndexForKind("pixel_vortex"));
        assertEquals(14, PixelVfxMath.atlasIndexForKind("pixel_shockwave"));
        assertEquals(15, PixelVfxMath.atlasIndexForKind("soft_glow"));
        assertEquals(0, PixelVfxMath.atlasIndexForKind(null));

        assertEquals(2.6f, PixelVfxMath.stretchForKind("pixel_arrows"), 1e-5f);
        assertEquals(2.2f, PixelVfxMath.stretchForKind("pixel_spark"), 1e-5f);
        assertEquals(2.2f, PixelVfxMath.stretchForKind("pixel_pillar"), 1e-5f);
        assertEquals(1.8f, PixelVfxMath.stretchForKind("pixel_shards"), 1e-5f);
        assertEquals(1.8f, PixelVfxMath.stretchForKind("pixel_chains"), 1e-5f);
        assertEquals(1.0f, PixelVfxMath.stretchForKind("pixel_skulls"), 1e-5f);
        assertEquals(1.0f, PixelVfxMath.stretchForKind("pixel_petals"), 1e-5f);
        assertEquals(1.0f, PixelVfxMath.stretchForKind("pixel_runes"), 1e-5f);

        // Backward-compatible 4-arg ParticleSprite constructor
        ParticleSprite legacy = new ParticleSprite(new Vec3f(1f, 2f, 3f), 0.2f, 0.5f, 0xFFFFFFFF);
        assertEquals(0, legacy.atlasIndex());
        assertEquals(1.0f, legacy.stretch(), 1e-5f);
        assertEquals(new Vec3f(0f, 1f, 0f), legacy.velDir());

        List<String> kinds =
                List.of(
                        "pixel_spark",
                        "pixel_cross",
                        "pixel_slash",
                        "pixel_ring",
                        "pixel_arrows",
                        "pixel_chains",
                        "pixel_petals",
                        "pixel_skulls",
                        "pixel_runes",
                        "pixel_shards",
                        "pixel_trail_dust",
                        "pixel_charge",
                        "pixel_burst",
                        "pixel_pillar",
                        "pixel_vortex",
                        "pixel_shockwave",
                        "soft_glow");
        List<ParticleEvent> emitters = new ArrayList<>();
        for (String k : kinds) {
            emitters.add(
                    new ParticleEvent(
                            "e_" + k, 0, 30, k, "body", Vec3f.ZERO, 4, 2.5f, 0.14f, "#38BDF8", 0.1f));
        }
        MotionTimeline synthetic =
                new MotionTimeline(
                        1,
                        "v4_all_particles",
                        "All Particles",
                        "hunter",
                        60,
                        30,
                        "CROSSBOW",
                        List.of(0),
                        Map.of(
                                "body",
                                List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))),
                        List.of(),
                        emitters,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());

        List<ParticleSprite> sprites =
                PixelVfxMath.buildParticles(synthetic, 12.0, 0f, 64f, 0f, 0f, false);
        assertEquals(kinds.size() * 4, sprites.size());
        for (int idx = 0; idx < kinds.size(); idx++) {
            String k = kinds.get(idx);
            ParticleSprite s = sprites.get(idx * 4);
            assertEquals(PixelVfxMath.atlasIndexForKind(k), s.atlasIndex(), k);
            assertEquals(PixelVfxMath.stretchForKind(k), s.stretch(), 1e-5f, k);
            assertFiniteVec(s.velDir());
            double velLen =
                    Math.hypot(
                            Math.hypot(s.velDir().x(), s.velDir().y()), s.velDir().z());
            assertEquals(1.0, velLen, 1e-3, "Unit velDir for " + k);
        }

        // Forward pixel_arrows flies along +Z at yaw=0 and -X at yaw=90
        int arrowStart = kinds.indexOf("pixel_arrows") * 4;
        assertTrue(sprites.get(arrowStart).velDir().z() > 0.9f);
        List<ParticleSprite> rotated =
                PixelVfxMath.buildParticles(synthetic, 12.0, 0f, 64f, 0f, 90f, false);
        assertTrue(rotated.get(arrowStart).velDir().x() < -0.9f);
    }

    @Test
    void infersTrailBandsAppliesUvScrollThreeColorGradientAndLifecycleFade() {
        MotionTimeline basic1 = clip("hunter_basic_1");
        MotionTimeline fireball = clip("mage_fireball");
        MotionTimeline whirlwind = clip("warrior_whirlwind");
        MotionTimeline lightning = clip("mage_chain_lightning");
        MotionTimeline rapid = clip("hunter_rapid");
        MotionTimeline guard = clip("warrior_guard");
        MotionTimeline smite = clip("priest_smite");
        MotionTimeline bonePrison = clip("necromancer_bone_prison");
        MotionTimeline sanctuary = clip("mage_sanctuary");

        assertEquals(TrailTextureBand.SLASH, PixelVfxMath.inferTrailBand(basic1, basic1.trails().get(0)));
        assertEquals(TrailTextureBand.FLAME, PixelVfxMath.inferTrailBand(fireball, fireball.trails().get(0)));
        assertEquals(TrailTextureBand.FLAME, PixelVfxMath.inferTrailBand(whirlwind, whirlwind.trails().get(0)));
        assertEquals(TrailTextureBand.LIGHTNING, PixelVfxMath.inferTrailBand(lightning, lightning.trails().get(0)));
        assertEquals(TrailTextureBand.LIGHTNING, PixelVfxMath.inferTrailBand(rapid, rapid.trails().get(0)));
        assertEquals(TrailTextureBand.ARCANE_HOLY, PixelVfxMath.inferTrailBand(guard, guard.trails().get(0)));
        assertEquals(TrailTextureBand.ARCANE_HOLY, PixelVfxMath.inferTrailBand(smite, smite.trails().get(0)));
        assertEquals(TrailTextureBand.ARCANE_HOLY, PixelVfxMath.inferTrailBand(bonePrison, bonePrison.trails().get(0)));
        assertEquals(TrailTextureBand.ARCANE_HOLY, PixelVfxMath.inferTrailBand(sanctuary, sanctuary.trails().get(0)));

        // Backward-compatible 10-arg TrailQuad constructor
        TrailQuad legacy =
                new TrailQuad(
                        Vec3f.ZERO, Vec3f.ONE, Vec3f.ONE, Vec3f.ZERO, 0f, 0f, 1f, 1f, 0xEE112233, false);
        assertEquals(0xEE112233, legacy.argbEnd());
        assertEquals(0, legacy.bandIndex());

        // Band UV mapping & UV scroll progression on fireball (FLAME = band 1, v=[0.25, 0.50])
        List<TrailQuad> fireEarly =
                PixelVfxMath.buildTrailQuads(fireball, 15.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> fireMid =
                PixelVfxMath.buildTrailQuads(fireball, 22.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> fireEnd =
                PixelVfxMath.buildTrailQuads(fireball, 30.0, 0f, 64f, 0f, 0f, false);
        assertFalse(fireEarly.isEmpty());
        assertFalse(fireMid.isEmpty());
        assertFalse(fireEnd.isEmpty());
        for (TrailQuad q : fireMid) {
            assertEquals(TrailTextureBand.FLAME.bandIndex(), q.bandIndex());
            assertEquals(0.25f, q.v0Uv(), 1e-5f);
            assertEquals(0.50f, q.v1Uv(), 1e-5f);
        }
        assertTrue(
                fireMid.get(0).u0() < fireEarly.get(0).u0() - 0.3f,
                "UV scroll must advance u0 (rawU - uScroll) across frames");

        // 3-color gradient along a crescent arc (tail darker -> mid body -> tip brighter, C0 continuous)
        MotionTimeline arcClip =
                new MotionTimeline(
                        1,
                        "v4_grad_arc",
                        "Grad Arc",
                        "hunter",
                        60,
                        30,
                        "SWORD",
                        List.of(0),
                        Map.of(
                                "body",
                                List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))),
                        List.of(
                                new TrailEvent(
                                        "arc",
                                        0,
                                        20,
                                        0.5f,
                                        "#2080C0",
                                        "#E0F7FF",
                                        10,
                                        "body",
                                        140f,
                                        0f,
                                        0f,
                                        "crescent",
                                        1.0f)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        List<TrailQuad> midArc =
                PixelVfxMath.buildTrailQuads(arcClip, 10.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> startArc =
                PixelVfxMath.buildTrailQuads(arcClip, 0.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> endArc =
                PixelVfxMath.buildTrailQuads(arcClip, 20.0, 0f, 64f, 0f, 0f, false);
        List<TrailQuad> outerMid = midArc.stream().filter(q -> !q.additive()).toList();
        assertEquals(24, outerMid.size());
        for (int i = 0; i < outerMid.size() - 1; i++) {
            assertEquals(
                    outerMid.get(i).argbEnd(),
                    outerMid.get(i + 1).argb(),
                    "Adjacent segments must share exact vertex gradient color");
        }
        int tailLum = luminance(outerMid.get(0).argb());
        int midLum = luminance(outerMid.get(12).argb());
        int tipLum = luminance(outerMid.get(23).argbEnd());
        assertTrue(tailLum < midLum, "Tail must be darker than mid");
        assertTrue(tipLum > midLum, "Tip must be brighter toward glow than mid");

        // Smooth lifecycle fade on alpha at start/end vs mid
        int midAlpha = (outerMid.get(12).argb() >>> 24) & 0xFF;
        int startAlpha =
                (startArc.stream().filter(q -> !q.additive()).toList().get(12).argb() >>> 24) & 0xFF;
        int endAlpha =
                (endArc.stream().filter(q -> !q.additive()).toList().get(12).argb() >>> 24) & 0xFF;
        assertTrue(startAlpha > 0 && startAlpha < midAlpha / 2, "Start fade-in alpha=" + startAlpha);
        assertTrue(endAlpha > 0 && endAlpha < midAlpha / 2, "End fade-out alpha=" + endAlpha);
    }

    @Test
    void buildsGroundDecalsAcrossAllFourTilesSixJobsAndRealTargets() {
        // SANCTUM_SEAL (tile 3: u=[0.5,1], v=[0.5,1]) at feet for warrior_guard
        List<DecalQuad> guardDecals =
                PixelVfxMath.buildGroundDecals(clip("warrior_guard"), 18.0, 10f, 64f, -5f, 0f, List.of(), false);
        assertEquals(2, guardDecals.size());
        DecalQuad guardBody = guardDecals.get(0);
        DecalQuad guardCore = guardDecals.get(1);
        assertFalse(guardBody.additive());
        assertTrue(guardCore.additive());
        assertEquals(0.5f, guardBody.u0(), 1e-5f);
        assertEquals(1.0f, guardBody.u1(), 1e-5f);
        assertEquals(0.5f, guardBody.v0Uv(), 1e-5f);
        assertEquals(1.0f, guardBody.v1Uv(), 1e-5f);
        assertEquals(64.03f, guardBody.v0().y(), 1e-4f);
        assertEquals(64.04f, guardCore.v0().y(), 1e-4f);

        // CRACK_IMPACT (tile 1: u=[0.5,1], v=[0,0.5]) at real target for hunter_rapid F30..40 only
        assertTrue(
                PixelVfxMath.buildGroundDecals(clip("hunter_rapid"), 15.0, 0f, 64f, 0f, 0f, List.of(), false)
                        .isEmpty());
        Vec3f targetPos = new Vec3f(12f, 64f, 8f);
        List<DecalQuad> rapidDecals =
                PixelVfxMath.buildGroundDecals(
                        clip("hunter_rapid"), 35.0, 0f, 64f, 0f, 0f, List.of(targetPos), false);
        assertEquals(2, rapidDecals.size());
        assertEquals(0.5f, rapidDecals.get(0).u0(), 1e-5f);
        assertEquals(0.0f, rapidDecals.get(0).v0Uv(), 1e-5f);
        double rapidCenterX =
                0.25
                        * (rapidDecals.get(0).v0().x()
                                + rapidDecals.get(0).v1().x()
                                + rapidDecals.get(0).v2().x()
                                + rapidDecals.get(0).v3().x());
        double rapidCenterZ =
                0.25
                        * (rapidDecals.get(0).v0().z()
                                + rapidDecals.get(0).v1().z()
                                + rapidDecals.get(0).v2().z()
                                + rapidDecals.get(0).v3().z());
        assertEquals(12.0, rapidCenterX, 1e-3);
        assertEquals(8.0, rapidCenterZ, 1e-3);

        // FROST_STAR (tile 2: u=[0,0.5], v=[0.5,1]) for frost skills
        for (String frostId : List.of("mage_frost_nova", "necromancer_frost_scythe", "mage_gravity")) {
            List<DecalQuad> frost =
                    PixelVfxMath.buildGroundDecals(clip(frostId), 20.0, 0f, 64f, 0f, 0f, List.of(), false);
            assertFalse(frost.isEmpty(), frostId);
            assertEquals(0.0f, frost.get(0).u0(), 1e-5f, frostId);
            assertEquals(0.5f, frost.get(0).v0Uv(), 1e-5f, frostId);
        }

        // MAGIC_CIRCLE (tile 0: u=[0,0.5], v=[0,0.5]) for signature circle skills
        for (String circleId :
                List.of(
                        "priest_aegis",
                        "priest_heal",
                        "priest_bloom",
                        "mage_sanctuary",
                        "necromancer_summon",
                        "necromancer_ult",
                        "hunter_ult",
                        "hunter_mark",
                        "hunter_trap")) {
            List<DecalQuad> circle =
                    PixelVfxMath.buildGroundDecals(clip(circleId), 16.0, 0f, 64f, 0f, 0f, List.of(), false);
            assertFalse(circle.isEmpty(), circleId);
            assertEquals(0.0f, circle.get(0).u0(), 1e-5f, circleId);
            assertEquals(0.0f, circle.get(0).v0Uv(), 1e-5f, circleId);
            assertTrue(circle.size() <= PixelVfxMath.MAX_DECAL_QUADS_PER_ACTOR);
        }

        // Patrol P2-5: hunter_trap decal anchors at feet (0, 0) even with a distant target
        List<DecalQuad> trapDecals =
                PixelVfxMath.buildGroundDecals(
                        clip("hunter_trap"), 16.0, 0f, 64f, 0f, 0f, List.of(targetPos), false);
        assertEquals(2, trapDecals.size());
        double trapCenterX =
                0.25 * (trapDecals.get(0).v0().x() + trapDecals.get(0).v1().x()
                        + trapDecals.get(0).v2().x() + trapDecals.get(0).v3().x());
        double trapCenterZ =
                0.25 * (trapDecals.get(0).v0().z() + trapDecals.get(0).v1().z()
                        + trapDecals.get(0).v2().z() + trapDecals.get(0).v3().z());
        assertEquals(0.0, trapCenterX, 1e-3, "hunter_trap decal must anchor at actor feet X");
        assertEquals(0.0, trapCenterZ, 1e-3, "hunter_trap decal must anchor at actor feet Z");

        // Patrol P2-5: hunter_rain decal uses emerald #10B981 CRACK_IMPACT (tile 1) at target
        List<DecalQuad> rainDecals =
                PixelVfxMath.buildGroundDecals(
                        clip("hunter_rain"), 29.0, 0f, 64f, 0f, 0f, List.of(targetPos), false);
        assertEquals(2, rainDecals.size());
        assertEquals(0.5f, rainDecals.get(0).u0(), 1e-5f, "hunter_rain must use CRACK_IMPACT tile 1");
        assertEquals(0.0f, rainDecals.get(0).v0Uv(), 1e-5f);
        assertEquals(0x10B981, rainDecals.get(0).argb() & 0xFFFFFF, "hunter_rain crack must be emerald #10B981");
    }

    @Test
    void buildsAllFourVolumetricMeshTypesWithReduceMotionLodAndHeightGuard() {
        // 1. CRYSTAL_SPIKES
        for (String id : List.of("mage_frost_nova", "warrior_slam", "necromancer_bone_prison", "hunter_trap")) {
            List<MeshQuad> normal =
                    PixelVfxMath.buildVolumetricMeshes(clip(id), 20.0, 0f, 64f, 0f, 0f, List.of(), false);
            List<MeshQuad> reduced =
                    PixelVfxMath.buildVolumetricMeshes(clip(id), 20.0, 0f, 64f, 0f, 0f, List.of(), true);
            assertFalse(normal.isEmpty(), id);
            assertTrue(normal.size() <= PixelVfxMath.MAX_MESH_QUADS_PER_ACTOR, id);
            assertTrue(reduced.size() < normal.size() && reduced.size() <= 128, id);
            assertTrue(normal.stream().anyMatch(q -> !q.additive()), id);
            assertTrue(normal.stream().anyMatch(MeshQuad::additive), id);
        }
        // Patrol P2-5: hunter_trap crystal spikes anchor at feet (0, 0), not distant target
        List<MeshQuad> trapSpikes =
                PixelVfxMath.buildVolumetricMeshes(
                        clip("hunter_trap"), 20.0, 0f, 64f, 0f, 0f, List.of(new Vec3f(12f, 64f, 8f)), false);
        double trapAvgX = trapSpikes.stream().mapToDouble(q -> q.v0().x()).average().orElseThrow();
        double trapAvgZ = trapSpikes.stream().mapToDouble(q -> q.v0().z()).average().orElseThrow();
        assertEquals(0.0, trapAvgX, 0.35, "hunter_trap spikes must anchor at actor feet X");
        assertEquals(0.0, trapAvgZ, 0.35, "hunter_trap spikes must anchor at actor feet Z");

        // 2. SHOCK_SPHERE
        for (String id :
                List.of(
                        "mage_arcane_orb",
                        "mage_gravity",
                        "priest_aegis",
                        "hunter_blast",
                        "necromancer_corpse_burst",
                        "assassin_smoke")) {
            List<MeshQuad> normal =
                    PixelVfxMath.buildVolumetricMeshes(clip(id), 18.0, 0f, 64f, 0f, 0f, List.of(), false);
            List<MeshQuad> reduced =
                    PixelVfxMath.buildVolumetricMeshes(clip(id), 18.0, 0f, 64f, 0f, 0f, List.of(), true);
            assertFalse(normal.isEmpty(), id);
            assertTrue(normal.size() <= PixelVfxMath.MAX_MESH_QUADS_PER_ACTOR, id);
            assertTrue(reduced.size() < normal.size(), id);
        }
        // Visual QA P2 08: SHOCK_SPHERE stays translucent (outer <= 72, inner <= 82) with soft tinted core
        List<MeshQuad> orbMeshes =
                PixelVfxMath.buildVolumetricMeshes(
                        clip("mage_arcane_orb"), 18.0, 0f, 64f, 0f, 0f, List.of(), false);
        for (MeshQuad q : orbMeshes) {
            int a = (q.argb() >>> 24) & 0xFF;
            int rgb = q.argb() & 0xFFFFFF;
            if (q.additive()) {
                assertTrue(a <= 82, "SHOCK_SPHERE inner core alpha must be <= 82, got " + a);
                assertNotEquals(0xFFFFFF, rgb, "SHOCK_SPHERE inner core must not be pure white");
            } else {
                assertTrue(a <= 72, "SHOCK_SPHERE outer shell alpha must be <= 72, got " + a);
            }
        }

        // 3. JUDGMENT_BEAM (tall sky-to-ground column at target)
        Vec3f smiteTarget = new Vec3f(8f, 64f, -6f);
        for (String id :
                List.of(
                        "priest_smite",
                        "priest_ult_evolved",
                        "hunter_ult_evolved",
                        "mage_ult",
                        "mage_ult_evolved")) {
            double sampleFrame = "hunter_ult_evolved".equals(id) ? 38.0 : 22.0;
            List<MeshQuad> normal =
                    PixelVfxMath.buildVolumetricMeshes(
                            clip(id), sampleFrame, 0f, 64f, 0f, 0f, List.of(smiteTarget), false);
            List<MeshQuad> reduced =
                    PixelVfxMath.buildVolumetricMeshes(
                            clip(id), sampleFrame, 0f, 64f, 0f, 0f, List.of(smiteTarget), true);
            assertFalse(normal.isEmpty(), id);
            assertTrue(reduced.size() < normal.size(), id);
            double minY = normal.stream().mapToDouble(q -> Math.min(q.v0().y(), q.v3().y())).min().orElseThrow();
            double maxY = normal.stream().mapToDouble(q -> Math.max(q.v2().y(), q.v3().y())).max().orElseThrow();
            assertTrue(maxY - minY > 5.0, id + " beam height must be tall, span=" + (maxY - minY));
            double avgX = normal.stream().mapToDouble(q -> q.v0().x()).average().orElseThrow();
            assertEquals(8.0, avgX, 0.4, id + " beam should center on target X");
        }
        // Visual QA P1-1: priest_smite JUDGMENT_BEAM uses translucent warm pale gold core #FFF0A8
        List<MeshQuad> smiteBeam =
                PixelVfxMath.buildVolumetricMeshes(
                        clip("priest_smite"), 21.0, 0f, 64f, 0f, 0f, List.of(smiteTarget), false);
        for (MeshQuad q : smiteBeam) {
            int a = (q.argb() >>> 24) & 0xFF;
            int rgb = q.argb() & 0xFFFFFF;
            if (q.additive()) {
                assertEquals(0xFFF0A8, rgb, "JUDGMENT_BEAM inner core must be warm pale gold #FFF0A8");
                assertTrue(a <= 108, "JUDGMENT_BEAM inner core alpha must be <= 108, got " + a);
            } else {
                assertTrue(a <= 88, "JUDGMENT_BEAM outer beam alpha must be <= 88, got " + a);
            }
        }

        // 4. SHIELD_PRISM (warrior_guard: 3 beveled hexagonal plates strictly below head height)
        List<MeshQuad> guardNormal =
                PixelVfxMath.buildVolumetricMeshes(
                        clip("warrior_guard"), 18.0, 0f, 64f, 0f, 0f, List.of(), false);
        List<MeshQuad> guardReduced =
                PixelVfxMath.buildVolumetricMeshes(
                        clip("warrior_guard"), 18.0, 0f, 64f, 0f, 0f, List.of(), true);
        assertEquals(30, guardNormal.size());
        assertEquals(12, guardReduced.size());
        double guardMaxY =
                guardNormal.stream()
                        .mapToDouble(
                                q ->
                                        Math.max(
                                                Math.max(q.v0().y(), q.v1().y()),
                                                Math.max(q.v2().y(), q.v3().y())))
                        .max()
                        .orElseThrow();
        assertTrue(
                guardMaxY < 64.0 + 1.40,
                "Shield prism must stay below player head height, maxY=" + guardMaxY);
    }

    @Test
    void routesRealTargetsAndMultiTargetChainLightningInWorldSpace() {
        MotionTimeline chainClip = clip("mage_chain_lightning");
        Vec3f t0 = new Vec3f(6f, 65f, 4f);
        Vec3f t1 = new Vec3f(11f, 65.5f, 8f);
        Vec3f t2 = new Vec3f(15f, 64.5f, 2f);

        List<TrailQuad> noTarget =
                PixelVfxMath.buildTrailQuads(chainClip, 18.0, 0f, 64f, 0f, 0f, List.of(), false);
        List<TrailQuad> singleTarget =
                PixelVfxMath.buildTrailQuads(chainClip, 18.0, 0f, 64f, 0f, 0f, List.of(t0), false);
        List<TrailQuad> multiTarget =
                PixelVfxMath.buildTrailQuads(
                        chainClip, 18.0, 0f, 64f, 0f, 0f, List.of(t0, t1, t2), false);

        assertFalse(noTarget.isEmpty());
        assertEquals(noTarget.size(), singleTarget.size());
        assertEquals(singleTarget.size() * 3, multiTarget.size());
        assertTrue(hasVertexNear(multiTarget, t0, 0.35), "Chain bolt must touch T0");
        assertTrue(hasVertexNear(multiTarget, t1, 0.35), "Chain bolt must touch T1");
        assertTrue(hasVertexNear(multiTarget, t2, 0.35), "Chain bolt must touch T2");

        // Target-anchored particles resolve directly to T0 regardless of actor yaw
        List<ParticleSprite> targetedParticles =
                PixelVfxMath.buildParticles(
                        chainClip, 15.0, 0f, 64f, 0f, 135f, List.of(t0, t1, t2), false);
        assertTrue(
                targetedParticles.stream()
                        .anyMatch(p -> dist(p.worldPos(), t0) < 0.8),
                "anchor=target particles must spawn at real target T0");

        // Distance beyond MAX_TARGET_DISTANCE (32.0) is clamped cleanly
        Vec3f farTarget = new Vec3f(100f, 64f, 0f);
        List<TrailQuad> clampedTrails =
                PixelVfxMath.buildTrailQuads(
                        chainClip, 18.0, 0f, 64f, 0f, 0f, List.of(farTarget), false);
        double maxX =
                clampedTrails.stream()
                        .mapToDouble(q -> Math.max(q.v0().x(), q.v1().x()))
                        .max()
                        .orElseThrow();
        assertTrue(
                maxX <= PixelVfxMath.MAX_TARGET_DISTANCE + 1.0,
                "Far targets must clamp within MAX_TARGET_DISTANCE, got maxX=" + maxX);
    }

    @Test
    void buildsAfterimageGhostsForMobilitySkillsAndDisablesUnderReduceMotion() {
        for (String id :
                List.of(
                        "hunter_dodge",
                        "hunter_just_dodge",
                        "warrior_dodge",
                        "hunter_backstep",
                        "assassin_shadow_step",
                        "assassin_flurry",
                        "assassin_ult",
                        "assassin_ult_evolved",
                        "mage_blink",
                        "warrior_charge")) {
            assertTrue(PixelVfxMath.supportsAfterimage(clip(id)), "Expected afterimage for " + id);
        }
        assertFalse(PixelVfxMath.supportsAfterimage(clip("hunter_basic_1")));
        assertFalse(PixelVfxMath.supportsAfterimage(clip("warrior_guard")));
        assertFalse(PixelVfxMath.supportsAfterimage(null));

        MotionTimeline dodge = clip("hunter_dodge");
        List<AfterimageGhost> ghosts = PixelVfxMath.buildAfterimages(dodge, 12.0, 0f, false);
        assertEquals(3, ghosts.size());
        assertEquals(0.52f, ghosts.get(0).alpha(), 1e-5f);
        assertEquals(0.36f, ghosts.get(1).alpha(), 1e-5f);
        assertEquals(0.20f, ghosts.get(2).alpha(), 1e-5f);
        assertEquals(-0.85f, ghosts.get(0).offsetZ(), 1e-4f);
        assertEquals(-1.70f, ghosts.get(1).offsetZ(), 1e-4f);
        assertEquals(-2.55f, ghosts.get(2).offsetZ(), 1e-4f);
        assertEquals(9.0, ghosts.get(0).pose().frame(), 1e-5);
        assertEquals(6.0, ghosts.get(1).pose().frame(), 1e-5);
        assertEquals(3.0, ghosts.get(2).pose().frame(), 1e-5);
        // Every ghost pose matches viewer3d.js stabilizeAfterimagePose dampening 1:1
        for (AfterimageGhost g : ghosts) {
            MotionTimelineEvaluator.EvaluatedFrame rawPose =
                    MotionTimelineEvaluator.evaluate(dodge, g.pose().frame());
            assertDampenedAfterimageBone(rawPose, g.pose(), "root", 0.85f, 0.55f);
            assertDampenedAfterimageBone(rawPose, g.pose(), "body", 0.45f, 0.15f);
            assertDampenedAfterimageBone(rawPose, g.pose(), "head", 0.55f, 0.0f);
            assertDampenedAfterimageBone(rawPose, g.pose(), "rightArm", 0.60f, 0.0f);
            assertDampenedAfterimageBone(rawPose, g.pose(), "leftArm", 0.60f, 0.0f);
            assertDampenedAfterimageBone(rawPose, g.pose(), "rightLeg", 0.60f, 0.0f);
            assertDampenedAfterimageBone(rawPose, g.pose(), "leftLeg", 0.60f, 0.0f);
            assertDampenedAfterimageBone(rawPose, g.pose(), "weapon", 0.85f, 0.85f);
        }
        // Verify assassin_shadow_step also emits compact ghosts at 0.85/1.70/2.55
        MotionTimeline shadowStep = clip("assassin_shadow_step");
        List<AfterimageGhost> shadowGhosts =
                PixelVfxMath.buildAfterimages(shadowStep, 12.0, 0f, false);
        assertEquals(3, shadowGhosts.size());
        assertEquals(-0.85f, shadowGhosts.get(0).offsetZ(), 1e-4f);
        assertEquals(-1.70f, shadowGhosts.get(1).offsetZ(), 1e-4f);
        assertEquals(-2.55f, shadowGhosts.get(2).offsetZ(), 1e-4f);
        for (AfterimageGhost g : shadowGhosts) {
            MotionTimelineEvaluator.EvaluatedFrame rawPose =
                    MotionTimelineEvaluator.evaluate(shadowStep, g.pose().frame());
            assertDampenedAfterimageBone(rawPose, g.pose(), "root", 0.85f, 0.55f);
            assertDampenedAfterimageBone(rawPose, g.pose(), "body", 0.45f, 0.15f);
            assertDampenedAfterimageBone(rawPose, g.pose(), "head", 0.55f, 0.0f);
            assertDampenedAfterimageBone(rawPose, g.pose(), "rightArm", 0.60f, 0.0f);
            assertDampenedAfterimageBone(rawPose, g.pose(), "leftArm", 0.60f, 0.0f);
            assertDampenedAfterimageBone(rawPose, g.pose(), "rightLeg", 0.60f, 0.0f);
            assertDampenedAfterimageBone(rawPose, g.pose(), "leftLeg", 0.60f, 0.0f);
        }

        // Stationary flurry ultimates emit 2 lateral flanking shadow clones so center hero stays unobstructed
        for (String flankId : List.of("assassin_ult", "assassin_ult_evolved", "assassin_flurry")) {
            List<AfterimageGhost> flanks = PixelVfxMath.buildAfterimages(clip(flankId), 24.0, 0f, false);
            assertEquals(2, flanks.size(), flankId);
            assertEquals(-1.15f, flanks.get(0).offsetX(), 1e-4f, flankId);
            assertEquals(-0.15f, flanks.get(0).offsetZ(), 1e-4f, flankId);
            assertEquals(0.38f, flanks.get(0).alpha(), 1e-5f, flankId);
            assertEquals(1.15f, flanks.get(1).offsetX(), 1e-4f, flankId);
            assertEquals(-0.15f, flanks.get(1).offsetZ(), 1e-4f, flankId);
            assertEquals(0.30f, flanks.get(1).alpha(), 1e-5f, flankId);
        }
        // Flanking clones rotate cleanly with bodyYawDeg = 90
        List<AfterimageGhost> rotatedFlanks =
                PixelVfxMath.buildAfterimages(clip("assassin_ult_evolved"), 24.0, 90f, false);
        assertEquals(2, rotatedFlanks.size());
        assertEquals(0.15f, rotatedFlanks.get(0).offsetX(), 1e-4f);
        assertEquals(-1.15f, rotatedFlanks.get(0).offsetZ(), 1e-4f);
        assertEquals(0.15f, rotatedFlanks.get(1).offsetX(), 1e-4f);
        assertEquals(1.15f, rotatedFlanks.get(1).offsetZ(), 1e-4f);

        // Backstep trails forward (+Z) opposite backward leap
        List<AfterimageGhost> backstep =
                PixelVfxMath.buildAfterimages(clip("hunter_backstep"), 12.0, 0f, false);
        assertEquals(3, backstep.size());
        assertTrue(backstep.get(0).offsetZ() > 0f);

        // Early frame only emits ghosts with frame - lag >= 0
        List<AfterimageGhost> early = PixelVfxMath.buildAfterimages(dodge, 4.0, 0f, false);
        assertEquals(1, early.size());
        assertEquals(1.0, early.get(0).pose().frame(), 1e-5);

        // reduceMotion disables afterimages completely
        assertTrue(PixelVfxMath.buildAfterimages(dodge, 12.0, 0f, true).isEmpty());
        assertTrue(PixelVfxMath.buildAfterimages(clip("hunter_basic_1"), 12.0, 0f, false).isEmpty());
    }

    @Test
    void buildsBloomHalosAndImpactFlashAndSurvivesNanAndAll108Clips() {
        // Rapid 5th gold finisher burst bloom halos
        List<BloomHalo> rapidHalos =
                PixelVfxMath.buildBloomHalos(
                        clip("hunter_rapid"),
                        35.0,
                        0f,
                        64f,
                        0f,
                        0f,
                        List.of(new Vec3f(0f, 65f, 4f)),
                        false);
        assertFalse(rapidHalos.isEmpty());
        assertTrue(rapidHalos.stream().anyMatch(h -> (h.argb() & 0xFFFFFF) == 0xFDE047));

        // Multi-target chain lightning bloom halos respect reduceMotion cap = 4
        List<Vec3f> sixTargets =
                List.of(
                        new Vec3f(3f, 65f, 3f),
                        new Vec3f(6f, 65f, 5f),
                        new Vec3f(9f, 65f, 2f),
                        new Vec3f(12f, 65f, 6f),
                        new Vec3f(15f, 65f, 4f),
                        new Vec3f(18f, 65f, 7f));
        List<BloomHalo> chainHalos =
                PixelVfxMath.buildBloomHalos(
                        clip("mage_chain_lightning"), 18.0, 0f, 64f, 0f, 0f, sixTargets, false);
        List<BloomHalo> chainReduced =
                PixelVfxMath.buildBloomHalos(
                        clip("mage_chain_lightning"), 18.0, 0f, 64f, 0f, 0f, sixTargets, true);
        assertTrue(chainHalos.size() > 4 && chainHalos.size() <= PixelVfxMath.MAX_BLOOM_HALOS_PER_ACTOR);
        assertTrue(chainReduced.size() <= 4 && !chainReduced.isEmpty());
        // Patrol P2-4: reduceMotion scales rapid-5th & chain-node halo alpha by 0.65
        List<BloomHalo> rapidReduced =
                PixelVfxMath.buildBloomHalos(
                        clip("hunter_rapid"),
                        35.0,
                        0f,
                        64f,
                        0f,
                        0f,
                        List.of(new Vec3f(0f, 65f, 4f)),
                        true);
        int rapidNormA = (rapidHalos.get(0).argb() >>> 24) & 0xFF;
        int rapidRedA = (rapidReduced.get(0).argb() >>> 24) & 0xFF;
        assertTrue(rapidRedA < rapidNormA && rapidRedA <= Math.round(rapidNormA * 0.66), "rapid5th reduceMotion alpha");
        int chainNormA = (chainHalos.get(0).argb() >>> 24) & 0xFF;
        int chainRedA = (chainReduced.get(0).argb() >>> 24) & 0xFF;
        assertTrue(chainRedA < chainNormA && chainRedA <= Math.round(chainNormA * 0.66), "chain reduceMotion alpha");
        // Pure self-dodge clips emit zero floating mid-air bloom halos
        for (String dodgeId : List.of("hunter_dodge", "hunter_just_dodge", "hunter_backstep")) {
            assertTrue(
                    PixelVfxMath.buildBloomHalos(
                                    clip(dodgeId), 10.0, 0f, 64f, 0f, 0f, List.of(), false)
                            .isEmpty(),
                    dodgeId + " must emit zero floating bloom halos");
        }
        // assassin_ult / assassin_ult_evolved tint bloom halos rich crimson #F43F5E
        List<BloomHalo> ultHalos =
                PixelVfxMath.buildBloomHalos(
                        clip("assassin_ult_evolved"), 24.0, 0f, 64f, 0f, 0f, List.of(), false);
        assertFalse(ultHalos.isEmpty());
        for (BloomHalo h : ultHalos) {
            assertEquals(0xF43F5E, h.argb() & 0xFFFFFF, "assassin_ult_evolved halo must be crimson #F43F5E");
        }

        // Screen impact flash: hitstop, heavy hitbox first 3F, cut-in first 3F, off on idle & reduceMotion
        MotionTimeline ult = clip("hunter_ult_evolved");
        ImpactFlash onCutin = PixelVfxMath.evaluateImpactFlash(ult, 2.5, false, false);
        assertTrue(onCutin.alpha() >= 0.08f && onCutin.alpha() <= 0.18f);
        ImpactFlash onHeavyHit = PixelVfxMath.evaluateImpactFlash(ult, 28.5, false, false);
        assertTrue(onHeavyHit.alpha() >= 0.08f && onHeavyHit.alpha() <= 0.18f);
        ImpactFlash onHitstop = PixelVfxMath.evaluateImpactFlash(clip("hunter_basic_1"), 12.0, true, false);
        assertTrue(onHitstop.alpha() >= 0.08f && onHitstop.alpha() <= 0.18f);
        ImpactFlash onRecovery = PixelVfxMath.evaluateImpactFlash(ult, 74.0, false, false);
        assertEquals(0f, onRecovery.alpha(), 1e-6f);
        ImpactFlash reducedFlash = PixelVfxMath.evaluateImpactFlash(ult, 28.5, true, true);
        assertEquals(0f, reducedFlash.alpha(), 1e-6f);

        // NaN / Infinity / null safety
        assertTrue(PixelVfxMath.buildTrailQuads(ult, Double.NaN, Float.NaN, 0f, 0f, Float.NaN, null, false).isEmpty());
        assertTrue(PixelVfxMath.buildParticles(ult, Double.POSITIVE_INFINITY, 0f, 0f, 0f, 0f, null, false).isEmpty());
        assertTrue(PixelVfxMath.buildGroundDecals(ult, Double.NaN, 0f, 0f, 0f, 0f, null, false).isEmpty());
        assertTrue(PixelVfxMath.buildVolumetricMeshes(ult, Double.NaN, 0f, 0f, 0f, 0f, null, false).isEmpty());
        assertTrue(PixelVfxMath.buildAfterimages(clip("hunter_dodge"), Double.NaN, Float.NaN, false).isEmpty());
        assertTrue(PixelVfxMath.buildBloomHalos(ult, Double.NaN, 0f, 0f, 0f, 0f, null, false).isEmpty());
        assertEquals(0f, PixelVfxMath.evaluateImpactFlash(ult, Double.NaN, true, false).alpha(), 1e-6f);

        // Sweep all 108 bundled clips to verify finite geometry & cap invariants everywhere
        for (String id : MotionTimelineLibrary.BUNDLED_CLIP_IDS) {
            MotionTimeline c = clip(id);
            double mid = c.totalFrames() * 0.45;
            List<TrailQuad> tq = PixelVfxMath.buildTrailQuads(c, mid, 0f, 64f, 0f, 35f, List.of(), false);
            List<ParticleSprite> ps = PixelVfxMath.buildParticles(c, mid, 0f, 64f, 0f, 35f, List.of(), false);
            List<DecalQuad> dq = PixelVfxMath.buildGroundDecals(c, mid, 0f, 64f, 0f, 35f, List.of(), false);
            List<MeshQuad> mq = PixelVfxMath.buildVolumetricMeshes(c, mid, 0f, 64f, 0f, 35f, List.of(), false);
            List<BloomHalo> bh = PixelVfxMath.buildBloomHalos(c, mid, 0f, 64f, 0f, 35f, List.of(), false);
            assertTrue(tq.size() <= PixelVfxMath.MAX_TRAIL_QUADS_PER_ACTOR, id);
            assertTrue(dq.size() <= PixelVfxMath.MAX_DECAL_QUADS_PER_ACTOR, id);
            assertTrue(mq.size() <= PixelVfxMath.MAX_MESH_QUADS_PER_ACTOR, id);
            assertTrue(bh.size() <= PixelVfxMath.MAX_BLOOM_HALOS_PER_ACTOR, id);
            for (TrailQuad q : tq) {
                assertFiniteVec(q.v0());
                assertFiniteVec(q.v1());
                assertFiniteVec(q.v2());
                assertFiniteVec(q.v3());
                assertTrue(q.bandIndex() >= 0 && q.bandIndex() <= 3, id);
            }
            for (ParticleSprite p : ps) {
                assertFiniteVec(p.worldPos());
                assertFiniteVec(p.velDir());
                assertTrue(p.atlasIndex() >= 0 && p.atlasIndex() <= 15, id);
            }
            for (DecalQuad q : dq) {
                assertFiniteVec(q.v0());
                assertFiniteVec(q.v1());
                assertFiniteVec(q.v2());
                assertFiniteVec(q.v3());
            }
            for (MeshQuad q : mq) {
                assertFiniteVec(q.v0());
                assertFiniteVec(q.v1());
                assertFiniteVec(q.v2());
                assertFiniteVec(q.v3());
            }
            for (BloomHalo h : bh) {
                assertFiniteVec(h.worldPos());
                assertTrue(Float.isFinite(h.radius()) && h.radius() > 0f, id);
            }
        }
    }

    @Test
    void integratesFca1V2TargetsThroughActorMotionManagerIntoV4Builder() {
        UUID actorId = UUID.randomUUID();
        List<TargetPoint> wireTargets =
                List.of(new TargetPoint(4f, 65f, 3f), new TargetPoint(9f, 65f, 7f));
        byte[] wire =
                CombatActorMotionCodec.encode(
                        ActorMotionPacket.playTargeted(
                                actorId, "mage_chain_lightning", 1.0f, 3, wireTargets));
        ActorMotionPacket decoded = CombatActorMotionCodec.decode(wire);
        assertEquals(wireTargets, decoded.targets());

        List<Vec3f> managerTargets =
                decoded.targets().stream().map(t -> new Vec3f(t.x(), t.y(), t.z())).toList();
        AtomicLong clock = new AtomicLong(1_000_000L);
        ActorMotionManager manager = new ActorMotionManager(clock::get);
        MotionTimeline chainClip = clip(decoded.motionId());
        manager.play(actorId, chainClip, decoded.speed(), decoded.hitstopFrames(), managerTargets);

        ActorSample sample = manager.sample(actorId).orElseThrow();
        assertEquals(managerTargets, sample.targetPoints());
        assertNotEquals(List.of(), sample.targetPoints());

        // Legacy 6-arg ActorSample constructor still compiles & defaults targetPoints to empty
        ActorSample legacySample =
                new ActorSample(
                        chainClip,
                        MotionTimelineEvaluator.evaluate(chainClip, 0.0),
                        0.0,
                        1.0f,
                        false,
                        0f);
        assertEquals(List.of(), legacySample.targetPoints());
    }

    private static int luminance(int argb) {
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return r * 299 + g * 587 + b * 114;
    }

    private static boolean hasVertexNear(List<TrailQuad> quads, Vec3f target, double tol) {
        for (TrailQuad q : quads) {
            if (dist(q.v0(), target) <= tol
                    || dist(q.v1(), target) <= tol
                    || dist(q.v2(), target) <= tol
                    || dist(q.v3(), target) <= tol) {
                return true;
            }
        }
        return false;
    }

    private static double dist(Vec3f a, Vec3f b) {
        double dx = a.x() - b.x();
        double dy = a.y() - b.y();
        double dz = a.z() - b.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static void assertDampenedAfterimageBone(
            MotionTimelineEvaluator.EvaluatedFrame rawPose,
            MotionTimelineEvaluator.EvaluatedFrame ghostPose,
            String boneName,
            float rotScale,
            float posScale) {
        Vec3f rawPos = rawPose.bone(boneName).pos();
        Vec3f ghostPos = ghostPose.bone(boneName).pos();
        assertEquals(rawPos.x() * posScale, ghostPos.x(), 1e-4f, boneName + " pos.x");
        assertEquals(rawPos.y() * posScale, ghostPos.y(), 1e-4f, boneName + " pos.y");
        assertEquals(rawPos.z() * posScale, ghostPos.z(), 1e-4f, boneName + " pos.z");
        Vec3f rawRot = rawPose.bone(boneName).rot();
        Vec3f ghostRot = ghostPose.bone(boneName).rot();
        assertEquals(rawRot.x() * rotScale, ghostRot.x(), 1e-4f, boneName + " rot.x");
        assertEquals(rawRot.y() * rotScale, ghostRot.y(), 1e-4f, boneName + " rot.y");
        assertEquals(rawRot.z() * rotScale, ghostRot.z(), 1e-4f, boneName + " rot.z");
    }

    private static void assertFiniteVec(Vec3f v) {
        assertTrue(Float.isFinite(v.x()) && Float.isFinite(v.y()) && Float.isFinite(v.z()));
    }
}
