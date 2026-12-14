package dev.fugu.companion.client.boss;

import dev.fugu.companion.client.boss.AshvaldSkeletonMath.BoneId;
import dev.fugu.companion.client.boss.AshvaldSkeletonMath.BonePose;
import java.util.EnumMap;

/**
 * 144fps nonlinear motion evaluator for all 10 Ashvald boss animation clips.
 * Encodes Soulslike weight and delay: heavy windup crouch -> tense delay hold ->
 * IN_QUINT explosive swing -> hit-stop -> grounded follow-through.
 *
 * <p>Poses are built as explicit keyframes on top of the verified right-shoulder
 * greatsword-carry stance (see {@link #stance()}) and interpolated per bone, so every
 * swing keeps the arm chain, torso twist and blade on one continuous arc. Key tuned
 * contacts (4.20m skeleton / 6.20m greatsword, tip at local z=5.15):
 * idle carry tip y~=5.2-5.5m out to the boss's right-rear resting on the right pauldron
 * (guard clear of the shoulder, blade clears head/torso by ~1.35m),
 * walk-drag tip y~=0.1-0.7m trailing on the ground,
 * phase-2 awakening holds both hands at waist/lower-sternum height in front of the
 * upright torso (hands y&lt;=2.60m, so the glowing chest furnace y~=2.95..3.45m and the
 * horned helm stay fully open to frontal cameras, spine pitch &lt;=0deg) with the blade
 * planted steeply down-forward to the boss's right-front (tip y~=0.2..0.35m,
 * z~=4.2m, x~-4.0m).
 *
 * <p>Two-handed swings are finished with a two-bone IK grip pass ({@link #applyLeftGrip}):
 * the left fist is solved onto the greatsword handle every frame, so both hands stay on the
 * grip through windup, swing and follow-through. A ground clamp raises the pelvis by the
 * smallest amount that keeps both boot pivots at sole height (y=0.14m pivot / 0m sole).
 * Slash/impact windows are aligned to the server-authoritative ticks in {@code HuntBossKit}
 * (cleave 23t/34t of 58t, lunge uppercut 28t of 52t, feint spin 22t of 54t,
 * meteor landing 24t of 66t, judgment hits 22t/32t/58t of 96t, ignition wave starts at 20t
 * of 52t with the shockwave at the clip end).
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
        MotionSample sample =
                switch (motionId) {
                    case BossRenderSnapshot.MOTION_WALK_DRAG -> evalWalkDrag(p, p2);
                    case BossRenderSnapshot.MOTION_DELAYED_CLEAVE -> evalDelayedCleave(p, p2);
                    case BossRenderSnapshot.MOTION_DRAG_LUNGE -> evalDragLunge(p, p2);
                    case BossRenderSnapshot.MOTION_FEINT_COUNTER -> evalFeintCounter(p, p2);
                    case BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS ->
                            evalDelayedAshPillars(p, p2);
                    case BossRenderSnapshot.MOTION_PHASE2_IGNITE -> evalPhase2Ignite(p);
                    case BossRenderSnapshot.MOTION_SKY_METEOR_SLAM -> evalSkyMeteorSlam(p);
                    case BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT -> evalMoltenJudgment(p);
                    case BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE -> evalVerticalCleave(p, p2);
                    case BossRenderSnapshot.MOTION_STOMP_THRUST -> evalStompThrust(p, p2);
                    case BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND -> evalInfernoWhirlwind(p, p2);
                    case BossRenderSnapshot.MOTION_CROSS_REND -> evalCrossRend(p, p2);
                    case BossRenderSnapshot.MOTION_DEFEAT -> evalDefeat(p, p2);
                    case BossRenderSnapshot.MOTION_STAGGER_KNEEL -> evalStaggerKneel(p, p2);
                    default -> evalIdle(p, p2);
                };
        EnumMap<BoneId, BonePose> poses = sample.bonePoses();
        float blend = gripBlend(motionId, p);
        if (blend > 0.0f) {
            poses = applyLeftGrip(poses, blend);
        }
        poses = applyGroundClamp(poses);
        if (poses != sample.bonePoses()) {
            return new MotionSample(
                    sample.motionId(),
                    sample.progress(),
                    poses,
                    sample.slashActive(),
                    sample.weaponDragging(),
                    sample.impactFrame(),
                    sample.swordWindForce(),
                    sample.ignitionWaveProgress(),
                    sample.emissiveBoost());
        }
        return sample;
    }

    // --- Two-handed grip IK + grounding post-passes ---

    /** Smooth 0->1 ramp over [start,end] of clip progress. */
    private static float ramp(float p, float start, float end) {
        return easeInOutCubic(seg(p, start, end));
    }

    /**
     * Left-hand grip strength per clip/segment: two-handed swings engage the grip IK,
     * one-handed beats (shoulder carry, ground drag, feint stagger, defeat lean) release it.
     */
    private static float gripBlend(int motionId, float p) {
        return switch (motionId) {
            case BossRenderSnapshot.MOTION_DELAYED_CLEAVE ->
                    ramp(p, 0.02f, 0.22f) * (1.0f - ramp(p, 0.90f, 1.0f));
            case BossRenderSnapshot.MOTION_DRAG_LUNGE ->
                    ramp(p, 0.34f, 0.42f) * (1.0f - ramp(p, 0.66f, 0.85f));
            case BossRenderSnapshot.MOTION_FEINT_COUNTER ->
                    ramp(p, 0.26f, 0.30f) * (1.0f - ramp(p, 0.46f, 0.70f));
            case BossRenderSnapshot.MOTION_PHASE2_IGNITE ->
                    ramp(p, 0.02f, 0.20f);
            case BossRenderSnapshot.MOTION_SKY_METEOR_SLAM ->
                    ramp(p, 0.09f, 0.20f) * (1.0f - ramp(p, 0.50f, 0.75f));
            case BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT ->
                    ramp(p, 0.02f, 0.13f) * (1.0f - ramp(p, 0.81f, 0.95f));
            case BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE ->
                    ramp(p, 0.02f, 0.20f) * (1.0f - ramp(p, 0.80f, 0.97f));
            case BossRenderSnapshot.MOTION_STOMP_THRUST ->
                    ramp(p, 0.34f, 0.46f) * (1.0f - ramp(p, 0.90f, 1.0f));
            case BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND ->
                    ramp(p, 0.18f, 0.24f) * (1.0f - ramp(p, 0.62f, 0.82f));
            case BossRenderSnapshot.MOTION_CROSS_REND ->
                    ramp(p, 0.02f, 0.16f) * (1.0f - ramp(p, 0.88f, 1.0f));
            default -> 0.0f;
        };
    }

    /**
     * Solves the left arm onto the greatsword handle. The fist-center offset from the hand bone
     * origin is the mesh grip offset (0,-0.12,+0.06); the rear grip point (pommel side) is preferred,
     * falling back to the front grip point only when it is markedly more reachable from the left shoulder.
     */
    private static EnumMap<BoneId, BonePose> applyLeftGrip(
            EnumMap<BoneId, BonePose> poses, float blend) {
        // Orient the left wrist toward the right (sword) hand so the clenched gauntlet
        // wraps the handle the same way, blended in with the grip strength so the wrist
        // never snaps at the start of the ramp. The IK passes below then land the fist
        // center exactly on the grip point with this hand orientation.
        var work = new EnumMap<>(poses);
        BonePose lh = work.get(BoneId.L_HAND);
        BonePose rh = work.get(BoneId.R_HAND);
        work.put(
                BoneId.L_HAND,
                new BonePose(
                        0.0f,
                        0.0f,
                        0.0f,
                        lh.rxRad() + (rh.rxRad() - lh.rxRad()) * blend,
                        lh.ryRad() + (rh.ryRad() - lh.ryRad()) * blend,
                        lh.rzRad() + (rh.rzRad() - lh.rzRad()) * blend));
        var sk = AshvaldSkeletonMath.evaluate(work);
        var pommel = sk.swordPommel();
        var guard = sk.swordGuard();
        float rearT =
                (AshvaldSkeletonMath.SWORD_GRIP_REAR_LOCAL_Z
                                - AshvaldSkeletonMath.SWORD_POMMEL_LOCAL_Z)
                        / (AshvaldSkeletonMath.SWORD_GUARD_LOCAL_Z
                                - AshvaldSkeletonMath.SWORD_POMMEL_LOCAL_Z);
        float frontT =
                (AshvaldSkeletonMath.SWORD_GRIP_FRONT_LOCAL_Z
                                - AshvaldSkeletonMath.SWORD_POMMEL_LOCAL_Z)
                        / (AshvaldSkeletonMath.SWORD_GUARD_LOCAL_Z
                                - AshvaldSkeletonMath.SWORD_POMMEL_LOCAL_Z);
        var handOffWorld = sk.matrix(BoneId.L_HAND).transformDirection(0.0f, -0.12f, 0.06f);
        var rearOrigin = pommel.lerp(guard, rearT).sub(handOffWorld);
        var frontOrigin = pommel.lerp(guard, frontT).sub(handOffWorld);
        var shoulderPivot = sk.position(BoneId.L_UPPER_ARM);
        // The rear (pommel-side) grip is taken unconditionally whenever its clamped fist
        // lands within 0.16m of the handle: falling back to the front grip in that case
        // wedges the left fist/gauntlet into the right forearm and the guard root. The
        // front grip is used only when the rear grip is genuinely out of reach
        // (rearFistDist > 0.16m) and the front grip is markedly closer (> 0.10m better).
        float reach =
                sk.position(BoneId.L_UPPER_ARM).distanceTo(sk.position(BoneId.L_FOREARM))
                        + sk.position(BoneId.L_FOREARM).distanceTo(sk.position(BoneId.L_HAND))
                        - 0.02f;
        float rearFistDist =
                clampedFistDistance(rearOrigin, shoulderPivot, reach, handOffWorld, pommel, guard);
        float frontFistDist =
                clampedFistDistance(frontOrigin, shoulderPivot, reach, handOffWorld, pommel, guard);
        var targetOrigin =
                (rearFistDist > 0.16f && frontFistDist < rearFistDist - 0.10f)
                        ? frontOrigin
                        : rearOrigin;
        var blended = sk.position(BoneId.L_HAND).lerp(targetOrigin, blend);
        var gripPoint = targetOrigin.add(handOffWorld);
        // Pole the left elbow out, down and slightly back relative to the torso (the
        // shoulder-bone frame), so the left forearm clears the right forearm, chest and
        // guard instead of crossing them — in world axes this hint swung the elbow
        // behind the back whenever the torso yawed into a cleave follow-through.
        var poleHint =
                shoulderPivot.add(
                        sk.matrix(BoneId.L_SHOULDER).transformDirection(1.15f, -0.45f, -0.10f));
        var solved =
                AshvaldSkeletonMath.solveArmToTarget(
                        work, BoneId.L_SHOULDER, BoneId.L_UPPER_ARM, BoneId.L_FOREARM, BoneId.L_HAND,
                        blended, poleHint);
        if (blend > 0.05f) {
            // Second pass: the first solve rotates the forearm, which swings the fist
            // mesh offset (0,-0.12,+0.06) around the new hand orientation and leaves the
            // fist center up to ~0.13m off the grip point. Blend the refined target
            // continuously with `blend` (reaching exact gripPoint.sub(off2) at 1.0)
            // so there is no snap when ramping in or out of two-handed grip.
            var sk2 = AshvaldSkeletonMath.evaluate(solved);
            var off2 = sk2.matrix(BoneId.L_HAND).transformDirection(0.0f, -0.12f, 0.06f);
            var refinedTarget = sk.position(BoneId.L_HAND).lerp(gripPoint.sub(off2), blend);
            solved =
                    AshvaldSkeletonMath.solveArmToTarget(
                            solved,
                            BoneId.L_SHOULDER,
                            BoneId.L_UPPER_ARM,
                            BoneId.L_FOREARM,
                            BoneId.L_HAND,
                            refinedTarget,
                            poleHint);
        }
        return solved;
    }

    /**
     * Distance from the fist center (hand origin + grip mesh offset) to the handle segment
     * after clamping the hand origin target to arm reach — the effective grip error the
     * IK solver will produce for that candidate grip point.
     */
    private static float clampedFistDistance(
            AshvaldSkeletonMath.Vec3f originTarget,
            AshvaldSkeletonMath.Vec3f shoulderPivot,
            float reach,
            AshvaldSkeletonMath.Vec3f handOffWorld,
            AshvaldSkeletonMath.Vec3f pommel,
            AshvaldSkeletonMath.Vec3f guard) {
        var to = originTarget.sub(shoulderPivot);
        var clampedOrigin =
                to.length() > reach ? shoulderPivot.add(to.normalize().scale(reach)) : originTarget;
        return AshvaldSkeletonMath.distancePointToSegment(
                clampedOrigin.add(handOffWorld), pommel, guard);
    }

    /** Boot pivot height whose sole rests exactly on y=0 (rest pivot 0.14m). */
    private static final float SOLE_PIVOT_Y = 0.14f;

    /**
     * Raises the pelvis by the smallest amount keeping both boot pivots at/above sole height,
     * so crouch/lunge follow-throughs — and the planted boot during kneel drops (feint/defeat),
     * where the folding leg would otherwise dip through the floor mid-transition — never sink
     * boots underground. Kneeling keys are tuned so the clamp is ~0 at the held pose (the knee
     * still grounds); it only guards the transition path.
     */
    private static EnumMap<BoneId, BonePose> applyGroundClamp(EnumMap<BoneId, BonePose> poses) {
        var sk = AshvaldSkeletonMath.evaluate(poses);
        float minFoot =
                Math.min(sk.position(BoneId.L_FOOT).y(), sk.position(BoneId.R_FOOT).y());
        float deficit = SOLE_PIVOT_Y - minFoot;
        if (deficit <= 0.0f) {
            return poses;
        }
        float raise = Math.min(deficit, 0.30f);
        if (raise <= 0.0f) {
            return poses;
        }
        BonePose pelvis = poses.get(BoneId.PELVIS);
        poses.put(
                BoneId.PELVIS,
                new BonePose(
                        pelvis.tx(),
                        pelvis.ty() + raise,
                        pelvis.tz(),
                        pelvis.rxRad(),
                        pelvis.ryRad(),
                        pelvis.rzRad()));
        return poses;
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

    /** Signature Soulslike explosive release curve (IN_QUINT snap). */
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

    private static float rad(float deg) {
        return (float) Math.toRadians(deg);
    }

    private static EnumMap<BoneId, BonePose> lerpMap(
            EnumMap<BoneId, BonePose> a, EnumMap<BoneId, BonePose> b, float t) {
        if (a == b || t <= 0) return new EnumMap<>(a);
        if (t >= 1) return new EnumMap<>(b);
        EnumMap<BoneId, BonePose> out = new EnumMap<>(BoneId.class);
        for (BoneId id : BoneId.values()) {
            BonePose from = a.get(id);
            BonePose to = b.get(id);
            out.put(id, from.equals(to) ? from : from.lerp(to, t));
        }
        return out;
    }

    /**
     * Like {@link #lerpMap} but the greatsword bone rotates on its own (delayed) parameter.
     * Used on the lower2-&gt;lower25 blade-lowering step, where rotating the sword in sync with
     * the arm chain overshoots the tip below ground; delaying the sword rotation keeps the
     * tip above the floor for the whole step (FK-verified).
     */
    private static EnumMap<BoneId, BonePose> lerpMapSwordLate(
            EnumMap<BoneId, BonePose> a,
            EnumMap<BoneId, BonePose> b,
            float tArm,
            float tSword) {
        EnumMap<BoneId, BonePose> out = lerpMap(a, b, tArm);
        out.put(BoneId.GREATSWORD, a.get(BoneId.GREATSWORD).lerp(b.get(BoneId.GREATSWORD), tSword));
        return out;
    }

    private static void rotAdd(EnumMap<BoneId, BonePose> m, BoneId id, float drx, float dry, float drz) {
        BonePose p = m.get(id);
        m.put(id, new BonePose(p.tx(), p.ty(), p.tz(), p.rxRad() + rad(drx), p.ryRad() + rad(dry), p.rzRad() + rad(drz)));
    }

    // The first cleave needs an outward arc, not a straight interpolation between
    // two safe poses: with the B-209 front-left follow-through (END) the plain
    // WINDUP->END lerp drove the blade through the torso (clearance ~0.00m) and the
    // tip underground (y~-0.87m) late in the sweep (FK-measured). Bone groups now run
    // on offset smoothstep windows — the upper arm leads, the torso follows, and the
    // forearm/sword finish last — so the hands sweep around the body's front while
    // the blade trails outside the torso; a sin^2-style outward bump (zero at both
    // endpoints) rolls the pelvis/spine and pitches the sword clear mid-swing.
    // FK-verified over the whole sweep (after grip-IK/ground-clamp): torso clearance
    // >=0.64m, head clearance >=0.77m, tip y >=0.95m, left fist <=0.11m on the handle.
    private static EnumMap<BoneId, BonePose> outwardCleave(float t) {
        float tTorso = smoothSeg(t, 0.322f, 0.623f);
        float tUpperArm = smoothSeg(t, 0.161f, 0.684f);
        float tForearm = smoothSeg(t, 0.500f, 1.0f);
        float tSword = smoothSeg(t, 0.550f, 0.983f);
        EnumMap<BoneId, BonePose> m = new EnumMap<>(BoneId.class);
        for (BoneId id : BoneId.values()) {
            float tg =
                    switch (id) {
                        case R_SHOULDER, R_UPPER_ARM -> tUpperArm;
                        case R_FOREARM, R_HAND, L_THIGH, L_SHIN, L_FOOT, R_THIGH, R_SHIN, R_FOOT ->
                                tForearm;
                        case GREATSWORD -> tSword;
                        default -> tTorso;
                    };
            m.put(id, WINDUP.get(id).lerp(END.get(id), tg));
        }
        float outward = 4 * t * (1 - t);
        rotAdd(m, BoneId.SPINE_UPPER, -22.9f * outward, 26.0f * outward, -50 * outward);
        rotAdd(m, BoneId.GREATSWORD, -22.4f * outward, -37.0f * outward, -6.3f * outward);
        rotAdd(m, BoneId.R_HAND, 0, 0, -25 * outward);
        rotAdd(m, BoneId.PELVIS, -7.5f * outward, 2.7f * outward, 0);
        rotAdd(m, BoneId.SPINE_LOWER, -10.6f * outward, -21.6f * outward, -27.7f * outward);
        return m;
    }

    /** Smoothstep segment helper for per-bone-group timing windows below. */
    private static float smoothSeg(float p, float start, float end) {
        float s = seg(p, start, end);
        return s * s * (3.0f - 2.0f * s);
    }

    /**
     * Direct reverse cleave {@code UNWIND -> SECOND}: one monotonic arc from the unwound
     * torso to the reverse end pose. Routing through the front guard instead whipped the
     * tip up into two sharp over-head spikes (tip y up to ~4.7m) and zig-zag x-reversals
     * (FK-measured), so the blade now sweeps straight across to the front-right.
     *
     * <p>A plain uniform {@code UNWIND -> SECOND} lerp keeps the tip path smooth but
     * drags the blade segment itself through the torso axis (torso clearance ~0.00m
     * mid-swing, FK-measured): the torso yaws -88deg while the sword yaws +105deg to
     * compensate, and mid-transition the pommel-to-tip line crosses the spine. The
     * FK-tuned sequencing below keeps every part of that counter-rotation clear of the
     * torso without touching either endpoint keyframe:
     * <ul>
     *   <li>bone groups run on offset smoothstep windows — torso unwinds first, the
     *       upper arm/forearm chain follows, the sword spans the widest window — so the
     *       hand sweeps around the body's right side instead of through it;</li>
     *   <li>a mid-swing outward arc (sin^2 bump, zero at both endpoints) twists the
     *       chest open, drops the forearm and carries the hilt behind the right hip,
     *       passing the blade low behind the pelvis.</li>
     * </ul>
     * FK-verified over the whole second swing (p=0.50..34/58, after the
     * grip-IK/ground-clamp passes, re-tuned for the B-209 front-left follow-through):
     * torso clearance &gt;= 0.60m, head clearance &gt;= 0.77m, tip y within
     * [0.49, 2.72]m, left fist &lt;= 0.15m on the handle throughout, and tip x never
     * reverses by more than ~0.36m from its running minimum as it sweeps across.
     */
    private static EnumMap<BoneId, BonePose> reverseDirect(float t) {
        float tTorso = smoothSeg(t, 0.290f, 0.456f);
        float tUpperArm = smoothSeg(t, 0.222f, 0.632f);
        float tForearm = smoothSeg(t, 0.217f, 0.583f);
        float tSword = smoothSeg(t, 0.440f, 0.910f);
        EnumMap<BoneId, BonePose> m = new EnumMap<>(BoneId.class);
        for (BoneId id : BoneId.values()) {
            float tg =
                    switch (id) {
                        case R_SHOULDER, R_UPPER_ARM -> tUpperArm;
                        case R_FOREARM, R_HAND -> tForearm;
                        case GREATSWORD -> tSword;
                        default -> tTorso;
                    };
            m.put(id, UNWIND.get(id).lerp(SECOND.get(id), tg));
        }
        float outward = (float) Math.pow(Math.sin(Math.PI * Math.clamp(t, 0.0f, 1.0f)), 2);
        rotAdd(m, BoneId.PELVIS, -29.8f * outward, -28.8f * outward, 0);
        rotAdd(m, BoneId.SPINE_LOWER, -45 * outward, -7.4f * outward, 7.1f * outward);
        rotAdd(m, BoneId.SPINE_UPPER, -33.1f * outward, 24.1f * outward, 42.1f * outward);
        rotAdd(m, BoneId.R_SHOULDER, 19.9f * outward, -0.7f * outward, -31.7f * outward);
        rotAdd(m, BoneId.R_UPPER_ARM, 0, 0, 5.0f * outward);
        rotAdd(m, BoneId.R_FOREARM, 64.0f * outward, 0, 0);
        rotAdd(m, BoneId.R_HAND, 0, -39.8f * outward, 4.7f * outward);
        rotAdd(m, BoneId.GREATSWORD, -4.0f * outward, 10.3f * outward, -0.4f * outward);
        return m;
    }


    // --- Keyframe poses ---

    /**
     * Verified right-shoulder carry stance ("仁王立ち"): low wide legs, left arm in a
     * bent counterweight guard at the front-left hip, right fist lowered/outward at the
     * right shoulder (FK fist x~-1.33, y~2.91, z~+0.52) with the 6.20m greatsword resting
     * cleanly on top of the right pauldron (guard ~1.10m clear of the shoulder pivot,
     * pommel x~-0.78 — fully outboard of the chest furnace bezel edge at x=-0.33, so the
     * hilt never crosses/touches the bezel from a +26deg front camera — tip at
     * x~-4.13/y~5.2-5.5/z~-2.9..-3.2, |tip.x-guard.x|~2.6). The blade fans out laterally
     * instead of pointing straight back, so from the front camera it reads as a long
     * diagonal band rather than a foreshortened paddle. The blade axis clears the
     * neck-head segment and the torso axis by ~1.48m (FK-measured), so the carried blade
     * never visually sprouts from the helm. Spine leans back slightly (total -9deg).
     */
    private static EnumMap<BoneId, BonePose> stance() {
        EnumMap<BoneId, BonePose> m = new EnumMap<>(BoneId.class);
        for (BoneId id : BoneId.values()) {
            m.put(id, BonePose.ZERO);
        }
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.06f, 0, -3, 0, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(-3, 0, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-3, -4, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(3, 4, 0));
        // Left arm: heavy counterweight guard — upper arm kept close to the torso
        // (rx~17/rz~16) with the elbow sharply bent (forearm rx~-66), so the clenched
        // gauntlet hangs menacingly at the front-left hip (FK hand ~(1.10,2.08,0.51))
        // instead of the old rigid 35deg stick out to (1.52,2.01,0.24).
        m.put(BoneId.L_SHOULDER, BonePose.rotDeg(-2, 6, 2));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(17, -14, 16));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-66, -3, 12));
        // Right arm: shoulder-carry chain yawed right-rear so the blade fans out
        // laterally while the fist sits lower/outward-forward at the right shoulder
        // (FK fist ~(-1.33,2.91,0.52)). The greatsword rests ON TOP of the right
        // pauldron: guard FK ~(-1.54,3.18,0.35), ~1.10m clear of the R_SHOULDER
        // pivot, pommel outboard on the right side (x~-0.78, clear of the furnace
        // bezel at x=-0.33), tip sweeps up-right-rear to ~(-4.13,5.20..5.49,-2.91..-3.21)
        // clearing head/torso by ~1.48m (FK-verified over the idle breath cycle).
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(19, 19, 1));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-27, -14, -25));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-104, -11, -21));
        m.put(BoneId.R_HAND, BonePose.rotDeg(16, -18, 8));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(-16, -48, 19));
        // Low wide stance: knees forward, shins back, feet flat under the pelvis.
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-10, 0, 14));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(18, 0, 0));
        m.put(BoneId.L_FOOT, BonePose.rotDeg(-8, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-10, 0, -14));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(18, 0, 0));
        m.put(BoneId.R_FOOT, BonePose.rotDeg(-8, 0, 0));
        return m;
    }

    /**
     * Both hands cock the greatsword high behind the right shoulder, torso wound tight.
     * FK-tuned: tip (-4.1, 7.0, -2.6), head/torso clearance ~0.9m, left grip reachable (~1.38m).
     */
    private static EnumMap<BoneId, BonePose> cleaveWindup() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.26f, 0, 16, -30, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(10, -18, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(10, -34, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(-15, 26, 0));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(3, 16, -19));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-114, 28, -28));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-57, -7, -6));
        m.put(BoneId.R_HAND, BonePose.rotDeg(7, 1, -8));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(39, -59, -24));
        m.put(BoneId.L_SHOULDER, BonePose.rotDeg(0, -16, 10));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-104, 18, 26));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-52, 0, 12));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-31, 0, 22));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(41, 0, 0));
        m.put(BoneId.L_FOOT, BonePose.rotDeg(-6, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-17, 0, -19));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(34, 0, 0));
        m.put(BoneId.R_FOOT, BonePose.rotDeg(-10, 0, 0));
        return m;
    }

    /**
     * End of the main cleave: follow-through finishes cleanly in front-left of the boss.
     * Torso unwound (pitch ~64deg, yaw ~105deg) with both hands carried in FRONT of the
     * chest instead of twisted behind the right hip/back (FK after the grip pass:
     * R_HAND (0.06,2.76,0.70), L_HAND (-0.29,2.98,0.19), left fist on the rear grip
     * d~0.003m, both elbows clear of the spine axis). The blade sweeps from high-right
     * across the front to the front-left ground (tip FK (2.86,0.96,4.56); torso
     * clearance ~0.64m, head clearance ~0.77m). Legs FK-grounded (boots y~0.15/0.18).
     */
    private static EnumMap<BoneId, BonePose> cleaveEnd() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.25f, 0, 31.9f, 45.8f, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(20, 25.9f, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(12.4f, 32.9f, 8));
        m.put(BoneId.HEAD, BonePose.rotDeg(-17.4f, -19.9f, 0));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(48.7f, 15.5f, 1.8f));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(65.6f, 5.9f, 45.4f));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-91, 5.3f, 36.9f));
        m.put(BoneId.R_HAND, BonePose.rotDeg(-19.9f, -19.7f, -12.7f));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(-49.6f, -21.1f, 0));
        m.put(BoneId.L_SHOULDER, BonePose.rotDeg(25, -9.4f, 13.7f));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-38, -30, 30));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-30, 0, 10));
        m.put(BoneId.L_HAND, BonePose.rotDeg(36.4f, -27.2f, -16.1f));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-26.4f, 0, 17));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(31.3f, 0, 0));
        m.put(BoneId.L_FOOT, BonePose.rotDeg(-8, -1.6f, 2.2f));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-5, 0, -5.7f));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(9.7f, 6.6f, 0));
        m.put(BoneId.R_FOOT, BonePose.rotDeg(-23.8f, -5, -5));
        return m;
    }

    /**
     * Reverse backhand end: blade whipped across the front to the front-right, both hands
     * gripping at the body's front-center (FK-tuned: tip (-4.0, 1.9, 3.2), grip reachable ~1.30m).
     * This matches the server's forward cone for the second cleave.
     */
    private static EnumMap<BoneId, BonePose> cleaveSecondEnd() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.21f, 0, 22, -27, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(12, -16, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(12, -23, 18));
        m.put(BoneId.HEAD, BonePose.rotDeg(-12, 18, 0));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(-9, 11, 28));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(25, -31, 8));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-29, 5, 6));
        m.put(BoneId.R_HAND, BonePose.rotDeg(14, 6, -17));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(-29, 45, -12));
        m.put(BoneId.L_SHOULDER, BonePose.rotDeg(0, -8, 10));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-70, 10, 22));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-40, 0, 8));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-16, 0, 17));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(26, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-15, 0, -16));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(25, 0, 0));
        return m;
    }

    /**
     * Front-center guard: blade held horizontal across the front pointing right
     * (FK-tuned tip (-5.4, 2.3, 1.8), torso clearance ~0.85m, grip reachable ~1.23m).
     * Used only as the recovery midpoint after the second impact (the reverse swing
     * itself now runs {@code UNWIND -> SECOND} directly; see {@link #reverseDirect}).
     */
    private static EnumMap<BoneId, BonePose> cleaveGuardPose() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.08f, 0, -3, 8, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(2, 9, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-1, 5, 14));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(2, 11, 8));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-21, 10, 3));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-124, -10, -5));
        m.put(BoneId.R_HAND, BonePose.rotDeg(3, -21, -10));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(9, -35, 4));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-12, 0, 13));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(17, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-8, 0, -14));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(19, 0, 0));
        return m;
    }

    /**
     * Cleave-end pose with the torso yaw unwound toward facing forward (pelvis/spine ry
     * -&gt; 10/7/5, pitch/roll and arm/blade locals preserved from {@link #cleaveEnd()}).
     * Unwinding the torso first rotates the blade rigidly with the body (clearance
     * preserved), so the follow-up reverse swing can run {@code UNWIND -> SECOND} as one
     * direct arc (see {@link #reverseDirect}).
     */
    private static EnumMap<BoneId, BonePose> cleaveUnwindPose() {
        EnumMap<BoneId, BonePose> m = cleaveEnd();
        // Derived from cleaveEnd: preserve its pitch/roll (and translations), only the
        // yaw unwinds toward facing forward, so the stage-1 lerp is a rigid torso turn.
        BonePose pelvis = m.get(BoneId.PELVIS);
        m.put(
                BoneId.PELVIS,
                new BonePose(pelvis.tx(), pelvis.ty(), pelvis.tz(), pelvis.rxRad(), rad(10), pelvis.rzRad()));
        BonePose lower = m.get(BoneId.SPINE_LOWER);
        m.put(
                BoneId.SPINE_LOWER,
                new BonePose(lower.tx(), lower.ty(), lower.tz(), lower.rxRad(), rad(7), lower.rzRad()));
        BonePose upper = m.get(BoneId.SPINE_UPPER);
        m.put(
                BoneId.SPINE_UPPER,
                new BonePose(upper.tx(), upper.ty(), upper.tz(), upper.rxRad(), rad(5), upper.rzRad()));
        BonePose head = m.get(BoneId.HEAD);
        m.put(
                BoneId.HEAD,
                new BonePose(head.tx(), head.ty(), head.tz(), head.rxRad(), rad(-14), head.rzRad()));
        return m;
    }

    /**
     * Second-cleave-end pose with the torso rewound to near-facing-forward (ry total ~+15deg),
     * arm/blade locals unchanged; the recovery's rigid-unwind first stage.
     */
    private static EnumMap<BoneId, BonePose> cleaveSecondUnwindPose() {
        EnumMap<BoneId, BonePose> m = cleaveSecondEnd();
        BonePose pelvis = m.get(BoneId.PELVIS);
        m.put(
                BoneId.PELVIS,
                BonePose.ofDeg(0, pelvis.ty(), pelvis.tz(), 22, 6, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(12, 4, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(12, 5, 18));
        m.put(BoneId.HEAD, BonePose.rotDeg(-12, -6, 0));
        return m;
    }

    /**
     * Blade-lowering intermediate between the shoulder carry and the ground-drag trail:
     * blade horizontal behind the boss at hand height (FK tip (-0.5, 2.9, -5.3), clearances
     * &gt;1.3m). Interpolating stance-&gt;drag directly swings the tip metres underground;
     * routing through this pose keeps the tip above the floor on both halves.
     */
    private static EnumMap<BoneId, BonePose> lowerSwordPose() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.08f, 0, -3, -7, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(-17, -9, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-12, -14, 5));
        m.put(BoneId.HEAD, BonePose.rotDeg(3, 4, 0));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(-5, -2, 1));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-20, -2, -8));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-106, -19, -4));
        m.put(BoneId.R_HAND, BonePose.rotDeg(-2, -10, -10));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(2, -27, 4));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-8, 0, 14));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(19, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-12, 0, -13));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(17, 0, 0));
        return m;
    }

    /**
     * Second blade-lowering intermediate between {@link #lowerSwordPose()} and the drag trail:
     * forearm half-rotated toward the trailing chain while the blade stays horizontal behind
     * (FK tip (-2.2, 2.7, -5.5), clearances &gt;1.4m). Splitting the lowering into two steps
     * keeps the tip above the floor through the whole transition.
     */
    private static EnumMap<BoneId, BonePose> lowerSwordPose2() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.07f, 0, -3, -10, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(-18, -12, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-11, -19, 5));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(-3, -6, 6));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-17, -5, -5));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-87, -23, -6));
        m.put(BoneId.R_HAND, BonePose.rotDeg(1, -16, -13));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(17, -33, 4));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-7, 0, 14));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(19, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-12, 0, -13));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(17, 0, 0));
        return m;
    }

    /**
     * Midpoint blade-lowering intermediate between {@link #lowerSwordPose2()} and
     * {@link #lowerSwordPose3()} (forearm ~-65deg, tip y~1.5m trailing), inserted because the
     * lower2-&gt;lower3 Euler step still overshot the tip below ground mid-segment.
     */
    private static EnumMap<BoneId, BonePose> lowerSwordPose25() {
        EnumMap<BoneId, BonePose> m = dragPose();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.18f, 0, 16, -12, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(27, -6, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(26, -11, 0));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(32, -3, -8));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(20, -15, -17));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-65, -6, 1));
        m.put(BoneId.R_HAND, BonePose.rotDeg(43, -7, -4));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(52, -11, 0));
        return m;
    }

    /**
     * Third blade-lowering intermediate between {@link #lowerSwordPose2()} and the drag trail
     * (forearm ~-55deg, tip y~1.0m trailing). The lowering chain stance -&gt; lower -&gt; lower2 -&gt;
     * lower3 -&gt; drag keeps every Euler step small enough that the tip never dips underground.
     */
    private static EnumMap<BoneId, BonePose> lowerSwordPose3() {
        EnumMap<BoneId, BonePose> m = dragPose();
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(18, -6, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(19, -13, 0));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(27, -1, -7));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(30, -13, -16));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-55, -5, 1));
        m.put(BoneId.R_HAND, BonePose.rotDeg(29, -5, -6));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(61, -10, 0));
        return m;
    }

    /**
     * Low dragging crouch chain shared by walk/lunge: blade trails back-down with the tip
     * FK-measured at y~=0.2m, z~=-6.0m behind the boss, clear of both legs and the torso.
     */
    private static EnumMap<BoneId, BonePose> dragPose() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.26f, 0, 16, -12, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(10, -6, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(12, -14, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(-18, 8, 0));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(21, 0, -5));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(37, -11, -14));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-43, -3, 2));
        m.put(BoneId.R_HAND, BonePose.rotDeg(18, -3, -7));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(70, -10, 0));
        m.put(BoneId.L_SHOULDER, BonePose.rotDeg(4, 0, 10));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-16, 0, 22));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-30, 0, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-17, 0, 16));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(29, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-15, 0, -16));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(27, 0, 0));
        return m;
    }

    /**
     * Deep lunge end pose: body pitched forward over a wide stride, blade still dragging.
     * FK-tuned: front boot planted (pivot y~0.12), rear toe-off raised, tip y~0.3m trailing.
     */
    private static EnumMap<BoneId, BonePose> lungePose() {
        EnumMap<BoneId, BonePose> m = dragPose();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.32f, 0.35f, 24, -19, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(12, -10, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(14, -20, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-59, 0, 22));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(51, 0, 0));
        m.put(BoneId.L_FOOT, BonePose.rotDeg(-4, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(24, 0, -12));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(17, 0, 0));
        m.put(BoneId.R_FOOT, BonePose.rotDeg(-36, 0, 0));
        // Reduced sword pitch keeps the tip grazing the ground in the deepened lunge pitch.
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(74, -8, 0));
        return m;
    }

    /**
     * Stomp-thrust foot lift (B-209 V3.41): the left leg is raised forward with the
     * knee bent (thigh -58deg like the proven lunge front leg, shin +72deg) while the
     * right boot stays planted in the carry stance and the greatsword keeps its
     * verified shoulder-carry pose, so the tip/head clearances of {@link #stance()}
     * hold unchanged through the lift and the rapid stomp back down.
     */
    private static EnumMap<BoneId, BonePose> stompLiftPose() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.04f, 0, -3, 0, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-58, 0, 14));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(72, 0, 0));
        m.put(BoneId.L_FOOT, BonePose.rotDeg(-14, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-10, 0, -14));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(18, 0, 0));
        m.put(BoneId.R_FOOT, BonePose.rotDeg(-8, 0, 0));
        return m;
    }

    /**
     * Lunge terminus: blade launched from the ground up into the sky.
     * FK-tuned: tip y~8.2m high behind, blade clears the helm by ~0.7m, both boots grounded.
     */
    private static EnumMap<BoneId, BonePose> uppercutEnd() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.14f, 0.1f, -14, 28, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(-6, 14, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-14, 22, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(-17, -14, -3));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(11, -4, -29));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-154, 13, -7));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-24, 5, 3));
        m.put(BoneId.R_HAND, BonePose.rotDeg(-5, 2, -6));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(83, -8, -10));
        m.put(BoneId.L_SHOULDER, BonePose.rotDeg(0, 6, 12));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(36, 0, 32));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-16, 0, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-18, 0, 11));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(26, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(16, 0, -15));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(22, 0, 0));
        return m;
    }

    /**
     * Feigned stagger: dropped to one knee (right knee grounded, left boot planted ahead),
     * head bowed, blade hanging forward-down with the tip resting just above the ground
     * (FK-tuned tip y~0.05m at z~4.1m, clear of the torso by ~1.1m).
     */
    private static EnumMap<BoneId, BonePose> feintPose() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.82f, 0, 28, 0, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(16, 0, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(20, -8, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(26, 0, 0));
        m.put(BoneId.L_SHOULDER, BonePose.rotDeg(6, 0, 10));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(22, 0, 20));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-14, 0, 0));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(-3, 1, -7));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(29, 1, -17));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-24, -1, 1));
        m.put(BoneId.R_HAND, BonePose.rotDeg(-10, -1, 1));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(-41, -1, -10));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-85, 0, 13));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(112, 0, 0));
        m.put(BoneId.L_FOOT, BonePose.rotDeg(-14, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-1, 0, -5));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(70, 0, 0));
        m.put(BoneId.R_FOOT, BonePose.rotDeg(-44, 0, 0));
        return m;
    }

    /**
     * Flash-glint coil: body wound -70deg on the root, blade cocked high behind the right
     * shoulder ready for the spin (FK-tuned: tip y~7.3m, both boots grounded, grip reachable).
     */
    private static EnumMap<BoneId, BonePose> coilPose() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.ROOT, BonePose.rotDeg(0, -70, 0));
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.34f, 0, 18, -24, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(10, -18, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(10, -34, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(-10, 24, 0));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(3, 30, -15));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-92, 7, -7));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-42, -2, 9));
        m.put(BoneId.R_HAND, BonePose.rotDeg(8, -8, 0));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(-24, -20, -36));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-52, 12, 24));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-36, 0, 8));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-37, 0, 22));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(54, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-18, 0, -20));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(42, 0, 0));
        return m;
    }

    /**
     * Spin terminus: root yaw at +290deg (a full 360deg turn from the coil), blade extended
     * horizontally (FK-tuned tip radius ~3.9m at y~2.8m, grip reachable, boots grounded).
     */
    private static EnumMap<BoneId, BonePose> spinEndPose() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.ROOT, BonePose.rotDeg(0, 290, 0));
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.18f, 0, 16, 10, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(-2, 7, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(2, 17, -6));
        m.put(BoneId.HEAD, BonePose.rotDeg(-10, -12, 0));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(-7, 31, -6));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-19, 69, -68));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-34, 8, 0));
        m.put(BoneId.R_HAND, BonePose.rotDeg(-2, 11, -3));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(-10, 11, 20));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-30, -18, 30));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-22, 0, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-24, 0, 17));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(34, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-18, 0, -16));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(30, 0, 0));
        return m;
    }

    /** Left fist raised to the sky for the ash-pillar chant; sword stays carried on the right shoulder. */
    private static EnumMap<BoneId, BonePose> raisePose() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.10f, 0, -6, 6, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(-4, 4, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-10, 10, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(-16, -6, 0));
        m.put(BoneId.L_SHOULDER, BonePose.rotDeg(0, 0, 14));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-168, 4, 16));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-14, 0, 0));
        m.put(BoneId.L_HAND, BonePose.rotDeg(0, 0, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-12, 0, 15));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-12, 0, -15));
        return m;
    }

    /** Left fist slammed toward the earth, torso pitched over the chant. */
    private static EnumMap<BoneId, BonePose> slamPose() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.24f, 0, 22, 4, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(12, 2, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(16, 6, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(10, -2, 0));
        m.put(BoneId.L_SHOULDER, BonePose.rotDeg(0, 0, 8));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-42, 0, 20));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-10, 0, 0));
        m.put(BoneId.L_HAND, BonePose.rotDeg(0, 0, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-24, 0, 16));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(30, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-14, 0, -16));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(24, 0, 0));
        return m;
    }

    /**
     * Phase-2 awakening pose (B-209): a genuine front two-handed greatsword plant held
     * at waist/lower-sternum height. Torso upright (total spine pitch 0deg, head net
     * -14deg) so mask and chest furnace core stay visible; the right upper arm reaches
     * forward-out (rx-52, never the old backward +96deg snap behind the back) and the
     * right forearm bends naturally forward-inward (rx-33) with the elbow cleanly
     * outside the torso at FK (-0.82,2.58,0.61). Both hands sit low in front of the
     * torso (R_HAND FK (-0.38,2.26,1.05), L_HAND FK (0.18,2.48,0.87) after the grip-IK
     * pass, left fist on the rear grip (d~0.01m), forearms ~0.6m apart), i.e. below the
     * glowing chest furnace (y~2.95..3.45) so it and the horned helm are never occluded
     * by the hilt/blade from frontal cameras. The blade runs steeply down-forward to
     * the boss's right-front ground (tip FK (-3.99,0.21,4.20); head clearance ~0.79m,
     * torso clearance ~0.63m, FK-verified).
     * The previous pose folded the right forearm -173deg into the ribs and pierced the
     * left forearm through the chest behind the back (04/05/06 audit) — removed.
     * Left-arm locals are authored at the grip-IK solution so the blend ramp is still.
     */
    private static EnumMap<BoneId, BonePose> plantedPose() {
        EnumMap<BoneId, BonePose> m = stance();
        // B-209 V2 polish (Shot 04/05): hands lowered to waist/lower-sternum height
        // (R_HAND y~2.26, L_HAND y~2.48 after grip-IK) so the chest furnace
        // (y~2.95..3.45) and horned helm stay 100% open, keeping the anatomical
        // forward two-handed grip (right forearm rx-33, both elbows outside the
        // torso) and the planted down-forward-right tip (tip FK ~(-3.99,0.21,4.20)).
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.18f, 0, 6, -1, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(-2, -2, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-4, -2, -4));
        m.put(BoneId.HEAD, BonePose.rotDeg(-14, 0, 0));
        m.put(BoneId.L_SHOULDER, BonePose.rotDeg(0, 0, -1));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-43, 0, 13));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-85, 0, -70));
        m.put(BoneId.L_HAND, BonePose.rotDeg(25, -5, -38));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(16, 25, -15));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-52, -47, 28));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-33, 26, 36));
        m.put(BoneId.R_HAND, BonePose.rotDeg(25, -5, -38));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(50, -132, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-12, 0, 17));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(27, 0, 0));
        m.put(BoneId.L_FOOT, BonePose.rotDeg(-8, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-12, 0, -18));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(27, 0, 0));
        m.put(BoneId.R_FOOT, BonePose.rotDeg(-8, 0, 0));
        return m;
    }

    /**
     * Awakening climax: the same anatomical waist-height plant as {@link #plantedPose()}
     * with the torso straightened a few degrees more (total spine pitch -5deg, head net
     * -15deg) so the mask and chest core face the camera. Both hands stay low in front
     * of the torso (R_HAND FK (-0.40,2.28,1.04), L_HAND FK (0.14,2.48,0.88), left fist on
     * the rear grip d~0.01m, elbows outside the torso, right forearm rx-28), i.e. below
     * the chest furnace (y~2.95..3.45) and helm so both stay unobstructed, and the blade
     * stays planted steeply down-forward to the right-front ground (tip FK
     * (-3.99,0.32,4.28); head clearance ~0.81m, torso clearance ~0.65m). Arm/sword
     * locals stay close to the planted pose so the planted-&gt;majestic lerp never swings
     * the tip underground or through the head/torso (FK-verified over the whole clip:
     * tip y&gt;=0.18m, head clearance &gt;=0.78m, torso clearance &gt;=0.62m).
     * (The previous overhead "roar" read as a barbell lift — removed.)
     */
    private static EnumMap<BoneId, BonePose> majesticPose() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.16f, 0, 2, -2, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(-3, -2, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-4, -2, -6));
        m.put(BoneId.HEAD, BonePose.rotDeg(-10, 0, 0));
        m.put(BoneId.L_SHOULDER, BonePose.rotDeg(0, 0, -1));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-42, 0, 11));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-59, 0, -68));
        m.put(BoneId.L_HAND, BonePose.rotDeg(12, -7, -40));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(18, 38, -9));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-51, -55, 28));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-28, 31, 25));
        m.put(BoneId.R_HAND, BonePose.rotDeg(12, -7, -40));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(53, -137, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-12, 0, 17));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(27, 0, 0));
        m.put(BoneId.L_FOOT, BonePose.rotDeg(-8, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-12, 0, -18));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(27, 0, 0));
        m.put(BoneId.R_FOOT, BonePose.rotDeg(-8, 0, 0));
        return m;
    }

    /**
     * Sky-slam launch crouch: coiled deep, blade dragged low behind. The right-arm chain uses
     * the Euler-midway configuration (forearm ~-43deg) so the lowering transition from the
     * carry stays above ground; endpoint FK matches the previous crouch (tip y~0.5m behind).
     */
    private static EnumMap<BoneId, BonePose> skyCrouchPose() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.58f, 0, 28, 0, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(14, 0, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(14, 0, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(8, 0, 0));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(14, -5, -10));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(42, -4, -17));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-43, -3, 2));
        m.put(BoneId.R_HAND, BonePose.rotDeg(16, -3, -6));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(70, -8, 0));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(28, 0, 18));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-14, 0, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-62, 0, 10));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(90, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-62, 0, -10));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(90, 0, 0));
        return m;
    }

    /**
     * Mid-leap apex pose: both hands lift the blade overhead (grip IK reachable ~1.42m,
     * blade clears the head by ~0.84m), legs trailing.
     */
    private static EnumMap<BoneId, BonePose> aerialPose() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.04f, 0, -16, 0, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(-6, 0, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-16, 0, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(1, 0, -3));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(-15, -3, -25));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(177, 1, -1));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-25, 7, 0));
        m.put(BoneId.R_HAND, BonePose.rotDeg(11, 5, -10));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(123, -4, 0));
        m.put(BoneId.L_SHOULDER, BonePose.rotDeg(0, -4, 14));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-152, -6, 20));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-28, 0, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(24, 0, 10));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(50, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(18, 0, -10));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(54, 0, 0));
        return m;
    }

    /**
     * Meteor slam crater pose: both hands drive the blade down across the front into the
     * earth (FK-tuned tip y~0.0m at the ground, grip reachable ~1.41m, boots grounded).
     */
    private static EnumMap<BoneId, BonePose> skySlamPose() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.43f, 0, 36, -3, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(15, 0, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(24, -1, -1));
        m.put(BoneId.HEAD, BonePose.rotDeg(16, 0, 0));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(8, -16, 7));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(59, -14, 7));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-18, 4, 12));
        m.put(BoneId.R_HAND, BonePose.rotDeg(-4, 0, 3));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(-57, -1, 0));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-44, 0, 30));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-22, 0, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-39, 0, 17));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(55, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-9, 0, -11));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(23, 0, 0));
        return m;
    }

    /**
     * Molten third-hit windup: both hands at maximum overhead, chest arched up
     * (FK-tuned tip y~6.2m behind, grip reachable ~1.41m, boots grounded).
     */
    private static EnumMap<BoneId, BonePose> moltenWindup() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.23f, 0, 8, -8, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(5, -6, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-6, -8, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(-29, 3, -2));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(13, 14, -23));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-163, 6, 1));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-7, -8, 5));
        m.put(BoneId.R_HAND, BonePose.rotDeg(16, -10, 3));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(-35, -15, 0));
        m.put(BoneId.L_SHOULDER, BonePose.rotDeg(0, -4, 12));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-160, 6, 18));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-22, 0, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-21, 0, 23));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(34, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-21, 0, -23));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(34, 0, 0));
        return m;
    }

    /**
     * Molten vertical fissure slam end pose: both hands drive the blade down across the
     * front (FK-tuned tip y~0.0m at the ground, grip reachable ~1.40m, boots grounded).
     */
    private static EnumMap<BoneId, BonePose> moltenSlamEnd() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.44f, 0, 38, -5, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(16, 0, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(24, 0, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(18, 0, 0));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(7, -15, 5));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(63, -15, 8));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-13, 3, 10));
        m.put(BoneId.R_HAND, BonePose.rotDeg(-1, 1, 2));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(-70, 0, 0));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-52, 0, 26));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-20, 0, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-39, 0, 18));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(53, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-9, 0, -12));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(21, 0, 0));
        return m;
    }

    /**
     * Post-judgment punish window: slumped over the planted blade, head down.
     * Pelvis/sword angles keep the tip at the ground in this deeper slump (no underground tip).
     */
    private static EnumMap<BoneId, BonePose> staggerPose() {
        EnumMap<BoneId, BonePose> m = moltenSlamEnd();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.44f, 0, 40, -5, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(18, 0, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(26, 0, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(28, 0, 0));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(46, -15, -12));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-10, 3, 0));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(-88, 0, 0));
        return m;
    }

    /**
     * Defeat end pose: one knee down (right knee grounded, left boot planted ahead),
     * greatsword thrust shallow into the earth ahead (FK-tuned tip y~=0.0m at z~+5.9m)
     * and leaned on like a cane, head bowed.
     */
    private static EnumMap<BoneId, BonePose> defeatPose() {
        EnumMap<BoneId, BonePose> m = stance();
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.69f, 0, 18, 0, 0));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(12, 0, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(14, -5, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(22, 0, 0));
        m.put(BoneId.L_SHOULDER, BonePose.rotDeg(4, 0, 8));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(18, 0, 16));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-24, 0, 0));
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(-3, 0, 0));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(-47, 0, -6));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-17, 0, 0));
        m.put(BoneId.R_HAND, BonePose.rotDeg(-2, 0, 0));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(23, 0, 0));
        m.put(BoneId.L_THIGH, BonePose.rotDeg(-77, 0, 11));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(111, 0, 0));
        m.put(BoneId.L_FOOT, BonePose.rotDeg(-16, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(8, 0, -4));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(71, 0, 0));
        m.put(BoneId.R_FOOT, BonePose.rotDeg(-30, 0, 0));
        return m;
    }

    // Baked once. Only use as interpolation inputs; IK, breathing and cape
    // simulation must always receive their own mutable map.
    private static final EnumMap<BoneId, BonePose> STANCE = stance();
    private static final EnumMap<BoneId, BonePose> WINDUP = cleaveWindup();
    private static final EnumMap<BoneId, BonePose> END = cleaveEnd();
    private static final EnumMap<BoneId, BonePose> SECOND = cleaveSecondEnd();
    private static final EnumMap<BoneId, BonePose> GUARD = cleaveGuardPose();
    private static final EnumMap<BoneId, BonePose> UNWIND = cleaveUnwindPose();
    private static final EnumMap<BoneId, BonePose> SECOND_UNWIND = cleaveSecondUnwindPose();
    private static final EnumMap<BoneId, BonePose> MOLTEN_WINDUP = moltenWindup();
    private static final EnumMap<BoneId, BonePose> MOLTEN_END = moltenSlamEnd();
    private static final EnumMap<BoneId, BonePose> STAGGER = staggerPose();
    private static final EnumMap<BoneId, BonePose> PLANTED = plantedPose();
    private static final EnumMap<BoneId, BonePose> MAJESTIC = majesticPose();

    // --- Motion evaluators ---

    private static MotionSample evalIdle(float p, boolean p2) {
        EnumMap<BoneId, BonePose> m = new EnumMap<>(STANCE);
        float breath = (float) Math.sin(p * Math.PI * 2.0);
        // Slow heavy breath: pelvis, chest, sword arm and carried blade rise/fall together.
        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.06f + breath * 0.03f, 0, -3, 0, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(-3 + breath * 1.8f, -4 + breath * 1.2f, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(3 - breath * 1.4f, 4 - breath * 1.6f, 0));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(17 + breath * 1.0f, -14, 16));
        // Ride stance() directly via rotAdd so the breath cycle never drifts away
        // from the verified shoulder-carry pose (pommel outboard x<=-0.75, |dx|>=2.48).
        rotAdd(m, BoneId.R_UPPER_ARM, breath * 2.0f, 0, 0);
        rotAdd(m, BoneId.GREATSWORD, -breath * 1.5f, 0, 0);
        return new MotionSample(
                BossRenderSnapshot.MOTION_IDLE, p, m, false, false, false, 0.05f, p2 ? 1.0f : 0.0f, p2 ? 0.55f : 0.2f);
    }

    private static MotionSample evalWalkDrag(float p, boolean p2) {
        EnumMap<BoneId, BonePose> m = new EnumMap<>(STANCE);
        float cycle = (float) (p * Math.PI * 2.0);
        float s = (float) Math.sin(cycle);
        float c = (float) Math.cos(cycle);
        float bob = Math.abs(c) * 0.05f - 0.03f;

        m.put(BoneId.PELVIS, BonePose.ofDeg(0, -0.10f + bob, 0, 14, s * 7.0f, s * 2.5f));
        m.put(BoneId.SPINE_LOWER, BonePose.rotDeg(10, -s * 4.0f, 0));
        m.put(BoneId.SPINE_UPPER, BonePose.rotDeg(8, -10 - s * 5.0f, 0));
        m.put(BoneId.HEAD, BonePose.rotDeg(-14, 8, 0));

        // Heavy stride legs (small amplitudes keep the dragged tip glued near the ground).
        m.put(BoneId.L_THIGH, BonePose.rotDeg(s * 26.0f - 4.0f, 0, 12));
        m.put(BoneId.L_SHIN, BonePose.rotDeg(18 + Math.max(0.0f, -s * 28.0f), 0, 0));
        m.put(BoneId.L_FOOT, BonePose.rotDeg(-8 - s * 6.0f, 0, 0));
        m.put(BoneId.R_THIGH, BonePose.rotDeg(-s * 26.0f - 4.0f, 0, -12));
        m.put(BoneId.R_SHIN, BonePose.rotDeg(18 + Math.max(0.0f, s * 28.0f), 0, 0));
        m.put(BoneId.R_FOOT, BonePose.rotDeg(-8 + s * 6.0f, 0, 0));

        // Right arm hangs back-down; the blade trails shallow behind at tip y ~= 0.4m.
        // Amplitudes are deliberately tiny so swordTip.y stays inside [0.05, 0.85] all cycle.
        m.put(BoneId.R_SHOULDER, BonePose.rotDeg(8, 6, -6));
        m.put(BoneId.R_UPPER_ARM, BonePose.rotDeg(24 + s * 1.5f, -4, -14));
        m.put(BoneId.R_FOREARM, BonePose.rotDeg(-12 + s * 1.5f, 0, 4));
        m.put(BoneId.R_HAND, BonePose.rotDeg(0, 0, -4));
        m.put(BoneId.GREATSWORD, BonePose.rotDeg(106 + c * 1.0f, -8, 0));

        // Left arm counter-swings against the stride.
        m.put(BoneId.L_SHOULDER, BonePose.rotDeg(0, 0, 6));
        m.put(BoneId.L_UPPER_ARM, BonePose.rotDeg(-12 - s * 16.0f, 0, 18));
        m.put(BoneId.L_FOREARM, BonePose.rotDeg(-28, 0, 0));

        return new MotionSample(
                BossRenderSnapshot.MOTION_WALK_DRAG, p, m, false, true, false, 0.18f, p2 ? 1.0f : 0.0f, p2 ? 0.65f : 0.25f);
    }

    private static MotionSample evalDelayedCleave(float p, boolean p2) {
        // Server ticks (HuntBossKit, clip 58t): first cone impact at 23t, second at 23t+11t=34t.
        final float impact1 = 23.0f / 58.0f;
        final float impact2 = 34.0f / 58.0f;
        var stance = STANCE;
        var windup = WINDUP;
        var end = END;
        var second = SECOND;
        var guard = GUARD;
        var unwind = UNWIND;
        var secondUnwind = SECOND_UNWIND;
        EnumMap<BoneId, BonePose> m;
        boolean slash = false;
        boolean impact = false;
        float wind;
        float emissive = p2 ? 0.7f : 0.3f;

        if (p < 0.22f) {
            // Deep sink + both-hands overhead windup behind the right shoulder.
            m = lerpMap(stance, windup, easeOutCubic(seg(p, 0.0f, 0.22f)));
            wind = 0.25f * seg(p, 0.0f, 0.22f);
        } else if (p < 0.28f) {
            // Tense delay hold: micro-tremor while emissive climbs toward the snap.
            float t = seg(p, 0.22f, 0.28f);
            float tremor = (float) Math.sin(t * Math.PI * 10.0) * 1.4f;
            m = lerpMap(windup, windup, 0.0f);
            rotAdd(m, BoneId.SPINE_UPPER, 0, tremor, 0);
            rotAdd(m, BoneId.GREATSWORD, tremor * 0.7f, 0, tremor * 0.5f);
            wind = 0.15f;
            emissive = 0.3f + 0.6f * t;
        } else if (p < impact1) {
            // 220deg horizontal-oblique cleave, completing exactly at the 23t impact.
            // The sweep now starts at p=0.28 (the tremor hold ends there) instead of
            // 0.32, which stretches the window from ~4.4 to ~6.8 ticks: the old window
            // warped the whole arc into the last couple of frames (Bot capture
            // timeouts, post-impact detachment). A pure quint (t^5) left the tip parked
            // until the last ~1.5 ticks and then warped the whole arc in one snap; the
            // linear+cubic blend below starts the heavy blade moving at once and still
            // accelerates into the impact, so the grand mid-swing arc stays visible.
            // Slash/wind flags engage at p=0.30, once the blade is visibly under way
            // (the first ~0.3 ticks of travel are sub-0.2m).
            float s = seg(p, 0.28f, impact1);
            float t = 0.20f * s + 0.80f * s * s * s;
            m = outwardCleave(t);
            slash = p >= 0.30f;
            wind = slash ? 1.0f : 0.15f;
            emissive = 1.0f;
        } else if (p < 0.50f) {
            // Hit-stop hold at the cleave end while the second telegraph runs.
            m = lerpMap(end, end, 0.0f);
            wind = 0.45f;
            emissive = 0.85f;
        } else if (p < 0.53f) {
            // Reverse swing stage 1: unwind the wound torso (blade rigid with the body)…
            float t = easeInOutCubic(seg(p, 0.50f, 0.53f));
            m = lerpMap(end, unwind, t);
            slash = true;
            wind = 0.8f;
            emissive = 1.0f;
        } else if (p < impact2) {
            // …stage 2: swing straight from the unwound torso to the reverse end pose
            // at the 34t impact — no front-guard detour (that zig-zag spelled the
            // two thin ribbon spikes). Same heavy linear+cubic acceleration as hit 1.
            float s = seg(p, 0.53f, impact2);
            float t = 0.20f * s + 0.80f * s * s * s;
            m = reverseDirect(t);
            slash = true;
            wind = 0.95f;
            emissive = 1.0f;
        } else if (p < 0.70f) {
            m = lerpMap(second, second, 0.0f);
            wind = 0.4f;
            emissive = 0.85f;
        } else if (p < 0.79f) {
            // Recovery stage 1: rigid torso rewind, blade locals unchanged.
            float t = easeInOutCubic(seg(p, 0.70f, 0.79f));
            m = lerpMap(second, secondUnwind, t);
            wind = 0.3f * (1.0f - t);
            emissive = 0.85f - 0.15f * t;
        } else if (p < 0.90f) {
            float t = easeInOutCubic(seg(p, 0.79f, 0.90f));
            m = lerpMap(secondUnwind, guard, t);
            wind = 0.25f * (1.0f - t);
            emissive = 0.7f - 0.2f * t;
        } else {
            float t = easeOutCubic(seg(p, 0.90f, 1.0f));
            m = lerpMap(guard, stance, t);
            wind = 0.2f * (1.0f - t);
            emissive = 0.5f - 0.2f * t;
        }
        impact = (p >= impact1 && p < 0.435f) || (p >= impact2 && p < 0.625f);

        return new MotionSample(
                BossRenderSnapshot.MOTION_DELAYED_CLEAVE,
                p, m, slash, false, impact, wind, p2 ? 1.0f : 0.0f, emissive);
    }

    private static MotionSample evalDragLunge(float p, boolean p2) {
        // Server ticks (clip 52t): drag terminus/teleport at 18t, uppercut circle impact at 18t+10t=28t.
        final float lungeEnd = 18.0f / 52.0f;
        final float upperImpact = 28.0f / 52.0f;
        EnumMap<BoneId, BonePose> stance = stance();
        EnumMap<BoneId, BonePose> lower = lowerSwordPose();
        EnumMap<BoneId, BonePose> lower2 = lowerSwordPose2();
        EnumMap<BoneId, BonePose> lower3 = lowerSwordPose3();
        EnumMap<BoneId, BonePose> lower25 = lowerSwordPose25();
        EnumMap<BoneId, BonePose> drag = dragPose();
        EnumMap<BoneId, BonePose> lunge = lungePose();
        EnumMap<BoneId, BonePose> uppercut = uppercutEnd();
        // Launch target with the upper-arm pitch wrapped +360deg so the arm rotates
        // forward-and-up overhead instead of the long way through the ground behind.
        EnumMap<BoneId, BonePose> uppercutFwd = new EnumMap<>(uppercut);
        BonePose rup = uppercutFwd.get(BoneId.R_UPPER_ARM);
        uppercutFwd.put(
                BoneId.R_UPPER_ARM,
                new BonePose(
                        rup.tx(), rup.ty(), rup.tz(),
                        rup.rxRad() + (float) Math.PI * 2.0f, rup.ryRad(), rup.rzRad()));
        EnumMap<BoneId, BonePose> m;
        boolean dragging = p >= 0.15f && p < 0.42f;
        boolean slash = false;
        boolean impact = false;
        float wind;

        if (p < 0.05f) {
            // Lower the carried blade to horizontal behind the boss in two steps
            // (direct stance->drag interpolation swings the tip metres underground).
            float t = easeOutCubic(seg(p, 0.0f, 0.05f));
            m = lerpMap(stance, lower, t);
            wind = 0.3f * t;
        } else if (p < 0.085f) {
            float t = easeInOutCubic(seg(p, 0.05f, 0.085f));
            m = lerpMap(lower, lower2, t);
            wind = 0.5f * t;
        } else if (p < 0.115f) {
            float t = easeInOutCubic(seg(p, 0.085f, 0.115f));
            float ts = easeInOutCubic(seg(p, 0.10f, 0.115f));
            m = lerpMapSwordLate(lower2, lower25, t, ts);
            wind = 0.55f * t;
        } else if (p < 0.15f) {
            float t = easeInOutCubic(seg(p, 0.115f, 0.15f));
            m = lerpMap(lower25, lower3, t);
            wind = 0.6f * t;
        } else if (p < 0.20f) {
            float t = easeInOutCubic(seg(p, 0.15f, 0.20f));
            m = lerpMap(lower3, drag, t);
            wind = 0.65f * t;
        } else if (p < lungeEnd) {
            // Low forward lunge, blade grazing the ground the whole way to the 18t terminus.
            float t = easeInOutCubic(seg(p, 0.20f, lungeEnd));
            m = lerpMap(drag, lunge, t);
            wind = 0.65f + 0.2f * t;
        } else if (p < 0.42f) {
            // Gather at the terminus before the launch (second telegraph is running).
            m = lerpMap(lunge, lunge, 0.0f);
            wind = 0.5f;
        } else if (p < upperImpact) {
            // Ground-to-sky uppercut launch, completing exactly at the 28t uppercut impact.
            float t = easeInQuint(seg(p, 0.42f, upperImpact));
            m = lerpMap(lunge, uppercutFwd, t);
            slash = true;
            wind = 1.05f;
        } else if (p < 0.66f) {
            m = lerpMap(uppercut, uppercut, 0.0f);
            wind = 0.5f;
        } else {
            float t = easeOutCubic(seg(p, 0.66f, 1.0f));
            m = lerpMap(uppercut, stance, t);
            wind = 0.3f * (1.0f - t);
        }
        impact = p >= upperImpact && p < 0.585f;

        return new MotionSample(
                BossRenderSnapshot.MOTION_DRAG_LUNGE,
                p, m, slash, dragging, impact, wind, p2 ? 1.0f : 0.0f, slash ? 1.0f : (p2 ? 0.7f : 0.35f));
    }

    private static MotionSample evalFeintCounter(float p, boolean p2) {
        // Server ticks (clip 54t): metallic flash at 16t, 360deg spin impact at 22t.
        final float flash = 16.0f / 54.0f;
        final float spinImpact = 22.0f / 54.0f;
        EnumMap<BoneId, BonePose> stance = stance();
        EnumMap<BoneId, BonePose> feint = feintPose();
        EnumMap<BoneId, BonePose> coil = coilPose();
        EnumMap<BoneId, BonePose> spinEnd = spinEndPose();
        EnumMap<BoneId, BonePose> stanceAfterSpin = stance();
        stanceAfterSpin.put(BoneId.ROOT, BonePose.rotDeg(0, 360, 0));
        // Coil at the spin-end root yaw (-70deg + 360deg = 290deg): folding the extended
        // blade back to this pose before unwinding the root keeps it clear of the helm.
        EnumMap<BoneId, BonePose> coilAtSpinEnd = coilPose();
        coilAtSpinEnd.put(BoneId.ROOT, BonePose.rotDeg(0, 290, 0));
        EnumMap<BoneId, BonePose> m;
        boolean slash = false;
        boolean impact = false;
        float wind;
        float emissive = p2 ? 0.5f : 0.25f;

        if (p < 0.18f) {
            // Feigned collapse: drops to one knee, head bowed.
            m = lerpMap(stance, feint, easeOutCubic(seg(p, 0.0f, 0.18f)));
            wind = 0.05f;
        } else if (p < 0.26f) {
            // Held stagger, then...
            float t = seg(p, 0.18f, 0.26f);
            m = lerpMap(feint, feint, 0.0f);
            rotAdd(m, BoneId.HEAD, 4.0f * t, 0, 0);
            rotAdd(m, BoneId.SPINE_UPPER, 2.0f * t, 0, 0);
            wind = 0.05f;
        } else if (p < flash) {
            // ...sharp flash-glint coil snapping shut exactly at the 16t metallic clang.
            float t = seg(p, 0.26f, flash);
            m = lerpMap(feint, coil, easeInQuad(t));
            wind = 0.4f;
            emissive = 0.3f + 0.7f * t;
        } else if (p < spinImpact) {
            // Full 360-degree spinning counter-slash (root yaw -70 -> +290),
            // completing exactly at the 22t omnidirectional impact.
            float t = easeInQuint(seg(p, flash, spinImpact));
            m = lerpMap(coil, spinEnd, t);
            slash = true;
            wind = 1.15f;
            emissive = 1.0f;
        } else if (p < 0.52f) {
            m = lerpMap(spinEnd, spinEnd, 0.0f);
            wind = 0.5f;
            emissive = 1.0f;
        } else if (p < 0.72f) {
            // Fold the extended blade back to the coil (at the spin-end root yaw) first…
            float t = easeInOutCubic(seg(p, 0.52f, 0.72f));
            m = lerpMap(spinEnd, coilAtSpinEnd, t);
            wind = 0.35f * (1.0f - t);
            emissive = 1.0f - 0.3f * t;
        } else {
            // …then unwind the root 290deg -> 360deg into the carry stance.
            float t = easeInOutCubic(seg(p, 0.72f, 1.0f));
            m = lerpMap(coilAtSpinEnd, stanceAfterSpin, t);
            wind = 0.25f * (1.0f - t);
            emissive = 0.7f - 0.35f * t;
        }
        impact = p >= spinImpact && p < 0.455f;

        return new MotionSample(
                BossRenderSnapshot.MOTION_FEINT_COUNTER,
                p, m, slash, false, impact, wind, p2 ? 1.0f : 0.0f, emissive);
    }

    private static MotionSample evalDelayedAshPillars(float p, boolean p2) {
        // Server ticks (clip 68t): pillar strikes at 14t/22t/30t (spawn every 8t + 14t zone),
        // secondary eruptions at +28t: 42t/50t/58t. The chant fist meets the earth on each strike.
        final float strike1 = 14.0f / 68.0f;
        final float strike2 = 22.0f / 68.0f;
        final float strike3 = 30.0f / 68.0f;
        final float erupt1 = 42.0f / 68.0f;
        final float erupt2 = 50.0f / 68.0f;
        final float erupt3 = 58.0f / 68.0f;
        EnumMap<BoneId, BonePose> stance = stance();
        EnumMap<BoneId, BonePose> raise = raisePose();
        EnumMap<BoneId, BonePose> slam = slamPose();
        EnumMap<BoneId, BonePose> m;
        boolean impact = false;
        float wind;
        float raiseAmt;

        if (p < 0.14f) {
            float t = easeOutCubic(seg(p, 0.0f, 0.14f));
            m = lerpMap(stance, raise, t);
            raiseAmt = t;
            wind = 0.35f * t;
        } else if (p < strike1) {
            // First fist slam into the earth, landing exactly on the 14t strike.
            float t = easeInQuad(seg(p, 0.14f, strike1));
            m = lerpMap(raise, slam, t);
            raiseAmt = 1.0f - t;
            wind = 0.8f;
        } else if (p < 0.26f) {
            float t = easeOutCubic(seg(p, strike1, 0.26f));
            m = lerpMap(slam, raise, t);
            raiseAmt = t;
            wind = 0.35f * t;
        } else if (p < strike2) {
            // Second strike at 22t.
            float t = easeInQuad(seg(p, 0.26f, strike2));
            m = lerpMap(raise, slam, t);
            raiseAmt = 1.0f - t;
            wind = 0.8f;
        } else if (p < 0.38f) {
            float t = easeOutCubic(seg(p, strike2, 0.38f));
            m = lerpMap(slam, raise, t);
            raiseAmt = t;
            wind = 0.35f * t;
        } else if (p < strike3) {
            // Third strike at 30t.
            float t = easeInQuad(seg(p, 0.38f, strike3));
            m = lerpMap(raise, slam, t);
            raiseAmt = 1.0f - t;
            wind = 0.85f;
        } else if (p < 0.55f) {
            m = lerpMap(slam, slam, 0.0f);
            raiseAmt = 0.0f;
            wind = 0.15f;
        } else if (p < 0.70f) {
            // Rise again for the secondary eruptions (42t/50t/58t).
            float t = easeOutCubic(seg(p, 0.55f, 0.70f));
            m = lerpMap(slam, raise, t);
            raiseAmt = t;
            wind = 0.35f * t;
        } else if (p < 0.86f) {
            m = lerpMap(raise, raise, 0.0f);
            raiseAmt = 1.0f;
            wind = 0.3f;
        } else {
            float t = easeInOutCubic(seg(p, 0.86f, 1.0f));
            m = lerpMap(raise, stance, t);
            raiseAmt = 1.0f - t;
            wind = 0.4f * (1.0f - t);
        }
        // Fist-slam impacts on the three strikes; secondary eruptions pulse emissive only
        // (they fire at the pillar targets, not at the boss).
        impact =
                (p >= strike1 && p < strike1 + 0.035f)
                        || (p >= strike2 && p < strike2 + 0.035f)
                        || (p >= strike3 && p < strike3 + 0.035f);
        boolean eruptionPulse =
                (p >= erupt1 && p < erupt1 + 0.035f)
                        || (p >= erupt2 && p < erupt2 + 0.035f)
                        || (p >= erupt3 && p < erupt3 + 0.035f);

        return new MotionSample(
                BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS,
                p, m, false, false, impact, wind, p2 ? 1.0f : 0.0f,
                impact || eruptionPulse ? 1.0f : 0.45f + 0.55f * raiseAmt);
    }

    private static MotionSample evalPhase2Ignite(float p) {
        // FLAG_MOLTEN_IGNITED opens the emissive pass at tick 20. A wave that
        // finished before then would jump from cold to fully lit in one frame.
        final float igniteStart = 20.0f / 52.0f;
        var stance = STANCE;
        var planted = PLANTED;
        var majestic = MAJESTIC;
        EnumMap<BoneId, BonePose> m;
        boolean impact = p >= 1.0f;
        float wind;
        float wave = easeInQuad(seg(p, igniteStart, 0.57f));

        if (p < 0.20f) {
            // Grip held in front of the upright torso, tip driven into the earth ahead.
            m = lerpMap(stance, planted, easeInOutCubic(seg(p, 0.0f, 0.20f)));
            wind = 0.25f;
        } else if (p < igniteStart) {
            // The planted blade trembles before the server's ignition cue.
            float t = seg(p, 0.20f, igniteStart);
            float tremor = (float) Math.sin(t * Math.PI * 16.0) * 1.5f;
            m = lerpMap(planted, planted, 0.0f);
            rotAdd(m, BoneId.GREATSWORD, tremor * 0.5f, 0, tremor);
            rotAdd(m, BoneId.HEAD, -6.0f * t, 0, 0);
            wind = 0.4f + 0.3f * t;
        } else if (p < 0.78f) {
            // Rise from the low plant into the dignified front-grip stance: torso straightens,
            // chest opens, head lifts, grip rises to chest height — never overhead.
            float t = seg(p, igniteStart, 0.78f);
            m = lerpMap(planted, majestic, easeInOutCubic(t));
            rotAdd(m, BoneId.HEAD, -6.0f * (1.0f - t), 0, 0);
            wind = 0.7f + 0.3f * t;
        } else {
            // Hold the majestic stance under pressure tremor; the 52t shockwave fires from it.
            float t = seg(p, 0.78f, 1.0f);
            float tremor = (float) Math.sin(t * Math.PI * 10.0) * 1.2f;
            m = lerpMap(majestic, majestic, 0.0f);
            rotAdd(m, BoneId.GREATSWORD, tremor * 0.5f, 0, tremor * 0.7f);
            rotAdd(m, BoneId.SPINE_UPPER, -0.4f * t, 0, 0);
            wind = 1.0f;
        }

        float emissive = impact ? 1.0f : 0.5f + 0.5f * wave;
        return new MotionSample(
                BossRenderSnapshot.MOTION_PHASE2_IGNITE,
                p, m, false, false, impact, wind, wave, emissive);
    }

    private static MotionSample evalSkyMeteorSlam(float p) {
        // Server ticks (clip 66t): inner-circle landing impact at 24t,
        // outer donut ring impact at 24t+13t=37t. Root height must be 0 exactly at 24t,
        // matching the server teleport to the drop point.
        final float land = 24.0f / 66.0f;
        final float ring = 37.0f / 66.0f;
        EnumMap<BoneId, BonePose> stance = stance();
        EnumMap<BoneId, BonePose> crouch = skyCrouchPose();
        EnumMap<BoneId, BonePose> aerial = aerialPose();
        EnumMap<BoneId, BonePose> slam = skySlamPose();
        EnumMap<BoneId, BonePose> m;
        boolean slash = p >= 0.24f && p <= land + 0.01f;
        boolean impact = (p >= land && p < 0.41f) || (p >= ring && p < 0.605f);
        float wind;
        float rootY = 0.0f;

        if (p < 0.03f) {
            // Lower the carried blade behind the boss in four steps (direct
            // stance->crouch interpolation would swing the tip underground).
            float t = easeOutCubic(seg(p, 0.0f, 0.03f));
            m = lerpMap(stance, lowerSwordPose(), t);
            wind = 0.2f * t;
        } else if (p < 0.05f) {
            float t = easeInOutCubic(seg(p, 0.03f, 0.05f));
            m = lerpMap(lowerSwordPose(), lowerSwordPose2(), t);
            wind = 0.25f * t;
        } else if (p < 0.065f) {
            float t = easeInOutCubic(seg(p, 0.05f, 0.065f));
            float ts = easeInOutCubic(seg(p, 0.0575f, 0.065f));
            m = lerpMapSwordLate(lowerSwordPose2(), lowerSwordPose25(), t, ts);
            wind = 0.25f * t;
        } else if (p < 0.08f) {
            float t = easeInOutCubic(seg(p, 0.065f, 0.08f));
            m = lerpMap(lowerSwordPose25(), lowerSwordPose3(), t);
            wind = 0.25f * t;
        } else if (p < 0.09f) {
            // Deep launch crouch with the blade trailing low behind.
            float t = easeInOutCubic(seg(p, 0.08f, 0.09f));
            m = lerpMap(lowerSwordPose3(), crouch, t);
            wind = 0.25f;
        } else if (p < 0.24f) {
            // Parabolic leap to the 6.8m apex, blade lifted overhead mid-flight.
            float t = seg(p, 0.09f, 0.24f);
            m = lerpMap(crouch, aerial, easeInOutCubic(t));
            rootY = 6.8f * (float) Math.sin(t * Math.PI * 0.5);
            wind = 0.9f;
        } else if (p < land) {
            // Meteoric dive: the blade flips into the slam pose early (easeOut) while the
            // root height follows IN_QUINT, so the tip only reaches the ground at touchdown.
            float tPose = easeOutCubic(seg(p, 0.24f, land));
            float tRoot = easeInQuint(seg(p, 0.24f, land));
            m = lerpMap(aerial, slam, tPose);
            rootY = 6.8f * (1.0f - tRoot);
            slash = true;
            wind = 1.4f;
        } else if (p < 0.605f) {
            // Crater impact hold through the 37t outer-ring shockwave.
            m = lerpMap(slam, slam, 0.0f);
            wind = 0.6f;
        } else {
            float t = easeOutCubic(seg(p, 0.605f, 1.0f));
            m = lerpMap(slam, stance, t);
            wind = 0.25f * (1.0f - t);
        }

        m.put(BoneId.ROOT, BonePose.ofDeg(0, rootY, 0, 0, 0, 0));
        return new MotionSample(
                BossRenderSnapshot.MOTION_SKY_METEOR_SLAM,
                p, m, slash, false, impact, wind, 1.0f, slash || impact ? 1.0f : 0.75f);
    }

    private static MotionSample evalMoltenJudgment(float p) {
        // Server ticks (clip 96t): hit1 impact 22t, hit2 impact 32t, hit3+fissure impact 58t,
        // delayed fissure eruption 76t, stagger window from 78t.
        final float hit1 = 22.0f / 96.0f;
        final float hit2 = 32.0f / 96.0f;
        final float hit3 = 58.0f / 96.0f;
        final float erupt = 76.0f / 96.0f;
        final float staggerAt = 78.0f / 96.0f;
        var stance = STANCE;
        var wind1 = WINDUP;
        var end1 = END;
        var end2 = SECOND;
        var unwind = UNWIND;
        var wind3 = MOLTEN_WINDUP;
        var end3 = MOLTEN_END;
        var stagger = STAGGER;
        EnumMap<BoneId, BonePose> m;
        boolean slash = false;
        boolean impact = false;
        float wind;
        float emissive = 0.65f;

        if (p < 0.13f) {
            // Slow delayed first windup.
            m = lerpMap(stance, wind1, easeOutCubic(seg(p, 0.0f, 0.13f)));
            wind = 0.2f;
        } else if (p < hit1) {
            // Hit 1: slow cleave completing exactly at the 22t cone impact.
            float t = easeInQuint(seg(p, 0.13f, hit1));
            m = outwardCleave(t);
            slash = true;
            wind = 0.95f;
            emissive = 1.0f;
        } else if (p < 0.26f) {
            m = lerpMap(end1, end1, 0.0f);
            wind = 0.25f;
        } else if (p < 0.285f) {
            // Hit 2 reverse stage 1: rigid torso unwind (blade rides the body).
            float t = easeInOutCubic(seg(p, 0.26f, 0.285f));
            m = lerpMap(end1, unwind, t);
            slash = true;
            wind = 0.8f;
            emissive = 1.0f;
        } else if (p < hit2) {
            // …stage 2 (shared with the delayed cleave's reverse): one direct
            // UNWIND -> SECOND arc completing exactly at the 32t impact, with no
            // front-guard detour and its over-head tip spikes / zig-zag reversals.
            float s = seg(p, 0.285f, hit2);
            float t = 0.20f * s + 0.80f * s * s * s;
            m = reverseDirect(t);
            slash = true;
            wind = 1.0f;
            emissive = 1.0f;
        } else if (p < 0.38f) {
            m = lerpMap(end2, end2, 0.0f);
            wind = 0.2f;
        } else if (p < 0.52f) {
            // Hit 3: super-delayed overhead raise, emissive building the whole way.
            float t = seg(p, 0.38f, 0.52f);
            m = lerpMap(end2, wind3, easeOutCubic(t));
            wind = 0.25f;
            emissive = 0.65f + 0.35f * t;
        } else if (p < hit3) {
            // Vertical molten fissure slam completing exactly at the 58t impact.
            float t = easeInQuint(seg(p, 0.52f, hit3));
            m = lerpMap(wind3, end3, t);
            slash = true;
            wind = 1.35f;
            emissive = 1.0f;
        } else if (p < 0.76f) {
            // Slam follow-through held while the fissure burns ahead.
            m = lerpMap(end3, end3, 0.0f);
            wind = 0.2f;
        } else if (p < staggerAt) {
            // Settling into the slump as the delayed fissure eruption fires at 76t.
            float settle = easeInOutCubic(seg(p, 0.76f, staggerAt));
            m = lerpMap(end3, stagger, settle);
            rotAdd(m, BoneId.GREATSWORD, -8 * settle * (1 - settle), 0, 0);
            wind = 0.12f;
        } else {
            // 78t..96t clear stagger/punish window: slumped, barely recovering.
            m = lerpMap(stagger, stagger, 0.0f);
            wind = 0.08f;
        }
        impact =
                (p >= hit1 && p < hit1 + 0.036f)
                        || (p >= hit2 && p < hit2 + 0.037f)
                        || (p >= hit3 && p < 0.65f)
                        || (p >= erupt && p < 0.82f);

        return new MotionSample(
                BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT,
                p, m, slash, false, impact, wind, 1.0f, slash || impact ? 1.0f : emissive);
    }

    private static MotionSample evalDefeat(float p, boolean p2) {
        EnumMap<BoneId, BonePose> stance = stance();
        EnumMap<BoneId, BonePose> defeat = defeatPose();
        float kneel = easeOutCubic(seg(p, 0.0f, 0.55f));
        float slump = easeInOutCubic(seg(p, 0.55f, 1.0f));

        EnumMap<BoneId, BonePose> m = lerpMap(stance, defeat, kneel);
        // Final collapse depth on top of the kneel.
        BonePose pelvis = m.get(BoneId.PELVIS);
        m.put(BoneId.PELVIS, new BonePose(pelvis.tx(), pelvis.ty() - 0.12f * slump, pelvis.tz(), pelvis.rxRad(), pelvis.ryRad(), pelvis.rzRad()));
        rotAdd(m, BoneId.SPINE_UPPER, 8.0f * slump, 0, 0);
        rotAdd(m, BoneId.HEAD, 12.0f * slump, 0, 0);

        float emberFade = (p2 ? 0.8f : 0.35f) * (1.0f - slump);
        return new MotionSample(
                BossRenderSnapshot.MOTION_DEFEAT, p, m, false, false, false, 0.05f, p2 ? (1.0f - slump) : 0.0f, emberFade);
    }

    private static MotionSample evalStaggerKneel(float p, boolean p2) {
        EnumMap<BoneId, BonePose> stance = stance();
        EnumMap<BoneId, BonePose> kneel = feintPose();
        EnumMap<BoneId, BonePose> m;
        if (p < 0.18f) {
            m = lerpMap(stance, kneel, easeOutCubic(seg(p, 0.0f, 0.18f)));
        } else if (p < 0.82f) {
            float breath = (float) Math.sin(seg(p, 0.18f, 0.82f) * Math.PI * 4.0);
            m = lerpMap(kneel, kneel, 0.0f);
            rotAdd(m, BoneId.SPINE_UPPER, 3.0f + breath * 1.5f, 0, 0);
            rotAdd(m, BoneId.HEAD, 6.0f + breath * 1.2f, 0, 0);
        } else {
            m = lerpMap(kneel, stance, easeInOutCubic(seg(p, 0.82f, 1.0f)));
        }
        return new MotionSample(
                BossRenderSnapshot.MOTION_STAGGER_KNEEL, p, m, false, false, false, 0.08f, p2 ? 1.0f : 0.0f, p2 ? 0.45f : 0.2f);
    }

    // --- B-209 V3.41 new moves ---
    // Each evaluator reuses only keyframe poses and inter-key segments already
    // FK-verified by the existing clips (molten overhead raise/slam, cleave
    // windup/outward/reverse swings, feint coil/spin), retimed to the new server
    // impact ticks, so the all-clip ground/head-clearance sweep keeps holding.

    private static MotionSample evalVerticalCleave(float p, boolean p2) {
        // Server ticks (clip 56t): tracking lock at 14t, straight-line impact at 21t.
        // Slow overhead charge -> explosive vertical swing-down completing exactly
        // at the 21t impact -> hitstop hold -> recovery to the carry stance.
        final float impact = 21.0f / 56.0f;
        var stance = STANCE;
        var windup = MOLTEN_WINDUP;
        var end = MOLTEN_END;
        EnumMap<BoneId, BonePose> m;
        boolean slash = false;
        float wind;
        float emissive = p2 ? 0.7f : 0.3f;

        if (p < 0.22f) {
            m = lerpMap(stance, windup, easeOutCubic(seg(p, 0.0f, 0.22f)));
            wind = 0.25f * seg(p, 0.0f, 0.22f);
        } else if (p < 0.30f) {
            // Tense delay hold: micro-tremor while emissive climbs toward the snap.
            float t = seg(p, 0.22f, 0.30f);
            float tremor = (float) Math.sin(t * Math.PI * 10.0) * 1.4f;
            m = lerpMap(windup, windup, 0.0f);
            rotAdd(m, BoneId.SPINE_UPPER, 0, tremor, 0);
            rotAdd(m, BoneId.GREATSWORD, tremor * 0.7f, 0, tremor * 0.5f);
            wind = 0.15f;
            emissive = 0.3f + 0.6f * t;
        } else if (p < impact) {
            // Vertical swing-down (molten overhead -> slam end), heavy at once and
            // accelerating into the 21t line impact (same blend as the cleave).
            float s = seg(p, 0.30f, impact);
            float t = 0.20f * s + 0.80f * s * s * s;
            m = lerpMap(windup, end, t);
            slash = true;
            wind = 1.0f;
            emissive = 1.0f;
        } else if (p < 0.44f) {
            // Hitstop hold at the slam end (blade planted on the locked line).
            m = lerpMap(end, end, 0.0f);
            wind = 0.45f;
            emissive = 0.85f;
        } else if (p < 0.85f) {
            float t = easeInOutCubic(seg(p, 0.44f, 0.85f));
            m = lerpMap(end, stance, t);
            wind = 0.3f * (1.0f - t);
            emissive = 0.85f - 0.35f * t;
        } else {
            float t = seg(p, 0.85f, 1.0f);
            m = lerpMap(stance, stance, 0.0f);
            wind = 0.05f;
            emissive = (p2 ? 0.7f : 0.3f) + 0.15f * (1.0f - t);
        }
        boolean impactFrame = p >= impact && p < 0.44f;

        return new MotionSample(
                BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE,
                p, m, slash, false, impactFrame, wind,
                p2 ? easeOutCubic(seg(p, impact, 0.70f)) : 0.0f, emissive);
    }

    private static MotionSample evalStompThrust(float p, boolean p2) {
        // Server ticks (clip 60t): footprint stomp circle at 16t, forward thrust
        // line impact at 34t (re-lock at 27t). Foot lift -> rapid stomp down ->
        // pull-back coil -> explosive thrust -> cleave-style recovery chain.
        final float stomp = 16.0f / 60.0f;
        final float thrust = 34.0f / 60.0f;
        EnumMap<BoneId, BonePose> stance = stance();
        EnumMap<BoneId, BonePose> lift = stompLiftPose();
        var windup = WINDUP;
        var end = END;
        var unwind = UNWIND;
        var second = SECOND;
        var secondUnwind = SECOND_UNWIND;
        var guard = GUARD;
        EnumMap<BoneId, BonePose> m;
        boolean slash = false;
        float wind;
        float emissive = p2 ? 0.7f : 0.3f;

        if (p < 0.20f) {
            float t = easeOutCubic(seg(p, 0.0f, 0.20f));
            m = lerpMap(stance, lift, t);
            wind = 0.3f * t;
        } else if (p < stomp) {
            // Rapid stomp down, foot meeting the earth exactly at the 16t circle.
            float t = easeInQuad(seg(p, 0.20f, stomp));
            m = lerpMap(lift, stance, t);
            wind = 0.8f;
            emissive = 0.45f + 0.35f * t;
        } else if (p < 0.34f) {
            // Settle through the stomp shockwave while the boss re-tracks.
            m = lerpMap(stance, stance, 0.0f);
            wind = 0.3f;
            emissive = 0.85f;
        } else if (p < 0.46f) {
            // Pull back into the cleave windup coil for the thrust (lock at 27t).
            float t = seg(p, 0.34f, 0.46f);
            m = lerpMap(stance, windup, easeOutCubic(t));
            wind = 0.3f;
            emissive = (p2 ? 0.65f : 0.45f) + 0.35f * t;
        } else if (p < thrust) {
            // Explosive forward thrust completing exactly at the 34t line impact.
            float s = seg(p, 0.46f, thrust);
            float t = 0.20f * s + 0.80f * s * s * s;
            m = outwardCleave(t);
            slash = true;
            wind = 1.05f;
            emissive = 1.0f;
        } else if (p < 0.62f) {
            m = lerpMap(end, end, 0.0f);
            wind = 0.45f;
            emissive = 0.85f;
        } else if (p < 0.68f) {
            float t = easeInOutCubic(seg(p, 0.62f, 0.68f));
            m = lerpMap(end, unwind, t);
            wind = 0.35f * (1.0f - t);
            emissive = 0.85f - 0.10f * t;
        } else if (p < 0.78f) {
            float t = seg(p, 0.68f, 0.78f);
            m = reverseDirect(t);
            wind = 0.25f * (1.0f - t);
            emissive = 0.75f - 0.10f * t;
        } else if (p < 0.86f) {
            float t = easeInOutCubic(seg(p, 0.78f, 0.86f));
            m = lerpMap(second, secondUnwind, t);
            wind = 0.2f * (1.0f - t);
            emissive = 0.65f - 0.05f * t;
        } else if (p < 0.93f) {
            float t = easeInOutCubic(seg(p, 0.86f, 0.93f));
            m = lerpMap(secondUnwind, guard, t);
            wind = 0.15f * (1.0f - t);
            emissive = (p2 ? 0.65f : 0.45f);
        } else {
            float t = easeOutCubic(seg(p, 0.93f, 1.0f));
            m = lerpMap(guard, stance, t);
            wind = 0.1f * (1.0f - t);
            emissive = (p2 ? 0.65f : 0.45f) - 0.1f * t;
        }
        boolean impactFrame = (p >= stomp && p < 0.31f) || (p >= thrust && p < 0.62f);

        return new MotionSample(
                BossRenderSnapshot.MOTION_STOMP_THRUST,
                p, m, slash, false, impactFrame, wind,
                p2 ? easeOutCubic(seg(p, thrust, 0.85f)) : 0.0f, emissive);
    }

    private static MotionSample evalInfernoWhirlwind(float p, boolean p2) {
        // Server ticks (clip 74t): first circle impact at 22t, 3.5m advancing
        // spin through 34t, second circle impact at 40t. Two full root-yaw spins
        // reuse the feint coil->spinEnd pair (second spin is the same locals with
        // the root offset by +360deg), with a fold/re-coil between the circles.
        final float spin1 = 22.0f / 74.0f;
        final float spin2 = 40.0f / 74.0f;
        EnumMap<BoneId, BonePose> stance = stance();
        EnumMap<BoneId, BonePose> coil = coilPose();
        EnumMap<BoneId, BonePose> spinEnd = spinEndPose();
        EnumMap<BoneId, BonePose> spinEnd2 = new EnumMap<>(spinEnd);
        spinEnd2.put(BoneId.ROOT, BonePose.rotDeg(0, 650, 0));
        EnumMap<BoneId, BonePose> coilAtSpinEnd = coilPose();
        coilAtSpinEnd.put(BoneId.ROOT, BonePose.rotDeg(0, 290, 0));
        EnumMap<BoneId, BonePose> coilAtSecondSpinEnd = coilPose();
        coilAtSecondSpinEnd.put(BoneId.ROOT, BonePose.rotDeg(0, 650, 0));
        EnumMap<BoneId, BonePose> stanceAfterSpins = stance();
        stanceAfterSpins.put(BoneId.ROOT, BonePose.rotDeg(0, 720, 0));
        EnumMap<BoneId, BonePose> m;
        boolean slash = false;
        float wind;
        float emissive = p2 ? 0.65f : 0.45f;

        if (p < 0.22f) {
            // Drawn coil: twist -70deg on the root, blade cocked behind the shoulder.
            float t = easeOutCubic(seg(p, 0.0f, 0.22f));
            m = lerpMap(stance, coil, t);
            wind = 0.3f * t;
            emissive = (p2 ? 0.65f : 0.45f) + 0.10f * t;
        } else if (p < spin1) {
            // Explosive first spin completing exactly at the 22t circle impact.
            float t = easeInQuint(seg(p, 0.22f, spin1));
            m = lerpMap(coil, spinEnd, t);
            slash = true;
            wind = 1.15f;
            emissive = 1.0f;
        } else if (p < 0.34f) {
            m = lerpMap(spinEnd, spinEnd, 0.0f);
            wind = 0.5f;
            emissive = 1.0f;
        } else if (p < 0.40f) {
            // Fold the extended blade back to the coil (at the spin-end root yaw)
            // while the server advances the boss toward the nearest player.
            float t = easeInOutCubic(seg(p, 0.34f, 0.40f));
            m = lerpMap(spinEnd, coilAtSpinEnd, t);
            wind = 0.5f * (1.0f - t);
            emissive = 0.9f - 0.05f * t;
        } else if (p < spin2) {
            // Explosive second spin (root 290deg -> 650deg) landing at 40t.
            float t = easeInQuint(seg(p, 0.40f, spin2));
            m = lerpMap(coilAtSpinEnd, spinEnd2, t);
            slash = true;
            wind = 1.2f;
            emissive = 1.0f;
        } else if (p < 0.59f) {
            m = lerpMap(spinEnd2, spinEnd2, 0.0f);
            wind = 0.5f;
            emissive = 1.0f;
        } else if (p < 0.78f) {
            // Residual fold back to the coil at the second spin-end root yaw…
            float t = easeInOutCubic(seg(p, 0.59f, 0.78f));
            m = lerpMap(spinEnd2, coilAtSecondSpinEnd, t);
            wind = 0.3f * (1.0f - t);
            emissive = 0.9f - 0.35f * t;
        } else {
            // …then unwind the root 650deg -> 720deg into the carry stance.
            float t = easeInOutCubic(seg(p, 0.78f, 1.0f));
            m = lerpMap(coilAtSecondSpinEnd, stanceAfterSpins, t);
            wind = 0.2f * (1.0f - t);
            emissive = (p2 ? 0.55f : 0.35f) + 0.10f * (1.0f - t);
        }
        boolean impactFrame = (p >= spin1 && p < 0.34f) || (p >= spin2 && p < 0.59f);

        return new MotionSample(
                BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND,
                p, m, slash, false, impactFrame, wind,
                p2 ? easeOutCubic(seg(p, spin1, 0.65f)) : 0.0f, emissive);
    }

    private static MotionSample evalCrossRend(float p, boolean p2) {
        // Server ticks (clip 78t): fan impacts at 20t/30t, crossing-line blast
        // at 52t after a 22t warning. Twin cleave fans (outward + reverseDirect,
        // with the rigid unwind between) -> overhead explosion charge -> vertical
        // blast sweep completing exactly at 52t -> slump and recovery.
        final float fan1 = 20.0f / 78.0f;
        final float fan2 = 30.0f / 78.0f;
        final float blast = 52.0f / 78.0f;
        var stance = STANCE;
        var windup = WINDUP;
        var end = END;
        var unwind = UNWIND;
        var second = SECOND;
        var blastWindup = MOLTEN_WINDUP;
        var blastEnd = MOLTEN_END;
        var stagger = STAGGER;
        EnumMap<BoneId, BonePose> m;
        boolean slash = false;
        float wind;
        float emissive = p2 ? 0.65f : 0.45f;

        if (p < 0.16f) {
            float t = seg(p, 0.0f, 0.16f);
            m = lerpMap(stance, windup, easeOutCubic(t));
            wind = 0.25f * t;
        } else if (p < 0.20f) {
            float t = seg(p, 0.16f, 0.20f);
            float tremor = (float) Math.sin(t * Math.PI * 10.0) * 1.4f;
            m = lerpMap(windup, windup, 0.0f);
            rotAdd(m, BoneId.SPINE_UPPER, 0, tremor, 0);
            rotAdd(m, BoneId.GREATSWORD, tremor * 0.7f, 0, tremor * 0.5f);
            wind = 0.15f;
            emissive = 0.3f + 0.5f * t;
        } else if (p < fan1) {
            float s = seg(p, 0.20f, fan1);
            float t = 0.20f * s + 0.80f * s * s * s;
            m = outwardCleave(t);
            slash = true;
            wind = 1.0f;
            emissive = 1.0f;
        } else if (p < 0.30f) {
            m = lerpMap(end, end, 0.0f);
            wind = 0.45f;
            emissive = 0.85f;
        } else if (p < 0.33f) {
            float t = easeInOutCubic(seg(p, 0.30f, 0.33f));
            m = lerpMap(end, unwind, t);
            slash = true;
            wind = 0.8f;
            emissive = 1.0f;
        } else if (p < fan2) {
            float s = seg(p, 0.33f, fan2);
            float t = 0.20f * s + 0.80f * s * s * s;
            m = reverseDirect(t);
            slash = true;
            wind = 0.95f;
            emissive = 1.0f;
        } else if (p < 0.44f) {
            m = lerpMap(second, second, 0.0f);
            wind = 0.4f;
            emissive = 0.85f;
        } else if (p < 0.60f) {
            // Explosion charge: raise overhead (molten hit-3 windup) while the
            // crossing lines are telegraphed, emissive building the whole way.
            float t = seg(p, 0.44f, 0.60f);
            m = lerpMap(second, blastWindup, easeOutCubic(t));
            wind = 0.25f;
            emissive = (p2 ? 0.60f : 0.40f) + 0.35f * t;
        } else if (p < blast) {
            float t = easeInQuint(seg(p, 0.60f, blast));
            m = lerpMap(blastWindup, blastEnd, t);
            slash = true;
            wind = 1.35f;
            emissive = 1.0f;
        } else if (p < 0.72f) {
            m = lerpMap(blastEnd, blastEnd, 0.0f);
            wind = 0.4f;
            emissive = 0.85f;
        } else if (p < 0.80f) {
            float t = easeInOutCubic(seg(p, 0.72f, 0.80f));
            m = lerpMap(blastEnd, stagger, t);
            wind = 0.15f;
            emissive = 0.85f - 0.25f * t;
        } else if (p < 0.90f) {
            float t = easeInOutCubic(seg(p, 0.80f, 0.90f));
            m = lerpMap(stagger, blastEnd, t);
            wind = 0.10f;
            emissive = (p2 ? 0.6f : 0.4f);
        } else {
            float t = easeInOutCubic(seg(p, 0.90f, 1.0f));
            m = lerpMap(blastEnd, stance, t);
            wind = 0.08f * (1.0f - t);
            emissive = (p2 ? 0.6f : 0.4f) - 0.1f * t;
        }
        boolean impactFrame =
                (p >= fan1 && p < 0.30f) || (p >= fan2 && p < 0.44f) || (p >= blast && p < 0.72f);

        return new MotionSample(
                BossRenderSnapshot.MOTION_CROSS_REND,
                p, m, slash, false, impactFrame, wind,
                p2 ? easeOutCubic(seg(p, blast, 0.90f)) : 0.0f, emissive);
    }
}
