package dev.fugu.companion.client.combat.motion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.MeshQuad;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ParticleSprite;
import dev.fugu.companion.client.combat.motion.SignatureVfxMath.SignatureVfxResult;
import java.util.List;
import org.junit.jupiter.api.Test;

final class SignatureVfxMathTest {
    private static final MotionTimelineLibrary LIBRARY = new MotionTimelineLibrary();

    @Test
    void generatesDistinctFiniteSignatureVfxForAllSixJobsWithinCaps() {
        String[] signatureClips = {
            "warrior_guard",
            "warrior_warcry",
            "assassin_flurry",
            "assassin_venom",
            "mage_fireball",
            "mage_chain_lightning",
            "priest_heal",
            "priest_ult",
            "necromancer_summon",
            "necromancer_bone_prison",
            "hunter_rapid",
            "hunter_rain"
        };
        List<Vec3f> targets = List.of(new Vec3f(10.0f, 64.0f, 13.0f), new Vec3f(12.5f, 64.0f, 14.0f));

        for (String clipId : signatureClips) {
            MotionTimeline clip = LIBRARY.get(clipId).orElseThrow();
            double sampleFrame = sampleActiveFrame(clip);
            SignatureVfxResult full =
                    SignatureVfxMath.buildSignatureVfx(
                            clip, sampleFrame, 10.0f, 64.0f, 10.0f, 15.0f, targets, VfxDensity.FULL, false);

            assertFalse(full.meshes().isEmpty(), clipId + " should emit 3D signature meshes");
            assertFalse(full.particles().isEmpty(), clipId + " should emit signature particles");
            assertTrue(full.meshes().size() <= SignatureVfxMath.MAX_MESH_QUADS_PER_ACTOR, clipId + " mesh cap");
            assertTrue(full.particles().size() <= SignatureVfxMath.MAX_PARTICLES_PER_ACTOR, clipId + " particle cap");
            assertAllFinite(full);

            // Deterministic repeat check
            SignatureVfxResult repeat =
                    SignatureVfxMath.buildSignatureVfx(
                            clip, sampleFrame, 10.0f, 64.0f, 10.0f, 15.0f, targets, VfxDensity.FULL, false);
            assertEquals(full, repeat, clipId + " must be deterministic");
        }
    }

    @Test
    void respectsDensityGatingAndReduceMotionCaps() {
        MotionTimeline clip = LIBRARY.get("warrior_guard").orElseThrow();
        double frame = sampleActiveFrame(clip);

        SignatureVfxResult low =
                SignatureVfxMath.buildSignatureVfx(
                        clip, frame, 0f, 64f, 0f, 0f, List.of(), VfxDensity.LOW, false);
        assertTrue(low.meshes().isEmpty());
        assertTrue(low.particles().isEmpty());

        SignatureVfxResult clean =
                SignatureVfxMath.buildSignatureVfx(
                        clip, frame, 0f, 64f, 0f, 0f, List.of(), VfxDensity.CLEAN, false);
        SignatureVfxResult full =
                SignatureVfxMath.buildSignatureVfx(
                        clip, frame, 0f, 64f, 0f, 0f, List.of(), VfxDensity.FULL, false);
        assertFalse(clean.meshes().isEmpty());
        assertTrue(clean.meshes().size() <= SignatureVfxMath.CLEAN_MESH_QUADS_CAP);
        assertTrue(clean.particles().size() <= SignatureVfxMath.CLEAN_PARTICLES_CAP);
        assertTrue(clean.meshes().size() <= full.meshes().size());

        // CLEAN scales alpha down (~0.72f) relative to FULL
        int cleanAlpha = (clean.meshes().get(0).argb() >>> 24) & 0xFF;
        int fullAlpha = (full.meshes().get(0).argb() >>> 24) & 0xFF;
        assertTrue(cleanAlpha < fullAlpha, "CLEAN alpha should be crisp and lower than FULL");

        SignatureVfxResult reduced =
                SignatureVfxMath.buildSignatureVfx(
                        clip, frame, 0f, 64f, 0f, 0f, List.of(), VfxDensity.FULL, true);
        assertFalse(reduced.meshes().isEmpty());
        assertTrue(reduced.meshes().size() < full.meshes().size(), "reduceMotion should reduce geometry");
        assertTrue(reduced.particles().size() <= full.particles().size());
        assertAllFinite(reduced);
    }

    @Test
    void warriorRicochetSparksStayOutsideDomeAndAwayFromHelmet() {
        MotionTimeline guard = LIBRARY.get("warrior_guard").orElseThrow();
        SignatureVfxResult res =
                SignatureVfxMath.buildSignatureVfx(
                        guard, sampleActiveFrame(guard), 0f, 0f, 0f, 0f, List.of(), VfxDensity.FULL, false);
        assertFalse(res.particles().isEmpty());
        for (ParticleSprite p : res.particles()) {
            // Guard dome sits at z=+0.42 + 1.12 = +1.54 forward; sparks must remain strictly forward of torso/helmet
            assertTrue(p.worldPos().z() > 1.2f, "Spark escaped toward actor helmet: z=" + p.worldPos().z());
        }
    }

    @Test
    void handlesInvalidInputsAndClampsFarTargets() {
        MotionTimeline mage = LIBRARY.get("mage_fireball").orElseThrow();
        assertEquals(SignatureVfxResult.EMPTY, SignatureVfxMath.buildSignatureVfx(null, 5.0, 0f, 0f, 0f, 0f, false));
        assertEquals(SignatureVfxResult.EMPTY, SignatureVfxMath.buildSignatureVfx(mage, -1.0, 0f, 0f, 0f, 0f, false));
        assertEquals(SignatureVfxResult.EMPTY, SignatureVfxMath.buildSignatureVfx(mage, Double.NaN, 0f, 0f, 0f, 0f, false));

        SignatureVfxResult farTarget =
                SignatureVfxMath.buildSignatureVfx(
                        mage,
                        sampleActiveFrame(mage),
                        0f,
                        64f,
                        0f,
                        0f,
                        List.of(new Vec3f(5000f, 64f, 0f), new Vec3f(Float.NaN, 0f, 0f)),
                        VfxDensity.FULL,
                        false);
        assertAllFinite(farTarget);
        for (MeshQuad q : farTarget.meshes()) {
            assertTrue(Math.abs(q.v0().x()) < 50.0f, "Far target must be clamped within MAX_TARGET_DISTANCE");
        }
    }

    private static double sampleActiveFrame(MotionTimeline clip) {
        if (!clip.hitboxes().isEmpty()) {
            return clip.hitboxes().get(0).startFrame() + 1.5;
        }
        return Math.max(3.0, clip.totalFrames() * 0.45);
    }

    private static void assertAllFinite(SignatureVfxResult res) {
        for (MeshQuad q : res.meshes()) {
            assertFiniteVec(q.v0());
            assertFiniteVec(q.v1());
            assertFiniteVec(q.v2());
            assertFiniteVec(q.v3());
        }
        for (ParticleSprite p : res.particles()) {
            assertFiniteVec(p.worldPos());
            assertFiniteVec(p.velDir());
            assertTrue(Float.isFinite(p.size()) && p.size() > 0f);
            assertTrue(Float.isFinite(p.rotRad()));
            assertTrue(Float.isFinite(p.stretch()));
        }
    }

    private static void assertFiniteVec(Vec3f v) {
        assertTrue(Float.isFinite(v.x()) && Float.isFinite(v.y()) && Float.isFinite(v.z()));
    }
}
