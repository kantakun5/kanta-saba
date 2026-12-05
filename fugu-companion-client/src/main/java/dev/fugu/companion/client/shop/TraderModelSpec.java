package dev.fugu.companion.client.shop;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Pure-Java parser for the single-source {@code models/traders/<id>.json} 3D model format shared
 * between unit tests and {@code fugu-companion-fabric}.
 */
public record TraderModelSpec(
        String id,
        int textureWidth,
        int textureHeight,
        List<BoneSpec> bones) {

    public TraderModelSpec {
        id = id == null ? "" : id;
        if (textureWidth <= 0 || textureHeight <= 0) {
            throw new IllegalArgumentException(
                    "texture dimensions must be positive: " + textureWidth + "x" + textureHeight);
        }
        bones = bones == null ? List.of() : bones.stream().filter(Objects::nonNull).toList();
    }

    public Optional<BoneSpec> bone(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        for (BoneSpec b : bones) {
            if (b.name().equals(name)) {
                return Optional.of(b);
            }
        }
        return Optional.empty();
    }

    public List<BoneSpec> rootBones() {
        return bones.stream().filter(b -> b.parent().isEmpty()).toList();
    }

    public List<BoneSpec> childrenOf(String parentName) {
        String target = parentName == null ? "" : parentName;
        return bones.stream().filter(b -> b.parent().equals(target)).toList();
    }

    public int totalCubes() {
        int sum = 0;
        for (BoneSpec b : bones) {
            sum += b.cubes().size();
        }
        return sum;
    }

    public static TraderModelSpec parse(InputStream in) throws IOException {
        if (in == null) {
            throw new IllegalArgumentException("input stream must not be null");
        }
        String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        return parse(json);
    }

    public static TraderModelSpec parse(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("model json must not be blank");
        }
        Object parsed = new ShopProtocolCodec.JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new IllegalArgumentException("model json root must be an object");
        }
        String id = asString(root.get("id"));
        int texW = intField(root, "textureWidth", "texture_width", 128);
        int texH = intField(root, "textureHeight", "texture_height", 128);
        Object rawBones = root.get("bones");
        if (!(rawBones instanceof List<?> boneList)) {
            throw new IllegalArgumentException("model json missing 'bones' array");
        }
        List<BoneSpec> bones = new ArrayList<>(boneList.size());
        for (Object item : boneList) {
            if (!(item instanceof Map<?, ?> bm)) {
                throw new IllegalArgumentException("bone entry must be an object");
            }
            bones.add(parseBone(bm));
        }
        return new TraderModelSpec(id, texW, texH, bones);
    }

    private static BoneSpec parseBone(Map<?, ?> m) {
        String name = asString(m.get("name"));
        if (name.isBlank()) {
            throw new IllegalArgumentException("bone missing 'name'");
        }
        String parent = asString(m.get("parent"));
        Vec3 pivot = parseVec3(m.get("pivot"), Vec3.ZERO);
        Vec3 rotation = parseVec3(m.get("rotation"), Vec3.ZERO);
        boolean mirror = asBoolean(m.get("mirror"), false);
        List<CubeSpec> cubes = new ArrayList<>();
        Object rawCubes = m.get("cubes");
        if (rawCubes != null) {
            if (!(rawCubes instanceof List<?> cubeList)) {
                throw new IllegalArgumentException("bone '" + name + "' cubes must be an array");
            }
            for (Object item : cubeList) {
                if (!(item instanceof Map<?, ?> cm)) {
                    throw new IllegalArgumentException("cube entry must be an object");
                }
                cubes.add(parseCube(cm));
            }
        }
        return new BoneSpec(name, parent, pivot, rotation, mirror, cubes);
    }

    private static CubeSpec parseCube(Map<?, ?> m) {
        Vec3 origin = parseVec3(m.get("origin"), Vec3.ZERO);
        Vec3 size = parseVec3(m.get("size"), Vec3.ZERO);
        float inflate = asFloat(m.get("inflate"), 0.0f);
        Vec3 rotation = parseVec3(m.get("rotation"), Vec3.ZERO);
        Vec3 pivot = parseVec3(m.get("pivot"), Vec3.ZERO);
        boolean mirror = asBoolean(m.get("mirror"), false);

        float u = 0.0f;
        float v = 0.0f;
        Map<String, FaceUv> faceUvs = Map.of();
        Object rawUv = m.get("uv");
        if (rawUv instanceof List<?> uvArr) {
            if (uvArr.size() < 2) {
                throw new IllegalArgumentException("cube uv array must have 2 numbers");
            }
            u = asFloat(uvArr.get(0), 0.0f);
            v = asFloat(uvArr.get(1), 0.0f);
        } else if (rawUv instanceof Map<?, ?> uvMap) {
            Map<String, FaceUv> parsedFaces = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : uvMap.entrySet()) {
                if (!(entry.getKey() instanceof String faceName)) {
                    continue;
                }
                FaceUv fuv = parseFaceUv(entry.getValue());
                if (fuv != null) {
                    parsedFaces.put(faceName, fuv);
                }
            }
            faceUvs = Collections.unmodifiableMap(parsedFaces);
        }
        return new CubeSpec(origin, size, u, v, faceUvs, inflate, rotation, pivot, mirror);
    }

    private static FaceUv parseFaceUv(Object raw) {
        if (raw instanceof Map<?, ?> fm) {
            List<?> uv = fm.get("uv") instanceof List<?> l ? l : List.of();
            List<?> uvSize = fm.get("uv_size") instanceof List<?> l ? l : List.of();
            if (uv.size() >= 2 && uvSize.size() >= 2) {
                return new FaceUv(
                        asFloat(uv.get(0), 0f),
                        asFloat(uv.get(1), 0f),
                        asFloat(uvSize.get(0), 0f),
                        asFloat(uvSize.get(1), 0f));
            }
            if (uv.size() >= 4) {
                float u1 = asFloat(uv.get(0), 0f);
                float v1 = asFloat(uv.get(1), 0f);
                float u2 = asFloat(uv.get(2), 0f);
                float v2 = asFloat(uv.get(3), 0f);
                return new FaceUv(u1, v1, u2 - u1, v2 - v1);
            }
        } else if (raw instanceof List<?> arr && arr.size() >= 4) {
            float u1 = asFloat(arr.get(0), 0f);
            float v1 = asFloat(arr.get(1), 0f);
            float u2 = asFloat(arr.get(2), 0f);
            float v2 = asFloat(arr.get(3), 0f);
            return new FaceUv(u1, v1, u2 - u1, v2 - v1);
        }
        return null;
    }

    private static Vec3 parseVec3(Object raw, Vec3 fallback) {
        if (raw == null) {
            return fallback;
        }
        if (!(raw instanceof List<?> list) || list.size() != 3) {
            throw new IllegalArgumentException("expected 3-element vector, got: " + raw);
        }
        return new Vec3(
                requireFloat(list.get(0)),
                requireFloat(list.get(1)),
                requireFloat(list.get(2)));
    }

    private static float requireFloat(Object val) {
        if (!(val instanceof Number n) || !Float.isFinite(n.floatValue())) {
            throw new IllegalArgumentException("expected finite number, got: " + val);
        }
        return n.floatValue();
    }

    private static float asFloat(Object val, float fallback) {
        if (val instanceof Number n) {
            float f = n.floatValue();
            return Float.isFinite(f) ? f : fallback;
        }
        return fallback;
    }

    private static int intField(Map<?, ?> root, String primary, String alt, int fallback) {
        Object v = root.get(primary);
        if (v == null) {
            v = root.get(alt);
        }
        return v instanceof Number n ? n.intValue() : fallback;
    }

    private static String asString(Object val) {
        return val instanceof String s ? s : "";
    }

    private static boolean asBoolean(Object val, boolean fallback) {
        return val instanceof Boolean b ? b : fallback;
    }

    public record Vec3(float x, float y, float z) {
        public static final Vec3 ZERO = new Vec3(0f, 0f, 0f);
    }

    public record FaceUv(float u, float v, float uSize, float vSize) {}

    public record BoneSpec(
            String name,
            String parent,
            Vec3 pivot,
            Vec3 rotation,
            boolean mirror,
            List<CubeSpec> cubes) {
        public BoneSpec {
            name = name == null ? "" : name;
            parent = parent == null ? "" : parent;
            pivot = pivot == null ? Vec3.ZERO : pivot;
            rotation = rotation == null ? Vec3.ZERO : rotation;
            cubes = cubes == null ? List.of() : cubes.stream().filter(Objects::nonNull).toList();
        }
    }

    public record CubeSpec(
            Vec3 origin,
            Vec3 size,
            float u,
            float v,
            Map<String, FaceUv> faceUvs,
            float inflate,
            Vec3 rotation,
            Vec3 pivot,
            boolean mirror) {
        public CubeSpec {
            origin = origin == null ? Vec3.ZERO : origin;
            size = size == null ? Vec3.ZERO : size;
            faceUvs = faceUvs == null ? Map.of() : Map.copyOf(faceUvs);
            rotation = rotation == null ? Vec3.ZERO : rotation;
            pivot = pivot == null ? Vec3.ZERO : pivot;
        }

        public boolean hasPerFaceUv() {
            return !faceUvs.isEmpty();
        }
    }
}
