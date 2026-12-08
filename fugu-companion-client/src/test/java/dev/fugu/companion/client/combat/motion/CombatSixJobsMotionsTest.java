package dev.fugu.companion.client.combat.motion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.motion.MotionTimeline.BoneKeyframe;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CameraEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.HitboxEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.AfterimageGhost;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.BloomHalo;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.DecalQuad;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ImpactFlash;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.MeshQuad;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ParticleSprite;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.TrailQuad;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

final class CombatSixJobsMotionsTest {
    private static final List<String> SIX_JOBS =
            List.of("hunter", "warrior", "mage", "assassin", "priest", "necromancer");
    private static final List<String> CORE_SUFFIXES =
            List.of(
                    "_basic_1",
                    "_basic_2",
                    "_basic_3",
                    "_heavy",
                    "_heavy_combo",
                    "_dodge",
                    "_just_dodge",
                    "_dash_attack",
                    "_plunge");
    private static final Set<String> VALID_CAMERA_MODES =
            Set.of(
                    "hero_closeup",
                    "dramatic_front",
                    "orbit_slash",
                    "overhead_drop",
                    "side_dash",
                    "low_hero");

    @Test
    void loadsAll108BundledClipsWith18PerJobAndValidV2Evaluations() {
        MotionTimelineLibrary library = new MotionTimelineLibrary();
        assertEquals(108, MotionTimelineLibrary.BUNDLED_CLIP_IDS.size());
        assertEquals(108, library.all().size());
        assertEquals(108, Set.copyOf(MotionTimelineLibrary.BUNDLED_CLIP_IDS).size());

        Map<String, Integer> countsByJob = new LinkedHashMap<>();
        for (String job : SIX_JOBS) {
            countsByJob.put(job, 0);
        }

        int clipsWithRootMove = 0;
        int clipsWithElbows = 0;
        int clipsWithKnees = 0;
        int clipsWithRollDelta = 0;
        int clipsWithRootSpaceWeapon = 0;
        int clipsWithLeftWeaponMotion = 0;
        int ultCount = 0;
        int plungeCount = 0;
        List<Vec3f> sampleTargets = List.of(new Vec3f(0f, 65f, 3.2f));

        for (String id : MotionTimelineLibrary.BUNDLED_CLIP_IDS) {
            MotionTimeline clip =
                    library.get(id)
                            .orElseThrow(() -> new AssertionError("Missing bundled clip: " + id));
            assertEquals(id, clip.id());
            assertEquals(60, clip.fps(), "Expected 60fps in " + id);
            assertTrue(
                    clip.keyFrames().size() >= 14,
                    "Expected >= 14 keyFrames in " + id + ", got " + clip.keyFrames().size());

            String job = clip.job().toLowerCase(Locale.ROOT);
            assertTrue(countsByJob.containsKey(job), "Unexpected job '" + job + "' in clip " + id);
            assertTrue(id.startsWith(job + "_"), "Clip id '" + id + "' must match job '" + job + "'");
            countsByJob.put(job, countsByJob.get(job) + 1);

            // Verify all 13 canonical bones exist with >= 14 keyframes and valid V2 bounds
            assertEquals(13, MotionTimeline.BONE_NAMES.size());
            for (String bone : MotionTimeline.BONE_NAMES) {
                List<BoneKeyframe> track = clip.bones().get(bone);
                assertNotNull(track, "Missing bone track '" + bone + "' in " + id);
                assertTrue(
                        track.size() >= 14,
                        "Expected >= 14 keyframes for bone '" + bone + "' in " + id + ", got " + track.size());
                for (BoneKeyframe kf : track) {
                    assertFiniteVec(kf.pos(), id, bone, kf.frame());
                    assertFiniteVec(kf.rot(), id, bone, kf.frame());
                    assertFiniteVec(kf.scale(), id, bone, kf.frame());
                    if ("rightForearm".equals(bone) || "leftForearm".equals(bone)) {
                        assertTrue(
                                kf.rot().x() <= 15.001f,
                                "Elbow hyperextension > 15 deg in " + id + "." + bone + "@F" + kf.frame());
                    }
                    if ("rightShin".equals(bone) || "leftShin".equals(bone)) {
                        assertTrue(
                                kf.rot().x() >= -10.001f,
                                "Knee hyperextension < -10 deg in " + id + "." + bone + "@F" + kf.frame());
                    }
                    if ("root".equals(bone)) {
                        assertTrue(
                                Math.abs(kf.pos().x()) <= 3.201f
                                        && Math.abs(kf.pos().y()) <= 3.201f
                                        && Math.abs(kf.pos().z()) <= 3.201f,
                                "root pos out of [-3.2, 3.2] in " + id + "@F" + kf.frame());
                    }
                }
            }

            if (clip.bones().get("root").stream().anyMatch(k -> isNonZero(k.pos()))) {
                clipsWithRootMove++;
            }
            if (clip.bones().get("rightForearm").stream().anyMatch(k -> k.rot().x() < -10f)
                    || clip.bones().get("leftForearm").stream().anyMatch(k -> k.rot().x() < -10f)) {
                clipsWithElbows++;
            }
            if (clip.bones().get("rightShin").stream().anyMatch(k -> k.rot().x() > 10f)
                    || clip.bones().get("leftShin").stream().anyMatch(k -> k.rot().x() > 10f)) {
                clipsWithKnees++;
            }
            if (clip.camera().stream().anyMatch(c -> Math.abs(c.rollDelta()) > 1e-4f)) {
                clipsWithRollDelta++;
            }
            for (CameraEvent cam : clip.camera()) {
                assertTrue(
                        Math.abs(cam.rollDelta()) <= 45.001f,
                        "Camera rollDelta out of [-45, 45] in " + id + ": " + cam.rollDelta());
            }
            if (clip.bones().get("weapon").stream()
                            .anyMatch(k -> MotionTimeline.SPACE_ROOT.equals(k.space()))
                    || clip.bones().get("leftWeapon").stream()
                            .anyMatch(k -> MotionTimeline.SPACE_ROOT.equals(k.space()))) {
                clipsWithRootSpaceWeapon++;
            }
            if (clip.bones().get("leftWeapon").stream()
                    .anyMatch(k -> isNonZero(k.pos()) || isNonZero(k.rot()) || !isUnitScale(k.scale()))) {
                clipsWithLeftWeaponMotion++;
            }

            int maxHitstop =
                    clip.hitboxes().stream().mapToInt(HitboxEvent::hitstopFrames).max().orElse(0);
            if (id.endsWith("_plunge")) {
                plungeCount++;
                assertTrue(
                        maxHitstop >= 8,
                        "Plunge clip must have hitstopFrames >= 8: " + id + " (got " + maxHitstop + ")");
            }
            if (id.endsWith("_ult") || id.endsWith("_ult_evolved")) {
                ultCount++;
                assertFalse(
                        clip.cutin().isEmpty(),
                        "Ult clip must contain non-empty cutin event: " + id);
                CutinEvent primaryCutin = clip.cutin().get(0);
                assertFalse(
                        primaryCutin.title().isBlank(),
                        "Ult cutin title must not be blank: " + id);
                assertTrue(
                        VALID_CAMERA_MODES.contains(primaryCutin.cameraMode()),
                        "Ult cutin must define valid V2 cameraMode in " + id + ", got '" + primaryCutin.cameraMode() + "'");
                assertTrue(
                        maxHitstop >= 8,
                        "Ult clip must have hitstopFrames >= 8: " + id + " (got " + maxHitstop + ")");
            }

            // Clean MotionTimelineEvaluator + PixelVfxMath evaluation across start/mid/end
            double[] frames = {0.0, clip.totalFrames() * 0.45, clip.totalFrames()};
            for (double frame : frames) {
                EvaluatedFrame evaluated = MotionTimelineEvaluator.evaluate(clip, frame);
                assertNotNull(evaluated, "EvaluatedFrame null for " + id + " at frame " + frame);
                assertNotNull(evaluated.bones());
                assertNotNull(evaluated.activeTrails());
                assertNotNull(evaluated.activeParticles());
                assertNotNull(evaluated.activeHitboxes());
                assertNotNull(evaluated.activeCutins());
                assertTrue(Float.isFinite(evaluated.camera().rollDelta()), "Non-finite camera roll in " + id);
                for (String bone : MotionTimeline.BONE_NAMES) {
                    BonePose pose = evaluated.bone(bone);
                    assertFiniteVec(pose.pos(), id, bone, frame);
                    assertFiniteVec(pose.rot(), id, bone, frame);
                    assertFiniteVec(pose.scale(), id, bone, frame);
                }

                List<TrailQuad> trails =
                        PixelVfxMath.buildTrailQuads(clip, frame, 0f, 64f, 0f, 30f, sampleTargets, false);
                List<ParticleSprite> particles =
                        PixelVfxMath.buildParticles(clip, frame, 0f, 64f, 0f, 30f, sampleTargets, false);
                List<DecalQuad> decals =
                        PixelVfxMath.buildGroundDecals(clip, frame, 0f, 64f, 0f, 30f, sampleTargets, false);
                List<MeshQuad> meshes =
                        PixelVfxMath.buildVolumetricMeshes(clip, frame, 0f, 64f, 0f, 30f, sampleTargets, false);
                List<BloomHalo> halos =
                        PixelVfxMath.buildBloomHalos(clip, frame, 0f, 64f, 0f, 30f, sampleTargets, false);
                List<AfterimageGhost> ghosts = PixelVfxMath.buildAfterimages(clip, frame, 30f, false);
                ImpactFlash flash = PixelVfxMath.evaluateImpactFlash(clip, frame, false, false);

                assertTrue(trails.size() <= PixelVfxMath.MAX_TRAIL_QUADS_PER_ACTOR, id);
                assertTrue(decals.size() <= PixelVfxMath.MAX_DECAL_QUADS_PER_ACTOR, id);
                assertTrue(meshes.size() <= PixelVfxMath.MAX_MESH_QUADS_PER_ACTOR, id);
                assertTrue(halos.size() <= PixelVfxMath.MAX_BLOOM_HALOS_PER_ACTOR, id);
                assertTrue(Float.isFinite(flash.alpha()) && flash.alpha() >= 0f && flash.alpha() <= 1f, id);
                for (TrailQuad q : trails) {
                    assertFiniteVec(q.v0(), id, "trail.v0", frame);
                    assertFiniteVec(q.v1(), id, "trail.v1", frame);
                    assertFiniteVec(q.v2(), id, "trail.v2", frame);
                    assertFiniteVec(q.v3(), id, "trail.v3", frame);
                }
                for (ParticleSprite p : particles) {
                    assertFiniteVec(p.worldPos(), id, "particle.pos", frame);
                    assertFiniteVec(p.velDir(), id, "particle.vel", frame);
                }
                for (DecalQuad q : decals) {
                    assertFiniteVec(q.v0(), id, "decal.v0", frame);
                    assertFiniteVec(q.v2(), id, "decal.v2", frame);
                }
                for (MeshQuad q : meshes) {
                    assertFiniteVec(q.v0(), id, "mesh.v0", frame);
                    assertFiniteVec(q.v2(), id, "mesh.v2", frame);
                }
                for (BloomHalo h : halos) {
                    assertFiniteVec(h.worldPos(), id, "halo.pos", frame);
                    assertTrue(Float.isFinite(h.radius()) && h.radius() > 0f, id);
                }
                for (AfterimageGhost g : ghosts) {
                    assertNotNull(g.pose(), id + " ghost.pose null at " + frame);
                    assertTrue(
                            Float.isFinite(g.offsetX())
                                    && Float.isFinite(g.offsetY())
                                    && Float.isFinite(g.offsetZ()),
                            id + " ghost offset not finite at " + frame);
                    assertTrue(Float.isFinite(g.alpha()) && g.alpha() >= 0f && g.alpha() <= 1f, id);
                }
            }
        }

        // Verify V2 feature coverage across the full 108-clip roster
        assertEquals(6, plungeCount, "Expected 6 plunge clips across 6 jobs");
        assertEquals(12, ultCount, "Expected 12 ult/ult_evolved clips across 6 jobs");
        assertEquals(108, clipsWithRootMove, "All 108 clips must animate root displacement");
        assertEquals(108, clipsWithElbows, "All 108 clips must articulate elbow bend (< -10 deg)");
        assertEquals(108, clipsWithKnees, "All 108 clips must articulate knee bend (> 10 deg)");
        assertEquals(108, clipsWithRollDelta, "All 108 clips must author camera rollDelta");
        assertTrue(
                clipsWithRootSpaceWeapon >= 20,
                "Expected >= 20 clips using space=\"root\" detached weapons, got " + clipsWithRootSpaceWeapon);
        assertTrue(
                clipsWithLeftWeaponMotion >= 50,
                "Expected >= 50 clips using leftWeapon animation, got " + clipsWithLeftWeaponMotion);

        for (String job : SIX_JOBS) {
            assertEquals(18, countsByJob.get(job), "Expected 18 clips for job " + job);
            for (String coreSuffix : CORE_SUFFIXES) {
                assertTrue(
                        library.get(job + coreSuffix).isPresent(),
                        "Missing core clip " + job + coreSuffix);
            }
            assertTrue(library.get(job + "_ult").isPresent(), "Missing ult clip for " + job);
            assertTrue(
                    library.get(job + "_ult_evolved").isPresent(),
                    "Missing evolved ult clip for " + job);
        }
    }

    @Test
    void all108BundledJsonResourcesMatchCombatStudioMotionsSha256()
            throws IOException, NoSuchAlgorithmException {
        Path studioDir = locateStudioMotionsDir();
        if (studioDir == null) {
            // Outside full repo checkout (e.g. standalone jar test)
            return;
        }
        List<String> studioJsonNames;
        try (Stream<Path> stream = Files.list(studioDir)) {
            studioJsonNames =
                    stream.filter(Files::isRegularFile)
                            .map(p -> p.getFileName().toString())
                            .filter(name -> name.endsWith(".json"))
                            .sorted()
                            .toList();
        }
        assertEquals(108, studioJsonNames.size(), "Expected exactly 108 studio motion JSON files");

        for (String id : MotionTimelineLibrary.BUNDLED_CLIP_IDS) {
            String resourcePath = MotionTimelineLibrary.BUNDLED_RESOURCE_PREFIX + id + ".json";
            byte[] bundledBytes;
            try (InputStream in = MotionTimelineLibrary.class.getResourceAsStream(resourcePath)) {
                assertNotNull(in, "Missing classpath resource: " + resourcePath);
                bundledBytes = in.readAllBytes();
            }
            Path studioFile = studioDir.resolve(id + ".json");
            assertTrue(Files.isRegularFile(studioFile), "Missing studio motion file: " + studioFile);
            byte[] studioBytes = Files.readAllBytes(studioFile);
            assertEquals(
                    sha256Hex(studioBytes),
                    sha256Hex(bundledBytes),
                    "SHA-256 mismatch between studio and bundled motion JSON: " + id);
        }
    }

    private static Path locateStudioMotionsDir() {
        List<Path> candidates =
                List.of(
                        Path.of("distribution", "combat-studio", "motions"),
                        Path.of("..", "distribution", "combat-studio", "motions"));
        for (Path candidate : candidates) {
            Path normalized = candidate.toAbsolutePath().normalize();
            if (Files.isDirectory(normalized)) {
                return normalized;
            }
        }
        return null;
    }

    private static String sha256Hex(byte[] bytes) throws NoSuchAlgorithmException {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        return HexFormat.of().formatHex(digest);
    }

    private static boolean isNonZero(Vec3f v) {
        return Math.abs(v.x()) > 1e-4f || Math.abs(v.y()) > 1e-4f || Math.abs(v.z()) > 1e-4f;
    }

    private static boolean isUnitScale(Vec3f v) {
        return Math.abs(v.x() - 1f) <= 1e-4f
                && Math.abs(v.y() - 1f) <= 1e-4f
                && Math.abs(v.z() - 1f) <= 1e-4f;
    }

    private static void assertFiniteVec(
            MotionTimeline.Vec3f vec, String clipId, String bone, double frame) {
        assertTrue(Float.isFinite(vec.x()), clipId + " " + bone + " x not finite at " + frame);
        assertTrue(Float.isFinite(vec.y()), clipId + " " + bone + " y not finite at " + frame);
        assertTrue(Float.isFinite(vec.z()), clipId + " " + bone + " z not finite at " + frame);
    }
}
