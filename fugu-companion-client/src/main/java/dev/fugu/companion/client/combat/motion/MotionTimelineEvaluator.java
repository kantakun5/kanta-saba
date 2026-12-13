package dev.fugu.companion.client.combat.motion;

import dev.fugu.companion.client.combat.motion.MotionTimeline.BoneKeyframe;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CameraEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Easing;
import dev.fugu.companion.client.combat.motion.MotionTimeline.HitboxEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.ParticleEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.SoundEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.TrailEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Deterministic frame evaluator for {@link MotionTimeline}, matching {@code motion-eval.js}.
 */
public final class MotionTimelineEvaluator {
    private MotionTimelineEvaluator() {}

    public record BonePose(Vec3f pos, Vec3f rot, Vec3f scale, String space) {
        public static final BonePose ZERO =
                new BonePose(Vec3f.ZERO, Vec3f.ZERO, Vec3f.ONE, MotionTimeline.SPACE_HAND);

        public BonePose {
            pos = pos == null ? Vec3f.ZERO : pos;
            rot = rot == null ? Vec3f.ZERO : rot;
            scale = MotionTimeline.sanitizeScale(scale);
            space = MotionTimeline.normalizeSpace(space);
        }

        public BonePose(Vec3f pos, Vec3f rot) {
            this(pos, rot, Vec3f.ONE, MotionTimeline.SPACE_HAND);
        }
    }

    public record CameraSample(
            Vec3f offset,
            float yawDelta,
            float pitchDelta,
            float fovDelta,
            float shake,
            float rollDelta) {
        public static final CameraSample ZERO = new CameraSample(Vec3f.ZERO, 0f, 0f, 0f, 0f, 0f);

        public CameraSample {
            offset = offset == null ? Vec3f.ZERO : offset;
            yawDelta = Float.isFinite(yawDelta) ? yawDelta : 0f;
            pitchDelta = Float.isFinite(pitchDelta) ? pitchDelta : 0f;
            fovDelta = Float.isFinite(fovDelta) ? fovDelta : 0f;
            shake = Math.max(0f, Float.isFinite(shake) ? shake : 0f);
            rollDelta = Math.max(-45f, Math.min(45f, Float.isFinite(rollDelta) ? rollDelta : 0f));
        }

        public CameraSample(
                Vec3f offset, float yawDelta, float pitchDelta, float fovDelta, float shake) {
            this(offset, yawDelta, pitchDelta, fovDelta, shake, 0f);
        }
    }

    public record EvaluatedFrame(
            double frame,
            Map<String, BonePose> bones,
            List<TrailEvent> activeTrails,
            List<ParticleEvent> activeParticles,
            List<HitboxEvent> activeHitboxes,
            CameraSample camera,
            boolean hasCameraEffect,
            List<CutinEvent> activeCutins,
            boolean clipHasRootPos,
            boolean clipHasLeftWeapon) {

        public EvaluatedFrame(
                double frame,
                Map<String, BonePose> bones,
                List<TrailEvent> activeTrails,
                List<ParticleEvent> activeParticles,
                List<HitboxEvent> activeHitboxes,
                CameraSample camera,
                boolean hasCameraEffect,
                List<CutinEvent> activeCutins) {
            this(
                    frame,
                    bones,
                    activeTrails,
                    activeParticles,
                    activeHitboxes,
                    camera,
                    hasCameraEffect,
                    activeCutins,
                    hasNonZeroRootPos(bones),
                    hasActiveLeftWeapon(bones));
        }

        public EvaluatedFrame(
                double frame,
                Map<String, BonePose> bones,
                List<TrailEvent> activeTrails,
                List<ParticleEvent> activeParticles,
                List<HitboxEvent> activeHitboxes,
                CameraSample camera,
                boolean hasCameraEffect,
                List<CutinEvent> activeCutins,
                boolean clipHasRootPos) {
            this(
                    frame,
                    bones,
                    activeTrails,
                    activeParticles,
                    activeHitboxes,
                    camera,
                    hasCameraEffect,
                    activeCutins,
                    clipHasRootPos,
                    hasActiveLeftWeapon(bones));
        }

        public boolean hasAnyRootPos() {
            return clipHasRootPos;
        }

        private static boolean hasNonZeroRootPos(Map<String, BonePose> bones) {
            if (bones == null) {
                return false;
            }
            BonePose root = bones.get("root");
            if (root == null) {
                return false;
            }
            Vec3f p = root.pos();
            return Math.abs(p.x()) > 1e-5f
                    || Math.abs(p.y()) > 1e-5f
                    || Math.abs(p.z()) > 1e-5f;
        }

        private static boolean hasActiveLeftWeapon(Map<String, BonePose> bones) {
            if (bones == null) {
                return false;
            }
            BonePose left = bones.get("leftWeapon");
            if (left == null) {
                return false;
            }
            if (MotionTimeline.SPACE_ROOT.equals(left.space())) {
                return true;
            }
            Vec3f p = left.pos();
            Vec3f r = left.rot();
            Vec3f s = left.scale();
            return Math.abs(p.x()) > 1e-5f
                    || Math.abs(p.y()) > 1e-5f
                    || Math.abs(p.z()) > 1e-5f
                    || Math.abs(r.x()) > 1e-5f
                    || Math.abs(r.y()) > 1e-5f
                    || Math.abs(r.z()) > 1e-5f
                    || Math.abs(s.x() - 1.0f) > 1e-5f
                    || Math.abs(s.y() - 1.0f) > 1e-5f
                    || Math.abs(s.z() - 1.0f) > 1e-5f;
        }

        public BonePose bone(String name) {
            return bones.getOrDefault(name, BonePose.ZERO);
        }

        public int hitstopFrames() {
            int max = 0;
            for (HitboxEvent hb : activeHitboxes) {
                if (hb.hitstopFrames() > max) {
                    max = hb.hitstopFrames();
                }
            }
            return max;
        }

        public Optional<CutinEvent> primaryCutin() {
            return activeCutins.isEmpty() ? Optional.empty() : Optional.of(activeCutins.get(0));
        }

        public float timeScale() {
            float scale = 1.0f;
            for (CutinEvent cutin : activeCutins) {
                if (cutin.timeScale() > 0f) {
                    scale = Math.min(scale, cutin.timeScale());
                }
            }
            return scale;
        }
    }

    public static EvaluatedFrame evaluate(MotionTimeline clip, double frame) {
        if (clip == null) {
            throw new IllegalArgumentException("clip must not be null");
        }
        double f = Double.isFinite(frame) ? frame : 0.0;

        Map<String, BonePose> bones = new LinkedHashMap<>();
        for (String boneName : MotionTimeline.BONE_NAMES) {
            bones.put(boneName, evaluateBoneTrack(clip.bones().get(boneName), f));
        }
        for (Map.Entry<String, List<BoneKeyframe>> entry : clip.bones().entrySet()) {
            if (!bones.containsKey(entry.getKey())) {
                bones.put(entry.getKey(), evaluateBoneTrack(entry.getValue(), f));
            }
        }

        List<TrailEvent> activeTrails = filterActiveTrails(clip.trails(), f);
        List<ParticleEvent> activeParticles = filterActiveParticles(clip.particles(), f);
        List<HitboxEvent> activeHitboxes = filterActiveHitboxes(clip.hitboxes(), f);
        List<CutinEvent> activeCutins = filterActiveCutins(clip.cutin(), f);
        List<CameraEvent> activeCam = filterActiveCamera(clip.camera(), f);
        CameraSample cameraSample = evaluateCameraFx(activeCam, f);

        return new EvaluatedFrame(
                f,
                Collections.unmodifiableMap(bones),
                Collections.unmodifiableList(activeTrails),
                Collections.unmodifiableList(activeParticles),
                Collections.unmodifiableList(activeHitboxes),
                cameraSample,
                !activeCam.isEmpty(),
                Collections.unmodifiableList(activeCutins),
                clip.hasAnyRootPos(),
                clip.hasAnyLeftWeapon());
    }

    public static BonePose evaluateBoneTrack(List<BoneKeyframe> keyframes, double frame) {
        if (keyframes == null || keyframes.isEmpty()) {
            return BonePose.ZERO;
        }
        BoneKeyframe first = keyframes.get(0);
        if (frame <= first.frame()) {
            return new BonePose(first.pos(), first.rot(), first.scale(), first.space());
        }
        BoneKeyframe last = keyframes.get(keyframes.size() - 1);
        if (frame >= last.frame()) {
            return new BonePose(last.pos(), last.rot(), last.scale(), last.space());
        }
        for (int i = 0; i < keyframes.size() - 1; i++) {
            BoneKeyframe k0 = keyframes.get(i);
            BoneKeyframe k1 = keyframes.get(i + 1);
            if (frame >= k0.frame() && frame <= k1.frame()) {
                double span = k1.frame() - k0.frame();
                if (span <= 0.0) {
                    return new BonePose(k1.pos(), k1.rot(), k1.scale(), k1.space());
                }
                double u = (frame - k0.frame()) / span;
                Easing ease = k0.ease() != null ? k0.ease() : Easing.LINEAR;
                double e = ease.apply(u);
                String space = u >= 1.0 ? k1.space() : k0.space();
                return new BonePose(
                        Vec3f.lerp(k0.pos(), k1.pos(), e),
                        Vec3f.lerp(k0.rot(), k1.rot(), e),
                        Vec3f.lerp(k0.scale(), k1.scale(), e),
                        space);
            }
        }
        return BonePose.ZERO;
    }

    /**
     * Returns sound events occurring in the half-open interval {@code (prevFrame, curFrame]}.
     * Pass a negative {@code prevFrame} (e.g. {@code -1.0}) to capture frame-0 cues on start.
     */
    public static List<SoundEvent> soundsBetween(
            MotionTimeline clip, double prevFrame, double curFrame) {
        if (clip == null
                || !Double.isFinite(prevFrame)
                || !Double.isFinite(curFrame)
                || curFrame < prevFrame) {
            return List.of();
        }
        List<SoundEvent> fired = new ArrayList<>();
        for (SoundEvent sound : clip.sounds()) {
            double sf = sound.frame();
            if (sf > prevFrame && sf <= curFrame) {
                fired.add(sound);
            }
        }
        return Collections.unmodifiableList(fired);
    }

    private static CameraSample evaluateCameraFx(List<CameraEvent> active, double frame) {
        if (active.isEmpty()) {
            return CameraSample.ZERO;
        }
        double ox = 0.0;
        double oy = 0.0;
        double oz = 0.0;
        double yaw = 0.0;
        double pitch = 0.0;
        double fov = 0.0;
        double shake = 0.0;
        double roll = 0.0;
        for (CameraEvent cam : active) {
            double span = Math.max(1.0, cam.endFrame() - cam.startFrame());
            double u = clamp((frame - cam.startFrame()) / span, 0.0, 1.0);
            double e = cam.ease().apply(u);
            double env = u < 0.85 ? e : e * (1.0 - (u - 0.85) / 0.15);
            ox += cam.offset().x() * env;
            oy += cam.offset().y() * env;
            oz += cam.offset().z() * env;
            yaw += cam.yawDelta() * env;
            pitch += cam.pitchDelta() * env;
            fov += cam.fovDelta() * env;
            shake = Math.max(shake, cam.shake() * (1.0 - u * 0.4));
            roll += cam.rollDelta() * env;
        }
        return new CameraSample(
                new Vec3f((float) ox, (float) oy, (float) oz),
                (float) yaw,
                (float) pitch,
                (float) fov,
                (float) shake,
                (float) clamp(roll, -45.0, 45.0));
    }

    private static List<TrailEvent> filterActiveTrails(List<TrailEvent> list, double frame) {
        List<TrailEvent> out = new ArrayList<>();
        for (TrailEvent item : list) {
            if (frame >= item.startFrame() && frame <= item.endFrame()) {
                out.add(item);
            }
        }
        return out;
    }

    private static List<ParticleEvent> filterActiveParticles(List<ParticleEvent> list, double frame) {
        List<ParticleEvent> out = new ArrayList<>();
        for (ParticleEvent item : list) {
            if (frame >= item.startFrame() && frame <= item.endFrame()) {
                out.add(item);
            }
        }
        return out;
    }

    private static List<HitboxEvent> filterActiveHitboxes(List<HitboxEvent> list, double frame) {
        List<HitboxEvent> out = new ArrayList<>();
        for (HitboxEvent item : list) {
            if (frame >= item.startFrame() && frame <= item.endFrame()) {
                out.add(item);
            }
        }
        return out;
    }

    private static List<CutinEvent> filterActiveCutins(List<CutinEvent> list, double frame) {
        List<CutinEvent> out = new ArrayList<>();
        for (CutinEvent item : list) {
            if (frame >= item.startFrame() && frame <= item.endFrame()) {
                out.add(item);
            }
        }
        return out;
    }

    private static List<CameraEvent> filterActiveCamera(List<CameraEvent> list, double frame) {
        List<CameraEvent> out = new ArrayList<>();
        for (CameraEvent item : list) {
            if (frame >= item.startFrame() && frame <= item.endFrame()) {
                out.add(item);
            }
        }
        return out;
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
