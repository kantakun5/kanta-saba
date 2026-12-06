package dev.fugu.companion.client.pet;

import dev.fugu.companion.client.pet.PetEmoteState.ActiveEmoteSample;
import java.util.Locale;

/**
 * Pure-Java 144 FPS procedural animation curves for B-201 ultra-rich petting & two-handed
 * washi-washi motions across:
 * <ul>
 *   <li>Player 3rd-person full-body crouch, head tilt, one-hand stroke, and two-hand alternating rub</li>
 *   <li>Player 1st-person bare-hand right stroke & dual-hand washi-washi</li>
 *   <li>All 7 pet species dedicated reactions (WOLF 180° belly-up roll, CAT side-roll, FOX hop,
 *       PARROT 360° dance, ALLAY sparkle-flip, AXOLOTL barrel-roll, TROPICAL_FISH figure-8)</li>
 * </ul>
 */
public final class PetEmoteMotionMath {
    private PetEmoteMotionMath() {}

    public record PlayerPose(
            float blend,
            float bodyTranslateY,
            float bodyPitch,
            float bodyYaw,
            float bodyRoll,
            float headPitch,
            float headYaw,
            float headRoll,
            float rightArmPitch,
            float rightArmYaw,
            float rightArmRoll,
            float leftArmPitch,
            float leftArmYaw,
            float leftArmRoll) {
        public static final PlayerPose NEUTRAL =
                new PlayerPose(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f);
    }

    public record FirstPersonHandsPose(
            float blend,
            boolean showLeftHand,
            float rightTx,
            float rightTy,
            float rightTz,
            float rightRotX,
            float rightRotY,
            float rightRotZ,
            float leftTx,
            float leftTy,
            float leftTz,
            float leftRotX,
            float leftRotY,
            float leftRotZ) {
        public static final FirstPersonHandsPose NEUTRAL =
                new FirstPersonHandsPose(0f, false, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f);
    }

    public record PetPose(
            float blend,
            float translateX,
            float translateY,
            float translateZ,
            float pitchDeg,
            float yawDeg,
            float rollDeg,
            float scaleX,
            float scaleY,
            float scaleZ,
            float limbPaddleAmp,
            float limbPaddleFreq,
            float tailWagAmp,
            float tailWagFreq,
            float headTiltRad) {
        public static final PetPose NEUTRAL =
                new PetPose(0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 1f, 1f, 0f, 0f, 0f, 0f, 0f);
    }

    public static float smoothBlend(ActiveEmoteSample sample) {
        if (sample == null || !sample.isActive()) {
            return 0f;
        }
        double in =
                PetEmoteCodec.PHASE_CLIMAX.equals(sample.phase())
                        ? 1.0d
                        : clamp01(sample.ageSec() / 0.16d);
        double out = clamp01(sample.remainingSec() / 0.24d);
        double smoothIn = in * in * (3.0d - 2.0d * in);
        double smoothOut = out * out * (3.0d - 2.0d * out);
        return (float) Math.min(smoothIn, smoothOut);
    }

    public static PlayerPose evaluatePlayer3P(ActiveEmoteSample sample, boolean reduceMotion) {
        float blend = smoothBlend(sample);
        if (blend <= 0.001f) {
            return PlayerPose.NEUTRAL;
        }
        double t = Math.max(0.0d, sample.ageSec());
        float amp = reduceMotion ? 0.38f : 1.0f;
        String phase = sample.phase();

        if (PetEmoteCodec.PHASE_CLIMAX.equals(phase)) {
            double c = clamp01(t / 0.35d);
            float nod = (float) Math.sin(t * 9.0d) * 0.14f * amp;
            float cheer = (float) Math.sin(c * Math.PI * 0.65d);
            return new PlayerPose(
                    blend,
                    -0.10f * amp * blend,
                    0.18f * amp,
                    0f,
                    (float) Math.sin(t * 5.0d) * 0.05f * amp,
                    0.35f * amp + nod,
                    0f,
                    0.14f * amp,
                    -1.25f - 0.35f * cheer * amp,
                    -0.25f * amp,
                    0.28f * amp,
                    -1.25f - 0.35f * cheer * amp,
                    0.25f * amp,
                    -0.28f * amp);
        }

        if (PetEmoteCodec.PHASE_WASHIWASHI.equals(phase)) {
            // Energetic deep crouch + rapid alternating TWO-HANDED washi-washi rub!
            float rubR = (float) Math.sin(t * 21.0d);
            float rubL = (float) Math.sin(t * 21.0d + Math.PI);
            float circleR = (float) Math.cos(t * 21.0d);
            float circleL = (float) Math.cos(t * 21.0d + Math.PI);
            float torsoSway = (float) Math.sin(t * 10.5d) * 0.09f * amp;
            return new PlayerPose(
                    blend,
                    -0.25f * amp * blend,
                    0.46f * amp,
                    torsoSway,
                    torsoSway * 0.55f,
                    0.58f * amp + (float) Math.sin(t * 10.5d) * 0.06f * amp,
                    torsoSway * 0.7f,
                    0.12f * amp * (float) Math.cos(t * 7.0d),
                    // Right arm reaching downward-forward & converging inward over pet
                    -0.90f + rubR * 0.22f * amp,
                    -0.42f + circleR * 0.14f * amp,
                    -0.14f + circleR * 0.08f * amp,
                    // Left arm reaching downward-forward & converging inward alternatingly!
                    -0.90f + rubL * 0.22f * amp,
                    0.42f + circleL * 0.14f * amp,
                    0.14f + circleL * 0.08f * amp);
        }

        // SOFT: affectionate gentle crouch + head tilt + smooth right-hand arc stroking
        float stroke = (float) Math.sin(t * 7.2d);
        float arc = (float) Math.cos(t * 7.2d);
        return new PlayerPose(
                blend,
                -0.14f * amp * blend,
                0.28f * amp,
                stroke * 0.04f * amp,
                0.03f * amp,
                0.44f * amp + stroke * 0.05f * amp,
                stroke * 0.06f * amp,
                0.18f * amp,
                // Right arm gentle forward stroke arc
                -0.96f + stroke * 0.22f * amp,
                -0.22f + arc * 0.20f * amp,
                -0.12f + arc * 0.10f * amp,
                // Left arm relaxed resting support
                -0.32f * amp,
                0.14f * amp,
                0.08f * amp);
    }

    public static FirstPersonHandsPose evaluateFirstPersonHands(ActiveEmoteSample sample, boolean reduceMotion) {
        float blend = smoothBlend(sample);
        if (blend <= 0.001f) {
            return FirstPersonHandsPose.NEUTRAL;
        }
        double t = Math.max(0.0d, sample.ageSec());
        float amp = reduceMotion ? 0.40f : 1.0f;
        String phase = sample.phase();

        // Offsets & angles are applied around the hand's own viewport pivot (±0.50, -0.45, -0.72)
        // so both bare arms stay squarely framed in lower-left / lower-right above the hotbar.
        if (PetEmoteCodec.PHASE_CLIMAX.equals(phase)) {
            float lift = (float) Math.sin(Math.min(1.0d, t / 0.45d) * Math.PI * 0.6d);
            return new FirstPersonHandsPose(
                    blend,
                    true,
                    -0.10f * amp,
                    0.18f + 0.08f * lift * amp,
                    -0.08f * amp,
                    -8f * amp,
                    10f * amp,
                    -8f * amp,
                    0.10f * amp,
                    0.18f + 0.08f * lift * amp,
                    -0.08f * amp,
                    -8f * amp,
                    -10f * amp,
                    8f * amp);
        }

        if (PetEmoteCodec.PHASE_WASHIWASHI.equals(phase)) {
            // Both bare hands enter viewport symmetrically and vigorously rub alternatingly!
            float rubR = (float) Math.sin(t * 21.0d);
            float rubL = (float) Math.sin(t * 21.0d + Math.PI);
            float swR = (float) Math.cos(t * 21.0d);
            float swL = (float) Math.cos(t * 21.0d + Math.PI);
            return new FirstPersonHandsPose(
                    blend,
                    true,
                    -0.14f + swR * 0.055f * amp,
                    0.16f + rubR * 0.055f * amp,
                    -0.10f + rubR * 0.055f * amp,
                    -14f + rubR * 14f * amp,
                    14f + swR * 10f * amp,
                    -10f + swR * 8f * amp,
                    0.14f + swL * 0.055f * amp,
                    0.16f + rubL * 0.055f * amp,
                    -0.10f + rubL * 0.055f * amp,
                    -14f + rubL * 14f * amp,
                    -14f + swL * 10f * amp,
                    10f + swL * 8f * amp);
        }

        // SOFT: gentle smooth right-hand stroke across lower-right/center viewport
        float stroke = (float) Math.sin(t * 7.2d);
        float arc = (float) Math.cos(t * 7.2d);
        return new FirstPersonHandsPose(
                blend,
                false,
                -0.14f + arc * 0.06f * amp,
                0.12f + stroke * 0.045f * amp,
                -0.08f + stroke * 0.05f * amp,
                -10f + stroke * 12f * amp,
                12f + arc * 8f * amp,
                -8f + arc * 6f * amp,
                0f,
                0f,
                0f,
                0f,
                0f,
                0f);
    }

    /** Evaluates dedicated 144 FPS reaction pose for all 7 pet species across SOFT / WASHIWASHI / CLIMAX. */
    public static PetPose evaluatePetPose(ActiveEmoteSample sample, boolean reduceMotion) {
        float blend = smoothBlend(sample);
        if (blend <= 0.001f) {
            return PetPose.NEUTRAL;
        }
        double t = Math.max(0.0d, sample.ageSec());
        float amp = reduceMotion ? 0.42f : 1.0f;
        String species = sample.species() == null ? "" : sample.species().trim().toUpperCase(Locale.ROOT);
        String phase = sample.phase();

        return switch (species) {
            case "WOLF" -> wolfPose(phase, t, blend, amp);
            case "CAT" -> catPose(phase, t, blend, amp);
            case "FOX" -> foxPose(phase, t, blend, amp);
            case "PARROT" -> parrotPose(phase, t, blend, amp);
            case "ALLAY" -> allayPose(phase, t, blend, amp);
            case "AXOLOTL" -> axolotlPose(phase, t, blend, amp);
            case "TROPICAL_FISH" -> tropicalFishPose(phase, t, blend, amp);
            default -> wolfPose(phase, t, blend, amp);
        };
    }

    private static PetPose wolfPose(String phase, double t, float blend, float amp) {
        if (PetEmoteCodec.PHASE_CLIMAX.equals(phase)) {
            // 180° belly-up roll around center pivot + 4-paw joyful paddle!
            double rollIn = clamp01(t / 0.30d);
            float smoothRoll = (float) (rollIn * rollIn * (3.0d - 2.0d * rollIn));
            float wiggle = (float) Math.sin(t * 18.0d) * 10f * amp;
            float rollDeg = (180f * smoothRoll * (amp < 0.8f ? 0.5f : 1.0f)) + wiggle;
            float lift = 0.06f * smoothRoll * (amp < 0.8f ? 0.5f : 1.0f) + (float) Math.abs(Math.sin(t * 12.0d)) * 0.02f * amp;
            return new PetPose(blend, 0f, lift, 0f, -4f * amp, 0f, rollDeg, 1.04f, 0.96f, 1.04f, 0.38f * amp, 20f, 0.95f * amp, 24f, 0.22f * amp);
        }
        if (PetEmoteCodec.PHASE_WASHIWASHI.equals(phase)) {
            // Squish & vigorous wiggle + turbo tail wag (tilted gently up toward petting hands)!
            float sq = (float) Math.sin(t * 20.0d) * 0.06f * amp;
            float roll = (float) Math.sin(t * 16.0d) * 12f * amp;
            return new PetPose(blend, 0f, 0.02f * amp, 0f, -4f * amp, (float) Math.sin(t * 14.0d) * 8f * amp, roll, 1.06f + sq, 0.91f - sq, 1.06f + sq, 0.28f * amp, 16f, 1.1f * amp, 24f, 0.28f * amp);
        }
        // SOFT: affectionate head nuzzle + gentle tail wag
        float sw = (float) Math.sin(t * 6.5d);
        return new PetPose(blend, 0f, 0f, 0f, -5f * amp + sw * 4f * amp, sw * 6f * amp, sw * 5f * amp, 1.03f, 0.96f, 1.03f, 0.1f * amp, 8f, 0.7f * amp, 14f, 0.22f * amp);
    }

    private static PetPose catPose(String phase, double t, float blend, float amp) {
        if (PetEmoteCodec.PHASE_CLIMAX.equals(phase)) {
            // Side-roll belly display + kneading purr wiggle
            double rollIn = clamp01(t / 0.35d);
            float smooth = (float) (rollIn * rollIn * (3.0d - 2.0d * rollIn));
            float purr = (float) Math.sin(t * 14.0d) * 6f * amp;
            return new PetPose(blend, 0f, 0.06f * smooth * amp, 0f, -4f * amp, 0f, 108f * smooth * amp + purr, 1.04f, 0.96f, 1.05f, 0.65f * amp, 14f, 0.6f * amp, 12f, 0.2f * amp);
        }
        if (PetEmoteCodec.PHASE_WASHIWASHI.equals(phase)) {
            // Fluffy squish + rapid kneading
            float sq = (float) Math.sin(t * 18.0d) * 0.05f * amp;
            return new PetPose(blend, 0f, 0.03f * amp, 0f, -8f * amp, (float) Math.sin(t * 11.0d) * 7f * amp, (float) Math.sin(t * 14.0d) * 11f * amp, 1.05f + sq, 0.93f - sq, 1.05f, 0.45f * amp, 15f, 0.8f * amp, 16f, 0.25f * amp);
        }
        // SOFT: back arch stretch
        float arch = (float) Math.sin(t * 5.0d) * 0.06f * amp;
        return new PetPose(blend, 0f, 0.04f * amp, 0f, -10f * amp, 0f, (float) Math.sin(t * 6.0d) * 4f * amp, 0.98f, 1.06f + arch, 1.04f, 0.2f * amp, 8f, 0.5f * amp, 10f, 0.16f * amp);
    }

    private static PetPose foxPose(String phase, double t, float blend, float amp) {
        if (PetEmoteCodec.PHASE_CLIMAX.equals(phase)) {
            // Joyful bouncy hop!
            float hop = (float) Math.abs(Math.sin(t * 11.0d)) * 0.34f * amp;
            float spin = (float) Math.sin(t * 11.0d) * 24f * amp;
            return new PetPose(blend, 0f, hop, 0f, -12f * amp * (float) Math.sin(t * 11.0d), spin, (float) Math.cos(t * 11.0d) * 10f * amp, 0.96f, 1.08f, 0.96f, 0.7f * amp, 18f, 1.0f * amp, 20f, 0.3f * amp);
        }
        if (PetEmoteCodec.PHASE_WASHIWASHI.equals(phase)) {
            float sq = (float) Math.sin(t * 20.0d) * 0.06f * amp;
            return new PetPose(blend, 0f, (float) Math.abs(Math.sin(t * 16.0d)) * 0.07f * amp, 0f, 4f * amp, (float) Math.sin(t * 15.0d) * 12f * amp, (float) Math.sin(t * 18.0d) * 12f * amp, 1.07f + sq, 0.90f - sq, 1.07f, 0.4f * amp, 16f, 1.1f * amp, 22f, 0.35f * amp);
        }
        // SOFT: curled snuggle & ear twitch
        float sw = (float) Math.sin(t * 7.0d);
        return new PetPose(blend, 0f, 0f, 0f, 4f * amp, sw * 10f * amp, sw * 6f * amp, 1.04f, 0.94f, 1.04f, 0.1f * amp, 8f, 0.7f * amp, 14f, 0.28f * amp);
    }

    private static PetPose parrotPose(String phase, double t, float blend, float amp) {
        if (PetEmoteCodec.PHASE_CLIMAX.equals(phase)) {
            // 360° celebratory spin dance!
            float yaw = (float) ((t * 380.0d * amp) % 360.0d);
            float bob = 0.16f * amp + (float) Math.abs(Math.sin(t * 14.0d)) * 0.14f * amp;
            return new PetPose(blend, 0f, bob, 0f, -8f * amp, yaw, (float) Math.sin(t * 16.0d) * 14f * amp, 1.04f, 1.04f, 1.04f, 0.95f * amp, 28f, 0.9f * amp, 20f, 0.35f * amp);
        }
        if (PetEmoteCodec.PHASE_WASHIWASHI.equals(phase)) {
            float hop = (float) Math.abs(Math.sin(t * 18.0d)) * 0.10f * amp;
            return new PetPose(blend, 0f, hop, 0f, 0f, (float) Math.sin(t * 16.0d) * 26f * amp, (float) Math.cos(t * 18.0d) * 16f * amp, 1.06f, 0.93f, 1.06f, 0.85f * amp, 26f, 0.8f * amp, 18f, 0.4f * amp);
        }
        // SOFT: wing flutter + cute head tilt
        float bob = (float) Math.sin(t * 9.0d) * 0.04f * amp;
        return new PetPose(blend, 0f, Math.max(0f, bob), 0f, 0f, (float) Math.sin(t * 6.0d) * 14f * amp, 12f * amp * (float) Math.cos(t * 6.0d), 1.02f, 0.98f, 1.02f, 0.55f * amp, 18f, 0.5f * amp, 12f, 0.35f * amp);
    }

    private static PetPose allayPose(String phase, double t, float blend, float amp) {
        if (PetEmoteCodec.PHASE_CLIMAX.equals(phase)) {
            // Sparkle flip spin!
            float yaw = (float) ((t * 420.0d * amp) % 360.0d);
            float pitch = (float) Math.sin(t * 10.0d) * 35f * amp;
            float bob = 0.22f * amp + (float) Math.sin(t * 12.0d) * 0.12f * amp;
            return new PetPose(blend, 0f, bob, 0f, pitch, yaw, (float) Math.cos(t * 12.0d) * 20f * amp, 1.05f, 1.05f, 1.05f, 0.9f * amp, 24f, 0f, 0f, 0.3f * amp);
        }
        if (PetEmoteCodec.PHASE_WASHIWASHI.equals(phase)) {
            float bob = 0.10f * amp + (float) Math.sin(t * 16.0d) * 0.08f * amp;
            return new PetPose(blend, (float) Math.sin(t * 12.0d) * 0.06f * amp, bob, 0f, 14f * amp, (float) Math.sin(t * 14.0d) * 28f * amp, (float) Math.cos(t * 16.0d) * 18f * amp, 1.06f, 0.94f, 1.06f, 0.8f * amp, 22f, 0f, 0f, 0.3f * amp);
        }
        // SOFT: gentle hug sway
        float sw = (float) Math.sin(t * 6.5d);
        return new PetPose(blend, sw * 0.04f * amp, 0.06f * amp + (float) Math.cos(t * 6.5d) * 0.04f * amp, 0f, 8f * amp, sw * 16f * amp, sw * 12f * amp, 1.02f, 1.0f, 1.02f, 0.45f * amp, 14f, 0f, 0f, 0.22f * amp);
    }

    private static PetPose axolotlPose(String phase, double t, float blend, float amp) {
        if (PetEmoteCodec.PHASE_CLIMAX.equals(phase)) {
            // Barrel-roll happy swim!
            float roll = (float) ((t * 420.0d * amp) % 360.0d);
            float bob = 0.24f * amp + (float) Math.abs(Math.sin(t * 10.0d)) * 0.12f * amp;
            return new PetPose(blend, 0f, bob, 0f, (float) Math.sin(t * 10.0d) * 12f * amp, (float) Math.cos(t * 8.0d) * 18f * amp, roll, 1.05f, 0.96f, 1.05f, 0.8f * amp, 22f, 1.0f * amp, 24f, 0.25f * amp);
        }
        if (PetEmoteCodec.PHASE_WASHIWASHI.equals(phase)) {
            // Squishy cheek nuzzle + gill flutter
            float sq = (float) Math.sin(t * 18.0d) * 0.07f * amp;
            return new PetPose(blend, 0f, 0.04f * amp, 0f, -6f * amp, (float) Math.sin(t * 14.0d) * 16f * amp, (float) Math.cos(t * 16.0d) * 14f * amp, 1.08f + sq, 0.90f - sq, 1.08f, 0.5f * amp, 18f, 0.9f * amp, 20f, 0.3f * amp);
        }
        // SOFT: cheek squish nuzzle
        float sw = (float) Math.sin(t * 7.0d);
        return new PetPose(blend, 0f, 0.02f * amp, 0f, -4f * amp, sw * 12f * amp, sw * 8f * amp, 1.04f, 0.95f, 1.04f, 0.25f * amp, 12f, 0.6f * amp, 14f, 0.22f * amp);
    }

    private static PetPose tropicalFishPose(String phase, double t, float blend, float amp) {
        if (PetEmoteCodec.PHASE_CLIMAX.equals(phase)) {
            // Figure-8 sparkle dance!
            float tx = (float) Math.sin(t * 7.5d) * 0.22f * amp;
            float tz = (float) Math.sin(t * 15.0d) * 0.11f * amp;
            float ty = 0.18f * amp + (float) Math.cos(t * 12.0d) * 0.08f * amp;
            float yaw = (float) Math.cos(t * 7.5d) * 45f * amp;
            return new PetPose(blend, tx, ty, tz, (float) Math.sin(t * 15.0d) * 16f * amp, yaw, (float) Math.sin(t * 15.0d) * 18f * amp, 1.06f, 1.06f, 1.06f, 0.9f * amp, 28f, 1.2f * amp, 30f, 0.2f * amp);
        }
        if (PetEmoteCodec.PHASE_WASHIWASHI.equals(phase)) {
            float wig = (float) Math.sin(t * 24.0d);
            return new PetPose(blend, wig * 0.05f * amp, 0.08f * amp, 0f, 0f, wig * 28f * amp, wig * 16f * amp, 1.05f, 0.95f, 1.05f, 0.7f * amp, 24f, 1.0f * amp, 26f, 0.2f * amp);
        }
        // SOFT: rapid happy fin wiggle
        float wig = (float) Math.sin(t * 14.0d);
        return new PetPose(blend, wig * 0.03f * amp, 0.04f * amp, 0f, 0f, wig * 16f * amp, wig * 8f * amp, 1.02f, 0.98f, 1.02f, 0.4f * amp, 16f, 0.7f * amp, 18f, 0.15f * amp);
    }

    private static double clamp01(double v) {
        if (!Double.isFinite(v)) return 0.0d;
        return Math.max(0.0d, Math.min(1.0d, v));
    }
}
