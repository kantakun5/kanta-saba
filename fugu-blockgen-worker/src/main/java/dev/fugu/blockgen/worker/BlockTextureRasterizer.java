package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.BlockFace6;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockTextureAst;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.blocks.FaceRect;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Deterministic rasterizer for {@link BlockTextureAst} v1 onto a 32-bit ARGB strip
 * ({@code 6*edge x edge}, face order UP,DOWN,NORTH,SOUTH,EAST,WEST).
 * No platform random or time sources are used: NOISE is
 * SplitMix64 driven solely by {@code op.seed()} and pixel coordinates.
 */
public final class BlockTextureRasterizer {
    private BlockTextureRasterizer() {}

    /** Rasterizes to ARGB strip pixels. Throws {@link IllegalArgumentException} if AST invalid. */
    public static int[] rasterize(BlockTextureAst ast) {
        Objects.requireNonNull(ast, "ast");
        ast.validate();
        int edge = ast.resolution().edge();
        int width = 6 * edge;
        int[] strip = new int[width * edge];
        // Faces stored by index; transparent black (0x00000000) by default.
        int[][] faces = new int[6][edge * edge];
        for (int idx : topologicalFaceOrder(ast)) {
            BlockTextureAst.FaceOps faceOps = ast.faces().get(idx);
            int[] face = faces[idx];
            for (BlockTextureAst.TextureOp op : faceOps.ops()) {
                applyOp(op, face, faces, edge);
            }
        }
        for (int f = 0; f < 6; f++) {
            int off = f * edge;
            for (int y = 0; y < edge; y++) {
                System.arraycopy(faces[f], y * edge, strip, y * width + off, edge);
            }
        }
        return strip;
    }

    /** Rasterizes and encodes PNG; never shrinks. Over-limit is an explicit error. */
    public static byte[] rasterizeToPng(BlockTextureAst ast) {
        int[] strip = rasterize(ast);
        return encodeChecked(strip, ast.resolution().stripWidth(), ast.resolution().stripHeight());
    }

    public static byte[] encodeChecked(int[] argb, int width, int height) {
        byte[] png = DeterministicPngCodec.encode(argb, width, height);
        if (png.length > CustomBlockContract.MAX_PNG_BYTES) {
            throw new WorkerException(CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED);
        }
        return png;
    }

    /** Nearest-neighbour resize (no colour averaging). */
    public static int[] resizeNearest(int[] argb, int srcW, int srcH, int dstW, int dstH) {
        long srcPixels = (long) srcW * (long) srcH;
        long dstPixels = (long) dstW * (long) dstH;
        if (argb == null || srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0
                || srcPixels > Integer.MAX_VALUE - 8L || dstPixels > Integer.MAX_VALUE - 8L
                || (long) argb.length != srcPixels) {
            throw new IllegalArgumentException("resizeNearest arguments invalid");
        }
        int[] out = new int[(int) dstPixels];
        for (int y = 0; y < dstH; y++) {
            int sy = (int) ((y * (long) srcH) / dstH);
            for (int x = 0; x < dstW; x++) {
                int sx = (int) ((x * (long) srcW) / dstW);
                out[y * dstW + x] = argb[sy * srcW + sx];
            }
        }
        return out;
    }

    /**
     * Strict masked edit: validates base size/hash/dimensions, replaces only the target
     * face rectangle, re-encodes and re-decodes verifying every pixel outside the mask
     * (and on the other five faces) is bit-identical including transparent RGB bits.
     */
    public static byte[] editRegion(
            byte[] basePng, String baseSha256, BlockResolution resolution, FaceRect rect,
            int[] replacementFacePixels) {
        Objects.requireNonNull(resolution, "resolution");
        Objects.requireNonNull(rect, "rect");
        rect.validateFor(resolution);
        int edge = resolution.edge();
        if (replacementFacePixels == null || replacementFacePixels.length != edge * edge) {
            throw new WorkerException(CustomBlockErrorCode.PNG_DIMENSION_INVALID);
        }
        if (basePng == null || basePng.length == 0) {
            throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT);
        }
        if (basePng.length > CustomBlockContract.MAX_PNG_BYTES) {
            throw new WorkerException(CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED);
        }
        if (baseSha256 == null || !Sha256.hex(basePng).equals(baseSha256)) {
            throw new WorkerException(CustomBlockErrorCode.PNG_HASH_MISMATCH);
        }
        int[] dims = DeterministicPngCodec.peekDimensions(basePng);
        if (dims[0] != 6 * edge || dims[1] != edge) {
            throw new WorkerException(CustomBlockErrorCode.PNG_DIMENSION_INVALID);
        }
        DeterministicPngCodec.DecodedPng decoded = DeterministicPngCodec.decode(basePng);
        if (decoded.width() != 6 * edge || decoded.height() != edge) {
            throw new WorkerException(CustomBlockErrorCode.PNG_DIMENSION_INVALID);
        }
        int width = 6 * edge;
        int[] mutated = Arrays.copyOf(decoded.argb(), decoded.argb().length);
        int faceOff = rect.face().index() * edge;
        for (int y = rect.y0(); y <= rect.y1(); y++) {
            for (int x = rect.x0(); x <= rect.x1(); x++) {
                mutated[y * width + faceOff + x] = replacementFacePixels[y * edge + x];
            }
        }
        byte[] encoded = encodeChecked(mutated, width, edge);
        DeterministicPngCodec.DecodedPng roundTrip = DeterministicPngCodec.decode(encoded);
        if (!Arrays.equals(roundTrip.argb(), mutated)) {
            throw new WorkerException(CustomBlockErrorCode.INTERNAL_ERROR);
        }
        // Explicit 0-bit outside-mask verification (also implied by full equality above).
        int[] rt = roundTrip.argb();
        int[] base = decoded.argb();
        for (int y = 0; y < edge; y++) {
            for (int x = 0; x < width; x++) {
                int gx = x;
                boolean inside = faceOff <= gx && gx < faceOff + edge
                        && gx - faceOff >= rect.x0() && gx - faceOff <= rect.x1()
                        && y >= rect.y0() && y <= rect.y1();
                if (!inside && rt[y * width + x] != base[y * width + x]) {
                    throw new WorkerException(CustomBlockErrorCode.INTERNAL_ERROR);
                }
            }
        }
        return encoded;
    }

    /** Masked edit using the replacement face rendered from {@code ast}. */
    public static byte[] editRegion(
            byte[] basePng, String baseSha256, BlockResolution resolution, FaceRect rect,
            BlockTextureAst ast) {
        Objects.requireNonNull(ast, "ast");
        if (ast.resolution() != resolution) {
            throw new WorkerException(CustomBlockErrorCode.TEXTURE_AST_INVALID);
        }
        int[] strip = rasterize(ast);
        return editRegion(basePng, baseSha256, resolution, rect, extractFace(strip, resolution, rect.face()));
    }

    public static int[] extractFace(int[] strip, BlockResolution resolution, BlockFace6 face) {
        int edge = resolution.edge();
        int width = 6 * edge;
        int[] out = new int[edge * edge];
        int off = face.index() * edge;
        for (int y = 0; y < edge; y++) {
            System.arraycopy(strip, y * width + off, out, y * edge, edge);
        }
        return out;
    }

    private static List<Integer> topologicalFaceOrder(BlockTextureAst ast) {
        Map<Integer, List<Integer>> deps = new HashMap<>();
        for (int i = 0; i < 6; i++) {
            List<Integer> d = new ArrayList<>();
            for (var op : ast.faces().get(i).ops()) {
                if (op.kind() == BlockTextureAst.TextureOpKind.COPY_FACE) {
                    if (op.sourceFace() == ast.faces().get(i).face()) {
                        throw new IllegalArgumentException("COPY_FACE self-reference");
                    }
                    d.add(op.sourceFace().index());
                }
            }
            deps.put(i, d);
        }
        List<Integer> order = new ArrayList<>();
        Set<Integer> done = new HashSet<>();
        Deque<Integer> stack = new ArrayDeque<>();
        for (int i = 0; i < 6; i++) visit(i, deps, done, new HashSet<>(), stack, order);
        return order;
    }

    private static void visit(int node, Map<Integer, List<Integer>> deps, Set<Integer> done,
                              Set<Integer> inStack, Deque<Integer> stack, List<Integer> order) {
        if (done.contains(node)) return;
        if (inStack.contains(node)) throw new IllegalArgumentException("COPY_FACE dependency cycle");
        inStack.add(node);
        stack.push(node);
        for (int dep : deps.getOrDefault(node, List.of())) visit(dep, deps, done, inStack, stack, order);
        stack.pop();
        inStack.remove(node);
        done.add(node);
        order.add(node);
    }

    private static int argb(int rgb) {
        return 0xFF000000 | (rgb & 0xFFFFFF);
    }

    private static void applyOp(BlockTextureAst.TextureOp op, int[] face, int[][] faces, int edge) {
        switch (op.kind()) {
            case FILL -> {
                int c = argb(op.colorRgb());
                Arrays.fill(face, c);
            }
            case RECT -> fillRect(face, edge, op.x0(), op.y0(), op.x1(), op.y1(), argb(op.colorRgb()));
            case LINE -> applyLine(op, face, edge);
            case CHECKER -> {
                int cs = op.cellSize();
                for (int y = op.y0(); y <= op.y1(); y++) {
                    for (int x = op.x0(); x <= op.x1(); x++) {
                        boolean even = (((x - op.x0()) / cs) + ((y - op.y0()) / cs)) % 2 == 0;
                        face[y * edge + x] = argb(even ? op.colorRgb() : op.color2Rgb());
                    }
                }
            }
            case NOISE -> applyNoise(op, face, edge);
            case BORDER -> applyBorder(op, face, edge);
            case GRADIENT -> applyGradient(op, face, edge);
            case PIXEL -> face[op.y0() * edge + op.x0()] = argb(op.colorRgb());
            case COPY_FACE -> applyCopy(op, face, faces, edge);
        }
    }

    private static void fillRect(int[] face, int edge, int x0, int y0, int x1, int y1, int c) {
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) face[y * edge + x] = c;
        }
    }

    private static void applyLine(BlockTextureAst.TextureOp op, int[] face, int edge) {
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
                    int px = x + ox, py = y + oy;
                    if (px >= 0 && px < edge && py >= 0 && py < edge) face[py * edge + px] = c;
                }
            }
            if (x == x1 && y == y1) break;
            int e2 = 2 * err;
            if (e2 >= dy) { err += dy; x += sx; }
            if (e2 <= dx) { err += dx; y += sy; }
        }
    }

    static long splitMix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static void applyNoise(BlockTextureAst.TextureOp op, int[] face, int edge) {
        int rgb = op.colorRgb();
        int r = (rgb >>> 16) & 0xFF, g = (rgb >>> 8) & 0xFF, b = rgb & 0xFF;
        long seed = op.seed();
        for (int y = op.y0(); y <= op.y1(); y++) {
            for (int x = op.x0(); x <= op.x1(); x++) {
                long coord = ((long) x << 32) | (y & 0xFFFFFFFFL);
                long h = splitMix64(seed ^ splitMix64(coord + 0x9E3779B97F4A7C15L));
                int bucket = (int) ((h >>> 56) & 0xFF); // 0..255
                int scale = 128 + bucket; // 128..383 -> factor 0.5..~1.5 on /256
                int nr = clamp((r * scale) >>> 8);
                int ng = clamp((g * scale) >>> 8);
                int nb = clamp((b * scale) >>> 8);
                face[y * edge + x] = 0xFF000000 | (nr << 16) | (ng << 8) | nb;
            }
        }
    }

    private static int clamp(int v) { return v < 0 ? 0 : Math.min(v, 255); }

    private static void applyBorder(BlockTextureAst.TextureOp op, int[] face, int edge) {
        int t = op.thickness();
        int c = argb(op.colorRgb());
        for (int y = op.y0(); y <= op.y1(); y++) {
            for (int x = op.x0(); x <= op.x1(); x++) {
                int inset = Math.min(Math.min(x - op.x0(), op.x1() - x), Math.min(y - op.y0(), op.y1() - y));
                if (inset < t) face[y * edge + x] = c;
            }
        }
    }

    private static void applyGradient(BlockTextureAst.TextureOp op, int[] face, int edge) {
        int c1 = op.colorRgb(), c2 = op.color2Rgb();
        int spanX = Math.max(1, op.x1() - op.x0());
        for (int y = op.y0(); y <= op.y1(); y++) {
            for (int x = op.x0(); x <= op.x1(); x++) {
                double t = (double) (x - op.x0()) / spanX;
                int r = lerp((c1 >>> 16) & 0xFF, (c2 >>> 16) & 0xFF, t);
                int g = lerp((c1 >>> 8) & 0xFF, (c2 >>> 8) & 0xFF, t);
                int b = lerp(c1 & 0xFF, c2 & 0xFF, t);
                face[y * edge + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
    }

    private static int lerp(int a, int b, double t) {
        return clamp((int) Math.round(a + (b - a) * t));
    }

    private static void applyCopy(BlockTextureAst.TextureOp op, int[] face, int[][] faces, int edge) {
        int[] src = faces[op.sourceFace().index()];
        // Transform order: rotate90 (clockwise) first, then flipX, then flipY.
        int[] tmp = new int[edge * edge];
        for (int y = 0; y < edge; y++) {
            for (int x = 0; x < edge; x++) {
                int sx = op.rotate90() ? y : x;
                int sy = op.rotate90() ? (edge - 1 - x) : y;
                tmp[y * edge + x] = src[sy * edge + sx];
            }
        }
        for (int y = 0; y < edge; y++) {
            for (int x = 0; x < edge; x++) {
                int sx = op.flipX() ? (edge - 1 - x) : x;
                int sy = op.flipY() ? (edge - 1 - y) : y;
                face[y * edge + x] = tmp[sy * edge + sx];
            }
        }
    }
}
