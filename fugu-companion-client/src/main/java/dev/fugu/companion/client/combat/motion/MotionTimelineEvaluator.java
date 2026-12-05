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

    public record BonePose(Vec3f pos, Vec3f rot) {
        public static final BonePose ZERO = new BonePose(Vec3f.ZERO, Vec3f.ZERO);

        public BonePose {
            pos = pos == null ? Vec3f.ZERO : pos;
            rot = rot == null ? Vec3f.ZERO : rot;
        }
    }

    public record CameraSample(
            Vec3f offset, float yawDelta, float pitchDelta, float fovDelta, float shake) {
        public static final CameraSample ZERO = new CameraSample(Vec3f.ZERO, 0f, 0f, 0f, 0f);

        public CameraSample {
            offset = offset == null ? Vec3f.ZERO : offset;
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
            List<CutinEvent> activeCutins) {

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
                Collections.unmodifiableList(activeCutins));
    }

    public static BonePose evaluateBoneTrack(List<BoneKeyframe> keyframes, double frame) {
        if (keyframes == null || keyframes.isEmpty()) {
            return BonePose.ZERO;
        }
        BoneKeyframe first = keyframes.get(0);
        if (frame <= first.frame()) {
            return new BonePose(first.pos(), first.rot());
        }
        BoneKeyframe last = keyframes.get(keyframes.size() - 1);
        if (frame >= last.frame()) {
            return new BonePose(last.pos(), last.rot());
        }
        for (int i = 0; i < keyframes.size() - 1; i++) {
            BoneKeyframe k0 = keyframes.get(i);
            BoneKeyframe k1 = keyframes.get(i + 1);
            if (frame >= k0.frame() && frame <= k1.frame()) {
                double span = k1.frame() - k0.frame();
                if (span <= 0.0) {
                    return new BonePose(k1.pos(), k1.rot());
                }
                double u = (frame - k0.frame()) / span;
                Easing ease = k0.ease() != null ? k0.ease() : Easing.LINEAR;
                double e = ease.apply(u);
                return new BonePose(
                        Vec3f.lerp(k0.pos(), k1.pos(), e),
                        Vec3f.lerp(k0.rot(), k1.rot(), e));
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
        }
        return new CameraSample(
                new Vec3f((float) ox, (float) oy, (float) oz),
                (float) yaw,
                (float) pitch,
                (float) fov,
                (float) shake);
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
