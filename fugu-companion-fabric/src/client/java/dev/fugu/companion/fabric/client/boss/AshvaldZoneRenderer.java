package dev.fugu.companion.fabric.client.boss;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.companion.client.boss.AshvaldZone;
import dev.fugu.companion.fabric.client.CombatWorldVfxRenderer;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-209 5.4 client-only floor telegraphs for Ashvald zones.
 *
 * <p>Same drawing API as {@link AshvaldBossRenderer}: {@code submitCustomGeometry} with
 * {@link RenderTypes#eyes}, camera-relative vertices, and the identical
 * {@code addVertex.setColor.setUv.setOverlay(NO_OVERLAY).setLight(FULLBRIGHT).setNormal}
 * emission. Every shape is drawn at {@code zone.y + 0.035} as disjoint radial/lateral bands
 * forming one hardware-interpolated (Gouraud) gradient: a subtle dark-crimson wash tiles the
 * whole danger area, a smooth molten-ember bell wave rides the charge frontier
 * ({@link AshvaldZone#progress(long)}), and a crisp incandescent rim marks the exact danger
 * boundary. Adjacent bands share identical boundary colours, so OpenGL interpolates
 * pixel-smoothly with no step lines, no two triangles overlap, and blend depth never doubles
 * inside a zone.
 *
 * <p>Texture: MC 26.2 has no vanilla {@code textures/misc/white.png} (verified against the
 * 26.2 client jar), so vertex colours multiply the pure-white texel of the existing decal
 * atlas instead, sampled at its texel centre to avoid bilinear bleed from neighbouring texels.
 */
public final class AshvaldZoneRenderer {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final int FULLBRIGHT_LIGHT = 0x00F000F0;
    private static final float FLOOR_OFFSET_Y = 0.035f;
    private static final int RADIAL_BANDS = 20;
    private static final double MAX_CENTER_DISTANCE = 140.0;

    private static final Identifier WHITE_TEX = CombatWorldVfxRenderer.DECAL_ATLAS_TEX;
    // Pure-white (255,255,255,255) texel of decal_atlas.png, sampled at the texel centre
    // (pixel 224,160 of 256x256) so filtering never mixes in adjacent non-white texels.
    private static final float WHITE_U = 224.5f / 256.0f;
    private static final float WHITE_V = 160.5f / 256.0f;

    // Incandescent crimson-ember perimeter at normR = 1 (see sampleZoneArgb).
    private static final int RIM_R = 228;
    private static final int RIM_G = 52;
    private static final int RIM_B = 26;

    private static boolean errorLogged;
    private static volatile AshvaldZone lastDrawn;
    private static volatile long drawnAt;

    public static AshvaldZone lastDrawn() {
        return System.currentTimeMillis() - drawnAt <= 200 ? lastDrawn : null;
    }

    static void clear() {
        lastDrawn = null;
    }

    /**
     * One radial (or along-axis) interval of a zone. {@code innerArgb} colours the
     * {@code r0} vertices and {@code outerArgb} the {@code r1} vertices; neighbouring bands
     * share the exact same boundary ARGB so interpolation is seamless.
     */
    private record RadialBand(double r0, double r1, int innerArgb, int outerArgb) {}

    private AshvaldZoneRenderer() {}

    /**
     * Submits all active zones as ground decals. Called by the parent renderer during
     * {@code LevelRenderEvents.COLLECT_SUBMITS}; registration stays with the caller.
     *
     * @param sincePacketMs ms since the zone packet was received, forwarded to
     *     {@link AshvaldZone#progress(long)} so charge animation stays latency-synced
     */
    public static void submit(LevelRenderContext ctx, List<AshvaldZone> zones, long sincePacketMs) {
        if (ctx == null || zones == null || zones.isEmpty()) {
            return;
        }
        try {
            if (ctx.levelState() == null || ctx.levelState().cameraRenderState == null) {
                return;
            }
            Vec3 camPos = ctx.levelState().cameraRenderState.pos;
            SubmitNodeCollector collector = ctx.submitNodeCollector();
            if (camPos == null || collector == null) {
                return;
            }
            double camX = camPos.x;
            double camY = camPos.y;
            double camZ = camPos.z;

            // Snapshot so the caller's list may be drained concurrently without affecting us.
            List<AshvaldZone> snapshot = new ArrayList<>(zones.size());
            for (AshvaldZone zone : zones) {
                if (inRange(zone, camX, camY, camZ)) {
                    snapshot.add(zone);
                }
            }
            if (snapshot.isEmpty()) {
                return;
            }

            PoseStack poseStack = ctx.poseStack() != null ? ctx.poseStack() : new PoseStack();
            collector.submitCustomGeometry(
                    poseStack,
                    RenderTypes.eyes(WHITE_TEX),
                    (pose, vc) -> {
                        for (AshvaldZone zone : snapshot) {
                            submitZone(pose, vc, zone, camX, camY, camZ, sincePacketMs);
                            lastDrawn = zone;
                            drawnAt = System.currentTimeMillis();
                        }
                    });
        } catch (RuntimeException t) {
            logOnce(t);
        }
    }

    static void submitZone(
            PoseStack.Pose pose,
            VertexConsumer vc,
            AshvaldZone zone,
            double camX,
            double camY,
            double camZ,
            long sincePacketMs) {
        double size = zone.size();
        if (!Double.isFinite(size) || size <= 0.0) {
            return;
        }
        float progress = clamp01(zone.progress(sincePacketMs));
        float cx = (float) (zone.x() - camX);
        float cy = (float) (zone.y() - camY) + FLOOR_OFFSET_Y;
        float cz = (float) (zone.z() - camZ);
        switch (zone.shape()) {
            case CIRCLE -> submitCircle(pose, vc, cx, cy, cz, size, progress);
            case CONE -> submitCone(pose, vc, zone, cx, cy, cz, size, progress);
            case LINE -> submitLine(pose, vc, zone, cx, cy, cz, size, progress);
            case DONUT -> submitDonut(pose, vc, zone, cx, cy, cz, size, progress);
        }
    }

    // ------------------------------------------------------------------ shapes

    private static void submitCircle(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float cx,
            float cy,
            float cz,
            double radius,
            float progress) {
        List<RadialBand> bands = new ArrayList<>(RADIAL_BANDS);
        addGradientBands(bands, 0.0, radius, progress, false);

        int segs = Math.clamp((int) Math.ceil(2.0 * Math.PI * radius / 0.18), 96, 224);
        double step = 2.0 * Math.PI / segs;
        for (RadialBand band : bands) {
            for (int i = 0; i < segs; i++) {
                emitPolarCell(
                        pose, vc, cx, cy, cz, band.r0(), band.r1(), i * step, (i + 1) * step,
                        band.innerArgb(), band.outerArgb());
            }
        }
    }

    private static void submitCone(
            PoseStack.Pose pose,
            VertexConsumer vc,
            AshvaldZone zone,
            float cx,
            float cy,
            float cz,
            double length,
            float progress) {
        double secondary = zone.secondary();
        if (Double.isFinite(secondary) && secondary >= 180.0) {
            submitCircle(pose, vc, cx, cy, cz, length, progress);
            return;
        }
        double halfDeg =
                Double.isFinite(secondary) && secondary > 0.0 ? Math.clamp(secondary, 1.0, 179.5) : 45.0;
        double half = Math.toRadians(halfDeg);
        double baseAng = Math.atan2(zone.dirZ(), zone.dirX());

        double borderW = Math.min(Math.clamp(length * 0.055, 0.09, 0.32), length * 0.45);
        List<RadialBand> bands = new ArrayList<>(RADIAL_BANDS);
        addGradientBands(bands, 0.0, length, progress, false);

        // Side rails: constant angular edge columns so the grid stays disjoint corner to corner.
        // The centre column carries the smooth radial field; each rail feathers from that
        // field (column edge nearest the centre) to a rim-tinted edge colour (outer edge).
        double edgeAng = Math.min(half * 0.40, Math.clamp(borderW / Math.max(length, 1.0e-6), 0.02, 0.35));
        double innerAngle = half - edgeAng;
        double[][] cols = {{-half, -innerAngle}, {-innerAngle, innerAngle}, {innerAngle, half}};

        // Fine angular grid (96..256): the outer arc must read as a smooth
        // curve, not a faceted polygon with kinked corners.
        int segs = Math.clamp((int) Math.ceil(2.0 * half * length / 0.10), 96, 256);
        for (RadialBand band : bands) {
            float n0 = clamp01((float) (band.r0() / length));
            float n1 = clamp01((float) (band.r1() / length));
            int edgeInner = railEdgeArgb(n0, progress);
            int edgeOuter = railEdgeArgb(n1, progress);
            for (int col = 0; col < cols.length; col++) {
                double a0rel = cols[col][0];
                double a1rel = cols[col][1];
                int colSegs =
                        Math.max(
                                (col == 0 || col == 2) ? 8 : 1,
                                (int) Math.round(segs * (a1rel - a0rel) / (2.0 * half)));
                double colStep = (a1rel - a0rel) / colSegs;
                for (int i = 0; i < colSegs; i++) {
                    double ang0 = baseAng + a0rel + i * colStep;
                    double ang1 = baseAng + a0rel + (i + 1) * colStep;
                    if (col == 0) {
                        // Outer angular edge = rail rim tint, centre side = field colour.
                        emitPolarCell(
                                pose, vc, cx, cy, cz, band.r0(), band.r1(), ang0, ang1,
                                edgeInner, band.innerArgb(), edgeOuter, band.outerArgb());
                    } else if (col == 2) {
                        emitPolarCell(
                                pose, vc, cx, cy, cz, band.r0(), band.r1(), ang0, ang1,
                                band.innerArgb(), edgeInner, band.outerArgb(), edgeOuter);
                    } else {
                        emitPolarCell(
                                pose, vc, cx, cy, cz, band.r0(), band.r1(), ang0, ang1,
                                band.innerArgb(), band.outerArgb());
                    }
                }
            }
        }
    }

    private static void submitLine(
            PoseStack.Pose pose,
            VertexConsumer vc,
            AshvaldZone zone,
            float cx,
            float cy,
            float cz,
            double length,
            float progress) {
        double secondary = zone.secondary();
        double halfWidth =
                Double.isFinite(secondary) && secondary > 0.0 ? Math.max(secondary, 0.05) : 1.0;
        double ux = zone.dirX();
        double uz = zone.dirZ();
        double px = -uz;
        double pz = ux;

        double borderLat = Math.min(Math.clamp(halfWidth * 0.35, 0.06, 0.28), halfWidth * 0.45);

        List<RadialBand> bands = new ArrayList<>(RADIAL_BANDS);
        addGradientBands(bands, 0.0, length, progress, false);

        // Disjoint 3-column grid (unchanged): centre column = smooth radial field,
        // side rails feather from the field colour to a rim-tinted outer edge.
        double[][] cols = {
            {-halfWidth, -halfWidth + borderLat},
            {-halfWidth + borderLat, halfWidth - borderLat},
            {halfWidth - borderLat, halfWidth}
        };
        for (RadialBand band : bands) {
            float n0 = clamp01((float) (band.r0() / length));
            float n1 = clamp01((float) (band.r1() / length));
            int edgeInner = railEdgeArgb(n0, progress);
            int edgeOuter = railEdgeArgb(n1, progress);
            for (int col = 0; col < cols.length; col++) {
                if (col == 0) {
                    // (t0,s0)=edge, (t0,s1)=field, (t1,s0)=edge, (t1,s1)=field.
                    emitLineCell(
                            pose, vc, cx, cy, cz, ux, uz, px, pz,
                            band.r0(), band.r1(), cols[col][0], cols[col][1],
                            edgeInner, band.innerArgb(), edgeOuter, band.outerArgb());
                } else if (col == 2) {
                    emitLineCell(
                            pose, vc, cx, cy, cz, ux, uz, px, pz,
                            band.r0(), band.r1(), cols[col][0], cols[col][1],
                            band.innerArgb(), edgeInner, band.outerArgb(), edgeOuter);
                } else {
                    emitLineCell(
                            pose, vc, cx, cy, cz, ux, uz, px, pz,
                            band.r0(), band.r1(), cols[col][0], cols[col][1],
                            band.innerArgb(), band.outerArgb());
                }
            }
        }
    }

    private static void submitDonut(
            PoseStack.Pose pose,
            VertexConsumer vc,
            AshvaldZone zone,
            float cx,
            float cy,
            float cz,
            double outerR,
            float progress) {
        double secondary = zone.secondary();
        double innerR = Double.isFinite(secondary) ? Math.max(secondary, 0.0) : 0.0;
        if (innerR >= outerR) {
            return;
        }
        // normR runs across the ring width; both ring boundaries carry the rim.
        List<RadialBand> bands = new ArrayList<>(RADIAL_BANDS);
        addGradientBands(bands, innerR, outerR, progress, true);

        int segs = Math.clamp((int) Math.ceil(2.0 * Math.PI * outerR / 0.18), 96, 224);
        double step = 2.0 * Math.PI / segs;
        for (RadialBand band : bands) {
            for (int i = 0; i < segs; i++) {
                emitPolarCell(
                        pose, vc, cx, cy, cz, band.r0(), band.r1(), i * step, (i + 1) * step,
                        band.innerArgb(), band.outerArgb());
            }
        }
    }

    // ------------------------------------------------------------------ bands & colours

    /**
     * Splits {@code [r0, r1]} into {@link #RADIAL_BANDS} disjoint radial bands tiling the
     * whole interval. Each band's inner/outer colours are {@link #sampleZoneArgb} taken
     * exactly at its edges, and adjacent bands reuse the identical shared edge double, so
     * neighbouring boundary ARGBs are bit-identical and hardware interpolation is seamless.
     * Total danger area is preserved exactly at every charge progress.
     *
     * @param bothEdgeRims donut rings carry the rim on both the inner and outer boundary
     */
    private static void addGradientBands(
            List<RadialBand> bands, double r0, double r1, float progress, boolean bothEdgeRims) {
        if (!(r1 > r0)) {
            return;
        }
        double span = r1 - r0;
        double[] edges = new double[RADIAL_BANDS + 1];
        for (int k = 0; k <= RADIAL_BANDS; k++) {
            edges[k] = k == RADIAL_BANDS ? r1 : r0 + span * ((double) k / (double) RADIAL_BANDS);
        }
        for (int k = 0; k < RADIAL_BANDS; k++) {
            double b0 = edges[k];
            double b1 = edges[k + 1];
            if (!(b1 > b0)) {
                continue;
            }
            float n0 = clamp01((float) ((b0 - r0) / span));
            float n1 = clamp01((float) ((b1 - r0) / span));
            bands.add(
                    new RadialBand(
                            b0,
                            b1,
                            sampleZoneArgb(n0, progress, bothEdgeRims),
                            sampleZoneArgb(n1, progress, bothEdgeRims)));
        }
    }

    /** Single smooth field colour at normalised radius {@code normR} (outer rim only). */
    private static int sampleZoneArgb(float normR, float progress) {
        return sampleZoneArgb(normR, progress, false);
    }

    /**
     * Single smooth field colour at normalised radius {@code normR}: a dark-crimson
     * volcanic wash (alpha 40..84, rising gently with {@code normR} and deepening
     * slightly with charge {@code progress}) so the arena floor stays visible, plus a
     * subtle raised-cosine deep-crimson ember swell riding {@code normR ~= progress}
     * (half-width 0.16, +26 alpha toward (184,30,18), zero-slope at both feet so it
     * melts into the wash; strictly deep crimson with ZERO bright-orange ring), plus a
     * rim ramp over {@code normR in [0.92, 1.00]} into the crisp perimeter (228,52,26),
     * alpha 195..230 with a subtle flare over the last 20% of charge. Every channel is
     * a continuous blend, so adjacent samples interpolate with no cliff anywhere.
     * Minimum alpha is 40, so no band is ever skipped.
     */
    private static int sampleZoneArgb(float normR, float progress, boolean bothEdgeRims) {
        float norm = clamp01(normR);
        float prog = clamp01(progress);
        float a = 40.0f + 26.0f * norm + 18.0f * prog;
        float r = 142.0f;
        float g = 18.0f;
        float b = 16.0f;

        float d = norm - prog;
        if (Math.abs(d) < 0.16f) {
            float w = 0.5f + 0.5f * (float) Math.cos(Math.PI * (double) (d / 0.16f));
            a += 26.0f * w;
            r += (184.0f - r) * w;
            g += (30.0f - g) * w;
            b += (18.0f - b) * w;
        }

        float rimT = smoothstep(0.92f, 1.0f, norm);
        if (bothEdgeRims) {
            rimT = Math.max(rimT, smoothstep(0.92f, 1.0f, 1.0f - norm));
        }
        if (rimT > 0.0f) {
            float rimA = 195.0f + 35.0f * smoothstep(0.80f, 1.0f, prog);
            a += (rimA - a) * rimT;
            r += (RIM_R - r) * rimT;
            g += (RIM_G - g) * rimT;
            b += (RIM_B - b) * rimT;
        }
        return argb(
                Math.clamp(Math.round(a), 0, 255),
                Math.clamp(Math.round(r), 0, 255),
                Math.clamp(Math.round(g), 0, 255),
                Math.clamp(Math.round(b), 0, 255));
    }

    /** Crisp perimeter colour; flares subtly over the last 20% of the charge. */
    private static int rimPerimeterArgb(float progress) {
        float rimA = 195.0f + 35.0f * smoothstep(0.80f, 1.0f, clamp01(progress));
        return argb(Math.clamp(Math.round(rimA), 0, 255), RIM_R, RIM_G, RIM_B);
    }

    /**
     * Side-rail outer-edge colour: the field colour at the same radius blended toward the
     * perimeter rim, so a rail feathers smoothly from field (centre side) to rim (edge).
     */
    private static int railEdgeArgb(float normR, float progress) {
        return blendArgb(sampleZoneArgb(normR, progress), rimPerimeterArgb(progress), 0.55f);
    }

    private static int blendArgb(int c0, int c1, float f) {
        float t = clamp01(f);
        return argb(
                blendChannel((c0 >>> 24) & 0xFF, (c1 >>> 24) & 0xFF, t),
                blendChannel((c0 >>> 16) & 0xFF, (c1 >>> 16) & 0xFF, t),
                blendChannel((c0 >>> 8) & 0xFF, (c1 >>> 8) & 0xFF, t),
                blendChannel(c0 & 0xFF, c1 & 0xFF, t));
    }

    private static int blendChannel(int v0, int v1, float t) {
        return Math.clamp(Math.round(v0 + (v1 - v0) * t), 0, 255);
    }

    private static int argb(int a, int r, int g, int b) {
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    // ------------------------------------------------------------------ emission

    /**
     * Polar cell between angles {@code a0 < a1}. Top winding (inner0, inner1, outer1, outer0)
     * yields a +Y cross product in the (cos, sin) XZ parameterisation. The innermost
     * quad deliberately has two coincident vertices: the pipeline always consumes QUADS.
     */
    private static void emitPolarCell(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float cx,
            float cy,
            float cz,
            double r0,
            double r1,
            double a0,
            double a1,
            int innerArgb,
            int outerArgb) {
        emitPolarCell(pose, vc, cx, cy, cz, r0, r1, a0, a1, innerArgb, innerArgb, outerArgb, outerArgb);
    }

    /**
     * Polar cell with per-corner colours ({@code inner0/inner1} at {@code r0} for angles
     * {@code a0/a1}, {@code outer0/outer1} at {@code r1}); used by the feathered side rails.
     * Skipped only when every corner alpha is below 3 (field colours are always >= 42).
     */
    private static void emitPolarCell(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float cx,
            float cy,
            float cz,
            double r0,
            double r1,
            double a0,
            double a1,
            int inner0,
            int inner1,
            int outer0,
            int outer1) {
        if (alphaOf(inner0) < 3 && alphaOf(inner1) < 3 && alphaOf(outer0) < 3 && alphaOf(outer1) < 3) {
            return;
        }
        float ix0 = cx + (float) (Math.cos(a0) * r0);
        float iz0 = cz + (float) (Math.sin(a0) * r0);
        float ix1 = cx + (float) (Math.cos(a1) * r0);
        float iz1 = cz + (float) (Math.sin(a1) * r0);
        float ox0 = cx + (float) (Math.cos(a0) * r1);
        float oz0 = cz + (float) (Math.sin(a0) * r1);
        float ox1 = cx + (float) (Math.cos(a1) * r1);
        float oz1 = cz + (float) (Math.sin(a1) * r1);
        // Vertex order (inner0, inner1, outer1, outer0) matches the +Y winding.
        emitQuad4(pose, vc, ix0, cy, iz0, ix1, cy, iz1, ox1, cy, oz1, ox0, cy, oz0, inner0, inner1, outer1, outer0);
    }

    /** Axis-aligned (in zone space) line cell; top winding (t0,s0)-(t0,s1)-(t1,s1)-(t1,s0) faces +Y. */
    private static void emitLineCell(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float cx,
            float cy,
            float cz,
            double ux,
            double uz,
            double px,
            double pz,
            double t0,
            double t1,
            double s0,
            double s1,
            int innerArgb,
            int outerArgb) {
        emitLineCell(pose, vc, cx, cy, cz, ux, uz, px, pz, t0, t1, s0, s1, innerArgb, innerArgb, outerArgb, outerArgb);
    }

    /**
     * Line cell with per-corner colours ({@code t0s0/t0s1} at {@code t0}, {@code t1s0/t1s1}
     * at {@code t1}); used by the feathered side rails. Skipped only when every corner
     * alpha is below 3 (field colours are always >= 42).
     */
    private static void emitLineCell(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float cx,
            float cy,
            float cz,
            double ux,
            double uz,
            double px,
            double pz,
            double t0,
            double t1,
            double s0,
            double s1,
            int t0s0,
            int t0s1,
            int t1s0,
            int t1s1) {
        if (alphaOf(t0s0) < 3 && alphaOf(t0s1) < 3 && alphaOf(t1s0) < 3 && alphaOf(t1s1) < 3) {
            return;
        }
        float ax = cx + (float) (ux * t0 + px * s0);
        float az = cz + (float) (uz * t0 + pz * s0);
        float bx = cx + (float) (ux * t0 + px * s1);
        float bz = cz + (float) (uz * t0 + pz * s1);
        float cx2 = cx + (float) (ux * t1 + px * s1);
        float cz2 = cz + (float) (uz * t1 + pz * s1);
        float dx = cx + (float) (ux * t1 + px * s0);
        float dz = cz + (float) (uz * t1 + pz * s0);
        // Vertex order (t0s0, t0s1, t1s1, t1s0) matches the +Y winding.
        emitQuad4(pose, vc, ax, cy, az, bx, cy, bz, cx2, cy, cz2, dx, cy, dz, t0s0, t0s1, t1s1, t1s0);
    }

    /** Quad with one ARGB per vertex (in emission order); hardware interpolates between corners. */
    private static void emitQuad4(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            int argb0, int argb1, int argb2, int argb3) {
        emitVertex(pose, vc, x0, y0, z0,
                (argb0 >>> 16) & 0xFF, (argb0 >>> 8) & 0xFF, argb0 & 0xFF, alphaOf(argb0), 0.0f, 1.0f, 0.0f);
        emitVertex(pose, vc, x1, y1, z1,
                (argb1 >>> 16) & 0xFF, (argb1 >>> 8) & 0xFF, argb1 & 0xFF, alphaOf(argb1), 0.0f, 1.0f, 0.0f);
        emitVertex(pose, vc, x2, y2, z2,
                (argb2 >>> 16) & 0xFF, (argb2 >>> 8) & 0xFF, argb2 & 0xFF, alphaOf(argb2), 0.0f, 1.0f, 0.0f);
        emitVertex(pose, vc, x3, y3, z3,
                (argb3 >>> 16) & 0xFF, (argb3 >>> 8) & 0xFF, argb3 & 0xFF, alphaOf(argb3), 0.0f, 1.0f, 0.0f);
    }

    private static int alphaOf(int argb) {
        return (argb >>> 24) & 0xFF;
    }

    private static void emitVertex(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float x,
            float y,
            float z,
            int r,
            int g,
            int b,
            int a,
            float nx,
            float ny,
            float nz) {
        vc.addVertex(pose, x, y, z)
                .setColor(r, g, b, a)
                .setUv(WHITE_U, WHITE_V)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(FULLBRIGHT_LIGHT)
                .setNormal(pose, nx, ny, nz);
    }

    // ------------------------------------------------------------------ helpers

    private static boolean inRange(AshvaldZone zone, double camX, double camY, double camZ) {
        if (zone == null || zone.shape() == null) {
            return false;
        }
        double size = zone.size();
        if (!Double.isFinite(zone.x())
                || !Double.isFinite(zone.y())
                || !Double.isFinite(zone.z())
                || !Double.isFinite(size)
                || size <= 0.0) {
            return false;
        }
        double bound = boundingRadius(zone, size);
        double dx = zone.x() - camX;
        double dy = zone.y() - camY;
        double dz = zone.z() - camZ;
        double limit = MAX_CENTER_DISTANCE + bound;
        return dx * dx + dy * dy + dz * dz <= limit * limit;
    }

    private static double boundingRadius(AshvaldZone zone, double size) {
        return switch (zone.shape()) {
            case CIRCLE, CONE, DONUT -> size;
            case LINE -> Math.hypot(size, Double.isFinite(zone.secondary()) ? Math.abs(zone.secondary()) : 0.0);
        };
    }

    private static float clamp01(float v) {
        if (Float.isNaN(v)) {
            return 0.0f;
        }
        return Math.clamp(v, 0.0f, 1.0f);
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = Math.clamp((x - edge0) / (edge1 - edge0), 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }

    private static void logOnce(Throwable t) {
        if (!errorLogged) {
            errorLogged = true;
            LOG.warn("AshvaldZoneRenderer failed", t);
        }
    }
}
