package dev.fugu.companion.client.combat.motion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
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
                    "_just_dodge");

    @Test
    void loadsAll96BundledClipsWith16PerJobAndValidEvaluations() {
        MotionTimelineLibrary library = new MotionTimelineLibrary();
        assertEquals(96, MotionTimelineLibrary.BUNDLED_CLIP_IDS.size());
        assertEquals(96, library.all().size());
        assertEquals(96, Set.copyOf(MotionTimelineLibrary.BUNDLED_CLIP_IDS).size());

        Map<String, Integer> countsByJob = new LinkedHashMap<>();
        for (String job : SIX_JOBS) {
            countsByJob.put(job, 0);
        }

        for (String id : MotionTimelineLibrary.BUNDLED_CLIP_IDS) {
            MotionTimeline clip =
                    library.get(id)
                            .orElseThrow(() -> new AssertionError("Missing bundled clip: " + id));
            assertEquals(id, clip.id());
            String job = clip.job().toLowerCase(Locale.ROOT);
            assertTrue(countsByJob.containsKey(job), "Unexpected job '" + job + "' in clip " + id);
            assertTrue(id.startsWith(job + "_"), "Clip id '" + id + "' must match job '" + job + "'");
            countsByJob.put(job, countsByJob.get(job) + 1);

            if (id.endsWith("_ult") || id.endsWith("_ult_evolved")) {
                assertFalse(
                        clip.cutin().isEmpty(),
                        "Ult clip must contain non-empty cutin event: " + id);
                assertFalse(
                        clip.cutin().get(0).title().isBlank(),
                        "Ult cutin title must not be blank: " + id);
            }

            double[] frames = {0.0, clip.totalFrames() / 2.0, clip.totalFrames()};
            for (double frame : frames) {
                EvaluatedFrame evaluated = MotionTimelineEvaluator.evaluate(clip, frame);
                assertNotNull(evaluated, "EvaluatedFrame null for " + id + " at frame " + frame);
                assertNotNull(evaluated.bones());
                assertNotNull(evaluated.activeTrails());
                assertNotNull(evaluated.activeParticles());
                assertNotNull(evaluated.activeHitboxes());
                assertNotNull(evaluated.activeCutins());
                for (String bone : MotionTimeline.BONE_NAMES) {
                    BonePose pose = evaluated.bone(bone);
                    assertFiniteVec(pose.pos(), id, bone, frame);
                    assertFiniteVec(pose.rot(), id, bone, frame);
                }
            }
        }

        for (String job : SIX_JOBS) {
            assertEquals(16, countsByJob.get(job), "Expected 16 clips for job " + job);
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
    void all96BundledJsonResourcesMatchCombatStudioMotionsSha256()
            throws IOException, NoSuchAlgorithmException {
        Path studioDir = locateStudioMotionsDir();
        if (studioDir == null) {
            // Outside full repo checkout (e.g. standalone jar test)
            return;
        }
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

    private static void assertFiniteVec(
            MotionTimeline.Vec3f vec, String clipId, String bone, double frame) {
        assertTrue(Float.isFinite(vec.x()), clipId + " " + bone + " x not finite at " + frame);
        assertTrue(Float.isFinite(vec.y()), clipId + " " + bone + " y not finite at " + frame);
        assertTrue(Float.isFinite(vec.z()), clipId + " " + bone + " z not finite at " + frame);
    }
}
