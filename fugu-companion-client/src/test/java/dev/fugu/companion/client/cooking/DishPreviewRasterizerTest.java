package dev.fugu.companion.client.cooking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder.BakedQuad;
import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder.DishMesh;
import dev.fugu.companion.client.cooking.DishVoxelSpec.VesselType;
import dev.fugu.companion.client.cooking.DishVoxelSpec.VoxelPart;
import java.util.List;
import org.junit.jupiter.api.Test;

class DishPreviewRasterizerTest {

    private static DishMesh meshFor(VesselType vessel) {
        DishVoxelSpec spec =
                new DishVoxelSpec(
                        vessel,
                        vessel.defaultVesselColor(),
                        vessel.defaultRimColor(),
                        vessel.defaultFillColor(),
                        List.of(
                                new VoxelPart("box", 0.15f, 0.45f, 0f, 0.3f, 0.12f, 0.24f, 0.2f, 20f, 0xFFD94B2B),
                                new VoxelPart("disc", -0.15f, 0.4f, 0.1f, 0.2f, 0.06f, 0.2f, 0.16f, 0f, 0xFF4A9E42)),
                        "テスト盛り合わせ");
        return DishVoxelMeshBuilder.buildFromVoxel(spec);
    }

    private static int differingPixels(int[] a, int[] b) {
        int n = 0;
        int len = Math.min(a.length, b.length);
        for (int i = 0; i < len; i++) {
            if (a[i] != b[i]) {
                n++;
            }
        }
        return n;
    }

    @Test
    void everyVesselRendersVisiblePixelsAtDefaultSize() {
        for (VesselType vessel : VesselType.values()) {
            DishMesh mesh = meshFor(vessel);
            int[] pixels = DishPreviewRasterizer.render(mesh, 128, 128, -32f, 22f);
            assertEquals(128 * 128, pixels.length);
            int visible = DishPreviewRasterizer.countVisiblePixels(pixels);
            assertTrue(visible > 200, vessel + " must render visibly, got " + visible);
        }
    }

    @Test
    void yawRotationChangesTheRender() {
        DishMesh skillet = DishVoxelMeshBuilder.buildFromVoxel(DishVoxelSpec.ofVessel(VesselType.SKILLET, "ソテー"));
        int[] yaw0 = DishPreviewRasterizer.render(skillet, 128, 128, 0f, 22f);
        int[] yaw90 = DishPreviewRasterizer.render(skillet, 128, 128, 90f, 22f);
        int[] yaw180 = DishPreviewRasterizer.render(skillet, 128, 128, 180f, 22f);
        assertTrue(differingPixels(yaw0, yaw90) > 50, "0 vs 90 degrees must visibly differ");
        assertTrue(differingPixels(yaw0, yaw180) > 50, "0 vs 180 degrees must visibly differ");
        assertTrue(DishPreviewRasterizer.countVisiblePixels(yaw0) > 200);
        assertTrue(DishPreviewRasterizer.countVisiblePixels(yaw90) > 200);
    }

    @Test
    void backgroundStaysTransparentWithGroundShadowBelow() {
        DishMesh mesh = meshFor(VesselType.RAMEN);
        int[] pixels = DishPreviewRasterizer.render(mesh, 128, 128, -20f, 22f);
        assertEquals(0, pixels[0], "top-left corner must stay transparent");
        assertEquals(0, pixels[127]);
        assertEquals(0, pixels[pixels.length - 128]);
        assertEquals(0, pixels[pixels.length - 1]);

        // Ground-contact shadow: visible pixels in the lower-center band below the dish.
        boolean shadowFound = false;
        for (int y = 98; y < 122 && !shadowFound; y++) {
            for (int x = 44; x < 84; x++) {
                if ((pixels[y * 128 + x] >>> 24) != 0) {
                    shadowFound = true;
                    break;
                }
            }
        }
        assertTrue(shadowFound, "expected a soft ground shadow under the dish");
    }

    @Test
    void parfaitBlendsSemiTransparentGlass() {
        DishMesh parfait = DishVoxelMeshBuilder.buildFromVoxel(DishVoxelSpec.ofVessel(VesselType.PARFAIT, "パフェ"));
        int[] pixels = DishPreviewRasterizer.render(parfait, 128, 128, -32f, 22f);
        assertTrue(DishPreviewRasterizer.countVisiblePixels(pixels) > 200);
        boolean hasPartialAlpha = false;
        for (int p : pixels) {
            int a = (p >>> 24) & 0xFF;
            if (a > 0 && a < 255) {
                hasPartialAlpha = true;
                break;
            }
        }
        assertTrue(hasPartialAlpha, "glass blending must leave partial-alpha pixels");
    }

    @Test
    void nullEmptyAndNaNInputsAreSafe() {
        int[] empty = DishPreviewRasterizer.render(null, 128, 128, 0f, 0f);
        assertEquals(128 * 128, empty.length);
        assertEquals(0, DishPreviewRasterizer.countVisiblePixels(empty));

        int[] emptyMesh = DishPreviewRasterizer.render(DishMesh.empty());
        assertEquals(0, DishPreviewRasterizer.countVisiblePixels(emptyMesh));

        DishMesh mesh = meshFor(VesselType.PLATE);
        int[] nanAngles = DishPreviewRasterizer.render(mesh, 128, 128, Float.NaN, Float.POSITIVE_INFINITY);
        assertTrue(DishPreviewRasterizer.countVisiblePixels(nanAngles) > 0, "NaN angles fall back to a safe view");

        int[] zeroSize = DishPreviewRasterizer.render(mesh, 0, 0, 0f, 0f);
        assertEquals(0, zeroSize.length);
    }

    @Test
    void rendersAreFastEnoughForInteractiveDrag() {
        DishMesh mesh = meshFor(VesselType.CAULDRON);
        long start = System.nanoTime();
        int renders = 25;
        for (int i = 0; i < renders; i++) {
            int[] pixels = DishPreviewRasterizer.render(mesh, 128, 128, i * 7f, 22f);
            assertTrue(DishPreviewRasterizer.countVisiblePixels(pixels) > 100);
        }
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertTrue(
                elapsedMs < renders * 50L,
                renders + " renders took " + elapsedMs + "ms (budget 50ms each ceiling)");
    }

    /** One camera-facing square quad centred on the origin (z = depth offset toward camera). */
    private static BakedQuad facingQuad(float z, int argb, boolean translucent) {
        return new BakedQuad(
                -0.4f, 0.02f, z,
                0.4f, 0.02f, z,
                0.4f, 0.42f, z,
                -0.4f, 0.42f, z,
                0f, 0f, 1f, argb, translucent);
    }

    @Test
    void translucentQuadDiagonalIsNotDoubleBlended() {
        DishMesh mesh = new DishMesh(List.of(), List.of(facingQuad(0f, 0x80FF0000, true)));
        int[] pixels = DishPreviewRasterizer.render(mesh, 128, 128, 0f, 0f);
        // Interior away from every edge (and clear of the ground shadow below): a single
        // blend of alpha-128 red over transparency yields alpha 128 everywhere. The shared
        // diagonal must not produce the darker double-blend seam (alpha ~192).
        int interior = 0;
        for (int y = 55; y < 79; y++) {
            for (int x = 35; x < 94; x++) {
                int p = pixels[y * 128 + x];
                assertEquals(128, (p >>> 24) & 0xFF, "pixel " + x + "," + y + " must blend exactly once");
                interior++;
            }
        }
        assertTrue(interior > 1000);
        assertTrue(DishPreviewRasterizer.countVisiblePixels(pixels) > 2000);
    }

    @Test
    void transparentOpaqueQuadDoesNotOccludeBehind() {
        // Fully transparent quad in the opaque pass, drawn first and closer to the camera:
        // it must neither blend nor write depth, so the red quad behind stays visible.
        DishMesh mesh =
                new DishMesh(
                        List.of(facingQuad(0.2f, 0x00FF0000, false), facingQuad(-0.2f, 0xFFFF0000, false)),
                        List.of());
        int[] pixels = DishPreviewRasterizer.render(mesh, 128, 128, 0f, 0f);
        int centre = pixels[64 * 128 + 64];
        assertEquals(255, (centre >>> 24) & 0xFF, "opaque quad behind the transparent one must show");
        assertTrue(((centre >>> 16) & 0xFF) > 150, "centre must be the shaded red behind, got " + Integer.toHexString(centre));
    }

    @Test
    void overlappingTranslucentLayersBothBlend() {
        DishMesh mesh =
                new DishMesh(
                        List.of(),
                        List.of(facingQuad(-0.2f, 0x80FF0000, true), facingQuad(0.2f, 0x8000FF00, true)));
        int[] pixels = DishPreviewRasterizer.render(mesh, 128, 128, 0f, 0f);
        int centre = pixels[64 * 128 + 64];
        int alpha = (centre >>> 24) & 0xFF;
        // Two alpha-128 layers composited once each: 128 + 128*(1 - 128/255) ~= 192.
        assertTrue(alpha >= 180 && alpha <= 205, "both layers must composite once, alpha=" + alpha);
        assertTrue(((centre >>> 16) & 0xFF) > 40, "back red layer must contribute");
        assertTrue(((centre >>> 8) & 0xFF) > 40, "front green layer must contribute");
    }

    @Test
    void pngPlateMeshRenders() {
        int[] rgba = new int[16 * 16];
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean bowl = y >= 4 && y < 12 && x >= 3 && x < 13 && !(y >= 6 && y < 9 && x >= 6 && x < 10);
                rgba[y * 16 + x] = bowl ? 0xFFD94B2B : 0x00000000;
            }
        }
        DishMesh mesh =
                DishVoxelMeshBuilder.buildFromRgbaPixels(
                        DishVoxelSpec.ofVessel(VesselType.RAMEN, "ドットラーメン"), rgba, 16, 16);
        int[] pixels = DishPreviewRasterizer.render(mesh, 128, 128, 30f, 25f);
        assertTrue(DishPreviewRasterizer.countVisiblePixels(pixels) > 300);
        assertFalse(DishPreviewRasterizer.render(mesh, 64, 64, 0f, 60f).length == 0);
    }
}
