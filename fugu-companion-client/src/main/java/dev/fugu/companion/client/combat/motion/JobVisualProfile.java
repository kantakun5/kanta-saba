package dev.fugu.companion.client.combat.motion;

import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.motion.MotionTimeline.HitboxEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.CameraSample;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ParticleSprite;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java 6-job visual identity table: canonical job normalization, subtle weapon presence,
 * virtual off-hand visibility rules, locomotion-blended combat idle/run stances, floating off-hand
 * spring inertia, draw/unsheathe transitions, subtle ambient job auras, and 1st-person job poses.
 */
public final class JobVisualProfile {
    public static final List<String> CANONICAL_JOBS =
            List.of("warrior", "assassin", "hunter", "mage", "priest", "necromancer");

    public static final float DRAW_TRANSITION_SEC = 0.45f;
    public static final float DRAW_BURST_SEC = 0.35f;
    public static final float MAX_OFFHAND_LAG_METERS = 0.35f;
    public static final float MAX_OFFHAND_YAW_LAG_DEG = 28.0f;
    public static final float OFFHAND_TELEPORT_RESET_METERS = 6.0f;

    public enum OffhandKind {
        NONE,
        TWIN_BLADE,
        ARCANE_GRIMOIRE,
        HOLY_RELIC,
        SOUL_LANTERN,
        QUIVER_ARROW,
        GUARD_BUCKLER
    }

    /** Subtle job-distinct scale and grip angle applied to held weapons during combat visuals. */
    public record WeaponPresence(
            float scaleX, float scaleY, float scaleZ, float rxDeg, float ryDeg, float rzDeg) {
        public static final WeaponPresence IDENTITY =
                new WeaponPresence(1.0f, 1.0f, 1.0f, 0.0f, 0.0f, 0.0f);

        public WeaponPresence {
            scaleX = cleanScale(scaleX);
            scaleY = cleanScale(scaleY);
            scaleZ = cleanScale(scaleZ);
            rxDeg = cleanFinite(rxDeg);
            ryDeg = cleanFinite(ryDeg);
            rzDeg = cleanFinite(rzDeg);
        }
    }

    /**
     * Bounded critically-damped spring inertia state for floating caster off-hand items,
     * storing actor-local lag offsets and yaw lag.
     */
    public record OffhandSpringState(
            float lagX,
            float lagY,
            float lagZ,
            float velX,
            float velY,
            float velZ,
            float lastWorldX,
            float lastWorldY,
            float lastWorldZ,
            float lastYawDeg,
            float yawLagDeg,
            boolean initialized) {
        public static final OffhandSpringState INITIAL =
                new OffhandSpringState(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, false);

        public OffhandSpringState {
            lagX = cleanFinite(lagX);
            lagY = cleanFinite(lagY);
            lagZ = cleanFinite(lagZ);
            velX = cleanFinite(velX);
            velY = cleanFinite(velY);
            velZ = cleanFinite(velZ);
            lastWorldX = cleanFinite(lastWorldX);
            lastWorldY = cleanFinite(lastWorldY);
            lastWorldZ = cleanFinite(lastWorldZ);
            lastYawDeg = cleanFinite(lastYawDeg);
            yawLagDeg = cleanFinite(yawLagDeg);
        }

        /** Advances the critically-damped spring by {@code dtSec} toward the new actor transform. */
        public OffhandSpringState step(
                float worldX,
                float worldY,
                float worldZ,
                float bodyYawDeg,
                float dtSec,
                boolean reduceMotion) {
            return stepOffhandSpring(this, worldX, worldY, worldZ, bodyYawDeg, dtSec, reduceMotion);
        }
    }

    /** Conservative crosshair-safe 1st-person resting weapon pose, swing sharpness, and off-hand peek. */
    public record FirstPersonJobPose(
            float mainTx,
            float mainTy,
            float mainTz,
            float mainRxDeg,
            float mainRyDeg,
            float mainRzDeg,
            float swingSharpness,
            float offPeekTx,
            float offPeekTy,
            float offPeekTz,
            float offPeekRxDeg,
            float offPeekRyDeg,
            float offPeekRzDeg,
            float offPeekScale) {
        public static final FirstPersonJobPose IDENTITY =
                new FirstPersonJobPose(0f, 0f, 0f, 0f, 0f, 0f, 1.0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f);

        public FirstPersonJobPose {
            mainTx = clamp(cleanFinite(mainTx), -0.12f, 0.12f);
            mainTy = clamp(cleanFinite(mainTy), -0.10f, 0.10f);
            mainTz = clamp(cleanFinite(mainTz), -0.16f, 0.16f);
            mainRxDeg = cleanFinite(mainRxDeg);
            mainRyDeg = cleanFinite(mainRyDeg);
            mainRzDeg = cleanFinite(mainRzDeg);
            swingSharpness = clamp(Float.isFinite(swingSharpness) ? swingSharpness : 1.0f, 0.95f, 1.25f);
            offPeekTx = cleanFinite(offPeekTx);
            offPeekTy = cleanFinite(offPeekTy);
            offPeekTz = cleanFinite(offPeekTz);
            offPeekRxDeg = cleanFinite(offPeekRxDeg);
            offPeekRyDeg = cleanFinite(offPeekRyDeg);
            offPeekRzDeg = cleanFinite(offPeekRzDeg);
            offPeekScale = clamp(cleanFinite(offPeekScale), 0.0f, 0.65f);
        }
    }

    /** Bounded 1st-person locomotion bob, strafe roll, landing dip, and hitstop bite delta. */
    public record FirstPersonFeelDelta(
            float tx, float ty, float tz, float rxDeg, float ryDeg, float rzDeg) {
        public static final FirstPersonFeelDelta ZERO =
                new FirstPersonFeelDelta(0f, 0f, 0f, 0f, 0f, 0f);

        public FirstPersonFeelDelta {
            tx = clamp(cleanFinite(tx), -0.05f, 0.05f);
            ty = clamp(cleanFinite(ty), -0.08f, 0.05f);
            tz = clamp(cleanFinite(tz), -0.05f, 0.05f);
            rxDeg = clamp(cleanFinite(rxDeg), -8.0f, 8.0f);
            ryDeg = clamp(cleanFinite(ryDeg), -4.0f, 4.0f);
            rzDeg = clamp(cleanFinite(rzDeg), -2.2f, 2.2f);
        }
    }

    private record JobSpec(
            OffhandKind offhandKind,
            boolean showOffhandInIdle,
            boolean showOffhandWhenLeftBoneActive,
            WeaponPresence mainPresence,
            WeaponPresence offPresence) {}

    private static final Map<String, JobSpec> SPECS = buildSpecs();

    private JobVisualProfile() {}

    private static Map<String, JobSpec> buildSpecs() {
        Map<String, JobSpec> map = new LinkedHashMap<>();
        map.put(
                "warrior",
                new JobSpec(
                        OffhandKind.GUARD_BUCKLER,
                        false,
                        true,
                        new WeaponPresence(1.12f, 1.15f, 1.08f, -14.0f, 6.0f, -8.0f),
                        new WeaponPresence(0.78f, 0.78f, 0.78f, 0.0f, 0.0f, 0.0f)));
        map.put(
                "assassin",
                new JobSpec(
                        OffhandKind.TWIN_BLADE,
                        true,
                        true,
                        new WeaponPresence(0.94f, 0.96f, 0.94f, 12.0f, -10.0f, 8.0f),
                        new WeaponPresence(0.86f, 0.88f, 0.86f, 16.0f, 10.0f, -10.0f)));
        map.put(
                "hunter",
                new JobSpec(
                        OffhandKind.QUIVER_ARROW,
                        true,
                        true,
                        new WeaponPresence(1.00f, 1.00f, 1.00f, -4.0f, -6.0f, 0.0f),
                        new WeaponPresence(0.85f, 0.85f, 0.85f, 0.0f, 0.0f, 0.0f)));
        map.put(
                "mage",
                new JobSpec(
                        OffhandKind.ARCANE_GRIMOIRE,
                        true,
                        true,
                        new WeaponPresence(1.02f, 1.16f, 1.02f, -18.0f, 8.0f, -4.0f),
                        new WeaponPresence(1.15f, 1.15f, 1.15f, 0.0f, 0.0f, 0.0f)));
        map.put(
                "priest",
                new JobSpec(
                        OffhandKind.HOLY_RELIC,
                        true,
                        true,
                        new WeaponPresence(1.05f, 1.10f, 1.05f, -16.0f, 4.0f, -6.0f),
                        new WeaponPresence(1.12f, 1.12f, 1.12f, 0.0f, 0.0f, 0.0f)));
        map.put(
                "necromancer",
                new JobSpec(
                        OffhandKind.SOUL_LANTERN,
                        true,
                        true,
                        new WeaponPresence(1.08f, 1.18f, 1.06f, 10.0f, -12.0f, -10.0f),
                        new WeaponPresence(1.15f, 1.15f, 1.15f, 0.0f, 0.0f, 0.0f)));
        return Map.copyOf(map);
    }

    /**
     * Resolves canonical job ID from either a job string ({@code "warrior"}, {@code "WARRIOR"})
     * or clip ID prefix ({@code "assassin_flurry"} -> {@code "assassin"}), or {@code ""} if unknown.
     */
    public static String normalizeJobId(String rawJobOrClipId) {
        if (rawJobOrClipId == null) {
            return "";
        }
        String s = rawJobOrClipId.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) {
            return "";
        }
        if (SPECS.containsKey(s)) {
            return s;
        }
        for (String job : CANONICAL_JOBS) {
            if (s.startsWith(job + "_") || s.startsWith(job + "-") || s.startsWith(job + ":")) {
                return job;
            }
        }
        return "";
    }

    public static OffhandKind offhandKind(String jobId) {
        JobSpec spec = SPECS.get(normalizeJobId(jobId));
        return spec == null ? OffhandKind.NONE : spec.offhandKind();
    }

    public static WeaponPresence mainHandPresence(String jobId) {
        JobSpec spec = SPECS.get(normalizeJobId(jobId));
        return spec == null ? WeaponPresence.IDENTITY : spec.mainPresence();
    }

    public static WeaponPresence offHandPresence(String jobId) {
        JobSpec spec = SPECS.get(normalizeJobId(jobId));
        return spec == null ? WeaponPresence.IDENTITY : spec.offPresence();
    }

    /**
     * Returns whether a job's virtual off-hand item should appear when the real off-hand is empty.
     * Warrior displays its buckler only when {@code leftWeapon} is active; the other 5 jobs
     * display their signature off-hand in both combat idle and active combat clips.
     */
    public static boolean shouldShowVirtualOffhand(
            String jobId, boolean hasActiveLeftWeaponBone, boolean inCombatIdle) {
        String norm = normalizeJobId(jobId);
        JobSpec spec = SPECS.get(norm);
        if (spec == null) {
            return false;
        }
        if ("warrior".equals(norm)) {
            return spec.showOffhandWhenLeftBoneActive() && hasActiveLeftWeaponBone;
        }
        if (inCombatIdle) {
            return spec.showOffhandInIdle();
        }
        return spec.showOffhandInIdle() || (spec.showOffhandWhenLeftBoneActive() && hasActiveLeftWeaponBone);
    }

    /** Standing stance weight in {@code [0, 1]} fading smoothly to 0 as {@code walkSpeed} rises. */
    public static float standFactor(float walkSpeed) {
        float safeWalk = Float.isFinite(walkSpeed) ? Math.max(0.0f, walkSpeed) : 0.0f;
        return clamp01(1.0f - safeWalk * 2.5f);
    }

    /** Smooth ease-out blend weight {@code 0 -> 1} over {@value #DRAW_TRANSITION_SEC}s on LIFE -> COMBAT draw. */
    public static float drawBlend(float elapsedSec) {
        if (!Float.isFinite(elapsedSec) || elapsedSec <= 0.0f) {
            return 0.0f;
        }
        if (elapsedSec >= DRAW_TRANSITION_SEC) {
            return 1.0f;
        }
        float u = elapsedSec / DRAW_TRANSITION_SEC;
        float inv = 1.0f - u;
        return 1.0f - inv * inv * inv;
    }

    /**
     * Evaluates a readable, locomotion-aware combat idle / running stance for any of the 6 canonical jobs.
     * Returns {@code null} when {@code jobId} is unknown or {@code sneaking == true}.
     *
     * <p>When {@code walkSpeed > 0.05f}, upper-body bones smoothly interpolate into 6 distinct
     * job-specific combat running stances while legs remain vanilla-driven via {@link #standFactor}.
     */
    public static EvaluatedFrame evaluateCombatIdleStance(
            String jobId, float timeSec, float walkSpeed, boolean sneaking, boolean reduceMotion) {
        String norm = normalizeJobId(jobId);
        if (norm.isEmpty() || sneaking) {
            return null;
        }
        float safeTime = Float.isFinite(timeSec) ? timeSec : 0.0f;
        float breath = reduceMotion ? 0.0f : (float) Math.sin(safeTime * 2.2);
        float runSway = reduceMotion ? 0.0f : (float) Math.sin(safeTime * 9.0);
        float stand = standFactor(walkSpeed);
        float runBlend = 1.0f - stand;

        Map<String, BonePose> bones = new LinkedHashMap<>();
        switch (norm) {
            case "warrior" -> {
                putPos(bones, "root", 0.0f, -0.05f * stand, 0.0f);
                float bx = lerp(4.0f + 1.2f * breath, 12.0f + 1.5f * runSway, runBlend);
                float by = lerp(-14.0f, -18.0f, runBlend);
                float bz = lerp(0.0f, 2.5f * runSway, runBlend);
                putRot(bones, "body", bx, by, bz);
                putHeadCounterBlend(bones, -3.0f - 1.0f * breath, 12.0f, 0.0f, bx, by, bz, runBlend);
                putBlendRot(bones, "rightArm", -26.0f + 2.0f * breath, -10.0f, -14.0f, -52.0f + 4.0f * runSway, -16.0f, -22.0f, runBlend);
                putBlendRot(bones, "rightForearm", -36.0f, 8.0f, 10.0f, -64.0f, 12.0f, 16.0f, runBlend);
                putBlendRot(bones, "leftArm", -18.0f - 1.5f * breath, 12.0f, 16.0f, -28.0f - 5.0f * runSway, 22.0f, 18.0f, runBlend);
                putBlendRot(bones, "leftForearm", -28.0f, -10.0f, -8.0f, -44.0f, -12.0f, -10.0f, runBlend);
                putBlendRot(bones, "weapon", 0.0f, 0.0f, 0.0f, -24.0f, 6.0f, -12.0f, runBlend);
                putRot(bones, "rightLeg", -14.0f * stand, 10.0f * stand, -8.0f * stand);
                putRot(bones, "rightShin", 28.0f * stand, 0.0f, 0.0f);
                putRot(bones, "leftLeg", 10.0f * stand, -8.0f * stand, 8.0f * stand);
                putRot(bones, "leftShin", 18.0f * stand, 0.0f, 0.0f);
            }
            case "assassin" -> {
                putPos(bones, "root", 0.0f, -0.10f * stand, 0.0f);
                float bx = lerp(14.0f + 1.5f * breath, 24.0f + 1.8f * runSway, runBlend);
                float by = lerp(18.0f, 10.0f, runBlend);
                float bz = lerp(-4.0f, -2.0f + 2.0f * runSway, runBlend);
                putRot(bones, "body", bx, by, bz);
                putHeadCounterBlend(bones, -12.0f - 1.2f * breath, -16.0f, 3.0f, bx, by, bz, runBlend);
                putBlendRot(bones, "rightArm", 22.0f - 2.0f * breath, -14.0f, -18.0f, 48.0f - 4.0f * runSway, -16.0f, -24.0f, runBlend);
                putBlendRot(bones, "rightForearm", -42.0f, 12.0f, 14.0f, -16.0f, 8.0f, 10.0f, runBlend);
                putBlendRot(bones, "leftArm", -28.0f + 2.0f * breath, 18.0f, 16.0f, 44.0f + 4.0f * runSway, 16.0f, 22.0f, runBlend);
                putBlendRot(bones, "leftForearm", -48.0f, -10.0f, -12.0f, -18.0f, -8.0f, -10.0f, runBlend);
                putBlendRot(bones, "weapon", 0.0f, 0.0f, 0.0f, 22.0f, -6.0f, 8.0f, runBlend);
                putBlendRot(bones, "leftWeapon", 0.0f, 0.0f, 0.0f, 22.0f, 6.0f, -8.0f, runBlend);
                putRot(bones, "rightLeg", -28.0f * stand, 10.0f * stand, -6.0f * stand);
                putRot(bones, "rightShin", 52.0f * stand, 0.0f, 0.0f);
                putRot(bones, "leftLeg", 18.0f * stand, -8.0f * stand, 6.0f * stand);
                putRot(bones, "leftShin", 38.0f * stand, 0.0f, 0.0f);
            }
            case "hunter" -> {
                putPos(bones, "root", 0.0f, -0.03f * stand, 0.0f);
                float bx = lerp(4.0f + 1.0f * breath, 18.0f + 1.4f * runSway, runBlend);
                float by = lerp(-22.0f, -24.0f, runBlend);
                float bz = lerp(0.0f, 2.0f * runSway, runBlend);
                putRot(bones, "body", bx, by, bz);
                putHeadCounterBlend(bones, -4.0f - 0.8f * breath, 20.0f, 0.0f, bx, by, bz, runBlend);
                putBlendRot(bones, "rightArm", -42.0f + 1.5f * breath, 14.0f, -6.0f, -18.0f + 5.0f * runSway, 12.0f, -14.0f, runBlend);
                putBlendRot(bones, "rightForearm", -24.0f, 18.0f, 6.0f, -34.0f, 14.0f, 8.0f, runBlend);
                putBlendRot(bones, "leftArm", -34.0f - 1.5f * breath, -16.0f, 10.0f, -44.0f - 4.0f * runSway, -18.0f, 12.0f, runBlend);
                putBlendRot(bones, "leftForearm", -32.0f, -12.0f, -8.0f, -42.0f, -10.0f, -8.0f, runBlend);
                putBlendRot(bones, "weapon", 0.0f, 0.0f, 0.0f, 10.0f, -12.0f, 6.0f, runBlend);
                putRot(bones, "rightLeg", 12.0f * stand, 8.0f * stand, -5.0f * stand);
                putRot(bones, "rightShin", 20.0f * stand, 0.0f, 0.0f);
                putRot(bones, "leftLeg", -16.0f * stand, -10.0f * stand, 6.0f * stand);
                putRot(bones, "leftShin", 24.0f * stand, 0.0f, 0.0f);
            }
            case "mage" -> {
                putPos(bones, "root", 0.0f, 0.0f, 0.0f);
                float bx = lerp(-2.0f + 1.0f * breath, 8.0f + 1.2f * runSway, runBlend);
                float by = lerp(10.0f, 14.0f, runBlend);
                float bz = lerp(0.0f, -2.0f, runBlend);
                putRot(bones, "body", bx, by, bz);
                putHeadCounterBlend(bones, 2.0f - 0.8f * breath, -10.0f, 0.0f, bx, by, bz, runBlend);
                putBlendRot(bones, "rightArm", -32.0f + 2.0f * breath, -8.0f, -10.0f, -36.0f + 3.0f * runSway, 24.0f, -16.0f, runBlend);
                putBlendRot(bones, "rightForearm", -40.0f, 6.0f, 8.0f, -48.0f, 18.0f, 12.0f, runBlend);
                putBlendRot(bones, "leftArm", -46.0f - 2.5f * breath, 16.0f, 18.0f, -42.0f - 3.0f * runSway, 14.0f, 20.0f, runBlend);
                putBlendRot(bones, "leftForearm", -30.0f, -10.0f, -12.0f, -36.0f, -12.0f, -10.0f, runBlend);
                putBlendRot(bones, "weapon", 0.0f, 0.0f, 0.0f, -14.0f, 14.0f, 24.0f, runBlend);
                putRot(bones, "rightLeg", -4.0f * stand, 4.0f * stand, -3.0f * stand);
                putRot(bones, "rightShin", 8.0f * stand, 0.0f, 0.0f);
                putRot(bones, "leftLeg", 6.0f * stand, -4.0f * stand, 3.0f * stand);
                putRot(bones, "leftShin", 10.0f * stand, 0.0f, 0.0f);
                bones.put(
                        "leftWeapon",
                        new BonePose(
                                new Vec3f(
                                        0.76f + 0.04f * runBlend,
                                        1.48f + 0.045f * breath + 0.03f * runSway * runBlend,
                                        0.30f - 0.14f * runBlend),
                                new Vec3f(-85.0f, 32.0f + 12.0f * breath, 5.0f + 6.0f * runBlend),
                                Vec3f.ONE,
                                MotionTimeline.SPACE_ROOT));
            }
            case "priest" -> {
                putPos(bones, "root", 0.0f, 0.0f, 0.0f);
                float bx = lerp(-4.0f + 1.0f * breath, 6.0f + 1.0f * runSway, runBlend);
                float by = lerp(-6.0f, -8.0f, runBlend);
                float bz = 0.0f;
                putRot(bones, "body", bx, by, bz);
                putHeadCounterBlend(bones, 3.0f - 0.8f * breath, 6.0f, 0.0f, bx, by, bz, runBlend);
                putBlendRot(bones, "rightArm", -44.0f + 1.8f * breath, 8.0f, -12.0f, -48.0f + 3.0f * runSway, 12.0f, -14.0f, runBlend);
                putBlendRot(bones, "rightForearm", -38.0f, 4.0f, 10.0f, -44.0f, 8.0f, 12.0f, runBlend);
                putBlendRot(bones, "leftArm", -38.0f - 2.0f * breath, 20.0f, 22.0f, -32.0f - 3.0f * runSway, 18.0f, 20.0f, runBlend);
                putBlendRot(bones, "leftForearm", -26.0f, -14.0f, -10.0f, -30.0f, -12.0f, -10.0f, runBlend);
                putBlendRot(bones, "weapon", 0.0f, 0.0f, 0.0f, -10.0f, 8.0f, 18.0f, runBlend);
                putRot(bones, "rightLeg", -4.0f * stand, 4.0f * stand, -3.0f * stand);
                putRot(bones, "rightShin", 8.0f * stand, 0.0f, 0.0f);
                putRot(bones, "leftLeg", 5.0f * stand, -4.0f * stand, 3.0f * stand);
                putRot(bones, "leftShin", 8.0f * stand, 0.0f, 0.0f);
                bones.put(
                        "leftWeapon",
                        new BonePose(
                                new Vec3f(
                                        0.74f + 0.03f * runBlend,
                                        1.54f + 0.04f * breath + 0.025f * runSway * runBlend,
                                        0.24f - 0.12f * runBlend),
                                new Vec3f(-88.0f, -26.0f + 10.0f * breath, 4.0f + 4.0f * runBlend),
                                Vec3f.ONE,
                                MotionTimeline.SPACE_ROOT));
            }
            case "necromancer" -> {
                putPos(bones, "root", 0.0f, -0.04f * stand, 0.0f);
                float bx = lerp(10.0f + 1.5f * breath, 16.0f + 1.4f * runSway, runBlend);
                float by = lerp(16.0f, 20.0f, runBlend);
                float bz = lerp(-3.0f, -4.0f, runBlend);
                putRot(bones, "body", bx, by, bz);
                putHeadCounterBlend(bones, -8.0f - 1.0f * breath, -14.0f, 4.0f, bx, by, bz, runBlend);
                putBlendRot(bones, "rightArm", -10.0f + 2.0f * breath, -14.0f, -18.0f, 32.0f - 3.0f * runSway, -22.0f, -24.0f, runBlend);
                putBlendRot(bones, "rightForearm", -18.0f, 10.0f, 10.0f, -22.0f, 14.0f, 14.0f, runBlend);
                putBlendRot(bones, "leftArm", -24.0f - 2.2f * breath, 24.0f, 24.0f, -18.0f + 3.0f * runSway, 22.0f, 24.0f, runBlend);
                putBlendRot(bones, "leftForearm", -42.0f, -16.0f, -14.0f, -38.0f, -14.0f, -12.0f, runBlend);
                putBlendRot(bones, "weapon", 0.0f, 0.0f, 0.0f, 18.0f, -14.0f, -18.0f, runBlend);
                putRot(bones, "rightLeg", -12.0f * stand, 6.0f * stand, -5.0f * stand);
                putRot(bones, "rightShin", 24.0f * stand, 0.0f, 0.0f);
                putRot(bones, "leftLeg", 10.0f * stand, -6.0f * stand, 5.0f * stand);
                putRot(bones, "leftShin", 20.0f * stand, 0.0f, 0.0f);
                bones.put(
                        "leftWeapon",
                        new BonePose(
                                new Vec3f(
                                        0.78f + 0.04f * runBlend,
                                        1.50f + 0.05f * breath + 0.03f * runSway * runBlend,
                                        0.32f - 0.16f * runBlend),
                                new Vec3f(-90.0f, -34.0f + 14.0f * breath, 3.0f - 5.0f * runBlend),
                                Vec3f.ONE,
                                MotionTimeline.SPACE_ROOT));
            }
            default -> {
                return null;
            }
        }
        return new EvaluatedFrame(
                0.0,
                Map.copyOf(bones),
                List.of(),
                List.of(),
                List.of(),
                CameraSample.ZERO,
                false,
                List.of(),
                true);
    }

    /**
     * Critically-damped floating off-hand spring step converting world movement into bounded
     * actor-local lag ({@code |lag| <= 0.35m}, {@code |yawLag| <= 28 deg}) with teleport reset (>6m).
     */
    public static OffhandSpringState stepOffhandSpring(
            OffhandSpringState state,
            float worldX,
            float worldY,
            float worldZ,
            float bodyYawDeg,
            float dtSec,
            boolean reduceMotion) {
        float wx = cleanFinite(worldX);
        float wy = cleanFinite(worldY);
        float wz = cleanFinite(worldZ);
        float yaw = cleanFinite(bodyYawDeg);
        if (state == null || !state.initialized()) {
            return new OffhandSpringState(0f, 0f, 0f, 0f, 0f, 0f, wx, wy, wz, yaw, 0f, true);
        }
        if (reduceMotion) {
            return new OffhandSpringState(0f, 0f, 0f, 0f, 0f, 0f, wx, wy, wz, yaw, 0f, true);
        }

        double dx = (double) wx - state.lastWorldX();
        double dy = (double) wy - state.lastWorldY();
        double dz = (double) wz - state.lastWorldZ();
        double distSq = dx * dx + dy * dy + dz * dz;
        if (!Double.isFinite(distSq) || distSq > OFFHAND_TELEPORT_RESET_METERS * OFFHAND_TELEPORT_RESET_METERS) {
            return new OffhandSpringState(0f, 0f, 0f, 0f, 0f, 0f, wx, wy, wz, yaw, 0f, true);
        }

        float dt = Float.isFinite(dtSec) ? clamp(dtSec, 0.0f, 0.10f) : 0.0f;
        if (dt <= 1.0e-5f) {
            return state;
        }

        // Rotate previous local lag & velocity by -dYaw so physical lag tracks world inertia
        float dYaw = wrapDegrees180(yaw - state.lastYawDeg());
        double dYawRad = Math.toRadians(-dYaw);
        double cd = Math.cos(dYawRad);
        double sd = Math.sin(dYawRad);
        float rotLagX = (float) (cd * state.lagX() - sd * state.lagZ());
        float rotLagZ = (float) (sd * state.lagX() + cd * state.lagZ());
        float rotVelX = (float) (cd * state.velX() - sd * state.velZ());
        float rotVelZ = (float) (sd * state.velX() + cd * state.velZ());

        // Convert world displacement into actor-local space (inverse of PixelVfxMath.localToWorld)
        double yawRad = Math.toRadians(yaw);
        double cy = Math.cos(yawRad);
        double sy = Math.sin(yawRad);
        float localDx = (float) (cy * dx + sy * dz);
        float localDy = (float) dy;
        float localDz = (float) (-sy * dx + cy * dz);

        float x0 = rotLagX - localDx;
        float y0 = state.lagY() - localDy;
        float z0 = rotLagZ - localDz;

        // Analytical critically-damped spring toward 0 (omega = 13.5 rad/s, zeta = 1.0)
        float omega = 13.5f;
        float exp = (float) Math.exp(-omega * dt);
        float vx0 = rotVelX;
        float vy0 = state.velY();
        float vz0 = rotVelZ;

        float nx = (x0 + (vx0 + omega * x0) * dt) * exp;
        float ny = (y0 + (vy0 + omega * y0) * dt) * exp;
        float nz = (z0 + (vz0 + omega * z0) * dt) * exp;

        float nvx = (vx0 - omega * (vx0 + omega * x0) * dt) * exp;
        float nvy = (vy0 - omega * (vy0 + omega * y0) * dt) * exp;
        float nvz = (vz0 - omega * (vz0 + omega * z0) * dt) * exp;

        // Clamp 3D lag magnitude <= 0.35m
        double mag = Math.hypot(nx, Math.hypot(ny, nz));
        if (mag > MAX_OFFHAND_LAG_METERS && mag > 1.0e-6) {
            float s = (float) (MAX_OFFHAND_LAG_METERS / mag);
            nx *= s;
            ny *= s;
            nz *= s;
        }

        float yawLag0 = clamp(state.yawLagDeg() - dYaw, -MAX_OFFHAND_YAW_LAG_DEG, MAX_OFFHAND_YAW_LAG_DEG);
        float nextYawLag = clamp(yawLag0 * (float) Math.exp(-11.0 * dt), -MAX_OFFHAND_YAW_LAG_DEG, MAX_OFFHAND_YAW_LAG_DEG);

        return new OffhandSpringState(
                nx, ny, nz, nvx, nvy, nvz, wx, wy, wz, yaw, nextYawLag, true);
    }

    public static List<ParticleSprite> buildDrawBurstParticles(
            String jobId,
            float elapsedSec,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            boolean reduceMotion) {
        return buildDrawBurstParticles(
                jobId, elapsedSec, actorX, actorY, actorZ, bodyYawDeg, VfxDensity.FULL, reduceMotion);
    }

    /**
     * Emits 10-14 crisp job-colored sparks around main/off-hand during the first {@value #DRAW_BURST_SEC}s
     * of a {@code LIFE -> COMBAT} weapon draw transition.
     */
    public static List<ParticleSprite> buildDrawBurstParticles(
            String jobId,
            float elapsedSec,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            VfxDensity density,
            boolean reduceMotion) {
        String norm = normalizeJobId(jobId);
        if (norm.isEmpty()
                || density == VfxDensity.LOW
                || !Float.isFinite(elapsedSec)
                || elapsedSec < 0.0f
                || elapsedSec > DRAW_BURST_SEC) {
            return List.of();
        }
        float ax = cleanFinite(actorX);
        float ay = cleanFinite(actorY);
        float az = cleanFinite(actorZ);
        float yaw = cleanFinite(bodyYawDeg);
        float u = clamp01(elapsedSec / DRAW_BURST_SEC);
        float env = (float) Math.sin(u * Math.PI);
        if (env <= 0.02f) {
            return List.of();
        }

        int count = reduceMotion ? 6 : (density == VfxDensity.CLEAN ? 10 : 12);
        int accentRgb = PixelVfxMath.jobAccentRgb(norm);
        int atlas = PixelVfxMath.atlasIndexForKind("pixel_spark");
        List<ParticleSprite> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            boolean offhandSide = (i % 2 == 1) && !"warrior".equals(norm);
            float baseLx = offhandSide ? 0.56f : -0.36f;
            float baseLy = offhandSide ? 1.38f : 1.12f;
            float baseLz = 0.34f;
            double ang = (i / (double) count) * Math.PI * 2.0 + u * 2.2;
            float rad = 0.08f + 0.34f * u;
            Vec3f wp = PixelVfxMath.localToWorld(
                    ax, ay, az, yaw,
                    baseLx + (float) (Math.cos(ang) * rad),
                    baseLy + (float) (Math.sin(ang) * rad * 0.75 + u * 0.14),
                    baseLz + (float) (Math.sin(ang * 0.5) * rad * 0.5));
            int rgb = (i % 3 == 0) ? 0xFFF7D6 : accentRgb;
            int alpha = Math.max(0, Math.min(255, Math.round(220.0f * env)));
            out.add(new ParticleSprite(
                    wp,
                    0.055f + (i % 3) * 0.012f,
                    (float) ang,
                    (alpha << 24) | (rgb & 0x00FFFFFF),
                    atlas,
                    1.35f,
                    new Vec3f((float) Math.cos(ang), 0.35f, (float) Math.sin(ang))));
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Emits 2-5 subtle deterministic ambient particles around the actor's weapon/off-hand per job,
     * gently intensified (+2 motes &amp; gold/accent shimmer) when {@code comboIndex >= 2} or {@code ultReady}.
     */
    public static List<ParticleSprite> buildJobAmbientParticles(
            String jobId,
            float timeSec,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            int comboIndex,
            boolean ultReady,
            VfxDensity density,
            boolean reduceMotion) {
        String norm = normalizeJobId(jobId);
        if (norm.isEmpty() || density == VfxDensity.LOW || !Float.isFinite(timeSec)) {
            return List.of();
        }
        float ax = cleanFinite(actorX);
        float ay = cleanFinite(actorY);
        float az = cleanFinite(actorZ);
        float yaw = cleanFinite(bodyYawDeg);
        boolean empowered = comboIndex >= 2 || ultReady;
        int baseCount = reduceMotion ? 3 : (density == VfxDensity.CLEAN ? 7 : 10);
        int count = baseCount + (empowered ? (reduceMotion ? 1 : 2) : 0);

        int accentRgb = PixelVfxMath.jobAccentRgb(norm);
        String kind =
                switch (norm) {
                    case "warrior" -> "pixel_shards";
                    case "assassin" -> "pixel_ring";
                    case "hunter" -> "pixel_arrows";
                    case "mage" -> "pixel_runes";
                    case "priest" -> "pixel_cross";
                    case "necromancer" -> "pixel_skulls";
                    default -> "pixel_spark";
                };
        int atlas = PixelVfxMath.atlasIndexForKind(kind);
        int empoweredAtlas = PixelVfxMath.atlasIndexForKind("pixel_spark");
        List<ParticleSprite> out = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            double cycle = ((timeSec * 0.65) + (i / (double) count)) % 1.0;
            if (cycle < 0.0) {
                cycle += 1.0;
            }
            double fade = Math.min(1.0, Math.sin(cycle * Math.PI) * 1.75);
            if (fade <= 0.03) {
                continue;
            }
            double ang = (i / (double) count) * Math.PI * 2.0 + timeSec * 1.4;
            float lx;
            float ly;
            float lz;
            switch (norm) {
                case "warrior" -> {
                    double r = 0.44 + (i % 2) * 0.14;
                    lx = (float) (Math.cos(ang) * r);
                    ly = 0.50f + (float) (cycle * 1.00);
                    lz = (float) (Math.sin(ang) * r);
                }
                case "assassin" -> {
                    double r = 0.56 + (i % 2) * 0.22;
                    lx = (float) (Math.cos(ang) * r);
                    ly = 0.78f + (float) (cycle * 1.10);
                    lz = (float) (Math.sin(ang) * r);
                }
                case "hunter" -> {
                    double r = 0.42 + (i % 2) * 0.16;
                    lx = (float) (Math.cos(ang) * r);
                    ly = 0.50f + (float) (cycle * 1.00);
                    lz = (float) (Math.sin(ang) * r);
                }
                case "mage" -> {
                    double r = 0.50 + (i % 2) * 0.18;
                    lx = (float) (Math.cos(ang) * r);
                    ly = 0.55f + (float) (cycle * 0.95);
                    lz = (float) (Math.sin(ang) * r);
                }
                case "priest" -> {
                    double r = 0.44 + (i % 2) * 0.16;
                    lx = (float) (Math.cos(ang) * r);
                    ly = 0.50f + (float) (cycle * 1.00);
                    lz = (float) (Math.sin(ang) * r);
                }
                case "necromancer" -> {
                    double r = 0.46 + (i % 2) * 0.18;
                    lx = (float) (Math.cos(ang) * r);
                    ly = 0.50f + (float) (cycle * 1.00);
                    lz = (float) (Math.sin(ang) * r);
                }
                default -> {
                    lx = 0.42f * (float) Math.cos(ang);
                    ly = 0.50f + (float) (cycle * 1.00);
                    lz = 0.42f * (float) Math.sin(ang);
                }
            }
            Vec3f wp = PixelVfxMath.localToWorld(ax, ay, az, yaw, lx, ly, lz);
            boolean isEmpowerMote = empowered && i >= baseCount;
            int baseRgb;
            if ("assassin".equals(norm)) {
                baseRgb = (i % 2 == 0) ? 0xC026D3 : 0xF43F5E;
            } else if ("mage".equals(norm)) {
                baseRgb = (i % 2 == 0) ? 0x3B82F6 : 0x22D3EE;
            } else {
                baseRgb = accentRgb;
            }
            int rgb = isEmpowerMote ? 0xFDE047 : baseRgb;
            int baseAlpha =
                    "assassin".equals(norm)
                            ? (isEmpowerMote ? 255 : 248)
                            : (isEmpowerMote ? 250 : 238);
            int alpha = Math.max(0, Math.min(255, (int) Math.round(baseAlpha * fade)));
            float size =
                    "assassin".equals(norm)
                            ? (isEmpowerMote ? 0.265f : 0.235f)
                            : (isEmpowerMote ? 0.225f : 0.185f);
            out.add(new ParticleSprite(
                    wp,
                    size,
                    (float) ang,
                    (alpha << 24) | (rgb & 0x00FFFFFF),
                    isEmpowerMote ? empoweredAtlas : atlas,
                    1.05f,
                    new Vec3f(0f, 1f, 0f)));
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Conservative, crosshair-safe 1st-person weapon pose and lower-left virtual off-hand peek
     * for each of the 6 canonical jobs.
     */
    public static FirstPersonJobPose firstPersonPose(String jobId, float timeSec, boolean reduceMotion) {
        String norm = normalizeJobId(jobId);
        if (norm.isEmpty()) {
            return FirstPersonJobPose.IDENTITY;
        }
        float safeTime = Float.isFinite(timeSec) ? timeSec : 0.0f;
        float sway = reduceMotion ? 0.0f : (float) Math.sin(safeTime * 2.2);
        return switch (norm) {
            case "warrior" ->
                    new FirstPersonJobPose(
                            0.05f, -0.04f + 0.008f * sway, 0.02f,
                            -8.0f + 1.2f * sway, 6.0f, -10.0f,
                            0.96f,
                            0f, 0f, 0f, 0f, 0f, 0f, 0.0f);
            case "assassin" ->
                    new FirstPersonJobPose(
                            -0.04f, -0.03f + 0.006f * sway, -0.06f,
                            10.0f + 1.0f * sway, -14.0f, 12.0f,
                            1.24f,
                            -0.22f, -0.18f + 0.006f * sway, -0.05f,
                            14.0f, 16.0f, -14.0f, 0.44f);
            case "hunter" ->
                    new FirstPersonJobPose(
                            -0.03f, -0.04f + 0.006f * sway, -0.04f,
                            -4.0f + 0.8f * sway, -8.0f, 4.0f,
                            1.10f,
                            -0.24f, -0.20f + 0.005f * sway, -0.02f,
                            -12.0f, 18.0f, -8.0f, 0.40f);
            case "mage" ->
                    new FirstPersonJobPose(
                            0.04f, -0.02f + 0.010f * sway, 0.01f,
                            -12.0f + 1.4f * sway, 8.0f, -6.0f,
                            1.02f,
                            -0.24f, -0.19f + 0.012f * sway, -0.04f,
                            -14.0f, 42.0f + 4.0f * sway, 12.0f, 0.46f);
            case "priest" ->
                    new FirstPersonJobPose(
                            0.03f, -0.01f + 0.008f * sway, 0.02f,
                            -10.0f + 1.0f * sway, 4.0f, -4.0f,
                            0.98f,
                            -0.23f, -0.18f + 0.010f * sway, -0.03f,
                            -8.0f, -16.0f + 3.0f * sway, 4.0f, 0.44f);
            case "necromancer" ->
                    new FirstPersonJobPose(
                            0.06f, -0.03f + 0.010f * sway, -0.02f,
                            8.0f + 1.2f * sway, -12.0f, -12.0f,
                            1.06f,
                            -0.25f, -0.20f + 0.012f * sway, -0.05f,
                            -6.0f, -20.0f + 4.0f * sway, -4.0f, 0.45f);
            default -> FirstPersonJobPose.IDENTITY;
        };
    }

    /**
     * Adds subtle job-weighted damped overshoot on {@code weapon} and {@code rightArm} during
     * post-hitbox recovery frames. Returns {@code evaluated} unchanged if {@code reduceMotion},
     * null inputs, no hitbox, or before recovery.
     */
    public static EvaluatedFrame applyWeaponWeightFollowThrough(
            String jobId,
            MotionTimeline clip,
            EvaluatedFrame evaluated,
            double currentFrame,
            boolean reduceMotion) {
        if (reduceMotion
                || evaluated == null
                || clip == null
                || clip.hitboxes().isEmpty()
                || !Double.isFinite(currentFrame)) {
            return evaluated;
        }
        double lastHitboxEnd = Double.NEGATIVE_INFINITY;
        for (HitboxEvent hb : clip.hitboxes()) {
            if (hb != null && Double.isFinite(hb.endFrame())) {
                lastHitboxEnd = Math.max(lastHitboxEnd, hb.endFrame());
            }
        }
        if (!Double.isFinite(lastHitboxEnd) || currentFrame <= lastHitboxEnd) {
            return evaluated;
        }
        String norm = normalizeJobId(jobId);
        if (norm.isEmpty()) {
            norm = normalizeJobId(clip.job());
        }
        if (norm.isEmpty()) {
            norm = normalizeJobId(clip.id());
        }
        if (norm.isEmpty()) {
            return evaluated;
        }
        double recoverySpan = Math.max(1.0, clip.totalFrames() - lastHitboxEnd);
        double u = clamp((currentFrame - lastHitboxEnd) / recoverySpan, 0.0, 1.0);
        float env = clamp01((float) (Math.sin(u * Math.PI) * (1.0 - u) * 1.75));
        if (env <= 1.0e-5f) {
            return evaluated;
        }

        float weaponRx;
        float weaponRy = 0.0f;
        float weaponRz = 0.0f;
        float armRx;
        switch (norm) {
            case "warrior" -> {
                weaponRx = 7.5f * env;
                armRx = 3.5f * env;
            }
            case "necromancer" -> {
                weaponRx = 6.5f * env;
                armRx = 3.0f * env;
            }
            case "assassin" -> {
                weaponRx = -4.0f * env;
                weaponRz = 2.0f * env;
                armRx = -2.0f * env;
            }
            case "mage" -> {
                weaponRx = 3.0f * env;
                weaponRy = 1.5f * env;
                armRx = 1.5f * env;
            }
            case "priest" -> {
                weaponRx = 3.0f * env;
                weaponRz = -1.2f * env;
                armRx = 1.5f * env;
            }
            case "hunter" -> {
                weaponRx = 3.5f * env;
                armRx = 2.0f * env;
            }
            default -> {
                return evaluated;
            }
        }

        Map<String, BonePose> bones = new LinkedHashMap<>(evaluated.bones());
        bones.put("weapon", addBoneRotation(evaluated.bone("weapon"), weaponRx, weaponRy, weaponRz));
        bones.put("rightArm", addBoneRotation(evaluated.bone("rightArm"), armRx, 0.0f, 0.0f));
        return new EvaluatedFrame(
                evaluated.frame(),
                Collections.unmodifiableMap(bones),
                evaluated.activeTrails(),
                evaluated.activeParticles(),
                evaluated.activeHitboxes(),
                evaluated.camera(),
                evaluated.hasCameraEffect(),
                evaluated.activeCutins(),
                evaluated.clipHasRootPos(),
                evaluated.clipHasLeftWeapon());
    }

    /**
     * Computes bounded 1st-person locomotion bob, strafe roll ({@code +/-2.2 deg} max), landing
     * dip, and hitstop axial bite micro-vibration. Returns {@link FirstPersonFeelDelta#ZERO} under
     * {@code reduceMotion}.
     */
    public static FirstPersonFeelDelta computeFirstPersonFeel(
            String jobId,
            float timeSec,
            float walkSpeed,
            float strafeVel,
            float landDip,
            boolean inHitstop,
            float hitstopJitter,
            boolean reduceMotion) {
        if (reduceMotion) {
            return FirstPersonFeelDelta.ZERO;
        }
        String norm = normalizeJobId(jobId);
        float t = Float.isFinite(timeSec) ? timeSec : 0.0f;
        float walk = Float.isFinite(walkSpeed) ? clamp(walkSpeed, 0.0f, 1.5f) : 0.0f;
        float strafe = Float.isFinite(strafeVel) ? clamp(strafeVel, -1.5f, 1.5f) : 0.0f;
        float dip = Float.isFinite(landDip) ? clamp(landDip, 0.0f, 1.0f) : 0.0f;
        float jitter = Float.isFinite(hitstopJitter) ? clamp(hitstopJitter, -1.0f, 1.0f) : 0.0f;

        float bobMult;
        float freq;
        float rollMax;
        float dipMult;
        switch (norm) {
            case "warrior" -> {
                bobMult = 1.25f;
                freq = 9.5f;
                rollMax = 2.2f;
                dipMult = 1.25f;
            }
            case "necromancer" -> {
                bobMult = 1.18f;
                freq = 9.0f;
                rollMax = 2.0f;
                dipMult = 1.15f;
            }
            case "assassin" -> {
                bobMult = 0.85f;
                freq = 12.5f;
                rollMax = 2.1f;
                dipMult = 0.80f;
            }
            case "hunter" -> {
                bobMult = 0.92f;
                freq = 11.2f;
                rollMax = 1.85f;
                dipMult = 0.90f;
            }
            case "mage" -> {
                bobMult = 0.82f;
                freq = 9.2f;
                rollMax = 1.55f;
                dipMult = 0.85f;
            }
            case "priest" -> {
                bobMult = 0.88f;
                freq = 9.4f;
                rollMax = 1.65f;
                dipMult = 0.90f;
            }
            default -> {
                bobMult = 1.0f;
                freq = 10.0f;
                rollMax = 1.8f;
                dipMult = 1.0f;
            }
        }

        float walkNorm = clamp01(walk);
        float bobPhase = t * freq;
        float bobTx = (float) Math.cos(bobPhase * 0.5) * 0.008f * bobMult * walkNorm;
        float bobTy = (float) (-Math.abs(Math.sin(bobPhase)) * 0.012f * bobMult * walkNorm);
        float bobTz = (float) (Math.sin(bobPhase) * 0.006f * bobMult * walkNorm);
        float bobPitch = (float) (Math.sin(bobPhase) * 0.9f * bobMult * walkNorm);

        float strafeRoll = clamp(-strafe * rollMax, -2.2f, 2.2f);
        float strafeYaw = clamp(strafe * 0.8f, -1.2f, 1.2f);
        float strafeTx = clamp(strafe * 0.012f, -0.018f, 0.018f);

        float landTy = -0.028f * dip * dipMult;
        float landPitch = -2.4f * dip * dipMult;
        float landTz = 0.008f * dip * dipMult;

        float hsTx = 0.0f;
        float hsTz = 0.0f;
        float hsRx = 0.0f;
        if (inHitstop && Math.abs(jitter) > 1.0e-6f) {
            float normJitter =
                    Math.abs(jitter) <= 0.05f
                            ? clamp(jitter / 0.045f, -1.0f, 1.0f)
                            : clamp(jitter, -1.0f, 1.0f);
            hsTx = clamp(normJitter * 0.009f, -0.009f, 0.009f);
            hsTz = clamp(-Math.abs(normJitter) * 0.009f, -0.009f, 0.009f);
            hsRx = clamp(normJitter * 1.4f, -1.4f, 1.4f);
        }

        return new FirstPersonFeelDelta(
                clamp(bobTx + strafeTx + hsTx, -0.04f, 0.04f),
                clamp(bobTy + landTy, -0.06f, 0.04f),
                clamp(bobTz + landTz + hsTz, -0.04f, 0.04f),
                clamp(bobPitch + landPitch + hsRx, -6.0f, 6.0f),
                clamp(strafeYaw, -3.0f, 3.0f),
                clamp(strafeRoll, -2.2f, 2.2f));
    }

    private static BonePose addBoneRotation(BonePose base, float drx, float dry, float drz) {
        BonePose safe = base == null ? BonePose.ZERO : base;
        Vec3f rot = safe.rot();
        return new BonePose(
                safe.pos(),
                new Vec3f(
                        cleanFinite(rot.x() + drx),
                        cleanFinite(rot.y() + dry),
                        cleanFinite(rot.z() + drz)),
                safe.scale(),
                safe.space());
    }

    /**
     * Computes exact counter-rotation in {@code ModelPart} YXZ Euler space so the head stays
     * upright and forward-facing across arbitrary torso lean/twist combinations.
     */
    private static void putHeadCounterBlend(
            Map<String, BonePose> bones,
            float idleHx,
            float idleHy,
            float idleHz,
            float bodyRx,
            float bodyRy,
            float bodyRz,
            float runBlend) {
        if (runBlend <= 1.0e-5f) {
            putRot(bones, "head", idleHx, idleHy, idleHz);
            return;
        }
        // Match RigPoseMapper.toModelPartDelta(body) -> (rx, -ry, -rz) in YXZ order
        double rx = Math.toRadians(bodyRx);
        double ry = Math.toRadians(-bodyRy);
        double rz = Math.toRadians(-bodyRz);
        double cx = Math.cos(rx);
        double sx = Math.sin(rx);
        double cy = Math.cos(ry);
        double sy = Math.sin(ry);
        double cz = Math.cos(rz);
        double sz = Math.sin(rz);

        // M = R_y(ry) * R_x(rx) * R_z(rz); M_inv = M^T
        double m00 = cy * cz + sy * sx * sz;
        double m01 = -cy * sz + sy * sx * cz;
        double m02 = sy * cx;
        double m10 = cx * sz;
        double m11 = cx * cz;
        double m12 = -sx;
        double m20 = -sy * cz + cy * sx * sz;
        double m21 = sy * sz + cy * sx * cz;
        double m22 = cy * cx;

        // Extract YXZ Euler angles from M^T (indices transposed: inv[r][c] = m[c][r])
        double invRx = Math.asin(clamp(-m21, -1.0, 1.0));
        double invRy = Math.atan2(m20, m22);
        double invRz = Math.atan2(m01, m11);
        if (Math.abs(Math.cos(invRx)) < 1.0e-4) {
            invRy = Math.atan2(-m02, m00);
            invRz = 0.0;
        }

        float counterScale = 0.92f;
        float runHx = (float) Math.toDegrees(invRx) * counterScale;
        float runHy = (float) (-Math.toDegrees(invRy)) * counterScale;
        float runHz = (float) (-Math.toDegrees(invRz)) * counterScale;

        putRot(
                bones,
                "head",
                lerp(idleHx, runHx, runBlend),
                lerp(idleHy, runHy, runBlend),
                lerp(idleHz, runHz, runBlend));
    }

    private static void putBlendRot(
            Map<String, BonePose> bones,
            String name,
            float ix,
            float iy,
            float iz,
            float rx,
            float ry,
            float rz,
            float t) {
        putRot(bones, name, lerp(ix, rx, t), lerp(iy, ry, t), lerp(iz, rz, t));
    }

    private static void putPos(Map<String, BonePose> bones, String name, float x, float y, float z) {
        bones.put(name, new BonePose(new Vec3f(cleanFinite(x), cleanFinite(y), cleanFinite(z)), Vec3f.ZERO));
    }

    private static void putRot(Map<String, BonePose> bones, String name, float rx, float ry, float rz) {
        bones.put(name, new BonePose(Vec3f.ZERO, new Vec3f(cleanFinite(rx), cleanFinite(ry), cleanFinite(rz))));
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float wrapDegrees180(float deg) {
        float d = deg % 360.0f;
        if (d >= 180.0f) {
            d -= 360.0f;
        } else if (d < -180.0f) {
            d += 360.0f;
        }
        return d;
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private static float clamp01(float v) {
        return clamp(v, 0.0f, 1.0f);
    }

    private static float cleanFinite(float v) {
        if (!Float.isFinite(v) || v == 0.0f) {
            return 0.0f;
        }
        return v;
    }

    private static float cleanScale(float v) {
        if (!Float.isFinite(v)) {
            return 1.0f;
        }
        return Math.max(0.25f, Math.min(3.0f, v));
    }
}
