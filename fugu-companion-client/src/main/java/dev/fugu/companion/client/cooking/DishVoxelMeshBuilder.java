package dev.fugu.companion.client.cooking;

import dev.fugu.companion.client.cooking.DishVoxelSpec.VesselType;
import dev.fugu.companion.client.cooking.DishVoxelSpec.VoxelPart;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds baked quad meshes (Minecraft-style directional shading) for the 8 16-sided vessel
 * presets, up to 96 AI voxel parts (5 primitives with 3-axis rotation and elliptical radii),
 * and extruded pixel-art plates from transparent PNG pixels.
 * Coordinates use a 1-block frame: {@code x,z ∈ [-0.5, 0.5]}, {@code y} up from the ground.
 * Pure Java — Fabric passes {@code int[] argb} pixels directly (e.g. from
 * {@code NativeImage#getPixelsABGR()} converted to ARGB) to {@link #buildFromRgbaPixels}.
 */
public final class DishVoxelMeshBuilder {

    public static final float PNG_PLATE_THICKNESS = 0.0625f;
    public static final int MAX_PNG_PIXELS_PER_DIM = 32;

    private static final int SEGMENTS = 16;
    private static final double RING_STEP = (Math.PI * 2.0) / SEGMENTS;
    private static final double RING_OFFSET = Math.PI / SEGMENTS; // 11.25 degrees, flat side facing front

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
        } else {
            List<VoxelPart> renderParts =
                    safe.vessel() == VesselType.NONE ? safe.parts() : resolveRenderParts(safe);
            for (VoxelPart part : renderParts) {
                if (part == null) {
                    continue;
                }
                addPart(sink, part);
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

    /** Food-contact floor Y for each vessel (board top surface, bowl fill surface, or parfait inner layer). */
    public static float foodFloorY(VesselType vessel) {
        if (vessel == null) {
            return 0.105f;
        }
        return switch (vessel) {
            case BOARD -> 0.093f;
            case PLATE -> 0.105f;
            case RAMEN -> 0.325f;
            case SKILLET -> 0.135f;
            case DONABE -> 0.275f;
            case CAULDRON -> 0.395f;
            case PARFAIT -> 0.360f;
            case NONE -> 0.0f;
        };
    }

    /** Recommended maximum top Y for food parts plated on each vessel. */
    public static float vesselMaxTopY(VesselType vessel) {
        if (vessel == null) {
            return 0.85f;
        }
        return switch (vessel) {
            case BOARD, PLATE, SKILLET -> 0.85f;
            case RAMEN, DONABE, CAULDRON, NONE -> 0.88f;
            case PARFAIT -> 0.92f;
        };
    }

    /**
     * Idempotent client-side safety net for legacy DB payloads with sunken food parts.
     * Returns {@code spec.parts()} unchanged whenever every part already sits at or above {@link #foodFloorY}.
     */
    static List<VoxelPart> resolveRenderParts(DishVoxelSpec spec) {
        if (spec == null || spec.parts().isEmpty() || spec.vessel() == VesselType.NONE) {
            return spec == null ? List.of() : spec.parts();
        }
        List<VoxelPart> parts = spec.parts();
        float floorY = foodFloorY(spec.vessel());
        float maxTopY = vesselMaxTopY(spec.vessel());
        int n = parts.size();
        float[] halfY = new float[n];
        boolean needsLift = false;
        float minBottom = Float.POSITIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            VoxelPart p = parts.get(i);
            float hy = partHalfExtentY(p);
            halfY[i] = hy;
            float bottom = p.y() - hy;
            float top = p.y() + hy;
            if (bottom < minBottom) {
                minBottom = bottom;
            }
            if (bottom < floorY - 0.015f || top <= floorY + 0.005f) {
                needsLift = true;
            }
        }
        if (!needsLift) {
            return parts;
        }

        float shift = Math.max(0f, floorY - minBottom);
        float[] newY = new float[n];
        float[] newH = new float[n];
        float maxTop = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            VoxelPart p = parts.get(i);
            newY[i] = p.y() + shift;
            newH[i] = p.h();
            maxTop = Math.max(maxTop, newY[i] + halfY[i]);
        }
        if (maxTop > maxTopY && maxTop > floorY + 1e-4f) {
            float available = Math.max(0.05f, maxTopY - floorY);
            float scale = Math.min(1.0f, available / (maxTop - floorY));
            for (int i = 0; i < n; i++) {
                newY[i] = floorY + (newY[i] - floorY) * scale;
                newH[i] = Math.max(0.008f, Math.min(0.85f, newH[i] * scale));
            }
        }

        List<VoxelPart> rescued = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            VoxelPart p = parts.get(i);
            float cy = Math.max(0f, Math.min(0.95f, newY[i]));
            VoxelPart candidate = new VoxelPart(
                    p.shape(), p.x(), cy, p.z(), p.w(), newH[i], p.d(),
                    p.r(), p.rTop(), p.rxDeg(), p.ryDeg(), p.rzDeg(), p.argb());
            float hy = partHalfExtentY(candidate);
            if (candidate.y() - hy < floorY - 0.005f || candidate.y() + hy <= floorY + 0.005f) {
                float liftedY = Math.min(0.95f, floorY + hy);
                candidate = new VoxelPart(
                        p.shape(), p.x(), liftedY, p.z(), p.w(), newH[i], p.d(),
                        p.r(), p.rTop(), p.rxDeg(), p.ryDeg(), p.rzDeg(), p.argb());
            }
            rescued.add(candidate);
        }
        return List.copyOf(rescued);
    }

    /** Exact vertical half-extent of a part after R = Ry * Rz * Rx rotation. */
    static float partHalfExtentY(VoxelPart p) {
        float hx;
        float hy = p.h() * 0.5f;
        float hz;
        if (p.isBox()) {
            hx = p.w() * 0.5f;
            hz = p.d() * 0.5f;
        } else if (p.isCone()) {
            float rad = Math.max(p.r(), p.rTop());
            hx = rad;
            hz = rad;
        } else {
            hx = p.r();
            hz = p.r();
        }
        double rx = Math.toRadians(p.rxDeg());
        double rz = Math.toRadians(p.rzDeg());
        return (float) (
                Math.abs(Math.sin(rz)) * hx
                + Math.abs(Math.cos(rx) * Math.cos(rz)) * hy
                + Math.abs(Math.sin(rx) * Math.cos(rz)) * hz);
    }

    // ------------------------------------------------------------------ vessel presets

    private static void buildVessel(Sink sink, DishVoxelSpec spec) {
        int vesselColor = spec.vesselColor();
        int rimColor = spec.vesselRimColor();
        int fillColor = spec.fillColor();
        switch (spec.vessel()) {
            case BOARD -> {
                // Flat wooden board with recessed frame trim and subtle grain stripes; top stays <= 0.093.
                addBox(sink, 0f, 0.06f, 0f, 0.86f, 0.05f, 0.56f, 0f, vesselColor, false);
                addBox(sink, 0f, 0.0866f, 0f, 0.74f, 0.0112f, 0.44f, 0f, shade(vesselColor, 1.12f), false);
                int trimColor = shade(rimColor, 1.05f);
                addBox(sink, 0f, 0.087f, -0.245f, 0.80f, 0.012f, 0.03f, 0f, trimColor, false);
                addBox(sink, 0f, 0.087f, 0.245f, 0.80f, 0.012f, 0.03f, 0f, trimColor, false);
                addBox(sink, -0.385f, 0.087f, 0f, 0.03f, 0.012f, 0.52f, 0f, trimColor, false);
                addBox(sink, 0.385f, 0.087f, 0f, 0.03f, 0.012f, 0.52f, 0f, trimColor, false);
                int grainColor = shade(vesselColor, 0.96f);
                addBox(sink, 0f, 0.0926f, -0.10f, 0.70f, 0.0008f, 0.018f, 0f, grainColor, false);
                addBox(sink, 0f, 0.0926f, 0.10f, 0.70f, 0.0008f, 0.018f, 0f, grainColor, false);
                if (spec.usesSushiGeta()) {
                    addBox(sink, -0.28f, 0.018f, 0f, 0.09f, 0.036f, 0.42f, 0f, rimColor, false);
                    addBox(sink, 0.28f, 0.018f, 0f, 0.09f, 0.036f, 0.42f, 0f, rimColor, false);
                }
            }
            case PLATE -> {
                addBottomCap(sink, 0.02f, 0.26f, shade(vesselColor, 0.66f), false);
                addFrustum(sink, 0.02f, 0.07f, 0.26f, 0.44f, vesselColor, false, false);
                addFrustum(sink, 0.07f, 0.112f, 0.44f, 0.470f, rimColor, false, false);
                addRing(sink, 0.112f, 0.425f, 0.470f, shade(rimColor, 1.05f), false, true);
                addInnerWall(sink, 0.105f, 0.112f, 0.390f, 0.425f, shade(vesselColor, 0.96f), false);
                addRing(sink, 0.105f, 0.365f, 0.390f, shade(rimColor, 1.08f), false, true);
                addTopCap(sink, 0.105f, 0.365f, shade(vesselColor, 1.04f), false);
            }
            case RAMEN -> {
                // Stepped 16-sided foot ring.
                addBottomCap(sink, 0.01f, 0.21f, shade(rimColor, 0.66f), false);
                addFrustum(sink, 0.01f, 0.035f, 0.21f, 0.23f, rimColor, false, false);
                addFrustum(sink, 0.035f, 0.06f, 0.23f, 0.25f, shade(rimColor, 0.92f), false, false);
                // Bowl outer body with accent band and thick rim.
                addBottomCap(sink, 0.06f, 0.25f, shade(vesselColor, 0.66f), false);
                addFrustum(sink, 0.06f, 0.26f, 0.25f, 0.405f, vesselColor, false, false);
                addFrustum(sink, 0.26f, 0.285f, 0.405f, 0.420f, rimColor, false, false);
                addFrustum(sink, 0.285f, 0.340f, 0.420f, 0.445f, vesselColor, false, false);
                addRing(sink, 0.340f, 0.395f, 0.445f, rimColor, false, true);
                addInnerWall(sink, 0.325f, 0.340f, 0.395f, 0.395f, shade(vesselColor, 0.90f), false);
                addTopCap(sink, 0.325f, 0.395f, fillColor, false); // unshaded soup surface
            }
            case SKILLET -> {
                addBottomCap(sink, 0.03f, 0.24f, shade(vesselColor, 0.66f), false);
                addFrustum(sink, 0.03f, 0.12f, 0.24f, 0.40f, vesselColor, false, false);
                addFrustum(sink, 0.12f, 0.145f, 0.40f, 0.425f, rimColor, false, false);
                addRing(sink, 0.145f, 0.365f, 0.425f, rimColor, false, true);
                addInnerWall(sink, 0.135f, 0.145f, 0.365f, 0.365f, shade(vesselColor, 0.90f), false);
                addTopCap(sink, 0.135f, 0.365f, fillColor, false); // unshaded sauce surface
                // Three-part sculpted handle along +X.
                addBox(sink, 0.43f, 0.115f, 0f, 0.09f, 0.045f, 0.11f, 0f, vesselColor, false);
                addBox(sink, 0.56f, 0.115f, 0f, 0.28f, 0.032f, 0.082f, 0f, rimColor, false);
                addBox(sink, 0.67f, 0.117f, 0f, 0.11f, 0.038f, 0.092f, 0f, shade(rimColor, 1.25f), false);
            }
            case DONABE -> {
                // Legless clay pot resting flat on the ground (bottom radius <= 0.28 keeps leg check false).
                addBottomCap(sink, 0.04f, 0.28f, shade(vesselColor, 0.66f), false);
                addFrustum(sink, 0.04f, 0.26f, 0.28f, 0.42f, vesselColor, false, false);
                addFrustum(sink, 0.26f, 0.300f, 0.42f, 0.440f, rimColor, false, false);
                addRing(sink, 0.300f, 0.375f, 0.440f, rimColor, false, true);
                addInnerWall(sink, 0.275f, 0.300f, 0.375f, 0.375f, shade(vesselColor, 0.88f), false);
                addTopCap(sink, 0.275f, 0.375f, fillColor, false); // unshaded broth surface
                // Stepped ear handles on ±X.
                for (float sx : new float[] {-1f, 1f}) {
                    addBox(sink, sx * 0.445f, 0.205f, 0f, 0.08f, 0.055f, 0.18f, 0f, rimColor, false);
                    addBox(sink, sx * 0.475f, 0.238f, 0f, 0.06f, 0.038f, 0.14f, 0f, shade(rimColor, 1.12f), false);
                }
            }
            case CAULDRON -> {
                // Four iron legs.
                for (float sx : new float[] {-0.26f, 0.26f}) {
                    for (float sz : new float[] {-0.26f, 0.26f}) {
                        addBox(sink, sx, 0.08f, sz, 0.09f, 0.16f, 0.09f, 0f, vesselColor, false);
                    }
                }
                addBottomCap(sink, 0.16f, 0.30f, shade(vesselColor, 0.66f), false);
                addFrustum(sink, 0.16f, 0.27f, 0.30f, 0.405f, vesselColor, false, false);
                // Mid-body reinforcing iron band.
                addRing(sink, 0.27f, 0.405f, 0.415f, rimColor, false, false);
                addFrustum(sink, 0.27f, 0.30f, 0.415f, 0.425f, rimColor, false, false);
                addRing(sink, 0.30f, 0.405f, 0.425f, rimColor, false, true);
                addFrustum(sink, 0.30f, 0.38f, 0.405f, 0.445f, vesselColor, false, false);
                addFrustum(sink, 0.38f, 0.420f, 0.445f, 0.465f, rimColor, false, false);
                addRing(sink, 0.420f, 0.395f, 0.465f, rimColor, false, true);
                addInnerWall(sink, 0.395f, 0.420f, 0.395f, 0.395f, shade(vesselColor, 0.88f), false);
                addTopCap(sink, 0.395f, 0.395f, fillColor, false); // unshaded stew surface
                addBox(sink, -0.475f, 0.32f, 0f, 0.07f, 0.08f, 0.16f, 0f, rimColor, false);
                addBox(sink, 0.475f, 0.32f, 0f, 0.07f, 0.08f, 0.16f, 0f, rimColor, false);
            }
            case PARFAIT -> {
                int glass = withAlpha(vesselColor, 160);
                int glassRim = withAlpha(rimColor, 175);
                int glassHighlight = withAlpha(rimColor, 195);
                // Two-tier glass foot + slender stem.
                addBottomCap(sink, 0.005f, 0.21f, withAlpha(shade(rimColor, 0.66f), 175), true);
                addFrustum(sink, 0.005f, 0.025f, 0.21f, 0.19f, glassRim, true, false);
                addRing(sink, 0.025f, 0.14f, 0.19f, glassRim, true, true);
                addFrustum(sink, 0.025f, 0.045f, 0.14f, 0.065f, glass, true, false);
                addFrustum(sink, 0.045f, 0.16f, 0.055f, 0.060f, glass, true, false);
                // Two-tier opaque inner dessert layer (visible through glass; floor stays 0.360).
                addBottomCap(sink, 0.19f, 0.125f, shade(fillColor, 0.66f), false);
                addFrustum(sink, 0.19f, 0.28f, 0.125f, 0.19f, shade(fillColor, 0.90f), false, false);
                addFrustum(sink, 0.28f, 0.36f, 0.19f, 0.25f, fillColor, false, false);
                addTopCap(sink, 0.36f, 0.25f, shade(fillColor, 1.05f), false);
                // Glass cup + thick highlighted rim.
                addBottomCap(sink, 0.16f, 0.11f, withAlpha(shade(glass, 0.66f), 160), true);
                addFrustum(sink, 0.16f, 0.42f, 0.11f, 0.30f, glass, true, false);
                addFrustum(sink, 0.42f, 0.45f, 0.30f, 0.315f, glassRim, true, false);
                addRing(sink, 0.45f, 0.285f, 0.315f, glassHighlight, true, true);
                addInnerWall(sink, 0.42f, 0.45f, 0.285f, 0.295f, glassRim, true);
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

    private static void addPart(Sink sink, VoxelPart part) {
        boolean translucent = part.isTranslucent();
        float maxWD = Math.max(part.w(), part.d());
        boolean elliptical = Math.abs(part.w() - part.d()) > 1e-4f && maxWD > 1e-6f;
        float scaleX = elliptical ? (part.w() / maxWD) : 1.0f;
        float scaleZ = elliptical ? (part.d() / maxWD) : 1.0f;
        switch (part.shape()) {
            case "disc" -> {
                float rx = Math.max(0.004f, part.r() * scaleX);
                float rz = Math.max(0.004f, part.r() * scaleZ);
                addDisc(sink, part.x(), part.y(), part.z(), rx, rz, part.h(),
                        part.rxDeg(), part.ryDeg(), part.rzDeg(), part.argb(), translucent);
            }
            case "cone" -> {
                float rx = Math.max(0.004f, part.r() * scaleX);
                float rz = Math.max(0.004f, part.r() * scaleZ);
                float rTopX = part.rTop() <= 0.005f ? 0f : Math.max(0.004f, part.rTop() * scaleX);
                float rTopZ = part.rTop() <= 0.005f ? 0f : Math.max(0.004f, part.rTop() * scaleZ);
                addCone(sink, part.x(), part.y(), part.z(), rx, rz, rTopX, rTopZ, part.h(),
                        part.rxDeg(), part.ryDeg(), part.rzDeg(), part.argb(), translucent);
            }
            case "dome" -> {
                float rx = Math.max(0.004f, part.r() * scaleX);
                float rz = Math.max(0.004f, part.r() * scaleZ);
                addDome(sink, part.x(), part.y(), part.z(), rx, rz, part.h(),
                        part.rxDeg(), part.ryDeg(), part.rzDeg(), part.argb(), translucent);
            }
            case "sphere" -> {
                float rx = Math.max(0.004f, part.r() * scaleX);
                float rz = Math.max(0.004f, part.r() * scaleZ);
                addSphere(sink, part.x(), part.y(), part.z(), rx, rz, part.h(),
                        part.rxDeg(), part.ryDeg(), part.rzDeg(), part.argb(), translucent);
            }
            default -> addBox(
                    sink, part.x(), part.y(), part.z(), part.w(), part.h(), part.d(),
                    part.rxDeg(), part.ryDeg(), part.rzDeg(), part.argb(), translucent);
        }
    }

    /** Right-handed proper orthogonal rotation R = Ry(ry) * Rz(rz) * Rx(rx), det(R) = +1. */
    private record Rot3(float cx, float sx, float cy, float sy, float cz, float sz) {
        static final Rot3 IDENTITY = new Rot3(1f, 0f, 1f, 0f, 1f, 0f);

        static Rot3 ofDeg(float rxDeg, float ryDeg, float rzDeg) {
            float rx = Float.isFinite(rxDeg) ? rxDeg : 0f;
            float ry = Float.isFinite(ryDeg) ? ryDeg : 0f;
            float rz = Float.isFinite(rzDeg) ? rzDeg : 0f;
            if (rx == 0f && ry == 0f && rz == 0f) {
                return IDENTITY;
            }
            double rrx = Math.toRadians(rx);
            double rry = Math.toRadians(ry);
            double rrz = Math.toRadians(rz);
            return new Rot3(
                    (float) Math.cos(rrx), (float) Math.sin(rrx),
                    (float) Math.cos(rry), (float) Math.sin(rry),
                    (float) Math.cos(rrz), (float) Math.sin(rrz));
        }

        void rotate(float x, float y, float z, float[] out) {
            float y1 = y * cx - z * sx;
            float z1 = y * sx + z * cx;
            float x2 = x * cz - y1 * sz;
            float y2 = x * sz + y1 * cz;
            out[0] = x2 * cy + z1 * sy;
            out[1] = y2;
            out[2] = -x2 * sy + z1 * cy;
        }
    }

    /** Smooth Minecraft-style directional lighting: top 1.00 / N-S 0.86 / E-W 0.78 / bottom 0.66. */
    private static float directionalShade(float wnx, float wny, float wnz) {
        float h2 = wnx * wnx + wnz * wnz;
        float horiz = h2 > 1e-6f ? (0.78f + 0.08f * (wnz * wnz / h2)) : 0.86f;
        if (wny >= 0f) {
            return horiz + (1.00f - horiz) * wny;
        }
        return horiz + (0.66f - horiz) * (-wny);
    }

    private static void emitRotatedQuad(
            Sink sink, float ox, float oy, float oz, Rot3 rot,
            float ax, float ay, float az,
            float bx, float by, float bz,
            float cx, float cy, float cz,
            float dx, float dy, float dz,
            int argb, boolean translucent) {
        float[] a = new float[3];
        float[] b = new float[3];
        float[] c = new float[3];
        float[] d = new float[3];
        rot.rotate(ax, ay, az, a);
        rot.rotate(bx, by, bz, b);
        rot.rotate(cx, cy, cz, c);
        rot.rotate(dx, dy, dz, d);
        float wx0 = ox + a[0], wy0 = oy + a[1], wz0 = oz + a[2];
        float wx1 = ox + b[0], wy1 = oy + b[1], wz1 = oz + b[2];
        float wx2 = ox + c[0], wy2 = oy + c[1], wz2 = oz + c[2];
        float wx3 = ox + d[0], wy3 = oy + d[1], wz3 = oz + d[2];

        double abx = (double) wx1 - wx0;
        double aby = (double) wy1 - wy0;
        double abz = (double) wz1 - wz0;
        double bcx = (double) wx2 - wx1;
        double bcy = (double) wy2 - wy1;
        double bcz = (double) wz2 - wz1;
        double nx = aby * bcz - abz * bcy;
        double ny = abz * bcx - abx * bcz;
        double nz = abx * bcy - aby * bcx;
        double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
        float fnx = len > 1e-8 ? (float) (nx / len) : 0f;
        float fny = len > 1e-8 ? (float) (ny / len) : 1f;
        float fnz = len > 1e-8 ? (float) (nz / len) : 0f;
        float shadeFactor = directionalShade(fnx, fny, fnz);
        sink.add(quad(
                wx0, wy0, wz0, wx1, wy1, wz1, wx2, wy2, wz2, wx3, wy3, wz3,
                fnx, fny, fnz, shade(argb, shadeFactor), translucent));
    }

    private static void emitRotatedTri(
            Sink sink, float ox, float oy, float oz, Rot3 rot,
            float ax, float ay, float az,
            float bx, float by, float bz,
            float cx, float cy, float cz,
            int argb, boolean translucent) {
        emitRotatedQuad(sink, ox, oy, oz, rot, ax, ay, az, bx, by, bz, cx, cy, cz, cx, cy, cz, argb, translucent);
    }

    private static void addBox(
            Sink sink, float cx, float cy, float cz,
            float w, float h, float d, float ryDeg, int argb, boolean translucent) {
        addBox(sink, cx, cy, cz, w, h, d, 0f, ryDeg, 0f, argb, translucent);
    }

    private static void addBox(
            Sink sink, float cx, float cy, float cz,
            float w, float h, float d, float rxDeg, float ryDeg, float rzDeg,
            int argb, boolean translucent) {
        float hw = Math.max(0.004f, w / 2f);
        float hh = Math.max(0.004f, h / 2f);
        float hd = Math.max(0.004f, d / 2f);
        Rot3 rot = Rot3.ofDeg(rxDeg, ryDeg, rzDeg);
        // Local corners: 0:(-x,-y,-z) 1:(+x,-y,-z) 2:(+x,-y,+z) 3:(-x,-y,+z)
        //                 4:(-x,+y,-z) 5:(+x,+y,-z) 6:(+x,+y,+z) 7:(-x,+y,+z)
        float[][] local = {
            {-hw, -hh, -hd}, {hw, -hh, -hd}, {hw, -hh, hd}, {-hw, -hh, hd},
            {-hw, hh, -hd}, {hw, hh, -hd}, {hw, hh, hd}, {-hw, hh, hd}
        };
        float[][] p = new float[8][3];
        float[] tmp = new float[3];
        for (int i = 0; i < 8; i++) {
            rot.rotate(local[i][0], local[i][1], local[i][2], tmp);
            p[i][0] = cx + tmp[0];
            p[i][1] = cy + tmp[1];
            p[i][2] = cz + tmp[2];
        }
        // Outward CCW winding (dot((B-A) x (C-B), N) > 0) preserved under proper rotation R.
        addBoxFace(sink, p, 4, 7, 6, 5, 0f, 1f, 0f, rot, argb, translucent);   // top
        addBoxFace(sink, p, 3, 0, 1, 2, 0f, -1f, 0f, rot, argb, translucent);  // bottom
        addBoxFace(sink, p, 0, 4, 5, 1, 0f, 0f, -1f, rot, argb, translucent);  // north (-Z)
        addBoxFace(sink, p, 2, 6, 7, 3, 0f, 0f, 1f, rot, argb, translucent);   // south (+Z)
        addBoxFace(sink, p, 1, 5, 6, 2, 1f, 0f, 0f, rot, argb, translucent);   // east (+X)
        addBoxFace(sink, p, 3, 7, 4, 0, -1f, 0f, 0f, rot, argb, translucent);  // west (-X)
    }

    private static void addBoxFace(
            Sink sink, float[][] p, int a, int b, int c, int d,
            float lnx, float lny, float lnz, Rot3 rot,
            int argb, boolean translucent) {
        float[] n = new float[3];
        rot.rotate(lnx, lny, lnz, n);
        float shadeFactor = directionalShade(n[0], n[1], n[2]);
        sink.add(quad(
                p[a][0], p[a][1], p[a][2],
                p[b][0], p[b][1], p[b][2],
                p[c][0], p[c][1], p[c][2],
                p[d][0], p[d][1], p[d][2],
                n[0], n[1], n[2], shade(argb, shadeFactor), translucent));
    }

    private static void addDisc(
            Sink sink, float cx, float cy, float cz, float rx, float rz, float h,
            float rxDeg, float ryDeg, float rzDeg, int argb, boolean translucent) {
        float radX = Math.max(0.004f, rx);
        float radZ = Math.max(0.004f, rz);
        float hh = Math.max(0.004f, h / 2f);
        Rot3 rot = Rot3.ofDeg(rxDeg, ryDeg, rzDeg);
        float[][] bottom = ringPoints(0f, 0f, -hh, radX, radZ);
        float[][] top = ringPoints(0f, 0f, hh, radX, radZ);
        for (int i = 0; i < SEGMENTS; i++) {
            int j = (i + 1) % SEGMENTS;
            emitRotatedQuad(sink, cx, cy, cz, rot,
                    bottom[i][0], bottom[i][1], bottom[i][2],
                    top[i][0], top[i][1], top[i][2],
                    top[j][0], top[j][1], top[j][2],
                    bottom[j][0], bottom[j][1], bottom[j][2],
                    argb, translucent);
            emitRotatedTri(sink, cx, cy, cz, rot,
                    0f, hh, 0f,
                    top[j][0], top[j][1], top[j][2],
                    top[i][0], top[i][1], top[i][2],
                    argb, translucent);
            emitRotatedTri(sink, cx, cy, cz, rot,
                    0f, -hh, 0f,
                    bottom[i][0], bottom[i][1], bottom[i][2],
                    bottom[j][0], bottom[j][1], bottom[j][2],
                    argb, translucent);
        }
    }

    private static void addCone(
            Sink sink, float cx, float cy, float cz, float rx, float rz, float rTopX, float rTopZ, float h,
            float rxDeg, float ryDeg, float rzDeg, int argb, boolean translucent) {
        float radX = Math.max(0.004f, rx);
        float radZ = Math.max(0.004f, rz);
        float hh = Math.max(0.004f, h / 2f);
        Rot3 rot = Rot3.ofDeg(rxDeg, ryDeg, rzDeg);
        float[][] bottom = ringPoints(0f, 0f, -hh, radX, radZ);
        if (rTopX <= 0.004f || rTopZ <= 0.004f) {
            for (int i = 0; i < SEGMENTS; i++) {
                int j = (i + 1) % SEGMENTS;
                emitRotatedTri(sink, cx, cy, cz, rot,
                        bottom[i][0], bottom[i][1], bottom[i][2],
                        0f, hh, 0f,
                        bottom[j][0], bottom[j][1], bottom[j][2],
                        argb, translucent);
                emitRotatedTri(sink, cx, cy, cz, rot,
                        0f, -hh, 0f,
                        bottom[i][0], bottom[i][1], bottom[i][2],
                        bottom[j][0], bottom[j][1], bottom[j][2],
                        argb, translucent);
            }
            return;
        }
        float upperX = Math.max(0.004f, rTopX);
        float upperZ = Math.max(0.004f, rTopZ);
        float[][] top = ringPoints(0f, 0f, hh, upperX, upperZ);
        for (int i = 0; i < SEGMENTS; i++) {
            int j = (i + 1) % SEGMENTS;
            emitRotatedQuad(sink, cx, cy, cz, rot,
                    bottom[i][0], bottom[i][1], bottom[i][2],
                    top[i][0], top[i][1], top[i][2],
                    top[j][0], top[j][1], top[j][2],
                    bottom[j][0], bottom[j][1], bottom[j][2],
                    argb, translucent);
            emitRotatedTri(sink, cx, cy, cz, rot,
                    0f, hh, 0f,
                    top[j][0], top[j][1], top[j][2],
                    top[i][0], top[i][1], top[i][2],
                    argb, translucent);
            emitRotatedTri(sink, cx, cy, cz, rot,
                    0f, -hh, 0f,
                    bottom[i][0], bottom[i][1], bottom[i][2],
                    bottom[j][0], bottom[j][1], bottom[j][2],
                    argb, translucent);
        }
    }

    private static void addDome(
            Sink sink, float cx, float cy, float cz, float rx, float rz, float h,
            float rxDeg, float ryDeg, float rzDeg, int argb, boolean translucent) {
        float radX = Math.max(0.004f, rx);
        float radZ = Math.max(0.004f, rz);
        float height = Math.max(0.008f, h);
        float hh = height / 2f;
        Rot3 rot = Rot3.ofDeg(rxDeg, ryDeg, rzDeg);
        // 5 latitude bands: phi = 0, 18, 36, 54, 72 deg + apex at 90 deg.
        double[] phis = {0.0, 18.0, 36.0, 54.0, 72.0};
        float[][][] rings = new float[phis.length][][];
        for (int b = 0; b < phis.length; b++) {
            double phiRad = Math.toRadians(phis[b]);
            float y = -hh + height * (float) Math.sin(phiRad);
            float c = (float) Math.cos(phiRad);
            rings[b] = ringPoints(0f, 0f, y, radX * c, radZ * c);
        }
        for (int i = 0; i < SEGMENTS; i++) {
            int j = (i + 1) % SEGMENTS;
            for (int b = 0; b < rings.length - 1; b++) {
                float[][] low = rings[b];
                float[][] high = rings[b + 1];
                emitRotatedQuad(sink, cx, cy, cz, rot,
                        low[i][0], low[i][1], low[i][2],
                        high[i][0], high[i][1], high[i][2],
                        high[j][0], high[j][1], high[j][2],
                        low[j][0], low[j][1], low[j][2],
                        argb, translucent);
            }
            float[][] topRing = rings[rings.length - 1];
            emitRotatedTri(sink, cx, cy, cz, rot,
                    topRing[i][0], topRing[i][1], topRing[i][2],
                    0f, hh, 0f,
                    topRing[j][0], topRing[j][1], topRing[j][2],
                    argb, translucent);
            float[][] bottomRing = rings[0];
            emitRotatedTri(sink, cx, cy, cz, rot,
                    0f, -hh, 0f,
                    bottomRing[i][0], bottomRing[i][1], bottomRing[i][2],
                    bottomRing[j][0], bottomRing[j][1], bottomRing[j][2],
                    argb, translucent);
        }
    }

    private static void addSphere(
            Sink sink, float cx, float cy, float cz, float rx, float rz, float h,
            float rxDeg, float ryDeg, float rzDeg, int argb, boolean translucent) {
        float radX = Math.max(0.004f, rx);
        float radZ = Math.max(0.004f, rz);
        float hh = Math.max(0.004f, h / 2f);
        Rot3 rot = Rot3.ofDeg(rxDeg, ryDeg, rzDeg);
        // 6 latitude bands: phi = -90 (bottomApex), -60, -30, 0, +30, +60, +90 (topApex).
        double[] phis = {-60.0, -30.0, 0.0, 30.0, 60.0};
        float[][][] rings = new float[phis.length][][];
        for (int b = 0; b < phis.length; b++) {
            double phiRad = Math.toRadians(phis[b]);
            float y = hh * (float) Math.sin(phiRad);
            float c = (float) Math.cos(phiRad);
            rings[b] = ringPoints(0f, 0f, y, radX * c, radZ * c);
        }
        for (int i = 0; i < SEGMENTS; i++) {
            int j = (i + 1) % SEGMENTS;
            float[][] firstRing = rings[0];
            // Lower polar cap: (bottomApex, ring1[i], ring1[j]) is outward-downward CCW.
            emitRotatedTri(sink, cx, cy, cz, rot,
                    0f, -hh, 0f,
                    firstRing[i][0], firstRing[i][1], firstRing[i][2],
                    firstRing[j][0], firstRing[j][1], firstRing[j][2],
                    argb, translucent);
            for (int b = 0; b < rings.length - 1; b++) {
                float[][] low = rings[b];
                float[][] high = rings[b + 1];
                emitRotatedQuad(sink, cx, cy, cz, rot,
                        low[i][0], low[i][1], low[i][2],
                        high[i][0], high[i][1], high[i][2],
                        high[j][0], high[j][1], high[j][2],
                        low[j][0], low[j][1], low[j][2],
                        argb, translucent);
            }
            float[][] lastRing = rings[rings.length - 1];
            emitRotatedTri(sink, cx, cy, cz, rot,
                    lastRing[i][0], lastRing[i][1], lastRing[i][2],
                    0f, hh, 0f,
                    lastRing[j][0], lastRing[j][1], lastRing[j][2],
                    argb, translucent);
        }
    }

    private static void addFrustum(
            Sink sink, float yBottom, float yTop, float rBottom, float rTop,
            int argb, boolean translucent, boolean caps) {
        addFrustumOffset(sink, 0f, 0f, yBottom, yTop, rBottom, rTop, argb, translucent, caps);
    }

    private static void addFrustumOffset(
            Sink sink, float cx, float cz, float yBottom, float yTop, float rBottom, float rTop,
            int argb, boolean translucent, boolean caps) {
        float rb = Math.max(0.004f, rBottom);
        float rt = Math.max(0.004f, rTop);
        float[][] bottom = ringPoints(cx, cz, yBottom, rb, rb);
        float[][] top = ringPoints(cx, cz, yTop, rt, rt);
        for (int i = 0; i < SEGMENTS; i++) {
            int j = (i + 1) % SEGMENTS;
            emitWallQuad(sink,
                    bottom[i][0], bottom[i][1], bottom[i][2],
                    top[i][0], top[i][1], top[i][2],
                    top[j][0], top[j][1], top[j][2],
                    bottom[j][0], bottom[j][1], bottom[j][2],
                    argb, translucent);
        }
        if (caps) {
            addCapFan(sink, cx, cz, yTop, rt, shade(argb, 1.0f), translucent, true);
            addCapFan(sink, cx, cz, yBottom, rb, shade(argb, 0.66f), translucent, false);
        }
    }

    /** Inward-facing vessel inner wall: reversed winding (bottom[j], top[j], top[i], bottom[i]). */
    private static void addInnerWall(
            Sink sink, float yBottom, float yTop, float rBottom, float rTop,
            int argb, boolean translucent) {
        float rb = Math.max(0.004f, rBottom);
        float rt = Math.max(0.004f, rTop);
        float[][] bottom = ringPoints(0f, 0f, yBottom, rb, rb);
        float[][] top = ringPoints(0f, 0f, yTop, rt, rt);
        for (int i = 0; i < SEGMENTS; i++) {
            int j = (i + 1) % SEGMENTS;
            emitWallQuad(sink,
                    bottom[j][0], bottom[j][1], bottom[j][2],
                    top[j][0], top[j][1], top[j][2],
                    top[i][0], top[i][1], top[i][2],
                    bottom[i][0], bottom[i][1], bottom[i][2],
                    argb, translucent);
        }
    }

    private static void emitWallQuad(
            Sink sink,
            float ax, float ay, float az,
            float bx, float by, float bz,
            float cx, float cy, float cz,
            float dx, float dy, float dz,
            int argb, boolean translucent) {
        double abx = (double) bx - ax, aby = (double) by - ay, abz = (double) bz - az;
        double bcx = (double) cx - bx, bcy = (double) cy - by, bcz = (double) cz - bz;
        double nx = aby * bcz - abz * bcy;
        double ny = abz * bcx - abx * bcz;
        double nz = abx * bcy - aby * bcx;
        double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
        float fnx = len > 1e-8 ? (float) (nx / len) : 0f;
        float fny = len > 1e-8 ? (float) (ny / len) : 1f;
        float fnz = len > 1e-8 ? (float) (nz / len) : 0f;
        float shadeFactor = directionalShade(fnx, fny, fnz);
        sink.add(quad(ax, ay, az, bx, by, bz, cx, cy, cz, dx, dy, dz,
                fnx, fny, fnz, shade(argb, shadeFactor), translucent));
    }

    /** Horizontal annulus ring between rInner and rOuter at height y (strict outward CCW). */
    private static void addRing(
            Sink sink, float y, float rInner, float rOuter, int argb, boolean translucent, boolean up) {
        float ri = Math.max(0.004f, rInner);
        float ro = Math.max(ri + 0.002f, rOuter);
        float[][] inner = ringPoints(0f, 0f, y, ri, ri);
        float[][] outer = ringPoints(0f, 0f, y, ro, ro);
        int shaded = shade(argb, up ? 1.0f : 0.66f);
        for (int i = 0; i < SEGMENTS; i++) {
            int j = (i + 1) % SEGMENTS;
            if (up) {
                sink.add(quad(
                        inner[i][0], y, inner[i][2],
                        inner[j][0], y, inner[j][2],
                        outer[j][0], y, outer[j][2],
                        outer[i][0], y, outer[i][2],
                        0f, 1f, 0f, shaded, translucent));
            } else {
                sink.add(quad(
                        outer[i][0], y, outer[i][2],
                        outer[j][0], y, outer[j][2],
                        inner[j][0], y, inner[j][2],
                        inner[i][0], y, inner[i][2],
                        0f, -1f, 0f, shaded, translucent));
            }
        }
    }

    private static void addTopCap(Sink sink, float y, float r, int argb, boolean translucent) {
        addCapFan(sink, 0f, 0f, y, Math.max(0.004f, r), argb, translucent, true);
    }

    private static void addBottomCap(Sink sink, float y, float r, int argb, boolean translucent) {
        addCapFan(sink, 0f, 0f, y, Math.max(0.004f, r), argb, translucent, false);
    }

    private static void addCapFan(
            Sink sink, float cx, float cz, float y, float radius, int argb, boolean translucent, boolean up) {
        float[][] pts = ringPoints(cx, cz, y, radius, radius);
        for (int i = 0; i < SEGMENTS; i++) {
            int j = (i + 1) % SEGMENTS;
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

    private static float[][] ringPoints(float cx, float cz, float y, float rx, float rz) {
        float[][] pts = new float[SEGMENTS][3];
        for (int i = 0; i < SEGMENTS; i++) {
            double a = RING_OFFSET + i * RING_STEP;
            pts[i][0] = cx + (float) (Math.cos(a) * rx);
            pts[i][1] = y;
            pts[i][2] = cz + (float) (Math.sin(a) * rz);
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
