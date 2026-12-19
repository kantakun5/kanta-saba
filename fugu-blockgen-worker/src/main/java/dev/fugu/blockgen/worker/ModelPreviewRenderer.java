package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.blocks.CustomModelAst;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic software 3D preview renderer for {@link CustomModelAst}:
 * 384x384 RGBA with 2x2 supersampling, perspective 3/4 view, auto-fit framing,
 * a Z-buffer, double-sided triangle rasterization, key/fill/top flat shading
 * (asymmetric key/fill weights plus a dedicated overhead light, diffuse clamped
 * to 1.0 so shade never exceeds 0.94) with a capped broad metallic sheen
 * specular term, planar-projected material tiles, and a soft ground shadow
 * ellipse on an opaque neutral studio background. B-268 effects are previewed
 * deterministically: material emissive (gated per-tick by BLINK effects) shades
 * self-lit and feeds a fixed box-blur bloom, GLOW anchors add a radial halo and
 * PARTICLE anchors add seeded sparkles. B-268b: highlights are hue-preserving —
 * when additive bloom/GLOW/particle or emissive shading pushes any channel past
 * 255 the whole RGB triple is scaled so the max channel is 255, instead of
 * clamping each channel independently to white.
 * No AWT, randomness, time or locale sources are used.
 * Invalid ASTs fail closed as {@link CustomBlockErrorCode#MODEL_AST_INVALID};
 * {@code renderToPng} deterministically falls back (SS=1, then RGB bit
 * quantization) before surfacing {@link CustomBlockErrorCode#PNG_SIZE_LIMIT_EXCEEDED}.
 */
public final class ModelPreviewRenderer {
    private ModelPreviewRenderer() {}

    static final int SIZE = 384;
    private static final int SS = 2;
    private static final double YAW_RAD = Math.toRadians(-32.0);
    // Negative pitch in the rotX formula below tips the view from above:
    // model +Y points gain smaller eye-z (nearer the camera at -Z).
    private static final double PITCH_RAD = Math.toRadians(-22.0);
    // Auto-fit margin per supersample unit (28 SS px at the full-quality SS=2).
    private static final double MARGIN_PER_SS = 14.0;
    // Opaque neutral studio background: top #D6DBDF -> bottom #AEB6BC.
    static final int BG_TOP = 0xD6DBDF;
    static final int BG_BOTTOM = 0xAEB6BC;
    // Fixed deterministic bloom: separable box blur over the emissive buffer
    // (SS px), composited additively at BLOOM_STRENGTH. B-268b lowered the
    // strength 0.50 -> 0.32 (radius/passes unchanged): with dense emissive/LED
    // sources the old strength blew the centre and star to white (see class
    // doc); hue-preserving packing below keeps their colour at the new level.
    private static final int BLOOM_RADIUS_SSPX = 4;
    private static final int BLOOM_PASSES = 2;
    static final double BLOOM_STRENGTH = 0.32;
    // Full emissive (255) blends every face toward this shade factor so emissive
    // faces read self-lit regardless of diffuse orientation.
    private static final double EMISSIVE_FULL_SHADE = 1.10;

    /** Renders the model to 384x384 packed ARGB pixels (row-major) at tick 0. */
    public static int[] render(CustomModelAst ast) {
        return renderAtTick(ast, 0);
    }

    /**
     * Renders at observation tick {@code tick} (BLINK emissive gating and the
     * PARTICLE phase are evaluated at this tick; the static preview is tick 0).
     *
     * @throws IllegalArgumentException if {@code tick} is negative (fixed message)
     */
    static int[] renderAtTick(CustomModelAst ast, int tick) {
        return renderInternal(ast, tick, SS);
    }

    /**
     * Internal render with explicit supersampling factor ({@code ss} 1 = native
     * sampling, 2 = full-quality 2x2 SSAA). Public entry points always use SS=2;
     * SS=1 exists only as the first {@link #renderToPng} budget fallback.
     */
    static int[] renderInternal(CustomModelAst ast, int tick, int ss) {
        if (tick < 0) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        if (ss != 1 && ss != 2) {
            throw new IllegalArgumentException("ss must be 1 or 2");
        }
        try {
            return renderChecked(ast, tick, ss);
        } catch (WorkerException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new WorkerException(CustomBlockErrorCode.MODEL_AST_INVALID, e);
        }
    }

    /**
     * Renders (SS=2, tick 0) and encodes PNG under the shared byte budget.
     * Over-budget images deterministically fall back to SS=1 and then to
     * progressive RGB bit-mask quantization (alpha stays 255) so real models
     * fit the budget; only inputs that still exceed it after the coarsest
     * step fail as {@link CustomBlockErrorCode#PNG_SIZE_LIMIT_EXCEEDED}.
     */
    public static byte[] renderToPng(CustomModelAst ast) {
        return renderToPngWithBudget(ast, CustomBlockContract.MAX_PNG_BYTES);
    }

    /** Budget-parameterised {@link #renderToPng} (package-private for fallback tests). */
    static byte[] renderToPngWithBudget(CustomModelAst ast, int maxBytes) {
        int[] full = render(ast);
        byte[] png = DeterministicPngCodec.encode(full, SIZE, SIZE);
        if (png.length <= maxBytes) {
            return png;
        }
        int[] nativePixels = renderInternal(ast, 0, 1);
        png = DeterministicPngCodec.encode(nativePixels, SIZE, SIZE);
        if (png.length <= maxBytes) {
            return png;
        }
        for (int dropBits = 1; dropBits <= 7; dropBits++) {
            byte[] quantized = DeterministicPngCodec.encode(quantizeRgb(nativePixels, dropBits), SIZE, SIZE);
            if (quantized.length <= maxBytes) {
                return quantized;
            }
        }
        throw new WorkerException(CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED);
    }

    /** Masks the low {@code dropBits} bits of every RGB channel; alpha is forced to 255. */
    static int[] quantizeRgb(int[] argb, int dropBits) {
        int mask = (0xFF << dropBits) & 0xFF;
        int[] out = new int[argb.length];
        for (int i = 0; i < argb.length; i++) {
            int px = argb[i];
            out[i] = 0xFF000000
                    | (((px >>> 16) & mask) << 16)
                    | (((px >>> 8) & mask) << 8)
                    | (px & mask);
        }
        return out;
    }

    private record Projector(
            double cx, double cy, double cz,
            double cosYaw, double sinYaw, double cosPitch, double sinPitch,
            double camDist,
            double scale, double offsetX, double offsetY) {

        /** Model point -> {screenX(ss px), screenY(ss px), eyeZ, invDepth}. */
        double[] project(double x, double y, double z) {
            double px = x - cx;
            double py = y - cy;
            double pz = z - cz;
            double x1 = px * cosYaw + pz * sinYaw;
            double z1 = -px * sinYaw + pz * cosYaw;
            double y2 = py * cosPitch - z1 * sinPitch;
            double z2 = py * sinPitch + z1 * cosPitch;
            double depth = z2 + camDist;
            double ux = x1 / depth;
            double uy = y2 / depth;
            return new double[] {offsetX + ux * scale, offsetY - uy * scale, z2, 1.0 / depth};
        }

        /** Rotates a direction (no translation) into camera space. */
        double[] rotate(double x, double y, double z) {
            double x1 = x * cosYaw + z * sinYaw;
            double z1 = -x * sinYaw + z * cosYaw;
            double y2 = y * cosPitch - z1 * sinPitch;
            double z2 = y * sinPitch + z1 * cosPitch;
            return new double[] {x1, y2, z2};
        }
    }

    private static int[] renderChecked(CustomModelAst ast, int tick, int ss) {
        if (ast == null) {
            throw new WorkerException(CustomBlockErrorCode.MODEL_AST_INVALID);
        }
        try {
            ast.validate();
        } catch (IllegalArgumentException e) {
            throw new WorkerException(CustomBlockErrorCode.MODEL_AST_INVALID, e);
        }

        // Material tiles (base colour pre-fill so every texel is opaque).
        Map<String, int[]> tiles = new HashMap<>();
        Map<String, CustomModelAst.Material> materials = new HashMap<>();
        for (CustomModelAst.Material material : ast.materials()) {
            tiles.put(material.id(),
                    ModelMaterialRasterizer.rasterizeMaterial(material, ast.resolution()));
            materials.put(material.id(), material);
        }
        int edge = ast.resolution().edge();

        double cosYaw = Math.cos(YAW_RAD);
        double sinYaw = Math.sin(YAW_RAD);
        double cosPitch = Math.cos(PITCH_RAD);
        double sinPitch = Math.sin(PITCH_RAD);

        // Bounding-box centre + radius for camera distance / framing.
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        for (CustomModelAst.Vertex v : ast.vertices()) {
            minX = Math.min(minX, v.x());
            maxX = Math.max(maxX, v.x());
            minY = Math.min(minY, v.y());
            maxY = Math.max(maxY, v.y());
            minZ = Math.min(minZ, v.z());
            maxZ = Math.max(maxZ, v.z());
        }
        double cx = (minX + maxX) / 2.0;
        double cy = (minY + maxY) / 2.0;
        double cz = (minZ + maxZ) / 2.0;
        double radius = 0.0;
        for (CustomModelAst.Vertex v : ast.vertices()) {
            double dx = v.x() - cx, dy = v.y() - cy, dz = v.z() - cz;
            radius = Math.max(radius, Math.sqrt(dx * dx + dy * dy + dz * dz));
        }
        if (!(radius > 0.0)) {
            radius = 1.0;
        }
        double camDist = radius * 2.5 + 1.0;

        // Unit-projection bounds over all vertices -> auto-fit scale/offsets.
        double minUx = Double.POSITIVE_INFINITY, maxUx = Double.NEGATIVE_INFINITY;
        double minUy = Double.POSITIVE_INFINITY, maxUy = Double.NEGATIVE_INFINITY;
        for (CustomModelAst.Vertex v : ast.vertices()) {
            double[] u = unitProject(v.x(), v.y(), v.z(), cx, cy, cz, cosYaw, sinYaw, cosPitch, sinPitch, camDist);
            minUx = Math.min(minUx, u[0]);
            maxUx = Math.max(maxUx, u[0]);
            minUy = Math.min(minUy, u[1]);
            maxUy = Math.max(maxUy, u[1]);
        }
        double contentW = Math.max(1e-9, maxUx - minUx);
        double contentH = Math.max(1e-9, maxUy - minUy);
        int ssSize = SIZE * ss;
        double margin = MARGIN_PER_SS * ss;
        double avail = ssSize - 2.0 * margin;
        double scale = Math.min(avail / contentW, avail / contentH);
        double offsetX = (ssSize - contentW * scale) / 2.0 - minUx * scale;
        double offsetY = (ssSize - contentH * scale) / 2.0 + maxUy * scale;
        Projector projector = new Projector(
                cx, cy, cz, cosYaw, sinYaw, cosPitch, sinPitch, camDist, scale, offsetX, offsetY);

        int ssW = ssSize;
        int[] buffer = new int[ssW * ssW];
        fillStudioBackground(buffer, ssW);
        float[] zBuffer = new float[ssW * ssW];
        java.util.Arrays.fill(zBuffer, Float.POSITIVE_INFINITY);

        drawGroundShadow(ast, projector, buffer, ssW);

        // Effective emissive per material at this tick (BLINK-gated). Models
        // without any effective emissive keep the exact legacy code path:
        // shade is untouched and no bloom buffer is allocated.
        Map<String, Integer> effectiveEmissive = effectiveEmissive(ast, materials, tick);
        boolean hasEmissive = effectiveEmissive.values().stream().anyMatch(v -> v > 0);
        float[] bloom = hasEmissive ? new float[ssW * ssW * 3] : null;

        long drawnPixels = 0;
        for (CustomModelAst.Polygon polygon : ast.polygons()) {
            int emissive = effectiveEmissive.getOrDefault(polygon.material(), 0);
            drawnPixels += drawPolygon(ast, polygon, tiles, materials.get(polygon.material()), edge,
                    emissive, bloom, projector, buffer, zBuffer, ssW);
        }
        if (drawnPixels == 0) {
            throw new WorkerException(CustomBlockErrorCode.MODEL_AST_INVALID);
        }
        if (bloom != null) {
            int bloomRadius = Math.max(1, (int) Math.round(BLOOM_RADIUS_SSPX * ss / (double) SS));
            compositeBloom(bloom, buffer, ssW, bloomRadius);
        }
        drawEffects(ast, projector, tick, buffer, ssW, ss);
        return downsample(buffer, ss);
    }

    /**
     * Effective emissive per material id at {@code tick}: a material referenced
     * by any BLINK emits only while at least one referencing BLINK is ON;
     * materials without a BLINK always emit at their own {@code emissive()}.
     */
    private static Map<String, Integer> effectiveEmissive(
            CustomModelAst ast, Map<String, CustomModelAst.Material> materials, int tick) {
        Set<String> blinked = new HashSet<>();
        Set<String> blinkOn = new HashSet<>();
        if (ast.effects() != null) {
            for (CustomModelAst.Effect effect : ast.effects()) {
                if (effect instanceof CustomModelAst.BlinkEffect blink && blink.materials() != null) {
                    boolean on = blinkIsOn(blink, tick);
                    for (String materialId : blink.materials()) {
                        blinked.add(materialId);
                        if (on) {
                            blinkOn.add(materialId);
                        }
                    }
                }
            }
        }
        Map<String, Integer> effective = new HashMap<>();
        for (CustomModelAst.Material material : materials.values()) {
            boolean gatedOff = blinked.contains(material.id()) && !blinkOn.contains(material.id());
            effective.put(material.id(), gatedOff ? 0 : material.emissive());
        }
        return effective;
    }

    /**
     * BLINK window: ON while the cycle position
     * {@code floorMod(tick - phaseTicks, periodTicks)} covers less than
     * {@code dutyPercent} percent of the period (wrap-aware).
     */
    private static boolean blinkIsOn(CustomModelAst.BlinkEffect blink, int tick) {
        int period = blink.periodTicks();
        if (period <= 0) {
            return false;
        }
        long pos = Math.floorMod((long) tick - blink.phaseTicks(), (long) period);
        return pos * 100L < (long) blink.dutyPercent() * period;
    }

    private static double[] unitProject(double x, double y, double z, double cx, double cy, double cz,
            double cosYaw, double sinYaw, double cosPitch, double sinPitch, double camDist) {
        double px = x - cx;
        double py = y - cy;
        double pz = z - cz;
        double x1 = px * cosYaw + pz * sinYaw;
        double z1 = -px * sinYaw + pz * cosYaw;
        double y2 = py * cosPitch - z1 * sinPitch;
        double z2 = py * sinPitch + z1 * cosPitch;
        double depth = z2 + camDist;
        return new double[] {x1 / depth, y2 / depth};
    }

    /** Vertical studio gradient (alpha 255), deterministic per row. */
    private static void fillStudioBackground(int[] buffer, int size) {
        int topR = (BG_TOP >>> 16) & 0xFF, topG = (BG_TOP >>> 8) & 0xFF, topB = BG_TOP & 0xFF;
        int botR = (BG_BOTTOM >>> 16) & 0xFF, botG = (BG_BOTTOM >>> 8) & 0xFF, botB = BG_BOTTOM & 0xFF;
        for (int y = 0; y < size; y++) {
            double t = size <= 1 ? 0.0 : (double) y / (size - 1);
            int r = (int) Math.round(topR + (botR - topR) * t);
            int g = (int) Math.round(topG + (botG - topG) * t);
            int b = (int) Math.round(topB + (botB - topB) * t);
            int px = 0xFF000000 | (r << 16) | (g << 8) | b;
            int row = y * size;
            for (int x = 0; x < size; x++) {
                buffer[row + x] = px;
            }
        }
    }

    private static void drawGroundShadow(
            CustomModelAst ast, Projector projector, int[] buffer, int size) {
        double w = ast.widthUnits();
        double d = ast.depthUnits();
        double[][] corners = {{0, 0, 0}, {w, 0, 0}, {w, 0, d}, {0, 0, d}};
        double minSx = Double.POSITIVE_INFINITY, maxSx = Double.NEGATIVE_INFINITY;
        double minSy = Double.POSITIVE_INFINITY, maxSy = Double.NEGATIVE_INFINITY;
        double sumX = 0, sumY = 0;
        for (double[] corner : corners) {
            double[] p = projector.project(corner[0], corner[1], corner[2]);
            minSx = Math.min(minSx, p[0]);
            maxSx = Math.max(maxSx, p[0]);
            minSy = Math.min(minSy, p[1]);
            maxSy = Math.max(maxSy, p[1]);
            sumX += p[0];
            sumY += p[1];
        }
        double centerX = sumX / corners.length;
        double centerY = sumY / corners.length;
        double rx = Math.max(1.0, (maxSx - minSx) / 2.0 * 0.92);
        double ry = Math.max(1.0, (maxSy - minSy) / 2.0 * 0.92);
        int x0 = clampInt((int) Math.floor(centerX - rx), 0, size - 1);
        int x1 = clampInt((int) Math.ceil(centerX + rx), 0, size - 1);
        int y0 = clampInt((int) Math.floor(centerY - ry), 0, size - 1);
        int y1 = clampInt((int) Math.ceil(centerY + ry), 0, size - 1);
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                double dx = (x + 0.5 - centerX) / rx;
                double dy = (y + 0.5 - centerY) / ry;
                double distSq = dx * dx + dy * dy;
                if (distSq <= 1.0) {
                    // Alpha-blend a soft shadow onto the opaque background:
                    // darken the existing pixel toward neutral grey (alpha stays 255).
                    double falloff = 1.0 - Math.sqrt(distSq);
                    double strength = 0.42 * falloff;
                    int idx = y * size + x;
                    int bg = buffer[idx];
                    int br = (bg >>> 16) & 0xFF;
                    int bgG = (bg >>> 8) & 0xFF;
                    int bb = bg & 0xFF;
                    int r = clampInt((int) Math.round(br * (1.0 - strength)), 0, 255);
                    int g = clampInt((int) Math.round(bgG * (1.0 - strength)), 0, 255);
                    int b = clampInt((int) Math.round(bb * (1.0 - strength)), 0, 255);
                    buffer[idx] = 0xFF000000 | (r << 16) | (g << 8) | b;
                }
            }
        }
    }

    private static long drawPolygon(CustomModelAst ast, CustomModelAst.Polygon polygon,
            Map<String, int[]> tiles, CustomModelAst.Material material, int edge,
            int emissive, float[] bloom,
            Projector projector, int[] buffer, float[] zBuffer, int size) {
        int[] tile = tiles.get(polygon.material());
        if (tile == null || material == null) {
            return 0;
        }
        java.util.List<Integer> indices = polygon.vertices();
        int n = indices.size();
        double[][] screen = new double[n][];
        double[][] model = new double[n][3];
        double[][] invDepth = new double[n][1];
        for (int i = 0; i < n; i++) {
            CustomModelAst.Vertex v = ast.vertices().get(indices.get(i));
            model[i][0] = v.x();
            model[i][1] = v.y();
            model[i][2] = v.z();
            double[] p = projector.project(v.x(), v.y(), v.z());
            screen[i] = new double[] {p[0], p[1]};
            invDepth[i][0] = p[3];
        }
        // Polygon normal: Newell's method in model space.
        double nx = 0, ny = 0, nz = 0;
        for (int i = 0; i < n; i++) {
            double[] a = model[i];
            double[] b = model[(i + 1) % n];
            nx += (a[1] - b[1]) * (a[2] + b[2]);
            ny += (a[2] - b[2]) * (a[0] + b[0]);
            nz += (a[0] - b[0]) * (a[1] + b[1]);
        }
        double normalLen = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (!(normalLen > 0.0)) {
            return 0;
        }
        nx /= normalLen;
        ny /= normalLen;
        nz /= normalLen;
        // Dominant axis selects planar projection: Y->(x,z), X->(z,y), Z->(x,y).
        double ax = Math.abs(nx), ay = Math.abs(ny), az = Math.abs(nz);
        int axis = (ay >= ax && ay >= az) ? 1 : (ax >= az ? 0 : 2);
        // Camera-space normal, flipped to face the camera for lighting.
        double[] cn = projector.rotate(nx, ny, nz);
        double clen = Math.sqrt(cn[0] * cn[0] + cn[1] * cn[1] + cn[2] * cn[2]);
        double camNx = cn[0] / clen, camNy = cn[1] / clen, camNz = cn[2] / clen;
        // Camera sits at negative eye-z looking toward +z: facing normals have z < 0.
        if (camNz > 0) {
            camNx = -camNx;
            camNy = -camNy;
            camNz = -camNz;
        }
        // Three-point lighting (directions toward each light, camera space):
        // key upper-left-front, fill right-front, top overhead slightly behind
        // the model. The fill is deliberately much weaker than the key and the
        // top light only catches upward faces, so the three visible box-face
        // orientations (top / left-front / right-front) stay clearly separated
        // in diffuse even before specular is added; the previous symmetric
        // key/fill pair left the two side faces within ~0.1 luminance levels.
        double[][] lights = {
            {-0.50, 0.55, -0.65},
            {0.90, 0.05, -0.40},
            {0.05, 0.95, 0.20}};
        double[] weights = {1.0, 0.32, 0.60};
        float rough = material.roughness() / 255.0f;
        float metal = material.metallic() / 255.0f;
        // Broad sheen lobe for metals (low exponent) whose half-vector alignment
        // differs per face orientation, sharpening only for smooth dielectrics.
        double shininess = 5.0 + (1.0 - rough) * 7.0 + (1.0 - metal) * (1.0 - rough) * 30.0;
        // Specular strength grows as roughness falls and with metallic, but stays
        // small for dielectrics so white/bright materials do not blow out.
        double specFactor = (0.04 + 0.50 * (1.0 - rough)) * (0.18 + 0.82 * metal) * 1.35;
        double diffuse = 0.0;
        double specSum = 0.0;
        for (int li = 0; li < lights.length; li++) {
            double lx = lights[li][0], ly = lights[li][1], lz = lights[li][2];
            double llen = Math.sqrt(lx * lx + ly * ly + lz * lz);
            lx /= llen;
            ly /= llen;
            lz /= llen;
            diffuse += weights[li] * Math.max(0.0, camNx * lx + camNy * ly + camNz * lz);
            // Half-vector Blinn specular against a fixed view direction (0,0,-1).
            double hx = lx, hy = ly, hz = lz - 1.0;
            double hlen = Math.sqrt(hx * hx + hy * hy + hz * hz);
            hx /= hlen;
            hy /= hlen;
            hz /= hlen;
            double ndh = Math.max(0.0, camNx * hx + camNy * hy + camNz * hz);
            specSum += weights[li] * Math.pow(ndh, shininess);
        }
        diffuse = Math.min(diffuse, 1.0);
        // Cap total specular so a face aligned with a half-vector gets a readable
        // sheen highlight, never a full white wash.
        double spec = Math.min(specSum * specFactor, 0.16);
        // Metals reflect diffusely less than dielectrics, but keep an ambient
        // floor so dark-metal faces still separate from the light background.
        // Shade is bounded by construction: diffuse <= 1.0 (clamped above) and
        // the metal factor <= 1.0, so shade <= 0.40 + 0.54 = 0.94 — white faces
        // stay below saturation and only the capped specular term can add a
        // small highlight on bright materials. (Emissive can still push the
        // final RGB past 255; packing handles that hue-preservingly.)
        double diffuseTerm = diffuse * (1.0 - 0.35 * metal);
        double shade = 0.40 + 0.54 * diffuseTerm;

        long drawn = 0;
        int[][] tris = n == 3 ? new int[][] {{0, 1, 2}} : new int[][] {{0, 1, 2}, {0, 2, 3}};
        for (int[] tri : tris) {
            drawn += drawTriangle(tri, screen, model, invDepth, axis, tile, edge,
                    shade, spec, metal, emissive, bloom, buffer, zBuffer, size);
        }
        return drawn;
    }

    private static long drawTriangle(int[] tri, double[][] screen, double[][] model, double[][] invDepth,
            int axis, int[] tile, int edge, double shade, double spec, float metal,
            int emissive, float[] bloom,
            int[] buffer, float[] zBuffer, int size) {
        double x0 = screen[tri[0]][0], y0 = screen[tri[0]][1];
        double x1 = screen[tri[1]][0], y1 = screen[tri[1]][1];
        double x2 = screen[tri[2]][0], y2 = screen[tri[2]][1];
        double area2 = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0);
        if (Math.abs(area2) < 1e-9) {
            return 0;
        }
        int minX = clampInt((int) Math.floor(Math.min(x0, Math.min(x1, x2))), 0, size - 1);
        int maxX = clampInt((int) Math.ceil(Math.max(x0, Math.max(x1, x2))), 0, size - 1);
        int minY = clampInt((int) Math.floor(Math.min(y0, Math.min(y1, y2))), 0, size - 1);
        int maxY = clampInt((int) Math.ceil(Math.max(y0, Math.max(y1, y2))), 0, size - 1);
        double q0 = invDepth[tri[0]][0], q1 = invDepth[tri[1]][0], q2 = invDepth[tri[2]][0];
        long drawn = 0;
        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                double px = x + 0.5;
                double py = y + 0.5;
                double w0 = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) / area2;
                double w1 = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) / area2;
                double w2 = 1.0 - w0 - w1;
                if (w0 < -1e-9 || w1 < -1e-9 || w2 < -1e-9) {
                    continue;
                }
                double denom = w0 * q0 + w1 * q1 + w2 * q2;
                if (!(denom > 0.0)) {
                    continue;
                }
                double eyeZ = 1.0 / denom;
                int idx = y * size + x;
                if (eyeZ >= zBuffer[idx]) {
                    continue;
                }
                // Perspective-correct model-space position.
                double mx = (w0 * model[tri[0]][0] * q0 + w1 * model[tri[1]][0] * q1
                        + w2 * model[tri[2]][0] * q2) / denom;
                double my = (w0 * model[tri[0]][1] * q0 + w1 * model[tri[1]][1] * q1
                        + w2 * model[tri[2]][1] * q2) / denom;
                double mz = (w0 * model[tri[0]][2] * q0 + w1 * model[tri[1]][2] * q1
                        + w2 * model[tri[2]][2] * q2) / denom;
                double u;
                double v;
                if (axis == 1) {
                    u = mx;
                    v = mz;
                } else if (axis == 0) {
                    u = mz;
                    v = my;
                } else {
                    u = mx;
                    v = my;
                }
                int tu = Math.floorMod((int) Math.floor(u), edge);
                int tv = Math.floorMod((int) Math.floor(v), edge);
                int texel = tile[tv * edge + tu];
                int baseR = (texel >>> 16) & 0xFF;
                int baseG = (texel >>> 8) & 0xFF;
                int baseB = texel & 0xFF;
                // Specular tint mixes toward white (more for metals) so a dark
                // metal still shows a readable highlight instead of staying black.
                double whiteMix = 0.35 + 0.45 * metal;
                double specR = baseR * (1.0 - whiteMix) + 255.0 * whiteMix;
                double specG = baseG * (1.0 - whiteMix) + 255.0 * whiteMix;
                double specB = baseB * (1.0 - whiteMix) + 255.0 * whiteMix;
                // Self-emission blends the diffuse shade toward a uniform lit
                // factor (texture ratios are preserved because the texel colour
                // still multiplies the shade); emissive 0 keeps shade untouched.
                double shadeEff = shade;
                if (emissive > 0) {
                    double eFrac = emissive / 255.0;
                    shadeEff = shade + eFrac * (EMISSIVE_FULL_SHADE - shade);
                }
                buffer[idx] = packOpaqueRgb(
                        baseR * shadeEff + specR * spec,
                        baseG * shadeEff + specG * spec,
                        baseB * shadeEff + specB * spec);
                zBuffer[idx] = (float) eyeZ;
                if (bloom != null) {
                    // Z-buffer winner owns the pixel: assign (never accumulate)
                    // the texel-scaled emission feeding the bloom blur, or clear
                    // it when a non-emissive surface wins so no emission from a
                    // farther polygon drawn earlier leaks through the occluder.
                    int bi = idx * 3;
                    if (emissive > 0) {
                        double eFrac = emissive / 255.0;
                        bloom[bi] = (float) (baseR * eFrac);
                        bloom[bi + 1] = (float) (baseG * eFrac);
                        bloom[bi + 2] = (float) (baseB * eFrac);
                    } else {
                        bloom[bi] = 0.0f;
                        bloom[bi + 1] = 0.0f;
                        bloom[bi + 2] = 0.0f;
                    }
                }
                drawn++;
            }
        }
        return drawn;
    }

    /** Blurs the emissive buffer (fixed passes) and additively composites it. */
    private static void compositeBloom(float[] bloom, int[] buffer, int size, int radiusSspx) {
        float[] blurred = bloom;
        for (int pass = 0; pass < BLOOM_PASSES; pass++) {
            blurred = boxBlurHorizontal(blurred, size, size, radiusSspx);
            blurred = boxBlurVertical(blurred, size, size, radiusSspx);
        }
        for (int i = 0; i < buffer.length; i++) {
            int bi = i * 3;
            double addR = blurred[bi] * BLOOM_STRENGTH;
            double addG = blurred[bi + 1] * BLOOM_STRENGTH;
            double addB = blurred[bi + 2] * BLOOM_STRENGTH;
            if (addR == 0.0 && addG == 0.0 && addB == 0.0) {
                continue;
            }
            int px = buffer[i];
            buffer[i] = packOpaqueRgb(
                    ((px >>> 16) & 0xFF) + addR,
                    ((px >>> 8) & 0xFF) + addG,
                    (px & 0xFF) + addB);
        }
    }

    /** One separable horizontal box-blur pass over RGB float rows (edge-clamped average). */
    private static float[] boxBlurHorizontal(float[] src, int w, int h, int radius) {
        float[] out = new float[src.length];
        float[] prefix = new float[w + 1];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int c = 0; c < 3; c++) {
                prefix[0] = 0.0f;
                for (int x = 0; x < w; x++) {
                    prefix[x + 1] = prefix[x] + src[(row + x) * 3 + c];
                }
                for (int x = 0; x < w; x++) {
                    int lo = Math.max(0, x - radius);
                    int hi = Math.min(w - 1, x + radius);
                    out[(row + x) * 3 + c] = (prefix[hi + 1] - prefix[lo]) / (hi - lo + 1);
                }
            }
        }
        return out;
    }

    /** One separable vertical box-blur pass over RGB float columns (edge-clamped average). */
    private static float[] boxBlurVertical(float[] src, int w, int h, int radius) {
        float[] out = new float[src.length];
        float[] prefix = new float[h + 1];
        for (int x = 0; x < w; x++) {
            for (int c = 0; c < 3; c++) {
                prefix[0] = 0.0f;
                for (int y = 0; y < h; y++) {
                    prefix[y + 1] = prefix[y] + src[(y * w + x) * 3 + c];
                }
                for (int y = 0; y < h; y++) {
                    int lo = Math.max(0, y - radius);
                    int hi = Math.min(h - 1, y + radius);
                    out[(y * w + x) * 3 + c] = (prefix[hi + 1] - prefix[lo]) / (hi - lo + 1);
                }
            }
        }
        return out;
    }

    /** GLOW halos then PARTICLE sparkles, in effect list order, overlaid on the SS buffer. */
    private static void drawEffects(CustomModelAst ast, Projector projector, int tick, int[] buffer, int size, int ss) {
        if (ast.effects() == null) {
            return;
        }
        for (int index = 0; index < ast.effects().size(); index++) {
            CustomModelAst.Effect effect = ast.effects().get(index);
            if (effect instanceof CustomModelAst.GlowEffect glow) {
                drawGlow(projector, glow, buffer, size, ss);
            } else if (effect instanceof CustomModelAst.ParticleEffect particle) {
                drawParticles(projector, particle, index, tick, buffer, size, ss);
            }
            // BLINK is handled through effective emissive above.
        }
    }

    private static void drawGlow(Projector projector, CustomModelAst.GlowEffect glow, int[] buffer, int size, int ss) {
        double[] p = projector.project(glow.x(), glow.y(), glow.z());
        double invDepth = p[3];
        if (!(invDepth > 0.0)) {
            return;
        }
        double cx = p[0];
        double cy = p[1];
        // Model-unit radius -> screen px via the local projection scale. The
        // 2px floor is an SS=2 constant: scale it by ss/2 so SS=1 halos keep
        // the same output-space size (floor 1px at SS=1) instead of doubling.
        double radiusPx = Math.max(2.0 * ss / 2.0, glow.radius() * projector.scale() * invDepth);
        if (!(radiusPx > 0.0) || cx + radiusPx < 0.0 || cy + radiusPx < 0.0
                || cx - radiusPx > size - 1 || cy - radiusPx > size - 1) {
            return;
        }
        int x0 = clampInt((int) Math.floor(cx - radiusPx), 0, size - 1);
        int x1 = clampInt((int) Math.ceil(cx + radiusPx), 0, size - 1);
        int y0 = clampInt((int) Math.floor(cy - radiusPx), 0, size - 1);
        int y1 = clampInt((int) Math.ceil(cy + radiusPx), 0, size - 1);
        int cr = (glow.colorRgb() >>> 16) & 0xFF;
        int cg = (glow.colorRgb() >>> 8) & 0xFF;
        int cb = glow.colorRgb() & 0xFF;
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                double dx = x + 0.5 - cx;
                double dy = y + 0.5 - cy;
                double dist = Math.sqrt(dx * dx + dy * dy);
                if (dist >= radiusPx) {
                    continue;
                }
                double t = 1.0 - dist / radiusPx;
                double strength = 0.80 * t * t;
                addToPixel(buffer, y * size + x, cr, cg, cb, strength);
            }
        }
    }

    private static void drawParticles(Projector projector, CustomModelAst.ParticleEffect particle,
            int effectIndex, int tick, int[] buffer, int size, int ss) {
        int colorRgb = particleColorRgb(particle.particleId());
        int cr = (colorRgb >>> 16) & 0xFF;
        int cg = (colorRgb >>> 8) & 0xFF;
        int cb = colorRgb & 0xFF;
        int period = particle.periodTicks();
        double phase = period > 0 ? Math.floorMod(tick, period) / (double) period : 0.0;
        double spread = particle.spread();
        for (int i = 0; i < particle.count(); i++) {
            // Seeded by effect index, particle index, anchor and colour: the
            // same (effect, tick) always yields the same sparkle field.
            long seed = 0x9E3779B97F4A7C15L
                    ^ ((effectIndex + 1L) * 0xBF58476D1CE4E5B9L)
                    ^ ((i + 1L) * 0x94D049BB133111EBL)
                    ^ (((long) particle.x() << 40) ^ ((long) particle.y() << 20) ^ (long) particle.z())
                    ^ ((long) colorRgb << 32);
            long h1 = ModelMaterialRasterizer.splitMix64(seed);
            long h2 = ModelMaterialRasterizer.splitMix64(h1);
            long h3 = ModelMaterialRasterizer.splitMix64(h2);
            double dx = (unitFromHash(h1) * 2.0 - 1.0) * spread;
            double dy = (unitFromHash(h2) * 2.0 - 1.0) * spread + phase * (spread * 0.5 + 2.0);
            double dz = (unitFromHash(h3) * 2.0 - 1.0) * spread;
            double[] p = projector.project(particle.x() + dx, particle.y() + dy, particle.z() + dz);
            double invDepth = p[3];
            if (!(invDepth > 0.0)) {
                continue;
            }
            double cx = p[0];
            double cy = p[1];
            double perUnitPx = projector.scale() * invDepth;
            // Sparkle radius constants are SS=2 px: scale the fixed parts by
            // ss/2 (perUnitPx already tracks the SS buffer size) so SS=1
            // sparkles match their SS=2 output-space size instead of doubling.
            double ssScale = ss / 2.0;
            double radiusPx = Math.min(6.0 * ssScale, Math.max(2.5 * ssScale, 1.5 * ssScale + perUnitPx * 0.08));
            if (cx + radiusPx < 0.0 || cy + radiusPx < 0.0
                    || cx - radiusPx > size - 1 || cy - radiusPx > size - 1) {
                continue;
            }
            int x0 = clampInt((int) Math.floor(cx - radiusPx), 0, size - 1);
            int x1 = clampInt((int) Math.ceil(cx + radiusPx), 0, size - 1);
            int y0 = clampInt((int) Math.floor(cy - radiusPx), 0, size - 1);
            int y1 = clampInt((int) Math.ceil(cy + radiusPx), 0, size - 1);
            for (int y = y0; y <= y1; y++) {
                for (int x = x0; x <= x1; x++) {
                    double ddx = x + 0.5 - cx;
                    double ddy = y + 0.5 - cy;
                    double dist = Math.sqrt(ddx * ddx + ddy * ddy);
                    if (dist >= radiusPx) {
                        continue;
                    }
                    double t = 1.0 - dist / radiusPx;
                    addToPixel(buffer, y * size + x, cr, cg, cb, 0.95 * t * t);
                }
            }
        }
    }

    /** Fixed preview colour per allow-listed particle id (unknown ids never pass validation). */
    private static int particleColorRgb(String particleId) {
        if (particleId == null) {
            return 0xFFFFFF;
        }
        return switch (particleId) {
            case "minecraft:flame" -> 0xFF8C2E;
            case "minecraft:crit" -> 0xE8E8E8;
            case "minecraft:happy_villager" -> 0x66DD66;
            case "minecraft:heart" -> 0xFF4D6D;
            case "minecraft:glow" -> 0x7FE7FF;
            case "minecraft:dust" -> 0xD8C8A8;
            case "minecraft:smoke" -> 0x9A9A9A;
            case "minecraft:note" -> 0xFFD94D;
            case "minecraft:end_rod" -> 0xFFF2C8;
            default -> 0xFFFFFF;
        };
    }

    private static double unitFromHash(long hash) {
        return (hash >>> 11) * 0x1.0p-53;
    }

    private static void addToPixel(int[] buffer, int idx, int cr, int cg, int cb, double strength) {
        int px = buffer[idx];
        buffer[idx] = packOpaqueRgb(
                ((px >>> 16) & 0xFF) + cr * strength,
                ((px >>> 8) & 0xFF) + cg * strength,
                (px & 0xFF) + cb * strength);
    }

    /**
     * Packs (possibly over-range) RGB doubles to opaque ARGB, hue-preserving
     * (B-268b): if the max channel exceeds 255 the whole triple is scaled by
     * {@code 255 / max} first, so a saturated yellow/red/green highlight keeps
     * its channel ratios instead of washing out to white. Neutral white
     * (equal channels) still packs to pure white and in-range colours are
     * rounded unchanged; alpha is always 255. Package-private for tests.
     */
    static int packOpaqueRgb(double r, double g, double b) {
        double max = Math.max(r, Math.max(g, b));
        if (!(max > 0.0)) {
            return 0xFF000000;
        }
        if (max > 255.0) {
            double scale = 255.0 / max;
            r *= scale;
            g *= scale;
            b *= scale;
        }
        int ri = clampInt((int) Math.round(Math.max(0.0, r)), 0, 255);
        int gi = clampInt((int) Math.round(Math.max(0.0, g)), 0, 255);
        int bi = clampInt((int) Math.round(Math.max(0.0, b)), 0, 255);
        return 0xFF000000 | (ri << 16) | (gi << 8) | bi;
    }

    private static int[] downsample(int[] buffer, int ssFactor) {
        if (ssFactor == 1) {
            return buffer;
        }
        int ssSize = SIZE * ssFactor;
        int[] out = new int[SIZE * SIZE];
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                int sx = x * ssFactor;
                int sy = y * ssFactor;
                int p0 = buffer[sy * ssSize + sx];
                int p1 = buffer[sy * ssSize + sx + 1];
                int p2 = buffer[(sy + 1) * ssSize + sx];
                int p3 = buffer[(sy + 1) * ssSize + sx + 1];
                int a = (((p0 >>> 24) & 0xFF) + ((p1 >>> 24) & 0xFF) + ((p2 >>> 24) & 0xFF) + ((p3 >>> 24) & 0xFF)) / 4;
                int r = (((p0 >>> 16) & 0xFF) + ((p1 >>> 16) & 0xFF) + ((p2 >>> 16) & 0xFF) + ((p3 >>> 16) & 0xFF)) / 4;
                int g = (((p0 >>> 8) & 0xFF) + ((p1 >>> 8) & 0xFF) + ((p2 >>> 8) & 0xFF) + ((p3 >>> 8) & 0xFF)) / 4;
                int b = ((p0 & 0xFF) + (p1 & 0xFF) + (p2 & 0xFF) + (p3 & 0xFF)) / 4;
                out[y * SIZE + x] = (a << 24) | (r << 16) | (g << 8) | b;
            }
        }
        return out;
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : Math.min(v, hi);
    }
}
