package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.blocks.CustomModelAst;
import java.util.List;
import org.junit.jupiter.api.Test;

class ModelMaterialRasterizerTest {

    @Test
    void fillRectAndPixelExactPixels() {
        int edge = 16;
        int[] tile = ModelMaterialRasterizer.rasterizeTextureOps(List.of(
                CustomModelAst.TextureOp.fill(0x000000),
                CustomModelAst.TextureOp.rect(1, 1, 6, 6, 0xFF0000),
                CustomModelAst.TextureOp.pixel(0, 0, 0x123456)),
                BlockResolution.R16);
        assertEquals(edge * edge, tile.length);
        assertEquals(0xFF123456, tile[0]);
        assertEquals(0xFFFF0000, tile[1 * edge + 1]);
        assertEquals(0xFFFF0000, tile[6 * edge + 6]);
        assertEquals(0xFF000000, tile[7 * edge + 7]);
        assertEquals(0xFF000000, tile[1 * edge + 7]);
    }

    @Test
    void transparentInitialVersusBaseFilled() {
        List<CustomModelAst.TextureOp> ops = List.of(
                CustomModelAst.TextureOp.rect(2, 2, 3, 3, 0x00FF00));
        int[] transparent = ModelMaterialRasterizer.rasterizeTextureOps(ops, BlockResolution.R16);
        assertEquals(0x00000000, transparent[0], "untouched texels stay transparent");
        assertEquals(0xFF00FF00, transparent[2 * 16 + 2]);
        int[] filled = ModelMaterialRasterizer.rasterizeTextureOps(ops, BlockResolution.R16, 0x112233);
        assertEquals(0xFF112233, filled[0], "untouched texels keep the material base colour");
        assertEquals(0xFF00FF00, filled[2 * 16 + 2]);
    }

    @Test
    void lineAntiDiagonalAndNegativeSlope() {
        int edge = 16;
        int[] tile = ModelMaterialRasterizer.rasterizeTextureOps(List.of(
                CustomModelAst.TextureOp.fill(0x000000),
                CustomModelAst.TextureOp.line(15, 0, 0, 15, 0x00FF00)),
                BlockResolution.R16);
        for (int i = 0; i < edge; i++) {
            assertEquals(0xFF00FF00, tile[i * edge + (edge - 1 - i)], "diagonal i=" + i);
        }
        assertEquals(0xFF000000, tile[0]);

        int[] shallow = ModelMaterialRasterizer.rasterizeTextureOps(List.of(
                CustomModelAst.TextureOp.fill(0x000000),
                CustomModelAst.TextureOp.line(15, 3, 0, 5, 0x0000FF)),
                BlockResolution.R16);
        assertEquals(0xFF0000FF, shallow[3 * edge + 15]);
        assertEquals(0xFF0000FF, shallow[5 * edge + 0]);
        int blue = 0;
        for (int px : shallow) {
            if (px == 0xFF0000FF) blue++;
        }
        assertEquals(16, blue, "one pixel per x on a shallow line");
    }

    @Test
    void checkerBorderGradientRules() {
        int edge = 16;
        int[] checker = ModelMaterialRasterizer.rasterizeTextureOps(List.of(
                CustomModelAst.TextureOp.checker(0, 0, 15, 15, 4, 0xFFFFFF, 0x000000)),
                BlockResolution.R16);
        assertEquals(0xFFFFFFFF, checker[0]);
        assertEquals(0xFF000000, checker[4]);
        assertEquals(0xFF000000, checker[4 * edge]);
        assertEquals(0xFFFFFFFF, checker[4 * edge + 4]);

        int[] border = ModelMaterialRasterizer.rasterizeTextureOps(List.of(
                CustomModelAst.TextureOp.fill(0x000000),
                CustomModelAst.TextureOp.border(2, 2, 13, 13, 2, 0xFFFF00)),
                BlockResolution.R16);
        assertEquals(0xFFFFFF00, border[2 * edge + 2], "outer ring painted (thickness 2)");
        assertEquals(0xFFFFFF00, border[3 * edge + 3], "second ring painted (thickness 2)");
        assertEquals(0xFF000000, border[4 * edge + 4], "interior untouched");

        int[] gradient = ModelMaterialRasterizer.rasterizeTextureOps(List.of(
                CustomModelAst.TextureOp.gradient(0, 8, 15, 8, 0x000000, 0xFFFFFF)),
                BlockResolution.R16);
        assertEquals(0xFF000000, gradient[8 * edge]);
        assertEquals(0xFFFFFFFF, gradient[8 * edge + 15]);
        int mid = (gradient[8 * edge + 7] >>> 16) & 0xFF;
        assertTrue(mid > 90 && mid < 170, "gradient midpoint should blend, got " + mid);
    }

    @Test
    void noiseIsDeterministicAndSeedSensitive() {
        List<CustomModelAst.TextureOp> ops = List.of(
                CustomModelAst.TextureOp.fill(0x101010),
                CustomModelAst.TextureOp.noise(0, 0, 15, 15, 42L, 0x808080));
        int[] a = ModelMaterialRasterizer.rasterizeTextureOps(ops, BlockResolution.R16);
        int[] b = ModelMaterialRasterizer.rasterizeTextureOps(ops, BlockResolution.R16);
        assertArrayEquals(a, b, "same seed must rasterize identically");
        int[] other = ModelMaterialRasterizer.rasterizeTextureOps(List.of(
                CustomModelAst.TextureOp.fill(0x101010),
                CustomModelAst.TextureOp.noise(0, 0, 15, 15, 43L, 0x808080)),
                BlockResolution.R16);
        boolean differs = false;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != other[i]) {
                differs = true;
                break;
            }
        }
        assertTrue(differs, "different seeds must produce different noise");
    }

    @Test
    void allOpsSmokeAcrossResolutions() {
        for (BlockResolution res : BlockResolution.values()) {
            int edge = res.edge();
            int[] tile = ModelMaterialRasterizer.rasterizeTextureOps(List.of(
                    CustomModelAst.TextureOp.fill(0x202020),
                    CustomModelAst.TextureOp.rect(1, 1, 6, 6, 0xFF0000),
                    CustomModelAst.TextureOp.line(0, edge - 1, edge - 1, edge - 1, 0x00FF00, 1),
                    CustomModelAst.TextureOp.checker(edge / 2, 1, edge - 1, edge / 2, 2, 0xFFFFFF, 0x000000),
                    CustomModelAst.TextureOp.noise(1, edge / 2 + 1, 6, edge - 2, 99L, 0x808080),
                    CustomModelAst.TextureOp.border(edge / 2 + 1, edge / 2 + 1, edge - 2, edge - 2, 1, 0xFFFF00),
                    CustomModelAst.TextureOp.gradient(0, edge / 2, edge - 1, edge / 2, 0x000000, 0xFFFFFF),
                    CustomModelAst.TextureOp.pixel(0, 0, 0x123456)),
                    res);
            assertEquals(edge * edge, tile.length);
            assertEquals(0xFF123456, tile[0], res.name());
            assertEquals(0xFFFF0000, tile[edge + 1], res.name());
        }
    }

    @Test
    void encodeCheckedEnforcesPngBudgetWithoutShrinking() {
        int w = 384, h = 384;
        int[] noisy = new int[w * h];
        for (int i = 0; i < noisy.length; i++) {
            long v = ModelMaterialRasterizer.splitMix64(12345L ^ i);
            noisy[i] = 0xFF000000 | (int) (v & 0xFFFFFF);
        }
        byte[] wouldBe = DeterministicPngCodec.encode(noisy, w, h);
        assertTrue(wouldBe.length > CustomBlockContract.MAX_PNG_BYTES,
                "fixture must actually exceed the budget: " + wouldBe.length);
        WorkerException ex = assertThrows(WorkerException.class,
                () -> ModelMaterialRasterizer.encodeChecked(noisy, w, h));
        assertEquals(CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED, ex.code());
    }

    @Test
    void codecPreservesTransparentRgbBits() {
        int[] px = AstTestFixtures.patternedPixels(37, 23);
        byte[] png = DeterministicPngCodec.encode(px, 37, 23);
        var decoded = DeterministicPngCodec.decode(png);
        assertEquals(37, decoded.width());
        assertEquals(23, decoded.height());
        assertArrayEquals(px, decoded.argb());
        assertEquals(0x00123456, decoded.argb()[0]);
    }
}
