package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.blocks.CustomModelAst;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ModelPreviewRendererTest {

    private static int nonTransparent(int[] argb) {
        int count = 0;
        for (int px : argb) {
            if ((px >>> 24) != 0) {
                count++;
            }
        }
        return count;
    }

    private static int opaque(int[] argb) {
        int count = 0;
        for (int px : argb) {
            if ((px >>> 24) == 0xFF) {
                count++;
            }
        }
        return count;
    }

    @Test
    void deskFixtureRenders384x384WithVisibleGeometry() {
        CustomModelAst desk = AstTestFixtures.deskAst(BlockResolution.R16);
        int[] img = ModelPreviewRenderer.render(desk);
        assertEquals(384 * 384, img.length);
        assertTrue(opaque(img) > 5_000, "desk must cover a large screen area, opaque=" + opaque(img));
        // Corners stay transparent (transparent background preserved).
        assertEquals(0, img[0] >>> 24, "top-left corner must be transparent");
        assertEquals(0, img[383] >>> 24, "top-right corner must be transparent");
        assertEquals(0, img[(384 - 1) * 384] >>> 24, "bottom-left corner must be transparent");
    }

    @Test
    void renderIsDeterministicAndPngRoundTrips() {
        CustomModelAst desk = AstTestFixtures.deskAst(BlockResolution.R32);
        int[] a = ModelPreviewRenderer.render(desk);
        int[] b = ModelPreviewRenderer.render(desk);
        assertArrayEquals(a, b);
        byte[] png1 = ModelPreviewRenderer.renderToPng(desk);
        byte[] png2 = ModelPreviewRenderer.renderToPng(desk);
        assertArrayEquals(png1, png2);
        assertTrue(png1.length <= CustomBlockContract.MAX_PNG_BYTES,
                "preview PNG must fit the budget: " + png1.length);
        var decoded = DeterministicPngCodec.decode(png1);
        assertEquals(384, decoded.width());
        assertEquals(384, decoded.height());
        assertArrayEquals(a, decoded.argb(), "PNG round trip must be lossless");
    }

    @Test
    void differentGeometryOrColourChangesImage() {
        int[] box = ModelPreviewRenderer.render(
                AstTestFixtures.simpleAst(BlockResolution.R16, 0xAA0000));
        int[] desk = ModelPreviewRenderer.render(AstTestFixtures.deskAst(BlockResolution.R16));
        assertFalse(java.util.Arrays.equals(box, desk), "1x1 box and 4x2 desk must differ");

        int[] red = ModelPreviewRenderer.render(
                AstTestFixtures.simpleAst(BlockResolution.R16, 0xCC2222));
        int[] blue = ModelPreviewRenderer.render(
                AstTestFixtures.simpleAst(BlockResolution.R16, 0x2222CC));
        assertFalse(java.util.Arrays.equals(red, blue));
        long redR = 0, redB = 0, blueR = 0, blueB = 0;
        long n = 0;
        for (int px : red) {
            if ((px >>> 24) == 0xFF) {
                redR += (px >>> 16) & 0xFF;
                redB += px & 0xFF;
                n++;
            }
        }
        for (int px : blue) {
            if ((px >>> 24) == 0xFF) {
                blueR += (px >>> 16) & 0xFF;
                blueB += px & 0xFF;
            }
        }
        assertTrue(n > 0 && redR / n > redB / n, "red box should average red-dominant");
        assertTrue(blueB / n > blueR / n, "blue box should average blue-dominant");
    }

    @Test
    void metallicRoughnessChangesShading() {
        CustomModelAst flat = boxWithPbr(0, 128);
        CustomModelAst shinyMetal = boxWithPbr(255, 0);
        int[] a = ModelPreviewRenderer.render(flat);
        int[] b = ModelPreviewRenderer.render(shinyMetal);
        assertFalse(java.util.Arrays.equals(a, b),
                "metallic/roughness must affect the preview shading");
    }

    private static CustomModelAst boxWithPbr(int metallic, int roughness) {
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        AstTestFixtures.addBox(vertices, polygons, 0, 0, 0, 16, 16, 16, "mat");
        return CustomModelAst.of(
                new CustomModelAst.Footprint(1, 1), BlockResolution.R16,
                List.of(new CustomModelAst.Material("mat", 0x808080, metallic, roughness,
                        List.of(CustomModelAst.TextureOp.fill(0x808080)))),
                vertices, polygons);
    }

    @Test
    void texturedMaterialRefslectsInPreview() {
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        AstTestFixtures.addBox(vertices, polygons, 0, 0, 0, 16, 16, 16, "mat");
        CustomModelAst checker = CustomModelAst.of(
                new CustomModelAst.Footprint(1, 1), BlockResolution.R16,
                List.of(new CustomModelAst.Material("mat", 0xFFFFFF, 0, 255,
                        List.of(CustomModelAst.TextureOp.checker(
                                0, 0, 15, 15, 4, 0xFF0000, 0xFFFFFF)))),
                vertices, polygons);
        int[] img = ModelPreviewRenderer.render(checker);
        Set<Integer> colours = new HashSet<>();
        for (int px : img) {
            if ((px >>> 24) == 0xFF) {
                colours.add(px & 0xFFFFFF);
            }
        }
        assertTrue(colours.size() > 8, "checker texture should produce many shaded colours: " + colours.size());
    }

    @Test
    void triangleAndQuadMixRenders() {
        // Triangular prism: two triangle end caps + three quad sides.
        List<CustomModelAst.Vertex> vertices = List.of(
                new CustomModelAst.Vertex(0, 0, 0),
                new CustomModelAst.Vertex(16, 0, 0),
                new CustomModelAst.Vertex(8, 16, 0),
                new CustomModelAst.Vertex(0, 0, 16),
                new CustomModelAst.Vertex(16, 0, 16),
                new CustomModelAst.Vertex(8, 16, 16));
        List<CustomModelAst.Polygon> polygons = List.of(
                new CustomModelAst.Polygon(List.of(0, 1, 2), "mat"),
                new CustomModelAst.Polygon(List.of(5, 4, 3), "mat"),
                new CustomModelAst.Polygon(List.of(0, 3, 4, 1), "mat"),
                new CustomModelAst.Polygon(List.of(1, 4, 5, 2), "mat"),
                new CustomModelAst.Polygon(List.of(2, 5, 3, 0), "mat"));
        CustomModelAst prism = CustomModelAst.of(
                new CustomModelAst.Footprint(1, 1), BlockResolution.R16,
                List.of(new CustomModelAst.Material("mat", 0x336699, 0, 128, List.of())),
                vertices, polygons);
        int[] img = ModelPreviewRenderer.render(prism);
        assertTrue(opaque(img) > 1_000, "prism must be visible, opaque=" + opaque(img));
    }

    @Test
    void invalidAstFailsClosedAsModelAstInvalid() {
        WorkerException nullEx = assertThrows(WorkerException.class,
                () -> ModelPreviewRenderer.render(null));
        assertEquals(CustomBlockErrorCode.MODEL_AST_INVALID, nullEx.code());

        // Degenerate (zero-area) polygon model must be rejected by validation mapping.
        List<CustomModelAst.Vertex> vertices = List.of(
                new CustomModelAst.Vertex(0, 0, 0),
                new CustomModelAst.Vertex(8, 0, 0),
                new CustomModelAst.Vertex(16, 0, 0));
        CustomModelAst bad = CustomModelAst.of(
                new CustomModelAst.Footprint(1, 1), BlockResolution.R16,
                List.of(new CustomModelAst.Material("mat", 0x808080, 0, 128, List.of())),
                vertices,
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "mat")));
        WorkerException ex = assertThrows(WorkerException.class,
                () -> ModelPreviewRenderer.render(bad));
        assertEquals(CustomBlockErrorCode.MODEL_AST_INVALID, ex.code());
    }

    @Test
    void noisyLargeModelEitherFitsBudgetOrFailsExplicitly() {
        // Fine checker at R64 over a big box tends to exceed the PNG budget; the
        // renderer must either fit the budget or fail explicitly (never oversize).
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        AstTestFixtures.addBox(vertices, polygons, 0, 0, 0, 64, 64, 32, "mat");
        CustomModelAst noisy = CustomModelAst.of(
                new CustomModelAst.Footprint(4, 2), BlockResolution.R64,
                List.of(new CustomModelAst.Material("mat", 0x808080, 0, 255,
                        List.of(CustomModelAst.TextureOp.checker(
                                0, 0, 63, 63, 1, 0x000000, 0xFFFFFF)))),
                vertices, polygons);
        try {
            byte[] png = ModelPreviewRenderer.renderToPng(noisy);
            assertTrue(png.length <= CustomBlockContract.MAX_PNG_BYTES,
                    "successful encode must respect the budget: " + png.length);
            assertTrue(nonTransparent(ModelPreviewRenderer.render(noisy)) > 0);
        } catch (WorkerException e) {
            assertEquals(CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED, e.code());
        }
    }
}
