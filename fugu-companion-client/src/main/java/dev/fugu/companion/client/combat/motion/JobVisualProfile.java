package dev.fugu.companion.client.combat.motion;

import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.CameraSample;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java 6-job visual identity table: canonical job normalization, subtle weapon presence,
 * virtual off-hand visibility rules, and locomotion-blended combat idle stances.
 */
public final class JobVisualProfile {
    public static final List<String> CANONICAL_JOBS =
            List.of("warrior", "assassin", "hunter", "mage", "priest", "necromancer");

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

    /**
     * Evaluates a readable, locomotion-aware combat idle stance for any of the 6 canonical jobs.
     * Returns {@code null} when {@code jobId} is unknown or {@code sneaking == true}.
     */
    public static EvaluatedFrame evaluateCombatIdleStance(
            String jobId, float timeSec, float walkSpeed, boolean sneaking, boolean reduceMotion) {
        String norm = normalizeJobId(jobId);
        if (norm.isEmpty() || sneaking) {
            return null;
        }
        float safeTime = Float.isFinite(timeSec) ? timeSec : 0.0f;
        float breath = reduceMotion ? 0.0f : (float) Math.sin(safeTime * 2.2);
        float stand = standFactor(walkSpeed);
        float upper = 0.55f + 0.45f * stand;

        Map<String, BonePose> bones = new LinkedHashMap<>();
        switch (norm) {
            case "warrior" -> {
                putPos(bones, "root", 0.0f, -0.05f * stand, 0.0f);
                putRot(bones, "body", (4.0f + 1.2f * breath) * upper, -14.0f * upper, 0.0f);
                putRot(bones, "head", (-3.0f - 1.0f * breath) * upper, 12.0f * upper, 0.0f);
                putRot(bones, "rightArm", (-26.0f + 2.0f * breath) * upper, -10.0f * upper, -14.0f * upper);
                putRot(bones, "rightForearm", -36.0f * upper, 8.0f * upper, 10.0f * upper);
                putRot(bones, "leftArm", (-18.0f - 1.5f * breath) * upper, 12.0f * upper, 16.0f * upper);
                putRot(bones, "leftForearm", -28.0f * upper, -10.0f * upper, -8.0f * upper);
                putRot(bones, "rightLeg", -14.0f * stand, 10.0f * stand, -8.0f * stand);
                putRot(bones, "rightShin", 28.0f * stand, 0.0f, 0.0f);
                putRot(bones, "leftLeg", 10.0f * stand, -8.0f * stand, 8.0f * stand);
                putRot(bones, "leftShin", 18.0f * stand, 0.0f, 0.0f);
            }
            case "assassin" -> {
                putPos(bones, "root", 0.0f, -0.10f * stand, 0.0f);
                putRot(bones, "body", (14.0f + 1.5f * breath) * upper, 18.0f * upper, -4.0f * upper);
                putRot(bones, "head", (-12.0f - 1.2f * breath) * upper, -16.0f * upper, 3.0f * upper);
                putRot(bones, "rightArm", (22.0f - 2.0f * breath) * upper, -14.0f * upper, -18.0f * upper);
                putRot(bones, "rightForearm", -42.0f * upper, 12.0f * upper, 14.0f * upper);
                putRot(bones, "leftArm", (-28.0f + 2.0f * breath) * upper, 18.0f * upper, 16.0f * upper);
                putRot(bones, "leftForearm", -48.0f * upper, -10.0f * upper, -12.0f * upper);
                putRot(bones, "rightLeg", -28.0f * stand, 10.0f * stand, -6.0f * stand);
                putRot(bones, "rightShin", 52.0f * stand, 0.0f, 0.0f);
                putRot(bones, "leftLeg", 18.0f * stand, -8.0f * stand, 6.0f * stand);
                putRot(bones, "leftShin", 38.0f * stand, 0.0f, 0.0f);
            }
            case "hunter" -> {
                putPos(bones, "root", 0.0f, -0.03f * stand, 0.0f);
                putRot(bones, "body", (4.0f + 1.0f * breath) * upper, -22.0f * upper, 0.0f);
                putRot(bones, "head", (-4.0f - 0.8f * breath) * upper, 20.0f * upper, 0.0f);
                putRot(bones, "rightArm", (-42.0f + 1.5f * breath) * upper, 14.0f * upper, -6.0f * upper);
                putRot(bones, "rightForearm", -24.0f * upper, 18.0f * upper, 6.0f * upper);
                putRot(bones, "leftArm", (-34.0f - 1.5f * breath) * upper, -16.0f * upper, 10.0f * upper);
                putRot(bones, "leftForearm", -32.0f * upper, -12.0f * upper, -8.0f * upper);
                putRot(bones, "rightLeg", 12.0f * stand, 8.0f * stand, -5.0f * stand);
                putRot(bones, "rightShin", 20.0f * stand, 0.0f, 0.0f);
                putRot(bones, "leftLeg", -16.0f * stand, -10.0f * stand, 6.0f * stand);
                putRot(bones, "leftShin", 24.0f * stand, 0.0f, 0.0f);
            }
            case "mage" -> {
                putPos(bones, "root", 0.0f, 0.0f, 0.0f);
                putRot(bones, "body", (-2.0f + 1.0f * breath) * upper, 10.0f * upper, 0.0f);
                putRot(bones, "head", (2.0f - 0.8f * breath) * upper, -10.0f * upper, 0.0f);
                putRot(bones, "rightArm", (-32.0f + 2.0f * breath) * upper, -8.0f * upper, -10.0f * upper);
                putRot(bones, "rightForearm", -40.0f * upper, 6.0f * upper, 8.0f * upper);
                putRot(bones, "leftArm", (-46.0f - 2.5f * breath) * upper, 16.0f * upper, 18.0f * upper);
                putRot(bones, "leftForearm", -30.0f * upper, -10.0f * upper, -12.0f * upper);
                putRot(bones, "rightLeg", -4.0f * stand, 4.0f * stand, -3.0f * stand);
                putRot(bones, "rightShin", 8.0f * stand, 0.0f, 0.0f);
                putRot(bones, "leftLeg", 6.0f * stand, -4.0f * stand, 3.0f * stand);
                putRot(bones, "leftShin", 10.0f * stand, 0.0f, 0.0f);
                bones.put(
                        "leftWeapon",
                        new BonePose(
                                new Vec3f(0.76f, 1.48f + 0.045f * breath, 0.30f),
                                new Vec3f(-85.0f, 32.0f + 12.0f * breath, 5.0f),
                                Vec3f.ONE,
                                MotionTimeline.SPACE_ROOT));
            }
            case "priest" -> {
                putPos(bones, "root", 0.0f, 0.0f, 0.0f);
                putRot(bones, "body", (-4.0f + 1.0f * breath) * upper, -6.0f * upper, 0.0f);
                putRot(bones, "head", (3.0f - 0.8f * breath) * upper, 6.0f * upper, 0.0f);
                putRot(bones, "rightArm", (-44.0f + 1.8f * breath) * upper, 8.0f * upper, -12.0f * upper);
                putRot(bones, "rightForearm", -38.0f * upper, 4.0f * upper, 10.0f * upper);
                putRot(bones, "leftArm", (-38.0f - 2.0f * breath) * upper, 20.0f * upper, 22.0f * upper);
                putRot(bones, "leftForearm", -26.0f * upper, -14.0f * upper, -10.0f * upper);
                putRot(bones, "rightLeg", -4.0f * stand, 4.0f * stand, -3.0f * stand);
                putRot(bones, "rightShin", 8.0f * stand, 0.0f, 0.0f);
                putRot(bones, "leftLeg", 5.0f * stand, -4.0f * stand, 3.0f * stand);
                putRot(bones, "leftShin", 8.0f * stand, 0.0f, 0.0f);
                bones.put(
                        "leftWeapon",
                        new BonePose(
                                new Vec3f(0.74f, 1.54f + 0.04f * breath, 0.24f),
                                new Vec3f(-88.0f, -26.0f + 10.0f * breath, 4.0f),
                                Vec3f.ONE,
                                MotionTimeline.SPACE_ROOT));
            }
            case "necromancer" -> {
                putPos(bones, "root", 0.0f, -0.04f * stand, 0.0f);
                putRot(bones, "body", (10.0f + 1.5f * breath) * upper, 16.0f * upper, -3.0f * upper);
                putRot(bones, "head", (-8.0f - 1.0f * breath) * upper, -14.0f * upper, 4.0f * upper);
                putRot(bones, "rightArm", (-10.0f + 2.0f * breath) * upper, -14.0f * upper, -18.0f * upper);
                putRot(bones, "rightForearm", -18.0f * upper, 10.0f * upper, 10.0f * upper);
                putRot(bones, "leftArm", (-24.0f - 2.2f * breath) * upper, 24.0f * upper, 24.0f * upper);
                putRot(bones, "leftForearm", -42.0f * upper, -16.0f * upper, -14.0f * upper);
                putRot(bones, "rightLeg", -12.0f * stand, 6.0f * stand, -5.0f * stand);
                putRot(bones, "rightShin", 24.0f * stand, 0.0f, 0.0f);
                putRot(bones, "leftLeg", 10.0f * stand, -6.0f * stand, 5.0f * stand);
                putRot(bones, "leftShin", 20.0f * stand, 0.0f, 0.0f);
                bones.put(
                        "leftWeapon",
                        new BonePose(
                                new Vec3f(0.78f, 1.50f + 0.05f * breath, 0.32f),
                                new Vec3f(-90.0f, -34.0f + 14.0f * breath, 3.0f),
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

    private static void putPos(Map<String, BonePose> bones, String name, float x, float y, float z) {
        bones.put(name, new BonePose(new Vec3f(cleanFinite(x), cleanFinite(y), cleanFinite(z)), Vec3f.ZERO));
    }

    private static void putRot(Map<String, BonePose> bones, String name, float rx, float ry, float rz) {
        bones.put(name, new BonePose(Vec3f.ZERO, new Vec3f(cleanFinite(rx), cleanFinite(ry), cleanFinite(rz))));
    }

    private static float clamp01(float v) {
        return Math.max(0.0f, Math.min(1.0f, v));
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
