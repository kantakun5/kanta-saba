package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.CustomModelAst;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Strict parser/serializer for {@link CustomModelAst} v1 JSON on the Worker
 * boundary. Unknown/duplicate keys (duplicates are rejected by {@link StrictJson}
 * itself), type mismatches, non-integer numbers and out-of-range values are all
 * rejected fail-closed; the constructed AST is run through
 * {@link CustomModelAst#validate()}. Error messages are fixed strings that never
 * echo caller input.
 */
public final class ModelAstParser {
    private ModelAstParser() {}

    private static final Set<String> TOP_KEYS = Set.of(
            "astVersion", "footprint", "resolution", "materials", "vertices", "polygons", "effects");
    private static final Set<String> FOOTPRINT_KEYS = Set.of("widthCells", "depthCells");
    private static final Set<String> MATERIAL_KEYS = Set.of(
            "id", "colorRgb", "metallic", "roughness", "texture", "emissive", "itemId");
    private static final Set<String> POLYGON_KEYS = Set.of("vertices", "material");
    private static final Set<String> EFFECT_KEYS_BLINK = Set.of(
            "kind", "materials", "periodTicks", "dutyPercent", "phaseTicks");
    private static final Set<String> EFFECT_KEYS_GLOW = Set.of(
            "kind", "x", "y", "z", "colorRgb", "radius");
    private static final Set<String> EFFECT_KEYS_PARTICLE = Set.of(
            "kind", "x", "y", "z", "particleId", "count", "spread", "periodTicks");

    private static final Set<String> OP_KEYS_FILL = Set.of("kind", "colorRgb");
    private static final Set<String> OP_KEYS_RECT = Set.of("kind", "x0", "y0", "x1", "y1", "colorRgb");
    private static final Set<String> OP_KEYS_LINE = Set.of(
            "kind", "x0", "y0", "x1", "y1", "colorRgb", "thickness");
    private static final Set<String> OP_KEYS_CHECKER = Set.of(
            "kind", "x0", "y0", "x1", "y1", "cellSize", "colorRgb", "color2Rgb");
    private static final Set<String> OP_KEYS_NOISE = Set.of(
            "kind", "x0", "y0", "x1", "y1", "seed", "colorRgb");
    private static final Set<String> OP_KEYS_BORDER = Set.of(
            "kind", "x0", "y0", "x1", "y1", "thickness", "colorRgb");
    private static final Set<String> OP_KEYS_GRADIENT = Set.of(
            "kind", "x0", "y0", "x1", "y1", "colorRgb", "color2Rgb");
    private static final Set<String> OP_KEYS_PIXEL = Set.of("kind", "x0", "y0", "colorRgb");

    /** Parses and validates a model AST JSON document. Throws IllegalArgumentException on any violation. */
    public static CustomModelAst parse(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("model json must be non-blank");
        }
        if (json.length() > CustomBlockContract.MAX_MODEL_JSON_CHARS) {
            throw new IllegalArgumentException("model json too large");
        }
        Map<String, Object> top = StrictJson.parseObject(json);
        StrictJson.rejectUnknownKeys(top, TOP_KEYS);

        int version = StrictJson.asInt(StrictJson.required(top, "astVersion"), "astVersion");

        Map<String, Object> footprintObj =
                StrictJson.asObject(StrictJson.required(top, "footprint"), "footprint");
        StrictJson.rejectUnknownKeys(footprintObj, FOOTPRINT_KEYS);
        CustomModelAst.Footprint footprint = new CustomModelAst.Footprint(
                StrictJson.asInt(StrictJson.required(footprintObj, "widthCells"), "widthCells"),
                StrictJson.asInt(StrictJson.required(footprintObj, "depthCells"), "depthCells"));

        BlockResolution resolution = parseResolution(StrictJson.required(top, "resolution"));

        List<Object> materialObjs = StrictJson.asArray(StrictJson.required(top, "materials"), "materials");
        List<CustomModelAst.Material> materials = new ArrayList<>(materialObjs.size());
        for (Object mo : materialObjs) {
            materials.add(parseMaterial(StrictJson.asObject(mo, "material")));
        }

        List<Object> vertexObjs = StrictJson.asArray(StrictJson.required(top, "vertices"), "vertices");
        List<CustomModelAst.Vertex> vertices = new ArrayList<>(vertexObjs.size());
        for (Object vo : vertexObjs) {
            List<Object> coords = StrictJson.asArray(vo, "vertex");
            if (coords.size() != 3) {
                throw new IllegalArgumentException("vertex must have exactly 3 coordinates");
            }
            vertices.add(new CustomModelAst.Vertex(
                    StrictJson.asInt(coords.get(0), "vertex.x"),
                    StrictJson.asInt(coords.get(1), "vertex.y"),
                    StrictJson.asInt(coords.get(2), "vertex.z")));
        }

        List<Object> polygonObjs = StrictJson.asArray(StrictJson.required(top, "polygons"), "polygons");
        List<CustomModelAst.Polygon> polygons = new ArrayList<>(polygonObjs.size());
        for (Object po : polygonObjs) {
            Map<String, Object> pm = StrictJson.asObject(po, "polygon");
            StrictJson.rejectUnknownKeys(pm, POLYGON_KEYS);
            List<Object> indexObjs = StrictJson.asArray(StrictJson.required(pm, "vertices"), "polygon.vertices");
            List<Integer> indices = new ArrayList<>(indexObjs.size());
            for (Object io : indexObjs) {
                indices.add(StrictJson.asInt(io, "polygon.vertices"));
            }
            String material = StrictJson.asString(StrictJson.required(pm, "material"), "polygon.material");
            polygons.add(new CustomModelAst.Polygon(indices, material));
        }

        List<CustomModelAst.Effect> effects = List.of();
        Object effectsObj = top.get("effects");
        if (effectsObj != null) {
            List<Object> effectObjs = StrictJson.asArray(effectsObj, "effects");
            effects = new ArrayList<>(effectObjs.size());
            for (Object eo : effectObjs) {
                effects.add(parseEffect(StrictJson.asObject(eo, "effect")));
            }
        }

        CustomModelAst ast = new CustomModelAst(version, footprint, resolution, materials, vertices, polygons, effects);
        ast.validate();
        return ast;
    }

    private static BlockResolution parseResolution(Object value) {
        String name = StrictJson.asString(value, "resolution");
        try {
            return BlockResolution.valueOf(name);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown resolution");
        }
    }

    private static CustomModelAst.Material parseMaterial(Map<String, Object> m) {
        StrictJson.rejectUnknownKeys(m, MATERIAL_KEYS);
        String id = StrictJson.asString(StrictJson.required(m, "id"), "material.id");
        int colorRgb = StrictJson.asInt(StrictJson.required(m, "colorRgb"), "material.colorRgb");
        int metallic = optIntOr(m, "metallic", 0);
        int roughness = optIntOr(m, "roughness", 128);
        List<CustomModelAst.TextureOp> ops = new ArrayList<>();
        Object texture = m.get("texture");
        if (texture != null) {
            for (Object oo : StrictJson.asArray(texture, "material.texture")) {
                ops.add(parseOp(StrictJson.asObject(oo, "texture op")));
            }
        }
        int emissive = optIntOr(m, "emissive", 0);
        String itemId = StrictJson.optString(m, "itemId");
        return new CustomModelAst.Material(id, colorRgb, metallic, roughness, ops, emissive, itemId);
    }

    private static CustomModelAst.Effect parseEffect(Map<String, Object> e) {
        String kindName = StrictJson.asString(StrictJson.required(e, "kind"), "effect.kind");
        switch (kindName) {
            case "BLINK" -> {
                StrictJson.rejectUnknownKeys(e, EFFECT_KEYS_BLINK);
                List<Object> materialObjs = StrictJson.asArray(
                        StrictJson.required(e, "materials"), "effect.materials");
                List<String> materials = new ArrayList<>(materialObjs.size());
                for (Object mo : materialObjs) {
                    materials.add(StrictJson.asString(mo, "effect.materials"));
                }
                int phaseTicks = optIntOr(e, "phaseTicks", 0);
                return new CustomModelAst.BlinkEffect(
                        materials,
                        reqInt(e, "periodTicks"),
                        reqInt(e, "dutyPercent"),
                        phaseTicks);
            }
            case "GLOW" -> {
                StrictJson.rejectUnknownKeys(e, EFFECT_KEYS_GLOW);
                return new CustomModelAst.GlowEffect(
                        reqInt(e, "x"), reqInt(e, "y"), reqInt(e, "z"),
                        reqInt(e, "colorRgb"), reqInt(e, "radius"));
            }
            case "PARTICLE" -> {
                StrictJson.rejectUnknownKeys(e, EFFECT_KEYS_PARTICLE);
                return new CustomModelAst.ParticleEffect(
                        reqInt(e, "x"), reqInt(e, "y"), reqInt(e, "z"),
                        StrictJson.asString(StrictJson.required(e, "particleId"), "effect.particleId"),
                        reqInt(e, "count"), reqInt(e, "spread"), reqInt(e, "periodTicks"));
            }
            default -> throw new IllegalArgumentException("unknown effect kind");
        }
    }

    private static int optIntOr(Map<String, Object> m, String field, int defaultValue) {
        Object v = m.get(field);
        return v == null ? defaultValue : StrictJson.asInt(v, field);
    }

    private static Integer optInt(Map<String, Object> m, String field) {
        Object v = m.get(field);
        return v == null ? null : StrictJson.asInt(v, field);
    }

    private static int reqInt(Map<String, Object> m, String field) {
        return StrictJson.asInt(StrictJson.required(m, field), field);
    }

    private static CustomModelAst.TextureOp parseOp(Map<String, Object> m) {
        String kindName = StrictJson.asString(StrictJson.required(m, "kind"), "texture op kind");
        CustomModelAst.TextureOpKind kind;
        try {
            kind = CustomModelAst.TextureOpKind.fromWireName(kindName);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown texture op kind");
        }
        switch (kind) {
            case FILL -> {
                StrictJson.rejectUnknownKeys(m, OP_KEYS_FILL);
                return CustomModelAst.TextureOp.fill(reqInt(m, "colorRgb"));
            }
            case RECT -> {
                StrictJson.rejectUnknownKeys(m, OP_KEYS_RECT);
                return CustomModelAst.TextureOp.rect(
                        reqInt(m, "x0"), reqInt(m, "y0"), reqInt(m, "x1"), reqInt(m, "y1"),
                        reqInt(m, "colorRgb"));
            }
            case LINE -> {
                StrictJson.rejectUnknownKeys(m, OP_KEYS_LINE);
                Integer thickness = optInt(m, "thickness");
                return CustomModelAst.TextureOp.line(
                        reqInt(m, "x0"), reqInt(m, "y0"), reqInt(m, "x1"), reqInt(m, "y1"),
                        reqInt(m, "colorRgb"), thickness == null ? 1 : thickness);
            }
            case CHECKER -> {
                StrictJson.rejectUnknownKeys(m, OP_KEYS_CHECKER);
                return CustomModelAst.TextureOp.checker(
                        reqInt(m, "x0"), reqInt(m, "y0"), reqInt(m, "x1"), reqInt(m, "y1"),
                        reqInt(m, "cellSize"), reqInt(m, "colorRgb"), reqInt(m, "color2Rgb"));
            }
            case NOISE -> {
                StrictJson.rejectUnknownKeys(m, OP_KEYS_NOISE);
                long seed = StrictJson.asLong(StrictJson.required(m, "seed"), "seed");
                return CustomModelAst.TextureOp.noise(
                        reqInt(m, "x0"), reqInt(m, "y0"), reqInt(m, "x1"), reqInt(m, "y1"),
                        seed, reqInt(m, "colorRgb"));
            }
            case BORDER -> {
                StrictJson.rejectUnknownKeys(m, OP_KEYS_BORDER);
                return CustomModelAst.TextureOp.border(
                        reqInt(m, "x0"), reqInt(m, "y0"), reqInt(m, "x1"), reqInt(m, "y1"),
                        reqInt(m, "thickness"), reqInt(m, "colorRgb"));
            }
            case GRADIENT -> {
                StrictJson.rejectUnknownKeys(m, OP_KEYS_GRADIENT);
                return CustomModelAst.TextureOp.gradient(
                        reqInt(m, "x0"), reqInt(m, "y0"), reqInt(m, "x1"), reqInt(m, "y1"),
                        reqInt(m, "colorRgb"), reqInt(m, "color2Rgb"));
            }
            case PIXEL -> {
                StrictJson.rejectUnknownKeys(m, OP_KEYS_PIXEL);
                int x = reqInt(m, "x0");
                int y = reqInt(m, "y0");
                return CustomModelAst.TextureOp.pixel(x, y, reqInt(m, "colorRgb"));
            }
        }
        throw new IllegalArgumentException("unknown texture op kind");
    }

    /**
     * Serializes a model AST to a JSON-ready map with stable field order for
     * {@code BlockGenWorkerServer.resultJson}. Every field is always emitted in a
     * fixed order (texture ops emit exactly the fields their kind permits, so the
     * output round-trips through {@link #parse(String)}). Assumes a validated AST;
     * null sub-structures degrade to null/empty instead of throwing.
     */
    public static Map<String, Object> toJsonMap(CustomModelAst ast) {
        if (ast == null) {
            throw new IllegalArgumentException("model ast must not be null");
        }
        Map<String, Object> top = new LinkedHashMap<>();
        top.put("astVersion", (long) ast.astVersion());
        if (ast.footprint() == null) {
            top.put("footprint", null);
        } else {
            Map<String, Object> fp = new LinkedHashMap<>();
            fp.put("widthCells", (long) ast.footprint().widthCells());
            fp.put("depthCells", (long) ast.footprint().depthCells());
            top.put("footprint", fp);
        }
        top.put("resolution", ast.resolution() == null ? null : ast.resolution().name());

        List<Object> materials = new ArrayList<>();
        if (ast.materials() != null) {
            for (CustomModelAst.Material material : ast.materials()) {
                materials.add(materialToJson(material));
            }
        }
        top.put("materials", materials);

        List<Object> vertices = new ArrayList<>();
        if (ast.vertices() != null) {
            for (CustomModelAst.Vertex vertex : ast.vertices()) {
                List<Object> coords = new ArrayList<>(3);
                coords.add((long) vertex.x());
                coords.add((long) vertex.y());
                coords.add((long) vertex.z());
                vertices.add(coords);
            }
        }
        top.put("vertices", vertices);

        List<Object> polygons = new ArrayList<>();
        if (ast.polygons() != null) {
            for (CustomModelAst.Polygon polygon : ast.polygons()) {
                Map<String, Object> pm = new LinkedHashMap<>();
                List<Object> indices = new ArrayList<>();
                if (polygon.vertices() != null) {
                    for (Integer index : polygon.vertices()) {
                        indices.add(index == null ? null : index.longValue());
                    }
                }
                pm.put("vertices", indices);
                pm.put("material", polygon.material());
                polygons.add(pm);
            }
        }
        top.put("polygons", polygons);

        List<Object> effects = new ArrayList<>();
        if (ast.effects() != null) {
            for (CustomModelAst.Effect effect : ast.effects()) {
                effects.add(effectToJson(effect));
            }
        }
        top.put("effects", effects);
        return top;
    }

    private static Map<String, Object> effectToJson(CustomModelAst.Effect effect) {
        Map<String, Object> em = new LinkedHashMap<>();
        if (effect instanceof CustomModelAst.BlinkEffect blink) {
            em.put("kind", "BLINK");
            List<Object> materials = new ArrayList<>();
            if (blink.materials() != null) {
                materials.addAll(blink.materials());
            }
            em.put("materials", materials);
            em.put("periodTicks", (long) blink.periodTicks());
            em.put("dutyPercent", (long) blink.dutyPercent());
            em.put("phaseTicks", (long) blink.phaseTicks());
        } else if (effect instanceof CustomModelAst.GlowEffect glow) {
            em.put("kind", "GLOW");
            em.put("x", (long) glow.x());
            em.put("y", (long) glow.y());
            em.put("z", (long) glow.z());
            em.put("colorRgb", (long) glow.colorRgb());
            em.put("radius", (long) glow.radius());
        } else if (effect instanceof CustomModelAst.ParticleEffect particle) {
            em.put("kind", "PARTICLE");
            em.put("x", (long) particle.x());
            em.put("y", (long) particle.y());
            em.put("z", (long) particle.z());
            em.put("particleId", particle.particleId());
            em.put("count", (long) particle.count());
            em.put("spread", (long) particle.spread());
            em.put("periodTicks", (long) particle.periodTicks());
        } else {
            throw new IllegalArgumentException("unknown effect kind");
        }
        return em;
    }

    private static Map<String, Object> materialToJson(CustomModelAst.Material material) {
        Map<String, Object> mm = new LinkedHashMap<>();
        mm.put("id", material.id());
        mm.put("colorRgb", (long) material.colorRgb());
        mm.put("metallic", (long) material.metallic());
        mm.put("roughness", (long) material.roughness());
        List<Object> ops = new ArrayList<>();
        if (material.textureOps() != null) {
            for (CustomModelAst.TextureOp op : material.textureOps()) {
                ops.add(opToJson(op));
            }
        }
        mm.put("texture", ops);
        mm.put("emissive", (long) material.emissive());
        if (material.itemId() != null) {
            mm.put("itemId", material.itemId());
        }
        return mm;
    }

    private static Map<String, Object> opToJson(CustomModelAst.TextureOp op) {
        Map<String, Object> om = new LinkedHashMap<>();
        om.put("kind", op.kind() == null ? null : op.kind().name());
        if (op.kind() == null) {
            return om;
        }
        switch (op.kind()) {
            case FILL -> putLong(om, "colorRgb", op.colorRgb());
            case RECT -> {
                putLong(om, "x0", op.x0());
                putLong(om, "y0", op.y0());
                putLong(om, "x1", op.x1());
                putLong(om, "y1", op.y1());
                putLong(om, "colorRgb", op.colorRgb());
            }
            case LINE -> {
                putLong(om, "x0", op.x0());
                putLong(om, "y0", op.y0());
                putLong(om, "x1", op.x1());
                putLong(om, "y1", op.y1());
                putLong(om, "colorRgb", op.colorRgb());
                putLong(om, "thickness", op.thickness());
            }
            case CHECKER -> {
                putLong(om, "x0", op.x0());
                putLong(om, "y0", op.y0());
                putLong(om, "x1", op.x1());
                putLong(om, "y1", op.y1());
                putLong(om, "cellSize", op.cellSize());
                putLong(om, "colorRgb", op.colorRgb());
                putLong(om, "color2Rgb", op.color2Rgb());
            }
            case NOISE -> {
                putLong(om, "x0", op.x0());
                putLong(om, "y0", op.y0());
                putLong(om, "x1", op.x1());
                putLong(om, "y1", op.y1());
                if (op.seed() != null) {
                    om.put("seed", op.seed());
                }
                putLong(om, "colorRgb", op.colorRgb());
            }
            case BORDER -> {
                putLong(om, "x0", op.x0());
                putLong(om, "y0", op.y0());
                putLong(om, "x1", op.x1());
                putLong(om, "y1", op.y1());
                putLong(om, "thickness", op.thickness());
                putLong(om, "colorRgb", op.colorRgb());
            }
            case GRADIENT -> {
                putLong(om, "x0", op.x0());
                putLong(om, "y0", op.y0());
                putLong(om, "x1", op.x1());
                putLong(om, "y1", op.y1());
                putLong(om, "colorRgb", op.colorRgb());
                putLong(om, "color2Rgb", op.color2Rgb());
            }
            case PIXEL -> {
                // x1/y1 are implied by x0/y0 for PIXEL and must not be emitted:
                // the parser rejects them as stray keys for this kind.
                putLong(om, "x0", op.x0());
                putLong(om, "y0", op.y0());
                putLong(om, "colorRgb", op.colorRgb());
            }
        }
        return om;
    }

    private static void putLong(Map<String, Object> m, String key, Integer value) {
        if (value != null) {
            m.put(key, value.longValue());
        }
    }

    /** Serializes a model AST to a deterministic JSON string (see {@link #toJsonMap}). */
    public static String toJson(CustomModelAst ast) {
        return StrictJson.stringify(toJsonMap(ast));
    }
}
