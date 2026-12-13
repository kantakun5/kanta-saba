package dev.fugu.map.core.mesh;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * セクション単位 Greedy Meshing と非立方体テンプレート生成の純数学エンジン。
 *
 * <ul>
 *   <li>不透過フル立方体: 6 方向の露出面を、同一
 *       (textureLayerId, biomeColorRgb, ao0..3) のみで極大矩形に Greedy 結合する。
 *       UV は繰り返し前提で (0..w, 0..h) を {@link Quad#uvMaxU()} 等で与える。</li>
 *   <li>頂点 AO は露出面の隣接セルから古典的手法で 0..3 を算出する。ao0..3 は
 *       (u,v), (u+w,v), (u+w,v+h), (u,v+h) の順。</li>
 *   <li>PRIMITIVE_SHAPE はボックス/階段プリズムテンプレート、CROSS_QUAD は
 *       対角 2 枚、TRANSLUCENT は同種隣接面カリング付きで別リストへ出す。</li>
 *   <li>ネザー天井カリング: 各 (x,z) 列で上部から連続する不透過層をスキップ。
 *       maxYSlice はその値以上のローカル Y をカットする。</li>
 *   <li>B-233 カスタムブロック: 下記 strip メソッドが facing 回転マッピングを与える。</li>
 * </ul>
 */
public final class GreedySectionMesher {

    public GreedySectionMesher() {
    }

    /** メッシュオプション。 */
    public record Options(boolean netherCeilingCut, int maxYSlice) {
        public static final Options DEFAULT = new Options(false, 16);

        public Options {
            if (maxYSlice < 0 || maxYSlice > 16) {
                throw new IllegalArgumentException("maxYSlice out of range 0..16: " + maxYSlice);
            }
        }

        public static Options netherCeiling() {
            return new Options(true, 16);
        }

        public static Options withMaxYSlice(int maxYSlice) {
            return new Options(false, maxYSlice);
        }

        public static Options of(boolean netherCeilingCut, int maxYSlice) {
            return new Options(netherCeilingCut, maxYSlice);
        }
    }

    /** 軸平行矩形クワッド（不透過 Greedy 結合結果／半透明 1 セル面）。 */
    public record Quad(
            MeshBlockFacing direction,
            int plane,
            int u,
            int v,
            int width,
            int height,
            int textureLayerId,
            int biomeColorRgb,
            int ao0,
            int ao1,
            int ao2,
            int ao3) {

        public Quad {
            if (direction == null) {
                throw new IllegalArgumentException("direction must not be null");
            }
            if (plane < 0 || plane > 16) {
                throw new IllegalArgumentException("plane out of range 0..16: " + plane);
            }
            if (u < 0 || u > 15 || v < 0 || v > 15) {
                throw new IllegalArgumentException("u/v out of range 0..15");
            }
            if (width < 1 || height < 1 || u + width > 16 || v + height > 16) {
                throw new IllegalArgumentException("width/height must fit in 16x16 slice");
            }
            if (textureLayerId < 0) {
                throw new IllegalArgumentException("textureLayerId must be >= 0: " + textureLayerId);
            }
            if (biomeColorRgb < 0 || biomeColorRgb > 0xFFFFFF) {
                throw new IllegalArgumentException("biomeColorRgb out of range: " + biomeColorRgb);
            }
            requireAo(ao0);
            requireAo(ao1);
            requireAo(ao2);
            requireAo(ao3);
        }

        private static void requireAo(int ao) {
            if (ao < 0 || ao > 3) {
                throw new IllegalArgumentException("ao out of range 0..3: " + ao);
            }
        }

        /** 繰り返し UV の最小値（常に 0）。 */
        public int uvMinU() {
            return 0;
        }

        public int uvMinV() {
            return 0;
        }

        /** 繰り返し UV の最大値（0..w）。 */
        public int uvMaxU() {
            return width;
        }

        /** 繰り返し UV の最大値（0..h）。 */
        public int uvMaxV() {
            return height;
        }

        public int area() {
            return width * height;
        }

        public int ao(int corner) {
            return switch (corner) {
                case 0 -> ao0;
                case 1 -> ao1;
                case 2 -> ao2;
                case 3 -> ao3;
                default -> throw new IllegalArgumentException("corner must be 0..3: " + corner);
            };
        }

        /** 4 頂点（ao0..3 順）のセクションローカル座標 xyz×4 = 12 要素。 */
        public float[] vertices() {
            float[] out = new float[12];
            int[] us = {u, u + width, u + width, u};
            int[] vs = {v, v, v + height, v + height};
            int axis = axisOf(direction);
            for (int i = 0; i < 4; i++) {
                int x;
                int y;
                int z;
                if (axis == 0) {
                    x = plane;
                    y = vs[i];
                    z = us[i];
                } else if (axis == 1) {
                    x = us[i];
                    y = plane;
                    z = vs[i];
                } else {
                    x = us[i];
                    y = vs[i];
                    z = plane;
                }
                out[i * 3] = x;
                out[i * 3 + 1] = y;
                out[i * 3 + 2] = z;
            }
            return out;
        }
    }

    /** プリミティブ／交差クワッド用テンプレートクワッド（頂点 12 floats）。 */
    public static final class TemplateQuad {
        private final PrimitiveShape shape;
        private final BlockRenderCategory category;
        private final float[] vertices;
        private final int textureLayerId;
        private final int biomeColorRgb;
        private final int ao0;
        private final int ao1;
        private final int ao2;
        private final int ao3;

        public TemplateQuad(PrimitiveShape shape, BlockRenderCategory category, float[] vertices,
                            int textureLayerId, int biomeColorRgb, int ao0, int ao1, int ao2, int ao3) {
            if (shape == null) {
                throw new IllegalArgumentException("shape must not be null");
            }
            if (category == null) {
                throw new IllegalArgumentException("category must not be null");
            }
            if (vertices == null || vertices.length != 12) {
                throw new IllegalArgumentException("vertices length must be 12");
            }
            for (float f : vertices) {
                if (!Float.isFinite(f)) {
                    throw new IllegalArgumentException("vertices must be finite");
                }
            }
            if (textureLayerId < 0) {
                throw new IllegalArgumentException("textureLayerId must be >= 0: " + textureLayerId);
            }
            if (biomeColorRgb < 0 || biomeColorRgb > 0xFFFFFF) {
                throw new IllegalArgumentException("biomeColorRgb out of range: " + biomeColorRgb);
            }
            requireAo(ao0);
            requireAo(ao1);
            requireAo(ao2);
            requireAo(ao3);
            this.shape = shape;
            this.category = category;
            this.vertices = vertices.clone();
            this.textureLayerId = textureLayerId;
            this.biomeColorRgb = biomeColorRgb;
            this.ao0 = ao0;
            this.ao1 = ao1;
            this.ao2 = ao2;
            this.ao3 = ao3;
        }

        private static void requireAo(int ao) {
            if (ao < 0 || ao > 3) {
                throw new IllegalArgumentException("ao out of range 0..3: " + ao);
            }
        }

        public PrimitiveShape shape() {
            return shape;
        }

        public BlockRenderCategory category() {
            return category;
        }

        public float[] vertices() {
            return vertices.clone();
        }

        public float vertex(int componentIndex) {
            if (componentIndex < 0 || componentIndex >= 12) {
                throw new IllegalArgumentException("componentIndex out of range 0..11: " + componentIndex);
            }
            return vertices[componentIndex];
        }

        public int textureLayerId() {
            return textureLayerId;
        }

        public int biomeColorRgb() {
            return biomeColorRgb;
        }

        public int ao0() {
            return ao0;
        }

        public int ao1() {
            return ao1;
        }

        public int ao2() {
            return ao2;
        }

        public int ao3() {
            return ao3;
        }

        public int ao(int corner) {
            return switch (corner) {
                case 0 -> ao0;
                case 1 -> ao1;
                case 2 -> ao2;
                case 3 -> ao3;
                default -> throw new IllegalArgumentException("corner must be 0..3: " + corner);
            };
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof TemplateQuad that)) {
                return false;
            }
            return shape == that.shape
                    && category == that.category
                    && textureLayerId == that.textureLayerId
                    && biomeColorRgb == that.biomeColorRgb
                    && ao0 == that.ao0 && ao1 == that.ao1 && ao2 == that.ao2 && ao3 == that.ao3
                    && Arrays.equals(vertices, that.vertices);
        }

        @Override
        public int hashCode() {
            int h = Objects.hash(shape, category, textureLayerId, biomeColorRgb, ao0, ao1, ao2, ao3);
            return 31 * h + Arrays.hashCode(vertices);
        }

        @Override
        public String toString() {
            return "TemplateQuad[shape=" + shape + ", category=" + category
                    + ", textureLayerId=" + textureLayerId + ", biomeColorRgb=" + biomeColorRgb
                    + ", vertices=" + Arrays.toString(vertices) + "]";
        }
    }

    /** メッシュ結果。 */
    public record Result(
            List<Quad> opaqueQuads,
            List<Quad> translucentQuads,
            List<TemplateQuad> primitiveQuads,
            List<TemplateQuad> crossQuads,
            List<CustomBlockOverlayInput> customBlockOverlays) {

        public Result {
            opaqueQuads = copyList(opaqueQuads, "opaqueQuads");
            translucentQuads = copyList(translucentQuads, "translucentQuads");
            primitiveQuads = copyList(primitiveQuads, "primitiveQuads");
            crossQuads = copyList(crossQuads, "crossQuads");
            customBlockOverlays = copyList(customBlockOverlays, "customBlockOverlays");
        }

        /** FM3D 必須 3 群だけを指定する便利コンストラクタ（テンプレート群は空）。 */
        public Result(List<Quad> opaqueQuads, List<Quad> translucentQuads,
                      List<CustomBlockOverlayInput> customBlockOverlays) {
            this(opaqueQuads, translucentQuads, List.of(), List.of(), customBlockOverlays);
        }

        private static <T> List<T> copyList(List<T> src, String name) {
            if (src == null) {
                throw new IllegalArgumentException(name + " must not be null");
            }
            for (T e : src) {
                if (e == null) {
                    throw new IllegalArgumentException(name + " must not contain null");
                }
            }
            return List.copyOf(src);
        }
    }

    // ------------------------------------------------------------------ mesh

    public Result mesh(ChunkSectionInput input) {
        return mesh(input, Options.DEFAULT);
    }

    public Result mesh(ChunkSectionInput input, Options options) {
        if (input == null) {
            throw new IllegalArgumentException("input must not be null");
        }
        if (options == null) {
            throw new IllegalArgumentException("options must not be null");
        }
        boolean[] skipped = computeSkipped(input, options);
        List<Quad> opaque = greedyOpaque(input, options, skipped);
        List<Quad> translucent = translucentQuads(input, options, skipped);
        List<TemplateQuad> primitive = new ArrayList<>();
        List<TemplateQuad> cross = new ArrayList<>();
        emitTemplates(input, skipped, primitive, cross);
        List<CustomBlockOverlayInput> overlays = new ArrayList<>();
        for (CustomBlockOverlayInput overlay : input.customBlockOverlays()) {
            if (overlay.y() >= options.maxYSlice()) {
                continue;
            }
            if (skipped[ChunkSectionInput.indexOf(overlay.x(), overlay.y(), overlay.z())]) {
                continue;
            }
            overlays.add(overlay);
        }
        return new Result(opaque, translucent, primitive, cross, overlays);
    }

    public static Result meshSection(ChunkSectionInput input, Options options) {
        return new GreedySectionMesher().mesh(input, options);
    }

    private static boolean[] computeSkipped(ChunkSectionInput input, Options options) {
        boolean[] skipped = new boolean[ChunkSectionInput.CELLS];
        if (options.maxYSlice() < 16) {
            for (int y = options.maxYSlice(); y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        skipped[ChunkSectionInput.indexOf(x, y, z)] = true;
                    }
                }
            }
        }
        if (options.netherCeilingCut()) {
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    for (int y = 15; y >= 0; y--) {
                        if (input.categoryAt(x, y, z) == BlockRenderCategory.FULL_OPAQUE) {
                            skipped[ChunkSectionInput.indexOf(x, y, z)] = true;
                        } else {
                            break;
                        }
                    }
                }
            }
        }
        return skipped;
    }

    private record FaceCell(int textureLayerId, int biomeColorRgb, int ao0, int ao1, int ao2, int ao3) {
    }

    private static List<Quad> greedyOpaque(ChunkSectionInput input, Options options, boolean[] skipped) {
        List<Quad> out = new ArrayList<>();
        for (MeshBlockFacing direction : MeshBlockFacing.values()) {
            int axis = axisOf(direction);
            int uAxis = uAxisOf(direction);
            int vAxis = vAxisOf(direction);
            boolean positive = isPositive(direction);
            for (int layer = 0; layer < 16; layer++) {
                int plane = layer + (positive ? 1 : 0);
                FaceCell[][] grid = new FaceCell[16][16];
                boolean[][] present = new boolean[16][16];
                for (int v = 0; v < 16; v++) {
                    for (int u = 0; u < 16; u++) {
                        int[] cell = new int[3];
                        cell[axis] = layer;
                        cell[uAxis] = u;
                        cell[vAxis] = v;
                        int idx = ChunkSectionInput.indexOf(cell[0], cell[1], cell[2]);
                        if (skipped[idx]) {
                            continue;
                        }
                        if (input.categoryAt(cell[0], cell[1], cell[2]) != BlockRenderCategory.FULL_OPAQUE) {
                            continue;
                        }
                        if (isOccludedForOpaque(input, options, skipped, cell, direction)) {
                            continue;
                        }
                        int[] ao = computeAo(input, skipped, cell, direction);
                        grid[v][u] = new FaceCell(
                                input.textureLayerIdAt(cell[0], cell[1], cell[2]),
                                input.biomeColorRgbAt(cell[0], cell[1], cell[2]),
                                ao[0], ao[1], ao[2], ao[3]);
                        present[v][u] = true;
                    }
                }
                boolean[][] consumed = new boolean[16][16];
                for (int v = 0; v < 16; v++) {
                    for (int u = 0; u < 16; u++) {
                        if (!present[v][u] || consumed[v][u]) {
                            continue;
                        }
                        FaceCell key = grid[v][u];
                        int width = 1;
                        while (u + width < 16 && present[v][u + width] && !consumed[v][u + width]
                                && key.equals(grid[v][u + width])) {
                            width++;
                        }
                        int height = 1;
                        boolean grow = true;
                        while (grow && v + height < 16) {
                            for (int uu = u; uu < u + width; uu++) {
                                if (!present[v + height][uu] || consumed[v + height][uu]
                                        || !key.equals(grid[v + height][uu])) {
                                    grow = false;
                                    break;
                                }
                            }
                            if (grow) {
                                height++;
                            }
                        }
                        out.add(new Quad(direction, plane, u, v, width, height,
                                key.textureLayerId(), key.biomeColorRgb(),
                                key.ao0(), key.ao1(), key.ao2(), key.ao3()));
                        for (int vv = v; vv < v + height; vv++) {
                            for (int uu = u; uu < u + width; uu++) {
                                consumed[vv][uu] = true;
                            }
                        }
                    }
                }
            }
        }
        return out;
    }

    private static List<Quad> translucentQuads(ChunkSectionInput input, Options options, boolean[] skipped) {
        List<Quad> out = new ArrayList<>();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int idx = ChunkSectionInput.indexOf(x, y, z);
                    if (skipped[idx]) {
                        continue;
                    }
                    if (input.categoryAt(x, y, z) != BlockRenderCategory.TRANSLUCENT) {
                        continue;
                    }
                    int[] cell = {x, y, z};
                    for (MeshBlockFacing direction : MeshBlockFacing.values()) {
                        if (isOccludedForTranslucent(input, options, skipped, cell, direction)) {
                            continue;
                        }
                        int axis = axisOf(direction);
                        int plane = cell[axis] + (isPositive(direction) ? 1 : 0);
                        int u = cell[uAxisOf(direction)];
                        int v = cell[vAxisOf(direction)];
                        int[] ao = computeAo(input, skipped, cell, direction);
                        out.add(new Quad(direction, plane, u, v, 1, 1,
                                input.textureLayerIdAt(x, y, z), input.biomeColorRgbAt(x, y, z),
                                ao[0], ao[1], ao[2], ao[3]));
                    }
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------- templates

    private static void emitTemplates(ChunkSectionInput input, boolean[] skipped,
                                      List<TemplateQuad> primitive, List<TemplateQuad> cross) {
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int idx = ChunkSectionInput.indexOf(x, y, z);
                    if (skipped[idx]) {
                        continue;
                    }
                    BlockRenderCategory category = input.categoryAt(x, y, z);
                    int tex = input.textureLayerIdAt(x, y, z);
                    int biome = input.biomeColorRgbAt(x, y, z);
                    if (category == BlockRenderCategory.PRIMITIVE_SHAPE) {
                        PrimitiveShape shape = input.shapeAt(x, y, z);
                        switch (shape) {
                            case SLAB_BOTTOM -> addBox(primitive, shape, category, tex, biome,
                                    x, y, z, 0, 0, 0, 1, 0.5, 1);
                            case SLAB_TOP -> addBox(primitive, shape, category, tex, biome,
                                    x, y, z, 0, 0.5, 0, 1, 1, 1);
                            case STAIR -> addStair(primitive, category, tex, biome, x, y, z);
                            case FENCE -> {
                                addBox(primitive, shape, category, tex, biome,
                                        x, y, z, 6.0 / 16, 0, 6.0 / 16, 10.0 / 16, 1, 10.0 / 16);
                                addBox(primitive, shape, category, tex, biome,
                                        x, y, z, 0, 10.0 / 16, 7.0 / 16, 1, 14.0 / 16, 9.0 / 16);
                                addBox(primitive, shape, category, tex, biome,
                                        x, y, z, 7.0 / 16, 10.0 / 16, 0, 9.0 / 16, 14.0 / 16, 1);
                            }
                            case GLASS_PANE -> addBox(primitive, shape, category, tex, biome,
                                    x, y, z, 0, 0, 7.0 / 16, 1, 1, 9.0 / 16);
                            case NONE -> addBox(primitive, shape, category, tex, biome,
                                    x, y, z, 0, 0, 0, 1, 1, 1);
                        }
                    } else if (category == BlockRenderCategory.CROSS_QUAD) {
                        addQuad(cross, PrimitiveShape.NONE, category, tex, biome, x, y, z,
                                0, 0, 0, 1, 0, 1, 1, 1, 1, 0, 1, 0);
                        addQuad(cross, PrimitiveShape.NONE, category, tex, biome, x, y, z,
                                1, 0, 0, 0, 0, 1, 0, 1, 1, 1, 1, 0);
                    }
                }
            }
        }
    }

    private static void addBox(List<TemplateQuad> out, PrimitiveShape shape, BlockRenderCategory category,
                               int tex, int biome, int ox, int oy, int oz,
                               double x0, double y0, double z0, double x1, double y1, double z1) {
        // 全 6 面を外向き CCW（右手系で外向き法線）に統一する。
        addQuad(out, shape, category, tex, biome, ox, oy, oz, x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0);
        addQuad(out, shape, category, tex, biome, ox, oy, oz, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1);
        addQuad(out, shape, category, tex, biome, ox, oy, oz, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1);
        addQuad(out, shape, category, tex, biome, ox, oy, oz, x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0);
        addQuad(out, shape, category, tex, biome, ox, oy, oz, x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1);
        addQuad(out, shape, category, tex, biome, ox, oy, oz, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0);
    }

    private static void addStair(List<TemplateQuad> out, BlockRenderCategory category,
                                 int tex, int biome, int ox, int oy, int oz) {
        PrimitiveShape shape = PrimitiveShape.STAIR;
        // x=0 / x=1 side profiles (split into 2 rectangles each).
        addQuad(out, shape, category, tex, biome, ox, oy, oz, 0, 0, 0, 0, 0, 1, 0, 0.5, 1, 0, 0.5, 0);
        addQuad(out, shape, category, tex, biome, ox, oy, oz, 0, 0.5, 0, 0, 0.5, 0.5, 0, 1, 0.5, 0, 1, 0);
        addQuad(out, shape, category, tex, biome, ox, oy, oz, 1, 0, 1, 1, 0, 0, 1, 0.5, 0, 1, 0.5, 1);
        addQuad(out, shape, category, tex, biome, ox, oy, oz, 1, 0.5, 0.5, 1, 0.5, 0, 1, 1, 0, 1, 1, 0.5);
        // Perimeter.
        addQuad(out, shape, category, tex, biome, ox, oy, oz, 0, 0, 0, 1, 0, 0, 1, 0, 1, 0, 0, 1);
        addQuad(out, shape, category, tex, biome, ox, oy, oz, 0, 0, 1, 1, 0, 1, 1, 0.5, 1, 0, 0.5, 1);
        addQuad(out, shape, category, tex, biome, ox, oy, oz, 0, 0.5, 1, 1, 0.5, 1, 1, 0.5, 0.5, 0, 0.5, 0.5);
        addQuad(out, shape, category, tex, biome, ox, oy, oz, 0, 0.5, 0.5, 1, 0.5, 0.5, 1, 1, 0.5, 0, 1, 0.5);
        addQuad(out, shape, category, tex, biome, ox, oy, oz, 0, 1, 0.5, 1, 1, 0.5, 1, 1, 0, 0, 1, 0);
        addQuad(out, shape, category, tex, biome, ox, oy, oz, 0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0, 0);
    }

    private static void addQuad(List<TemplateQuad> out, PrimitiveShape shape, BlockRenderCategory category,
                                int tex, int biome, int ox, int oy, int oz, double... local) {
        if (local.length != 12) {
            throw new IllegalArgumentException("local vertices must be 12 values");
        }
        float[] verts = new float[12];
        for (int i = 0; i < 12; i += 3) {
            verts[i] = (float) (ox + local[i]);
            verts[i + 1] = (float) (oy + local[i + 1]);
            verts[i + 2] = (float) (oz + local[i + 2]);
        }
        out.add(new TemplateQuad(shape, category, verts, tex, biome, 3, 3, 3, 3));
    }

    // ------------------------------------------------------------------- AO

    private static int[] computeAo(ChunkSectionInput input, boolean[] skipped,
                                   int[] cell, MeshBlockFacing direction) {
        int[] neighbor = {cell[0] + direction.dx(), cell[1] + direction.dy(), cell[2] + direction.dz()};
        int uAxis = uAxisOf(direction);
        int vAxis = vAxisOf(direction);
        int[] cornersU = {-1, 1, 1, -1};
        int[] cornersV = {-1, -1, 1, 1};
        int[] ao = new int[4];
        for (int c = 0; c < 4; c++) {
            int[] sideU = neighbor.clone();
            sideU[uAxis] += cornersU[c];
            int[] sideV = neighbor.clone();
            sideV[vAxis] += cornersV[c];
            int[] corner = neighbor.clone();
            corner[uAxis] += cornersU[c];
            corner[vAxis] += cornersV[c];
            boolean s1 = isOpaqueForAo(input, skipped, sideU);
            boolean s2 = isOpaqueForAo(input, skipped, sideV);
            boolean cc = isOpaqueForAo(input, skipped, corner);
            int v = (s1 && s2) ? 0 : 3 - ((s1 ? 1 : 0) + (s2 ? 1 : 0) + (cc ? 1 : 0));
            ao[c] = Math.max(0, Math.min(3, v));
        }
        return ao;
    }

    /**
     * AO 遮蔽判定。セクション内は不透過かつ非 skipped のみ遮蔽する。
     * 単一軸のみ外（-1/16）に出た場合はその軸方向の隣接面
     * {@code neighborOpaque} を参照して境界シームを解消し、
     * 2 軸以上外は OOB参照なしで非遮蔽とする。
     */
    private static boolean isOpaqueForAo(ChunkSectionInput input, boolean[] skipped, int[] pos) {
        if (isInside(pos)) {
            if (skipped != null && skipped[ChunkSectionInput.indexOf(pos[0], pos[1], pos[2])]) {
                return false;
            }
            return input.categoryAt(pos[0], pos[1], pos[2]) == BlockRenderCategory.FULL_OPAQUE;
        }
        int outAxis = -1;
        int outCount = 0;
        for (int axis = 0; axis < 3; axis++) {
            if (pos[axis] < 0 || pos[axis] > 15) {
                outAxis = axis;
                outCount++;
            }
        }
        if (outCount != 1) {
            return false;
        }
        MeshBlockFacing face = switch (outAxis) {
            case 0 -> pos[0] < 0 ? MeshBlockFacing.WEST : MeshBlockFacing.EAST;
            case 1 -> pos[1] < 0 ? MeshBlockFacing.DOWN : MeshBlockFacing.UP;
            default -> pos[2] < 0 ? MeshBlockFacing.NORTH : MeshBlockFacing.SOUTH;
        };
        int u = pos[uAxisOf(face)];
        int v = pos[vAxisOf(face)];
        if (u < 0 || u > 15 || v < 0 || v > 15) {
            return false;
        }
        return input.isNeighborOpaque(face, u, v);
    }

    private static boolean isOccludedForOpaque(ChunkSectionInput input, Options options, boolean[] skipped,
                                               int[] cell, MeshBlockFacing direction) {
        int[] n = {cell[0] + direction.dx(), cell[1] + direction.dy(), cell[2] + direction.dz()};
        if (isInside(n)) {
            if (skipped != null && skipped[ChunkSectionInput.indexOf(n[0], n[1], n[2])]) {
                return false;
            }
            if (n[1] >= options.maxYSlice()) {
                return false;
            }
            return input.categoryAt(n[0], n[1], n[2]) == BlockRenderCategory.FULL_OPAQUE;
        }
        return input.isNeighborOpaque(direction, cell[uAxisOf(direction)], cell[vAxisOf(direction)]);
    }

    private static boolean isOccludedForTranslucent(ChunkSectionInput input, Options options, boolean[] skipped,
                                                    int[] cell, MeshBlockFacing direction) {
        int[] n = {cell[0] + direction.dx(), cell[1] + direction.dy(), cell[2] + direction.dz()};
        if (isInside(n)) {
            if (skipped != null && skipped[ChunkSectionInput.indexOf(n[0], n[1], n[2])]) {
                return false;
            }
            if (n[1] >= options.maxYSlice()) {
                return false;
            }
            BlockRenderCategory nc = input.categoryAt(n[0], n[1], n[2]);
            if (nc == BlockRenderCategory.FULL_OPAQUE) {
                return true;
            }
            // 同種でも textureLayerId が異なる半透明同士の境界面は残す。
            return nc == BlockRenderCategory.TRANSLUCENT
                    && input.textureLayerIdAt(n[0], n[1], n[2])
                            == input.textureLayerIdAt(cell[0], cell[1], cell[2]);
        }
        return input.isNeighborOpaque(direction, cell[uAxisOf(direction)], cell[vAxisOf(direction)]);
    }

    private static boolean isInside(int[] p) {
        return p[0] >= 0 && p[0] <= 15 && p[1] >= 0 && p[1] <= 15 && p[2] >= 0 && p[2] <= 15;
    }

    // ------------------------------------------------------------- axis utils

    public static int axisOf(MeshBlockFacing direction) {
        Objects.requireNonNull(direction, "direction");
        return switch (direction) {
            case EAST, WEST -> 0;
            case UP, DOWN -> 1;
            case NORTH, SOUTH -> 2;
        };
    }

    public static boolean isPositive(MeshBlockFacing direction) {
        Objects.requireNonNull(direction, "direction");
        return direction == MeshBlockFacing.EAST || direction == MeshBlockFacing.UP
                || direction == MeshBlockFacing.SOUTH;
    }

    static int uAxisOf(MeshBlockFacing direction) {
        return switch (direction) {
            case EAST, WEST -> 2;
            case UP, DOWN -> 0;
            case NORTH, SOUTH -> 0;
        };
    }

    static int vAxisOf(MeshBlockFacing direction) {
        return switch (direction) {
            case EAST, WEST -> 1;
            case UP, DOWN -> 2;
            case NORTH, SOUTH -> 1;
        };
    }

    // ------------------------------------------------------- B-233 strip map

    /** 正規ストリップ索引 UP=0, DOWN=1, NORTH=2, SOUTH=3, WEST=4, EAST=5。 */
    public static int canonicalStripIndex(MeshBlockFacing direction) {
        Objects.requireNonNull(direction, "direction");
        return direction.canonicalStripIndex();
    }

    /** facing 自身が指す面の正規ストリップ索引。 */
    public static int stripIndexForFacing(MeshBlockFacing facing) {
        Objects.requireNonNull(facing, "facing");
        return facing.canonicalStripIndex();
    }

    /**
     * facing 回転後の、ワールド方向 {@code worldDirection} の面に対応するストリップ索引。
     *
     * <p>正規正面は SOUTH 面（+Z, ストリップ 3）に統一する。水平 facing は
     * その正面を facing へ向けるヨー回転、UP は正面を +Y へ向ける X 軸 -90° 回転、
     * DOWN は正面を -Y へ向ける X 軸 +90° 回転とする。6 通りすべて det=+1 の
     * 相異なる SO(3) 回転となり、{@link #frontStripIndex} は全方向で 3 を返す。</p>
     */
    public static int stripIndexForWorldDirection(MeshBlockFacing facing, MeshBlockFacing worldDirection) {
        Objects.requireNonNull(facing, "facing");
        Objects.requireNonNull(worldDirection, "worldDirection");
        if (facing == MeshBlockFacing.UP) {
            // Rx(-90): 正規 SOUTH(+Z)->UP, UP(+Y)->NORTH, X 軸不変。
            return switch (worldDirection) {
                case UP -> MeshBlockFacing.SOUTH.canonicalStripIndex();
                case DOWN -> MeshBlockFacing.NORTH.canonicalStripIndex();
                case NORTH -> MeshBlockFacing.UP.canonicalStripIndex();
                case SOUTH -> MeshBlockFacing.DOWN.canonicalStripIndex();
                case EAST -> MeshBlockFacing.EAST.canonicalStripIndex();
                case WEST -> MeshBlockFacing.WEST.canonicalStripIndex();
            };
        }
        if (facing == MeshBlockFacing.DOWN) {
            // Rx(+90): 正規 SOUTH(+Z)->DOWN, UP(+Y)->SOUTH, X 軸不変。
            return switch (worldDirection) {
                case UP -> MeshBlockFacing.NORTH.canonicalStripIndex();
                case DOWN -> MeshBlockFacing.SOUTH.canonicalStripIndex();
                case NORTH -> MeshBlockFacing.DOWN.canonicalStripIndex();
                case SOUTH -> MeshBlockFacing.UP.canonicalStripIndex();
                case EAST -> MeshBlockFacing.EAST.canonicalStripIndex();
                case WEST -> MeshBlockFacing.WEST.canonicalStripIndex();
            };
        }
        return switch (facing) {
            case SOUTH -> worldDirection.canonicalStripIndex();
            case NORTH -> switch (worldDirection) {
                case UP, DOWN -> worldDirection.canonicalStripIndex();
                case NORTH -> MeshBlockFacing.SOUTH.canonicalStripIndex();
                case SOUTH -> MeshBlockFacing.NORTH.canonicalStripIndex();
                case EAST -> MeshBlockFacing.WEST.canonicalStripIndex();
                case WEST -> MeshBlockFacing.EAST.canonicalStripIndex();
            };
            case EAST -> switch (worldDirection) {
                case UP, DOWN -> worldDirection.canonicalStripIndex();
                case NORTH -> MeshBlockFacing.EAST.canonicalStripIndex();
                case SOUTH -> MeshBlockFacing.WEST.canonicalStripIndex();
                case EAST -> MeshBlockFacing.SOUTH.canonicalStripIndex();
                case WEST -> MeshBlockFacing.NORTH.canonicalStripIndex();
            };
            case WEST -> switch (worldDirection) {
                case UP, DOWN -> worldDirection.canonicalStripIndex();
                case NORTH -> MeshBlockFacing.WEST.canonicalStripIndex();
                case SOUTH -> MeshBlockFacing.EAST.canonicalStripIndex();
                case EAST -> MeshBlockFacing.NORTH.canonicalStripIndex();
                case WEST -> MeshBlockFacing.SOUTH.canonicalStripIndex();
            };
            case UP, DOWN -> worldDirection.canonicalStripIndex();
        };
    }

    /**
     * facing に対する 6 面ストリップ索引配列。添字はワールド方向の id
     * （NORTH=0, SOUTH=1, EAST=2, WEST=3, UP=4, DOWN=5）。
     */
    public static int[] stripIndicesForFacing(MeshBlockFacing facing) {
        Objects.requireNonNull(facing, "facing");
        int[] out = new int[6];
        for (MeshBlockFacing world : MeshBlockFacing.values()) {
            out[world.id()] = stripIndexForWorldDirection(facing, world);
        }
        return out;
    }

    /** facing 方向を向く面のストリップ索引（正規正面 SOUTH=3 に統一、全方向で 3）。 */
    public static int frontStripIndex(MeshBlockFacing facing) {
        return stripIndexForWorldDirection(facing, facing);
    }
}
