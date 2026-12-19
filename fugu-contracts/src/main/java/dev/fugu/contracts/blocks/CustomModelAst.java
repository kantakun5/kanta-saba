package dev.fugu.contracts.blocks;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * CustomModelAst v1: a finite multi-cell mesh with named materials.
 *
 * <p>Coordinates are integer model units: one cell is
 * {@link CustomBlockContract#MODEL_UNITS_PER_CELL} units, the origin is the footprint's
 * minimum corner, +X is width, +Z is depth and +Y is up. Footprint is at most
 * {@link CustomBlockContract#MAX_MODEL_FOOTPRINT_CELLS} cells per side and height is at most
 * {@link CustomBlockContract#MAX_MODEL_HEIGHT_CELLS} cells. Materials carry a procedural
 * tile pattern rendered at the model's {@link BlockResolution} (edge x edge).
 *
 * <p>Construction is permissive (null lists are normalised to empty lists) so that
 * {@link #validate()} is the single fail-closed gate for decoded input.
 * Error messages never echo caller-supplied strings.
 */
public record CustomModelAst(
        int astVersion,
        Footprint footprint,
        BlockResolution resolution,
        List<Material> materials,
        List<Vertex> vertices,
        List<Polygon> polygons,
        List<Effect> effects) {

    public static final int AST_VERSION = 1;

    /** Footprint size in whole cells (1..16 per side, enforced by validate()). */
    public record Footprint(int widthCells, int depthCells) {}

    /** One mesh vertex in integer model units (see class doc for the coordinate system). */
    public record Vertex(int x, int y, int z) {}

    /**
     * One polygon: 3 or 4 distinct vertex indices plus the id of an existing material.
     * A null vertex list is normalised to empty so validate() rejects it.
     */
    public record Polygon(List<Integer> vertices, String material) {
        public Polygon {
            vertices = copyPreservingNulls(vertices);
        }
    }

    /**
     * One named material. {@code textureOps} may be null on construction and is then
     * treated as empty (no pattern); validate() still enforces every present op.
     * {@code emissive} is 0..255 (0 = no emission, the legacy default); {@code itemId} is
     * nullable and, when present, must be a valid namespaced item id
     * ({@link ModelItemHint#isValidId(String)}).
     */
    public record Material(
            String id, int colorRgb, int metallic, int roughness, List<TextureOp> textureOps,
            int emissive, String itemId) {
        public Material {
            textureOps = copyPreservingNulls(textureOps);
        }

        /** Legacy 5-arg constructor: {@code emissive=0}, {@code itemId=null}. */
        public Material(String id, int colorRgb, int metallic, int roughness, List<TextureOp> textureOps) {
            this(id, colorRgb, metallic, roughness, textureOps, 0, null);
        }
    }

    /** Effect kinds carried by a model (B-268). */
    public enum EffectKind {
        BLINK,
        GLOW,
        PARTICLE
    }

    /**
     * One model effect. Construction is permissive (null lists are normalised to empty,
     * null elements preserved) so {@link CustomModelAst#validate()} stays the single
     * fail-closed gate for decoded input.
     */
    public sealed interface Effect permits BlinkEffect, GlowEffect, ParticleEffect {
        EffectKind kind();
    }

    /** Blinking materials: ON for {@code dutyPercent} of each {@code periodTicks}, offset by {@code phaseTicks}. */
    public record BlinkEffect(List<String> materials, int periodTicks, int dutyPercent, int phaseTicks)
            implements Effect {
        public BlinkEffect {
            materials = copyPreservingNulls(materials);
        }

        @Override
        public EffectKind kind() {
            return EffectKind.BLINK;
        }
    }

    /** A static glow halo anchored at a model-unit position. */
    public record GlowEffect(int x, int y, int z, int colorRgb, int radius) implements Effect {
        @Override
        public EffectKind kind() {
            return EffectKind.GLOW;
        }
    }

    /** Periodic particle emission anchored at a model-unit position. */
    public record ParticleEffect(
            int x, int y, int z, String particleId, int count, int spread, int periodTicks)
            implements Effect {
        @Override
        public EffectKind kind() {
            return EffectKind.PARTICLE;
        }
    }

    public enum TextureOpKind {
        FILL,
        RECT,
        LINE,
        CHECKER,
        NOISE,
        BORDER,
        GRADIENT,
        PIXEL;

        public static TextureOpKind fromWireName(String name) {
            if (name == null) {
                throw new IllegalArgumentException("TextureOpKind name must not be null");
            }
            for (TextureOpKind kind : values()) {
                if (kind.name().equals(name)) {
                    return kind;
                }
            }
            // Do not echo the supplied name: it may be arbitrarily large.
            throw new IllegalArgumentException("unknown TextureOpKind");
        }
    }

    /**
     * One finite procedural tile op. Boxed fields are null when the kind does not use them;
     * validation enforces exactly which fields each kind requires or forbids.
     * Coordinates are inclusive tile pixels. Colours are sRGB packed as 0xRRGGBB.
     */
    public record TextureOp(
            TextureOpKind kind,
            Integer x0,
            Integer y0,
            Integer x1,
            Integer y1,
            Integer colorRgb,
            Integer color2Rgb,
            Long seed,
            Integer cellSize,
            Integer thickness) {

        public static TextureOp fill(int colorRgb) {
            return new TextureOp(TextureOpKind.FILL, null, null, null, null, colorRgb, null, null, null, null);
        }

        public static TextureOp rect(int x0, int y0, int x1, int y1, int colorRgb) {
            return new TextureOp(TextureOpKind.RECT, x0, y0, x1, y1, colorRgb, null, null, null, null);
        }

        public static TextureOp line(int x0, int y0, int x1, int y1, int colorRgb) {
            return line(x0, y0, x1, y1, colorRgb, 1);
        }

        public static TextureOp line(int x0, int y0, int x1, int y1, int colorRgb, int thickness) {
            return new TextureOp(TextureOpKind.LINE, x0, y0, x1, y1, colorRgb, null, null, null, thickness);
        }

        public static TextureOp checker(int x0, int y0, int x1, int y1, int cellSize, int colorRgb, int color2Rgb) {
            return new TextureOp(TextureOpKind.CHECKER, x0, y0, x1, y1, colorRgb, color2Rgb, null, cellSize, null);
        }

        public static TextureOp noise(int x0, int y0, int x1, int y1, long seed, int colorRgb) {
            return new TextureOp(TextureOpKind.NOISE, x0, y0, x1, y1, colorRgb, null, seed, null, null);
        }

        public static TextureOp border(int x0, int y0, int x1, int y1, int thickness, int colorRgb) {
            return new TextureOp(TextureOpKind.BORDER, x0, y0, x1, y1, colorRgb, null, null, null, thickness);
        }

        public static TextureOp gradient(int x0, int y0, int x1, int y1, int colorRgb, int color2Rgb) {
            return new TextureOp(TextureOpKind.GRADIENT, x0, y0, x1, y1, colorRgb, color2Rgb, null, null, null);
        }

        public static TextureOp pixel(int x, int y, int colorRgb) {
            return new TextureOp(TextureOpKind.PIXEL, x, y, x, y, colorRgb, null, null, null, null);
        }
    }

    public CustomModelAst {
        // Nullability is enforced by validate(); keep construction permissive so
        // validate() can act as the single fail-closed gate for decoded input.
        // Null elements are preserved (not List.copyOf) so validate() can reject them.
        materials = copyPreservingNulls(materials);
        vertices = copyPreservingNulls(vertices);
        polygons = copyPreservingNulls(polygons);
        effects = copyPreservingNulls(effects);
    }

    /** Legacy 6-arg constructor: {@code effects} is empty (pre-B-268 models). */
    public CustomModelAst(
            int astVersion,
            Footprint footprint,
            BlockResolution resolution,
            List<Material> materials,
            List<Vertex> vertices,
            List<Polygon> polygons) {
        this(astVersion, footprint, resolution, materials, vertices, polygons, List.of());
    }

    /** Convenience constructor: version 1, no effects. */
    public static CustomModelAst of(
            Footprint footprint,
            BlockResolution resolution,
            List<Material> materials,
            List<Vertex> vertices,
            List<Polygon> polygons) {
        return new CustomModelAst(AST_VERSION, footprint, resolution, materials, vertices, polygons, List.of());
    }

    /** Convenience constructor: version 1, with effects. */
    public static CustomModelAst of(
            Footprint footprint,
            BlockResolution resolution,
            List<Material> materials,
            List<Vertex> vertices,
            List<Polygon> polygons,
            List<Effect> effects) {
        return new CustomModelAst(AST_VERSION, footprint, resolution, materials, vertices, polygons, effects);
    }

    /** Footprint width in model units. Safe on invalid input (0 / clamped, never throws). */
    public int widthUnits() {
        if (footprint == null) {
            return 0;
        }
        long units = (long) footprint.widthCells() * CustomBlockContract.MODEL_UNITS_PER_CELL;
        if (units <= 0) {
            return 0;
        }
        return units > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) units;
    }

    /** Footprint depth in model units. Safe on invalid input (0 / clamped, never throws). */
    public int depthUnits() {
        if (footprint == null) {
            return 0;
        }
        long units = (long) footprint.depthCells() * CustomBlockContract.MODEL_UNITS_PER_CELL;
        if (units <= 0) {
            return 0;
        }
        return units > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) units;
    }

    public boolean isValid() {
        try {
            validate();
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * Fail-closed validation. Throws {@link IllegalArgumentException} on any violation:
     * wrong version/resolution/footprint, material count/id/colour/PBR/emissive/itemId ranges
     * or duplicate ids, vertex count or out-of-bounds coordinates, polygon count/shape/index/material
     * errors or degenerate (zero Newell area) polygons, malformed per-kind texture ops, and
     * effect count/kind-specific ranges or references.
     */
    public void validate() {
        if (astVersion != AST_VERSION) {
            throw new IllegalArgumentException("astVersion must be " + AST_VERSION + ": " + astVersion);
        }
        if (resolution == null) {
            throw new IllegalArgumentException("resolution must not be null");
        }
        if (footprint == null) {
            throw new IllegalArgumentException("footprint must not be null");
        }
        int maxCells = CustomBlockContract.MAX_MODEL_FOOTPRINT_CELLS;
        if (footprint.widthCells() < CustomBlockContract.MIN_MODEL_FOOTPRINT_CELLS
                || footprint.widthCells() > maxCells
                || footprint.depthCells() < CustomBlockContract.MIN_MODEL_FOOTPRINT_CELLS
                || footprint.depthCells() > maxCells) {
            throw new IllegalArgumentException(
                    "footprint cells must be in 1.." + maxCells + ": "
                            + footprint.widthCells() + "x" + footprint.depthCells());
        }
        int maxHeightUnits =
                CustomBlockContract.MAX_MODEL_HEIGHT_CELLS * CustomBlockContract.MODEL_UNITS_PER_CELL;

        Set<String> materialIds = validateMaterials();
        validateVertices(maxHeightUnits);
        validatePolygons(materialIds);
        validateEffects(materialIds, maxHeightUnits);
    }

    private Set<String> validateMaterials() {
        if (materials.size() < CustomBlockContract.MIN_MODEL_MATERIALS
                || materials.size() > CustomBlockContract.MAX_MODEL_MATERIALS) {
            throw new IllegalArgumentException(
                    "materials must contain " + CustomBlockContract.MIN_MODEL_MATERIALS + ".."
                            + CustomBlockContract.MAX_MODEL_MATERIALS
                            + " entries: " + materials.size());
        }
        Set<String> ids = new HashSet<>();
        int edge = resolution.edge();
        for (int i = 0; i < materials.size(); i++) {
            Material material = materials.get(i);
            if (material == null) {
                throw new IllegalArgumentException("materials[" + i + "] must not be null");
            }
            if (!isValidMaterialId(material.id())) {
                // Do not echo the id: it may be arbitrarily large.
                throw new IllegalArgumentException("materials[" + i + "] has an invalid id");
            }
            if (!ids.add(material.id())) {
                throw new IllegalArgumentException("duplicate material id at materials[" + i + "]");
            }
            if (material.colorRgb() < 0 || material.colorRgb() > 0xFFFFFF) {
                throw new IllegalArgumentException(
                        "material " + material.id() + " colorRgb must be sRGB 0x000000..0xFFFFFF");
            }
            if (material.metallic() < 0 || material.metallic() > 255) {
                throw new IllegalArgumentException("material metallic must be in 0..255");
            }
            if (material.roughness() < 0 || material.roughness() > 255) {
                throw new IllegalArgumentException("material roughness must be in 0..255");
            }
            if (material.emissive() < 0 || material.emissive() > CustomBlockContract.MAX_MODEL_EMISSIVE) {
                throw new IllegalArgumentException(
                        "material emissive must be in 0.." + CustomBlockContract.MAX_MODEL_EMISSIVE);
            }
            if (material.itemId() != null && !ModelItemHint.isValidId(material.itemId())) {
                // Do not echo the itemId: it may be arbitrarily large.
                throw new IllegalArgumentException("material itemId is invalid");
            }
            List<TextureOp> ops = material.textureOps() == null ? List.of() : material.textureOps();
            if (ops.size() > CustomBlockContract.MAX_MODEL_TEXTURE_OPS_PER_MATERIAL) {
                throw new IllegalArgumentException(
                        "material exceeds " + CustomBlockContract.MAX_MODEL_TEXTURE_OPS_PER_MATERIAL
                                + " texture ops");
            }
            for (TextureOp op : ops) {
                validateOp(op, edge);
            }
        }
        return ids;
    }

    private void validateVertices(int maxHeightUnits) {
        if (vertices.size() < CustomBlockContract.MIN_MODEL_VERTICES
                || vertices.size() > CustomBlockContract.MAX_MODEL_VERTICES) {
            throw new IllegalArgumentException(
                    "vertices must contain " + CustomBlockContract.MIN_MODEL_VERTICES + ".."
                            + CustomBlockContract.MAX_MODEL_VERTICES
                            + " entries: " + vertices.size());
        }
        int maxX = widthUnits();
        int maxZ = depthUnits();
        for (int i = 0; i < vertices.size(); i++) {
            Vertex vertex = vertices.get(i);
            if (vertex == null) {
                throw new IllegalArgumentException("vertices[" + i + "] must not be null");
            }
            if (vertex.x() < 0 || vertex.x() > maxX
                    || vertex.y() < 0 || vertex.y() > maxHeightUnits
                    || vertex.z() < 0 || vertex.z() > maxZ) {
                throw new IllegalArgumentException(
                        "vertices[" + i + "] out of bounds: " + vertex.x() + "," + vertex.y() + "," + vertex.z()
                                + " for footprint " + footprint.widthCells() + "x" + footprint.depthCells()
                                + " height<=" + maxHeightUnits);
            }
        }
    }

    private void validatePolygons(Set<String> materialIds) {
        if (polygons.size() < CustomBlockContract.MIN_MODEL_POLYGONS
                || polygons.size() > CustomBlockContract.MAX_MODEL_POLYGONS) {
            throw new IllegalArgumentException(
                    "polygons must contain " + CustomBlockContract.MIN_MODEL_POLYGONS + ".."
                            + CustomBlockContract.MAX_MODEL_POLYGONS
                            + " entries: " + polygons.size());
        }
        for (int i = 0; i < polygons.size(); i++) {
            Polygon polygon = polygons.get(i);
            if (polygon == null) {
                throw new IllegalArgumentException("polygons[" + i + "] must not be null");
            }
            List<Integer> indices = polygon.vertices() == null ? List.of() : polygon.vertices();
            if (indices.size() != 3 && indices.size() != 4) {
                throw new IllegalArgumentException(
                        "polygons[" + i + "] must have 3 or 4 vertices: " + indices.size());
            }
            if (polygon.material() == null || !materialIds.contains(polygon.material())) {
                // Do not echo the material name: it may be arbitrarily large.
                throw new IllegalArgumentException("polygons[" + i + "] references an unknown material");
            }
            Set<Integer> seen = new HashSet<>();
            for (Integer index : indices) {
                if (index == null) {
                    throw new IllegalArgumentException("polygons[" + i + "] vertex index must not be null");
                }
                if (index < 0 || index >= vertices.size()) {
                    throw new IllegalArgumentException(
                            "polygons[" + i + "] vertex index out of range: " + index);
                }
                if (!seen.add(index)) {
                    throw new IllegalArgumentException("polygons[" + i + "] has a duplicate vertex index");
                }
            }
            if (newellAreaIsZero(indices)) {
                throw new IllegalArgumentException("polygons[" + i + "] is degenerate (zero area)");
            }
        }
    }

    private void validateEffects(Set<String> materialIds, int maxHeightUnits) {
        if (effects == null) {
            throw new IllegalArgumentException("effects must not be null");
        }
        if (effects.size() > CustomBlockContract.MAX_MODEL_EFFECTS) {
            throw new IllegalArgumentException(
                    "effects must contain at most " + CustomBlockContract.MAX_MODEL_EFFECTS
                            + " entries: " + effects.size());
        }
        int maxX = widthUnits();
        int maxZ = depthUnits();
        for (int i = 0; i < effects.size(); i++) {
            Effect effect = effects.get(i);
            if (effect == null) {
                throw new IllegalArgumentException("effects[" + i + "] must not be null");
            }
            if (effect instanceof BlinkEffect blink) {
                validateBlinkEffect(blink, i, materialIds);
            } else if (effect instanceof GlowEffect glow) {
                validateEffectPosition(glow.x(), glow.y(), glow.z(), i, maxX, maxZ, maxHeightUnits);
                if (glow.colorRgb() < 0 || glow.colorRgb() > 0xFFFFFF) {
                    throw new IllegalArgumentException(
                            "effects[" + i + "] colorRgb must be sRGB 0x000000..0xFFFFFF");
                }
                if (glow.radius() < CustomBlockContract.MIN_MODEL_EFFECT_RADIUS
                        || glow.radius() > CustomBlockContract.MAX_MODEL_EFFECT_RADIUS) {
                    throw new IllegalArgumentException(
                            "effects[" + i + "] radius must be in "
                                    + CustomBlockContract.MIN_MODEL_EFFECT_RADIUS + ".."
                                    + CustomBlockContract.MAX_MODEL_EFFECT_RADIUS);
                }
            } else if (effect instanceof ParticleEffect particle) {
                validateEffectPosition(particle.x(), particle.y(), particle.z(), i, maxX, maxZ, maxHeightUnits);
                if (particle.particleId() == null
                        || !BlockScriptAst.ALLOWED_PARTICLES.contains(particle.particleId())) {
                    // Do not echo the particleId: it may be arbitrarily large.
                    throw new IllegalArgumentException("effects[" + i + "] particleId is not allow-listed");
                }
                if (particle.count() < CustomBlockContract.MIN_MODEL_PARTICLE_COUNT
                        || particle.count() > CustomBlockContract.MAX_MODEL_PARTICLE_COUNT) {
                    throw new IllegalArgumentException(
                            "effects[" + i + "] count must be in "
                                    + CustomBlockContract.MIN_MODEL_PARTICLE_COUNT + ".."
                                    + CustomBlockContract.MAX_MODEL_PARTICLE_COUNT);
                }
                if (particle.spread() < 0 || particle.spread() > CustomBlockContract.MAX_MODEL_PARTICLE_SPREAD) {
                    throw new IllegalArgumentException(
                            "effects[" + i + "] spread must be in 0.."
                                    + CustomBlockContract.MAX_MODEL_PARTICLE_SPREAD);
                }
                validateEffectPeriod(particle.periodTicks(), i);
            } else {
                throw new IllegalArgumentException("effects[" + i + "] has an unknown kind");
            }
        }
    }

    private void validateBlinkEffect(BlinkEffect blink, int index, Set<String> materialIds) {
        List<String> materials = blink.materials() == null ? List.of() : blink.materials();
        if (materials.size() < 1 || materials.size() > CustomBlockContract.MAX_MODEL_MATERIALS) {
            throw new IllegalArgumentException(
                    "effects[" + index + "] materials must contain 1.."
                            + CustomBlockContract.MAX_MODEL_MATERIALS + " entries");
        }
        Set<String> seen = new HashSet<>();
        for (String materialId : materials) {
            if (materialId == null) {
                throw new IllegalArgumentException("effects[" + index + "] material must not be null");
            }
            if (!seen.add(materialId)) {
                throw new IllegalArgumentException("effects[" + index + "] has a duplicate material");
            }
            if (!materialIds.contains(materialId)) {
                // Do not echo the material id: it may be arbitrarily large.
                throw new IllegalArgumentException("effects[" + index + "] references an unknown material");
            }
        }
        validateEffectPeriod(blink.periodTicks(), index);
        if (blink.dutyPercent() < CustomBlockContract.MIN_MODEL_DUTY_PERCENT
                || blink.dutyPercent() > CustomBlockContract.MAX_MODEL_DUTY_PERCENT) {
            throw new IllegalArgumentException(
                    "effects[" + index + "] dutyPercent must be in "
                            + CustomBlockContract.MIN_MODEL_DUTY_PERCENT + ".."
                            + CustomBlockContract.MAX_MODEL_DUTY_PERCENT);
        }
        if (blink.phaseTicks() < 0 || blink.phaseTicks() >= blink.periodTicks()) {
            throw new IllegalArgumentException(
                    "effects[" + index + "] phaseTicks must be in 0..periodTicks-1");
        }
    }

    private void validateEffectPeriod(int periodTicks, int index) {
        if (periodTicks < CustomBlockContract.MIN_MODEL_EFFECT_PERIOD_TICKS
                || periodTicks > CustomBlockContract.MAX_MODEL_EFFECT_PERIOD_TICKS) {
            throw new IllegalArgumentException(
                    "effects[" + index + "] periodTicks must be in "
                            + CustomBlockContract.MIN_MODEL_EFFECT_PERIOD_TICKS + ".."
                            + CustomBlockContract.MAX_MODEL_EFFECT_PERIOD_TICKS);
        }
    }

    private void validateEffectPosition(
            int x, int y, int z, int index, int maxX, int maxZ, int maxHeightUnits) {
        if (x < 0 || x > maxX || y < 0 || y > maxHeightUnits || z < 0 || z > maxZ) {
            throw new IllegalArgumentException(
                    "effects[" + index + "] out of bounds: " + x + "," + y + "," + z
                            + " for footprint " + footprint.widthCells() + "x" + footprint.depthCells()
                            + " height<=" + maxHeightUnits);
        }
    }

    /** Newell's method in long arithmetic; zero iff the polygon is degenerate. */
    private boolean newellAreaIsZero(List<Integer> indices) {
        long nx = 0;
        long ny = 0;
        long nz = 0;
        for (int i = 0; i < indices.size(); i++) {
            Vertex a = vertices.get(indices.get(i));
            Vertex b = vertices.get(indices.get((i + 1) % indices.size()));
            nx += (long) (a.y() - b.y()) * (a.z() + b.z());
            ny += (long) (a.z() - b.z()) * (a.x() + b.x());
            nz += (long) (a.x() - b.x()) * (a.y() + b.y());
        }
        return nx == 0 && ny == 0 && nz == 0;
    }

    /** Material id: {@code [a-z][a-z0-9_]{0,15}} (1..16 chars). */
    static boolean isValidMaterialId(String id) {
        if (id == null || id.isEmpty() || id.length() > 16) {
            return false;
        }
        char first = id.charAt(0);
        if (first < 'a' || first > 'z') {
            return false;
        }
        for (int i = 1; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private void validateOp(TextureOp op, int edge) {
        if (op == null) {
            throw new IllegalArgumentException("texture op must not be null");
        }
        if (op.kind() == null) {
            throw new IllegalArgumentException("texture op kind must not be null");
        }
        switch (op.kind()) {
            case FILL -> {
                requireNoExtras(op, false, true, false, false, false, false);
                requireColor(op.colorRgb(), "FILL colorRgb");
            }
            case RECT -> {
                requireNoExtras(op, true, true, false, false, false, false);
                requireRect(op, edge);
                requireColor(op.colorRgb(), "RECT colorRgb");
            }
            case LINE -> {
                requireNoExtras(op, true, true, false, false, false, true);
                requireLineEndpoints(op, edge);
                requireColor(op.colorRgb(), "LINE colorRgb");
                int t = op.thickness() == null ? 1 : op.thickness();
                if (t < 1 || t > edge) {
                    throw new IllegalArgumentException("LINE thickness must be in 1.." + edge + ": " + t);
                }
            }
            case CHECKER -> {
                requireNoExtras(op, true, true, true, false, true, false);
                requireRect(op, edge);
                requireColor(op.colorRgb(), "CHECKER colorRgb");
                requireColor(op.color2Rgb(), "CHECKER color2Rgb");
                if (op.cellSize() == null || op.cellSize() < 1 || op.cellSize() > edge) {
                    throw new IllegalArgumentException("CHECKER cellSize must be in 1.." + edge);
                }
            }
            case NOISE -> {
                requireNoExtras(op, true, true, false, true, false, false);
                requireRect(op, edge);
                requireColor(op.colorRgb(), "NOISE colorRgb");
                if (op.seed() == null) {
                    throw new IllegalArgumentException("NOISE requires a deterministic seed");
                }
            }
            case BORDER -> {
                requireNoExtras(op, true, true, false, false, false, true);
                requireRect(op, edge);
                requireColor(op.colorRgb(), "BORDER colorRgb");
                if (op.thickness() == null || op.thickness() < 1 || op.thickness() > edge) {
                    throw new IllegalArgumentException("BORDER thickness must be in 1.." + edge);
                }
            }
            case GRADIENT -> {
                requireNoExtras(op, true, true, true, false, false, false);
                requireRect(op, edge);
                requireColor(op.colorRgb(), "GRADIENT colorRgb");
                requireColor(op.color2Rgb(), "GRADIENT color2Rgb");
            }
            case PIXEL -> {
                requireNoExtras(op, true, true, false, false, false, false);
                requireRect(op, edge);
                if (!op.x0().equals(op.x1()) || !op.y0().equals(op.y1())) {
                    throw new IllegalArgumentException("PIXEL must be a single point");
                }
                requireColor(op.colorRgb(), "PIXEL colorRgb");
            }
        }
    }

    /** Fail-closed stray-field check: every field a kind does not use must be null. */
    private static void requireNoExtras(
            TextureOp op,
            boolean coordsAllowed,
            boolean colorAllowed,
            boolean color2Allowed,
            boolean seedAllowed,
            boolean cellSizeAllowed,
            boolean thicknessAllowed) {
        if (!coordsAllowed && (op.x0() != null || op.y0() != null || op.x1() != null || op.y1() != null)) {
            throw stray(op, "coordinates");
        }
        if (!colorAllowed && op.colorRgb() != null) {
            throw stray(op, "colorRgb");
        }
        if (!color2Allowed && op.color2Rgb() != null) {
            throw stray(op, "color2Rgb");
        }
        if (!seedAllowed && op.seed() != null) {
            throw stray(op, "seed");
        }
        if (!cellSizeAllowed && op.cellSize() != null) {
            throw stray(op, "cellSize");
        }
        if (!thicknessAllowed && op.thickness() != null) {
            throw stray(op, "thickness");
        }
    }

    private static IllegalArgumentException stray(TextureOp op, String field) {
        return new IllegalArgumentException(op.kind() + " must not carry stray field " + field);
    }

    /** LINE endpoints are independent points: any slope (incl. negative) is allowed in-bounds. */
    private static void requireLineEndpoints(TextureOp op, int edge) {
        if (op.x0() == null || op.y0() == null || op.x1() == null || op.y1() == null) {
            throw new IllegalArgumentException("LINE requires x0,y0,x1,y1");
        }
        if (op.x0() < 0 || op.x0() >= edge || op.x1() < 0 || op.x1() >= edge
                || op.y0() < 0 || op.y0() >= edge || op.y1() < 0 || op.y1() >= edge) {
            throw new IllegalArgumentException(
                    "LINE endpoints out of bounds for edge " + edge + ": "
                            + op.x0() + "," + op.y0() + "->" + op.x1() + "," + op.y1());
        }
    }

    private static void requireColor(Integer color, String name) {
        if (color == null || color < 0 || color > 0xFFFFFF) {
            throw new IllegalArgumentException(name + " must be sRGB 0x000000..0xFFFFFF");
        }
    }

    private static void requireRect(TextureOp op, int edge) {
        if (op.x0() == null || op.y0() == null || op.x1() == null || op.y1() == null) {
            throw new IllegalArgumentException(op.kind() + " requires x0,y0,x1,y1");
        }
        if (op.x0() < 0 || op.y0() < 0 || op.x1() < op.x0() || op.y1() < op.y0()
                || op.x1() >= edge || op.y1() >= edge) {
            throw new IllegalArgumentException(
                    op.kind() + " rectangle out of bounds for edge " + edge + ": "
                            + op.x0() + "," + op.y0() + "-" + op.x1() + "," + op.y1());
        }
    }

    /**
     * Normalises a null list to empty and defensively copies others, preserving null
     * elements so validate() (not the constructor) rejects them fail-closed.
     */
    private static <T> List<T> copyPreservingNulls(List<T> list) {
        if (list == null) {
            return List.of();
        }
        return Collections.unmodifiableList(new ArrayList<>(list));
    }
}
