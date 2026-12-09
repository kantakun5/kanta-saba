package dev.fugu.companion.client.pet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import dev.fugu.companion.client.pet.PetCarryMotionMath.CradleArmsPose;
import dev.fugu.companion.client.pet.PetCarryMotionMath.FirstPersonCradlePose;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PetCarryMotionMathTest {

    @Test
    void frontCradleStyleRoundTripsCleanlyOverFpb1Wire() {
        String playerUuid = UUID.randomUUID().toString();
        String petUuid = UUID.randomUUID().toString();
        BackEntry entry = new BackEntry(
                playerUuid,
                petUuid,
                PetBackAccessorySnapshot.SPECIES_WOLF,
                PetBackAccessorySnapshot.STYLE_FRONT_CRADLE,
                "ポチ",
                15,
                0xD6CFC2,
                0xFFFFFF,
                0xD93832,
                "PALE",
                false,
                0,
                false,
                "",
                List.of());
        PetBackAccessorySnapshot snap = new PetBackAccessorySnapshot(1, List.of(entry));
        byte[] wire = PetBackAccessoryCodec.encode(snap);
        PetBackAccessorySnapshot decoded = PetBackAccessoryCodec.decode(wire);
        assertEquals(1, decoded.entries().size());
        BackEntry out = decoded.entries().get(0);
        assertEquals(PetBackAccessorySnapshot.STYLE_FRONT_CRADLE, out.carrierStyle());
        assertTrue(PetBackAccessorySnapshot.isFrontCradle(out.carrierStyle()));
        assertFalse(PetBackAccessorySnapshot.isFrontCradle(PetBackAccessorySnapshot.STYLE_BONESY_CRATE));
    }

    @Test
    void evaluate3PCradleWrapsBothArmsInwardForAllSevenSpecies() {
        String[] allSeven = {
            PetBackAccessorySnapshot.SPECIES_WOLF,
            PetBackAccessorySnapshot.SPECIES_CAT,
            PetBackAccessorySnapshot.SPECIES_FOX,
            PetBackAccessorySnapshot.SPECIES_PARROT,
            PetBackAccessorySnapshot.SPECIES_ALLAY,
            PetBackAccessorySnapshot.SPECIES_AXOLOTL,
            PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH
        };
        for (String species : allSeven) {
            CradleArmsPose pose = PetCarryMotionMath.evaluate3PCradle(species, 40.0f, 0.4f, false, false);
            assertTrue(pose.rightArmXRot() < -0.75f, species + " right arm lifted forward");
            assertTrue(pose.leftArmXRot() < -0.75f, species + " left arm lifted forward");
            assertTrue(pose.rightArmYRot() < -0.15f, species + " right arm hugged inward");
            assertTrue(pose.leftArmYRot() > 0.15f, species + " left arm hugged inward");
            assertTrue(Float.isFinite(pose.petBobYPx()));
            assertTrue(Float.isFinite(pose.tailWagRad()));
        }
        CradleArmsPose wolf = PetCarryMotionMath.evaluate3PCradle("WOLF", 20.0f, 0.0f, false, false);
        CradleArmsPose axolotl = PetCarryMotionMath.evaluate3PCradle("AXOLOTL", 20.0f, 0.0f, false, false);
        // Aquatic bowl holds slightly higher/wider around the glass bowl walls
        assertTrue(axolotl.rightArmXRot() < wolf.rightArmXRot());
    }

    @Test
    void evaluateFirstPersonKeepsPetBelowCrosshairAndRespectsReduceMotion() {
        FirstPersonCradlePose normal = PetCarryMotionMath.evaluateFirstPerson("WOLF", 14.0f, 0.8f, false, false);
        FirstPersonCradlePose reduced = PetCarryMotionMath.evaluateFirstPerson("WOLF", 14.0f, 0.8f, false, true);
        assertTrue(normal.petTy() < -0.20f, "1P pet must stay cleanly below center crosshair");
        assertTrue(normal.petTz() < -0.60f, "1P pet must sit forward of camera near plane");
        assertTrue(normal.rightTx() < 0.0f && normal.leftTx() > 0.0f, "1P arms hug inward symmetrically");
        assertTrue(Math.abs(reduced.petRollDeg()) < Math.abs(normal.petRollDeg()) + 1e-4f);
        // NaN safety
        FirstPersonCradlePose nanSafe = PetCarryMotionMath.evaluateFirstPerson("CAT", Float.NaN, Float.POSITIVE_INFINITY, true, false);
        assertTrue(Float.isFinite(nanSafe.petTy()));
        assertTrue(Float.isFinite(nanSafe.rightRotXDeg()));
    }
}
