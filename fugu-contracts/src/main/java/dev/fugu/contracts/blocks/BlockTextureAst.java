package dev.fugu.contracts.blocks;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * BlockTextureAst v1: a finite, deterministic drawing program for the 6-face strip.
 * Faces are fixed in strip order (UP=0, DOWN=1, NORTH=2, SOUTH=3, EAST=4, WEST=5),
 * resolution is 16/32/64, each face holds at most 64 ops, and COPY_FACE graphs must be
 * acyclic (self-reference and cycles are rejected by {@link #validate()}).
 */
public record BlockTextureAst(int astVersion, BlockResolution resolution, List<FaceOps> faces) {
    public static final int AST_VERSION = 1;

    public enum TextureOpKind {
        FILL,
        RECT,
        LINE,
        CHECKER,
        NOISE,
        BORDER,
        GRADIENT,
        PIXEL,
        COPY_FACE;

        public static TextureOpKind fromWireName(String name) {
            if (name == null) {
                throw new IllegalArgumentException("TextureOpKind name must not be null");
            }
            for (TextureOpKind kind : values()) {
                if (kind.name().equals(name)) {
                    return kind;
                }
            }
            throw new IllegalArgumentException("unknown TextureOpKind: " + name);
        }
    }

    /**
     * One finite drawing op. Boxed fields are null when the kind does not use them;
     * validation enforces exactly which fields each kind requires or forbids.
     * Coordinates are inclusive. Colours are sRGB packed as 0xRRGGBB.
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
            Integer thickness,
            BlockFace6 sourceFace,
            boolean flipX,
            boolean flipY,
            boolean rotate90) {

        public TextureOp {
            Objects.requireNonNull(kind, "kind");
        }

        public static TextureOp fill(int colorRgb) {
            return new TextureOp(TextureOpKind.FILL, null, null, null, null, colorRgb, null, null, null, null, null, false, false, false);
        }

        public static TextureOp rect(int x0, int y0, int x1, int y1, int colorRgb) {
            return new TextureOp(TextureOpKind.RECT, x0, y0, x1, y1, colorRgb, null, null, null, null, null, false, false, false);
        }

        public static TextureOp line(int x0, int y0, int x1, int y1, int colorRgb) {
            return line(x0, y0, x1, y1, colorRgb, 1);
        }

        public static TextureOp line(int x0, int y0, int x1, int y1, int colorRgb, int thickness) {
            return new TextureOp(TextureOpKind.LINE, x0, y0, x1, y1, colorRgb, null, null, null, thickness, null, false, false, false);
        }

        public static TextureOp checker(int x0, int y0, int x1, int y1, int cellSize, int colorRgb, int color2Rgb) {
            return new TextureOp(TextureOpKind.CHECKER, x0, y0, x1, y1, colorRgb, color2Rgb, null, cellSize, null, null, false, false, false);
        }

        public static TextureOp noise(int x0, int y0, int x1, int y1, long seed, int colorRgb) {
            return new TextureOp(TextureOpKind.NOISE, x0, y0, x1, y1, colorRgb, null, seed, null, null, null, false, false, false);
        }

        public static TextureOp border(int x0, int y0, int x1, int y1, int thickness, int colorRgb) {
            return new TextureOp(TextureOpKind.BORDER, x0, y0, x1, y1, colorRgb, null, null, null, thickness, null, false, false, false);
        }

        public static TextureOp gradient(int x0, int y0, int x1, int y1, int colorRgb, int color2Rgb) {
            return new TextureOp(TextureOpKind.GRADIENT, x0, y0, x1, y1, colorRgb, color2Rgb, null, null, null, null, false, false, false);
        }

        public static TextureOp pixel(int x, int y, int colorRgb) {
            return new TextureOp(TextureOpKind.PIXEL, x, y, x, y, colorRgb, null, null, null, null, null, false, false, false);
        }

        public static TextureOp copyFace(BlockFace6 sourceFace, boolean flipX, boolean flipY, boolean rotate90) {
            return new TextureOp(TextureOpKind.COPY_FACE, null, null, null, null, null, null, null, null, null, sourceFace, flipX, flipY, rotate90);
        }
    }

    /** Ops for one face. */
    public record FaceOps(BlockFace6 face, List<TextureOp> ops) {
        public FaceOps {
            Objects.requireNonNull(face, "face");
            ops = ops == null ? List.of() : List.copyOf(ops);
        }
    }

    public BlockTextureAst {
        // Resolution/faces nullability is enforced by validate(); keep construction permissive
        // so validate() can act as the single fail-closed gate for decoded input.
        faces = faces == null ? List.of() : List.copyOf(faces);
    }

    /** Convenience constructor: version 1, six faces in strip order. */
    public static BlockTextureAst of(BlockResolution resolution, List<FaceOps> faces) {
        return new BlockTextureAst(AST_VERSION, resolution, faces);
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
     * wrong version/resolution, missing or reordered faces, &gt;64 ops per face, out-of-bounds
     * coordinates/colours, missing NOISE seed, malformed per-kind fields, COPY_FACE
     * self-reference or dependency cycle.
     */
    public void validate() {
        if (astVersion != AST_VERSION) {
            throw new IllegalArgumentException("astVersion must be " + AST_VERSION + ": " + astVersion);
        }
        if (resolution == null) {
            throw new IllegalArgumentException("resolution must not be null");
        }
        if (faces.size() != 6) {
            throw new IllegalArgumentException("faces must contain exactly 6 entries: " + faces.size());
        }
        BlockFace6[] order = BlockFace6.stripOrder();
        Map<BlockFace6, List<BlockFace6>> copyGraph = new HashMap<>();
        for (int i = 0; i < 6; i++) {
            FaceOps faceOps = faces.get(i);
            if (faceOps == null) {
                throw new IllegalArgumentException("faces[" + i + "] must not be null");
            }
            if (faceOps.face() != order[i]) {
                throw new IllegalArgumentException(
                        "faces must be in strip order UP,DOWN,NORTH,SOUTH,EAST,WEST; faces[" + i + "]=" + faceOps.face());
            }
            if (faceOps.ops().size() > CustomBlockContract.MAX_TEXTURE_OPS_PER_FACE) {
                throw new IllegalArgumentException(
                        "face " + faceOps.face() + " exceeds " + CustomBlockContract.MAX_TEXTURE_OPS_PER_FACE + " ops");
            }
            List<BlockFace6> deps = new ArrayList<>();
            for (TextureOp op : faceOps.ops()) {
                validateOp(faceOps.face(), op);
                if (op.kind() == TextureOpKind.COPY_FACE) {
                    deps.add(op.sourceFace());
                }
            }
            copyGraph.put(faceOps.face(), deps);
        }
        detectCopyCycle(copyGraph);
    }

    private void validateOp(BlockFace6 ownFace, TextureOp op) {
        if (op == null) {
            throw new IllegalArgumentException("op must not be null on face " + ownFace);
        }
        int edge = resolution.edge();
        switch (op.kind()) {
            case FILL -> {
                requireNoExtras(op, false, true, false, false, false, false, false);
                requireColor(op.colorRgb(), "FILL colorRgb");
            }
            case RECT -> {
                requireNoExtras(op, true, true, false, false, false, false, false);
                requireRect(op, edge);
                requireColor(op.colorRgb(), "RECT colorRgb");
            }
            case LINE -> {
                requireNoExtras(op, true, true, false, false, false, true, false);
                requireLineEndpoints(op, edge);
                requireColor(op.colorRgb(), "LINE colorRgb");
                int t = op.thickness() == null ? 1 : op.thickness();
                if (t < 1 || t > edge) {
                    throw new IllegalArgumentException("LINE thickness must be in 1.." + edge + ": " + t);
                }
            }
            case CHECKER -> {
                requireNoExtras(op, true, true, true, false, true, false, false);
                requireRect(op, edge);
                requireColor(op.colorRgb(), "CHECKER colorRgb");
                requireColor(op.color2Rgb(), "CHECKER color2Rgb");
                if (op.cellSize() == null || op.cellSize() < 1 || op.cellSize() > edge) {
                    throw new IllegalArgumentException("CHECKER cellSize must be in 1.." + edge);
                }
            }
            case NOISE -> {
                requireNoExtras(op, true, true, false, true, false, false, false);
                requireRect(op, edge);
                requireColor(op.colorRgb(), "NOISE colorRgb");
                if (op.seed() == null) {
                    throw new IllegalArgumentException("NOISE requires a deterministic seed");
                }
            }
            case BORDER -> {
                requireNoExtras(op, true, true, false, false, false, true, false);
                requireRect(op, edge);
                requireColor(op.colorRgb(), "BORDER colorRgb");
                if (op.thickness() == null || op.thickness() < 1 || op.thickness() > edge) {
                    throw new IllegalArgumentException("BORDER thickness must be in 1.." + edge);
                }
            }
            case GRADIENT -> {
                requireNoExtras(op, true, true, true, false, false, false, false);
                requireRect(op, edge);
                requireColor(op.colorRgb(), "GRADIENT colorRgb");
                requireColor(op.color2Rgb(), "GRADIENT color2Rgb");
            }
            case PIXEL -> {
                requireNoExtras(op, true, true, false, false, false, false, false);
                requireRect(op, edge);
                if (!op.x0().equals(op.x1()) || !op.y0().equals(op.y1())) {
                    throw new IllegalArgumentException("PIXEL must be a single point");
                }
                requireColor(op.colorRgb(), "PIXEL colorRgb");
            }
            case COPY_FACE -> {
                requireNoExtras(op, false, false, false, false, false, false, true);
                if (op.sourceFace() == null) {
                    throw new IllegalArgumentException("COPY_FACE requires sourceFace");
                }
                if (op.sourceFace() == ownFace) {
                    throw new IllegalArgumentException("COPY_FACE self-reference on face " + ownFace);
                }
            }
        }
    }

    /**
     * Fail-closed stray-field check: every field a kind does not use must be null, and the
     * flip/rotate booleans must be false unless the kind is COPY_FACE.
     */
    private static void requireNoExtras(
            TextureOp op,
            boolean coordsAllowed,
            boolean colorAllowed,
            boolean color2Allowed,
            boolean seedAllowed,
            boolean cellSizeAllowed,
            boolean thicknessAllowed,
            boolean sourceFaceAllowed) {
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
        if (!sourceFaceAllowed && op.sourceFace() != null) {
            throw stray(op, "sourceFace");
        }
        if (!sourceFaceAllowed && (op.flipX() || op.flipY() || op.rotate90())) {
            throw stray(op, "flipX/flipY/rotate90");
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

    /** Topological cycle detection over the COPY_FACE dependency graph. */
    private static void detectCopyCycle(Map<BlockFace6, List<BlockFace6>> graph) {
        Set<BlockFace6> visited = new HashSet<>();
        Set<BlockFace6> inStack = new HashSet<>();
        for (BlockFace6 face : graph.keySet()) {
            visit(face, graph, visited, inStack);
        }
    }

    private static void visit(
            BlockFace6 node,
            Map<BlockFace6, List<BlockFace6>> graph,
            Set<BlockFace6> visited,
            Set<BlockFace6> inStack) {
        if (visited.contains(node)) {
            return;
        }
        if (inStack.contains(node)) {
            throw new IllegalArgumentException("COPY_FACE dependency cycle detected at " + node);
        }
        inStack.add(node);
        for (BlockFace6 dep : graph.getOrDefault(node, List.of())) {
            if (dep == node) {
                throw new IllegalArgumentException("COPY_FACE self-reference on face " + node);
            }
            visit(dep, graph, visited, inStack);
        }
        inStack.remove(node);
        visited.add(node);
    }
}
