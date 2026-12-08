package dev.fugu.companion.client.pet;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.pet.PetEmoteCodec.PetEmoteAction;
import dev.fugu.companion.client.pet.PetEmoteCodec.PetEmoteEntry;
import dev.fugu.companion.client.pet.PetEmoteMotionMath.FirstPersonHandsPose;
import dev.fugu.companion.client.pet.PetEmoteMotionMath.PetPose;
import dev.fugu.companion.client.pet.PetEmoteMotionMath.PlayerPose;
import dev.fugu.companion.client.pet.PetEmoteState.ActiveEmoteSample;
import java.util.List;
import org.junit.jupiter.api.Test;

class PetEmoteAndBuildClientTest {

    @Test
    void emoteCodecRoundTripsAndRejectsInvalid() {
        PetEmoteAction act = new PetEmoteAction(PetEmoteCodec.ACTION_ESCALATE_WASHI, "pet-123", 0.77d);
        PetEmoteAction dec = PetEmoteCodec.decodeActionC2S(PetEmoteCodec.encodeActionC2S(act));
        assertEquals(act, dec);

        PetEmoteAction stop = new PetEmoteAction(PetEmoteCodec.ACTION_STOP, "", 0.0d);
        assertTrue(stop.isValid());
        assertEquals(stop, PetEmoteCodec.decodeActionC2S(PetEmoteCodec.encodeActionC2S(stop)));

        assertFalse(new PetEmoteAction("INVALID", "pet-1", 0.0d).isValid());
        assertFalse(new PetEmoteAction(PetEmoteCodec.ACTION_START_SOFT, "", 0.2d).isValid());

        List<PetEmoteEntry> entries =
                List.of(
                        new PetEmoteEntry("p1", "pet1", "WOLF", PetEmoteCodec.PHASE_CLIMAX, 1.0d, 500, 1600, true),
                        new PetEmoteEntry("p2", "pet2", "PARROT", PetEmoteCodec.PHASE_WASHIWASHI, 0.7d, 1100, 1800, false));
        List<PetEmoteEntry> decEntries = PetEmoteCodec.decodeSnapshotS2C(PetEmoteCodec.encodeSnapshotS2C(entries));
        assertEquals(entries, decEntries);
    }

    @Test
    void allSevenSpeciesProduceFiniteDistinctClimaxPoses() {
        String[] speciesList = {"WOLF", "CAT", "FOX", "PARROT", "ALLAY", "AXOLOTL", "TROPICAL_FISH"};
        for (String sp : speciesList) {
            for (String phase : List.of(PetEmoteCodec.PHASE_SOFT, PetEmoteCodec.PHASE_WASHIWASHI, PetEmoteCodec.PHASE_CLIMAX)) {
                ActiveEmoteSample sample = new ActiveEmoteSample("p", "pet", sp, phase, 0.8d, 0.65d, 1.0d, 1.65d, true);
                PetPose pose = PetEmoteMotionMath.evaluatePetPose(sample, false);
                assertTrue(pose.blend() > 0.9f, sp + " " + phase);
                assertTrue(Float.isFinite(pose.rollDeg()) && Float.isFinite(pose.yawDeg()) && Float.isFinite(pose.translateY()));
                assertTrue(pose.scaleX() >= 0.85f && pose.scaleX() <= 1.20f);
                assertTrue(pose.scaleY() >= 0.85f && pose.scaleY() <= 1.20f);
            }
        }
        // Verify Wolf climax rolls belly-up (~180 deg) with elevation lift
        ActiveEmoteSample wolfClimax = new ActiveEmoteSample("p", "pet", "WOLF", PetEmoteCodec.PHASE_CLIMAX, 1.0d, 0.55d, 1.0d, 1.55d, true);
        PetPose wolfPose = PetEmoteMotionMath.evaluatePetPose(wolfClimax, false);
        assertTrue(wolfPose.rollDeg() > 150f, "Wolf climax should belly-up roll near 180deg");
        assertTrue(wolfPose.translateY() >= 0.06f && wolfPose.translateY() <= 0.16f, "Wolf belly-up roll around center pivot rests cleanly above floor");

        // Verify WASHIWASHI -> CLIMAX transition does not dip smoothBlend to 0 at ageSec=0
        ActiveEmoteSample climaxStart = new ActiveEmoteSample("p", "pet", "WOLF", PetEmoteCodec.PHASE_CLIMAX, 1.0d, 0.0d, 1.6d, 1.6d, true);
        assertTrue(PetEmoteMotionMath.smoothBlend(climaxStart) > 0.95f, "CLIMAX starts blended in without dip");

        // Verify Cat climax side-rolls ~108 deg
        ActiveEmoteSample catClimax = new ActiveEmoteSample("p", "pet", "CAT", PetEmoteCodec.PHASE_CLIMAX, 1.0d, 0.55d, 1.0d, 1.55d, true);
        PetPose catPose = PetEmoteMotionMath.evaluatePetPose(catClimax, false);
        assertTrue(catPose.rollDeg() > 85f && catPose.rollDeg() < 130f);
    }

    @Test
    void player3PAnd1PPosesAnimateBothHandsInWashiwashiAndRespectReduceMotion() {
        ActiveEmoteSample washi = new ActiveEmoteSample("p", "pet", "WOLF", PetEmoteCodec.PHASE_WASHIWASHI, 0.8d, 0.72d, 1.0d, 1.72d, true);
        PlayerPose pFull = PetEmoteMotionMath.evaluatePlayer3P(washi, false);
        PlayerPose pReduced = PetEmoteMotionMath.evaluatePlayer3P(washi, true);
        assertTrue(pFull.bodyTranslateY() < -0.15f, "Player crouches toward pet in WASHIWASHI");
        assertTrue(Math.abs(pReduced.bodyTranslateY()) < Math.abs(pFull.bodyTranslateY()), "reduceMotion reduces crouch depth");
        assertTrue(pFull.rightArmPitch() < -0.6f && pFull.leftArmPitch() < -0.6f, "Both arms outstretched in WASHIWASHI");

        FirstPersonHandsPose fpSoft = PetEmoteMotionMath.evaluateFirstPersonHands(
                new ActiveEmoteSample("p", "pet", "WOLF", PetEmoteCodec.PHASE_SOFT, 0.3d, 0.5d, 1.0d, 1.5d, false), false);
        assertFalse(fpSoft.showLeftHand(), "SOFT shows single right hand");

        FirstPersonHandsPose fpWashi = PetEmoteMotionMath.evaluateFirstPersonHands(washi, false);
        assertTrue(fpWashi.showLeftHand(), "WASHIWASHI displays BOTH bare hands in 1st person");
    }

    @Test
    void b206All34AnimalsAndHeightAdaptiveStancesWorkCleanly() {
        String[] expandedAnimals = {
            "HORSE", "DONKEY", "MULE", "SKELETON_HORSE", "ZOMBIE_HORSE",
            "CAMEL", "LLAMA", "TRADER_LLAMA", "STRIDER", "HAPPY_GHAST",
            "PANDA", "RABBIT", "BEE", "DOLPHIN", "ARMADILLO",
            "GOAT", "FROG", "SNIFFER", "TURTLE", "POLAR_BEAR",
            "OCELOT", "NAUTILUS", "SHEEP", "COW", "MOOSHROOM", "PIG", "CHICKEN"
        };
        for (String sp : expandedAnimals) {
            assertTrue(PetEmoteMotionMath.isKnownPettableSpecies(sp), "Known species: " + sp);
            for (String phase : List.of(PetEmoteCodec.PHASE_SOFT, PetEmoteCodec.PHASE_WASHIWASHI, PetEmoteCodec.PHASE_CLIMAX)) {
                ActiveEmoteSample sample = new ActiveEmoteSample("p", "mob", sp, phase, 0.85d, 0.55d, 1.0d, 1.55d, true);
                PetPose pose = PetEmoteMotionMath.evaluatePetPose(sample, false);
                assertTrue(pose.blend() > 0.9f, sp + " " + phase);
                assertTrue(Float.isFinite(pose.pitchDeg()) && Float.isFinite(pose.rollDeg()) && Float.isFinite(pose.yawDeg()));
                assertTrue(Float.isFinite(pose.translateY()) && pose.scaleX() >= 0.85f && pose.scaleX() <= 1.20f);
            }
        }
        assertFalse(PetEmoteMotionMath.isKnownPettableSpecies("ZOMBIE"));
        assertFalse(PetEmoteMotionMath.isKnownPettableSpecies("VILLAGER"));

        // Height-adaptive player stance: adult Horse (1.6m) -> TALL upright reach; baby foal (0.8m) -> LOW crouch
        assertEquals(PetEmoteMotionMath.TargetStance.TALL, PetEmoteMotionMath.stanceForHeight(1.6d, "HORSE"));
        assertEquals(PetEmoteMotionMath.TargetStance.LOW, PetEmoteMotionMath.stanceForHeight(0.8d, "HORSE"));
        assertEquals(PetEmoteMotionMath.TargetStance.MEDIUM, PetEmoteMotionMath.stanceForHeight(1.25d, "PANDA"));

        ActiveEmoteSample horseWashi = new ActiveEmoteSample("p", "horse", "HORSE", PetEmoteCodec.PHASE_WASHIWASHI, 0.8d, 0.6d, 1.0d, 1.6d, true);
        PlayerPose tallPose = PetEmoteMotionMath.evaluatePlayer3P(horseWashi, false, PetEmoteMotionMath.TargetStance.TALL);
        PlayerPose lowPose = PetEmoteMotionMath.evaluatePlayer3P(horseWashi, false, PetEmoteMotionMath.TargetStance.LOW);
        assertEquals(0.0f, tallPose.bodyTranslateY(), 1e-4f, "TALL mount stance stands upright without crouching");
        assertTrue(tallPose.rightArmPitch() < lowPose.rightArmPitch(), "TALL arms reach higher toward horse neck than LOW crouch");
        assertTrue(tallPose.headPitch() < 0.0f, "TALL stance looks level/slightly up at horse");

        // Horse CLIMAX rears upward with pawing front hooves; Panda CLIMAX rolls 360deg
        ActiveEmoteSample horseClimax = new ActiveEmoteSample("p", "horse", "HORSE", PetEmoteCodec.PHASE_CLIMAX, 1.0d, 0.55d, 1.0d, 1.55d, true);
        PetPose horsePose = PetEmoteMotionMath.evaluatePetPose(horseClimax, false);
        assertTrue(horsePose.pitchDeg() > 14.0f, "Horse CLIMAX rears chest/head upward (+XP pitch)");
        assertTrue(horsePose.limbPaddleAmp() > 0.4f, "Horse CLIMAX lifts & paws front hooves");

        ActiveEmoteSample pandaClimax = new ActiveEmoteSample("p", "panda", "PANDA", PetEmoteCodec.PHASE_CLIMAX, 1.0d, 0.55d, 1.0d, 1.55d, true);
        PetPose pandaPose = PetEmoteMotionMath.evaluatePetPose(pandaClimax, false);
        assertTrue(pandaPose.rollDeg() > 90.0f, "Panda CLIMAX performs roly-poly roll");
    }

    @Test
    void clientCatalogHas24NodesAnd8Accessories() {
        assertEquals(3, PetBuildClientCatalog.PATHS.size());
        assertEquals(24, PetBuildClientCatalog.NODES.size());
        assertEquals(8, PetBuildClientCatalog.ACCESSORIES.size());
        assertEquals(50, PetBuildClientCatalog.maxLevelForStars(5));
        assertEquals(2, PetBuildClientCatalog.accessorySlotsUnlocked(3));
        assertEquals(1, PetBuildClientCatalog.accessorySlotsUnlocked(2));
    }
}
