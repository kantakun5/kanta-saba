package dev.fugu.companion.client.cooking;

import dev.fugu.companion.client.cooking.DishVoxelSpec.VesselType;
import dev.fugu.companion.client.cooking.DishVoxelSpec.VoxelPart;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds baked quad meshes (Minecraft-style directional shading) for the 8 octagonal vessel
 * presets, up to 32 AI voxel parts, and extruded pixel-art plates from transparent PNG pixels.
 * Coordinates use a 1-block frame: {@code x,z ∈ [-0.5, 0.5]}, {@code y} up from the ground.
 * Pure Java — Fabric passes {@code int[] argb} pixels directly (e.g. from
 * {@code NativeImage#getPixelsABGR()} converted to ARGB) to {@link #buildFromRgbaPixels}.
 */
public final class DishVoxelMeshBuilder {

    public static final float PNG_PLATE_THICKNESS = 0.0625f;
    public static final int MAX_PNG_PIXELS_PER_DIM = 32;

    private static final double OCT_OFFSET = Math.PI / 8.0; // 22.5 degrees, flat side facing front

    private DishVoxelMeshBuilder() {}

    /** One shaded quad with an outward normal. Vertices may repeat for triangular fans. */
    public record BakedQuad(
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            float nx, float ny, float nz,
            int argb,
            boolean translucent) {

        public BakedQuad {
            x0 = finite(x0); y0 = finite(y0); z0 = finite(z0);
            x1 = finite(x1); y1 = finite(y1); z1 = finite(z1);
            x2 = finite(x2); y2 = finite(y2); z2 = finite(z2);
            x3 = finite(x3); y3 = finite(y3); z3 = finite(z3);
            float len = (float) Math.sqrt((double) nx * nx + (double) ny * ny + (double) nz * nz);
            if (Float.isFinite(len) && len > 1e-6f) {
                nx /= len; ny /= len; nz /= len;
            } else {
                nx = 0f; ny = 1f; nz = 0f;
            }
            nx = finite(nx); ny = finite(ny); nz = finite(nz);
        }

        private static float finite(float v) {
            return Float.isFinite(v) ? v : 0f;
        }

        public float centerX() {
            return (x0 + x1 + x2 + x3) * 0.25f;
        }

        public float centerY() {
            return (y0 + y1 + y2 + y3) * 0.25f;
        }

        public float centerZ() {
            return (z0 + z1 + z2 + z3) * 0.25f;
        }

        public int alpha() {
            return (argb >>> 24) & 0xFF;
        }

        public boolean isDegenerate() {
            float minX = Math.min(Math.min(x0, x1), Math.min(x2, x3));
            float maxX = Math.max(Math.max(x0, x1), Math.max(x2, x3));
            float minY = Math.min(Math.min(y0, y1), Math.min(y2, y3));
            float maxY = Math.max(Math.max(y0, y1), Math.max(y2, y3));
            float minZ = Math.min(Math.min(z0, z1), Math.min(z2, z3));
            float maxZ = Math.max(Math.max(z0, z1), Math.max(z2, z3));
            return (maxX - minX) < 1e-7f && (maxY - minY) < 1e-7f && (maxZ - minZ) < 1e-7f;
        }
    }

    /** Baked mesh split into opaque and translucent quads (translucent drawn back-to-front). */
    public record DishMesh(List<BakedQuad> opaque, List<BakedQuad> translucent) {

        public static final DishMesh EMPTY = new DishMesh(List.of(), List.of());

        public DishMesh {
            opaque = opaque == null ? List.of() : opaque.stream().filter(q -> q != null).toList();
            translucent = translucent == null ? List.of() : translucent.stream().filter(q -> q != null).toList();
        }

        public static DishMesh empty() {
            return EMPTY;
        }

        public List<BakedQuad> allQuads() {
            List<BakedQuad> all = new ArrayList<>(opaque.size() + translucent.size());
            all.addAll(opaque);
            all.addAll(translucent);
            return all;
        }

        public int quadCount() {
            return opaque.size() + translucent.size();
        }

        public boolean isEmpty() {
            return opaque.isEmpty() && translucent.isEmpty();
        }
    }

    // ------------------------------------------------------------------ entry points

    public static DishMesh buildFromVoxel(DishVoxelSpec spec) {
        DishVoxelSpec safe = spec == null ? DishVoxelSpec.ofVessel(VesselType.PLATE, "") : spec;
        Sink sink = new Sink();
        buildVessel(sink, safe);
        if (safe.parts().isEmpty()) {
            // Classic dishes have no voxelJson parts: plate a generic mound of food on the
            // vessel so the preview does not read as an empty board/plate/pot (P2-14).
            addFallbackPlating(sink, safe);
        }
        for (VoxelPart part : safe.parts()) {
            if (part == null) {
                continue;
            }
            boolean translucent = part.isTranslucent();
            if (part.isDisc()) {
                addDisc(sink, part.x(), part.y(), part.z(), part.r(), part.h(), part.argb(), translucent);
            } else {
                addBox(sink, part.x(), part.y(), part.z(), part.w(), part.h(), part.d(), part.ryDeg(), part.argb(), translucent);
            }
        }
        return sink.finish();
    }

    /**
     * Builds the vessel plus an extruded pixel-art plate over it. {@code argb} is row-major
     * ARGB (alpha in the top byte), produced from a transparent PNG (inputs over 32px on an
     * edge are nearest-neighbour downscaled, aspect preserved) — on the Fabric side from
     * {@code NativeImage} pixels converted once, never per-frame.
     */
    public static DishMesh buildFromRgbaPixels(DishVoxelSpec spec, int[] argb, int width, int height) {
        DishVoxelSpec safe = spec == null ? DishVoxelSpec.ofVessel(VesselType.PLATE, "") : spec;
        Sink sink = new Sink();
        buildVessel(sink, safe);
        if (argb == null || width <= 0 || height <= 0 || (long) width * (long) height > argb.length) {
            return sink.finish();
        }
        // Oversized inputs are nearest-neighbour downscaled (aspect preserved, longest
        // edge <= 32) instead of being cropped to the top-left 32x32 region; every
        // neighbour lookup below uses the resampled dimensions.
        int[] srcPixels = argb;
        int srcW = width;
        int srcH = height;
        if (width > MAX_PNG_PIXELS_PER_DIM || height > MAX_PNG_PIXELS_PER_DIM) {
            double scale = MAX_PNG_PIXELS_PER_DIM / (double) Math.max(width, height);
            int nw = Math.max(1, Math.min(MAX_PNG_PIXELS_PER_DIM, (int) Math.round(width * scale)));
            int nh = Math.max(1, Math.min(MAX_PNG_PIXELS_PER_DIM, (int) Math.round(height * scale)));
            srcPixels = new int[nw * nh];
            for (int py = 0; py < nh; py++) {
                int sy = Math.min(height - 1, (int) ((py + 0.5) * height / nh));
                for (int px = 0; px < nw; px++) {
                    int sx = Math.min(width - 1, (int) ((px + 0.5) * width / nw));
                    srcPixels[py * nw + px] = argb[sy * width + sx];
                }
            }
            srcW = nw;
            srcH = nh;
        }
        int w = srcW;
        int h = srcH;
        float baseY = vesselTopY(safe.vessel());
        float thickness = PNG_PLATE_THICKNESS;
        float topY = baseY + thickness;
        float cell = 0.8f / Math.max(w, h);
        float totalW = cell * w;
        float totalD = cell * h;
        float x0All = -totalW / 2f;
        float z0All = -totalD / 2f;

        for (int py = 0; py < h; py++) {
            for (int px = 0; px < w; px++) {
                int srcIndex = py * w + px;
                int pixel = srcPixels[srcIndex];
                int alpha = (pixel >>> 24) & 0xFF;
                if (alpha < 32) {
                    continue;
                }
                boolean translucent = alpha < 255;
                float x0 = x0All + px * cell;
                float x1 = x0 + cell;
                float z0 = z0All + py * cell;
                float z1 = z0 + cell;
                // Top (+Y, unshaded) and bottom (-Y, 0.55 shade).
                sink.add(quad(
                        x0, topY, z0, x0, topY, z1, x1, topY, z1, x1, topY, z0,
                        0f, 1f, 0f, pixel, translucent));
                sink.add(quad(
                        x0, baseY, z1, x0, baseY, z0, x1, baseY, z0, x1, baseY, z1,
                        0f, -1f, 0f, shade(pixel, 0.55f), translucent));
                // Exposed side faces only. Winding is outward CCW:
                // dot((B-A) x (C-B), N) > 0 for every face (MC PER_FACE_LIGHTING).
                if (!visible(srcPixels, w, h, px, py - 1)) {
                    sink.add(quad(x0, baseY, z0, x0, topY, z0, x1, topY, z0, x1, baseY, z0,
                            0f, 0f, -1f, shade(pixel, 0.8f), translucent));
                }
                if (!visible(srcPixels, w, h, px, py + 1)) {
                    sink.add(quad(x0, baseY, z1, x1, baseY, z1, x1, topY, z1, x0, topY, z1,
                            0f, 0f, 1f, shade(pixel, 0.8f), translucent));
                }
                if (!visible(srcPixels, w, h, px - 1, py)) {
                    sink.add(quad(x0, baseY, z1, x0, topY, z1, x0, topY, z0, x0, baseY, z0,
                            -1f, 0f, 0f, shade(pixel, 0.65f), translucent));
                }
                if (!visible(srcPixels, w, h, px + 1, py)) {
                    sink.add(quad(x1, baseY, z0, x1, topY, z0, x1, topY, z1, x1, baseY, z1,
                            1f, 0f, 0f, shade(pixel, 0.65f), translucent));
                }
            }
        }
        return sink.finish();
    }

    /** Convenience: parse a visual record, preferring voxel parts, else the extruded PNG plate. */
    public static DishMesh buildFromVisualData(CookingVisualData visual, int[] argbPixels, int pngWidth, int pngHeight) {
        if (visual == null) {
            return DishMesh.empty();
        }
        DishVoxelSpec spec =
                DishVoxelSpec.parse(
                        visual.vessel(),
                        visual.vesselColor(),
                        visual.vesselRimColor(),
                        visual.fillColor(),
                        visual.voxelJson(),
                        visual.dishName());
        if (visual.hasVoxel()) {
            return buildFromVoxel(spec);
        }
        if (argbPixels != null && argbPixels.length > 0) {
            return buildFromRgbaPixels(spec, argbPixels, pngWidth, pngHeight);
        }
        return buildFromVoxel(spec);
    }

    /** Base Y at which food parts / the PNG plate rest on each vessel. */
    public static float vesselTopY(VesselType vessel) {
        if (vessel == null) {
            return 0.10f;
        }
        return switch (vessel) {
            case BOARD -> 0.085f;
            case PLATE -> 0.105f;
            case RAMEN -> 0.325f;
            case SKILLET -> 0.135f;
            case DONABE -> 0.275f;
            case CAULDRON -> 0.395f;
            case PARFAIT -> 0.425f;
            case NONE -> 0.0f;
        };
    }

    // ------------------------------------------------------------------ vessel presets

    private static void buildVessel(Sink sink, DishVoxelSpec spec) {
        int vesselColor = spec.vesselColor();
        int rimColor = spec.vesselRimColor();
        int fillColor = spec.fillColor();
        switch (spec.vessel()) {
            case BOARD -> {
                // Flat wooden board; sushi/sashimi dishes get two geta legs underneath.
                addBox(sink, 0f, 0.06f, 0f, 0.86f, 0.05f, 0.56f, 0f, vesselColor, false);
                addBox(sink, 0f, 0.087f, 0f, 0.74f, 0.012f, 0.44f, 0f, shade(vesselColor, 1.12f), false);
                if (spec.usesSushiGeta()) {
                    addBox(sink, -0.28f, 0.018f, 0f, 0.09f, 0.036f, 0.42f, 0f, rimColor, false);
                    addBox(sink, 0.28f, 0.018f, 0f, 0.09f, 0.036f, 0.42f, 0f, rimColor, false);
                }
            }
            case PLATE -> {
                addFrustum(sink, 0.02f, 0.07f, 0.26f, 0.44f, vesselColor, false, false);
                addFrustum(sink, 0.07f, 0.105f, 0.44f, 0.465f, rimColor, false, false);
                addTopCap(sink, 0.105f, 0.40f, shade(vesselColor, 1.06f), false);
                addBottomCap(sink, 0.02f, 0.26f, shade(vesselColor, 0.55f), false);
            }
            case RAMEN -> {
                addDisc(sink, 0f, 0.035f, 0f, 0.23f, 0.05f, rimColor, false); // foot ring
                addFrustum(sink, 0.06f, 0.30f, 0.25f, 0.42f, vesselColor, false, false);
                addFrustum(sink, 0.30f, 0.34f, 0.42f, 0.445f, rimColor, false, false);
                addTopCap(sink, 0.325f, 0.385f, fillColor, false); // soup surface
                addBottomCap(sink, 0.06f, 0.25f, shade(vesselColor, 0.55f), false);
            }
            case SKILLET -> {
                addFrustum(sink, 0.03f, 0.12f, 0.24f, 0.40f, vesselColor, false, false);
                addFrustum(sink, 0.12f, 0.145f, 0.40f, 0.425f, rimColor, false, false);
                addTopCap(sink, 0.135f, 0.355f, fillColor, false); // sauce surface
                addBottomCap(sink, 0.03f, 0.24f, shade(vesselColor, 0.55f), false);
                // Handle extending along +X.
                addBox(sink, 0.55f, 0.11f, 0f, 0.34f, 0.035f, 0.09f, 0f, rimColor, false);
            }
            case DONABE -> {
                // Legless clay pot resting flat on the ground.
                addFrustum(sink, 0.04f, 0.26f, 0.28f, 0.42f, vesselColor, false, false);
                addFrustum(sink, 0.26f, 0.30f, 0.42f, 0.44f, rimColor, false, false);
                addTopCap(sink, 0.275f, 0.37f, fillColor, false); // stew surface
                addBottomCap(sink, 0.04f, 0.28f, shade(vesselColor, 0.55f), false);
                // Two ear handles on ±X.
                addBox(sink, -0.465f, 0.205f, 0f, 0.09f, 0.09f, 0.18f, 0f, rimColor, false);
                addBox(sink, 0.465f, 0.205f, 0f, 0.09f, 0.09f, 0.18f, 0f, rimColor, false);
            }
            case CAULDRON -> {
                // Four iron legs.
                for (float sx : new float[] {-0.26f, 0.26f}) {
                    for (float sz : new float[] {-0.26f, 0.26f}) {
                        addBox(sink, sx, 0.08f, sz, 0.09f, 0.16f, 0.09f, 0f, vesselColor, false);
                    }
                }
                addFrustum(sink, 0.16f, 0.38f, 0.30f, 0.44f, vesselColor, false, false);
                addFrustum(sink, 0.38f, 0.42f, 0.44f, 0.465f, rimColor, false, false);
                addTopCap(sink, 0.395f, 0.39f, fillColor, false); // stew surface
                addBottomCap(sink, 0.16f, 0.30f, shade(vesselColor, 0.55f), false);
                addBox(sink, -0.475f, 0.31f, 0f, 0.07f, 0.08f, 0.16f, 0f, rimColor, false);
                addBox(sink, 0.475f, 0.31f, 0f, 0.07f, 0.08f, 0.16f, 0f, rimColor, false);
            }
            case PARFAIT -> {
                int glass = withAlpha(vesselColor, 160);
                int glassRim = withAlpha(rimColor, 170);
                addDisc(sink, 0f, 0.02f, 0f, 0.20f, 0.035f, glassRim, true); // foot
                addDisc(sink, 0f, 0.10f, 0f, 0.06f, 0.13f, glass, true); // stem
                // Inner dessert layer (opaque, visible through the glass).
                addFrustum(sink, 0.19f, 0.36f, 0.13f, 0.25f, fillColor, false, true);
                addTopCap(sink, 0.36f, 0.25f, shade(fillColor, 1.05f), false);
                // Glass wall (translucent) + rim.
                addFrustum(sink, 0.16f, 0.42f, 0.11f, 0.30f, glass, true, false);
                addFrustum(sink, 0.42f, 0.45f, 0.30f, 0.315f, glassRim, true, false);
                addBottomCap(sink, 0.16f, 0.11f, withAlpha(shade(glass, 0.55f), 160), true);
            }
            case NONE -> {
                // No vessel — food parts / PNG plate float at ground level.
            }
        }
    }

    /**
     * Generic plating for vessel-only specs (classic dishes without {@code voxelJson}):
     * a recognizable mound of food on each vessel instead of an empty board/plate/pot.
     * Every part goes through {@link #addBox} so all quads stay outward CCW. {@code NONE}
     * has no vessel to plate on and stays empty; specs carrying AI parts never reach here.
     */
    private static void addFallbackPlating(Sink sink, DishVoxelSpec spec) {
        switch (spec.vessel()) {
            case BOARD -> {
                // Sashimi-style slices fanned over the board (e.g. ふぐ刺し) with shiso/radish garnish.
                int fish = fillOr(spec, 0xFFF3D9CF);
                float[] sliceRy = {-18f, -9f, 0f, 9f, 18f};
                for (int i = 0; i < 5; i++) {
                    int color = i % 2 == 0 ? fish : shade(fish, 0.88f);
                    addBox(sink, -0.28f + i * 0.14f, 0.101f, -0.09f, 0.18f, 0.016f, 0.15f, sliceRy[i], color, false);
                }
                for (int i = 0; i < 3; i++) {
                    addBox(sink, -0.14f + i * 0.14f, 0.117f, -0.09f, 0.16f, 0.016f, 0.13f, -sliceRy[i + 1], shade(fish, 0.92f), false);
                }
                addBox(sink, -0.20f, 0.099f, 0.15f, 0.17f, 0.012f, 0.11f, 24f, 0xFF3F8F3A, false); // shiso leaf
                addBox(sink, 0.16f, 0.099f, 0.16f, 0.17f, 0.012f, 0.11f, -18f, shade(0xFF3F8F3A, 0.85f), false);
                addBox(sink, 0.30f, 0.116f, 0.13f, 0.13f, 0.045f, 0.10f, 10f, 0xFFFBF6EC, false); // radish mound
                addBox(sink, 0.30f, 0.149f, 0.13f, 0.07f, 0.02f, 0.06f, -15f, 0xFFD93B26, false); // chili on radish
                addBox(sink, -0.32f, 0.107f, 0.14f, 0.11f, 0.028f, 0.06f, 32f, 0xFFF0D24A, false); // lemon wedge
            }
            case PLATE -> {
                // Three-tier main mound in the fill color, green sides and a red accent.
                int main = fillOr(spec, 0xFFC46B2B);
                addBox(sink, 0f, 0.14f, 0f, 0.44f, 0.07f, 0.44f, 14f, main, false);
                addBox(sink, 0f, 0.205f, 0f, 0.32f, 0.06f, 0.32f, -9f, shade(main, 1.10f), false);
                addBox(sink, 0f, 0.26f, 0f, 0.20f, 0.05f, 0.20f, 22f, shade(main, 1.20f), false);
                addBox(sink, -0.26f, 0.125f, -0.16f, 0.13f, 0.04f, 0.09f, 18f, 0xFF5A9E3F, false);
                addBox(sink, 0.25f, 0.125f, 0.17f, 0.13f, 0.04f, 0.09f, -24f, shade(0xFF5A9E3F, 0.90f), false);
                addBox(sink, -0.05f, 0.12f, 0.27f, 0.10f, 0.03f, 0.07f, 8f, 0xFFD93B26, false);
            }
            case RAMEN -> {
                // Noodle mound over the soup surface, egg, chashu slices and negi scatter.
                int noodle = 0xFFF2D38B;
                addBox(sink, 0f, 0.35f, 0f, 0.42f, 0.05f, 0.42f, 12f, noodle, false);
                addBox(sink, -0.04f, 0.39f, 0.02f, 0.28f, 0.03f, 0.28f, -18f, shade(noodle, 0.94f), false);
                addBox(sink, -0.15f, 0.42f, -0.11f, 0.14f, 0.07f, 0.11f, 22f, 0xFFFFF5E6, false); // egg white
                addBox(sink, -0.15f, 0.468f, -0.11f, 0.07f, 0.025f, 0.07f, 22f, 0xFFFFA81F, false); // yolk
                addBox(sink, 0.16f, 0.395f, 0.09f, 0.19f, 0.035f, 0.15f, -20f, 0xFFC97B5E, false); // chashu
                addBox(sink, 0.10f, 0.42f, -0.14f, 0.16f, 0.03f, 0.13f, 14f, shade(0xFFC97B5E, 0.90f), false);
                addBox(sink, -0.02f, 0.418f, -0.15f, 0.07f, 0.025f, 0.05f, 10f, 0xFF62B04A, false); // negi
                addBox(sink, 0.10f, 0.418f, 0.15f, 0.07f, 0.025f, 0.05f, -25f, 0xFF62B04A, false);
                addBox(sink, -0.19f, 0.388f, 0.10f, 0.07f, 0.025f, 0.05f, 40f, shade(0xFF62B04A, 0.9f), false);
            }
            case SKILLET -> {
                // Two-tier main serving in the fill color with vegetable sides on the sauce.
                int main = fillOr(spec, 0xFFC46B2B);
                addBox(sink, -0.03f, 0.17f, 0f, 0.40f, 0.07f, 0.30f, 8f, main, false);
                addBox(sink, -0.03f, 0.23f, 0f, 0.27f, 0.05f, 0.21f, -11f, shade(main, 1.10f), false);
                addBox(sink, -0.26f, 0.155f, 0.15f, 0.12f, 0.04f, 0.09f, 20f, 0xFF5A9E3F, false);
                addBox(sink, 0.24f, 0.155f, -0.16f, 0.12f, 0.04f, 0.09f, -17f, 0xFFD98E3F, false);
                addBox(sink, 0.18f, 0.152f, 0.18f, 0.10f, 0.035f, 0.07f, 30f, 0xFFD93B26, false);
            }
            case DONABE -> {
                // Stew ingredients rising from the surface around a central fill-color mound.
                int main = fillOr(spec, 0xFFD98E4A);
                addBox(sink, 0f, 0.31f, 0f, 0.26f, 0.07f, 0.26f, 16f, main, false);
                addBox(sink, -0.17f, 0.305f, -0.12f, 0.15f, 0.06f, 0.12f, 24f, 0xFFFF9E3D, false); // carrot
                addBox(sink, 0.18f, 0.30f, 0.13f, 0.14f, 0.05f, 0.11f, -14f, 0xFFB8543E, false); // meat
                addBox(sink, -0.14f, 0.30f, 0.16f, 0.12f, 0.05f, 0.10f, 8f, 0xFFFBF0DC, false); // tofu
                addBox(sink, 0.16f, 0.305f, -0.14f, 0.12f, 0.06f, 0.10f, -28f, 0xFF62B04A, false); // greens
                addBox(sink, 0.02f, 0.355f, 0.03f, 0.10f, 0.02f, 0.08f, 12f, shade(0xFF62B04A, 1.1f), false);
            }
            case CAULDRON -> {
                // Hearty chunks plus pale bubble cubes on the stew surface.
                int main = fillOr(spec, 0xFFC46B2B);
                addBox(sink, 0f, 0.435f, 0f, 0.28f, 0.08f, 0.28f, 14f, main, false);
                addBox(sink, -0.19f, 0.425f, -0.13f, 0.16f, 0.06f, 0.13f, 22f, 0xFFFF9E3D, false);
                addBox(sink, 0.20f, 0.42f, 0.14f, 0.15f, 0.05f, 0.12f, -18f, 0xFF8E6BC8, false); // bizarre mushroom
                addBox(sink, -0.15f, 0.42f, 0.17f, 0.13f, 0.05f, 0.11f, 8f, 0xFFFBF0DC, false);
                addBox(sink, 0.17f, 0.425f, -0.15f, 0.13f, 0.06f, 0.11f, -24f, 0xFF62B04A, false);
                addBox(sink, -0.07f, 0.49f, -0.05f, 0.09f, 0.03f, 0.09f, 10f, 0xFFBFE8C8, false); // bubble
                addBox(sink, 0.09f, 0.488f, 0.07f, 0.07f, 0.026f, 0.07f, -16f, 0xFFD8F2C8, false);
            }
            case PARFAIT -> {
                // Cream inside the glass, a dollop over the rim, berries and a wafer stick.
                int creamTop = fillOr(spec, 0xFFFFC7D9);
                addBox(sink, 0f, 0.385f, 0f, 0.30f, 0.05f, 0.30f, 0f, 0xFFFFF1DE, false);
                addBox(sink, 0f, 0.475f, 0f, 0.34f, 0.05f, 0.34f, 18f, 0xFFFFF7EC, false);
                addBox(sink, 0f, 0.522f, 0f, 0.22f, 0.045f, 0.22f, -12f, shade(creamTop, 1.05f), false);
                addBox(sink, -0.07f, 0.58f, -0.04f, 0.08f, 0.07f, 0.08f, 15f, 0xFFE23B3B, false); // strawberry
                addBox(sink, 0.08f, 0.575f, 0.06f, 0.07f, 0.06f, 0.07f, -20f, 0xFF4A5FD9, false); // blueberry
                addBox(sink, 0.01f, 0.555f, -0.09f, 0.09f, 0.02f, 0.06f, 30f, 0xFF62B04A, false); // mint leaf
                addBox(sink, 0.13f, 0.60f, -0.07f, 0.045f, 0.24f, 0.045f, 24f, 0xFF7A4A2B, false); // wafer stick
            }
            case NONE -> {
                // No vessel to plate on: the vessel-only NONE preset stays empty.
            }
        }
    }

    /** Fill color when opaque; otherwise the thematic fallback color (e.g. BOARD fill is transparent). */
    private static int fillOr(DishVoxelSpec spec, int fallbackArgb) {
        int fill = spec.fillColor();
        return ((fill >>> 24) & 0xFF) == 0xFF ? fill : fallbackArgb;
    }

    // ------------------------------------------------------------------ geometry helpers

    private static boolean visible(int[] argb, int w, int h, int x, int y) {
        if (x < 0 || y < 0 || x >= w || y >= h) {
            return false;
        }
        int index = y * w + x;
        if (index < 0 || index >= argb.length) {
            return false;
        }
        return ((argb[index] >>> 24) & 0xFF) >= 32;
    }

    private static BakedQuad quad(
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            float nx, float ny, float nz,
            int argb, boolean translucent) {
        return new BakedQuad(x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3, nx, ny, nz, argb, translucent);
    }

    private static void addBox(
            Sink sink, float cx, float cy, float cz,
            float w, float h, float d, float ryDeg, int argb, boolean translucent) {
        float hw = Math.max(0.005f, w / 2f);
        float hh = Math.max(0.005f, h / 2f);
        float hd = Math.max(0.005f, d / 2f);
        double rad = Math.toRadians(Float.isFinite(ryDeg) ? ryDeg : 0f);
        float cos = (float) Math.cos(rad);
        float sin = (float) Math.sin(rad);
        // Local corners: 0:(-x,-y,-z) 1:(+x,-y,-z) 2:(+x,-y,+z) 3:(-x,-y,+z)
        //                 4:(-x,+y,-z) 5:(+x,+y,-z) 6:(+x,+y,+z) 7:(-x,+y,+z)
        float[][] local = {
            {-hw, -hh, -hd}, {hw, -hh, -hd}, {hw, -hh, hd}, {-hw, -hh, hd},
            {-hw, hh, -hd}, {hw, hh, -hd}, {hw, hh, hd}, {-hw, hh, hd}
        };
        float[][] p = new float[8][3];
        for (int i = 0; i < 8; i++) {
            float lx = local[i][0];
            float lz = local[i][2];
            p[i][0] = cx + lx * cos + lz * sin;
            p[i][1] = cy + local[i][1];
            p[i][2] = cz - lx * sin + lz * cos;
        }
        // Faces with Minecraft-style directional shades: top 1.0 / bottom 0.55 / N-S 0.8 / E-W 0.65.
        // Vertex order is outward CCW (dot((B-A) x (C-B), N) > 0) so MC 26.2
        // PER_FACE_LIGHTING treats the outside as the front face.
        addFace(sink, p, 4, 7, 6, 5, 0f, 1f, 0f, cos, sin, argb, 1.0f, translucent);   // top
        addFace(sink, p, 3, 0, 1, 2, 0f, -1f, 0f, cos, sin, argb, 0.55f, translucent); // bottom
        addFace(sink, p, 0, 4, 5, 1, 0f, 0f, -1f, cos, sin, argb, 0.8f, translucent);  // north (-Z)
        addFace(sink, p, 2, 6, 7, 3, 0f, 0f, 1f, cos, sin, argb, 0.8f, translucent);   // south (+Z)
        addFace(sink, p, 1, 5, 6, 2, 1f, 0f, 0f, cos, sin, argb, 0.65f, translucent);  // east (+X)
        addFace(sink, p, 3, 7, 4, 0, -1f, 0f, 0f, cos, sin, argb, 0.65f, translucent); // west (-X)
    }

    private static void addFace(
            Sink sink, float[][] p, int a, int b, int c, int d,
            float lnx, float lny, float lnz, float cos, float sin,
            int argb, float shadeFactor, boolean translucent) {
        float nx = lnx * cos + lnz * sin;
        float nz = -lnx * sin + lnz * cos;
        sink.add(quad(
                p[a][0], p[a][1], p[a][2],
                p[b][0], p[b][1], p[b][2],
                p[c][0], p[c][1], p[c][2],
                p[d][0], p[d][1], p[d][2],
                nx, lny, nz, shade(argb, shadeFactor), translucent));
    }

    private static void addDisc(
            Sink sink, float cx, float cy, float cz, float r, float h, int argb, boolean translucent) {
        float radius = Math.max(0.01f, r);
        float halfH = Math.max(0.005f, h / 2f);
        addFrustumOffset(sink, cx, cz, cy - halfH, cy + halfH, radius, radius, argb, translucent, true);
    }

    private static void addFrustum(
            Sink sink, float yBottom, float yTop, float rBottom, float rTop,
            int argb, boolean translucent, boolean caps) {
        addFrustumOffset(sink, 0f, 0f, yBottom, yTop, rBottom, rTop, argb, translucent, caps);
    }

    private static void addFrustumOffset(
            Sink sink, float cx, float cz, float yBottom, float yTop, float rBottom, float rTop,
            int argb, boolean translucent, boolean caps) {
        float[][] bottom = octPoints(cx, cz, yBottom, Math.max(0.005f, rBottom));
        float[][] top = octPoints(cx, cz, yTop, Math.max(0.005f, rTop));
        for (int i = 0; i < 8; i++) {
            int j = (i + 1) % 8;
            float mx = (bottom[i][0] + bottom[j][0]) * 0.5f - cx;
            float mz = (bottom[i][2] + bottom[j][2]) * 0.5f - cz;
            double len = Math.sqrt(mx * mx + mz * mz);
            float nx = len > 1e-6 ? (float) (mx / len) : 0f;
            float nz = len > 1e-6 ? (float) (mz / len) : 0f;
            float shadeFactor = (float) (0.65 + 0.15 * Math.abs(nz));
            // Outward CCW: (bottom[i], top[i], top[j], bottom[j]).
            sink.add(quad(
                    bottom[i][0], bottom[i][1], bottom[i][2],
                    top[i][0], top[i][1], top[i][2],
                    top[j][0], top[j][1], top[j][2],
                    bottom[j][0], bottom[j][1], bottom[j][2],
                    nx, 0f, nz, shade(argb, shadeFactor), translucent));
        }
        if (caps) {
            addCapFan(sink, cx, cz, yTop, Math.max(0.005f, rTop), shade(argb, 1.0f), translucent, true);
            addCapFan(sink, cx, cz, yBottom, Math.max(0.005f, rBottom), shade(argb, 0.55f), translucent, false);
        }
    }

    private static void addTopCap(Sink sink, float y, float r, int argb, boolean translucent) {
        addCapFan(sink, 0f, 0f, y, Math.max(0.005f, r), argb, translucent, true);
    }

    private static void addBottomCap(Sink sink, float y, float r, int argb, boolean translucent) {
        addCapFan(sink, 0f, 0f, y, Math.max(0.005f, r), argb, translucent, false);
    }

    private static void addCapFan(
            Sink sink, float cx, float cz, float y, float radius, int argb, boolean translucent, boolean up) {
        float[][] pts = octPoints(cx, cz, y, radius);
        for (int i = 0; i < 8; i++) {
            int j = (i + 1) % 8;
            // Outward CCW fan triangles: up reads (center, pts[j], pts[i]), down the reverse.
            if (up) {
                sink.add(quad(
                        cx, y, cz,
                        pts[j][0], y, pts[j][2],
                        pts[i][0], y, pts[i][2],
                        pts[i][0], y, pts[i][2],
                        0f, 1f, 0f, argb, translucent));
            } else {
                sink.add(quad(
                        cx, y, cz,
                        pts[i][0], y, pts[i][2],
                        pts[j][0], y, pts[j][2],
                        pts[j][0], y, pts[j][2],
                        0f, -1f, 0f, argb, translucent));
            }
        }
    }

    private static float[][] octPoints(float cx, float cz, float y, float radius) {
        float[][] pts = new float[8][3];
        for (int i = 0; i < 8; i++) {
            double a = OCT_OFFSET + i * (Math.PI / 4.0);
            pts[i][0] = cx + (float) (Math.cos(a) * radius);
            pts[i][1] = y;
            pts[i][2] = cz + (float) (Math.sin(a) * radius);
        }
        return pts;
    }

    static int shade(int argb, float factor) {
        float f = Float.isFinite(factor) ? Math.max(0f, Math.min(1.4f, factor)) : 1f;
        int a = (argb >>> 24) & 0xFF;
        int r = clamp8(Math.round(((argb >>> 16) & 0xFF) * f));
        int g = clamp8(Math.round(((argb >>> 8) & 0xFF) * f));
        int b = clamp8(Math.round((argb & 0xFF) * f));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static int withAlpha(int argb, int alpha) {
        int a = Math.max(0, Math.min(255, alpha));
        return (a << 24) | (argb & 0x00FFFFFF);
    }

    private static int clamp8(long v) {
        if (v < 0) return 0;
        if (v > 255) return 255;
        return (int) v;
    }

    private static final class Sink {
        private final List<BakedQuad> opaque = new ArrayList<>();
        private final List<BakedQuad> translucent = new ArrayList<>();

        void add(BakedQuad q) {
            if (q == null) {
                return;
            }
            if (q.translucent() || q.alpha() < 255) {
                translucent.add(q);
            } else {
                opaque.add(q);
            }
        }

        DishMesh finish() {
            return new DishMesh(opaque, translucent);
        }
    }
}
