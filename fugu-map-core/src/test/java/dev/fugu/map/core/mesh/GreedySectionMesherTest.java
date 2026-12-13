package dev.fugu.map.core.mesh;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class GreedySectionMesherTest {

    private static final String SHA = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private final GreedySectionMesher mesher = new GreedySectionMesher();

    private static ChunkSectionInput.Builder filled(int tex, int biome) {
        ChunkSectionInput.Builder b = ChunkSectionInput.builder();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    b.set(x, y, z, BlockRenderCategory.FULL_OPAQUE, PrimitiveShape.NONE, tex, biome);
                }
            }
        }
        return b;
    }

    private static List<GreedySectionMesher.Quad> quadsIn(List<GreedySectionMesher.Quad> quads,
                                                          MeshBlockFacing dir) {
        return quads.stream().filter(q -> q.direction() == dir).toList();
    }

    @Test
    void singleBlockHasSixFaces() {
        ChunkSectionInput in = ChunkSectionInput.builder()
                .set(0, 0, 0, BlockRenderCategory.FULL_OPAQUE, PrimitiveShape.NONE, 3, 0xFFFFFF)
                .build();
        var r = mesher.mesh(in);
        assertEquals(6, r.opaqueQuads().size());
        var dirs = r.opaqueQuads().stream().map(GreedySectionMesher.Quad::direction).collect(Collectors.toSet());
        assertEquals(Set.of(MeshBlockFacing.values()), dirs);
        for (var q : r.opaqueQuads()) {
            assertEquals(1, q.width());
            assertEquals(1, q.height());
            assertEquals(0, q.uvMinU());
            assertEquals(1, q.uvMaxU());
            assertEquals(1, q.uvMaxV());
            assertEquals(3, q.textureLayerId());
            assertEquals(3, q.ao0());
            assertEquals(3, q.ao3());
        }
        assertTrue(r.translucentQuads().isEmpty());
        assertTrue(r.primitiveQuads().isEmpty());
        assertTrue(r.crossQuads().isEmpty());
    }

    @Test
    void fullyFilledSectionGreedyMergesToSixQuads() {
        var r = mesher.mesh(filled(9, 0xABCDEF).build());
        assertEquals(6, r.opaqueQuads().size());
        for (var q : r.opaqueQuads()) {
            assertEquals(16, q.width());
            assertEquals(16, q.height());
            assertEquals(256, q.area());
            assertEquals(16, q.uvMaxU());
            assertEquals(16, q.uvMaxV());
            assertEquals(0xABCDEF, q.biomeColorRgb());
        }
    }

    @Test
    void flatLayerTopFaceMergesAndBiomeSplits() {
        ChunkSectionInput.Builder b = ChunkSectionInput.builder();
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int biome = x < 8 ? 0xFFFFFF : 0x00FF00;
                b.set(x, 0, z, BlockRenderCategory.FULL_OPAQUE, PrimitiveShape.NONE, 1, biome);
            }
        }
        var r = mesher.mesh(b.build());
        var tops = quadsIn(r.opaqueQuads(), MeshBlockFacing.UP);
        assertEquals(2, tops.size());
        assertTrue(tops.stream().allMatch(q -> q.width() == 8 && q.height() == 16 && q.plane() == 1));
        assertEquals(Set.of(0xFFFFFF, 0x00FF00),
                tops.stream().map(GreedySectionMesher.Quad::biomeColorRgb).collect(Collectors.toSet()));
    }

    @Test
    void adjacentBlocksCullSharedFacesAndMergeDomino() {
        ChunkSectionInput in = ChunkSectionInput.builder()
                .set(0, 0, 0, BlockRenderCategory.FULL_OPAQUE)
                .set(1, 0, 0, BlockRenderCategory.FULL_OPAQUE)
                .build();
        var r = mesher.mesh(in);
        assertEquals(6, r.opaqueQuads().size());
        var top = quadsIn(r.opaqueQuads(), MeshBlockFacing.UP);
        assertEquals(1, top.size());
        assertEquals(2, top.get(0).width());
        assertEquals(1, top.get(0).height());
    }

    @Test
    void differentBiomePreventsGreedyMerge() {
        ChunkSectionInput in = ChunkSectionInput.builder()
                .set(0, 0, 0, BlockRenderCategory.FULL_OPAQUE, PrimitiveShape.NONE, 0, 0xFFFFFF)
                .set(1, 0, 0, BlockRenderCategory.FULL_OPAQUE, PrimitiveShape.NONE, 0, 0x000000)
                .build();
        var r = mesher.mesh(in);
        assertEquals(2, quadsIn(r.opaqueQuads(), MeshBlockFacing.UP).size());
        assertEquals(10, r.opaqueQuads().size());
    }

    @Test
    void neighborBoundaryCullsExposedFaces() {
        ChunkSectionInput in = ChunkSectionInput.builder()
                .set(15, 0, 0, BlockRenderCategory.FULL_OPAQUE)
                .setNeighborOpaque(MeshBlockFacing.EAST, 0, 0, true)
                .build();
        var r = mesher.mesh(in);
        assertEquals(5, r.opaqueQuads().size());
        assertTrue(quadsIn(r.opaqueQuads(), MeshBlockFacing.EAST).isEmpty());

        ChunkSectionInput in2 = ChunkSectionInput.builder()
                .set(0, 0, 0, BlockRenderCategory.FULL_OPAQUE)
                .setNeighborOpaque(MeshBlockFacing.WEST, 0, 0, true)
                .build();
        var r2 = mesher.mesh(in2);
        assertEquals(5, r2.opaqueQuads().size());
        assertTrue(quadsIn(r2.opaqueQuads(), MeshBlockFacing.WEST).isEmpty());
        // 隣接面以外は境界外 false のため露出する。
        assertEquals(1, quadsIn(r2.opaqueQuads(), MeshBlockFacing.NORTH).size());
    }

    @Test
    void vertexAoFromSideAndCornerOccluders() {
        // 主ブロック (5,5,5) の上 (+Y) 隣接セルの側方2つを塞ぐと ao0=0 になる。
        ChunkSectionInput in = ChunkSectionInput.builder()
                .set(5, 5, 5, BlockRenderCategory.FULL_OPAQUE)
                .set(4, 6, 5, BlockRenderCategory.FULL_OPAQUE)
                .set(5, 6, 4, BlockRenderCategory.FULL_OPAQUE)
                .build();
        var r = mesher.mesh(in);
        var top = r.opaqueQuads().stream()
                .filter(q -> q.direction() == MeshBlockFacing.UP && q.plane() == 6 && q.u() == 5 && q.v() == 5)
                .findFirst().orElseThrow();
        assertEquals(0, top.ao0());
        assertEquals(2, top.ao1());
        assertEquals(3, top.ao2());
        assertEquals(2, top.ao3());

        // 角だけなら ao0=2。
        ChunkSectionInput in2 = ChunkSectionInput.builder()
                .set(5, 5, 5, BlockRenderCategory.FULL_OPAQUE)
                .set(4, 6, 4, BlockRenderCategory.FULL_OPAQUE)
                .build();
        var top2 = mesher.mesh(in2).opaqueQuads().stream()
                .filter(q -> q.direction() == MeshBlockFacing.UP && q.plane() == 6 && q.u() == 5 && q.v() == 5)
                .findFirst().orElseThrow();
        assertEquals(2, top2.ao0());
        assertEquals(3, top2.ao1());
        assertEquals(3, top2.ao2());
        assertEquals(3, top2.ao3());
    }

    @Test
    void translucentSeparatePathAndSameKindCulling() {
        ChunkSectionInput single = ChunkSectionInput.builder()
                .set(3, 3, 3, BlockRenderCategory.TRANSLUCENT)
                .build();
        var r1 = mesher.mesh(single);
        assertEquals(6, r1.translucentQuads().size());
        assertTrue(r1.opaqueQuads().isEmpty());

        ChunkSectionInput pair = ChunkSectionInput.builder()
                .set(3, 3, 3, BlockRenderCategory.TRANSLUCENT)
                .set(4, 3, 3, BlockRenderCategory.TRANSLUCENT)
                .build();
        var r2 = mesher.mesh(pair);
        assertEquals(10, r2.translucentQuads().size());

        ChunkSectionInput againstOpaque = ChunkSectionInput.builder()
                .set(3, 3, 3, BlockRenderCategory.TRANSLUCENT)
                .set(4, 3, 3, BlockRenderCategory.FULL_OPAQUE)
                .build();
        var r3 = mesher.mesh(againstOpaque);
        assertEquals(5, r3.translucentQuads().size());
        assertTrue(quadsIn(r3.translucentQuads(), MeshBlockFacing.EAST).isEmpty());
    }

    @Test
    void primitiveShapeTemplates() {
        assertPrimitive(PrimitiveShape.SLAB_BOTTOM, 6);
        assertPrimitive(PrimitiveShape.SLAB_TOP, 6);
        assertPrimitive(PrimitiveShape.STAIR, 10);
        assertPrimitive(PrimitiveShape.FENCE, 18);
        assertPrimitive(PrimitiveShape.GLASS_PANE, 6);
        assertPrimitive(PrimitiveShape.NONE, 6);

        var slabBottom = meshShape(PrimitiveShape.SLAB_BOTTOM);
        assertEquals(3.0f, minVertex(slabBottom, 1), 1e-6);
        assertEquals(3.5f, maxVertex(slabBottom, 1), 1e-6);
        var slabTop = meshShape(PrimitiveShape.SLAB_TOP);
        assertEquals(3.5f, minVertex(slabTop, 1), 1e-6);
        assertEquals(4.0f, maxVertex(slabTop, 1), 1e-6);

        var pane = meshShape(PrimitiveShape.GLASS_PANE);
        assertEquals(4.4375f, minVertex(pane, 2), 1e-6);
        assertEquals(4.5625f, maxVertex(pane, 2), 1e-6);

        var fence = meshShape(PrimitiveShape.FENCE);
        assertEquals(2.0f, minVertex(fence, 0), 1e-6);
        assertEquals(3.0f, maxVertex(fence, 0), 1e-6);
        assertTrue(fence.primitiveQuads().stream().allMatch(q -> q.shape() == PrimitiveShape.FENCE));
        assertTrue(fence.primitiveQuads().stream().allMatch(q -> q.ao0() == 3));
    }

    private void assertPrimitive(PrimitiveShape shape, int expectedQuads) {
        var r = meshShape(shape);
        assertEquals(expectedQuads, r.primitiveQuads().size(), shape.name());
        assertTrue(r.opaqueQuads().isEmpty());
        for (var q : r.primitiveQuads()) {
            float[] v = q.vertices();
            assertEquals(12, v.length);
            for (float f : v) {
                assertTrue(Float.isFinite(f));
            }
        }
    }

    private GreedySectionMesher.Result meshShape(PrimitiveShape shape) {
        ChunkSectionInput in = ChunkSectionInput.builder()
                .set(2, 3, 4, BlockRenderCategory.PRIMITIVE_SHAPE, shape, 5, 0xFFFFFF)
                .build();
        return mesher.mesh(in);
    }

    private static float minVertex(GreedySectionMesher.Result r, int component) {
        float min = Float.POSITIVE_INFINITY;
        for (var q : r.primitiveQuads()) {
            float[] v = q.vertices();
            for (int i = component; i < 12; i += 3) {
                min = Math.min(min, v[i]);
            }
        }
        return min;
    }

    private static float maxVertex(GreedySectionMesher.Result r, int component) {
        float max = Float.NEGATIVE_INFINITY;
        for (var q : r.primitiveQuads()) {
            float[] v = q.vertices();
            for (int i = component; i < 12; i += 3) {
                max = Math.max(max, v[i]);
            }
        }
        return max;
    }

    @Test
    void crossQuadEmitsTwoDiagonalQuads() {
        ChunkSectionInput in = ChunkSectionInput.builder()
                .set(2, 3, 4, BlockRenderCategory.CROSS_QUAD, PrimitiveShape.NONE, 6, 0xFFFFFF)
                .build();
        var r = mesher.mesh(in);
        assertEquals(2, r.crossQuads().size());
        for (var q : r.crossQuads()) {
            assertEquals(BlockRenderCategory.CROSS_QUAD, q.category());
        }
        float[] first = r.crossQuads().get(0).vertices();
        // 1枚目は (2,3,4)-(3,4,5) の対角端点を含む。
        assertTrue(containsVertex(first, 2, 3, 4));
        assertTrue(containsVertex(first, 3, 4, 5));
        float[] second = r.crossQuads().get(1).vertices();
        assertTrue(containsVertex(second, 3, 3, 4));
        assertTrue(containsVertex(second, 2, 4, 5));
    }

    private static boolean containsVertex(float[] v, float x, float y, float z) {
        for (int i = 0; i < 12; i += 3) {
            if (Math.abs(v[i] - x) < 1e-6 && Math.abs(v[i + 1] - y) < 1e-6 && Math.abs(v[i + 2] - z) < 1e-6) {
                return true;
            }
        }
        return false;
    }

    @Test
    void netherCeilingCutSkipsContinuousTopLayer() {
        ChunkSectionInput.Builder b = ChunkSectionInput.builder();
        for (int y = 0; y < 16; y++) {
            b.set(0, y, 0, BlockRenderCategory.FULL_OPAQUE);
        }
        ChunkSectionInput in = b.build();
        assertFalse(mesher.mesh(in).opaqueQuads().isEmpty());
        var cut = mesher.mesh(in, GreedySectionMesher.Options.netherCeiling());
        assertTrue(cut.opaqueQuads().isEmpty());

        // 天井2層 + 浮遊ブロック1個: 天井だけ消え浮遊分6面が残る。
        ChunkSectionInput in2 = ChunkSectionInput.builder()
                .set(0, 15, 0, BlockRenderCategory.FULL_OPAQUE)
                .set(0, 14, 0, BlockRenderCategory.FULL_OPAQUE)
                .set(0, 10, 0, BlockRenderCategory.FULL_OPAQUE)
                .build();
        var cut2 = mesher.mesh(in2, GreedySectionMesher.Options.netherCeiling());
        assertEquals(6, cut2.opaqueQuads().size());
        for (var q : cut2.opaqueQuads()) {
            for (float fv : q.vertices()) {
                assertTrue(fv <= 11.0f, "ceiling quad leaked: " + fv);
            }
        }
    }

    @Test
    void maxYSliceCutsAboveAndExposesSliceTop() {
        ChunkSectionInput.Builder b = ChunkSectionInput.builder();
        for (int y = 0; y < 16; y++) {
            b.set(0, y, 0, BlockRenderCategory.FULL_OPAQUE);
        }
        ChunkSectionInput in = b.build();
        var r = mesher.mesh(in, new GreedySectionMesher.Options(false, 8));
        assertFalse(r.opaqueQuads().isEmpty());
        var tops = quadsIn(r.opaqueQuads(), MeshBlockFacing.UP);
        assertEquals(1, tops.size());
        assertEquals(8, tops.get(0).plane());
        for (var q : r.opaqueQuads()) {
            float[] v = q.vertices();
            for (int i = 1; i < 12; i += 3) {
                assertTrue(v[i] <= 8.0f);
            }
        }
        assertTrue(mesher.mesh(in, new GreedySectionMesher.Options(false, 0)).opaqueQuads().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new GreedySectionMesher.Options(false, 17));
        assertThrows(IllegalArgumentException.class, () -> new GreedySectionMesher.Options(false, -1));
    }

    @Test
    void customOverlayPassThroughAndSliceFilter() {
        CustomBlockOverlayInput low = new CustomBlockOverlayInput(
                1, 3, 1, MeshBlockFacing.NORTH, (byte) 1, SHA, 16, CustomBlockRenderLayer.SOLID, 7);
        CustomBlockOverlayInput high = new CustomBlockOverlayInput(
                1, 10, 1, MeshBlockFacing.UP, (byte) 2, SHA, 64, CustomBlockRenderLayer.TRANSLUCENT, 15);
        ChunkSectionInput in = ChunkSectionInput.builder().addOverlay(low).addOverlay(high).build();
        assertEquals(List.of(low, high), mesher.mesh(in).customBlockOverlays());
        assertEquals(List.of(low), mesher.mesh(in, new GreedySectionMesher.Options(false, 8))
                .customBlockOverlays());
    }

    @Test
    void facingStripMappingAllSixDirections() {
        assertEquals(0, GreedySectionMesher.canonicalStripIndex(MeshBlockFacing.UP));
        assertEquals(1, GreedySectionMesher.canonicalStripIndex(MeshBlockFacing.DOWN));
        assertEquals(2, GreedySectionMesher.canonicalStripIndex(MeshBlockFacing.NORTH));
        assertEquals(3, GreedySectionMesher.canonicalStripIndex(MeshBlockFacing.SOUTH));
        assertEquals(5, GreedySectionMesher.canonicalStripIndex(MeshBlockFacing.EAST));
        assertEquals(4, GreedySectionMesher.canonicalStripIndex(MeshBlockFacing.WEST));
        for (MeshBlockFacing f : MeshBlockFacing.values()) {
            assertEquals(f.canonicalStripIndex(), GreedySectionMesher.stripIndexForFacing(f));
            int[] arr = GreedySectionMesher.stripIndicesForFacing(f);
            assertEquals(6, arr.length);
            for (MeshBlockFacing world : MeshBlockFacing.values()) {
                int idx = GreedySectionMesher.stripIndexForWorldDirection(f, world);
                assertTrue(idx >= 0 && idx <= 5);
                assertEquals(idx, arr[world.id()]);
            }
        }
        // SOUTH は無回転、NORTH は水平反転、EAST は前(SOUTH)→EAST のヨー回転。
        assertArrayEquals(new int[]{2, 3, 5, 4, 0, 1},
                GreedySectionMesher.stripIndicesForFacing(MeshBlockFacing.SOUTH));
        assertArrayEquals(new int[]{3, 2, 4, 5, 0, 1},
                GreedySectionMesher.stripIndicesForFacing(MeshBlockFacing.NORTH));
        assertArrayEquals(new int[]{5, 4, 3, 2, 0, 1},
                GreedySectionMesher.stripIndicesForFacing(MeshBlockFacing.EAST));
        assertArrayEquals(new int[]{4, 5, 2, 3, 0, 1},
                GreedySectionMesher.stripIndicesForFacing(MeshBlockFacing.WEST));
        assertArrayEquals(new int[]{0, 1, 5, 4, 3, 2},
                GreedySectionMesher.stripIndicesForFacing(MeshBlockFacing.UP));
        assertArrayEquals(new int[]{1, 0, 5, 4, 2, 3},
                GreedySectionMesher.stripIndicesForFacing(MeshBlockFacing.DOWN));
    }

    @Test
    void primitiveQuadsAreNonDegenerateWithOutwardNormals() {
        // addBox 由来の形状は [+Y,-Y,+Z,-Z,+X,-X] の外向き CCW パターンを繰り返す。
        int[][] boxPattern = {{0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}, {1, 0, 0}, {-1, 0, 0}};
        for (PrimitiveShape shape : List.of(PrimitiveShape.SLAB_BOTTOM, PrimitiveShape.SLAB_TOP,
                PrimitiveShape.FENCE, PrimitiveShape.GLASS_PANE)) {
            var r = meshShape(shape);
            assertFalse(r.primitiveQuads().isEmpty(), shape.name());
            for (int i = 0; i < r.primitiveQuads().size(); i++) {
                var q = r.primitiveQuads().get(i);
                assertNonDegenerate(q);
                assertNormal(q, boxPattern[i % 6], shape.name() + " quad#" + i);
            }
        }
        // STAIR は側面→周縁の順に外向き法線が決まる。
        int[][] stairNormals = {{-1, 0, 0}, {-1, 0, 0}, {1, 0, 0}, {1, 0, 0}, {0, -1, 0},
                {0, 0, 1}, {0, 1, 0}, {0, 0, 1}, {0, 1, 0}, {0, 0, -1}};
        var stair = meshShape(PrimitiveShape.STAIR);
        assertEquals(stairNormals.length, stair.primitiveQuads().size());
        for (int i = 0; i < stairNormals.length; i++) {
            var q = stair.primitiveQuads().get(i);
            assertNonDegenerate(q);
            assertNormal(q, stairNormals[i], "STAIR quad#" + i);
        }
    }

    private static void assertNonDegenerate(GreedySectionMesher.TemplateQuad q) {
        float[] v = q.vertices();
        for (int i = 0; i < 4; i++) {
            for (int j = i + 1; j < 4; j++) {
                boolean same = Math.abs(v[i * 3] - v[j * 3]) < 1e-6
                        && Math.abs(v[i * 3 + 1] - v[j * 3 + 1]) < 1e-6
                        && Math.abs(v[i * 3 + 2] - v[j * 3 + 2]) < 1e-6;
                assertFalse(same, "duplicate vertex in quad " + q);
            }
        }
        float[] n = normalOf(q);
        double area2 = Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
        assertTrue(area2 > 1e-6, "degenerate quad normal " + q);
    }

    private static float[] normalOf(GreedySectionMesher.TemplateQuad q) {
        float[] v = q.vertices();
        float ux = v[3] - v[0];
        float uy = v[4] - v[1];
        float uz = v[5] - v[2];
        float wx = v[6] - v[3];
        float wy = v[7] - v[4];
        float wz = v[8] - v[5];
        return new float[]{uy * wz - uz * wy, uz * wx - ux * wz, ux * wy - uy * wx};
    }

    private static void assertNormal(GreedySectionMesher.TemplateQuad q, int[] expected, String label) {
        float[] n = normalOf(q);
        double len = Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
        for (int axis = 0; axis < 3; axis++) {
            assertEquals(expected[axis], n[axis] / len, 1e-4, label + " axis=" + axis);
        }
    }

    @Test
    void facingRotationsAreDistinctPermutationsWithDetPlusOne() {
        java.util.Set<String> arrays = new java.util.HashSet<>();
        for (MeshBlockFacing facing : MeshBlockFacing.values()) {
            int[] arr = GreedySectionMesher.stripIndicesForFacing(facing);
            arrays.add(java.util.Arrays.toString(arr));
            int[] sorted = arr.clone();
            java.util.Arrays.sort(sorted);
            assertArrayEquals(new int[]{0, 1, 2, 3, 4, 5}, sorted, facing.name());
            assertEquals(3, GreedySectionMesher.frontStripIndex(facing),
                    "canonical front (SOUTH=3) must be unified for " + facing);
            assertEquals(1, rotationDeterminant(facing, arr), "det=+1 for " + facing);
        }
        assertEquals(6, arrays.size(), "all six facing mappings must be distinct: " + arrays);
    }

    /** world->canonical 表から R（canonical->world）を復元し 3x3 行列式を求める。 */
    private static int rotationDeterminant(MeshBlockFacing facing, int[] worldToCanonical) {
        MeshBlockFacing[] basis = {MeshBlockFacing.EAST, MeshBlockFacing.UP, MeshBlockFacing.SOUTH};
        int[][] cols = new int[3][3];
        for (int c = 0; c < 3; c++) {
            int strip = basis[c].canonicalStripIndex();
            MeshBlockFacing world = MeshBlockFacing.NORTH;
            for (MeshBlockFacing w : MeshBlockFacing.values()) {
                if (worldToCanonical[w.id()] == strip) {
                    world = w;
                    break;
                }
            }
            cols[c] = new int[]{world.dx(), world.dy(), world.dz()};
        }
        int a = cols[0][0], b = cols[1][0], cc = cols[2][0];
        int d = cols[0][1], e = cols[1][1], f = cols[2][1];
        int g = cols[0][2], h = cols[1][2], i = cols[2][2];
        return a * (e * i - f * h) - b * (d * i - f * g) + cc * (d * h - e * g);
    }

    @Test
    void skippedCeilingDoesNotCullNeighborSideOrDarkenAo() {
        // 左列は深さ3の天井(13..15)、右列は y=13 の残存ブロックだけ（上は空気）。
        ChunkSectionInput in = ChunkSectionInput.builder()
                .set(0, 13, 0, BlockRenderCategory.FULL_OPAQUE)
                .set(0, 14, 0, BlockRenderCategory.FULL_OPAQUE)
                .set(0, 15, 0, BlockRenderCategory.FULL_OPAQUE)
                .set(1, 13, 0, BlockRenderCategory.FULL_OPAQUE)
                .build();
        var r = mesher.mesh(in, GreedySectionMesher.Options.netherCeiling());
        assertEquals(6, r.opaqueQuads().size());
        // 残存ブロック西面: 隣接は skipped 天井セルだがカリングされない。
        var west = quadsIn(r.opaqueQuads(), MeshBlockFacing.WEST);
        assertEquals(1, west.size());
        assertEquals(1, west.get(0).plane());
        assertEquals(0, west.get(0).u());
        assertEquals(13, west.get(0).v());
        // 天井セルからは一切出力されない（頂点 y は残存上面 14 以下）。
        for (var q : r.opaqueQuads()) {
            float[] v = q.vertices();
            for (int k = 1; k < 12; k += 3) {
                assertTrue(v[k] <= 14.0f);
            }
        }
        // 残存ブロック上面 AO は skipped 天井セルで暗くならない。
        var top = quadsIn(r.opaqueQuads(), MeshBlockFacing.UP).stream()
                .filter(q -> q.plane() == 14 && q.u() == 1 && q.v() == 0)
                .findFirst().orElseThrow();
        assertEquals(3, top.ao0());
    }

    @Test
    void translucentDifferentTextureBoundaryRemains() {
        ChunkSectionInput diff = ChunkSectionInput.builder()
                .set(3, 3, 3, BlockRenderCategory.TRANSLUCENT, PrimitiveShape.NONE, 1, 0xFFFFFF)
                .set(4, 3, 3, BlockRenderCategory.TRANSLUCENT, PrimitiveShape.NONE, 2, 0xFFFFFF)
                .build();
        var r = mesher.mesh(diff);
        assertEquals(12, r.translucentQuads().size());
        // A の東面（境界面）と B の西面が双方残る。
        assertTrue(r.translucentQuads().stream().anyMatch(
                q -> q.direction() == MeshBlockFacing.EAST && q.plane() == 4 && q.textureLayerId() == 1));
        assertTrue(r.translucentQuads().stream().anyMatch(
                q -> q.direction() == MeshBlockFacing.WEST && q.plane() == 4 && q.textureLayerId() == 2));

        ChunkSectionInput sameTex = ChunkSectionInput.builder()
                .set(3, 3, 3, BlockRenderCategory.TRANSLUCENT, PrimitiveShape.NONE, 7, 0xFFFFFF)
                .set(4, 3, 3, BlockRenderCategory.TRANSLUCENT, PrimitiveShape.NONE, 7, 0xFFFFFF)
                .build();
        assertEquals(10, mesher.mesh(sameTex).translucentQuads().size());
    }

    @Test
    void boundaryAoUsesNeighborOpaqueForSingleAxisOutside() {
        // 西端ブロック上面: 西隣接面1列が不透過なら ao0/ao3 が下がる。
        // 角セル(-1,6,-1)は2軸外のため数えず ao0=2（側方のみ）になる。
        ChunkSectionInput west = ChunkSectionInput.builder()
                .set(0, 5, 0, BlockRenderCategory.FULL_OPAQUE)
                .setNeighborOpaque(MeshBlockFacing.WEST, 0, 6, true)
                .build();
        var top = mesher.mesh(west).opaqueQuads().stream()
                .filter(q -> q.direction() == MeshBlockFacing.UP && q.plane() == 6 && q.u() == 0 && q.v() == 0)
                .findFirst().orElseThrow();
        assertEquals(2, top.ao0());
        assertEquals(3, top.ao1());
        assertEquals(2, top.ao3());

        // 北面も不透過なら ao0 は両側方遮蔽で 0、ao1 も下がる。
        ChunkSectionInput westNorth = ChunkSectionInput.builder()
                .set(0, 5, 0, BlockRenderCategory.FULL_OPAQUE)
                .setNeighborOpaque(MeshBlockFacing.WEST, 0, 6, true)
                .setNeighborOpaque(MeshBlockFacing.NORTH, 0, 6, true)
                .build();
        var top2 = mesher.mesh(westNorth).opaqueQuads().stream()
                .filter(q -> q.direction() == MeshBlockFacing.UP && q.plane() == 6 && q.u() == 0 && q.v() == 0)
                .findFirst().orElseThrow();
        assertEquals(0, top2.ao0());
        assertEquals(2, top2.ao1());

        // 法線方向（上隣接チャンク）も従来どおり参照される。
        ChunkSectionInput above = ChunkSectionInput.builder()
                .set(5, 15, 5, BlockRenderCategory.FULL_OPAQUE)
                .setNeighborOpaque(MeshBlockFacing.UP, 4, 5, true)
                .build();
        var top3 = mesher.mesh(above).opaqueQuads().stream()
                .filter(q -> q.direction() == MeshBlockFacing.UP && q.plane() == 16 && q.u() == 5 && q.v() == 5)
                .findFirst().orElseThrow();
        assertEquals(2, top3.ao0());
    }

    @Test
    void quadValidationAndVertices() {
        var q = new GreedySectionMesher.Quad(MeshBlockFacing.UP, 6, 5, 5, 1, 1, 0, 0xFFFFFF, 3, 3, 3, 3);
        float[] v = q.vertices();
        assertArrayEquals(new float[]{5, 6, 5, 6, 6, 5, 6, 6, 6, 5, 6, 6}, v, 1e-6f);
        assertThrows(IllegalArgumentException.class, () -> new GreedySectionMesher.Quad(
                MeshBlockFacing.UP, 6, 5, 5, 0, 1, 0, 0xFFFFFF, 3, 3, 3, 3));
        assertThrows(IllegalArgumentException.class, () -> new GreedySectionMesher.Quad(
                MeshBlockFacing.UP, 17, 5, 5, 1, 1, 0, 0xFFFFFF, 3, 3, 3, 3));
        assertThrows(IllegalArgumentException.class, () -> new GreedySectionMesher.Quad(
                MeshBlockFacing.UP, 6, 15, 5, 2, 1, 0, 0xFFFFFF, 3, 3, 3, 3));
        assertThrows(IllegalArgumentException.class, () -> new GreedySectionMesher.Quad(
                MeshBlockFacing.UP, 6, 5, 5, 1, 1, 0, 0xFFFFFF, 4, 3, 3, 3));
    }
}
