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

    /** Single-material 1x1 box with explicit emissive (B-268 7-arg Material) and effects. */
    private static CustomModelAst emissiveBox(int colorRgb, int emissive, List<CustomModelAst.Effect> effects) {
        CustomModelAst.Material material = new CustomModelAst.Material(
                "mat", colorRgb, 0, 200,
                List.of(CustomModelAst.TextureOp.fill(colorRgb)), emissive, null);
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        AstTestFixtures.addBox(vertices, polygons, 0, 0, 0, 16, 16, 16, "mat");
        return CustomModelAst.of(
                new CustomModelAst.Footprint(1, 1), BlockResolution.R16,
                List.of(material), vertices, polygons, effects);
    }

    /** Two side-by-side boxes (footprint 2x1), materials mata/matb with explicit emissive. */
    private static CustomModelAst twoMaterialBox(int emissiveA, int emissiveB, List<CustomModelAst.Effect> effects) {
        CustomModelAst.Material matA = new CustomModelAst.Material(
                "mata", 0xCC3333, 0, 200,
                List.of(CustomModelAst.TextureOp.fill(0xCC3333)), emissiveA, null);
        CustomModelAst.Material matB = new CustomModelAst.Material(
                "matb", 0x3333CC, 0, 200,
                List.of(CustomModelAst.TextureOp.fill(0x3333CC)), emissiveB, null);
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        AstTestFixtures.addBox(vertices, polygons, 0, 0, 0, 16, 16, 16, "mata");
        AstTestFixtures.addBox(vertices, polygons, 16, 0, 0, 32, 16, 16, "matb");
        return CustomModelAst.of(
                new CustomModelAst.Footprint(2, 1), BlockResolution.R16,
                List.of(matA, matB), vertices, polygons, effects);
    }

    private static int diffCount(int[] a, int[] b) {
        int count = 0;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) {
                count++;
            }
        }
        return count;
    }

    /** Mean luminance of {@code img} over pixels that are geometry-dark in {@code maskImg}. */
    private static double avgLuminanceOverGeometryDark(int[] img, int[] maskImg) {
        double sum = 0.0;
        int n = 0;
        for (int y = 0; y < 384; y++) {
            int bg = expectedBg(y);
            for (int x = 0; x < 384; x++) {
                int idx = y * 384 + x;
                if (isGeometryDark(maskImg[idx], bg)) {
                    sum += luminance(img[idx]);
                    n++;
                }
            }
        }
        assertTrue(n > 1_000, "geometry-dark mask must be large, n=" + n);
        return sum / n;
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

    @Test
    void emissive255IsBrighterThanEmissive0AndKeepsTexturePattern() {
        int[] img0 = ModelPreviewRenderer.render(emissiveBox(0x336699, 0, List.of()));
        int[] img255 = ModelPreviewRenderer.render(emissiveBox(0x336699, 255, List.of()));
        assertFalse(java.util.Arrays.equals(img0, img255), "emissive alone must change shading");
        assertTrue(diffCount(img0, img255) > 5_000,
                "emissive must change a large face area, diff=" + diffCount(img0, img255));
        double avg0 = avgLuminanceOverGeometryDark(img0, img0);
        double avg255 = avgLuminanceOverGeometryDark(img255, img0);
        assertTrue(avg255 - avg0 >= 15.0,
                "emissive255 faces must be clearly brighter over the same geometry, avg0=" + avg0
                        + " avg255=" + avg255);
        assertEquals(384 * 384, opaque(img255), "emissive render must stay fully opaque");

        // Texture pattern survives emission: checker cells still show both colours.
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        AstTestFixtures.addBox(vertices, polygons, 0, 0, 0, 16, 16, 16, "mat");
        CustomModelAst checker = CustomModelAst.of(
                new CustomModelAst.Footprint(1, 1), BlockResolution.R16,
                List.of(new CustomModelAst.Material("mat", 0xFFFFFF, 0, 255,
                        List.of(CustomModelAst.TextureOp.checker(0, 0, 15, 15, 4, 0xFF0000, 0xFFFFFF)),
                        255, null)),
                vertices, polygons);
        int[] imgTex = ModelPreviewRenderer.render(checker);
        Set<Integer> colours = new HashSet<>();
        int redDominant = 0;
        for (int y = 0; y < 384; y++) {
            int bg = expectedBg(y);
            for (int x = 0; x < 384; x++) {
                int px = imgTex[y * 384 + x];
                if (px != bg) {
                    colours.add(px & 0xFFFFFF);
                }
                int r = (px >>> 16) & 0xFF, g = (px >>> 8) & 0xFF, b = px & 0xFF;
                if (r > g + 40 && r > b + 40) {
                    redDominant++;
                }
            }
        }
        assertTrue(colours.size() > 8, "emissive checker must keep shaded variation: " + colours.size());
        assertTrue(redDominant > 500, "red checker cells must stay visible under emission, red=" + redDominant);
    }

    @Test
    void blinkOnOffMatchesEmissiveExtremesAtTicks() {
        // Period 20, duty 50%, phase 0: ON for ticks 0..9, OFF for ticks 10..19.
        CustomModelAst blinkAst = emissiveBox(0x336699, 255,
                List.of(new CustomModelAst.BlinkEffect(List.of("mat"), 20, 50, 0)));
        int[] on = ModelPreviewRenderer.renderAtTick(blinkAst, 0);
        int[] off = ModelPreviewRenderer.renderAtTick(blinkAst, 10);
        int[] onAgain = ModelPreviewRenderer.renderAtTick(blinkAst, 5);
        assertFalse(java.util.Arrays.equals(on, off), "BLINK ON and OFF ticks must differ");
        assertTrue(diffCount(on, off) > 1_000, "BLINK must change a large LED area, diff=" + diffCount(on, off));
        assertArrayEquals(ModelPreviewRenderer.render(emissiveBox(0x336699, 255, List.of())), on,
                "tick0 ON must equal the plain emissive255 render");
        assertArrayEquals(ModelPreviewRenderer.render(emissiveBox(0x336699, 0, List.of())), off,
                "OFF tick must equal the plain emissive0 render");
        assertArrayEquals(on, onAgain, "two ON ticks must be identical");
        assertArrayEquals(on, ModelPreviewRenderer.render(blinkAst), "render() must be tick 0");
    }

    @Test
    void blinkPhaseAndMultipleBlinksGatePerMaterialWithOrSemantics() {
        // mata: phase 10 (ON ticks 10..19); matb: phase 0 (ON ticks 0..9).
        CustomModelAst.BlinkEffect blinkA = new CustomModelAst.BlinkEffect(List.of("mata"), 20, 50, 10);
        CustomModelAst.BlinkEffect blinkB = new CustomModelAst.BlinkEffect(List.of("matb"), 20, 50, 0);
        CustomModelAst ast = twoMaterialBox(255, 255, List.of(blinkA, blinkB));
        int[] t0 = ModelPreviewRenderer.renderAtTick(ast, 0);
        int[] t10 = ModelPreviewRenderer.renderAtTick(ast, 10);
        int[] plainBothOn = ModelPreviewRenderer.render(twoMaterialBox(255, 255, List.of()));
        assertFalse(java.util.Arrays.equals(t0, t10), "opposite phases must swap at tick 10");
        assertTrue(diffCount(t0, t10) > 1_000, "phase swap must move a large area, diff=" + diffCount(t0, t10));
        assertFalse(java.util.Arrays.equals(t0, plainBothOn), "tick0 must have mata gated OFF");
        assertFalse(java.util.Arrays.equals(t10, plainBothOn), "tick10 must have matb gated OFF");

        // Two BLINKs referencing the same material: ON if any of them is ON.
        CustomModelAst.BlinkEffect blinkLate = new CustomModelAst.BlinkEffect(List.of("mat"), 20, 50, 10);
        CustomModelAst.BlinkEffect blinkEarly = new CustomModelAst.BlinkEffect(List.of("mat"), 20, 25, 5);
        CustomModelAst orAst = emissiveBox(0x336699, 255, List.of(blinkLate, blinkEarly));
        assertArrayEquals(ModelPreviewRenderer.render(emissiveBox(0x336699, 0, List.of())),
                ModelPreviewRenderer.renderAtTick(orAst, 0),
                "tick0: both BLINKs OFF -> emissive0");
        assertArrayEquals(ModelPreviewRenderer.render(emissiveBox(0x336699, 255, List.of())),
                ModelPreviewRenderer.renderAtTick(orAst, 6),
                "tick6: early BLINK ON -> emissive255");
        assertArrayEquals(ModelPreviewRenderer.render(emissiveBox(0x336699, 255, List.of())),
                ModelPreviewRenderer.renderAtTick(orAst, 12),
                "tick12: late BLINK ON -> emissive255");
    }

    @Test
    void glowHaloBrightensAnchorAreaWithWarmTint() {
        int[] plain = ModelPreviewRenderer.render(emissiveBox(0x334455, 0, List.of()));
        CustomModelAst glowAst = emissiveBox(0x334455, 0,
                List.of(new CustomModelAst.GlowEffect(8, 16, 8, 0xFFCC44, 3)));
        int[] glow = ModelPreviewRenderer.render(glowAst);
        assertFalse(java.util.Arrays.equals(plain, glow), "GLOW must change the image");
        assertTrue(diffCount(plain, glow) > 300, "halo must cover a clear area, diff=" + diffCount(plain, glow));
        double maxLumGain = 0.0;
        int warmPixels = 0;
        for (int i = 0; i < plain.length; i++) {
            double gain = luminance(glow[i]) - luminance(plain[i]);
            if (gain > maxLumGain) {
                maxLumGain = gain;
            }
            int dr = ((glow[i] >>> 16) & 0xFF) - ((plain[i] >>> 16) & 0xFF);
            int db = (glow[i] & 0xFF) - (plain[i] & 0xFF);
            if (dr >= 30 && dr - db >= 15) {
                warmPixels++;
            }
        }
        assertTrue(maxLumGain >= 25.0, "halo centre must brighten strongly, maxGain=" + maxLumGain);
        assertTrue(warmPixels > 100, "warm 0xFFCC44 halo tint must be visible, warm=" + warmPixels);
        assertArrayEquals(ModelPreviewRenderer.renderAtTick(glowAst, 0),
                ModelPreviewRenderer.renderAtTick(glowAst, 7), "GLOW halo is tick-invariant");

        // Anchor inside the mesh brightens the mesh surface too.
        int[] glowIn = ModelPreviewRenderer.render(emissiveBox(0x334455, 0,
                List.of(new CustomModelAst.GlowEffect(8, 8, 8, 0xFFCC44, 2))));
        assertTrue(diffCount(plain, glowIn) > 100,
                "in-mesh halo must also show, diff=" + diffCount(plain, glowIn));
    }

    @Test
    void particlesSparkleDeterministicallyAndDriftByTick() {
        int[] plain = ModelPreviewRenderer.render(emissiveBox(0x334455, 0, List.of()));
        CustomModelAst particleAst = emissiveBox(0x334455, 0,
                List.of(new CustomModelAst.ParticleEffect(8, 16, 8, "minecraft:flame", 32, 8, 20)));
        int[] t0 = ModelPreviewRenderer.renderAtTick(particleAst, 0);
        int[] t0again = ModelPreviewRenderer.renderAtTick(particleAst, 0);
        assertArrayEquals(t0, t0again, "same tick must render identical sparkles");
        assertFalse(java.util.Arrays.equals(plain, t0), "PARTICLE must change the image");
        assertTrue(diffCount(plain, t0) > 100, "sparkles must be visible, diff=" + diffCount(plain, t0));
        int[] t5 = ModelPreviewRenderer.renderAtTick(particleAst, 5);
        assertFalse(java.util.Arrays.equals(t0, t5), "particle phase must drift sparkles by tick 5");
        assertEquals(384 * 384, opaque(t0), "particles must keep alpha 255");
    }

    @Test
    void allNineParticleIdsRenderWithoutException() {
        int[] plain = ModelPreviewRenderer.render(emissiveBox(0x334455, 0, List.of()));
        String[] ids = {
            "minecraft:flame", "minecraft:crit", "minecraft:happy_villager",
            "minecraft:heart", "minecraft:glow", "minecraft:dust",
            "minecraft:smoke", "minecraft:note", "minecraft:end_rod"
        };
        for (String id : ids) {
            CustomModelAst ast = emissiveBox(0x334455, 0,
                    List.of(new CustomModelAst.ParticleEffect(8, 16, 8, id, 24, 6, 20)));
            int[] img = ModelPreviewRenderer.render(ast);
            assertEquals(384 * 384, img.length, "particle " + id + " must render 384x384");
            assertEquals(384 * 384, opaque(img), "particle " + id + " must stay opaque");
            assertTrue(diffCount(plain, img) > 50,
                    "particle " + id + " must draw visible sparkles, diff=" + diffCount(plain, img));
        }
    }

    /** Christmas-tree mesh (trunk/foliage/LEDs/star) with wearable effects. */
    private static CustomModelAst treeAst(List<CustomModelAst.Effect> effects) {
        CustomModelAst.Material trunk = new CustomModelAst.Material(
                "trunk", 0x6B4A2F, 0, 220, List.of(CustomModelAst.TextureOp.fill(0x6B4A2F)), 0, null);
        CustomModelAst.Material leaves = new CustomModelAst.Material(
                "leaves", 0x2E7D32, 0, 200, List.of(CustomModelAst.TextureOp.fill(0x2E7D32)), 24, null);
        CustomModelAst.Material ledRed = new CustomModelAst.Material(
                "ledred", 0xFF2222, 0, 128, List.of(CustomModelAst.TextureOp.fill(0xFF2222)), 255, null);
        CustomModelAst.Material ledGold = new CustomModelAst.Material(
                "ledgold", 0xFFC933, 0, 128, List.of(CustomModelAst.TextureOp.fill(0xFFC933)), 255, null);
        CustomModelAst.Material star = new CustomModelAst.Material(
                "star", 0xFFE9A8, 0, 128, List.of(CustomModelAst.TextureOp.fill(0xFFE9A8)),
                255, "fugu_raid:t5_abyssal_lens");
        List<CustomModelAst.Material> materials = List.of(trunk, leaves, ledRed, ledGold, star);
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        AstTestFixtures.addBox(vertices, polygons, 12, 0, 12, 20, 12, 20, "trunk");
        AstTestFixtures.addBox(vertices, polygons, 4, 12, 4, 28, 24, 28, "leaves");
        AstTestFixtures.addBox(vertices, polygons, 8, 24, 8, 24, 36, 24, "leaves");
        AstTestFixtures.addBox(vertices, polygons, 12, 36, 12, 20, 48, 20, "leaves");
        AstTestFixtures.addBox(vertices, polygons, 14, 48, 14, 18, 53, 18, "star");
        AstTestFixtures.addBox(vertices, polygons, 4, 16, 10, 6, 18, 12, "ledred");
        AstTestFixtures.addBox(vertices, polygons, 26, 16, 20, 28, 18, 22, "ledgold");
        AstTestFixtures.addBox(vertices, polygons, 8, 28, 8, 10, 30, 10, "ledgold");
        AstTestFixtures.addBox(vertices, polygons, 22, 28, 22, 24, 30, 24, "ledred");
        AstTestFixtures.addBox(vertices, polygons, 12, 40, 12, 14, 42, 14, "ledred");
        AstTestFixtures.addBox(vertices, polygons, 18, 40, 18, 20, 42, 20, "ledgold");
        AstTestFixtures.addBox(vertices, polygons, 10, 20, 26, 12, 22, 28, "ledgold");
        AstTestFixtures.addBox(vertices, polygons, 20, 20, 4, 22, 22, 6, "ledred");
        return CustomModelAst.of(
                new CustomModelAst.Footprint(2, 2), BlockResolution.R16, materials, vertices, polygons, effects);
    }

    @Test
    void treeFixtureWithAllEffectsStaysInBudgetAndIsDeterministic() {
        List<CustomModelAst.Effect> effects = List.of(
                new CustomModelAst.BlinkEffect(List.of("ledred", "ledgold"), 20, 50, 0),
                new CustomModelAst.GlowEffect(16, 53, 16, 0xFFDD88, 6),
                new CustomModelAst.ParticleEffect(16, 52, 16, "minecraft:end_rod", 16, 8, 20),
                new CustomModelAst.ParticleEffect(8, 20, 8, "minecraft:flame", 12, 6, 20));
        CustomModelAst tree = treeAst(effects);
        CustomModelAst treePlain = treeAst(List.of());

        int[] img = ModelPreviewRenderer.render(tree);
        assertEquals(384 * 384, img.length);
        assertEquals(384 * 384, opaque(img), "tree fixture must be fully opaque");
        assertArrayEquals(img, ModelPreviewRenderer.renderAtTick(tree, 0), "render() must be tick 0");
        assertArrayEquals(img, ModelPreviewRenderer.render(tree), "tree render must be deterministic");
        assertFalse(java.util.Arrays.equals(img, ModelPreviewRenderer.renderAtTick(tree, 10)),
                "tree BLINK/particle tick 10 must differ from tick 0");
        assertFalse(java.util.Arrays.equals(img, ModelPreviewRenderer.render(treePlain)),
                "tree effects must change the plain tree image");
        byte[] png = ModelPreviewRenderer.renderToPng(tree);
        assertTrue(png.length <= CustomBlockContract.MAX_PNG_BYTES,
                "tree PNG must fit the 65536 budget: " + png.length);
        var decoded = DeterministicPngCodec.decode(png);
        assertArrayEquals(img, decoded.argb(), "tree PNG round trip must be lossless");
    }

    @Test
    void negativeTickIsRejectedAndInvalidAstStillFailsAtTick() {
        CustomModelAst valid = emissiveBox(0x336699, 255, List.of());
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ModelPreviewRenderer.renderAtTick(valid, -1));
        assertEquals("tick must be >= 0", ex.getMessage(), "negative tick message must be fixed");
        assertThrows(IllegalArgumentException.class,
                () -> ModelPreviewRenderer.renderAtTick(valid, -100));

        WorkerException nullEx = assertThrows(WorkerException.class,
                () -> ModelPreviewRenderer.renderAtTick(null, 0));
        assertEquals(CustomBlockErrorCode.MODEL_AST_INVALID, nullEx.code());

        List<CustomModelAst.Vertex> vertices = List.of(
                new CustomModelAst.Vertex(0, 0, 0),
                new CustomModelAst.Vertex(8, 0, 0),
                new CustomModelAst.Vertex(16, 0, 0));
        CustomModelAst bad = CustomModelAst.of(
                new CustomModelAst.Footprint(1, 1), BlockResolution.R16,
                List.of(new CustomModelAst.Material("mat", 0x808080, 0, 128, List.of(), 255, null)),
                vertices,
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "mat")));
        WorkerException badEx = assertThrows(WorkerException.class,
                () -> ModelPreviewRenderer.renderAtTick(bad, 3));
        assertEquals(CustomBlockErrorCode.MODEL_AST_INVALID, badEx.code());
    }

    @Test
    void emissiveWhiteWithGlowAndParticlesClampsToOpaqueSafePixels() {
        CustomModelAst ast = emissiveBox(0xFFFFFF, 255, List.of(
                new CustomModelAst.GlowEffect(8, 16, 8, 0xFFFFFF, 8),
                new CustomModelAst.ParticleEffect(8, 20, 8, "minecraft:crit", 16, 6, 20)));
        int[] img = ModelPreviewRenderer.render(ast);
        assertEquals(384 * 384, opaque(img), "saturated effects must keep alpha 255");
        for (int px : img) {
            int r = (px >>> 16) & 0xFF;
            int g = (px >>> 8) & 0xFF;
            int b = px & 0xFF;
            assertTrue(r >= 0 && r <= 255 && g >= 0 && g <= 255 && b >= 0 && b <= 255,
                    "channels must stay clamped to 0..255");
        }
        try {
            byte[] png = ModelPreviewRenderer.renderToPng(ast);
            assertTrue(png.length <= CustomBlockContract.MAX_PNG_BYTES,
                    "successful encode must respect the budget: " + png.length);
        } catch (WorkerException e) {
            assertEquals(CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED, e.code());
        }
    }

    private static int countWhere(int[] img, java.util.function.IntPredicate keep) {
        int count = 0;
        for (int px : img) {
            if (keep.test(px)) {
                count++;
            }
        }
        return count;
    }

    private static int saturatedWhiteCount(int[] img) {
        return countWhere(img, px -> ((px >>> 16) & 0xFF) >= 250
                && ((px >>> 8) & 0xFF) >= 250 && (px & 0xFF) >= 250);
    }

    @Test
    void packOpaqueRgbScalesOverRangeHighlightPreservingHue() {
        // B-268b §2.2: over-range highlights scale the whole RGB triple so the
        // max channel is 255, instead of clamping each channel independently
        // (which maps e.g. (414,378,274) to white and (600,480,120) to
        // (255,255,120), destroying the highlight hue).
        assertEquals(0xFF336699, ModelPreviewRenderer.packOpaqueRgb(51, 102, 153),
                "in-range colour must pass through unchanged");
        assertEquals(0xFFFFCC33, ModelPreviewRenderer.packOpaqueRgb(600, 480, 120),
                "yellow highlight must scale to (255,204,51), keeping B low");
        assertEquals(0xFFFF291F, ModelPreviewRenderer.packOpaqueRgb(500, 80, 60),
                "red highlight must scale to (255,41,31)");
        assertEquals(0xFF1FFF33, ModelPreviewRenderer.packOpaqueRgb(60, 500, 100),
                "green highlight must scale to (31,255,51)");
        assertEquals(0xFFFFE9A9, ModelPreviewRenderer.packOpaqueRgb(414, 378, 274),
                "pale-star sum that clamped to white must scale to (255,233,169)");
        assertEquals(0xFFFFFFFF, ModelPreviewRenderer.packOpaqueRgb(400, 400, 400),
                "neutral white must stay white");
        assertEquals(0xFFFFFFFF, ModelPreviewRenderer.packOpaqueRgb(255, 255, 255));
        assertEquals(0xFF000000, ModelPreviewRenderer.packOpaqueRgb(0, 0, 0));
        assertTrue(ModelPreviewRenderer.BLOOM_STRENGTH >= 0.30
                        && ModelPreviewRenderer.BLOOM_STRENGTH <= 0.35,
                "B-268b bloom strength must be lowered from 0.50 into 0.30..0.35: "
                        + ModelPreviewRenderer.BLOOM_STRENGTH);
    }

    @Test
    void saturatedYellowEmissiveUnderStackedGlowAndParticlesKeepsHue() {
        // High-tree regression: dense emissive yellow + 6 stacked GLOWs +
        // particles used to additively clamp to white, losing star/LED colour.
        List<CustomModelAst.Effect> effects = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            effects.add(new CustomModelAst.GlowEffect(8, 16, 8, 0xFFDD00, 4));
        }
        effects.add(new CustomModelAst.ParticleEffect(8, 16, 8, "minecraft:note", 16, 6, 20));
        int[] plain = ModelPreviewRenderer.render(emissiveBox(0xFFCC00, 255, List.of()));
        int[] img = ModelPreviewRenderer.render(emissiveBox(0xFFCC00, 255, effects));
        assertEquals(384 * 384, opaque(img), "stacked glow must keep alpha 255");
        assertTrue(diffCount(plain, img) > 1_000,
                "bloom/GLOW/particles must still visibly brighten, diff=" + diffCount(plain, img));
        int yellow = countWhere(img, px -> {
            int r = (px >>> 16) & 0xFF, g = (px >>> 8) & 0xFF, b = px & 0xFF;
            return r >= 180 && g >= 140 && r - b >= 80 && g - b >= 60;
        });
        int white = saturatedWhiteCount(img);
        assertTrue(yellow > 500, "yellow highlights must keep hue (high R/G, low B), yellow=" + yellow);
        assertTrue(white < yellow / 10,
                "yellow must not blow out to saturated white, white=" + white + " yellow=" + yellow);
    }

    @Test
    void saturatedRedAndGreenEmissiveUnderBloomAndGlowKeepDominance() {
        List<CustomModelAst.Effect> redEffects = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            redEffects.add(new CustomModelAst.GlowEffect(8, 16, 8, 0xFF2222, 5));
        }
        redEffects.add(new CustomModelAst.ParticleEffect(8, 16, 8, "minecraft:flame", 16, 6, 20));
        int[] redImg = ModelPreviewRenderer.render(emissiveBox(0xE62222, 255, redEffects));
        int red = countWhere(redImg, px -> {
            int r = (px >>> 16) & 0xFF, g = (px >>> 8) & 0xFF, b = px & 0xFF;
            return r > g + 40 && r > b + 40;
        });
        assertTrue(red > 500, "red highlights must stay red-dominant under bloom/GLOW, red=" + red);
        assertTrue(saturatedWhiteCount(redImg) < red / 10,
                "red must not blow out to white, white=" + saturatedWhiteCount(redImg) + " red=" + red);

        List<CustomModelAst.Effect> greenEffects = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            greenEffects.add(new CustomModelAst.GlowEffect(8, 16, 8, 0x44FF44, 5));
        }
        greenEffects.add(new CustomModelAst.ParticleEffect(8, 16, 8, "minecraft:happy_villager", 16, 6, 20));
        int[] greenImg = ModelPreviewRenderer.render(emissiveBox(0x22AA22, 255, greenEffects));
        int green = countWhere(greenImg, px -> {
            int r = (px >>> 16) & 0xFF, g = (px >>> 8) & 0xFF, b = px & 0xFF;
            return g > r + 40 && g > b + 40;
        });
        assertTrue(green > 500, "green highlights must stay green-dominant under bloom/GLOW, green=" + green);
        assertTrue(saturatedWhiteCount(greenImg) < green / 10,
                "green must not blow out to white, white=" + saturatedWhiteCount(greenImg) + " green=" + green);
        assertEquals(384 * 384, opaque(redImg));
        assertEquals(384 * 384, opaque(greenImg));
    }

    /** High-entropy R64 NOISE box whose SS=2 PNG exceeds the real byte budget. */
    private static CustomModelAst noisyBoxAst(List<CustomModelAst.Effect> effects) {
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        AstTestFixtures.addBox(vertices, polygons, 0, 0, 0, 64, 64, 32, "mat");
        return CustomModelAst.of(
                new CustomModelAst.Footprint(4, 2), BlockResolution.R64,
                List.of(new CustomModelAst.Material("mat", 0x808080, 0, 255,
                        List.of(CustomModelAst.TextureOp.fill(0x808080),
                                CustomModelAst.TextureOp.noise(0, 0, 63, 63, 4242L, 0xC0C0C0)),
                        0, null)),
                vertices, polygons, effects);
    }

    @Test
    void renderToPngFallsBackToSs1WhenSs2ExceedsRealBudget() {
        // High-entropy R64 NOISE box: SS=2 encode exceeds 65536B, SS=1 fits.
        CustomModelAst noisy = noisyBoxAst(List.of());
        byte[] ss2Png = DeterministicPngCodec.encode(ModelPreviewRenderer.render(noisy), 384, 384);
        assertTrue(ss2Png.length > CustomBlockContract.MAX_PNG_BYTES,
                "fixture must exceed the budget at SS=2: " + ss2Png.length);
        byte[] png = ModelPreviewRenderer.renderToPng(noisy);
        assertTrue(png.length <= CustomBlockContract.MAX_PNG_BYTES,
                "fallback PNG must fit the budget: " + png.length);
        int[] ss1 = ModelPreviewRenderer.renderInternal(noisy, 0, 1);
        assertArrayEquals(ss1, DeterministicPngCodec.decode(png).argb(),
                "fallback must be the lossless SS=1 render");
        assertArrayEquals(png, ModelPreviewRenderer.renderToPng(noisy), "fallback bytes must be deterministic");
        assertEquals(384 * 384, opaque(ss1), "SS=1 fallback must stay fully opaque");
        // Public render paths are unaffected by the fallback (always SS=2).
        assertArrayEquals(ModelPreviewRenderer.render(noisy), ModelPreviewRenderer.renderAtTick(noisy, 0));
    }

    @Test
    void renderToPngWithReducedBudgetFallsBackDeterministically() {
        CustomModelAst tree = treeAst(List.of(
                new CustomModelAst.BlinkEffect(List.of("ledred", "ledgold"), 20, 50, 0),
                new CustomModelAst.GlowEffect(16, 53, 16, 0xFFDD88, 6),
                new CustomModelAst.ParticleEffect(16, 52, 16, "minecraft:end_rod", 16, 8, 20)));
        byte[] full = ModelPreviewRenderer.renderToPng(tree);
        int reducedBudget = full.length - 1;
        assertTrue(reducedBudget > 1024, "tree PNG must be comfortably above 1KiB: " + full.length);
        byte[] fallback = ModelPreviewRenderer.renderToPngWithBudget(tree, reducedBudget);
        assertTrue(fallback.length <= reducedBudget,
                "reduced-budget encode must fit: " + fallback.length + " <= " + reducedBudget);
        assertTrue(fallback.length < full.length, "fallback PNG must be smaller than the SS=2 PNG");
        var decoded = DeterministicPngCodec.decode(fallback);
        assertEquals(384, decoded.width());
        assertEquals(384, decoded.height());
        assertEquals(384 * 384, opaque(decoded.argb()), "fallback pixels must stay opaque");
        assertFalse(java.util.Arrays.equals(ModelPreviewRenderer.render(tree), decoded.argb()),
                "fallback pixels must differ from the SS=2 render (SS=1 or quantized)");
        assertArrayEquals(fallback, ModelPreviewRenderer.renderToPngWithBudget(tree, reducedBudget),
                "reduced-budget fallback must be deterministic");
        // Impossible budget still fails explicitly (encodeChecked semantics preserved).
        WorkerException ex = assertThrows(WorkerException.class,
                () -> ModelPreviewRenderer.renderToPngWithBudget(tree, 64));
        assertEquals(CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED, ex.code());
    }

    @Test
    void quantizeRgbMasksLowBitsAndKeepsAlpha() {
        int[] px = {0xFF123456, 0x7FABCDEF, 0x00000000, 0xFFFFFFFF};
        int[] q1 = ModelPreviewRenderer.quantizeRgb(px, 1);
        assertEquals(0xFF123456, q1[0], "even low bits unchanged at drop=1");
        assertEquals(0xFFAACCEE, q1[1], "drop=1 clears LSBs and forces alpha 255");
        assertEquals(0xFF000000, q1[2]);
        int[] q4 = ModelPreviewRenderer.quantizeRgb(px, 4);
        assertEquals(0xFF103050, q4[0], "drop=4 keeps only high nibbles");
        int[] q7 = ModelPreviewRenderer.quantizeRgb(px, 7);
        assertEquals(0xFF000000, q7[0], "drop=7 keeps only top bits (0x12/0x34/0x56 all < 0x80)");
        assertEquals(0xFF808080, q7[3], "drop=7 keeps only top bit per channel (white -> 0x80 each)");
        for (int v : q7) {
            assertEquals(0xFF, v >>> 24, "alpha must stay 255 after quantization");
            assertEquals(0, ((v >>> 16) & 0xFF) & 0x7F, "R must be 0x00 or 0x80 at drop=7");
            assertEquals(0, ((v >>> 8) & 0xFF) & 0x7F, "G must be 0x00 or 0x80 at drop=7");
            assertEquals(0, (v & 0xFF) & 0x7F, "B must be 0x00 or 0x80 at drop=7");
        }
        // SS=1 internal render is a valid full-size opaque image.
        int[] ss1 = ModelPreviewRenderer.renderInternal(emissiveBox(0x336699, 0, List.of()), 0, 1);
        assertEquals(384 * 384, ss1.length);
        assertEquals(384 * 384, opaque(ss1));
        assertThrows(IllegalArgumentException.class,
                () -> ModelPreviewRenderer.renderInternal(emissiveBox(0x336699, 0, List.of()), 0, 3));
    }

    /** Emissive box drawn first, then fully covered by a larger non-emissive front plate. */
    private static CustomModelAst occludedEmissiveAst(int emissive) {
        CustomModelAst.Material glowMat = new CustomModelAst.Material(
                "glowmat", 0xFF2222, 0, 200,
                List.of(CustomModelAst.TextureOp.fill(0xFF2222)), emissive, null);
        CustomModelAst.Material plateMat = new CustomModelAst.Material(
                "plate", 0x334455, 0, 200,
                List.of(CustomModelAst.TextureOp.fill(0x334455)), 0, null);
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        AstTestFixtures.addBox(vertices, polygons, 10, 10, 10, 22, 22, 22, "glowmat");
        AstTestFixtures.addBox(vertices, polygons, 0, 0, 0, 32, 32, 6, "plate");
        return CustomModelAst.of(
                new CustomModelAst.Footprint(2, 2), BlockResolution.R16,
                List.of(glowMat, plateMat), vertices, polygons);
    }

    @Test
    void bloomDoesNotLeakThroughCoveringOccluder() {
        int[] emissiveBehind = ModelPreviewRenderer.render(occludedEmissiveAst(255));
        int[] darkBehind = ModelPreviewRenderer.render(occludedEmissiveAst(0));
        assertTrue(geometryInteriorCount(emissiveBehind) > 1_000,
                "occluder plate must actually render, fg=" + geometryInteriorCount(emissiveBehind));
        assertArrayEquals(darkBehind, emissiveBehind,
                "fully occluded emissive must not bloom through the front plate");
    }

    @Test
    void blinkOddPeriodDutyBoundaryTicks() {
        // period=36, duty=60: ON iff pos*100 < 2160, i.e. pos 0..21 ON, 22..35 OFF.
        CustomModelAst ast = emissiveBox(0x336699, 255,
                List.of(new CustomModelAst.BlinkEffect(List.of("mat"), 36, 60, 0)));
        int[] plain255 = ModelPreviewRenderer.render(emissiveBox(0x336699, 255, List.of()));
        int[] plain0 = ModelPreviewRenderer.render(emissiveBox(0x336699, 0, List.of()));
        assertArrayEquals(plain255, ModelPreviewRenderer.renderAtTick(ast, 21), "tick21 (pos21) must be ON");
        assertArrayEquals(plain0, ModelPreviewRenderer.renderAtTick(ast, 22), "tick22 (pos22) must be OFF");
        assertArrayEquals(plain0, ModelPreviewRenderer.renderAtTick(ast, 35), "tick35 must be OFF");
        assertArrayEquals(plain255, ModelPreviewRenderer.renderAtTick(ast, 36), "tick36 wraps to pos0 ON");
        assertArrayEquals(plain255, ModelPreviewRenderer.renderAtTick(ast, 57), "tick57 (pos21) must be ON");
        assertArrayEquals(plain0, ModelPreviewRenderer.renderAtTick(ast, 58), "tick58 (pos22) must be OFF");

        // Phase wrap: phase=30 -> ON window covers ticks 30..51 (mod 36), incl. tick 0 (pos6).
        CustomModelAst phased = emissiveBox(0x336699, 255,
                List.of(new CustomModelAst.BlinkEffect(List.of("mat"), 36, 60, 30)));
        assertArrayEquals(plain255, ModelPreviewRenderer.renderAtTick(phased, 0), "tick0 pos6 must be ON (wrap)");
        assertArrayEquals(plain255, ModelPreviewRenderer.renderAtTick(phased, 15), "tick15 pos21 must be ON");
        assertArrayEquals(plain0, ModelPreviewRenderer.renderAtTick(phased, 16), "tick16 pos22 must be OFF");
        assertArrayEquals(plain255, ModelPreviewRenderer.renderAtTick(phased, 51), "tick51 pos21 must be ON");
        assertArrayEquals(plain0, ModelPreviewRenderer.renderAtTick(phased, 52), "tick52 pos22 must be OFF");
    }

    @Test
    void ss1FallbackWithGlowAndParticlesStaysInBudgetAndDeterministic() {
        CustomModelAst ast = noisyBoxAst(List.of(
                new CustomModelAst.GlowEffect(32, 64, 16, 0xFFDD88, 8),
                new CustomModelAst.ParticleEffect(32, 64, 16, "minecraft:end_rod", 24, 10, 20)));
        byte[] ss2Png = DeterministicPngCodec.encode(ModelPreviewRenderer.render(ast), 384, 384);
        assertTrue(ss2Png.length > CustomBlockContract.MAX_PNG_BYTES,
                "fixture must exceed the budget at SS=2: " + ss2Png.length);
        byte[] png = ModelPreviewRenderer.renderToPng(ast);
        assertTrue(png.length <= CustomBlockContract.MAX_PNG_BYTES,
                "SS=1 fallback with effects must fit: " + png.length);
        int[] ss1 = ModelPreviewRenderer.renderInternal(ast, 0, 1);
        assertArrayEquals(ss1, DeterministicPngCodec.decode(png).argb(),
                "fallback must be the lossless SS=1 render (effects at SS-scaled radii)");
        assertArrayEquals(png, ModelPreviewRenderer.renderToPng(ast), "fallback bytes must be deterministic");
        assertEquals(384 * 384, opaque(DeterministicPngCodec.decode(png).argb()));
    }

    @Test
    void ss1ParticleAndGlowRadiiMatchSs2OutputSize() {
        // Output-space effect footprint must be comparable at SS=1 and SS=2:
        // fixed SS=2 pixel constants scaled by ss/2 (pre-fix SS=1 particles
        // measured ~1.5x the SS=2 changed-pixel count).
        CustomModelAst plain = emissiveBox(0x334455, 0, List.of());
        CustomModelAst particles = emissiveBox(0x334455, 0,
                List.of(new CustomModelAst.ParticleEffect(8, 16, 8, "minecraft:flame", 24, 6, 20)));
        int ss2Diff = diffCount(ModelPreviewRenderer.render(plain), ModelPreviewRenderer.render(particles));
        int ss1Diff = diffCount(ModelPreviewRenderer.renderInternal(plain, 0, 1),
                ModelPreviewRenderer.renderInternal(particles, 0, 1));
        assertTrue(ss2Diff > 100, "SS=2 sparkles must be visible, diff=" + ss2Diff);
        assertTrue(ss1Diff > ss2Diff * 2 / 3 && ss1Diff < ss2Diff * 5 / 4,
                "SS=1 sparkle footprint must match SS=2 output size, ss2=" + ss2Diff + " ss1=" + ss1Diff);

        CustomModelAst glow = emissiveBox(0x334455, 0,
                List.of(new CustomModelAst.GlowEffect(8, 16, 8, 0xFFCC44, 3)));
        int ss2Glow = diffCount(ModelPreviewRenderer.render(plain), ModelPreviewRenderer.render(glow));
        int ss1Glow = diffCount(ModelPreviewRenderer.renderInternal(plain, 0, 1),
                ModelPreviewRenderer.renderInternal(glow, 0, 1));
        assertTrue(ss2Glow > 1_000, "SS=2 halo must be visible, diff=" + ss2Glow);
        assertTrue(ss1Glow > ss2Glow / 2 && ss1Glow < ss2Glow * 3 / 2,
                "SS=1 halo footprint must match SS=2 output size, ss2=" + ss2Glow + " ss1=" + ss1Glow);
    }

    // ---- B-268c: crease-angle smooth shading ----

    /** Ring points (x,z) around centre (8,8) at model height {@code y}. */
    private static List<int[]> ringPoints(double radius, int y, int sides) {
        List<int[]> points = new ArrayList<>();
        for (int i = 0; i < sides; i++) {
            double angle = 2.0 * Math.PI * i / sides;
            points.add(new int[] {
                (int) Math.round(8.0 + radius * Math.cos(angle)),
                y,
                (int) Math.round(8.0 + radius * Math.sin(angle))
            });
        }
        return points;
    }

    /**
     * Open frustum (bottom radius 7 at y=2, top radius 3 at y=14) in a 1x1
     * footprint. With {@code sharedVertices} the ring vertices are shared by
     * neighbouring side quads; otherwise every quad owns duplicated vertices
     * at identical positions, which reproduces legacy flat shading as a
     * control (same geometry/camera, only vertex sharing differs).
     */
    private static CustomModelAst frustumAst(int sides, boolean sharedVertices) {
        List<int[]> bottom = ringPoints(7.0, 2, sides);
        List<int[]> top = ringPoints(3.0, 14, sides);
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        if (sharedVertices) {
            for (int[] p : bottom) {
                vertices.add(new CustomModelAst.Vertex(p[0], p[1], p[2]));
            }
            for (int[] p : top) {
                vertices.add(new CustomModelAst.Vertex(p[0], p[1], p[2]));
            }
            for (int i = 0; i < sides; i++) {
                int next = (i + 1) % sides;
                polygons.add(new CustomModelAst.Polygon(
                        List.of(i, next, sides + next, sides + i), "mat"));
            }
        } else {
            for (int i = 0; i < sides; i++) {
                int next = (i + 1) % sides;
                int base = vertices.size();
                for (int[] p : List.of(bottom.get(i), bottom.get(next), top.get(next), top.get(i))) {
                    vertices.add(new CustomModelAst.Vertex(p[0], p[1], p[2]));
                }
                polygons.add(new CustomModelAst.Polygon(
                        List.of(base, base + 1, base + 2, base + 3), "mat"));
            }
        }
        return CustomModelAst.of(
                new CustomModelAst.Footprint(1, 1), BlockResolution.R16,
                List.of(new CustomModelAst.Material("mat", 0x606060, 0, 255,
                        List.of(CustomModelAst.TextureOp.fill(0x606060)))),
                vertices, polygons);
    }

    /**
     * Distinct exact colours among geometry interiors whose four direct
     * neighbours share the identical RGB ("plateau" pixels). This excludes
     * the 1px AA/blend lines on facet boundaries (their neighbours differ),
     * so a flat fixture counts only its solid facet colours while a smoothly
     * graded fixture still counts every shade band wide enough to have a
     * same-colour neighbourhood.
     */
    private static int distinctInteriorColours(int[] argb) {
        Set<Integer> colours = new HashSet<>();
        for (int y = 1; y < 383; y++) {
            for (int x = 1; x < 383; x++) {
                int px = argb[y * 384 + x];
                if (isGeometryInterior(argb, x, y)
                        && argb[y * 384 + x - 1] == px
                        && argb[y * 384 + x + 1] == px
                        && argb[(y - 1) * 384 + x] == px
                        && argb[(y + 1) * 384 + x] == px) {
                    colours.add(px & 0xFFFFFF);
                }
            }
        }
        return colours.size();
    }

    /**
     * {@code {pairs, largeJumps}} over horizontal neighbour pairs where both
     * pixels are geometry interiors; a large jump is a luminance step >= 8
     * (a facet boundary under flat shading, absent under smooth shading).
     */
    private static int[] horizontalJumpStats(int[] argb) {
        int pairs = 0;
        int large = 0;
        for (int y = 1; y < 383; y++) {
            for (int x = 1; x < 382; x++) {
                if (isGeometryInterior(argb, x, y) && isGeometryInterior(argb, x + 1, y)) {
                    pairs++;
                    if (Math.abs(luminance(argb[y * 384 + x + 1]) - luminance(argb[y * 384 + x])) >= 8.0) {
                        large++;
                    }
                }
            }
        }
        return new int[] {pairs, large};
    }

    @Test
    void sharedDecagonalFrustumShadesSmoothlyComparedToUnsharedFlatControl() {
        // 10 shared ring vertices: adjacent facet normals are ~30-36 degrees
        // apart (< 45 degree crease), so corner normals blend and shade must
        // vary continuously inside/between facets. The unshared control has
        // identical geometry but duplicated vertices, hence pure flat facets.
        CustomModelAst smoothAst = frustumAst(10, true);
        int[] smooth = ModelPreviewRenderer.render(smoothAst);
        int[] flat = ModelPreviewRenderer.render(frustumAst(10, false));
        assertArrayEquals(smooth, ModelPreviewRenderer.render(smoothAst),
                "smooth shading must be deterministic");
        assertEquals(384 * 384, opaque(smooth), "smooth render must stay fully opaque");
        byte[] png = ModelPreviewRenderer.renderToPng(smoothAst);
        assertTrue(png.length <= CustomBlockContract.MAX_PNG_BYTES,
                "smooth PNG must fit the budget: " + png.length);
        assertArrayEquals(smooth, DeterministicPngCodec.decode(png).argb(),
                "smooth PNG round trip must be lossless");

        int smoothDistinct = distinctInteriorColours(smooth);
        int flatDistinct = distinctInteriorColours(flat);
        assertTrue(flatDistinct >= 2 && flatDistinct <= 20,
                "flat control must have only a few solid facet colours: " + flatDistinct);
        assertTrue(smoothDistinct >= 20 && smoothDistinct > flatDistinct * 2,
                "smooth shading must grade inside facets, smooth=" + smoothDistinct
                        + " flat=" + flatDistinct);

        int[] smoothJumps = horizontalJumpStats(smooth);
        int[] flatJumps = horizontalJumpStats(flat);
        assertTrue(smoothJumps[0] > 1_000 && flatJumps[0] > 1_000,
                "both controls need many interior horizontal pairs: smooth=" + smoothJumps[0]
                        + " flat=" + flatJumps[0]);
        assertTrue(flatJumps[1] > 50,
                "flat control must actually show facet-boundary steps: " + flatJumps[1]);
        assertTrue(smoothJumps[1] * 4 < flatJumps[1],
                "smooth shading must remove most boundary steps, smooth=" + smoothJumps[1]
                        + " flat=" + flatJumps[1]);
    }

    @Test
    void boxAndSquareFrustumKeepCrispFacetsWhenAnglesExceedCrease() {
        // Box corners are shared by faces 90 degrees apart (dot 0 < cos45):
        // no averaging, so each visible face stays one solid colour.
        int[] box = ModelPreviewRenderer.render(boxWithPbrColour(0x505050, 0, 128));
        List<DominantColour> colours = dominantInteriorGeometryColours(box, 10);
        assertTrue(colours.size() >= 3, "box must show three face colours: " + colours);
        List<DominantColour> faces = colours.subList(0, 3);
        // The 1px AA blends on the three edges are the only other interior
        // colours: the fourth colour must be a sliver next to the smallest
        // real face, and the top three must cover nearly all interior pixels
        // (a smoothed/gradient box would spread counts over many colours).
        int topThree = faces.stream().mapToInt(DominantColour::count).sum();
        int totalInterior = geometryInteriorCount(box);
        assertTrue(topThree > totalInterior * 9 / 10,
                "top three box colours must cover >90% of interior pixels, topThree=" + topThree
                        + " total=" + totalInterior + " colours=" + colours);
        if (colours.size() > 3) {
            assertTrue(colours.get(3).count() * 20 < faces.get(2).count(),
                    "fourth box colour must be only AA edge blend, fourth=" + colours.get(3)
                            + " smallestFace=" + faces.get(2));
        }
        for (DominantColour face : faces) {
            assertTrue(face.count() > 1_000, "box face interior must be large: " + face);
        }
        double[] lums = faces.stream().mapToDouble(c -> luminance(c.rgb())).toArray();
        for (int i = 0; i < lums.length; i++) {
            for (int j = i + 1; j < lums.length; j++) {
                assertTrue(Math.abs(lums[i] - lums[j]) >= 6.0,
                        "box faces must keep crisp luminance separation: "
                                + java.util.Arrays.toString(lums));
            }
        }

        // 4-sided frustum: adjacent facet normals are ~85 degrees apart, so
        // sharing vertices must not change a single pixel vs the flat control.
        int[] sharedSquare = ModelPreviewRenderer.render(frustumAst(4, true));
        int[] flatSquare = ModelPreviewRenderer.render(frustumAst(4, false));
        assertArrayEquals(flatSquare, sharedSquare,
                "square frustum corners beyond the crease angle must not be averaged");
        assertEquals(384 * 384, opaque(sharedSquare));
    }

    private static double dot3(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    private static CustomModelAst smallAst(
            List<CustomModelAst.Vertex> vertices, List<CustomModelAst.Polygon> polygons) {
        return CustomModelAst.of(
                new CustomModelAst.Footprint(1, 1), BlockResolution.R16,
                List.of(new CustomModelAst.Material("mat", 0x808080, 0, 128,
                        List.of(CustomModelAst.TextureOp.fill(0x808080)))),
                vertices, polygons);
    }

    @Test
    void cornerNormalsRespectCreaseAreaWeightAndDegenerateFallback() {
        // 90-degree fold sharing vertices 0 and 1: normals are perpendicular,
        // so each corner keeps its own face normal (no averaging).
        CustomModelAst folded = smallAst(
                List.of(
                        new CustomModelAst.Vertex(0, 0, 0),
                        new CustomModelAst.Vertex(16, 0, 0),
                        new CustomModelAst.Vertex(0, 16, 0),
                        new CustomModelAst.Vertex(0, 0, 16)),
                List.of(
                        new CustomModelAst.Polygon(List.of(0, 1, 2), "mat"),
                        new CustomModelAst.Polygon(List.of(0, 1, 3), "mat")));
        double[][][] foldedCorners = ModelPreviewRenderer.computeCornerNormals(folded);
        assertEquals(0.0, dot3(foldedCorners[0][0], foldedCorners[1][0]), 1e-9,
                "90-degree faces must not average their corner normals");
        assertEquals(1.0, dot3(foldedCorners[0][0], foldedCorners[0][1]), 1e-12,
                "both corners of a flat face must keep that face normal");

        // Smooth fold with very unequal areas sharing vertices 0 and 1, plus a
        // degenerate (collinear) triangle also using vertex 0:
        //  - big face (0,1,2): Newell (0,0,256), unit (0,0,1)
        //  - small face (0,1,3): Newell (0,16,32), unit (0,16,32)/sqrt(1280),
        //    dot with big face = 32/sqrt(1280) ~ 0.894 >= cos45, so they blend
        //  - degenerate face (0,4,1): zero Newell, weight 0, contributes nowhere
        // Area-weighted sum = 256*(0,0,1) + (0,16,32) = (0,16,288).
        CustomModelAst smooth = smallAst(
                List.of(
                        new CustomModelAst.Vertex(0, 0, 8),
                        new CustomModelAst.Vertex(16, 0, 8),
                        new CustomModelAst.Vertex(8, 16, 8),
                        new CustomModelAst.Vertex(8, 2, 7),
                        new CustomModelAst.Vertex(8, 0, 8)),
                List.of(
                        new CustomModelAst.Polygon(List.of(0, 1, 2), "mat"),
                        new CustomModelAst.Polygon(List.of(0, 1, 3), "mat"),
                        new CustomModelAst.Polygon(List.of(0, 4, 1), "mat")));
        double[][][] corners = ModelPreviewRenderer.computeCornerNormals(smooth);
        double expectedLen = Math.sqrt(16.0 * 16.0 + 288.0 * 288.0);
        assertEquals(16.0 / expectedLen, corners[0][0][1], 1e-12,
                "corner normal must be area-weighted toward the large face");
        assertEquals(288.0 / expectedLen, corners[0][0][2], 1e-12);
        assertEquals(0.0, corners[0][0][0], 1e-12);
        // Both faces meeting at shared vertex 0 must get the identical corner
        // normal (same qualifying set), which is what makes shading continuous
        // across their shared edge.
        assertTrue(corners[0][0][0] == corners[1][0][0]
                        && corners[0][0][1] == corners[1][0][1]
                        && corners[0][0][2] == corners[1][0][2],
                "shared-vertex corners of blending faces must be identical");
        // A vertex used by only the big face keeps the exact face normal.
        assertEquals(1.0, corners[0][2][2], 0.0);
        assertEquals(0.0, corners[0][2][0], 0.0);
        assertEquals(0.0, corners[0][2][1], 0.0);
        // Degenerate fallback: zero-length corners, and no contamination of
        // the big face corner above (already asserted by the exact values).
        for (double[] corner : corners[2]) {
            assertEquals(0.0, Math.sqrt(dot3(corner, corner)), 0.0,
                    "degenerate face corners must fall back to the zero face normal");
        }
    }

    // ---- B-268d: SSAO contact darkening ----

    /**
     * Synthetic SS buffer/Z pair: background strip at x&lt;12 (z=+inf), a back
     * plane (z=100) at x&gt;=12, and a closer occluder rectangle (z=80) at
     * x=30..45, y=20..43. Every surface uses the same grey, so post-SSAO
     * luminance drops are attributable to occlusion alone (no shading).
     */
    private static Object[] ssaoSyntheticFixture(float occluderZ) {
        int size = 64;
        int[] buffer = new int[size * size];
        float[] zBuffer = new float[size * size];
        java.util.Arrays.fill(buffer, 0xFFAEB6BC);
        java.util.Arrays.fill(zBuffer, Float.POSITIVE_INFINITY);
        for (int y = 0; y < size; y++) {
            for (int x = 12; x < size; x++) {
                buffer[y * size + x] = 0xFF808080;
                zBuffer[y * size + x] = 100.0f;
            }
        }
        for (int y = 20; y <= 43; y++) {
            for (int x = 30; x <= 45; x++) {
                buffer[y * size + x] = 0xFF808080;
                zBuffer[y * size + x] = occluderZ;
            }
        }
        return new Object[] {buffer, zBuffer, size};
    }

    private static int ssaoPx(int[] buffer, int size, int x, int y) {
        return buffer[y * size + x];
    }

    @Test
    void ssaoDarkensContactBandButLeavesBackgroundAndFarPixelsUnchanged() {
        Object[] fixture = ssaoSyntheticFixture(80.0f);
        int[] buffer = (int[]) fixture[0];
        float[] zBuffer = (float[]) fixture[1];
        int size = (Integer) fixture[2];
        int[] before = buffer.clone();

        ModelPreviewRenderer.applySsao(buffer, zBuffer, size, 2);
        int[] buffer2 = before.clone();
        float[] z2 = zBuffer.clone();
        ModelPreviewRenderer.applySsao(buffer2, z2, size, 2);
        assertArrayEquals(buffer, buffer2, "SSAO must be deterministic (fixed samples, fixed order)");

        // Contact band on the back plane, west and north of the occluder
        // (4 SS px from its edge, inside both sample rings): clearly darker.
        double westDrop = luminance(before[size * 32 + 26]) - luminance(ssaoPx(buffer, size, 26, 32));
        double northDrop = luminance(before[size * 16 + 37]) - luminance(ssaoPx(buffer, size, 37, 16));
        assertTrue(westDrop >= 8.0, "west contact band must darken by >=8 levels, drop=" + westDrop);
        assertTrue(northDrop >= 8.0, "north contact band must darken by >=8 levels, drop=" + northDrop);
        // Alpha is never touched (geometry pixels stay formula-alpha 255).
        assertEquals(0xFF, ssaoPx(buffer, size, 26, 32) >>> 24);
        assertEquals(0xFF, ssaoPx(buffer, size, 37, 32) >>> 24);

        // Far back-plane pixel (dx=17, dy=10 from the occluder corner, outside
        // both rings: 6/16 SS px) and the occluder centre keep exact colour.
        assertEquals(before[size * 10 + 13], ssaoPx(buffer, size, 13, 10),
                "far plane pixel outside the sample rings must be unchanged");
        assertEquals(before[size * 32 + 37], ssaoPx(buffer, size, 37, 32),
                "isolated occluder centre must be unchanged");
        // Occluder edge pixel (1 px inside its west edge): convexity must not
        // self-darken, and the back-plane silhouette edge must not either.
        assertEquals(before[size * 32 + 31], ssaoPx(buffer, size, 31, 32),
                "convex occluder edge must not be darkened by the farther plane");
        assertEquals(before[size * 32 + 13], ssaoPx(buffer, size, 13, 32),
                "silhouette edge next to background must be unchanged");
        // Background pixels (z=+inf) are never modified, even beside geometry.
        assertEquals(before[size * 32 + 5], ssaoPx(buffer, size, 5, 32),
                "background pixel must be unchanged by SSAO");
        assertEquals(before[2 * size + 2], ssaoPx(buffer, size, 2, 2),
                "far background pixel must be unchanged by SSAO");
        assertTrue(ModelPreviewRenderer.SSAO_STRENGTH >= 0.25 && ModelPreviewRenderer.SSAO_STRENGTH <= 0.40,
                "SSAO strength must stay in the modest 0.25..0.40 band: " + ModelPreviewRenderer.SSAO_STRENGTH);
    }

    @Test
    void ssaoLeavesSlopedPlaneAndShallowDepthStepUnchanged() {
        // Steeply sloped isolated plane (depth grows 0.4/px in x): local plane
        // extrapolation must stop downhill samples from self-occluding.
        int size = 64;
        int[] buffer = new int[size * size];
        float[] zBuffer = new float[size * size];
        java.util.Arrays.fill(buffer, 0xFF808080);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                zBuffer[y * size + x] = 80.0f + 0.4f * x;
            }
        }
        int[] before = buffer.clone();
        ModelPreviewRenderer.applySsao(buffer, zBuffer, size, 2);
        double maxDrop = 0.0;
        for (int i = 0; i < buffer.length; i++) {
            maxDrop = Math.max(maxDrop, luminance(before[i]) - luminance(buffer[i]));
        }
        assertTrue(maxDrop <= 1.0,
                "isolated sloped plane must not be darkened anywhere, maxDrop=" + maxDrop);
        assertEquals(before[size * 32 + 32], ssaoPx(buffer, size, 32, 32),
                "sloped plane centre must be pixel-exact");

        // Occluder only 0.3% closer than the back plane is within the depth
        // bias (0.4% of centre depth): contact pixel must stay unchanged.
        Object[] shallow = ssaoSyntheticFixture(99.7f);
        int[] shallowBuffer = (int[]) shallow[0];
        int[] shallowBefore = shallowBuffer.clone();
        ModelPreviewRenderer.applySsao(shallowBuffer, (float[]) shallow[1], size, 2);
        double shallowDrop = luminance(shallowBefore[size * 32 + 26])
                - luminance(ssaoPx(shallowBuffer, size, 26, 32));
        assertTrue(shallowDrop <= 1.0,
                "0.3%-closer occluder is inside the bias and must not darken, drop=" + shallowDrop);
    }

    /** Two-step pyramid: wide base (0..32 x/z, y0..12) plus centred upper box (y12..28). */
    private static CustomModelAst steppedAst() {
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        AstTestFixtures.addBox(vertices, polygons, 0, 0, 0, 32, 12, 32, "mat");
        AstTestFixtures.addBox(vertices, polygons, 8, 12, 8, 24, 28, 24, "mat");
        return CustomModelAst.of(
                new CustomModelAst.Footprint(2, 2), BlockResolution.R16,
                List.of(new CustomModelAst.Material("mat", 0x666666, 0, 255,
                        List.of(CustomModelAst.TextureOp.fill(0x666666)))),
                vertices, polygons);
    }

    @Test
    void ssaoDarkensSteppedContactBandWhileIsolatedFaceInteriorsStayFlat() {
        CustomModelAst stepped = steppedAst();
        int[] img = ModelPreviewRenderer.render(stepped);
        assertArrayEquals(img, ModelPreviewRenderer.render(stepped), "stepped render must be deterministic");
        assertEquals(384 * 384, opaque(img), "stepped render must stay fully opaque");
        assertEquals(0xFFD6DBDF, img[0], "top-left corner must stay literal background");
        assertEquals(0xFFAEB6BC, img[(384 - 1) * 384 + 383], "bottom-right corner must stay literal background");

        // The three visible face orientations keep large exact-colour plateau
        // interiors (SSAO must not wash out isolated faces).
        List<DominantColour> faces = dominantInteriorGeometryColours(img, 3);
        assertEquals(3, faces.size(), "three visible face colours expected: " + faces);
        Set<Integer> faceRgb = new HashSet<>();
        int plateau = 0;
        for (DominantColour face : faces) {
            faceRgb.add(face.rgb());
            plateau += face.count();
            assertTrue(face.count() > 800, "each face plateau must stay large: " + face);
        }
        int totalInterior = geometryInteriorCount(img);

        // SSAO contact variants: geometry-interior pixels that are a
        // proportional darkening (scale 0.60..0.93) of a dominant face colour
        // — the band where the upper box meets the base top / its own lower
        // side walls. Counting only variants whose 4 direct neighbours are
        // variants too erodes the 1px face-boundary AA blends (which are also
        // proportional grey mixes on this single-material fixture), so the
        // eroded count is attributable to the multi-pixel SSAO band alone.
        boolean[] aoVariant = new boolean[384 * 384];
        int aoVariants = 0;
        for (int y = 1; y < 383; y++) {
            for (int x = 1; x < 383; x++) {
                if (!isGeometryInterior(img, x, y)) {
                    continue;
                }
                int px = img[y * 384 + x];
                if (faceRgb.contains(px & 0xFFFFFF)) {
                    continue;
                }
                double lum = luminance(px);
                for (DominantColour face : faces) {
                    double faceLum = luminance(face.rgb());
                    if (!(faceLum > lum)) {
                        continue;
                    }
                    double scale = lum / faceLum;
                    if (scale >= 0.60 && scale <= 0.93) {
                        aoVariant[y * 384 + x] = true;
                        aoVariants++;
                        break;
                    }
                }
            }
        }
        int aoEroded = 0;
        for (int y = 1; y < 383; y++) {
            for (int x = 1; x < 383; x++) {
                int idx = y * 384 + x;
                if (aoVariant[idx] && aoVariant[idx - 1] && aoVariant[idx + 1]
                        && aoVariant[idx - 384] && aoVariant[idx + 384]) {
                    aoEroded++;
                }
            }
        }
        assertTrue(aoEroded > 200,
                "SSAO contact band (AA-eroded) must darken a clear stepped area, eroded=" + aoEroded
                        + " rawVariants=" + aoVariants + " faces=" + faces);
        assertTrue(aoVariants < totalInterior / 3,
                "SSAO must stay a contact band, not global darkening, variants=" + aoVariants
                        + " totalInterior=" + totalInterior);
        assertTrue(plateau > totalInterior * 4 / 5,
                "isolated face plateaus must still cover most interiors, plateau=" + plateau
                        + " totalInterior=" + totalInterior + " faces=" + faces);

        byte[] png = ModelPreviewRenderer.renderToPng(stepped);
        assertTrue(png.length <= CustomBlockContract.MAX_PNG_BYTES,
                "stepped PNG (with SSAO) must fit the 65536B budget: " + png.length);
        assertArrayEquals(img, DeterministicPngCodec.decode(png).argb(),
                "stepped PNG round trip must be lossless");
    }
}
