package dev.fugu.companion.client.combat.motion;

import dev.fugu.companion.client.combat.CombatMotionCodec;
import dev.fugu.companion.client.combat.motion.MotionTimeline.BoneKeyframe;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CameraEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Easing;
import dev.fugu.companion.client.combat.motion.MotionTimeline.HitboxEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.ParticleEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.SoundEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.TrailEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java zero-dependency parser and serializer for {@link MotionTimeline} JSON ({@code schemaVersion = 1}).
 */
public final class MotionTimelineJson {
    private MotionTimelineJson() {}

    public static MotionTimeline parse(Path path) throws IOException {
        if (path == null) {
            throw new IllegalArgumentException("path must not be null");
        }
        String json = Files.readString(path, StandardCharsets.UTF_8);
        return parse(json);
    }

    public static MotionTimeline parse(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("motion JSON must not be blank");
        }
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new IllegalArgumentException("motion JSON root must be an object");
        }
        int schemaVersion = requireExactInt(root.get("schemaVersion"), "schemaVersion");
        if (schemaVersion != MotionTimeline.SCHEMA_VERSION) {
            throw new IllegalArgumentException("unsupported schemaVersion: " + schemaVersion);
        }
        String id = requireString(root.get("id"), "id");
        if (!CombatMotionCodec.isValidMotionId(id)) {
            throw new IllegalArgumentException("invalid motion id: " + id);
        }
        int totalFrames = requireExactInt(root.get("totalFrames"), "totalFrames");
        if (totalFrames <= 0) {
            throw new IllegalArgumentException("totalFrames must be > 0: " + totalFrames);
        }
        int fps = asInt(root.get("fps"), MotionTimeline.DEFAULT_FPS);
        if (fps <= 0) {
            fps = MotionTimeline.DEFAULT_FPS;
        }
        return new MotionTimeline(
                schemaVersion,
                id,
                asString(root.get("name")),
                asString(root.get("job")),
                fps,
                totalFrames,
                asString(root.get("weapon")),
                parseKeyFrames(root.get("keyFrames"), totalFrames),
                parseBones(root.get("bones")),
                parseTrails(root.get("trails")),
                parseParticles(root.get("particles")),
                parseHitboxes(root.get("hitboxes")),
                parseCamera(root.get("camera")),
                parseCutins(root.get("cutin")),
                parseSounds(root.get("sounds")));
    }

    public static String toJson(MotionTimeline timeline) {
        if (timeline == null) {
            throw new IllegalArgumentException("timeline must not be null");
        }
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\n");
        appendField(sb, 1, "schemaVersion", timeline.schemaVersion(), true);
        appendStringField(sb, 1, "id", timeline.id(), true);
        appendStringField(sb, 1, "name", timeline.name(), true);
        appendStringField(sb, 1, "job", timeline.job(), true);
        appendField(sb, 1, "fps", timeline.fps(), true);
        appendField(sb, 1, "totalFrames", timeline.totalFrames(), true);
        appendStringField(sb, 1, "weapon", timeline.weapon(), true);

        indent(sb, 1).append("\"keyFrames\": [");
        for (int i = 0; i < timeline.keyFrames().size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(timeline.keyFrames().get(i));
        }
        sb.append("],\n");

        writeBones(sb, timeline.bones());
        writeTrails(sb, timeline.trails());
        writeParticles(sb, timeline.particles());
        writeHitboxes(sb, timeline.hitboxes());
        writeCamera(sb, timeline.camera());
        writeCutins(sb, timeline.cutin());
        writeSounds(sb, timeline.sounds());
        sb.append("}\n");
        return sb.toString();
    }

    private static void writeBones(StringBuilder sb, Map<String, List<BoneKeyframe>> bones) {
        indent(sb, 1).append("\"bones\": {");
        if (bones.isEmpty()) {
            sb.append("},\n");
            return;
        }
        sb.append("\n");
        int bIdx = 0;
        for (Map.Entry<String, List<BoneKeyframe>> entry : bones.entrySet()) {
            indent(sb, 2).append(quote(entry.getKey())).append(": [");
            List<BoneKeyframe> kfs = entry.getValue();
            if (!kfs.isEmpty()) {
                sb.append("\n");
                for (int i = 0; i < kfs.size(); i++) {
                    BoneKeyframe kf = kfs.get(i);
                    indent(sb, 3).append("{ \"frame\": ").append(formatNumber(kf.frame()));
                    sb.append(", \"pos\": ");
                    appendVec3(sb, kf.pos());
                    sb.append(", \"rot\": ");
                    appendVec3(sb, kf.rot());
                    sb.append(", \"ease\": ").append(quote(kf.ease().jsonName()));
                    Vec3f sc = kf.scale();
                    if (Math.abs(sc.x() - 1.0f) > 1e-4f
                            || Math.abs(sc.y() - 1.0f) > 1e-4f
                            || Math.abs(sc.z() - 1.0f) > 1e-4f) {
                        sb.append(", \"scale\": ");
                        appendVec3(sb, sc);
                    }
                    if (MotionTimeline.SPACE_ROOT.equals(kf.space())) {
                        sb.append(", \"space\": ").append(quote(kf.space()));
                    }
                    sb.append(" }");
                    if (i + 1 < kfs.size()) sb.append(',');
                    sb.append("\n");
                }
                indent(sb, 2);
            }
            sb.append(']');
            if (++bIdx < bones.size()) sb.append(',');
            sb.append("\n");
        }
        indent(sb, 1).append("},\n");
    }

    private static void writeTrails(StringBuilder sb, List<TrailEvent> trails) {
        indent(sb, 1).append("\"trails\": [");
        if (!trails.isEmpty()) {
            sb.append("\n");
            for (int i = 0; i < trails.size(); i++) {
                TrailEvent t = trails.get(i);
                indent(sb, 2).append("{\n");
                appendStringField(sb, 3, "id", t.id(), true);
                appendNumField(sb, 3, "startFrame", t.startFrame(), true);
                appendNumField(sb, 3, "endFrame", t.endFrame(), true);
                appendNumField(sb, 3, "width", t.width(), true);
                appendStringField(sb, 3, "color", t.color(), true);
                appendStringField(sb, 3, "glow", t.glow(), true);
                appendField(sb, 3, "pixelDensity", t.pixelDensity(), true);
                appendStringField(sb, 3, "anchor", t.anchor(), true);
                boolean hasTilt = Float.isFinite(t.tiltDeg());
                boolean hasRoll = Math.abs(t.rollDeg()) > 1e-5f;
                boolean hasStyle = !"crescent".equals(t.style());
                boolean hasRadius = Math.abs(t.radiusScale() - 1.0f) > 1e-5f;
                appendNumField(
                        sb, 3, "arcDeg", t.arcDeg(), hasTilt || hasRoll || hasStyle || hasRadius);
                if (hasTilt) {
                    appendNumField(sb, 3, "tiltDeg", t.tiltDeg(), hasRoll || hasStyle || hasRadius);
                }
                if (hasRoll) {
                    appendNumField(sb, 3, "rollDeg", t.rollDeg(), hasStyle || hasRadius);
                }
                if (hasStyle) {
                    appendStringField(sb, 3, "style", t.style(), hasRadius);
                }
                if (hasRadius) {
                    appendNumField(sb, 3, "radiusScale", t.radiusScale(), false);
                }
                indent(sb, 2).append('}');
                if (i + 1 < trails.size()) sb.append(',');
                sb.append("\n");
            }
            indent(sb, 1);
        }
        sb.append("],\n");
    }

    private static void writeParticles(StringBuilder sb, List<ParticleEvent> particles) {
        indent(sb, 1).append("\"particles\": [");
        if (!particles.isEmpty()) {
            sb.append("\n");
            for (int i = 0; i < particles.size(); i++) {
                ParticleEvent p = particles.get(i);
                indent(sb, 2).append("{\n");
                appendStringField(sb, 3, "id", p.id(), true);
                appendNumField(sb, 3, "startFrame", p.startFrame(), true);
                appendNumField(sb, 3, "endFrame", p.endFrame(), true);
                appendStringField(sb, 3, "kind", p.kind(), true);
                appendStringField(sb, 3, "anchor", p.anchor(), true);
                indent(sb, 3).append("\"offset\": ");
                appendVec3(sb, p.offset());
                sb.append(",\n");
                appendField(sb, 3, "count", p.count(), true);
                appendNumField(sb, 3, "speed", p.speed(), true);
                appendNumField(sb, 3, "size", p.size(), true);
                appendStringField(sb, 3, "color", p.color(), true);
                appendNumField(sb, 3, "gravity", p.gravity(), false);
                indent(sb, 2).append('}');
                if (i + 1 < particles.size()) sb.append(',');
                sb.append("\n");
            }
            indent(sb, 1);
        }
        sb.append("],\n");
    }

    private static void writeHitboxes(StringBuilder sb, List<HitboxEvent> hitboxes) {
        indent(sb, 1).append("\"hitboxes\": [");
        if (!hitboxes.isEmpty()) {
            sb.append("\n");
            for (int i = 0; i < hitboxes.size(); i++) {
                HitboxEvent h = hitboxes.get(i);
                indent(sb, 2).append("{\n");
                appendStringField(sb, 3, "id", h.id(), true);
                appendNumField(sb, 3, "startFrame", h.startFrame(), true);
                appendNumField(sb, 3, "endFrame", h.endFrame(), true);
                appendStringField(sb, 3, "shape", h.shape(), true);
                indent(sb, 3).append("\"offset\": ");
                appendVec3(sb, h.offset());
                sb.append(",\n");
                indent(sb, 3).append("\"size\": ");
                appendVec3(sb, h.size());
                sb.append(",\n");
                appendField(sb, 3, "hitstopFrames", h.hitstopFrames(), false);
                indent(sb, 2).append('}');
                if (i + 1 < hitboxes.size()) sb.append(',');
                sb.append("\n");
            }
            indent(sb, 1);
        }
        sb.append("],\n");
    }

    private static void writeCamera(StringBuilder sb, List<CameraEvent> camera) {
        indent(sb, 1).append("\"camera\": [");
        if (!camera.isEmpty()) {
            sb.append("\n");
            for (int i = 0; i < camera.size(); i++) {
                CameraEvent c = camera.get(i);
                indent(sb, 2).append("{\n");
                appendStringField(sb, 3, "id", c.id(), true);
                appendNumField(sb, 3, "startFrame", c.startFrame(), true);
                appendNumField(sb, 3, "endFrame", c.endFrame(), true);
                indent(sb, 3).append("\"offset\": ");
                appendVec3(sb, c.offset());
                sb.append(",\n");
                appendNumField(sb, 3, "yawDelta", c.yawDelta(), true);
                appendNumField(sb, 3, "pitchDelta", c.pitchDelta(), true);
                appendNumField(sb, 3, "fovDelta", c.fovDelta(), true);
                appendNumField(sb, 3, "shake", c.shake(), true);
                boolean hasRoll = Math.abs(c.rollDelta()) > 1e-4f;
                appendStringField(sb, 3, "ease", c.ease().jsonName(), hasRoll);
                if (hasRoll) {
                    appendNumField(sb, 3, "rollDelta", c.rollDelta(), false);
                }
                indent(sb, 2).append('}');
                if (i + 1 < camera.size()) sb.append(',');
                sb.append("\n");
            }
            indent(sb, 1);
        }
        sb.append("],\n");
    }

    private static void writeCutins(StringBuilder sb, List<CutinEvent> cutins) {
        indent(sb, 1).append("\"cutin\": [");
        if (!cutins.isEmpty()) {
            sb.append("\n");
            for (int i = 0; i < cutins.size(); i++) {
                CutinEvent c = cutins.get(i);
                indent(sb, 2).append("{\n");
                appendStringField(sb, 3, "id", c.id(), true);
                appendNumField(sb, 3, "startFrame", c.startFrame(), true);
                appendNumField(sb, 3, "endFrame", c.endFrame(), true);
                appendStringField(sb, 3, "title", c.title(), true);
                appendStringField(sb, 3, "subtitle", c.subtitle(), true);
                appendNumField(sb, 3, "barRatio", c.barRatio(), true);
                appendStringField(sb, 3, "accentColor", c.accentColor(), true);
                appendNumField(sb, 3, "timeScale", c.timeScale(), true);
                appendStringField(sb, 3, "cameraMode", c.cameraMode(), false);
                indent(sb, 2).append('}');
                if (i + 1 < cutins.size()) sb.append(',');
                sb.append("\n");
            }
            indent(sb, 1);
        }
        sb.append("],\n");
    }

    private static void writeSounds(StringBuilder sb, List<SoundEvent> sounds) {
        indent(sb, 1).append("\"sounds\": [");
        if (!sounds.isEmpty()) {
            sb.append("\n");
            for (int i = 0; i < sounds.size(); i++) {
                SoundEvent s = sounds.get(i);
                indent(sb, 2).append("{ ");
                sb.append("\"id\": ").append(quote(s.id())).append(", ");
                sb.append("\"frame\": ").append(formatNumber(s.frame())).append(", ");
                sb.append("\"sound\": ").append(quote(s.sound())).append(", ");
                sb.append("\"pitch\": ").append(formatNumber(s.pitch())).append(", ");
                sb.append("\"volume\": ").append(formatNumber(s.volume())).append(" }");
                if (i + 1 < sounds.size()) sb.append(',');
                sb.append("\n");
            }
            indent(sb, 1);
        }
        sb.append("]\n");
    }

    private static void appendVec3(StringBuilder sb, Vec3f v) {
        sb.append('[')
                .append(formatNumber(v.x()))
                .append(", ")
                .append(formatNumber(v.y()))
                .append(", ")
                .append(formatNumber(v.z()))
                .append(']');
    }

    private static void appendField(StringBuilder sb, int level, String key, int value, boolean comma) {
        indent(sb, level).append(quote(key)).append(": ").append(value);
        if (comma) sb.append(',');
        sb.append("\n");
    }

    private static void appendNumField(StringBuilder sb, int level, String key, double value, boolean comma) {
        indent(sb, level).append(quote(key)).append(": ").append(formatNumber(value));
        if (comma) sb.append(',');
        sb.append("\n");
    }

    private static void appendStringField(StringBuilder sb, int level, String key, String value, boolean comma) {
        indent(sb, level).append(quote(key)).append(": ").append(quote(value));
        if (comma) sb.append(',');
        sb.append("\n");
    }

    private static StringBuilder indent(StringBuilder sb, int level) {
        for (int i = 0; i < level; i++) {
            sb.append("  ");
        }
        return sb;
    }

    private static String formatNumber(double d) {
        if (!Double.isFinite(d)) {
            return "0";
        }
        double clean = d == 0.0 ? 0.0 : d;
        long rounded = Math.round(clean);
        if (Math.abs(clean - rounded) < 1e-9 && Math.abs(clean) < 1e12) {
            return Long.toString(rounded);
        }
        return Double.toString(clean);
    }

    private static String formatNumber(float f) {
        if (!Float.isFinite(f)) {
            return "0";
        }
        float clean = f == 0.0f ? 0.0f : f;
        int rounded = Math.round(clean);
        if (Math.abs(clean - rounded) < 1e-6f) {
            return Integer.toString(rounded);
        }
        return Float.toString(clean);
    }

    private static String quote(String s) {
        StringBuilder out = new StringBuilder(s.length() + 4);
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
        return out.toString();
    }

    private static List<Integer> parseKeyFrames(Object raw, int totalFrames) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<Integer> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Number n) {
                double d = n.doubleValue();
                if (!Double.isFinite(d)) {
                    continue;
                }
                int clamped;
                if (d <= 0.0) {
                    clamped = 0;
                } else if (d >= totalFrames) {
                    clamped = totalFrames;
                } else {
                    clamped = n.intValue();
                }
                if (!out.contains(clamped)) {
                    out.add(clamped);
                }
            }
        }
        return out;
    }

    private static Map<String, List<BoneKeyframe>> parseBones(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, List<BoneKeyframe>> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String boneName) || !(entry.getValue() instanceof List<?> kfs)) {
                continue;
            }
            List<BoneKeyframe> parsedKfs = new ArrayList<>(kfs.size());
            for (Object kfObj : kfs) {
                if (kfObj instanceof Map<?, ?> m) {
                    parsedKfs.add(new BoneKeyframe(
                            asDouble(m.get("frame"), 0.0),
                            asVec3f(m.get("pos"), Vec3f.ZERO),
                            asVec3f(m.get("rot"), Vec3f.ZERO),
                            Easing.fromString(asString(m.get("ease"))),
                            asVec3f(m.get("scale"), Vec3f.ONE),
                            asString(m.get("space"))));
                }
            }
            out.put(boneName, parsedKfs);
        }
        return out;
    }

    private static List<TrailEvent> parseTrails(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<TrailEvent> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                out.add(new TrailEvent(
                        asString(m.get("id")),
                        asDouble(m.get("startFrame"), 0.0),
                        asDouble(m.get("endFrame"), 0.0),
                        asFloat(m.get("width"), 0.35f),
                        asString(m.get("color")),
                        asString(m.get("glow")),
                        asInt(m.get("pixelDensity"), 8),
                        asString(m.get("anchor")),
                        asFloat(m.get("arcDeg"), 90f),
                        asFloat(m.get("tiltDeg"), Float.NaN),
                        asFloat(m.get("rollDeg"), 0f),
                        asString(m.get("style")),
                        asFloat(m.get("radiusScale"), 1.0f)));
            }
        }
        return out;
    }

    private static List<ParticleEvent> parseParticles(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<ParticleEvent> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                out.add(new ParticleEvent(
                        asString(m.get("id")),
                        asDouble(m.get("startFrame"), 0.0),
                        asDouble(m.get("endFrame"), 0.0),
                        asString(m.get("kind")),
                        asString(m.get("anchor")),
                        asVec3f(m.get("offset"), Vec3f.ZERO),
                        asInt(m.get("count"), 12),
                        asFloat(m.get("speed"), 1.5f),
                        asFloat(m.get("size"), 0.12f),
                        asString(m.get("color")),
                        asFloat(m.get("gravity"), 0.0f)));
            }
        }
        return out;
    }

    private static List<HitboxEvent> parseHitboxes(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<HitboxEvent> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                out.add(new HitboxEvent(
                        asString(m.get("id")),
                        asDouble(m.get("startFrame"), 0.0),
                        asDouble(m.get("endFrame"), 0.0),
                        asString(m.get("shape")),
                        asVec3f(m.get("offset"), Vec3f.ZERO),
                        asVec3f(m.get("size"), Vec3f.ONE),
                        asInt(m.get("hitstopFrames"), 0)));
            }
        }
        return out;
    }

    private static List<CameraEvent> parseCamera(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<CameraEvent> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                String rawEase = asString(m.get("ease"));
                Easing ease = rawEase.isBlank() ? Easing.EASE_IN_OUT_CUBIC : Easing.fromString(rawEase);
                out.add(new CameraEvent(
                        asString(m.get("id")),
                        asDouble(m.get("startFrame"), 0.0),
                        asDouble(m.get("endFrame"), 0.0),
                        asVec3f(m.get("offset"), Vec3f.ZERO),
                        asFloat(m.get("yawDelta"), 0f),
                        asFloat(m.get("pitchDelta"), 0f),
                        asFloat(m.get("fovDelta"), 0f),
                        asFloat(m.get("shake"), 0f),
                        ease,
                        asFloat(m.get("rollDelta"), 0f)));
            }
        }
        return out;
    }

    private static List<CutinEvent> parseCutins(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<CutinEvent> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                out.add(new CutinEvent(
                        asString(m.get("id")),
                        asDouble(m.get("startFrame"), 0.0),
                        asDouble(m.get("endFrame"), 0.0),
                        asString(m.get("title")),
                        asString(m.get("subtitle")),
                        asFloat(m.get("barRatio"), 0.14f),
                        asString(m.get("accentColor")),
                        asFloat(m.get("timeScale"), 1.0f),
                        asString(m.get("cameraMode"))));
            }
        }
        return out;
    }

    private static List<SoundEvent> parseSounds(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<SoundEvent> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                out.add(new SoundEvent(
                        asString(m.get("id")),
                        asDouble(m.get("frame"), 0.0),
                        asString(m.get("sound")),
                        asFloat(m.get("pitch"), 1.0f),
                        asFloat(m.get("volume"), 1.0f)));
            }
        }
        return out;
    }

    private static Vec3f asVec3f(Object raw, Vec3f fallback) {
        if (!(raw instanceof List<?> list)) {
            return fallback;
        }
        Vec3f fb = fallback == null ? Vec3f.ZERO : fallback;
        float x = !list.isEmpty() ? asFloat(list.get(0), fb.x()) : fb.x();
        float y = list.size() > 1 ? asFloat(list.get(1), fb.y()) : fb.y();
        float z = list.size() > 2 ? asFloat(list.get(2), fb.z()) : fb.z();
        return new Vec3f(x, y, z);
    }

    private static int requireExactInt(Object raw, String field) {
        if (!(raw instanceof Number n)) {
            throw new IllegalArgumentException("missing or non-numeric '" + field + "'");
        }
        double d = n.doubleValue();
        if (!Double.isFinite(d) || d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("field '" + field + "' must be an integer: " + raw);
        }
        return n.intValue();
    }

    private static String requireString(Object raw, String field) {
        if (!(raw instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("missing or blank '" + field + "'");
        }
        return s;
    }

    private static String asString(Object value) {
        return value instanceof String s ? s : "";
    }

    private static int asInt(Object value, int fallback) {
        return value instanceof Number n ? n.intValue() : fallback;
    }

    private static float asFloat(Object value, float fallback) {
        if (value instanceof Number n) {
            float f = n.floatValue();
            return Float.isFinite(f) ? f : fallback;
        }
        return fallback;
    }

    private static double asDouble(Object value, double fallback) {
        if (value instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? d : fallback;
        }
        return fallback;
    }

    private static final class JsonParser {
        private static final int MAX_DEPTH = 32;
        private final String src;
        private int pos;

        JsonParser(String src) {
            this.src = src;
        }

        Object parseRoot() {
            skipWhitespace();
            Object val = parseValue(0);
            skipWhitespace();
            if (pos != src.length()) {
                throw new IllegalArgumentException("unexpected trailing JSON content at " + pos);
            }
            return val;
        }

        private Object parseValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            skipWhitespace();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("unexpected end of JSON");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("unexpected JSON char '" + c + "' at " + pos);
                }
            };
        }

        private Map<String, Object> parseObject(int depth) {
            pos++; // '{'
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (!peek('"')) {
                    throw new IllegalArgumentException("expected string key at " + pos);
                }
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue(depth);
                map.put(key, value);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek('}')) {
                    pos++;
                    return map;
                }
                throw new IllegalArgumentException("expected ',' or '}' at " + pos);
            }
        }

        private List<Object> parseArray(int depth) {
            pos++; // '['
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth));
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek(']')) {
                    pos++;
                    return list;
                }
                throw new IllegalArgumentException("expected ',' or ']' at " + pos);
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("unterminated escape sequence");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> out.append(esc);
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            if (pos + 4 > src.length()) {
                                throw new IllegalArgumentException("incomplete \\u escape at " + pos);
                            }
                            String hex = src.substring(pos, pos + 4);
                            pos += 4;
                            for (int i = 0; i < 4; i++) {
                                char h = hex.charAt(i);
                                boolean valid =
                                        (h >= '0' && h <= '9')
                                                || (h >= 'a' && h <= 'f')
                                                || (h >= 'A' && h <= 'F');
                                if (!valid) {
                                    throw new IllegalArgumentException("invalid \\u escape: " + hex);
                                }
                            }
                            out.append((char) Integer.parseInt(hex, 16));
                        }
                        default -> throw new IllegalArgumentException("invalid JSON escape: \\" + esc);
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("unescaped control character in JSON string");
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated JSON string");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) {
                pos++;
            }
            if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                throw new IllegalArgumentException("invalid number at " + start);
            }
            if (src.charAt(pos) == '0') {
                pos++;
            } else {
                while (pos < src.length() && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid fraction at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) {
                    pos++;
                }
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid exponent at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            String raw = src.substring(start, pos);
            try {
                if (!isFloat) {
                    return Long.parseLong(raw);
                }
                return Double.parseDouble(raw);
            } catch (NumberFormatException ex) {
                try {
                    return Double.parseDouble(raw);
                } catch (NumberFormatException ex2) {
                    throw new IllegalArgumentException("invalid number: " + raw, ex2);
                }
            }
        }

        private Object parseLiteral(String expected, Object result) {
            if (!src.startsWith(expected, pos)) {
                throw new IllegalArgumentException("unexpected token at " + pos);
            }
            pos += expected.length();
            return result;
        }

        private void skipWhitespace() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char ch) {
            return pos < src.length() && src.charAt(pos) == ch;
        }

        private void expect(char ch) {
            if (pos >= src.length() || src.charAt(pos) != ch) {
                throw new IllegalArgumentException("expected '" + ch + "' at " + pos);
            }
            pos++;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}
