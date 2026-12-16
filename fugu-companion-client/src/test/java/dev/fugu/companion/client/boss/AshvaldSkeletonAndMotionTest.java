package dev.fugu.companion.client.boss;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.boss.AshvaldSkeletonMath.BoneId;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.EvaluatedSkeleton;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.Vec3f;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AshvaldSkeletonAndMotionTest {

    private static EvaluatedSkeleton skeletonAt(int motionId, float p, int phase) {
        var sample = AshvaldMotionLibrary.evaluate(motionId, p, phase);
        return AshvaldSkeletonMath.evaluate(sample.bonePoses());
    }

    private static Vec3f tipAt(int motionId, float p, int phase) {
        return skeletonAt(motionId, p, phase).swordTip();
    }

    @Test
    void evaluates25BoneHierarchyWithExactDimensionsAndGreatswordLength() {
        assertEquals(25, BoneId.values().length);
        assertEquals(4.20f, AshvaldSkeletonMath.TOTAL_HEIGHT_METERS, 1e-4f);
        assertEquals(6.20f, AshvaldSkeletonMath.GREATSWORD_LENGTH_METERS, 1e-4f);
        assertEquals(-1.05f, AshvaldSkeletonMath.SWORD_POMMEL_LOCAL_Z, 1e-4f);
        assertEquals(0.35f, AshvaldSkeletonMath.SWORD_GUARD_LOCAL_Z, 1e-4f);
        assertEquals(5.15f, AshvaldSkeletonMath.SWORD_TIP_LOCAL_Z, 1e-4f);

        EvaluatedSkeleton rest = AshvaldSkeletonMath.evaluate(Map.of());

        // Head pivot sits at y=3.56m (crown adds 0.64m -> 4.20m total height)
        assertEquals(3.56f, rest.position(BoneId.HEAD).y(), 1e-4f);
        // Feet pivots at y=0.14m (boots sole reaches y=0.0m)
        assertEquals(0.14f, rest.position(BoneId.L_FOOT).y(), 1e-4f);
        assertEquals(0.14f, rest.position(BoneId.R_FOOT).y(), 1e-4f);

        // Greatsword pommel-to-tip distance must be invariant at 6.20m
        float swordLen = rest.swordPommel().distanceTo(rest.swordTip());
        assertEquals(AshvaldSkeletonMath.GREATSWORD_LENGTH_METERS, swordLen, 1e-4f);
        assertEquals(6.20f, swordLen, 1e-4f);
    }

    @Test
    void idleShoulderCarryKeepsGreatswordHighAndTipOutOfTheGround() {
        // Right-shoulder carry: the blade towers behind the shoulder for the whole breath cycle.
        for (int step = 0; step <= 40; step++) {
            float p = step / 40.0f;
            EvaluatedSkeleton skel = skeletonAt(BossRenderSnapshot.MOTION_IDLE, p, 1);
            assertTrue(skel.swordTip().y() >= 3.5f,
                    "Idle tip dropped at p=" + p + ": y=" + skel.swordTip().y());
            assertTrue(skel.swordPommel().y() >= 1.2f,
                    "Idle pommel dropped at p=" + p + ": y=" + skel.swordPommel().y());
            // Regression (P2-2): the carried blade must fan out to the boss's right-rear
            // instead of pointing straight back (-Z), where front-camera foreshortening
            // made the 6.20m greatsword read as a short, wide paddle. It also stays
            // below the top-of-screen HP bar band (tip y <= 5.9) and clear of the helm
            // and torso for the whole breath cycle.
            float lateralSpan = Math.abs(skel.swordTip().x() - skel.swordGuard().x());
            assertTrue(lateralSpan >= 2.2f,
                    "Idle blade crushed straight back at p=" + p + ": tip=" + skel.swordTip()
                            + " guard=" + skel.swordGuard() + " |tip.x-guard.x|=" + lateralSpan);
            assertTrue(skel.swordTip().y() >= 4.2f && skel.swordTip().y() <= 5.9f,
                    "Idle tip y outside carry band at p=" + p + ": y=" + skel.swordTip().y());
            assertTrue(skel.swordPommel().y() >= 1.5f,
                    "Idle pommel dropped at p=" + p + ": y=" + skel.swordPommel().y());
            // Shot 02 (C1): pommel must stay fully outboard of the chest furnace bezel
            // (bezel edge x=-0.33) for the whole breath cycle, never touching its
            // lower-left edge from the +26deg front camera.
            assertTrue(skel.swordPommel().x() <= -0.58f,
                    "Idle pommel overlaps furnace bezel at p=" + p + ": " + skel.swordPommel());
            assertTrue(headClearance(skel) >= 0.85f,
                    "Idle blade near head at p=" + p + ": clearance=" + headClearance(skel));
            assertTrue(torsoClearance(skel) >= 0.85f,
                    "Idle blade near torso at p=" + p + ": clearance=" + torsoClearance(skel));
        }
    }

    @Test
    void walkDragKeepsGreatswordTipGrazingTheGround() {
        for (int step = 0; step <= 100; step++) {
            float p = step / 100.0f;
            var sample = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_WALK_DRAG, p, 1);
            assertTrue(sample.weaponDragging(), "Walk-drag must flag weaponDragging at p=" + p);
            EvaluatedSkeleton skel = AshvaldSkeletonMath.evaluate(sample.bonePoses());
            assertTrue(skel.swordTip().y() >= -0.05f,
                    "Walk-drag tip penetrated the ground at p=" + p + ": y=" + skel.swordTip().y());
            assertTrue(skel.swordTip().y() <= 1.2f,
                    "Walk-drag tip left the ground at p=" + p + ": y=" + skel.swordTip().y());
        }
    }

    @Test
    void allFifteenMotionClipsEvaluateCleanlyAt144FpsAndPreserveSwordLength() {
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
        // Delayed cleave vs server ticks (58t clip): delay hold quiet, IN_QUINT snap completes
        // exactly at the 23t first impact; second impact at 34t.
        var delayHold = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.29f, 1);
        var cleaveSnap = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.39f, 1);
        assertFalse(delayHold.slashActive());
        assertTrue(cleaveSnap.slashActive());
        assertTrue(cleaveSnap.swordWindForce() > delayHold.swordWindForce());
        assertFalse(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.38f, 1)
                .impactFrame());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 23.0f / 58.0f, 1)
                .impactFrame());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 34.0f / 58.0f, 1)
                .impactFrame());

        // First cleave (windup hold -> end hold) sweeps the tip through a huge arc.
        float firstArc = tipAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.32f, 1)
                .distanceTo(tipAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.45f, 1));
        assertTrue(firstArc > 4.0f, "First cleave arc too small: " + firstArc);
        // Second reverse cleave travels from the first end pose to the second impact.
        var secondSlash = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.57f, 1);
        assertTrue(secondSlash.slashActive());
        float secondArc = tipAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.45f, 1)
                .distanceTo(tipAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 34.0f / 58.0f, 1));
        assertTrue(secondArc > 3.0f, "Second cleave arc too small: " + secondArc);

        // Sky meteor slam (66t clip): apex at p=0.24, root Y back to exactly 0 at the 24t landing.
        var apex = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_SKY_METEOR_SLAM, 0.24f, 2);
        var dive = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_SKY_METEOR_SLAM, 0.30f, 2);
        var landed = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_SKY_METEOR_SLAM, 0.37f, 2);
        EvaluatedSkeleton apexSkel = AshvaldSkeletonMath.evaluate(apex.bonePoses());
        EvaluatedSkeleton landSkel = AshvaldSkeletonMath.evaluate(landed.bonePoses());
        assertTrue(apexSkel.position(BoneId.ROOT).y() > 6.0f);
        assertTrue(dive.slashActive());
        assertTrue(landed.impactFrame());
        assertEquals(0.0f, landSkel.position(BoneId.ROOT).y(), 1e-3f);
        assertEquals(
                0.0f,
                skeletonAt(BossRenderSnapshot.MOTION_SKY_METEOR_SLAM, 24.0f / 66.0f, 2)
                        .position(BoneId.ROOT)
                        .y(),
                1e-3f);
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_SKY_METEOR_SLAM, 37.0f / 66.0f, 2)
                .impactFrame());
    }

    @Test
    void slashArcsMoveTheTipWidelyInLungeFeintAndMoltenJudgment() {
        // Drag lunge (52t clip): ground drag to the 18t terminus, uppercut impact at 28t.
        var lungeDrag = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_DRAG_LUNGE, 0.40f, 1);
        var lungeSlash = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_DRAG_LUNGE, 0.50f, 1);
        assertTrue(lungeDrag.weaponDragging());
        assertFalse(lungeDrag.slashActive());
        assertTrue(lungeSlash.slashActive());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_DRAG_LUNGE, 28.0f / 52.0f, 1)
                .impactFrame());
        float lungeArc = tipAt(BossRenderSnapshot.MOTION_DRAG_LUNGE, 0.42f, 1)
                .distanceTo(tipAt(BossRenderSnapshot.MOTION_DRAG_LUNGE, 28.0f / 52.0f, 1));
        assertTrue(lungeArc > 4.0f, "Lunge uppercut arc too small: " + lungeArc);

        // Feint counter (54t clip): 16t flash (emissive peak), 22t spinning-slash impact.
        var feintFlash =
                AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_FEINT_COUNTER, 16.0f / 54.0f, 1);
        var feintSlash = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_FEINT_COUNTER, 0.35f, 1);
        assertEquals(1.0f, feintFlash.emissiveBoost(), 1e-4f);
        assertTrue(feintSlash.slashActive());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_FEINT_COUNTER, 22.0f / 54.0f, 1)
                .impactFrame());
        float feintArc = tipAt(BossRenderSnapshot.MOTION_FEINT_COUNTER, 16.0f / 54.0f, 1)
                .distanceTo(tipAt(BossRenderSnapshot.MOTION_FEINT_COUNTER, 22.0f / 54.0f, 1));
        assertTrue(feintArc > 3.0f, "Feint spin arc too small: " + feintArc);

        // Molten judgment (96t clip): hits land at 22t/32t/58t, eruption at 76t, stagger from 78t.
        assertTrue(AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 0.21f, 2).slashActive());
        assertTrue(AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 0.32f, 2).slashActive());
        assertTrue(AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 0.58f, 2).slashActive());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 22.0f / 96.0f, 2)
                .impactFrame());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 32.0f / 96.0f, 2)
                .impactFrame());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 58.0f / 96.0f, 2)
                .impactFrame());
        float hit1Arc = tipAt(BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 0.13f, 2)
                .distanceTo(tipAt(BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 22.0f / 96.0f, 2));
        float hit2Arc = tipAt(BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 0.26f, 2)
                .distanceTo(tipAt(BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 32.0f / 96.0f, 2));
        float hit3Arc = tipAt(BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 0.52f, 2)
                .distanceTo(tipAt(BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 58.0f / 96.0f, 2));
        assertTrue(hit1Arc > 3.0f, "Molten hit 1 arc too small: " + hit1Arc);
        assertTrue(hit2Arc > 3.0f, "Molten hit 2 arc too small: " + hit2Arc);
        assertTrue(hit3Arc > 3.0f, "Molten hit 3 arc too small: " + hit3Arc);

        var stagger = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 0.95f, 2);
        assertFalse(stagger.slashActive());
        assertTrue(stagger.swordWindForce() < 0.2f, "Stagger window must be punishable: wind=" + stagger.swordWindForce());
    }

    @Test
    void newFourMotionsSlashAndImpactOnTheirServerTicks() {
        // V3.41 ash vertical cleave (56t): slash completes at the 21t line impact.
        assertFalse(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE, 0.29f, 1)
                .slashActive());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE, 0.34f, 1)
                .slashActive());
        assertFalse(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE, 0.37f, 1)
                .impactFrame());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE, 21.0f / 56.0f, 1)
                .impactFrame());
        float verticalArc = tipAt(BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE, 0.30f, 1)
                .distanceTo(tipAt(BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE, 21.0f / 56.0f, 1));
        assertTrue(verticalArc > 3.0f, "Vertical cleave arc too small: " + verticalArc);
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE, 0.34f, 1)
                        .swordWindForce()
                > AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE, 0.24f, 1)
                        .swordWindForce());

        // V3.41 stomp thrust (60t): the lifted foot is visibly raised at p=0.20 and
        // stomps down at 16t (impact frame, no blade slash); the thrust slashes
        // to the 34t line impact.
        assertTrue(skeletonAt(BossRenderSnapshot.MOTION_STOMP_THRUST, 0.20f, 1)
                        .position(BoneId.L_FOOT)
                        .y()
                > skeletonAt(BossRenderSnapshot.MOTION_STOMP_THRUST, 0.30f, 1)
                        .position(BoneId.L_FOOT)
                        .y() + 0.20f,
                "Stomp foot lift too small: lift="
                        + skeletonAt(BossRenderSnapshot.MOTION_STOMP_THRUST, 0.20f, 1)
                                .position(BoneId.L_FOOT)
                        + " landed="
                        + skeletonAt(BossRenderSnapshot.MOTION_STOMP_THRUST, 0.30f, 1)
                                .position(BoneId.L_FOOT));
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_STOMP_THRUST, 16.0f / 60.0f, 1)
                .impactFrame());
        assertFalse(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_STOMP_THRUST, 0.24f, 1)
                .slashActive());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_STOMP_THRUST, 0.50f, 1)
                .slashActive());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_STOMP_THRUST, 34.0f / 60.0f, 1)
                .impactFrame());
        assertFalse(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_STOMP_THRUST, 34.0f / 60.0f - 0.01f, 1)
                .impactFrame());
        float thrustArc = tipAt(BossRenderSnapshot.MOTION_STOMP_THRUST, 0.46f, 1)
                .distanceTo(tipAt(BossRenderSnapshot.MOTION_STOMP_THRUST, 34.0f / 60.0f, 1));
        assertTrue(thrustArc > 3.0f, "Stomp thrust arc too small: " + thrustArc);

        // V3.41 inferno whirlwind (74t): two full spins slash to the 22t/40t circle
        // impacts; the re-coil fold between them is not a slash.
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND, 0.27f, 2)
                .slashActive());
        assertFalse(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND, 0.37f, 2)
                .slashActive());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND, 0.47f, 2)
                .slashActive());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND, 22.0f / 74.0f, 2)
                .impactFrame());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND, 40.0f / 74.0f, 2)
                .impactFrame());
        float spin1Arc = tipAt(BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND, 0.22f, 2)
                .distanceTo(tipAt(BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND, 22.0f / 74.0f, 2));
        assertTrue(spin1Arc > 3.0f, "Whirlwind spin 1 arc too small: " + spin1Arc);
        float spin2Arc = tipAt(BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND, 0.40f, 2)
                .distanceTo(tipAt(BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND, 40.0f / 74.0f, 2));
        assertTrue(spin2Arc > 3.0f, "Whirlwind spin 2 arc too small: " + spin2Arc);

        // V3.41 cross rend (78t): twin fans slash to 20t/30t, the explosion charge
        // does not slash, and the blast sweep lands exactly at 52t.
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_CROSS_REND, 0.23f, 2)
                .slashActive());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_CROSS_REND, 0.36f, 2)
                .slashActive());
        assertFalse(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_CROSS_REND, 0.50f, 2)
                .slashActive());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_CROSS_REND, 0.63f, 2)
                .slashActive());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_CROSS_REND, 20.0f / 78.0f, 2)
                .impactFrame());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_CROSS_REND, 30.0f / 78.0f, 2)
                .impactFrame());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_CROSS_REND, 52.0f / 78.0f, 2)
                .impactFrame());
        float fan1Arc = tipAt(BossRenderSnapshot.MOTION_CROSS_REND, 0.20f, 2)
                .distanceTo(tipAt(BossRenderSnapshot.MOTION_CROSS_REND, 20.0f / 78.0f, 2));
        assertTrue(fan1Arc > 3.0f, "Cross fan 1 arc too small: " + fan1Arc);
        // Measured from the fan-1 end pose (like molten hit 2): the reverse swing's
        // chord from the unwound pose is short, but the tip travels from END across.
        float fan2Arc = tipAt(BossRenderSnapshot.MOTION_CROSS_REND, 0.30f, 2)
                .distanceTo(tipAt(BossRenderSnapshot.MOTION_CROSS_REND, 30.0f / 78.0f, 2));
        assertTrue(fan2Arc > 3.0f, "Cross fan 2 arc too small: " + fan2Arc);
        float blastArc = tipAt(BossRenderSnapshot.MOTION_CROSS_REND, 0.60f, 2)
                .distanceTo(tipAt(BossRenderSnapshot.MOTION_CROSS_REND, 52.0f / 78.0f, 2));
        assertTrue(blastArc > 3.0f, "Cross blast arc too small: " + blastArc);
    }

    @Test
    void phase2IgnitePlantsTheTipThenWavesZeroToOneAndErupts() {
        // The server enables molten blade rendering at 20t, shockwave at 52t.
        var igniteStart = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_PHASE2_IGNITE, 0.15f, 2);
        var igniteMid = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_PHASE2_IGNITE, 0.50f, 2);
        var igniteEnd = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_PHASE2_IGNITE, 0.90f, 2);
        assertEquals(0.0f, igniteStart.ignitionWaveProgress(), 1e-5f);
        assertTrue(igniteMid.ignitionWaveProgress() > 0.1f && igniteMid.ignitionWaveProgress() < 1.0f);
        assertEquals(1.0f, igniteEnd.ignitionWaveProgress(), 1e-5f);
        assertEquals(
                0.0f,
                AshvaldMotionLibrary.evaluate(
                                BossRenderSnapshot.MOTION_PHASE2_IGNITE, 20.0f / 52.0f, 2)
                        .ignitionWaveProgress(),
                1e-5f);

        // While planted (p~0.50) the tip rests at the ground in front of the boss.
        EvaluatedSkeleton planted = skeletonAt(BossRenderSnapshot.MOTION_PHASE2_IGNITE, 0.50f, 2);
        assertTrue(planted.swordTip().y() >= -0.05f && planted.swordTip().y() <= 0.6f,
                "Planted tip y off the ground: " + planted.swordTip().y());
        assertTrue(planted.swordTip().z() > 3.0f,
                "Planted tip must reach forward: z=" + planted.swordTip().z());

        // Climax: shockwave impact frame at the clip end with peak emissive.
        var eruption = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_PHASE2_IGNITE, 1.0f, 2);
        assertTrue(eruption.impactFrame());
        assertEquals(1.0f, eruption.emissiveBoost(), 1e-4f);
        assertFalse(AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_PHASE2_IGNITE, 0.95f, 2)
                .impactFrame());
    }

    // --- FK-measured regression tests (V2 capture defects: floating fists, blade through
    // head/torso, underground tip/boots, overhead barbell awakening at p=0.87) ---

    private static float fistToHandleDistance(EvaluatedSkeleton skel, BoneId hand) {
        Vec3f fist =
                skel.position(hand)
                        .add(skel.matrix(hand).transformDirection(0.0f, -0.12f, 0.06f));
        return AshvaldSkeletonMath.distancePointToSegment(
                fist, skel.swordPommel(), skel.swordGuard());
    }

    private static float headClearance(EvaluatedSkeleton skel) {
        Vec3f top =
                skel.position(BoneId.HEAD)
                        .add(skel.matrix(BoneId.HEAD).transformDirection(0.0f, 1.0f, 0.0f)
                                .scale(0.55f));
        return AshvaldSkeletonMath.distanceBetweenSegments(
                skel.swordPommel(), skel.swordTip(), skel.position(BoneId.NECK), top);
    }

    private static float torsoClearance(EvaluatedSkeleton skel) {
        float m =
                AshvaldSkeletonMath.distanceBetweenSegments(
                        skel.swordPommel(),
                        skel.swordTip(),
                        skel.position(BoneId.PELVIS),
                        skel.position(BoneId.SPINE_LOWER));
        m = Math.min(
                m,
                AshvaldSkeletonMath.distanceBetweenSegments(
                        skel.swordPommel(),
                        skel.swordTip(),
                        skel.position(BoneId.SPINE_LOWER),
                        skel.position(BoneId.SPINE_UPPER)));
        m = Math.min(
                m,
                AshvaldSkeletonMath.distanceBetweenSegments(
                        skel.swordPommel(),
                        skel.swordTip(),
                        skel.position(BoneId.SPINE_UPPER),
                        skel.position(BoneId.NECK)));
        return m;
    }

    private static float distanceSegmentToSegment(Vec3f a0, Vec3f a1, Vec3f b0, Vec3f b1) {
        return AshvaldSkeletonMath.distanceBetweenSegments(a0, a1, b0, b1);
    }

    @Test
    void cleavesClearTheTorsoBetweenTheKeyPoses() {
        for (int frame = 0; frame <= 100; frame++) {
            float t = frame / 100f;
            var first = skeletonAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.32f + 0.077f * t, 1);
            assertTrue(torsoClearance(first) >= 0.52f, "cleave first step " + frame);
            var second = skeletonAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.53f + 0.057f * t, 1);
            var judgment = skeletonAt(BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 0.285f + 0.049f * t, 2);
            assertTrue(torsoClearance(second) >= 0.52f, "cleave reverse step " + frame);
            assertTrue(torsoClearance(judgment) >= 0.52f, "judgment reverse step " + frame);
            var slump = skeletonAt(BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 0.76f + 0.0525f * t, 2);
            assertTrue(slump.swordTip().y() >= -0.01f, "tip dipped under floor at step " + frame);
        }
    }

    // --- B-209 regression: delayed-cleave easing + reverse-swing trajectory ---
    // The old easeInQuint first swing parked the tip until ~p=0.36 and warped the
    // remaining 220deg arc into the last ~1.5 ticks; the old guard-routed second
    // swing spiked tip y to ~4.7m twice and zig-zagged tip x (+1.5m reversal).

    @Test
    void delayedCleaveFirstSwingSweepsSteadilyThroughMidSwing() {
        Vec3f start = tipAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.32f, 1);
        float at035 = start.distanceTo(tipAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.35f, 1));
        float at037 = start.distanceTo(tipAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.37f, 1));
        float at039 = start.distanceTo(tipAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.39f, 1));
        // Mid-swing must already be well under way (FK-measured after the fix:
        // ~1.9m / ~5.5m / ~10.1m at p=0.35/0.37/0.39; the quint curve gave ~0.1m at 0.35).
        assertTrue(at035 >= 1.0f, "First cleave barely moved by p=0.35: swept=" + at035);
        assertTrue(at037 >= 1.5f, "First cleave not yet swept by p=0.37: swept=" + at037);
        assertTrue(at039 > at037 && at037 > at035,
                "First cleave progress not monotonic: 0.35=" + at035 + " 0.37=" + at037 + " 0.39=" + at039);
    }

    @Test
    void delayedCleaveSecondSwingStaysLowClearAndMonotonic() {
        float impact2 = 34.0f / 58.0f;
        float runningMinX = Float.POSITIVE_INFINITY;
        for (int step = 0; step <= 50; step++) {
            float p = 0.50f + (impact2 - 0.50f) * step / 50.0f;
            EvaluatedSkeleton skel = skeletonAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, p, 1);
            Vec3f tip = skel.swordTip();
            assertTrue(tip.y() <= 3.1f,
                    "Second cleave tip spiked overhead at p=" + p + ": y=" + tip.y());
            assertTrue(tip.y() >= 0.45f,
                    "Second cleave tip sank underground at p=" + p + ": y=" + tip.y());
            assertTrue(torsoClearance(skel) >= 0.52f,
                    "Second cleave blade crossed torso at p=" + p + ": clearance=" + torsoClearance(skel));
            assertTrue(headClearance(skel) >= 0.55f,
                    "Second cleave blade near head at p=" + p + ": clearance=" + headClearance(skel));
            runningMinX = Math.min(runningMinX, tip.x());
            float reversal = tip.x() - runningMinX;
            assertTrue(reversal <= 0.4f,
                    "Second cleave tip x U-turned at p=" + p + ": reversal=" + reversal + " tip=" + tip);
        }
        // The molten judgment shares the same reverse helper for hit 2
        // (0.285..32/96): same low, clear, monotonic contract.
        float hit2 = 32.0f / 96.0f;
        for (int step = 0; step <= 50; step++) {
            float p = 0.285f + (hit2 - 0.285f) * step / 50.0f;
            EvaluatedSkeleton skel = skeletonAt(BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, p, 2);
            assertTrue(skel.swordTip().y() <= 3.1f,
                    "Judgment reverse tip spiked at p=" + p + ": y=" + skel.swordTip().y());
            assertTrue(torsoClearance(skel) >= 0.52f,
                    "Judgment reverse blade crossed torso at p=" + p + ": clearance=" + torsoClearance(skel));
        }
    }

    @Test
    void bothFistsStayOnTheGreatswordHandleAtEveryTwoHandedImpact() {
        // {motionId, progress, phase} at windups, server impact ticks and held end poses.
        float[][] keys = {
            {BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.30f, 1},
            {BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 23.0f / 58.0f, 1},
            {BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 34.0f / 58.0f, 1},
            {BossRenderSnapshot.MOTION_DRAG_LUNGE, 28.0f / 52.0f, 1},
            {BossRenderSnapshot.MOTION_FEINT_COUNTER, 22.0f / 54.0f, 1},
            {BossRenderSnapshot.MOTION_PHASE2_IGNITE, 0.50f, 2},
            {BossRenderSnapshot.MOTION_PHASE2_IGNITE, 0.87f, 2},
            {BossRenderSnapshot.MOTION_SKY_METEOR_SLAM, 24.0f / 66.0f, 2},
            {BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 22.0f / 96.0f, 2},
            {BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 32.0f / 96.0f, 2},
            {BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, 58.0f / 96.0f, 2},
            {BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE, 21.0f / 56.0f, 1},
            {BossRenderSnapshot.MOTION_STOMP_THRUST, 34.0f / 60.0f, 1},
            {BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND, 22.0f / 74.0f, 2},
            {BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND, 40.0f / 74.0f, 2},
            {BossRenderSnapshot.MOTION_CROSS_REND, 20.0f / 78.0f, 2},
            {BossRenderSnapshot.MOTION_CROSS_REND, 30.0f / 78.0f, 2},
            {BossRenderSnapshot.MOTION_CROSS_REND, 52.0f / 78.0f, 2},
        };
        for (float[] key : keys) {
            int motionId = (int) key[0];
            float p = key[1];
            int phase = (int) key[2];
            EvaluatedSkeleton skel = skeletonAt(motionId, p, phase);
            float leftFist = fistToHandleDistance(skel, BoneId.L_HAND);
            float rightFist = fistToHandleDistance(skel, BoneId.R_HAND);
            assertTrue(
                    leftFist <= 0.30f,
                    "Left fist floated off the handle: motion=" + motionId + " p=" + p
                            + " dist=" + leftFist);
            assertTrue(
                    rightFist <= 0.20f,
                    "Right fist off the handle: motion=" + motionId + " p=" + p
                            + " dist=" + rightFist);
            assertTrue(
                    torsoClearance(skel) >= 0.52f,
                    "Blade touched torso at key pose: motion=" + motionId + " p=" + p
                            + " clearance=" + torsoClearance(skel));
            assertTrue(
                    headClearance(skel) >= 0.50f,
                    "Blade touched head at key pose: motion=" + motionId + " p=" + p
                            + " clearance=" + headClearance(skel));
        }
    }

    @Test
    void delayedCleaveFirstSwingKeepsBothHandsOnHandle() {
        // B-209 regression (03 capture, p=0.35..0.39): the old right-arm outward bump
        // swung the pommel out of the left arm's reach mid-swing, so the left fist was
        // clamped ~0.59m off the handle and the pommel end dangled one-handed. The
        // whole first swing (p=0.32..23/58) must keep the left fist on the handle
        // while the blade stays clear of torso and head.
        float impact1 = 23.0f / 58.0f;
        for (int step = 0; step <= 20; step++) {
            float p = 0.32f + (impact1 - 0.32f) * step / 20.0f;
            EvaluatedSkeleton skel = skeletonAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, p, 1);
            float leftFist = fistToHandleDistance(skel, BoneId.L_HAND);
            assertTrue(
                    leftFist <= 0.22f,
                    "Left fist off the handle mid-cleave at p=" + p + ": dist=" + leftFist);
            assertTrue(
                    torsoClearance(skel) >= 0.52f,
                    "Cleave blade touched torso at p=" + p + ": clearance=" + torsoClearance(skel));
            assertTrue(
                    headClearance(skel) >= 0.50f,
                    "Cleave blade touched head at p=" + p + ": clearance=" + headClearance(skel));
        }
    }

    @Test
    void awakeningSecondHalfIsDignifiedFrontGripNotOverheadBarbell() {
        // Regression for the p=0.87 phase-2 capture: both arms straight overhead holding the
        // blade mid-shaft like a barbell, helm hidden. The latter half must instead hold the
        // grip low at waist/lower-sternum height (both hands y<=2.60, below the chest
        // furnace at y>=2.95) in front of an upright torso, face and furnace visible.
        // p=0.61 is the real-client 04/05 capture point (B-209): the old pose thrust the
        // tip at z~5.5m ahead at only ~21deg elevation, spearing the close camera.
        for (float p : new float[] {0.50f, 0.61f, 0.87f, 1.0f}) {
            var sample = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_PHASE2_IGNITE, p, 2);
            EvaluatedSkeleton skel = AshvaldSkeletonMath.evaluate(sample.bonePoses());
            assertTrue(
                    skel.position(BoneId.R_HAND).y() <= 2.60f,
                    "Right hand over chest furnace at p=" + p + ": y=" + skel.position(BoneId.R_HAND).y());
            assertTrue(
                    skel.position(BoneId.L_HAND).y() <= 2.60f,
                    "Left hand over chest furnace at p=" + p + ": y=" + skel.position(BoneId.L_HAND).y());
            float leftFistDistance = fistToHandleDistance(skel, BoneId.L_HAND);
            assertTrue(
                    leftFistDistance <= 0.16f,
                    "Left fist off grip at p=" + p + ": dist=" + leftFistDistance);
            assertTrue(
                    skel.swordTip().y() >= 0.05f && skel.swordTip().y() <= 0.55f,
                    "Awakening tip not planted at p=" + p + ": y=" + skel.swordTip().y());
            assertTrue(
                    skel.swordTip().z() > 3.0f,
                    "Awakening tip must reach forward at p=" + p + ": z=" + skel.swordTip().z());
            assertTrue(
                    skel.swordTip().z() <= 4.7f,
                    "Awakening tip thrust too shallow/far at p=" + p + ": z=" + skel.swordTip().z());
            var poses = sample.bonePoses();
            float spinePitch =
                    (float)
                            Math.toDegrees(
                                    poses.get(BoneId.PELVIS).rxRad()
                                            + poses.get(BoneId.SPINE_LOWER).rxRad()
                                            + poses.get(BoneId.SPINE_UPPER).rxRad());
            float headPitch =
                    (float)
                            Math.toDegrees(
                                    poses.get(BoneId.PELVIS).rxRad()
                                            + poses.get(BoneId.SPINE_LOWER).rxRad()
                                            + poses.get(BoneId.SPINE_UPPER).rxRad()
                                            + poses.get(BoneId.HEAD).rxRad());
            assertTrue(
                    spinePitch <= 10.0f,
                    "Torso bowed over at p=" + p + ", chest hidden: pitch=" + spinePitch);
            assertTrue(
                    headPitch <= -8.0f,
                    "Face not lifted at p=" + p + ": head pitch=" + headPitch);
            assertTrue(headClearance(skel) >= 0.75f, "Blade near head at p=" + p);
            assertTrue(torsoClearance(skel) >= 0.55f, "Blade near torso at p=" + p);
            // Two-handed grip must not collapse into the guard root: the left fist takes the
            // rear grip, so the fists stay >=0.35m apart and the forearms never merge, and
            // the right elbow stays bent instead of locking into a straight bar.
            float fistDistance =
                    skel.position(BoneId.L_HAND).distanceTo(skel.position(BoneId.R_HAND));
            assertTrue(
                    fistDistance >= 0.35f,
                    "Fists wedged together at p=" + p + ": dist=" + fistDistance);
            float forearmDistance =
                    distanceSegmentToSegment(
                            skel.position(BoneId.L_FOREARM),
                            skel.position(BoneId.L_HAND),
                            skel.position(BoneId.R_FOREARM),
                            skel.position(BoneId.R_HAND));
            assertTrue(
                    forearmDistance >= 0.25f,
                    "Forearms clipping at p=" + p + ": dist=" + forearmDistance);
            assertTrue(
                    poses.get(BoneId.R_FOREARM).rxRad() <= (float) Math.toRadians(-25.0),
                    "Right forearm locked straight at p=" + p
                            + ": rx="
                            + Math.toDegrees(poses.get(BoneId.R_FOREARM).rxRad()));
        }
    }

    @Test
    void bladeAndBootsNeverSinkThroughTheGroundAcrossAllClips() {
        // Sampled FK sweep (101 steps/clip): tip stays at/above ground (0.15m tolerance for the
        // stagger-settle graze), head clearance never below helm+blade contact, both boots
        // grounded whenever the root is on the floor (sky leap excluded via root height).
        for (int motionId = 0; motionId < BossRenderSnapshot.MOTION_COUNT; motionId++) {
            int phase = motionId >= BossRenderSnapshot.MOTION_PHASE2_IGNITE ? 2 : 1;
            for (int step = 0; step <= 100; step++) {
                float p = step / 100.0f;
                EvaluatedSkeleton skel = skeletonAt(motionId, p, phase);
                assertTrue(
                        Float.isFinite(skel.swordTip().y())
                                && skel.swordTip().y() >= -0.15f,
                        "Tip underground: motion=" + motionId + " p=" + p
                                + " y=" + skel.swordTip().y());
                assertTrue(
                        headClearance(skel) >= 0.50f,
                        "Blade clipped head: motion=" + motionId + " p=" + p
                                + " clearance=" + headClearance(skel));
                if (skel.position(BoneId.ROOT).y() < 0.2f) {
                    float minFoot =
                            Math.min(
                                    skel.position(BoneId.L_FOOT).y(),
                                    skel.position(BoneId.R_FOOT).y());
                    assertTrue(
                            minFoot >= 0.10f,
                            "Boot underground: motion=" + motionId + " p=" + p + " y=" + minFoot);
                }
            }
        }
    }

    @Test
    void ashPillarFistSlamsLandOnServerStrikeTicks() {
        // 68t clip: strikes at 14t/22t/30t (spawn every 8t + 14t zone).
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS, 14.0f / 68.0f, 1)
                .impactFrame());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS, 22.0f / 68.0f, 1)
                .impactFrame());
        assertTrue(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS, 30.0f / 68.0f, 1)
                .impactFrame());
        assertFalse(AshvaldMotionLibrary.evaluate(
                        BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS, 0.18f, 1)
                .impactFrame());
    }

    @Test
    void delayedCleaveFirstAndSecondSwingsAreSmoothAndSpikeFree() {
        // 1st swing (0.20*s + 0.80*s^3): mid-swing must already sweep hard,
        // not park until the old t^5 end-of-swing warp.
        float firstMidSweep = tipAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.32f, 1)
                .distanceTo(tipAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.37f, 1));
        assertTrue(firstMidSweep >= 1.5f,
                "First cleave mid-swing sweep too small: swept=" + firstMidSweep);

        // 2nd swing (reverseDirect): no guard-detour spike (old y=3.75m), no
        // underground dip, blade stays clear, tip x never U-turns in bulk.
        float endP = 34.0f / 58.0f;
        float[] tipXs = new float[51];
        for (int step = 0; step <= 50; step++) {
            float p = 0.50f + (endP - 0.50f) * step / 50.0f;
            EvaluatedSkeleton skel = skeletonAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, p, 1);
            tipXs[step] = skel.swordTip().x();
            assertTrue(skel.swordTip().y() <= 3.1f,
                    "Second cleave tip spiked overhead at p=" + p + ": y=" + skel.swordTip().y());
            assertTrue(skel.swordTip().y() >= 0.45f,
                    "Second cleave tip sank underground at p=" + p + ": y=" + skel.swordTip().y());
            assertTrue(torsoClearance(skel) >= 0.52f,
                    "Second cleave blade crossed torso at p=" + p
                            + ": clearance=" + torsoClearance(skel));
            assertTrue(headClearance(skel) >= 0.50f,
                    "Second cleave blade near head at p=" + p
                            + ": clearance=" + headClearance(skel));
        }
        float mainDirection = tipXs[50] >= tipXs[0] ? 1.0f : -1.0f;
        float furthestX = tipXs[0];
        for (int step = 1; step <= 50; step++) {
            float counterStep = -mainDirection * (tipXs[step] - tipXs[step - 1]);
            assertTrue(counterStep <= 0.45f,
                    "Second cleave tip x single-step U-turn at step=" + step
                            + ": counter=" + counterStep);
            if (mainDirection * tipXs[step] > mainDirection * furthestX) {
                furthestX = tipXs[step];
            }
            float cumulativeReversal = mainDirection * furthestX - mainDirection * tipXs[step];
            assertTrue(cumulativeReversal <= 0.45f,
                    "Second cleave tip x cumulative U-turn at step=" + step
                            + ": reversal=" + cumulativeReversal);
        }
    }

    @Test
    void awakeningArmsStayAnatomicalInFrontOfTorsoWithoutBackwardFold() {
        for (float p : new float[] {0.50f, 0.61f, 0.75f, 0.87f, 1.0f}) {
            var sample = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_PHASE2_IGNITE, p, 2);
            EvaluatedSkeleton skel = AshvaldSkeletonMath.evaluate(sample.bonePoses());
            float rForearmDeg = (float) Math.toDegrees(sample.bonePoses().get(BoneId.R_FOREARM).rxRad());
            assertTrue(rForearmDeg >= -95.0f && rForearmDeg <= -25.0f,
                    "R_FOREARM bend non-anatomical at p=" + p + ": rx=" + rForearmDeg);
            assertTrue(skel.position(BoneId.R_FOREARM).z() >= -0.05f,
                    "R_FOREARM folded behind back at p=" + p + ": " + skel.position(BoneId.R_FOREARM));
            assertTrue(skel.position(BoneId.R_FOREARM).x() <= -0.60f,
                    "R_FOREARM clipped torso at p=" + p + ": " + skel.position(BoneId.R_FOREARM));
            assertTrue(skel.position(BoneId.L_FOREARM).x() >= 0.45f,
                    "L_FOREARM pierced chest at p=" + p + ": " + skel.position(BoneId.L_FOREARM));
            assertTrue(skel.position(BoneId.L_FOREARM).z() >= -0.05f,
                    "L_FOREARM behind back at p=" + p + ": " + skel.position(BoneId.L_FOREARM));
            assertTrue(skel.position(BoneId.R_HAND).z() >= 0.50f,
                    "R_HAND not in front of chest at p=" + p + ": " + skel.position(BoneId.R_HAND));
            assertTrue(skel.position(BoneId.L_HAND).z() >= 0.35f,
                    "L_HAND not in front of chest at p=" + p + ": " + skel.position(BoneId.L_HAND));
            assertTrue(skel.position(BoneId.R_HAND).y() <= 2.55f && skel.position(BoneId.L_HAND).y() <= 2.60f,
                    "Hands raised over chest furnace core at p=" + p + ": rH=" + skel.position(BoneId.R_HAND)
                            + " lH=" + skel.position(BoneId.L_HAND));
        }
    }

    @Test
    void idleStanceClearsRightPauldronAndBendsLeftArm() {
        for (float p : new float[] {0.0f, 0.25f, 0.50f, 0.75f}) {
            var sample = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_IDLE, p, 1);
            EvaluatedSkeleton skel = AshvaldSkeletonMath.evaluate(sample.bonePoses());
            float lForearmDeg = (float) Math.toDegrees(sample.bonePoses().get(BoneId.L_FOREARM).rxRad());
            assertTrue(lForearmDeg <= -45.0f,
                    "Idle left arm too stiff/straight at p=" + p + ": rx=" + lForearmDeg);
            assertTrue(skel.swordPommel().x() <= -0.60f,
                    "Idle pommel near chest furnace bezel at p=" + p + ": " + skel.swordPommel());
            assertTrue(skel.swordGuard().distanceTo(skel.position(BoneId.R_SHOULDER)) >= 0.70f,
                    "Idle guard clipped right shoulder at p=" + p);
            assertTrue(headClearance(skel) >= 0.80f,
                    "Idle blade too close to head at p=" + p + ": " + headClearance(skel));
        }
    }

    @Test
    void delayedCleaveFollowThroughKeepsHandsInFrontOfBody() {
        float impact1 = 23.0f / 58.0f;
        for (int step = 0; step <= 20; step++) {
            float p = 0.28f + (impact1 - 0.28f) * step / 20.0f;
            EvaluatedSkeleton skel = skeletonAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, p, 1);
            assertTrue(fistToHandleDistance(skel, BoneId.L_HAND) <= 0.20f,
                    "Left fist off handle mid-cleave at p=" + p);
            assertTrue(skel.position(BoneId.L_HAND).z() >= 0.10f,
                    "L_HAND behind body mid-cleave at p=" + p + ": " + skel.position(BoneId.L_HAND));
            // p=0.28 is still the windup hold (R_HAND z~0.25 there); the right fist
            // is in front of the body (z>=0.35) from p~0.288 through the follow-through.
            if (p >= 0.29f) {
                assertTrue(skel.position(BoneId.R_HAND).z() >= 0.35f,
                        "R_HAND behind body mid-cleave at p=" + p + ": " + skel.position(BoneId.R_HAND));
            }
        }
        EvaluatedSkeleton end = skeletonAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.42f, 1);
        assertTrue(end.position(BoneId.R_HAND).z() >= 0.35f,
                "Cleave follow-through R_HAND twisted behind body: " + end.position(BoneId.R_HAND));
        assertTrue(end.position(BoneId.L_HAND).z() >= 0.10f,
                "Cleave follow-through L_HAND twisted behind body: " + end.position(BoneId.L_HAND));
        assertTrue(fistToHandleDistance(end, BoneId.L_HAND) <= 0.10f,
                "Cleave follow-through left fist off handle: " + fistToHandleDistance(end, BoneId.L_HAND));
    }

    @Test
    void awakeningTransitionKeepsTipPlantedAndClearOverWholeClip() {
        // stance -> planted -> majestic must never swing the tip underground or
        // through the head/torso at any intermediate progress (FK sweep, 101 steps).
        for (int step = 0; step <= 100; step++) {
            float p = step / 100.0f;
            EvaluatedSkeleton skel = skeletonAt(BossRenderSnapshot.MOTION_PHASE2_IGNITE, p, 2);
            assertTrue(skel.swordTip().y() >= 0.10f,
                    "Ignite tip underground at p=" + p + ": y=" + skel.swordTip().y());
            assertTrue(headClearance(skel) >= 0.75f,
                    "Ignite blade near head at p=" + p + ": " + headClearance(skel));
            assertTrue(torsoClearance(skel) >= 0.55f,
                    "Ignite blade near torso at p=" + p + ": " + torsoClearance(skel));
        }
    }

    @Test
    void delayedCleaveReverseSweepKeepsLeftFistOnHandle() {
        // The reverse backhand (0.50..34t) shares reverseDirect with molten judgment
        // hit 2: the left fist must stay on the handle for the whole arc, not just at
        // the impact key (previously up to ~0.54m off mid-swing).
        float impact2 = 34.0f / 58.0f;
        for (int step = 0; step <= 40; step++) {
            float p = 0.50f + (impact2 - 0.50f) * step / 40.0f;
            EvaluatedSkeleton skel = skeletonAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, p, 1);
            assertTrue(
                    fistToHandleDistance(skel, BoneId.L_HAND) <= 0.18f,
                    "Left fist off handle during reverse sweep at p=" + p
                            + ": " + fistToHandleDistance(skel, BoneId.L_HAND));
        }
        float hit2 = 32.0f / 96.0f;
        for (int step = 0; step <= 40; step++) {
            float p = 0.285f + (hit2 - 0.285f) * step / 40.0f;
            EvaluatedSkeleton skel = skeletonAt(BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT, p, 2);
            assertTrue(
                    fistToHandleDistance(skel, BoneId.L_HAND) <= 0.18f,
                    "Left fist off handle during judgment reverse at p=" + p
                            + ": " + fistToHandleDistance(skel, BoneId.L_HAND));
        }
    }

    @Test
    void plantedAndCleaveEndPosesHitTheirSpecBoxes() {
        // Planted (p=0.50) and majestic (p=1.0) endpoints: hands in front of the chest
        // in the spec height bands, fists apart on the handle, tip planted right-front.
        for (float p : new float[] {0.50f, 1.0f}) {
            var sample = AshvaldMotionLibrary.evaluate(BossRenderSnapshot.MOTION_PHASE2_IGNITE, p, 2);
            EvaluatedSkeleton skel = AshvaldSkeletonMath.evaluate(sample.bonePoses());
            var poses = sample.bonePoses();
            assertTrue(skel.position(BoneId.R_HAND).y() >= 2.15f && skel.position(BoneId.R_HAND).y() <= 2.55f,
                    "R_HAND y at p=" + p + ": " + skel.position(BoneId.R_HAND).y());
            assertTrue(skel.position(BoneId.L_HAND).y() >= 2.25f && skel.position(BoneId.L_HAND).y() <= 2.60f,
                    "L_HAND y at p=" + p + ": " + skel.position(BoneId.L_HAND).y());
            assertTrue(skel.position(BoneId.R_HAND).z() >= 0.55f,
                    "R_HAND z at p=" + p + ": " + skel.position(BoneId.R_HAND).z());
            assertTrue(skel.position(BoneId.L_HAND).z() >= 0.40f,
                    "L_HAND z at p=" + p + ": " + skel.position(BoneId.L_HAND).z());
            assertTrue(skel.position(BoneId.R_FOREARM).x() <= -0.68f,
                    "R elbow x at p=" + p + ": " + skel.position(BoneId.R_FOREARM).x());
            assertTrue(skel.position(BoneId.L_FOREARM).x() >= 0.55f,
                    "L elbow x at p=" + p + ": " + skel.position(BoneId.L_FOREARM).x());
            assertTrue(skel.position(BoneId.L_HAND).distanceTo(skel.position(BoneId.R_HAND)) >= 0.38f,
                    "Fists too close at p=" + p);
            assertTrue(fistToHandleDistance(skel, BoneId.L_HAND) <= 0.14f,
                    "Left fist off grip at p=" + p + ": " + fistToHandleDistance(skel, BoneId.L_HAND));
            assertTrue(skel.swordTip().y() >= 0.10f && skel.swordTip().y() <= 0.45f,
                    "Tip y at p=" + p + ": " + skel.swordTip().y());
            assertTrue(skel.swordTip().x() >= -4.05f && skel.swordTip().x() <= -3.40f,
                    "Tip x at p=" + p + ": " + skel.swordTip().x());
            assertTrue(skel.swordTip().z() >= 3.4f && skel.swordTip().z() <= 4.55f,
                    "Tip z at p=" + p + ": " + skel.swordTip().z());
            float spinePitch =
                    (float)
                            Math.toDegrees(
                                    poses.get(BoneId.PELVIS).rxRad()
                                            + poses.get(BoneId.SPINE_LOWER).rxRad()
                                            + poses.get(BoneId.SPINE_UPPER).rxRad());
            float headPitch = spinePitch + (float) Math.toDegrees(poses.get(BoneId.HEAD).rxRad());
            assertTrue(spinePitch <= 8.0f, "Spine pitch at p=" + p + ": " + spinePitch);
            assertTrue(headPitch <= -10.0f, "Head pitch at p=" + p + ": " + headPitch);
        }
        // Cleave end (impact1 hold): front-left finish with the tip swept across.
        EvaluatedSkeleton end = skeletonAt(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 23.0f / 58.0f, 1);
        assertTrue(end.position(BoneId.R_HAND).x() >= 0.05f,
                "Cleave-end R_HAND x: " + end.position(BoneId.R_HAND));
        assertTrue(end.position(BoneId.R_HAND).z() >= 0.45f,
                "Cleave-end R_HAND z: " + end.position(BoneId.R_HAND));
        assertTrue(end.swordTip().x() >= 1.6f && end.swordTip().x() <= 2.9f,
                "Cleave-end tip x: " + end.swordTip());
        assertTrue(end.swordTip().y() >= 0.9f && end.swordTip().y() <= 1.5f,
                "Cleave-end tip y: " + end.swordTip());
        assertTrue(end.swordTip().z() >= 3.6f && end.swordTip().z() <= 4.6f,
                "Cleave-end tip z: " + end.swordTip());
    }
}
