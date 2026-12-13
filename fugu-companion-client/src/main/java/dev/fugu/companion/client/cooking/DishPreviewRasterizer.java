package dev.fugu.companion.client.cooking;

import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder.BakedQuad;
import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder.DishMesh;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Pure Java software 3D preview: 2x2 supersampled perspective projection with a Z-buffer,
 * neutral studio lighting with subtle specular gloss, auto-fit framing to prevent edge clipping,
 * a soft ground-contact shadow ellipse and distance-sorted translucent blending.
 */
public final class DishPreviewRasterizer {

    public static final int DEFAULT_SIZE = 128;
    public static final int MAX_RENDER_DIM = 2048;
    public static final long MAX_RENDER_PIXELS = 2_097_152L;

    private static final double CAMERA_DIST = 3.0;
    private static final double LIGHT_X = -0.45;
    private static final double LIGHT_Y = 0.75;
    private static final double LIGHT_Z = 0.55;
    private static final double Y_CENTER_OFFSET = 0.22;
    private static final double AUTO_FIT_MARGIN = 0.04;
    private static final double MIN_AUTO_FIT_SCALE = 0.62;

    private DishPreviewRasterizer() {}

    public static int[] render(DishMesh mesh) {
        return render(mesh, DEFAULT_SIZE, DEFAULT_SIZE, -32f, 22f);
    }

    public static int[] render(DishMesh mesh, float yawDeg, float pitchDeg) {
        return render(mesh, DEFAULT_SIZE, DEFAULT_SIZE, yawDeg, pitchDeg);
    }

    public static int[] render(DishMesh mesh, int width, int height, float yawDeg, float pitchDeg) {
        if (width <= 0
                || height <= 0
                || width > MAX_RENDER_DIM
                || height > MAX_RENDER_DIM
                || (long) width * (long) height > MAX_RENDER_PIXELS) {
            return new int[0];
        }
        if (mesh == null || mesh.isEmpty()) {
            return new int[width * height]; // transparent background
        }
        float yaw = Float.isFinite(yawDeg) ? yawDeg : 0f;
        float pitch = Float.isFinite(pitchDeg) ? pitchDeg : 0f;
        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(clamp(pitch, -85f, 85f));
        double cosYaw = Math.cos(yawRad);
        double sinYaw = Math.sin(yawRad);
        double cosPitch = Math.cos(pitchRad);
        double sinPitch = Math.sin(pitchRad);

        int ssW = width * 2;
        int ssH = height * 2;
        int[] ssPixels = new int[ssW * ssH];

        double baseScale = Math.min(ssW, ssH) * 0.74;
        double baseCenterX = ssW * 0.5;
        double baseCenterY = ssH * 0.52;
        Framing framing = computeFraming(
                mesh, cosYaw, sinYaw, cosPitch, sinPitch, ssW, ssH, baseCenterX, baseCenterY, baseScale);

        drawGroundShadow(ssPixels, ssW, ssH, framing.centerX(), framing.centerY(), framing.scale(), cosPitch);

        float[] zBuffer = new float[ssW * ssH];
        java.util.Arrays.fill(zBuffer, Float.POSITIVE_INFINITY);

        // Per-quad pixel stamps: a pixel covered by both triangles of one quad (the
        // shared diagonal) must be blended at most once per quad.
        int[] quadStamp = new int[ssW * ssH];
        int stampSeq = 0;

        List<Prepared> opaque = prepare(
                mesh.opaque(), cosYaw, sinYaw, cosPitch, sinPitch, framing.centerX(), framing.centerY(), framing.scale());
        for (Prepared q : opaque) {
            rasterize(ssPixels, zBuffer, ssW, ssH, q, false, quadStamp, ++stampSeq);
        }

        List<Prepared> translucent = prepare(
                mesh.translucent(), cosYaw, sinYaw, cosPitch, sinPitch, framing.centerX(), framing.centerY(), framing.scale());
        translucent.sort(Comparator.comparingDouble((Prepared q) -> q.avgDepth).reversed());
        for (Prepared q : translucent) {
            rasterize(ssPixels, zBuffer, ssW, ssH, q, true, quadStamp, ++stampSeq);
        }
        return downsample2x2(ssPixels, ssW, width, height);
    }

    private record Framing(double centerX, double centerY, double scale) {}

    private static Framing computeFraming(
            DishMesh mesh,
            double cosYaw, double sinYaw, double cosPitch, double sinPitch,
            int ssW, int ssH, double baseCenterX, double baseCenterY, double baseScale) {
        double minPx = Double.POSITIVE_INFINITY;
        double maxPx = Double.NEGATIVE_INFINITY;
        double minPy = Double.POSITIVE_INFINITY;
        double maxPy = Double.NEGATIVE_INFINITY;
        for (int pass = 0; pass < 2; pass++) {
            List<BakedQuad> list = pass == 0 ? mesh.opaque() : mesh.translucent();
            for (BakedQuad q : list) {
                if (q == null || q.isDegenerate()) {
                    continue;
                }
                double[] xs = {q.x0(), q.x1(), q.x2(), q.x3()};
                double[] ys = {q.y0() - Y_CENTER_OFFSET, q.y1() - Y_CENTER_OFFSET, q.y2() - Y_CENTER_OFFSET, q.y3() - Y_CENTER_OFFSET};
                double[] zs = {q.z0(), q.z1(), q.z2(), q.z3()};
                for (int i = 0; i < 4; i++) {
                    double vx = xs[i], vy = ys[i], vz = zs[i];
                    if (!Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)) {
                        continue;
                    }
                    double rx = vx * cosYaw + vz * sinYaw;
                    double rz = -vx * sinYaw + vz * cosYaw;
                    double ry = vy * cosPitch - rz * sinPitch;
                    double rz2 = vy * sinPitch + rz * cosPitch;
                    double persp = CAMERA_DIST / Math.max(0.35, CAMERA_DIST - rz2);
                    double px = baseCenterX + rx * baseScale * persp;
                    double py = baseCenterY - ry * baseScale * persp;
                    if (px < minPx) minPx = px;
                    if (px > maxPx) maxPx = px;
                    if (py < minPy) minPy = py;
                    if (py > maxPy) maxPy = py;
                }
            }
        }
        if (!Double.isFinite(minPx)) {
            return new Framing(baseCenterX, baseCenterY, baseScale);
        }
        double marginX = ssW * AUTO_FIT_MARGIN;
        double marginY = ssH * AUTO_FIT_MARGIN;
        if (minPx >= marginX && maxPx <= ssW - marginX && minPy >= marginY && maxPy <= ssH - marginY) {
            return new Framing(baseCenterX, baseCenterY, baseScale);
        }
        double spanW = Math.max(1e-3, maxPx - minPx);
        double spanH = Math.max(1e-3, maxPy - minPy);
        double availW = Math.max(1.0, ssW - 2.0 * marginX);
        double availH = Math.max(1.0, ssH - 2.0 * marginY);
        double fit = Math.max(MIN_AUTO_FIT_SCALE, Math.min(1.0, Math.min(availW / spanW, availH / spanH)));
        double sMinX = baseCenterX + (minPx - baseCenterX) * fit;
        double sMaxX = baseCenterX + (maxPx - baseCenterX) * fit;
        double sMinY = baseCenterY + (minPy - baseCenterY) * fit;
        double sMaxY = baseCenterY + (maxPy - baseCenterY) * fit;
        double shiftX = 0.0;
        if (sMaxX - sMinX <= availW) {
            if (sMinX < marginX) {
                shiftX = marginX - sMinX;
            } else if (sMaxX > ssW - marginX) {
                shiftX = (ssW - marginX) - sMaxX;
            }
        } else {
            shiftX = ssW * 0.5 - (sMinX + sMaxX) * 0.5;
        }
        double shiftY = 0.0;
        if (sMaxY - sMinY <= availH) {
            if (sMinY < marginY) {
                shiftY = marginY - sMinY;
            } else if (sMaxY > ssH - marginY) {
                shiftY = (ssH - marginY) - sMaxY;
            }
        } else {
            shiftY = ssH * 0.52 - (sMinY + sMaxY) * 0.5;
        }
        return new Framing(baseCenterX + shiftX, baseCenterY + shiftY, baseScale * fit);
    }

    public static int countVisiblePixels(int[] pixels) {
        if (pixels == null) {
            return 0;
        }
        int n = 0;
        for (int p : pixels) {
            if ((p >>> 24) != 0) {
                n++;
            }
        }
        return n;
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private static void drawGroundShadow(
            int[] pixels, int width, int height, double cx, double cy, double scale0, double cosPitch) {
        double rx = scale0 * 0.52;
        double ry = Math.max(2.0, scale0 * 0.14 * (0.35 + 0.65 * Math.abs(cosPitch)));
        double shadowY = cy + scale0 * 0.42;
        int x0 = Math.max(0, (int) Math.floor(cx - rx - 1));
        int x1 = Math.min(width - 1, (int) Math.ceil(cx + rx + 1));
        int y0 = Math.max(0, (int) Math.floor(shadowY - ry - 1));
        int y1 = Math.min(height - 1, (int) Math.ceil(shadowY + ry + 1));
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                double dx = (x + 0.5 - cx) / rx;
                double dy = (y + 0.5 - shadowY) / ry;
                double d2 = dx * dx + dy * dy;
                if (d2 >= 1.0) {
                    continue;
                }
                double falloff = Math.pow(1.0 - d2, 0.7);
                int alpha = (int) Math.round(96.0 * falloff);
                if (alpha <= 0) {
                    continue;
                }
                int index = y * width + x;
                pixels[index] = blendOver(pixels[index], (alpha << 24), 0, 0, 0, alpha);
            }
        }
    }

    private record Prepared(
            float sx0, float sy0, float sz0,
            float sx1, float sy1, float sz1,
            float sx2, float sy2, float sz2,
            float sx3, float sy3, float sz3,
            double avgDepth,
            int shadedArgb) {}

    private static List<Prepared> prepare(
            List<BakedQuad> quads,
            double cosYaw, double sinYaw, double cosPitch, double sinPitch,
            double centerX, double centerY, double scale0) {
        List<Prepared> out = new ArrayList<>(quads.size());
        double lightLen = Math.sqrt(LIGHT_X * LIGHT_X + LIGHT_Y * LIGHT_Y + LIGHT_Z * LIGHT_Z);
        double lx = LIGHT_X / lightLen;
        double ly = LIGHT_Y / lightLen;
        double lz = LIGHT_Z / lightLen;
        // Half-vector between normalized light L and camera view V = (0, 0, 1).
        double hLen = Math.sqrt(lx * lx + ly * ly + (lz + 1.0) * (lz + 1.0));
        double hx = lx / hLen;
        double hy = ly / hLen;
        double hz = (lz + 1.0) / hLen;
        for (BakedQuad q : quads) {
            if (q == null || q.isDegenerate()) {
                continue;
            }
            // Rotate normal (yaw about Y, then pitch about X) for two-sided studio lighting.
            double nx = q.nx() * cosYaw + q.nz() * sinYaw;
            double nz = -q.nx() * sinYaw + q.nz() * cosYaw;
            double ny = q.ny() * cosPitch - nz * sinPitch;
            double nz2 = q.ny() * sinPitch + nz * cosPitch;
            double facing = nz2; // camera looks along +Z after rotation
            double snx = nx;
            double sny = ny;
            double snz = nz2;
            if (facing < 0) {
                snx = -snx; sny = -sny; snz = -snz;
            }
            double diffuse = Math.max(0.0, snx * lx + sny * ly + snz * lz);
            double factor = 0.82 + 0.22 * diffuse;
            double ndoth = Math.max(0.0, snx * hx + sny * hy + snz * hz);
            double h2 = ndoth * ndoth;
            double h4 = h2 * h2;
            double h8 = h4 * h4;
            double spec = (h8 * h8 * h2) * 0.045;
            int shaded = studioShade(q.argb(), factor, spec);

            float[] xs = {q.x0(), q.x1(), q.x2(), q.x3()};
            float[] ys = {q.y0() - (float) Y_CENTER_OFFSET, q.y1() - (float) Y_CENTER_OFFSET, q.y2() - (float) Y_CENTER_OFFSET, q.y3() - (float) Y_CENTER_OFFSET};
            float[] zs = {q.z0(), q.z1(), q.z2(), q.z3()};
            float[] sx = new float[4];
            float[] sy = new float[4];
            float[] sd = new float[4]; // camera depth (smaller = closer)
            double depthSum = 0;
            boolean bad = false;
            for (int i = 0; i < 4; i++) {
                double vx = xs[i];
                double vy = ys[i];
                double vz = zs[i];
                if (!Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)) {
                    bad = true;
                    break;
                }
                double rx = vx * cosYaw + vz * sinYaw;
                double rz = -vx * sinYaw + vz * cosYaw;
                double ry = vy * cosPitch - rz * sinPitch;
                double rz2 = vy * sinPitch + rz * cosPitch;
                double persp = CAMERA_DIST / Math.max(0.35, CAMERA_DIST - rz2);
                double px = centerX + rx * scale0 * persp;
                double py = centerY - ry * scale0 * persp;
                double depth = CAMERA_DIST - rz2;
                if (!Double.isFinite(px) || !Double.isFinite(py) || !Double.isFinite(depth)) {
                    bad = true;
                    break;
                }
                sx[i] = (float) px;
                sy[i] = (float) py;
                sd[i] = (float) depth;
                depthSum += depth;
            }
            if (bad) {
                continue;
            }
            out.add(new Prepared(
                    sx[0], sy[0], sd[0], sx[1], sy[1], sd[1], sx[2], sy[2], sd[2], sx[3], sy[3], sd[3],
                    depthSum * 0.25, shaded));
        }
        return out;
    }

    private static int studioShade(int argb, double factor, double spec) {
        int a = (argb >>> 24) & 0xFF;
        double highlight = 255.0 * spec;
        int r = clamp8(Math.round(((argb >>> 16) & 0xFF) * factor * 1.015 + highlight));
        int g = clamp8(Math.round(((argb >>> 8) & 0xFF) * factor * 1.005 + highlight));
        int b = clamp8(Math.round((argb & 0xFF) * factor * 0.985 + highlight));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /** Premultiplied-alpha 2x2 box downsample for fringe-free anti-aliasing. */
    private static int[] downsample2x2(int[] ssPixels, int ssW, int width, int height) {
        int[] out = new int[width * height];
        for (int y = 0; y < height; y++) {
            int sy0 = (y << 1) * ssW;
            int sy1 = sy0 + ssW;
            int outRow = y * width;
            for (int x = 0; x < width; x++) {
                int sx = x << 1;
                int p00 = ssPixels[sy0 + sx];
                int p10 = ssPixels[sy0 + sx + 1];
                int p01 = ssPixels[sy1 + sx];
                int p11 = ssPixels[sy1 + sx + 1];
                int a0 = (p00 >>> 24) & 0xFF;
                int a1 = (p10 >>> 24) & 0xFF;
                int a2 = (p01 >>> 24) & 0xFF;
                int a3 = (p11 >>> 24) & 0xFF;
                int sumA = a0 + a1 + a2 + a3;
                if (sumA == 0) {
                    continue;
                }
                int outA = (sumA + 2) >>> 2;
                if (outA == 0) {
                    continue;
                }
                long sumR = ((p00 >>> 16) & 0xFF) * (long) a0
                        + ((p10 >>> 16) & 0xFF) * (long) a1
                        + ((p01 >>> 16) & 0xFF) * (long) a2
                        + ((p11 >>> 16) & 0xFF) * (long) a3;
                long sumG = ((p00 >>> 8) & 0xFF) * (long) a0
                        + ((p10 >>> 8) & 0xFF) * (long) a1
                        + ((p01 >>> 8) & 0xFF) * (long) a2
                        + ((p11 >>> 8) & 0xFF) * (long) a3;
                long sumB = (p00 & 0xFF) * (long) a0
                        + (p10 & 0xFF) * (long) a1
                        + (p01 & 0xFF) * (long) a2
                        + (p11 & 0xFF) * (long) a3;
                int half = sumA >>> 1;
                int outR = clamp8((sumR + half) / sumA);
                int outG = clamp8((sumG + half) / sumA);
                int outB = clamp8((sumB + half) / sumA);
                out[outRow + x] = (outA << 24) | (outR << 16) | (outG << 8) | outB;
            }
        }
        return out;
    }

    private static int clamp8(long v) {
        if (v < 0) return 0;
        if (v > 255) return 255;
        return (int) v;
    }

    private static void rasterize(
            int[] pixels, float[] zBuffer, int width, int height, Prepared q, boolean translucentPass,
            int[] quadStamp, int stampId) {
        rasterizeTriangle(pixels, zBuffer, width, height,
                q.sx0(), q.sy0(), q.sz0(), q.sx1(), q.sy1(), q.sz1(), q.sx2(), q.sy2(), q.sz2(),
                q.shadedArgb(), translucentPass, quadStamp, stampId);
        rasterizeTriangle(pixels, zBuffer, width, height,
                q.sx0(), q.sy0(), q.sz0(), q.sx2(), q.sy2(), q.sz2(), q.sx3(), q.sy3(), q.sz3(),
                q.shadedArgb(), translucentPass, quadStamp, stampId);
    }

    private static void rasterizeTriangle(
            int[] pixels, float[] zBuffer, int width, int height,
            float ax, float ay, float az,
            float bx, float by, float bz,
            float cx, float cy, float cz,
            int argb, boolean translucentPass, int[] quadStamp, int stampId) {
        float area2 = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
        if (!Float.isFinite(area2) || Math.abs(area2) < 1e-9f) {
            return;
        }
        float invArea2 = 1.0f / area2;
        int minX = Math.max(0, (int) Math.floor(Math.min(ax, Math.min(bx, cx))));
        int maxX = Math.min(width - 1, (int) Math.ceil(Math.max(ax, Math.max(bx, cx))));
        int minY = Math.max(0, (int) Math.floor(Math.min(ay, Math.min(by, cy))));
        int maxY = Math.min(height - 1, (int) Math.ceil(Math.max(ay, Math.max(by, cy))));
        int srcA = (argb >>> 24) & 0xFF;
        int srcR = (argb >>> 16) & 0xFF;
        int srcG = (argb >>> 8) & 0xFF;
        int srcB = argb & 0xFF;
        for (int y = minY; y <= maxY; y++) {
            float py = y + 0.5f;
            for (int x = minX; x <= maxX; x++) {
                float px = x + 0.5f;
                float w0 = ((bx - px) * (cy - py) - (by - py) * (cx - px)) * invArea2;
                float w1 = ((cx - px) * (ay - py) - (cy - py) * (ax - px)) * invArea2;
                float w2 = 1.0f - w0 - w1;
                if (w0 < -0.001f || w1 < -0.001f || w2 < -0.001f) {
                    continue;
                }
                float depth = w0 * az + w1 * bz + w2 * cz;
                if (!Float.isFinite(depth)) {
                    continue;
                }
                int index = y * width + x;
                if (depth > zBuffer[index]) {
                    continue; // behind what is already drawn
                }
                if (srcA == 0) {
                    continue; // fully transparent: never stamp, blend, or write depth
                }
                if (quadStamp != null) {
                    if (quadStamp[index] == stampId) {
                        continue; // already shaded by this quad's other triangle (diagonal)
                    }
                    quadStamp[index] = stampId;
                }
                if (translucentPass) {
                    // Translucent surfaces only depth-test; writing depth here would
                    // occlude other translucent layers drawn later in the sorted pass.
                    pixels[index] = blendOver(pixels[index], argb, srcR, srcG, srcB, srcA);
                } else {
                    zBuffer[index] = depth;
                    if (srcA >= 255) {
                        pixels[index] = argb;
                    } else {
                        pixels[index] = blendOver(pixels[index], argb, srcR, srcG, srcB, srcA);
                    }
                }
            }
        }
    }

    private static int blendOver(int dstArgb, int srcArgb, int srcR, int srcG, int srcB, int srcA) {
        if (srcA <= 0) {
            return dstArgb;
        }
        if (srcA >= 255) {
            return 0xFF000000 | (srcArgb & 0x00FFFFFF);
        }
        int dstA = (dstArgb >>> 24) & 0xFF;
        if (dstA == 0) {
            return (srcA << 24) | (srcR << 16) | (srcG << 8) | srcB;
        }
        int invSa = 255 - srcA;
        int dstFactor = dstA * invSa;
        int srcW = srcA * 255;
        int numA = srcW + dstFactor;
        if (numA <= 0) {
            return 0;
        }
        int dstR = (dstArgb >>> 16) & 0xFF;
        int dstG = (dstArgb >>> 8) & 0xFF;
        int dstB = dstArgb & 0xFF;
        int half = numA >>> 1;
        int r = clamp8((srcR * srcW + dstR * dstFactor + half) / numA);
        int g = clamp8((srcG * srcW + dstG * dstFactor + half) / numA);
        int b = clamp8((srcB * srcW + dstB * dstFactor + half) / numA);
        int a = clamp8((numA + 127) / 255);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}
