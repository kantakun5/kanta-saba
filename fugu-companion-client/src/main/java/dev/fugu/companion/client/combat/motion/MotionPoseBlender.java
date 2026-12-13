package dev.fugu.companion.client.combat.motion;

import dev.fugu.companion.client.combat.motion.MotionTimeline.HitboxEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java skeletal pose cross-fade, combo-chain momentum continuity, and dynamic upper/lower
 * locomotion separation helpers.
 */
public final class MotionPoseBlender {
    public static final double DEFAULT_BLEND_IN_FRAMES = 3.5;
    public static final double COMBO_BLEND_IN_FRAMES = 3.0;
    public static final double BLEND_OUT_FRAMES = 5.0;

    private static final float LEG_PLANT_WALK_THRESHOLD = 0.08f;
    private static final float LEG_MOVE_FULL_WALK_SPEED = 0.40f;
    private static final float LEG_PLANT_WEIGHT_AT_RUN = 0.88f;
    private static final float LEG_MOBILE_WEIGHT_AT_RUN = 0.18f;

    private MotionPoseBlender() {}

    /**
     * Returns the shortest signed angular delta in {@code [-180, 180]} degrees from {@code fromDeg}
     * to {@code toDeg}. Non-finite inputs safely yield {@code 0f}.
     */
    public static float wrapAngleDeltaDeg(float fromDeg, float toDeg) {
        if (!Float.isFinite(fromDeg) || !Float.isFinite(toDeg)) {
            return 0.0f;
        }
        float delta = (toDeg - fromDeg) % 360.0f;
        if (delta > 180.0f) {
            delta -= 360.0f;
        } else if (delta < -180.0f) {
            delta += 360.0f;
        }
        return delta == 0.0f ? 0.0f : delta;
    }

    /**
     * Blends two {@link BonePose}s by {@code alpha} (clamped to {@code [0, 1]}), interpolating
     * {@code pos}, shortest-angle {@code rot}, and {@code scale}, while preserving {@code to.space()}.
     */
    public static BonePose blendBonePose(BonePose from, BonePose to, float alpha) {
        BonePose safeFrom = from == null ? BonePose.ZERO : from;
        BonePose safeTo = to == null ? BonePose.ZERO : to;
        float t = Float.isFinite(alpha) ? clamp01(alpha) : 0.0f;
        if (t <= 0.0f) {
            return new BonePose(safeFrom.pos(), safeFrom.rot(), safeFrom.scale(), safeTo.space());
        }
        if (t >= 1.0f) {
            return safeTo;
        }
        Vec3f pos = Vec3f.lerp(safeFrom.pos(), safeTo.pos(), t);
        Vec3f fromRot = safeFrom.rot();
        Vec3f toRot = safeTo.rot();
        Vec3f rot = new Vec3f(
                fromRot.x() + wrapAngleDeltaDeg(fromRot.x(), toRot.x()) * t,
                fromRot.y() + wrapAngleDeltaDeg(fromRot.y(), toRot.y()) * t,
                fromRot.z() + wrapAngleDeltaDeg(fromRot.z(), toRot.z()) * t);
        Vec3f scale = Vec3f.lerp(safeFrom.scale(), safeTo.scale(), t);
        return new BonePose(pos, rot, scale, safeTo.space());
    }

    /**
     * Cross-fades all union bones between {@code from} and {@code to} at {@code alpha}, preserving
     * {@code to}'s active events/camera/frame metadata and taking the union of root/leftWeapon flags.
     */
    public static EvaluatedFrame blendFrames(EvaluatedFrame from, EvaluatedFrame to, float alpha) {
        if (from == null) {
            return to;
        }
        if (to == null) {
            return from;
        }
        float t = Float.isFinite(alpha) ? clamp01(alpha) : 0.0f;
        Set<String> boneNames = new LinkedHashSet<>(to.bones().keySet());
        boneNames.addAll(from.bones().keySet());
        Map<String, BonePose> blended = new LinkedHashMap<>(boneNames.size());
        for (String name : boneNames) {
            BonePose bFrom = from.bones().getOrDefault(name, BonePose.ZERO);
            BonePose bTo = to.bones().getOrDefault(name, BonePose.ZERO);
            blended.put(name, blendBonePose(bFrom, bTo, t));
        }
        return new EvaluatedFrame(
                to.frame(),
                Collections.unmodifiableMap(blended),
                to.activeTrails(),
                to.activeParticles(),
                to.activeHitboxes(),
                to.camera(),
                to.hasCameraEffect(),
                to.activeCutins(),
                to.clipHasRootPos() || from.clipHasRootPos(),
                to.clipHasLeftWeapon() || from.clipHasLeftWeapon());
    }

    /**
     * Returns {@code true} when {@code prevClipId -> nextClipId} is a same-job combat attack chain
     * (excluding null/blank inputs, cross-job switches, and dodge/guard transitions).
     */
    public static boolean isComboFollowUp(String prevClipId, String nextClipId) {
        if (prevClipId == null || prevClipId.isBlank() || nextClipId == null || nextClipId.isBlank()) {
            return false;
        }
        String prevJob = JobVisualProfile.normalizeJobId(prevClipId);
        String nextJob = JobVisualProfile.normalizeJobId(nextClipId);
        if (prevJob.isEmpty() || !prevJob.equals(nextJob)) {
            return false;
        }
        String prevSuffix = extractClipSuffix(prevClipId, prevJob);
        String nextSuffix = extractClipSuffix(nextClipId, nextJob);
        if (prevSuffix.isEmpty() || nextSuffix.isEmpty()) {
            return false;
        }
        if (isDodgeOrGuardSuffix(prevSuffix) || isDodgeOrGuardSuffix(nextSuffix)) {
            return false;
        }
        return !prevSuffix.equals(nextSuffix);
    }

    /**
     * Computes a combo entry start frame that skips stiff neutral frames {@code 0..2} when a
     * combo clip has enough lead-in before its earliest hitbox.
     */
    public static double comboEntryStartFrame(MotionTimeline nextClip) {
        if (nextClip == null || nextClip.totalFrames() < 12) {
            return 0.0;
        }
        List<HitboxEvent> hitboxes = nextClip.hitboxes();
        if (hitboxes == null || hitboxes.isEmpty()) {
            return 0.0;
        }
        double earliestStart = Double.POSITIVE_INFINITY;
        for (HitboxEvent hb : hitboxes) {
            if (hb != null && Double.isFinite(hb.startFrame()) && hb.startFrame() < earliestStart) {
                earliestStart = hb.startFrame();
            }
        }
        if (!Double.isFinite(earliestStart) || earliestStart <= 2.5) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(2.2, earliestStart * 0.35));
    }

    /**
     * Computes dynamic lower-body leg blend weight so light/mobile attacks preserve natural
     * walking/sprinting legs while heavy impacts, lunges, and dodges plant firmly.
     */
    public static float computeClipLegBlendWeight(
            MotionTimeline clip, double currentFrame, float clipBlendWeight, float walkSpeed) {
        float baseWeight = Float.isFinite(clipBlendWeight) ? clamp01(clipBlendWeight) : 0.0f;
        if (clip == null || baseWeight <= 0.0f) {
            return baseWeight;
        }
        float safeWalk = Float.isFinite(walkSpeed) ? Math.max(0.0f, walkSpeed) : 0.0f;
        if (safeWalk <= LEG_PLANT_WALK_THRESHOLD) {
            return baseWeight;
        }
        float moveFactor =
                clamp01(
                        (safeWalk - LEG_PLANT_WALK_THRESHOLD)
                                / (LEG_MOVE_FULL_WALK_SPEED - LEG_PLANT_WALK_THRESHOLD));
        double safeFrame = Double.isFinite(currentFrame) ? currentFrame : 0.0;
        boolean planting = isPlantingMoment(clip, safeFrame);
        float targetAtRun = planting ? LEG_PLANT_WEIGHT_AT_RUN : LEG_MOBILE_WEIGHT_AT_RUN;
        float multiplier = 1.0f + (targetAtRun - 1.0f) * moveFactor;
        return baseWeight * multiplier;
    }

    private static boolean isPlantingMoment(MotionTimeline clip, double currentFrame) {
        String lowerId = clip.id() == null ? "" : clip.id().toLowerCase(Locale.ROOT);
        if (lowerId.contains("dodge")) {
            return true;
        }
        MotionTimelineEvaluator.BonePose rootPose =
                MotionTimelineEvaluator.evaluateBoneTrack(clip.bones().get("root"), currentFrame);
        if (Math.abs(rootPose.pos().z()) > 0.18f || Math.abs(rootPose.pos().y()) > 0.12f) {
            return true;
        }
        if (!isPlantingClipId(lowerId)) {
            return false;
        }
        List<HitboxEvent> hitboxes = clip.hitboxes();
        double windupToImpactEnd;
        if (hitboxes != null && !hitboxes.isEmpty()) {
            double maxEnd = 0.0;
            for (HitboxEvent hb : hitboxes) {
                if (hb != null && Double.isFinite(hb.endFrame())) {
                    maxEnd = Math.max(maxEnd, hb.endFrame());
                }
            }
            windupToImpactEnd = maxEnd;
        } else {
            windupToImpactEnd = clip.totalFrames() * 0.75;
        }
        return currentFrame <= windupToImpactEnd;
    }

    private static boolean isPlantingClipId(String lowerId) {
        return lowerId.contains("heavy")
                || lowerId.contains("slam")
                || lowerId.contains("cleave")
                || lowerId.contains("ult")
                || lowerId.contains("charge")
                || lowerId.contains("plunge")
                || lowerId.contains("counter")
                || lowerId.endsWith("_guard")
                || "guard".equals(lowerId);
    }

    private static String extractClipSuffix(String clipId, String normJob) {
        String lower = clipId.trim().toLowerCase(Locale.ROOT);
        String prefixUnderscore = normJob + "_";
        String prefixDash = normJob + "-";
        String prefixColon = normJob + ":";
        if (lower.startsWith(prefixUnderscore)) {
            return lower.substring(prefixUnderscore.length());
        }
        if (lower.startsWith(prefixDash)) {
            return lower.substring(prefixDash.length());
        }
        if (lower.startsWith(prefixColon)) {
            return lower.substring(prefixColon.length());
        }
        return "";
    }

    private static boolean isDodgeOrGuardSuffix(String suffix) {
        return suffix.contains("dodge") || "guard".equals(suffix) || suffix.endsWith("_guard");
    }

    private static float clamp01(float v) {
        return Math.max(0.0f, Math.min(1.0f, v));
    }
}
