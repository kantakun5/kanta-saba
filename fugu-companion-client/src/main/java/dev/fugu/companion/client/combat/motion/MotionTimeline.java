package dev.fugu.companion.client.combat.motion;

import dev.fugu.companion.client.combat.CombatMotionCodec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Single-source 60fps motion and VFX timeline definition ({@code schemaVersion = 1}).
 */
public record MotionTimeline(
        int schemaVersion,
        String id,
        String name,
        String job,
        int fps,
        int totalFrames,
        String weapon,
        List<Integer> keyFrames,
        Map<String, List<BoneKeyframe>> bones,
        List<TrailEvent> trails,
        List<ParticleEvent> particles,
        List<HitboxEvent> hitboxes,
        List<CameraEvent> camera,
        List<CutinEvent> cutin,
        List<SoundEvent> sounds) {

    public static final int SCHEMA_VERSION = 1;
    public static final int DEFAULT_FPS = 60;
    public static final List<String> BONE_NAMES =
            List.of(
                    "root",
                    "head",
                    "body",
                    "rightArm",
                    "rightForearm",
                    "leftArm",
                    "leftForearm",
                    "rightLeg",
                    "rightShin",
                    "leftLeg",
                    "leftShin",
                    "weapon",
                    "leftWeapon");
    public static final String SPACE_HAND = "hand";
    public static final String SPACE_ROOT = "root";

    public MotionTimeline {
        if (schemaVersion != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported schemaVersion: " + schemaVersion);
        }
        if (!CombatMotionCodec.isValidMotionId(id)) {
            throw new IllegalArgumentException("Invalid motion id: " + id);
        }
        if (totalFrames <= 0) {
            throw new IllegalArgumentException("totalFrames must be > 0: " + totalFrames);
        }
        name = nonNull(name);
        job = nonNull(job);
        fps = fps <= 0 ? DEFAULT_FPS : fps;
        weapon = nonNull(weapon);
        keyFrames = keyFrames == null ? List.of() : List.copyOf(keyFrames);
        bones = normalizeBones(bones);
        trails = trails == null ? List.of() : List.copyOf(trails);
        particles = particles == null ? List.of() : List.copyOf(particles);
        hitboxes = hitboxes == null ? List.of() : List.copyOf(hitboxes);
        camera = camera == null ? List.of() : List.copyOf(camera);
        cutin = cutin == null ? List.of() : List.copyOf(cutin);
        sounds = sortSounds(sounds);
    }

    /**
     * Returns {@code true} if any keyframe on the {@code root} bone track carries a non-zero
     * translation, matching Web Studio's {@code motionHasAnyRootPos} for clip-wide V1
     * {@code body.pos} fallback parity.
     */
    public boolean hasAnyRootPos() {
        List<BoneKeyframe> rootTrack = bones.get("root");
        if (rootTrack == null || rootTrack.isEmpty()) {
            return false;
        }
        for (BoneKeyframe kf : rootTrack) {
            Vec3f p = kf.pos();
            if (Math.abs(p.x()) > 1e-5f
                    || Math.abs(p.y()) > 1e-5f
                    || Math.abs(p.z()) > 1e-5f) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns {@code true} if any keyframe on the {@code leftWeapon} bone track carries a
     * non-identity transform or {@code space="root"}, keeping off-hand virtual gear visible across
     * start/recovery {@code [0,0,0]} keyframes without pop-in/out.
     */
    public boolean hasAnyLeftWeapon() {
        List<BoneKeyframe> leftTrack = bones.get("leftWeapon");
        if (leftTrack == null || leftTrack.isEmpty()) {
            return false;
        }
        for (BoneKeyframe kf : leftTrack) {
            if (SPACE_ROOT.equals(kf.space())) {
                return true;
            }
            Vec3f p = kf.pos();
            Vec3f r = kf.rot();
            Vec3f s = kf.scale();
            if (Math.abs(p.x()) > 1e-5f
                    || Math.abs(p.y()) > 1e-5f
                    || Math.abs(p.z()) > 1e-5f
                    || Math.abs(r.x()) > 1e-5f
                    || Math.abs(r.y()) > 1e-5f
                    || Math.abs(r.z()) > 1e-5f
                    || Math.abs(s.x() - 1.0f) > 1e-5f
                    || Math.abs(s.y() - 1.0f) > 1e-5f
                    || Math.abs(s.z() - 1.0f) > 1e-5f) {
                return true;
            }
        }
        return false;
    }

    public record Vec3f(float x, float y, float z) {
        public static final Vec3f ZERO = new Vec3f(0f, 0f, 0f);
        public static final Vec3f ONE = new Vec3f(1f, 1f, 1f);

        public Vec3f {
            x = finiteOrZero(x);
            y = finiteOrZero(y);
            z = finiteOrZero(z);
        }

        public static Vec3f lerp(Vec3f a, Vec3f b, double t) {
            Vec3f va = a == null ? ZERO : a;
            Vec3f vb = b == null ? ZERO : b;
            float ft = (float) t;
            return new Vec3f(
                    va.x + (vb.x - va.x) * ft,
                    va.y + (vb.y - va.y) * ft,
                    va.z + (vb.z - va.z) * ft);
        }
    }

    public enum Easing {
        LINEAR("linear"),
        EASE_IN_QUAD("easeInQuad"),
        EASE_OUT_QUAD("easeOutQuad"),
        EASE_IN_OUT_CUBIC("easeInOutCubic"),
        EASE_OUT_CUBIC("easeOutCubic"),
        EASE_IN_EXPO("easeInExpo"),
        EASE_OUT_EXPO("easeOutExpo"),
        EASE_OUT_BACK("easeOutBack"),
        EASE_IN_OUT_BACK("easeInOutBack"),
        STEP("step"),
        EASE_IN_CUBIC("easeInCubic"),
        EASE_IN_QUART("easeInQuart"),
        EASE_OUT_QUART("easeOutQuart"),
        EASE_IN_BACK("easeInBack"),
        EASE_IN_OUT_EXPO("easeInOutExpo"),
        EASE_OUT_ELASTIC("easeOutElastic"),
        SNAP_OUT("snapOut");

        private final String jsonName;

        Easing(String jsonName) {
            this.jsonName = jsonName;
        }

        public String jsonName() {
            return jsonName;
        }

        public double apply(double t) {
            double x = Math.max(0.0, Math.min(1.0, Double.isFinite(t) ? t : 0.0));
            return switch (this) {
                case EASE_IN_QUAD -> x * x;
                case EASE_OUT_QUAD -> 1.0 - (1.0 - x) * (1.0 - x);
                case EASE_IN_CUBIC -> x * x * x;
                case EASE_IN_OUT_CUBIC ->
                        x < 0.5
                                ? 4.0 * x * x * x
                                : 1.0 - Math.pow(-2.0 * x + 2.0, 3.0) / 2.0;
                case EASE_OUT_CUBIC -> 1.0 - Math.pow(1.0 - x, 3.0);
                case EASE_IN_QUART -> x * x * x * x;
                case EASE_OUT_QUART -> 1.0 - Math.pow(1.0 - x, 4.0);
                case EASE_IN_EXPO -> x <= 0.0 ? 0.0 : Math.pow(2.0, 10.0 * (x - 1.0));
                case EASE_OUT_EXPO -> x >= 1.0 ? 1.0 : 1.0 - Math.pow(2.0, -10.0 * x);
                case EASE_IN_OUT_EXPO ->
                        x <= 0.0
                                ? 0.0
                                : x >= 1.0
                                        ? 1.0
                                        : x < 0.5
                                                ? Math.pow(2.0, 20.0 * x - 10.0) / 2.0
                                                : (2.0 - Math.pow(2.0, -20.0 * x + 10.0)) / 2.0;
                case EASE_IN_BACK -> {
                    double c1 = 1.70158;
                    double c3 = c1 + 1.0;
                    yield c3 * x * x * x - c1 * x * x;
                }
                case EASE_OUT_BACK -> {
                    double c1 = 1.70158;
                    double c3 = c1 + 1.0;
                    yield 1.0 + c3 * Math.pow(x - 1.0, 3.0) + c1 * Math.pow(x - 1.0, 2.0);
                }
                case EASE_IN_OUT_BACK -> {
                    double c1 = 1.70158;
                    double c2 = c1 * 1.525;
                    yield x < 0.5
                            ? (Math.pow(2.0 * x, 2.0) * ((c2 + 1.0) * 2.0 * x - c2)) / 2.0
                            : (Math.pow(2.0 * x - 2.0, 2.0) * ((c2 + 1.0) * (x * 2.0 - 2.0) + c2)
                                            + 2.0)
                                    / 2.0;
                }
                case EASE_OUT_ELASTIC ->
                        x <= 0.0
                                ? 0.0
                                : x >= 1.0
                                        ? 1.0
                                        : Math.pow(2.0, -10.0 * x)
                                                        * Math.sin(
                                                                (x * 10.0 - 0.75)
                                                                        * ((2.0 * Math.PI) / 3.0))
                                                + 1.0;
                case SNAP_OUT -> 1.0 - Math.pow(1.0 - x, 5.0);
                case STEP -> x >= 1.0 ? 1.0 : 0.0;
                case LINEAR -> x;
            };
        }

        public static Easing fromString(String raw) {
            if (raw == null || raw.isBlank()) {
                return LINEAR;
            }
            String trimmed = raw.trim();
            for (Easing e : values()) {
                if (e.jsonName.equalsIgnoreCase(trimmed) || e.name().equalsIgnoreCase(trimmed)) {
                    return e;
                }
            }
            return switch (trimmed.toLowerCase(Locale.ROOT)) {
                case "ease_in_quad" -> EASE_IN_QUAD;
                case "ease_out_quad" -> EASE_OUT_QUAD;
                case "ease_in_cubic" -> EASE_IN_CUBIC;
                case "ease_in_out_cubic" -> EASE_IN_OUT_CUBIC;
                case "ease_out_cubic" -> EASE_OUT_CUBIC;
                case "ease_in_quart" -> EASE_IN_QUART;
                case "ease_out_quart" -> EASE_OUT_QUART;
                case "ease_in_expo" -> EASE_IN_EXPO;
                case "ease_out_expo" -> EASE_OUT_EXPO;
                case "ease_in_out_expo" -> EASE_IN_OUT_EXPO;
                case "ease_in_back" -> EASE_IN_BACK;
                case "ease_out_back" -> EASE_OUT_BACK;
                case "ease_in_out_back" -> EASE_IN_OUT_BACK;
                case "ease_out_elastic" -> EASE_OUT_ELASTIC;
                case "snap_out" -> SNAP_OUT;
                default -> LINEAR;
            };
        }
    }

    public record BoneKeyframe(
            double frame, Vec3f pos, Vec3f rot, Easing ease, Vec3f scale, String space) {
        public BoneKeyframe {
            frame = finiteOrZero(frame);
            pos = pos == null ? Vec3f.ZERO : pos;
            rot = rot == null ? Vec3f.ZERO : rot;
            ease = ease == null ? Easing.LINEAR : ease;
            scale = sanitizeScale(scale);
            space = normalizeSpace(space);
        }

        public BoneKeyframe(double frame, Vec3f pos, Vec3f rot, Easing ease) {
            this(frame, pos, rot, ease, Vec3f.ONE, SPACE_HAND);
        }
    }

    public record TrailEvent(
            String id,
            double startFrame,
            double endFrame,
            float width,
            String color,
            String glow,
            int pixelDensity,
            String anchor,
            float arcDeg,
            float tiltDeg,
            float rollDeg,
            String style,
            float radiusScale) {
        public TrailEvent {
            id = nonNull(id);
            startFrame = finiteOrZero(startFrame);
            endFrame = finiteOrZero(endFrame);
            width = finiteOrDefault(width, 0.35f);
            color = defaultIfBlank(color, "#38BDF8");
            glow = defaultIfBlank(glow, "#E0F7FF");
            pixelDensity = Math.max(1, pixelDensity);
            anchor = defaultIfBlank(anchor, "weapon");
            arcDeg = finiteOrDefault(arcDeg, 90f);
            tiltDeg = Float.isFinite(tiltDeg) ? Math.max(-90f, Math.min(90f, tiltDeg)) : Float.NaN;
            rollDeg = Math.max(-180f, Math.min(180f, finiteOrZero(rollDeg)));
            style = normalizeTrailStyle(style);
            radiusScale = Math.max(0.5f, Math.min(2.2f, finiteOrDefault(radiusScale, 1.0f)));
        }

        public TrailEvent(
                String id,
                double startFrame,
                double endFrame,
                float width,
                String color,
                String glow,
                int pixelDensity,
                String anchor,
                float arcDeg) {
            this(
                    id,
                    startFrame,
                    endFrame,
                    width,
                    color,
                    glow,
                    pixelDensity,
                    anchor,
                    arcDeg,
                    Float.NaN,
                    0f,
                    "crescent",
                    1.0f);
        }

        private static String normalizeTrailStyle(String raw) {
            if (raw == null || raw.isBlank()) {
                return "crescent";
            }
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            return switch (norm) {
                case "crescent", "ribbon", "ring", "thrust", "helix", "dome", "grid", "rain_bars" ->
                        norm;
                default -> "crescent";
            };
        }
    }

    public record ParticleEvent(
            String id,
            double startFrame,
            double endFrame,
            String kind,
            String anchor,
            Vec3f offset,
            int count,
            float speed,
            float size,
            String color,
            float gravity) {
        public ParticleEvent {
            id = nonNull(id);
            startFrame = finiteOrZero(startFrame);
            endFrame = finiteOrZero(endFrame);
            kind = defaultIfBlank(kind, "pixel_spark");
            anchor = defaultIfBlank(anchor, "weapon");
            offset = offset == null ? Vec3f.ZERO : offset;
            count = Math.max(0, count);
            speed = finiteOrDefault(speed, 1.0f);
            size = finiteOrDefault(size, 0.1f);
            color = defaultIfBlank(color, "#FFFFFF");
            gravity = finiteOrZero(gravity);
        }
    }

    public record HitboxEvent(
            String id,
            double startFrame,
            double endFrame,
            String shape,
            Vec3f offset,
            Vec3f size,
            int hitstopFrames) {
        public HitboxEvent {
            id = nonNull(id);
            startFrame = finiteOrZero(startFrame);
            endFrame = finiteOrZero(endFrame);
            shape = defaultIfBlank(shape, "box");
            offset = offset == null ? Vec3f.ZERO : offset;
            size = size == null ? Vec3f.ONE : size;
            hitstopFrames = Math.max(0, hitstopFrames);
        }
    }

    public record CameraEvent(
            String id,
            double startFrame,
            double endFrame,
            Vec3f offset,
            float yawDelta,
            float pitchDelta,
            float fovDelta,
            float shake,
            Easing ease,
            float rollDelta) {
        public CameraEvent {
            id = nonNull(id);
            startFrame = finiteOrZero(startFrame);
            endFrame = finiteOrZero(endFrame);
            offset = offset == null ? Vec3f.ZERO : offset;
            yawDelta = finiteOrZero(yawDelta);
            pitchDelta = finiteOrZero(pitchDelta);
            fovDelta = finiteOrZero(fovDelta);
            shake = Math.max(0f, finiteOrZero(shake));
            ease = ease == null ? Easing.EASE_IN_OUT_CUBIC : ease;
            rollDelta = Math.max(-45f, Math.min(45f, finiteOrZero(rollDelta)));
        }

        public CameraEvent(
                String id,
                double startFrame,
                double endFrame,
                Vec3f offset,
                float yawDelta,
                float pitchDelta,
                float fovDelta,
                float shake,
                Easing ease) {
            this(id, startFrame, endFrame, offset, yawDelta, pitchDelta, fovDelta, shake, ease, 0f);
        }
    }

    public record CutinEvent(
            String id,
            double startFrame,
            double endFrame,
            String title,
            String subtitle,
            float barRatio,
            String accentColor,
            float timeScale,
            String cameraMode) {
        public CutinEvent {
            id = nonNull(id);
            startFrame = finiteOrZero(startFrame);
            endFrame = finiteOrZero(endFrame);
            title = nonNull(title);
            subtitle = nonNull(subtitle);
            barRatio = finiteOrDefault(barRatio, 0.14f);
            accentColor = defaultIfBlank(accentColor, "#FFB830");
            timeScale = finiteOrDefault(timeScale, 1.0f);
            cameraMode = cameraMode == null ? "" : cameraMode.trim();
        }
    }

    public record SoundEvent(
            String id, double frame, String sound, float pitch, float volume) {
        public SoundEvent {
            id = nonNull(id);
            frame = finiteOrZero(frame);
            sound = nonNull(sound);
            pitch = finiteOrDefault(pitch, 1.0f);
            volume = finiteOrDefault(volume, 1.0f);
        }
    }

    private static Map<String, List<BoneKeyframe>> normalizeBones(Map<String, List<BoneKeyframe>> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, List<BoneKeyframe>> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<BoneKeyframe>> entry : raw.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank() || entry.getValue() == null) {
                continue;
            }
            List<BoneKeyframe> copy = new ArrayList<>(entry.getValue());
            copy.sort(Comparator.comparingDouble(BoneKeyframe::frame));
            out.put(entry.getKey(), Collections.unmodifiableList(copy));
        }
        return Collections.unmodifiableMap(out);
    }

    private static List<SoundEvent> sortSounds(List<SoundEvent> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<SoundEvent> copy = new ArrayList<>(raw);
        copy.sort(Comparator.comparingDouble(SoundEvent::frame));
        return Collections.unmodifiableList(copy);
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static String defaultIfBlank(String s, String fallback) {
        return (s == null || s.isBlank()) ? fallback : s;
    }

    private static float finiteOrZero(float v) {
        return Float.isFinite(v) ? v : 0f;
    }

    private static double finiteOrZero(double v) {
        return Double.isFinite(v) ? v : 0.0;
    }

    private static float finiteOrDefault(float v, float fallback) {
        return Float.isFinite(v) ? v : fallback;
    }

    public static String normalizeSpace(String space) {
        if (space == null) {
            return SPACE_HAND;
        }
        return SPACE_ROOT.equalsIgnoreCase(space.trim()) ? SPACE_ROOT : SPACE_HAND;
    }

    static Vec3f sanitizeScale(Vec3f scale) {
        if (scale == null) {
            return Vec3f.ONE;
        }
        return new Vec3f(
                clampScaleComponent(scale.x()),
                clampScaleComponent(scale.y()),
                clampScaleComponent(scale.z()));
    }

    private static float clampScaleComponent(float v) {
        float f = Float.isFinite(v) ? v : 1.0f;
        return Math.max(0.1f, Math.min(4.0f, f));
    }
}
