package dev.fugu.companion.client.pet;

import java.util.Locale;

/**
 * Pure-Java deterministic 144 FPS motion math for B-207 3D front-cradle pet carrying (3P two-armed
 * chest hug + 1P cozy bare-hands peek below crosshair) across all 7 contract pet species.
 */
public final class PetCarryMotionMath {
    private PetCarryMotionMath() {}

    public record CradleArmsPose(
            float rightArmXRot,
            float rightArmYRot,
            float rightArmZRot,
            float leftArmXRot,
            float leftArmYRot,
            float leftArmZRot,
            float petBobYPx,
            float petSwayRollDeg,
            float petHeadYawDeg,
            float petHeadPitchDeg,
            float tailWagRad) {}

    public record FirstPersonCradlePose(
            float rightTx,
            float rightTy,
            float rightTz,
            float rightRotXDeg,
            float rightRotYDeg,
            float rightRotZDeg,
            float leftTx,
            float leftTy,
            float leftTz,
            float leftRotXDeg,
            float leftRotYDeg,
            float leftRotZDeg,
            float petTx,
            float petTy,
            float petTz,
            float petYawDeg,
            float petPitchDeg,
            float petRollDeg) {}

    public static boolean isAquaticSpecies(String species) {
        if (species == null || species.isBlank()) {
            return false;
        }
        String key = species.trim().toUpperCase(Locale.ROOT);
        return PetBackAccessorySnapshot.SPECIES_AXOLOTL.equals(key)
                || PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH.equals(key);
    }

    public static boolean isTinySpecies(String species) {
        if (species == null || species.isBlank()) {
            return false;
        }
        String key = species.trim().toUpperCase(Locale.ROOT);
        return PetBackAccessorySnapshot.SPECIES_PARROT.equals(key)
                || PetBackAccessorySnapshot.SPECIES_ALLAY.equals(key);
    }

    /**
     * Evaluates the 3rd-person chest-cradling arm angles (radians, Minecraft PlayerModel space) and
     * cradled pet micro-motion for smooth 144 FPS rendering.
     */
    public static CradleArmsPose evaluate3PCradle(
            String species,
            float ageTicks,
            float walkSpeed,
            boolean sneaking,
            boolean reduceMotion) {
        double t = Float.isFinite(ageTicks) ? ageTicks : 0.0;
        float walk = Float.isFinite(walkSpeed) ? Math.max(0.0f, Math.min(1.5f, walkSpeed)) : 0.0f;
        float m = reduceMotion ? 0.22f : 1.0f;

        boolean aquatic = isAquaticSpecies(species);
        boolean tiny = isTinySpecies(species);

        // Base arm angles: forearms form a warm supporting cradle tray below the pet's collar/head
        // (-xRot lifts forward, +/-yRot wraps gently inward without crossing into the pet's face)
        float baseX = aquatic ? -0.96f : (tiny ? -0.82f : -0.82f);
        float baseInwardY = aquatic ? 0.24f : (tiny ? 0.24f : 0.25f);
        float baseOutRollZ = aquatic ? 0.08f : (tiny ? 0.14f : 0.12f);
        if (sneaking) {
            baseX += 0.04f;
        }

        float breathe = (float) Math.sin(t * 0.11) * 0.028f * m;
        float walkBob = (float) Math.abs(Math.sin(t * 0.48)) * walk * 0.075f * m;
        float sway = (float) Math.sin(t * 0.24) * (0.014f + walk * 0.032f) * m;

        float rightX = baseX - breathe - walkBob;
        float leftX = baseX - breathe - walkBob * 0.94f;
        float rightY = -baseInwardY + sway;
        float leftY = baseInwardY + sway;
        float rightZ = baseOutRollZ + sway * 0.45f;
        float leftZ = -baseOutRollZ + sway * 0.45f;

        float petBobYPx = -(breathe * 9.5f + walkBob * 7.0f);
        float petSwayRollDeg = (float) Math.sin(t * 0.095) * (2.6f + walk * 3.0f) * m;
        float petHeadYawDeg = (float) Math.sin(t * 0.055) * 14.0f * m;
        float petHeadPitchDeg = -6.0f + (float) Math.sin(t * 0.085 + 0.7) * 4.5f * m;
        float tailWagRad = (float) Math.sin(t * (reduceMotion ? 0.16 : 0.34 + walk * 0.35)) * (0.42f + walk * 0.22f) * m;

        return new CradleArmsPose(
                rightX,
                rightY,
                rightZ,
                leftX,
                leftY,
                leftZ,
                petBobYPx,
                petSwayRollDeg,
                petHeadYawDeg,
                petHeadPitchDeg,
                tailWagRad);
    }

    /**
     * Evaluates the 1st-person bare-hands cradling arms and bottom-center pet peek offset.
     * Keeps the pet cleanly below the center crosshair so forward gameplay sightline stays 100% clear.
     */
    public static FirstPersonCradlePose evaluateFirstPerson(
            String species,
            float ageTicks,
            float walkSpeed,
            boolean sneaking,
            boolean reduceMotion) {
        double t = Float.isFinite(ageTicks) ? ageTicks : 0.0;
        float walk = Float.isFinite(walkSpeed) ? Math.max(0.0f, Math.min(1.5f, walkSpeed)) : 0.0f;
        float m = reduceMotion ? 0.20f : 1.0f;
        boolean aquatic = isAquaticSpecies(species);

        float breatheY = (float) Math.sin(t * 0.11) * 0.012f * m;
        float stepY = (float) Math.abs(Math.sin(t * 0.46)) * walk * 0.022f * m;
        float swayX = (float) Math.sin(t * 0.23) * (0.006f + walk * 0.012f) * m;
        float sneakDrop = sneaking ? -0.025f : 0.0f;

        // Both forearms frame a clean U-shaped cradle at the lower-left & lower-right edges of 1P view
        float armInwardX = aquatic ? 0.05f : 0.06f;
        float armDropY = -0.07f + breatheY + stepY + sneakDrop;
        float armForwardZ = -0.04f;

        float rightTx = -armInwardX + swayX;
        float rightTy = armDropY;
        float rightTz = armForwardZ;
        float rightRotX = 12.0f + breatheY * 80.0f;
        float rightRotY = 17.0f;
        float rightRotZ = -12.0f;

        float leftTx = armInwardX + swayX;
        float leftTy = armDropY;
        float leftTz = armForwardZ;
        float leftRotX = 12.0f + breatheY * 80.0f;
        float leftRotY = -17.0f;
        float leftRotZ = 12.0f;

        // Pet centered cleanly at X=0 between both arms: muzzle & red collar sit completely ABOVE hearts/XP
        // bar while ear tips remain ~10% below center crosshair for 100% unobstructed gameplay sightline
        float petTx = swayX * 0.65f;
        float petTy = (aquatic ? -0.32f : -0.26f) + breatheY * 1.05f + stepY * 0.95f + sneakDrop;
        float petTz = aquatic ? -0.82f : -0.80f;
        // 180 deg faces snout/eyes straight back toward the player (+/-8 deg gentle head look-around)
        float petYawDeg = (aquatic ? 105.0f : 180.0f) + (float) Math.sin(t * 0.055) * 8.0f * m;
        float petPitchDeg = -10.0f + (float) Math.sin(t * 0.085 + 0.5) * 3.0f * m;
        float petRollDeg = (float) Math.sin(t * 0.095) * 2.5f * m;

        return new FirstPersonCradlePose(
                rightTx,
                rightTy,
                rightTz,
                rightRotX,
                rightRotY,
                rightRotZ,
                leftTx,
                leftTy,
                leftTz,
                leftRotX,
                leftRotY,
                leftRotZ,
                petTx,
                petTy,
                petTz,
                petYawDeg,
                petPitchDeg,
                petRollDeg);
    }
}
