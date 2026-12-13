package dev.fugu.companion.client.cooking;

import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder.BakedQuad;
import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder.DishMesh;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Pure Java software 3D preview: perspective projection with a Z-buffer, warm lantern
 * direction light, a soft ground-contact shadow ellipse and distance-sorted translucent
 * blending. Renders a 128x128 preview in roughly 1-3 ms.
 */
public final class DishPreviewRasterizer {

    public static final int DEFAULT_SIZE = 128;

    private static final double CAMERA_DIST = 3.0;
    private static final double LIGHT_X = -0.45;
    private static final double LIGHT_Y = 0.75;
    private static final double LIGHT_Z = 0.55;

    private DishPreviewRasterizer() {}

    public static int[] render(DishMesh mesh) {
        return render(mesh, DEFAULT_SIZE, DEFAULT_SIZE, -32f, 22f);
    }

    public static int[] render(DishMesh mesh, float yawDeg, float pitchDeg) {
        return render(mesh, DEFAULT_SIZE, DEFAULT_SIZE, yawDeg, pitchDeg);
    }

    public static int[] render(DishMesh mesh, int width, int height, float yawDeg, float pitchDeg) {
        if (width <= 0 || height <= 0) {
            return new int[0];
        }
        int[] pixels = new int[width * height]; // transparent background
        if (mesh == null || mesh.isEmpty()) {
            return pixels;
        }
        float yaw = Float.isFinite(yawDeg) ? yawDeg : 0f;
        float pitch = Float.isFinite(pitchDeg) ? pitchDeg : 0f;
        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(clamp(pitch, -85f, 85f));
        double cosYaw = Math.cos(yawRad);
        double sinYaw = Math.sin(yawRad);
        double cosPitch = Math.cos(pitchRad);
        double sinPitch = Math.sin(pitchRad);

        double scale0 = Math.min(width, height) * 0.74;
        double centerX = width * 0.5;
        double centerY = height * 0.52;

        drawGroundShadow(pixels, width, height, centerX, centerY, scale0, cosPitch);

        float[] zBuffer = new float[width * height];
        java.util.Arrays.fill(zBuffer, Float.POSITIVE_INFINITY);

        // Per-quad pixel stamps: a pixel covered by both triangles of one quad (the
        // shared diagonal) must be blended at most once per quad.
        int[] quadStamp = new int[width * height];
        int stampSeq = 0;

        List<Prepared> opaque = prepare(mesh.opaque(), cosYaw, sinYaw, cosPitch, sinPitch, centerX, centerY, scale0);
        for (Prepared q : opaque) {
            rasterize(pixels, zBuffer, width, height, q, false, quadStamp, ++stampSeq);
        }

        List<Prepared> translucent = prepare(mesh.translucent(), cosYaw, sinYaw, cosPitch, sinPitch, centerX, centerY, scale0);
        translucent.sort(Comparator.comparingDouble((Prepared q) -> q.avgDepth).reversed());
        for (Prepared q : translucent) {
            rasterize(pixels, zBuffer, width, height, q, true, quadStamp, ++stampSeq);
        }
        return pixels;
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
        for (BakedQuad q : quads) {
            if (q == null || q.isDegenerate()) {
                continue;
            }
            // Rotate normal (yaw about Y, then pitch about X) for two-sided lantern lighting.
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
            double factor = 0.55 + 0.45 * diffuse;
            int shaded = warmShade(q.argb(), factor);

            float[] xs = {q.x0(), q.x1(), q.x2(), q.x3()};
            float[] ys = {q.y0() - 0.22f, q.y1() - 0.22f, q.y2() - 0.22f, q.y3() - 0.22f};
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

    private static int warmShade(int argb, double factor) {
        int a = (argb >>> 24) & 0xFF;
        int r = clamp8(Math.round(((argb >>> 16) & 0xFF) * factor * 1.05));
        int g = clamp8(Math.round(((argb >>> 8) & 0xFF) * factor * 0.99));
        int b = clamp8(Math.round((argb & 0xFF) * factor * 0.90));
        return (a << 24) | (r << 16) | (g << 8) | b;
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
                float w0 = ((bx - px) * (cy - py) - (by - py) * (cx - px)) / area2;
                float w1 = ((cx - px) * (ay - py) - (cy - py) * (ax - px)) / area2;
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
        int dstR = (dstArgb >>> 16) & 0xFF;
        int dstG = (dstArgb >>> 8) & 0xFF;
        int dstB = dstArgb & 0xFF;
        double sa = srcA / 255.0;
        double da = dstA / 255.0;
        double outA = sa + da * (1.0 - sa);
        if (outA <= 1e-9) {
            return 0;
        }
        int r = clamp8(Math.round((srcR * sa + dstR * da * (1.0 - sa)) / outA));
        int g = clamp8(Math.round((srcG * sa + dstG * da * (1.0 - sa)) / outA));
        int b = clamp8(Math.round((srcB * sa + dstB * da * (1.0 - sa)) / outA));
        int a = clamp8(Math.round(outA * 255.0));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}
