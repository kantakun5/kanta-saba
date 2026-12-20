package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.blocks.CustomModelAst;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Deterministic rasterizer for one material's procedural texture tile
 * ({@code edge x edge} ARGB pixels) from {@link CustomModelAst.TextureOp}s.
 * Ops are applied in list order. No platform random or time sources are used:
 * NOISE is SplitMix64 driven solely by {@code op.seed()} and the pixel index.
 * Assumes ops already passed {@link CustomModelAst#validate()} for the same
 * resolution (out-of-range pixels are skipped defensively).
 */
public final class ModelMaterialRasterizer {
    private ModelMaterialRasterizer() {}

    /** Rasterizes ops onto a transparent-black tile. */
    public static int[] rasterizeTextureOps(List<CustomModelAst.TextureOp> ops, BlockResolution resolution) {
        Objects.requireNonNull(resolution, "resolution");
        int edge = resolution.edge();
        int[] tile = new int[edge * edge];
        applyAll(ops, tile, edge);
        return tile;
    }

    /** Rasterizes ops onto a tile pre-filled with the material base colour. */
    public static int[] rasterizeTextureOps(
            List<CustomModelAst.TextureOp> ops, BlockResolution resolution, int baseColorRgb) {
        Objects.requireNonNull(resolution, "resolution");
        int edge = resolution.edge();
        int[] tile = new int[edge * edge];
        Arrays.fill(tile, argb(baseColorRgb));
        applyAll(ops, tile, edge);
        return tile;
    }

    /** Rasterizes one material (base colour + ops) at the model's resolution. */
    public static int[] rasterizeMaterial(CustomModelAst.Material material, BlockResolution resolution) {
        Objects.requireNonNull(material, "material");
        return rasterizeTextureOps(material.textureOps(), resolution, material.colorRgb());
    }

    /** Encodes and enforces the shared PNG byte budget; never shrinks. */
    public static byte[] encodeChecked(int[] argb, int width, int height) {
        byte[] png = DeterministicPngCodec.encode(argb, width, height);
        if (png.length > CustomBlockContract.MAX_PNG_BYTES) {
            throw new WorkerException(CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED);
        }
        return png;
    }

    static long splitMix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static int argb(int rgb) {
        return 0xFF000000 | (rgb & 0xFFFFFF);
    }

    private static void applyAll(List<CustomModelAst.TextureOp> ops, int[] tile, int edge) {
        if (ops == null) {
            return;
        }
        for (CustomModelAst.TextureOp op : ops) {
            if (op != null && op.kind() != null) {
                applyOp(op, tile, edge);
            }
        }
    }

    private static void applyOp(CustomModelAst.TextureOp op, int[] tile, int edge) {
        switch (op.kind()) {
            case FILL -> Arrays.fill(tile, argb(op.colorRgb()));
            case RECT -> fillRect(tile, edge, op.x0(), op.y0(), op.x1(), op.y1(), argb(op.colorRgb()));
            case LINE -> applyLine(op, tile, edge);
            case CHECKER -> applyChecker(op, tile, edge);
            case NOISE -> applyNoise(op, tile, edge);
            case BORDER -> applyBorder(op, tile, edge);
            case GRADIENT -> applyGradient(op, tile, edge);
            case PIXEL -> put(tile, edge, op.x0(), op.y0(), argb(op.colorRgb()));
        }
    }

    private static void put(int[] tile, int edge, Integer x, Integer y, int c) {
        if (x == null || y == null) {
            return;
        }
        if (x >= 0 && x < edge && y >= 0 && y < edge) {
            tile[y * edge + x] = c;
        }
    }

    private static void fillRect(int[] tile, int edge, Integer x0, Integer y0, Integer x1, Integer y1, int c) {
        if (x0 == null || y0 == null || x1 == null || y1 == null) {
            return;
        }
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                put(tile, edge, x, y, c);
            }
        }
    }

    private static void applyChecker(CustomModelAst.TextureOp op, int[] tile, int edge) {
        int cs = op.cellSize() == null ? 1 : op.cellSize();
        if (cs < 1) {
            cs = 1;
        }
        int even = argb(op.colorRgb());
        int odd = argb(op.color2Rgb());
        for (int y = op.y0(); y <= op.y1(); y++) {
            for (int x = op.x0(); x <= op.x1(); x++) {
                boolean isEven = (((x - op.x0()) / cs) + ((y - op.y0()) / cs)) % 2 == 0;
                put(tile, edge, x, y, isEven ? even : odd);
            }
        }
    }

    private static void applyLine(CustomModelAst.TextureOp op, int[] tile, int edge) {
        int t = op.thickness() == null ? 1 : op.thickness();
        int c = argb(op.colorRgb());
        int x0 = op.x0(), y0 = op.y0(), x1 = op.x1(), y1 = op.y1();
        int dx = Math.abs(x1 - x0), sx = x0 < x1 ? 1 : -1;
        int dy = -Math.abs(y1 - y0), sy = y0 < y1 ? 1 : -1;
        int err = dx + dy;
        int x = x0, y = y0;
        while (true) {
            for (int oy = 0; oy < t; oy++) {
                for (int ox = 0; ox < t; ox++) {
                    put(tile, edge, x + ox, y + oy, c);
                }
            }
            if (x == x1 && y == y1) {
                break;
            }
            int e2 = 2 * err;
            if (e2 >= dy) {
                err += dy;
                x += sx;
            }
            if (e2 <= dx) {
                err += dx;
                y += sy;
            }
        }
    }

    private static void applyNoise(CustomModelAst.TextureOp op, int[] tile, int edge) {
        int rgb = op.colorRgb();
        int r = (rgb >>> 16) & 0xFF, g = (rgb >>> 8) & 0xFF, b = rgb & 0xFF;
        long seed = op.seed() == null ? 0L : op.seed();
        for (int y = op.y0(); y <= op.y1(); y++) {
            for (int x = op.x0(); x <= op.x1(); x++) {
                long pixelIndex = (long) y * edge + x;
                long h = splitMix64(seed ^ pixelIndex);
                int bucket = (int) ((h >>> 56) & 0xFF); // 0..255
                int scale = 128 + bucket; // 128..383 -> factor 0.5..~1.5 on /256
                int nr = clamp((r * scale) >>> 8);
                int ng = clamp((g * scale) >>> 8);
                int nb = clamp((b * scale) >>> 8);
                put(tile, edge, x, y, 0xFF000000 | (nr << 16) | (ng << 8) | nb);
            }
        }
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : Math.min(v, 255);
    }

    private static void applyBorder(CustomModelAst.TextureOp op, int[] tile, int edge) {
        int t = op.thickness() == null ? 1 : op.thickness();
        int c = argb(op.colorRgb());
        for (int y = op.y0(); y <= op.y1(); y++) {
            for (int x = op.x0(); x <= op.x1(); x++) {
                int inset = Math.min(Math.min(x - op.x0(), op.x1() - x),
                        Math.min(y - op.y0(), op.y1() - y));
                if (inset < t) {
                    put(tile, edge, x, y, c);
                }
            }
        }
    }

    private static void applyGradient(CustomModelAst.TextureOp op, int[] tile, int edge) {
        int c1 = op.colorRgb(), c2 = op.color2Rgb();
        int spanX = Math.max(1, op.x1() - op.x0());
        for (int y = op.y0(); y <= op.y1(); y++) {
            for (int x = op.x0(); x <= op.x1(); x++) {
                double t = (double) (x - op.x0()) / spanX;
                int r = lerp((c1 >>> 16) & 0xFF, (c2 >>> 16) & 0xFF, t);
                int g = lerp((c1 >>> 8) & 0xFF, (c2 >>> 8) & 0xFF, t);
                int b = lerp(c1 & 0xFF, c2 & 0xFF, t);
                put(tile, edge, x, y, 0xFF000000 | (r << 16) | (g << 8) | b);
            }
        }
    }

    private static int lerp(int a, int b, double t) {
        return clamp((int) Math.round(a + (b - a) * t));
    }
}
