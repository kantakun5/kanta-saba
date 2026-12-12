package dev.fugu.companion.client.boss;

import dev.fugu.companion.client.boss.AshvaldSkeletonMath.BoneId;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.BonePose;
import java.util.EnumMap;

/**
 * 144fps nonlinear motion evaluator for all 10 Ashvald boss animation clips.
 * Encodes Soulslike weight and delay: heavy windup crouch -> tense delay hold ->
 * IN_QUINT 0.14s explosive swing -> hit-stop -> grounded follow-through.
 */
public final class AshvaldMotionLibrary {

    private AshvaldMotionLibrary() {}

    public record MotionSample(
            int motionId,
            float progress,
            EnumMap<BoneId, BonePose> bonePoses,
            boolean slashActive,
            boolean weaponDragging,
            boolean impactFrame,
            float swordWindForce,
            float ignitionWaveProgress,
            float emissiveBoost) {}

    public static MotionSample evaluate(int motionId, int elapsedMs, int durationMs, int phase) {
        float p;
        if (durationMs <= 0) {
            p = 0.0f;
        } else if (motionId == BossRenderSnapshot.MOTION_IDLE
                || motionId == BossRenderSnapshot.MOTION_WALK_DRAG) {
            p = Math.floorMod(elapsedMs, durationMs) / (float) durationMs;
        } else {
            p = Math.clamp(elapsedMs / (float) durationMs, 0.0f, 1.0f);
        }
        return evaluate(motionId, p, phase);
    }

    public static MotionSample evaluate(int motionId, float rawProgress, int phase) {
        float p = Float.isFinite(rawProgress) ? Math.clamp(rawProgress, 0.0f, 1.0f) : 0.0f;
        boolean p2 = phase >= 2;
        return switch (motionId) {
            case BossRenderSnapshot.MOTION_WALK_DRAG -> evalWalkDrag(p, p2);
            case BossRenderSnapshot.MOTION_DELAYED_CLEAVE -> evalDelayedCleave(p, p2);
            case BossRenderSnapshot.MOTION_DRAG_LUNGE -> evalDragLunge(p, p2);
            case BossRenderSnapshot.MOTION_FEINT_COUNTER -> evalFeintCounter(p, p2);
            case BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS -> evalDelayedAshPillars(p, p2);
            case BossRenderSnapshot.MOTION_PHASE2_IGNITE -> evalPhase2Ignite(p);
            case BossRenderSnapshot.MOTION_SKY_METEOR_SLAM -> evalSkyMeteorSlam(p);
            case BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT -> evalMoltenJudgment(p);
            case BossRenderSnapshot.MOTION_DEFEAT -> evalDefeat(p, p2);
            default -> evalIdle(p, p2);
        };
    }

    // --- Nonlinear easing curves ---

    public static float easeInQuad(float t) {
        float c = Math.clamp(t, 0.0f, 1.0f);
        return c * c;
    }

    public static float easeOutCubic(float t) {
        float c = 1.0f - Math.clamp(t, 0.0f, 1.0f);
        return 1.0f - c * c * c;
    }

    public static float easeInOutCubic(float t) {
        float c = Math.clamp(t, 0.0f, 1.0f);
        return c < 0.5f ? 4.0f * c * c * c : 1.0f - (float) Math.pow(-2.0 * c + 2.0, 3) / 2.0f;
    }

    /** Signature Soulslike explosive release curve (0.14s cleave snap). */
    public static float easeInQuint(float t) {
        float c = Math.clamp(t, 0.0f, 1.0f);
        return c * c * c * c * c;
    }

    public static float easeOutQuint(float t) {
        float c = 1.0f - Math.clamp(t, 0.0f, 1.0f);
        return 1.0f - c * c * c * c * c;
    }

    private static float seg(float p, float start, float end) {
        if (end <= start) {
            return p >= end ? 1.0f : 0.0f;
        }
        return Math.clamp((p - start) / (end - start), 0.0f, 1.0f);
    }

    private static EnumMap<BoneId, BonePose> baseStance() {
        EnumMap<BoneId, BonePose> m = new EnumMap<>(BoneId.class);
        for (BoneId id : BoneId.values()) {
            m.put(id, BonePose.ZERO);
        }
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(6, 0, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(4, -6, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(-4, 6, 0));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(8, 0, 12));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-18, 0, 0));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(16, -8, -14));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-22, 0, 0));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(38, 0, -10));
        return m;
    }

    private static MotionSample evalIdle(float p, boolean p2) {
        EnumMap<BoneId, BonePose> m = baseStance();
        float breath = (float) Math.sin(p * Math.PI * 2.0);
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, breath * 0.035f, 0, 0, 0, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(4 + breath * 2.5f, -6 + breath * 1.5f, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(-4 - breath * 1.8f, 6 - breath * 2.0f, 0));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(16 + breath * 3.0f, -8, -14));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(40 - breath * 2.0f, 0, -10));
        return new MotionSample(
                BossRenderSnapshot.MOTION_IDLE, p, m, false, false, false, 0.05f, p2 ? 1.0f : 0.0f, p2 ? 0.55f : 0.2f);
    }

    private static MotionSample evalWalkDrag(float p, boolean p2) {
        EnumMap<BoneId, BonePose> m = baseStance();
        float cycle = (float) (p * Math.PI * 2.0);
        float s = (float) Math.sin(cycle);
        float c = (float) Math.cos(cycle);
        float bob = Math.abs(c) * 0.09f - 0.05f;

        m.put(BoneId.PELVIS, BonePose.ofDeg(0, bob, 0, 4, s * 7.0f, s * 2.5f));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(10, -s * 5.0f, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(8, -12 - s * 6.0f, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(-10, 12, 0));

        // Heavy stride legs
        m.put(BoneId.L_THIGH, BonePose.rotDeg(s * 28.0f, 0, 2));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(Math.max(0.0f, -s * 34.0f), 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-s * 28.0f, 0, -2));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(Math.max(0.0f, s * 34.0f), 0, 0));

        // Right arm drags the 6.4m greatsword behind along the ground
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(34 + s * 6.0f, -14, -18));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-10, 0, 0));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(78 + c * 3.0f, -12, -8));

        // Left arm counter-balances
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-12 - s * 18.0f, 0, 16));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-26, 0, 0));

        return new MotionSample(
                BossRenderSnapshot.MOTION_WALK_DRAG, p, m, false, true, false, 0.18f, p2 ? 1.0f : 0.0f, p2 ? 0.65f : 0.25f);
    }

    private static MotionSample evalDelayedCleave(float p, boolean p2) {
        EnumMap<BoneId, BonePose> m = baseStance();
        float torsoYaw;
        float torsoPitch;
        float rArmPitch;
        float rArmYaw;
        float swordPitch;
        float swordRoll;
        float crouchY;
        boolean slash = false;
        boolean impact = false;
        float wind = 0.1f;

        if (p < 0.42f) {
            // Deep heavy windup crouch & draw-back
            float t = easeOutCubic(seg(p, 0.0f, 0.42f));
            crouchY = -0.26f * t;
            torsoYaw = -72.0f * t;
            torsoPitch = 14.0f * t;
            rArmPitch = -88.0f * t;
            rArmYaw = -42.0f * t;
            swordPitch = 38.0f - 58.0f * t;
            swordRoll = -10.0f - 55.0f * t;
            wind = 0.25f * t;
        } else if (p < 0.60f) {
            // Signature FromSoft tense delay hold with micro-tremor
            float t = seg(p, 0.42f, 0.60f);
            float tremor = (float) Math.sin(t * Math.PI * 10.0) * 1.4f;
            crouchY = -0.26f - 0.04f * t;
            torsoYaw = -72.0f - 6.0f * t + tremor;
            torsoPitch = 14.0f + 4.0f * t;
            rArmPitch = -88.0f - 6.0f * t;
            rArmYaw = -42.0f - 4.0f * t;
            swordPitch = -20.0f + tremor;
            swordRoll = -65.0f;
            wind = 0.15f;
        } else if (p < 0.68f) {
            // 0.14s explosive IN_QUINT 220-degree horizontal cleave
            float t = easeInQuint(seg(p, 0.60f, 0.68f));
            crouchY = -0.30f + 0.18f * t;
            torsoYaw = -78.0f + 168.0f * t;
            torsoPitch = 18.0f + 8.0f * t;
            rArmPitch = -94.0f + 124.0f * t;
            rArmYaw = -46.0f + 122.0f * t;
            swordPitch = -20.0f + 98.0f * t;
            swordRoll = -65.0f + 145.0f * t;
            slash = true;
            impact = t > 0.72f;
            wind = 1.0f;
        } else if (p < 0.74f) {
            // Hit-stop weight freeze
            crouchY = -0.12f;
            torsoYaw = 90.0f;
            torsoPitch = 26.0f;
            rArmPitch = 30.0f;
            rArmYaw = 76.0f;
            swordPitch = 78.0f;
            swordRoll = 80.0f;
            wind = 0.45f;
        } else if (p < 0.86f) {
            // Reverse backhand cleave follow-up
            float t = easeInQuint(seg(p, 0.74f, 0.86f));
            crouchY = -0.12f + 0.06f * t;
            torsoYaw = 90.0f - 155.0f * t;
            torsoPitch = 26.0f - 12.0f * t;
            rArmPitch = 30.0f - 95.0f * t;
            rArmYaw = 76.0f - 128.0f * t;
            swordPitch = 78.0f - 62.0f * t;
            swordRoll = 80.0f - 135.0f * t;
            slash = t > 0.25f;
            impact = t > 0.80f;
            wind = 0.85f;
        } else {
            // Heavy recovery back to stance
            float t = easeOutCubic(seg(p, 0.86f, 1.0f));
            crouchY = -0.06f * (1.0f - t);
            torsoYaw = -65.0f * (1.0f - t);
            torsoPitch = 14.0f * (1.0f - t);
            rArmPitch = -65.0f + 81.0f * t;
            rArmYaw = -52.0f + 44.0f * t;
            swordPitch = 16.0f + 22.0f * t;
            swordRoll = -55.0f + 45.0f * t;
            wind = 0.2f * (1.0f - t);
        }

        m.put(BoneId.PELVIS, BonePose.ofDeg(0, crouchY, 0, torsoPitch * 0.35f, torsoYaw * 0.45f, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(torsoPitch * 0.65f, torsoYaw * 0.55f, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(-torsoPitch * 0.4f, -torsoYaw * 0.35f, 0));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(rArmPitch, rArmYaw, -18));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-18, 0, 0));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(swordPitch, 0, swordRoll));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(18, -torsoYaw * 0.2f, 24));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-crouchY * 75.0f, 0, 4));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(-crouchY * 110.0f, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-crouchY * 60.0f, 0, -4));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(-crouchY * 95.0f, 0, 0));

        return new MotionSample(
                BossRenderSnapshot.MOTION_DELAYED_CLEAVE,
                p, m, slash, false, impact, wind, p2 ? 1.0f : 0.0f, slash ? 1.0f : (p2 ? 0.7f : 0.3f));
    }

    private static MotionSample evalDragLunge(float p, boolean p2) {
        EnumMap<BoneId, BonePose> m = baseStance();
        boolean dragging = p < 0.58f;
        boolean slash = p >= 0.58f && p <= 0.76f;
        boolean impact = p >= 0.68f && p <= 0.74f;
        float wind;

        if (p < 0.58f) {
            float t = easeOutCubic(seg(p, 0.0f, 0.22f));
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.34f * t, 0.15f * t, 28 * t, -20 * t, 0));
            m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(22 * t, -18 * t, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(48 * t, -22 * t, -20));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(88 * t, -10, -14));
            m.put(BoneId.L_THIGH, BonePose.rotDeg(-34 * t, 0, 6));
            m.put(BoneId.R_THIGH, BonePose.rotDeg(38 * t, 0, -6));
            wind = 0.65f * t;
        } else if (p < 0.76f) {
            // Explosive upward launch uppercut
            float t = easeInQuint(seg(p, 0.58f, 0.76f));
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.34f + 0.46f * t, 0.15f * (1 - t), 28 - 44 * t, -20 + 68 * t, 0));
            m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(22 - 40 * t, -18 + 56 * t, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(48 - 175 * t, -22 + 40 * t, -14));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(88 - 135 * t, 0, -14 + 28 * t));
            wind = 1.0f;
        } else {
            float t = easeOutCubic(seg(p, 0.76f, 1.0f));
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, 0.12f * (1 - t), 0, -16 * (1 - t), 48 * (1 - t), 0));
            m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-18 * (1 - t), 38 * (1 - t), 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-127 + 143 * t, 18 - 26 * t, -14));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(-47 + 85 * t, 0, 14 - 24 * t));
            wind = 0.3f * (1 - t);
        }

        return new MotionSample(
                BossRenderSnapshot.MOTION_DRAG_LUNGE,
                p, m, slash, dragging, impact, wind, p2 ? 1.0f : 0.0f, slash ? 1.0f : (p2 ? 0.7f : 0.35f));
    }

    private static MotionSample evalFeintCounter(float p, boolean p2) {
        EnumMap<BoneId, BonePose> m = baseStance();
        boolean slash = p >= 0.58f && p <= 0.78f;
        boolean impact = p >= 0.66f && p <= 0.74f;
        float wind;

        if (p < 0.48f) {
            // Feigned stagger: drops to one knee
            float t = easeOutCubic(seg(p, 0.0f, 0.25f));
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.62f * t, 0, 26 * t, 0, 0));
            m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(28 * t, -10 * t, 0));
            m.put(BoneId.HEAD, BonePose.rotDeg(24 * t, 0, 0));
            m.put(BoneId.L_THIGH, BonePose.rotDeg(-68 * t, 0, 8));
            m.put(BoneId.L_SHIN, BonePose.rotDeg(78 * t, 0, 0));
            m.put(BoneId.R_THIGH, BonePose.rotDeg(40 * t, 0, -6));
            m.put(BoneId.R_SHIN, BonePose.rotDeg(72 * t, 0, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(38 * t, 0, -18));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(66 * t, 0, -12));
            wind = 0.05f;
        } else if (p < 0.58f) {
            // Flash-glint coil
            float t = easeInQuad(seg(p, 0.48f, 0.58f));
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.62f + 0.32f * t, 0, 26 - 10 * t, -65 * t, 0));
            m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(28 - 18 * t, -45 * t, 0));
            m.put(BoneId.HEAD, BonePose.rotDeg(24 - 30 * t, 30 * t, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(38 - 105 * t, -40 * t, -35));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(66 - 48 * t, 0, -75 * t));
            wind = 0.4f;
        } else if (p < 0.78f) {
            // Full 360-degree spinning counter-slash
            float t = easeInQuint(seg(p, 0.58f, 0.78f));
            float spinDeg = -65.0f + 360.0f * t;
            m.put(BoneId.ROOT, BonePose.rotDeg(0, spinDeg, 0));
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.30f + 0.25f * t, 0, 14, 0, 0));
            m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(12, 24, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-12, 35, -72));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(72, 0, 82));
            wind = 1.15f;
        } else {
            float t = easeOutCubic(seg(p, 0.78f, 1.0f));
            m.put(BoneId.ROOT, BonePose.rotDeg(0, 295.0f + 65.0f * t, 0));
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.05f * (1 - t), 0, 14 * (1 - t), 0, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-12 + 28 * t, 35 - 43 * t, -72 + 58 * t));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(72 - 34 * t, 0, 82 - 92 * t));
            wind = 0.25f * (1 - t);
        }

        return new MotionSample(
                BossRenderSnapshot.MOTION_FEINT_COUNTER,
                p, m, slash, false, impact, wind, p2 ? 1.0f : 0.0f, p >= 0.48f ? 1.0f : 0.25f);
    }

    private static MotionSample evalDelayedAshPillars(float p, boolean p2) {
        EnumMap<BoneId, BonePose> m = baseStance();
        boolean impact = (p >= 0.34f && p <= 0.40f) || (p >= 0.74f && p <= 0.80f);
        float raise = p < 0.35f
                ? easeOutCubic(seg(p, 0.0f, 0.35f))
                : (p < 0.70f ? 1.0f : 1.0f - easeInOutCubic(seg(p, 0.70f, 1.0f)));

        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-10 * raise, 12 * raise, 0));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-132 * raise, 10 * raise, 24 * raise));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-16 * raise, 0, 0));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(30 * raise, 0, -12));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(72 * raise, 0, 0));

        return new MotionSample(
                BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS,
                p, m, false, false, impact, 0.35f * raise, p2 ? 1.0f : 0.0f, 0.45f + 0.55f * raise);
    }

    private static MotionSample evalPhase2Ignite(float p) {
        EnumMap<BoneId, BonePose> m = baseStance();
        float wave;
        boolean impact = p >= 0.72f && p <= 0.80f;
        float wind;

        if (p < 0.30f) {
            // Drive greatsword straight into the earth
            float t = easeInOutCubic(seg(p, 0.0f, 0.30f));
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.35f * t, 0, 18 * t, 0, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-35 * t, 22 * t, -10));
            m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-35 * t, -22 * t, 10));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(90 * t, 0, 0));
            wave = 0.0f;
            wind = 0.25f;
        } else if (p < 0.72f) {
            // Molten flame surges from pommel to blade tip
            float t = seg(p, 0.30f, 0.72f);
            float tremor = (float) Math.sin(t * Math.PI * 16.0) * 2.0f;
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.35f, 0, 22, tremor * 0.5f, 0));
            m.put(BoneId.HEAD, BonePose.rotDeg(18 - 32 * t, 0, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-35, 22, -10));
            m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-35, -22, 10));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(90, 0, tremor));
            wave = easeInQuad(t);
            wind = 0.4f + 0.6f * t;
        } else {
            // Erupting roar & shockwave release
            float t = easeOutQuint(seg(p, 0.72f, 1.0f));
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.35f * (1 - t), 0, 22 - 36 * t, 0, 0));
            m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-22 * t, 0, 0));
            m.put(BoneId.HEAD, BonePose.rotDeg(-28 * t, 0, 0));
            m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-35 + 15 * t, -22 - 18 * t, 10 + 48 * t));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-35 - 75 * t, 22 - 30 * t, -10 - 25 * t));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(90 - 70 * t, 0, -15 * t));
            wave = 1.0f;
            wind = 1.25f * (1.0f - 0.6f * t);
        }

        return new MotionSample(
                BossRenderSnapshot.MOTION_PHASE2_IGNITE,
                p, m, false, false, impact, wind, wave, 0.5f + 0.5f * wave);
    }

    private static MotionSample evalSkyMeteorSlam(float p) {
        EnumMap<BoneId, BonePose> m = baseStance();
        boolean slash = p >= 0.50f && p <= 0.66f;
        boolean impact = p >= 0.62f && p <= 0.70f;
        float wind;

        if (p < 0.18f) {
            // Deep launch crouch
            float t = easeOutCubic(seg(p, 0.0f, 0.18f));
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.58f * t, 0, 28 * t, 0, 0));
            m.put(BoneId.L_THIGH, BonePose.rotDeg(-62 * t, 0, 6));
            m.put(BoneId.L_SHIN, BonePose.rotDeg(88 * t, 0, 0));
            m.put(BoneId.R_THIGH, BonePose.rotDeg(-62 * t, 0, -6));
            m.put(BoneId.R_SHIN, BonePose.rotDeg(88 * t, 0, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-65 * t, 0, -20));
            wind = 0.25f;
        } else if (p < 0.52f) {
            // High parabolic leap to apex (+6.5m) with overhead sword raise
            float t = seg(p, 0.18f, 0.52f);
            float height = 6.5f * (float) Math.sin(t * Math.PI * 0.5);
            m.put(BoneId.ROOT, BonePose.ofDeg(0, height, 0, 0, 0, 0));
            m.put(BoneId.PELVIS, BonePose.rotDeg(-18 * t, 0, 0));
            m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-24 * t, 0, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-152 * t, 14 * t, -16));
            m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-135 * t, -14 * t, 16));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(-30 * t, 0, 0));
            wind = 0.9f;
        } else if (p < 0.64f) {
            // Meteoric dive slam (IN_QUINT)
            float t = easeInQuint(seg(p, 0.52f, 0.64f));
            float height = 6.5f * (1.0f - t);
            m.put(BoneId.ROOT, BonePose.ofDeg(0, height, 0, 0, 0, 0));
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.35f * t, 0, -18 + 52 * t, 0, 0));
            m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-24 + 58 * t, 0, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-152 + 195 * t, 14, -12));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(-30 + 125 * t, 0, 0));
            wind = 1.4f;
        } else if (p < 0.78f) {
            // Crater impact hit-stop
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.38f, 0, 34, 0, 0));
            m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(34, 0, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(43, 14, -12));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(95, 0, 0));
            wind = 0.6f;
        } else {
            float t = easeOutCubic(seg(p, 0.78f, 1.0f));
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.38f * (1 - t), 0, 34 * (1 - t), 0, 0));
            m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(34 * (1 - t), 0, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(43 - 27 * t, 14 - 22 * t, -14));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(95 - 57 * t, 0, -10 * t));
            wind = 0.25f * (1 - t);
        }

        return new MotionSample(
                BossRenderSnapshot.MOTION_SKY_METEOR_SLAM,
                p, m, slash, false, impact, wind, 1.0f, slash || impact ? 1.0f : 0.75f);
    }

    private static MotionSample evalMoltenJudgment(float p) {
        EnumMap<BoneId, BonePose> m = baseStance();
        boolean slash = false;
        boolean impact = false;
        float wind = 0.2f;

        if (p < 0.28f) {
            // Hit 1: slow delayed cleave
            float t = easeInQuint(seg(p, 0.16f, 0.28f));
            float yaw = -65.0f + 145.0f * t;
            m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(14, yaw, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-75 + 105 * t, yaw * 0.6f, -24));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(10 + 70 * t, 0, -55 + 125 * t));
            slash = p >= 0.18f;
            impact = p >= 0.25f;
            wind = slash ? 0.95f : 0.2f;
        } else if (p < 0.44f) {
            // Hit 2: fast reverse slash
            float t = easeInQuint(seg(p, 0.30f, 0.42f));
            float yaw = 80.0f - 155.0f * t;
            m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(12, yaw, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(30 - 115 * t, yaw * 0.6f, -20));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(80 - 65 * t, 0, 70 - 135 * t));
            slash = p >= 0.32f && p <= 0.42f;
            impact = p >= 0.40f && p <= 0.43f;
            wind = slash ? 1.0f : 0.3f;
        } else if (p < 0.80f) {
            // Hit 3: super-delayed overhead molten fissure slam
            float hold = easeOutCubic(seg(p, 0.44f, 0.64f));
            float slam = easeInQuint(seg(p, 0.68f, 0.78f));
            float armPitch = -148.0f * hold + 196.0f * slam;
            float swordPitch = -28.0f * hold + 124.0f * slam;
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.18f * hold - 0.24f * slam, 0, -12 * hold + 44 * slam, 0, 0));
            m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-18 * hold + 52 * slam, 0, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(armPitch, 0, -12));
            m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(armPitch * 0.85f, 0, 12));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(swordPitch, 0, 0));
            slash = p >= 0.68f && p <= 0.78f;
            impact = p >= 0.76f && p <= 0.80f;
            wind = slash ? 1.35f : 0.25f;
        } else {
            // Clear 0.9s stagger/punish window after slam
            float t = seg(p, 0.80f, 1.0f);
            float recover = easeOutCubic(seg(t, 0.75f, 1.0f));
            m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.42f * (1 - recover), 0, 32 * (1 - recover), 0, 0));
            m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(34 * (1 - recover), 0, 0));
            m.put(BoneId.HEAD, BonePose.rotDeg(22 * (1 - recover), 0, 0));
            m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(48 * (1 - recover) + 16 * recover, 0, -14));
            m.put(BoneId.GREATSWORD, BonePose.rotDeg(96 * (1 - recover) + 38 * recover, 0, -10 * recover));
            wind = 0.08f;
        }

        return new MotionSample(
                BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT,
                p, m, slash, false, impact, wind, 1.0f, slash || impact ? 1.0f : 0.65f);
    }

    private static MotionSample evalDefeat(float p, boolean p2) {
        EnumMap<BoneId, BonePose> m = baseStance();
        float kneel = easeOutCubic(seg(p, 0.0f, 0.55f));
        float slump = easeInOutCubic(seg(p, 0.55f, 1.0f));

        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.68f * kneel - 0.18f * slump, 0, 22 * kneel + 24 * slump, 0, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(16 * kneel + 18 * slump, 0, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(18 * kneel + 22 * slump, -8 * kneel, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(24 * kneel + 20 * slump, 0, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-72 * kneel, 0, 8));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(88 * kneel, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(36 * kneel, 0, -6));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(82 * kneel, 0, 0));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(26 * kneel + 14 * slump, 10 * kneel, -10));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(84 * kneel, 0, 0));

        float emberFade = (p2 ? 0.8f : 0.35f) * (1.0f - slump);
        return new MotionSample(
                BossRenderSnapshot.MOTION_DEFEAT, p, m, false, false, false, 0.05f, p2 ? (1.0f - slump) : 0.0f, emberFade);
    }
}
