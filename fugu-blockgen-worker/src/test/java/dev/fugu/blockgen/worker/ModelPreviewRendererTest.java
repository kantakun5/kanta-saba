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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ModelPreviewRendererTest {

    private static int opaque(int[] argb) {
        int count = 0;
        for (int px : argb) {
            if ((px >>> 24) == 0xFF) {
                count++;
            }
        }
        return count;
    }

    /**
     * Exact downsampled studio-background colour for an output row, from the
     * literal spec values #D6DBDF (top) -> #AEB6BC (bottom) — deliberately not
     * copied from the renderer's own constants.
     */
    private static int expectedBg(int outY) {
        int c0 = bgAtSsRow(2 * outY);
        int c1 = bgAtSsRow(2 * outY + 1);
        int r = ((((c0 >>> 16) & 0xFF) + ((c1 >>> 16) & 0xFF)) / 2);
        int g = ((((c0 >>> 8) & 0xFF) + ((c1 >>> 8) & 0xFF)) / 2);
        int b = (((c0 & 0xFF) + (c1 & 0xFF)) / 2);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int bgAtSsRow(int ssY) {
        int size = 384 * 2;
        double t = (double) ssY / (size - 1);
        int top = 0xD6DBDF;
        int bot = 0xAEB6BC;
        int r = (int) Math.round(((top >>> 16) & 0xFF) + (((bot >>> 16) & 0xFF) - ((top >>> 16) & 0xFF)) * t);
        int g = (int) Math.round(((top >>> 8) & 0xFF) + (((bot >>> 8) & 0xFF) - ((top >>> 8) & 0xFF)) * t);
        int b = (int) Math.round((top & 0xFF) + ((bot & 0xFF) - (top & 0xFF)) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static double luminance(int px) {
        return 0.299 * ((px >>> 16) & 0xFF) + 0.587 * ((px >>> 8) & 0xFF) + 0.114 * (px & 0xFF);
    }

    /**
     * Geometry-only darkness test: the soft ground shadow only ever scales the
     * background down by at most 42% (factor >= 0.58), so requiring a >45%
     * luminance drop vs the row background (factor < 0.55) can never count
     * shadow-gradient pixels as foreground.
     */
    private static boolean isGeometryDark(int px, int bg) {
        return luminance(px) < luminance(bg) * 0.55;
    }

    /** Interior geometry pixel: dark vs bg and all 4 neighbours dark too (erodes AA edges). */
    private static boolean isGeometryInterior(int[] img, int x, int y) {
        if (x <= 0 || y <= 0 || x >= 383 || y >= 383) {
            return false;
        }
        if (!isGeometryDark(img[y * 384 + x], expectedBg(y))) {
            return false;
        }
        return isGeometryDark(img[y * 384 + x - 1], expectedBg(y))
                && isGeometryDark(img[y * 384 + x + 1], expectedBg(y))
                && isGeometryDark(img[(y - 1) * 384 + x], expectedBg(y - 1))
                && isGeometryDark(img[(y + 1) * 384 + x], expectedBg(y + 1));
    }

    private static int geometryInteriorCount(int[] argb) {
        int count = 0;
        for (int y = 0; y < 384; y++) {
            for (int x = 0; x < 384; x++) {
                if (isGeometryInterior(argb, x, y)) {
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * Shadow-only pixel: the background scaled down proportionally (all
     * channels darkened by ~the same factor, factor > 0.55 so it is not
     * geometry-dark). The 1px AA band also looks like this, hence the
     * erosion in {@link #isShadowInterior} for counting real shadow area.
     */
    private static boolean isShadowLike(int px, int bg) {
        if (px == bg) {
            return false;
        }
        double lum = luminance(px);
        double bgLum = luminance(bg);
        if (!(lum < bgLum - 4.0 && lum > bgLum * 0.55)) {
            return false;
        }
        int pr = (px >>> 16) & 0xFF, pg = (px >>> 8) & 0xFF, pb = px & 0xFF;
        int br = (bg >>> 16) & 0xFF, bgG = (bg >>> 8) & 0xFF, bb = bg & 0xFF;
        if (pr > br + 1 || pg > bgG + 1 || pb > bb + 1) {
            return false;
        }
        double rr = pr / (double) br, rg = pg / (double) bgG, rb = pb / (double) bb;
        double lo = Math.min(rr, Math.min(rg, rb));
        double hi = Math.max(rr, Math.max(rg, rb));
        return hi - lo <= 0.05;
    }

    private static boolean isShadowInterior(int[] img, int x, int y) {
        if (x <= 0 || y <= 0 || x >= 383 || y >= 383) {
            return false;
        }
        if (!isShadowLike(img[y * 384 + x], expectedBg(y))) {
            return false;
        }
        return isShadowLike(img[y * 384 + x - 1], expectedBg(y))
                && isShadowLike(img[y * 384 + x + 1], expectedBg(y))
                && isShadowLike(img[(y - 1) * 384 + x], expectedBg(y - 1))
                && isShadowLike(img[(y + 1) * 384 + x], expectedBg(y + 1));
    }

    private static int shadowInteriorCount(int[] argb) {
        int count = 0;
        for (int y = 0; y < 384; y++) {
            for (int x = 0; x < 384; x++) {
                if (isShadowInterior(argb, x, y)) {
                    count++;
                }
            }
        }
        return count;
    }

    private record DominantColour(int rgb, int count) {}

    private static List<DominantColour> sortDominant(Map<Integer, Integer> counts, int limit) {
        List<DominantColour> list = new ArrayList<>();
        counts.forEach((rgb, count) -> list.add(new DominantColour(rgb, count)));
        list.sort((a, b) -> a.count() != b.count()
                ? Integer.compare(b.count(), a.count())
                : Integer.compare(a.rgb(), b.rgb()));
        return list.size() <= limit ? list : new ArrayList<>(list.subList(0, limit));
    }

    /** Most frequent exact colours among eroded geometry interiors (AA/shadow excluded). */
    private static List<DominantColour> dominantInteriorGeometryColours(int[] argb, int limit) {
        Map<Integer, Integer> counts = new HashMap<>();
        for (int y = 0; y < 384; y++) {
            for (int x = 0; x < 384; x++) {
                if (isGeometryInterior(argb, x, y)) {
                    counts.merge(argb[y * 384 + x] & 0xFFFFFF, 1, Integer::sum);
                }
            }
        }
        return sortDominant(counts, limit);
    }

    /** Most frequent exact colours among all non-background pixels (for bright materials). */
    private static List<DominantColour> dominantNonBackgroundColours(int[] argb, int limit) {
        Map<Integer, Integer> counts = new HashMap<>();
        for (int y = 0; y < 384; y++) {
            int bg = expectedBg(y);
            for (int x = 0; x < 384; x++) {
                int px = argb[y * 384 + x];
                if (px != bg) {
                    counts.merge(px & 0xFFFFFF, 1, Integer::sum);
                }
            }
        }
        return sortDominant(counts, limit);
    }

    private static double[] sortedLuminances(List<DominantColour> colours) {
        double[] lums = colours.stream().mapToDouble(c -> luminance(c.rgb())).sorted().toArray();
        return lums;
    }

    @Test
    void deskFixtureRenders384x384WithVisibleGeometry() {
        CustomModelAst desk = AstTestFixtures.deskAst(BlockResolution.R16);
        int[] img = ModelPreviewRenderer.render(desk);
        assertEquals(384 * 384, img.length);
        int geometry = geometryInteriorCount(img);
        assertTrue(geometry > 5_000,
                "desk geometry interiors (shadow/AA excluded) must cover a large area, fg=" + geometry);
        // Opaque studio background: every pixel has alpha 255 and all four
        // corners match the literal vertical gradient (#D6DBDF -> #AEB6BC).
        assertEquals(384 * 384, opaque(img), "background and model must be fully opaque");
        assertEquals(0xFFD6DBDF, img[0], "top-left corner must be literal #D6DBDF");
        assertEquals(0xFFD6DBDF, img[383], "top-right corner must be literal #D6DBDF");
        assertEquals(0xFFAEB6BC, img[(384 - 1) * 384], "bottom-left corner must be literal #AEB6BC");
        assertEquals(0xFFAEB6BC, img[(384 - 1) * 384 + 383], "bottom-right corner must be literal #AEB6BC");
    }

    @Test
    void darkModelStaysVisibleAgainstStudioBackground() {
        // Near-black stainless (0x101014, metallic 220, roughness 60): the three
        // visible faces (top + both sides) must each read as a distinct shade.
        // Sampling uses eroded geometry interiors only, so the ground shadow and
        // AA edge blends cannot manufacture extra "colours". Under the old
        // 3-light shading the two side faces were ~0.1 apart in luminance
        // (top 23.3 / sides 11.3 / 11.2) and this test failed; the strengthened
        // lighting separates them to 43.3 / 21.3 / 10.3. Every pair must differ
        // by at least 6 luminance levels.
        CustomModelAst darkBox = boxWithPbrColour(0x101014, 220, 60);
        int[] img = ModelPreviewRenderer.render(darkBox);
        assertEquals(0xFFD6DBDF, img[0], "corner must be the literal opaque studio background");
        int geometry = geometryInteriorCount(img);
        assertTrue(geometry > 5_000,
                "dark model geometry interiors must be large, fg=" + geometry);
        List<DominantColour> faces = dominantInteriorGeometryColours(img, 3);
        assertEquals(3, faces.size(), "three visible face colours expected");
        for (DominantColour face : faces) {
            assertTrue(face.count() > 1_000,
                    "each face interior must be a large flat area, face=" + face);
            assertTrue(luminance(face.rgb()) < luminance(0xFFD6DBDF) - 40,
                    "each face must stay clearly darker than the studio background, lum="
                            + luminance(face.rgb()));
        }
        double[] lums = faces.stream().mapToDouble(c -> luminance(c.rgb())).toArray();
        for (int i = 0; i < lums.length; i++) {
            for (int j = i + 1; j < lums.length; j++) {
                assertTrue(Math.abs(lums[i] - lums[j]) >= 6.0,
                        "every pair of visible faces must differ in luminance by >=6 levels, lums="
                                + java.util.Arrays.toString(lums));
            }
        }
    }

    @Test
    void groundShadowDarkensBackgroundOutsideGeometry() {
        // The soft ground shadow is a proportional darkening of the background,
        // visible beyond the box silhouette. Eroded shadow-like interior pixels
        // prove a real shadow area exists (a 1px AA band erodes to ~0), while
        // geometry-dark pixels are excluded by the >0.55 factor bound.
        CustomModelAst darkBox = boxWithPbrColour(0x101014, 220, 60);
        int[] img = ModelPreviewRenderer.render(darkBox);
        int shadow = shadowInteriorCount(img);
        assertTrue(shadow > 100,
                "soft ground shadow must exist beyond AA edges, shadowInterior=" + shadow);
        // Outside the shadow/geometry area the background must be untouched:
        // the top rows are pure gradient and all corners are the literal colours.
        for (int y = 0; y < 10; y++) {
            int bg = expectedBg(y);
            for (int x = 0; x < 384; x++) {
                assertEquals(bg, img[y * 384 + x], "top rows outside shadow must be pure background");
            }
        }
        assertEquals(0xFFD6DBDF, img[0]);
        assertEquals(0xFFD6DBDF, img[383]);
        assertEquals(0xFFAEB6BC, img[(384 - 1) * 384 + 383]);
    }

    @Test
    void whiteMaterialDoesNotBlowOutToSaturatedWhite() {
        // White dielectric at high/mid roughness: diffuse shade must stay below
        // blow-out (max shade <= ~0.94) so no wide face saturates to 255,255,255,
        // while the three faces still keep clear luminance separation.
        for (int roughness : new int[] {255, 128}) {
            int[] img = ModelPreviewRenderer.render(boxWithPbrColour(0xFFFFFF, 0, roughness));
            int saturated = 0;
            for (int px : img) {
                if ((px & 0xFFFFFF) == 0xFFFFFF) {
                    saturated++;
                }
            }
            List<DominantColour> faces = dominantNonBackgroundColours(img, 3);
            assertEquals(0, saturated,
                    "white dielectric roughness=" + roughness + " must have no saturated pixels");
            assertEquals(3, faces.size(), "three visible white face colours expected");
            double[] lums = faces.stream().mapToDouble(c -> luminance(c.rgb())).toArray();
            for (int i = 0; i < lums.length; i++) {
                assertTrue(faces.get(i).count() > 1_000, "white face interior must be large: " + faces.get(i));
                for (int j = i + 1; j < lums.length; j++) {
                    assertTrue(Math.abs(lums[i] - lums[j]) >= 10.0,
                            "white faces must keep luminance separation (no blow-out flattening), lums="
                                    + java.util.Arrays.toString(lums));
                }
            }
        }
    }

    private static CustomModelAst boxWithPbrColour(int colorRgb, int metallic, int roughness) {
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        AstTestFixtures.addBox(vertices, polygons, 0, 0, 0, 16, 16, 16, "mat");
        return CustomModelAst.of(
                new CustomModelAst.Footprint(1, 1), BlockResolution.R16,
                List.of(new CustomModelAst.Material("mat", colorRgb, metallic, roughness,
                        List.of(CustomModelAst.TextureOp.fill(colorRgb)))),
                vertices, polygons);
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
        // Averages over geometry-dark pixels only (shadow gradient excluded).
        long redR = 0, redB = 0, blueR = 0, blueB = 0;
        long redN = 0, blueN = 0;
        for (int y = 0; y < 384; y++) {
            int bg = expectedBg(y);
            for (int x = 0; x < 384; x++) {
                int px = red[y * 384 + x];
                if (isGeometryDark(px, bg)) {
                    redR += (px >>> 16) & 0xFF;
                    redB += px & 0xFF;
                    redN++;
                }
                int pb = blue[y * 384 + x];
                if (isGeometryDark(pb, bg)) {
                    blueR += (pb >>> 16) & 0xFF;
                    blueB += pb & 0xFF;
                    blueN++;
                }
            }
        }
        assertTrue(redN > 1_000 && blueN > 1_000, "both boxes must have geometry pixels");
        assertTrue(redR / redN > redB / redN, "red box should average red-dominant");
        assertTrue(blueB / blueN > blueR / blueN, "blue box should average blue-dominant");
    }

    @Test
    void metallicAloneChangesShadingAtFixedRoughness() {
        // Only metallic varies (0 vs 255); colour and roughness are fixed.
        // Metallic attenuates diffuse and strengthens the broad sheen, so the
        // sorted face luminances must shift by several levels on some face.
        int[] dielectric = ModelPreviewRenderer.render(boxWithPbrColour(0x505050, 0, 128));
        int[] metal = ModelPreviewRenderer.render(boxWithPbrColour(0x505050, 255, 128));
        assertFalse(java.util.Arrays.equals(dielectric, metal),
                "metallic alone must affect the preview shading");
        List<DominantColour> dFaces = dominantInteriorGeometryColours(dielectric, 3);
        List<DominantColour> mFaces = dominantInteriorGeometryColours(metal, 3);
        assertEquals(3, dFaces.size());
        assertEquals(3, mFaces.size());
        Set<Integer> dRgb = new HashSet<>();
        dFaces.forEach(f -> dRgb.add(f.rgb()));
        Set<Integer> mRgb = new HashSet<>();
        mFaces.forEach(f -> mRgb.add(f.rgb()));
        assertFalse(dRgb.equals(mRgb), "metallic alone must change the face colours");
        double[] dLums = sortedLuminances(dFaces);
        double[] mLums = sortedLuminances(mFaces);
        double maxDiff = 0.0;
        for (int i = 0; i < 3; i++) {
            maxDiff = Math.max(maxDiff, Math.abs(dLums[i] - mLums[i]));
        }
        assertTrue(maxDiff >= 5.0,
                "metallic alone must shift some face luminance by >=5 levels, maxDiff=" + maxDiff
                        + " dielectric=" + java.util.Arrays.toString(dLums)
                        + " metal=" + java.util.Arrays.toString(mLums));
    }

    @Test
    void roughnessAloneChangesMetallicSheenAtFixedMetallic() {
        // Only roughness varies (0 vs 255); colour and metallic are fixed at
        // full metal. Lower roughness must strengthen the broad metallic sheen,
        // brightening the most reflective (top) face by a clear margin.
        int[] shiny = ModelPreviewRenderer.render(boxWithPbrColour(0x404040, 255, 0));
        int[] rough = ModelPreviewRenderer.render(boxWithPbrColour(0x404040, 255, 255));
        assertFalse(java.util.Arrays.equals(shiny, rough),
                "roughness alone must affect the preview shading");
        List<DominantColour> sFaces = dominantInteriorGeometryColours(shiny, 3);
        List<DominantColour> rFaces = dominantInteriorGeometryColours(rough, 3);
        assertEquals(3, sFaces.size());
        assertEquals(3, rFaces.size());
        double sTop = sortedLuminances(sFaces)[2];
        double rTop = sortedLuminances(rFaces)[2];
        assertTrue(sTop - rTop >= 10.0,
                "lower roughness must brighten the sheen face by >=10 levels, shinyTop=" + sTop
                        + " roughTop=" + rTop);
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
        int redDominant = 0;
        int bright = 0;
        for (int y = 0; y < 384; y++) {
            int bg = expectedBg(y);
            for (int x = 0; x < 384; x++) {
                int px = img[y * 384 + x];
                if (px != bg) {
                    colours.add(px & 0xFFFFFF);
                }
                int r = (px >>> 16) & 0xFF, g = (px >>> 8) & 0xFF, b = px & 0xFF;
                // The neutral shadow/background gradient (max channel 223) can
                // never be red-dominant or reach 230 in every channel, so these
                // counts prove both checker cell colours appear as geometry.
                if (r > g + 40 && r > b + 40) {
                    redDominant++;
                }
                if (r >= 230 && g >= 230 && b >= 230) {
                    bright++;
                }
            }
        }
        assertTrue(colours.size() > 8, "checker texture should produce many shaded colours: " + colours.size());
        assertTrue(redDominant > 500, "red checker cells must be visible, red=" + redDominant);
        assertTrue(bright > 500, "white checker cells must be visible, bright=" + bright);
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
        int geometry = geometryInteriorCount(img);
        assertTrue(geometry > 1_000,
                "prism geometry interiors (shadow/AA excluded) must be visible, fg=" + geometry);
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
            int geometry = geometryInteriorCount(ModelPreviewRenderer.render(noisy));
            assertTrue(geometry > 1_000,
                    "noisy model geometry interiors (shadow/AA excluded) must be visible, fg=" + geometry);
        } catch (WorkerException e) {
            assertEquals(CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED, e.code());
        }
    }
}
