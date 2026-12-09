package dev.fugu.companion.client.boss;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.boss.AshvaldSkeletonMath.BoneId;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.EvaluatedSkeleton;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AshvaldSkeletonAndMotionTest {

    @Test
    void evaluates25BoneHierarchyWithExactDimensionsAndGreatswordLength() {
        assertEquals(25, BoneId.values().length);
        EvaluatedSkeleton rest = AshvaldSkeletonMath.evaluate(Map.of());

        // Head pivot sits at y=3.50m (crown adds 0.40m -> 3.90m total height)
        assertEquals(3.50f, rest.position(BoneId.HEAD).y(), 1e-4f);
        // Feet pivots at y=0.15m (boots sole reaches y=0.0m)
        assertEquals(0.15f, rest.position(BoneId.L_FOOT).y(), 1e-4f);
        assertEquals(0.15f, rest.position(BoneId.R_FOOT).y(), 1e-4f);

        // Greatsword pommel-to-tip distance must be invariant at 6.40m
        float swordLen = rest.swordPommel().distanceTo(rest.swordTip());
        assertEquals(AshvaldSkeletonMath.GREATSWORD_LENGTH_METERS, swordLen, 1e-4f);
    }

    @Test
    void allTenMotionClipsEvaluateCleanlyAt144FpsAndPreserveSwordLength() {
        for (int motionId = 0; motionId < BossRenderSnapshot.MOTION_COUNT; motionId++) {
            for (int step = 0; step <= 20; step++) {
                float p = step / 20.0f;
                int phase = motionId >= BossRenderSnapshot.MOTION_PHASE2_IGNITE ? 2 : 1;
                var sample = AshvaldMotionLibrary.evaluate(motionId, p, phase);
                assertEquals(motionId, sample.motionId());
                assertEquals(BoneId.values().length, sample.bonePoses().size());

                EvaluatedSkeleton skel = AshvaldSkeletonMath.evaluate(sample.bonePoses(), 45.0f);
                assertEquals(
                        AshvaldSkeletonMath.GREATSWORD_LENGTH_METERS,
                        skel.swordPommel().distanceTo(skel.swordTip()),
                        1e-3f,
                        "Sword length drifted in motion " + motionId + " at p=" + p);
                assertTrue(Float.isFinite(skel.swordTip().x()));
                assertTrue(Float.isFinite(skel.swordTip().y()));
                assertTrue(Float.isFinite(skel.swordTip().z()));
            }
        }
    }

    @Test
    void delayedCleaveAndSkyMeteorExhibitNonlinearWeightAndArc() {
        // Delayed cleave: windup/delay is quiet, release window triggers slashActive & high wind
        var delayHold = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.50f, 1);
        var cleaveSnap = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.65f, 1);
        assertFalse(delayHold.slashActive());
        assertTrue(cleaveSnap.slashActive());
        assertTrue(cleaveSnap.swordWindForce() > delayHold.swordWindForce());

        // Sky meteor slam: apex root Y rises above 5m, then slams back to 0
        var apex = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_SKY_METEOR_SLAM, 0.50f, 2);
        var landed = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_SKY_METEOR_SLAM, 0.70f, 2);
        EvaluatedSkeleton apexSkel = AshvaldSkeletonMath.evaluate(apex.bonePoses());
        EvaluatedSkeleton landSkel = AshvaldSkeletonMath.evaluate(landed.bonePoses());
        assertTrue(apexSkel.position(BoneId.ROOT).y() > 5.5f);
        assertEquals(0.0f, landSkel.position(BoneId.ROOT).y(), 1e-3f);

        // Phase 2 ignite wave progresses from 0 -> 1
        var igniteStart = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_PHASE2_IGNITE, 0.15f, 2);
        var igniteMid = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_PHASE2_IGNITE, 0.55f, 2);
        var igniteEnd = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_PHASE2_IGNITE, 0.90f, 2);
        assertEquals(0.0f, igniteStart.ignitionWaveProgress(), 1e-5f);
        assertTrue(igniteMid.ignitionWaveProgress() > 0.1f && igniteMid.ignitionWaveProgress() < 1.0f);
        assertEquals(1.0f, igniteEnd.ignitionWaveProgress(), 1e-5f);
    }
}
