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

class DishVoxelMeshBuilderTest {

    private static boolean hasLegLikeQuad(DishMesh mesh) {
        for (BakedQuad q : mesh.allQuads()) {
            if (q.centerY() < 0.12f && Math.abs(q.centerX()) > 0.18f && Math.abs(q.centerZ()) > 0.18f) {
                return true;
            }
        }
        return false;
    }

    /** Asserts every non-degenerate quad is outward CCW: dot((B-A) x (C-B), N) > 0. */
    private static void assertAllOutwardCcw(DishMesh mesh, String label) {
        int checked = 0;
        for (BakedQuad q : mesh.allQuads()) {
            if (q.isDegenerate()) {
                continue;
            }
            double abx = (double) q.x1() - q.x0();
            double aby = (double) q.y1() - q.y0();
            double abz = (double) q.z1() - q.z0();
            double bcx = (double) q.x2() - q.x1();
            double bcy = (double) q.y2() - q.y1();
            double bcz = (double) q.z2() - q.z1();
            double cx = aby * bcz - abz * bcy;
            double cy = abz * bcx - abx * bcz;
            double cz = abx * bcy - aby * bcx;
            double dot = cx * q.nx() + cy * q.ny() + cz * q.nz();
            assertTrue(dot > 1e-9, label + ": quad must be outward CCW, dot=" + dot + " quad=" + q);
            checked++;
        }
        assertTrue(checked > 0, label + ": expected non-degenerate quads");
    }

    private static boolean allFinite(DishMesh mesh) {
        for (BakedQuad q : mesh.allQuads()) {
            float[] vs = {
                q.x0(), q.y0(), q.z0(), q.x1(), q.y1(), q.z1(), q.x2(), q.y2(), q.z2(),
                q.x3(), q.y3(), q.z3(), q.nx(), q.ny(), q.nz()
            };
            for (float v : vs) {
                if (!Float.isFinite(v)) {
                    return false;
                }
            }
        }
        return true;
    }

    @Test
    void allEightVesselPresetsBuildNonEmptyMeshes() {
        for (VesselType vessel : VesselType.values()) {
            DishVoxelSpec spec = DishVoxelSpec.ofVessel(vessel, "特製ラーメン");
            DishMesh mesh = DishVoxelMeshBuilder.buildFromVoxel(spec);
            if (vessel == VesselType.NONE) {
                assertTrue(mesh.isEmpty(), "none vessel alone must be empty");
            } else {
                assertFalse(mesh.isEmpty(), vessel + " preset must produce quads");
                assertTrue(mesh.quadCount() >= 12, vessel + " preset quad count: " + mesh.quadCount());
                assertTrue(allFinite(mesh), vessel + " quads must be finite");
            }
        }
        assertEquals(8, VesselType.values().length);
        assertEquals(0xFFD94B2B, DishVoxelSpec.ofVessel(VesselType.RAMEN, "").vesselColor());
    }

    @Test
    void donabeHasNoLegsWhileCauldronHasFour() {
        DishMesh donabe = DishVoxelMeshBuilder.buildFromVoxel(DishVoxelSpec.ofVessel(VesselType.DONABE, "鍋物"));
        DishMesh cauldron = DishVoxelMeshBuilder.buildFromVoxel(DishVoxelSpec.ofVessel(VesselType.CAULDRON, "煮込み"));

        assertFalse(hasLegLikeQuad(donabe), "donabe must rest flat without legs");
        assertTrue(hasLegLikeQuad(cauldron), "cauldron must stand on legs");

        long cauldronLowQuads =
                cauldron.allQuads().stream().filter(q -> q.centerY() < 0.12f).count();
        assertTrue(cauldronLowQuads >= 16, "four box legs emit many low quads, got " + cauldronLowQuads);
        // Donabe ear handles sit on the sides.
        assertTrue(
                donabe.allQuads().stream().anyMatch(q -> Math.abs(q.centerX()) > 0.42f),
                "donabe ear handles expected");
    }

    @Test
    void parfaitGlassIsTranslucentAndSkilletHasHandle() {
        DishMesh parfait = DishVoxelMeshBuilder.buildFromVoxel(DishVoxelSpec.ofVessel(VesselType.PARFAIT, "パフェ"));
        assertFalse(parfait.translucent().isEmpty(), "parfait glass must be translucent");
        assertFalse(parfait.opaque().isEmpty(), "parfait inner dessert must be opaque");
        assertTrue(
                parfait.translucent().stream().anyMatch(q -> q.alpha() >= 128 && q.alpha() < 255),
                "glass alpha ~160 expected");

        DishMesh skillet = DishVoxelMeshBuilder.buildFromVoxel(DishVoxelSpec.ofVessel(VesselType.SKILLET, "焼き魚"));
        assertTrue(
                skillet.allQuads().stream().anyMatch(q -> q.centerX() > 0.45f),
                "skillet handle must extend beyond the pan rim");
    }

    @Test
    void sushiBoardGetaLegsOnlyForSushiHints() {
        DishVoxelSpec sushi = DishVoxelSpec.parse("board", null, null, null, "", "特製寿司盛り合わせ");
        DishVoxelSpec grilled = DishVoxelSpec.parse("board", null, null, null, "", "焼き魚定食");
        assertTrue(sushi.usesSushiGeta());
        assertFalse(grilled.usesSushiGeta());

        DishMesh sushiMesh = DishVoxelMeshBuilder.buildFromVoxel(sushi);
        DishMesh plainMesh = DishVoxelMeshBuilder.buildFromVoxel(grilled);
        assertTrue(sushiMesh.allQuads().stream().anyMatch(q -> q.centerY() < 0.04f && Math.abs(q.centerX()) > 0.2f),
                "geta legs expected under sushi board");
        assertTrue(sushiMesh.quadCount() > plainMesh.quadCount(), "geta variant adds leg quads");
    }

    @Test
    void ramenSoupAndSkilletSauceUseFillColor() {
        DishVoxelSpec ramen = DishVoxelSpec.parse("ramen", "#102030", "#405060", "#FF8800", "", "ラーメン");
        DishMesh ramenMesh = DishVoxelMeshBuilder.buildFromVoxel(ramen);
        assertTrue(
                ramenMesh.allQuads().stream().anyMatch(q -> (q.argb() & 0x00FFFFFF) == (0xFF8800 & 0x00FFFFFF)),
                "ramen soup surface must use fill color");

        DishVoxelSpec skillet = DishVoxelSpec.parse("skillet", null, null, "#00AA44", "", "ソテー");
        DishMesh skilletMesh = DishVoxelMeshBuilder.buildFromVoxel(skillet);
        assertTrue(
                skilletMesh.allQuads().stream().anyMatch(q -> (q.argb() & 0x00FFFFFF) == 0x00AA44),
                "skillet sauce surface must use fill color");
    }

    @Test
    void parseHandlesObjectArrayAndBareArrayFormsWithClamping() {
        String objectJson =
                "{\"vessel\":\"donabe\",\"parts\":["
                        + "{\"shape\":\"disc\",\"x\":5,\"y\":-1,\"z\":0,\"r\":0.2,\"h\":0.05,\"color\":\"#4A9E42\",\"alpha\":999},"
                        + "{\"shape\":\"box\",\"x\":0,\"y\":0.2,\"z\":0,\"w\":0.3,\"h\":0.1,\"d\":0.2,\"ry\":400,\"color\":\"#FF000080\"}]}";
        DishVoxelSpec spec = DishVoxelSpec.parse(null, null, null, null, objectJson, "鍋");
        assertEquals(VesselType.DONABE, spec.vessel());
        assertEquals(2, spec.parts().size());
        VoxelPart disc = spec.parts().get(0);
        assertTrue(disc.isDisc());
        assertEquals(0.55f, disc.x(), 1e-6);
        assertEquals(0f, disc.y(), 1e-6);
        assertEquals(255, disc.alpha());
        assertEquals(40f, spec.parts().get(1).ryDeg(), 1e-4);
        assertEquals(128, spec.parts().get(1).alpha());
        assertTrue(spec.parts().get(1).isTranslucent());

        String bareArray = "[{\"shape\":\"box\",\"x\":0.1,\"y\":0.3,\"z\":0,\"w\":0.2,\"h\":0.1,\"d\":0.2,\"color\":\"#123456\"}]";
        DishVoxelSpec bare = DishVoxelSpec.parse("plate", null, null, null, bareArray, "x");
        assertEquals(1, bare.parts().size());
        assertEquals(0xFF123456, bare.parts().get(0).argb());
    }

    @Test
    void parseSkipsInvalidElementsAndCapsAt96Parts() {
        StringBuilder sb = new StringBuilder("{\"parts\":[");
        sb.append("\"junk\", 42, null,");
        sb.append("{\"shape\":\"box\",\"x\":1e999,\"y\":0.3,\"z\":0,\"w\":0.2,\"h\":0.1,\"d\":0.2},");
        for (int i = 0; i < 110; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"shape\":\"box\",\"x\":0,\"y\":0.3,\"z\":0,\"w\":0.1,\"h\":0.05,\"d\":0.1,\"color\":\"#112233\"}");
        }
        sb.append("]}");
        DishVoxelSpec spec = DishVoxelSpec.parse("plate", null, null, null, sb.toString(), "x");
        assertEquals(96, spec.parts().size(), "valid parts must be capped at the 96-part limit");
        assertTrue(allFinite(DishVoxelMeshBuilder.buildFromVoxel(spec)));

        // Malformed JSON degrades to a vessel-only spec instead of throwing.
        DishVoxelSpec broken = DishVoxelSpec.parse("plate", null, null, null, "{not json", "x");
        assertEquals(VesselType.PLATE, broken.vessel());
        assertTrue(broken.parts().isEmpty());
        DishVoxelSpec empty = DishVoxelSpec.parse(null, "bad-hex", null, "", "", null);
        assertEquals(VesselType.PLATE, empty.vessel());
        assertEquals(VesselType.PLATE.defaultVesselColor(), empty.vesselColor());
    }

    @Test
    void nanAndInfinityInputsProduceFiniteMeshes() {
        VoxelPart wild =
                new VoxelPart(
                        "weird-shape",
                        Float.NaN,
                        Float.POSITIVE_INFINITY,
                        Float.NEGATIVE_INFINITY,
                        Float.NaN,
                        0f,
                        -5f,
                        Float.POSITIVE_INFINITY,
                        Float.NaN,
                        0xFFFF0000);
        assertEquals("box", wild.shape());
        assertTrue(Float.isFinite(wild.x()) && Float.isFinite(wild.y()) && Float.isFinite(wild.w()));

        DishVoxelSpec spec =
                new DishVoxelSpec(VesselType.PLATE, 0xFFE6DFD3, 0xFFB8AD9E, 0xFFC46B2B, List.of(wild), "x");
        DishMesh mesh = DishVoxelMeshBuilder.buildFromVoxel(spec);
        assertTrue(allFinite(mesh));
        assertTrue(DishVoxelMeshBuilder.buildFromVoxel(null).quadCount() > 0, "null spec falls back to plate");
    }

    @Test
    void pngPlateExtrudesWithThicknessAndExposedSides() {
        int red = 0xFFFF0000;
        int greenSemi = 0x8000FF00;
        int blue = 0xFF0000FF;
        int[] pixels = {red, 0x00000000, greenSemi, blue};
        DishVoxelSpec spec = DishVoxelSpec.ofVessel(VesselType.PLATE, "ドット絵");
        DishMesh mesh = DishVoxelMeshBuilder.buildFromRgbaPixels(spec, pixels, 2, 2);

        float topY = DishVoxelMeshBuilder.vesselTopY(VesselType.PLATE) + DishVoxelMeshBuilder.PNG_PLATE_THICKNESS;
        assertTrue(
                mesh.allQuads().stream().anyMatch(q -> Math.abs(q.centerY() - topY) < 1e-6f),
                "plate top faces must sit one thickness above the vessel");
        assertTrue(
                mesh.allQuads().stream().anyMatch(q -> Math.abs(Math.abs(q.nx()) - 1f) < 1e-6f),
                "exposed side faces expected for the extruded plate");
        assertEquals(0.0625f, DishVoxelMeshBuilder.PNG_PLATE_THICKNESS, 1e-9);
        assertTrue(
                mesh.translucent().stream().anyMatch(q -> q.alpha() == 128),
                "semi-transparent pixels land in the translucent pass");
        // 3 visible pixels: each contributes top+bottom at minimum.
        long plateTopFaces =
                mesh.allQuads().stream().filter(q -> Math.abs(q.centerY() - topY) < 1e-6f).count();
        assertEquals(3, plateTopFaces);
        assertTrue(allFinite(mesh));

        // Invalid pixel buffers degrade to the vessel alone.
        DishMesh vesselOnly = DishVoxelMeshBuilder.buildFromRgbaPixels(spec, null, 0, 0);
        assertTrue(vesselOnly.quadCount() > 0);
        DishMesh shortBuffer = DishVoxelMeshBuilder.buildFromRgbaPixels(spec, new int[] {red}, 32, 32);
        assertEquals(vesselOnly.quadCount(), shortBuffer.quadCount());
    }

    @Test
    void oversizedDimensionsDoNotOverflowWidthHeightGuard() {
        DishVoxelSpec spec = DishVoxelSpec.ofVessel(VesselType.PLATE, "ドット絵");
        DishMesh vesselOnly = DishVoxelMeshBuilder.buildFromRgbaPixels(spec, null, 0, 0);
        int red = 0xFFFF0000;
        int[] tiny = {red, red, red, red};

        // int width*height wraps to 0 / a negative / a small positive for these shapes,
        // which would defeat an int-multiplication guard and let the downscaler index
        // far past the buffer. The long guard must degrade to the vessel alone.
        assertEquals(
                vesselOnly.quadCount(),
                DishVoxelMeshBuilder.buildFromRgbaPixels(spec, tiny, 65_536, 65_536).quadCount());
        assertEquals(
                vesselOnly.quadCount(),
                DishVoxelMeshBuilder.buildFromRgbaPixels(spec, tiny, 50_000, 50_000).quadCount());
        assertEquals(
                vesselOnly.quadCount(),
                DishVoxelMeshBuilder.buildFromRgbaPixels(spec, tiny, Integer.MAX_VALUE, 2).quadCount());
        // Wrapped int product is 65536 (< buffer length), true product is ~4.29e9.
        int[] wrappedSmall = new int[70_000];
        java.util.Arrays.fill(wrappedSmall, red);
        assertEquals(
                vesselOnly.quadCount(),
                DishVoxelMeshBuilder.buildFromRgbaPixels(spec, wrappedSmall, 65_536, 65_537).quadCount());

        // An exact-fit buffer (width*height == argb.length) is still accepted.
        int[] exact = new int[4];
        java.util.Arrays.fill(exact, red);
        DishMesh exactFit = DishVoxelMeshBuilder.buildFromRgbaPixels(spec, exact, 2, 2);
        assertTrue(exactFit.quadCount() > vesselOnly.quadCount(), "exact-fit pixels must render the plate");
    }

    @Test
    void allVesselPartAndPngQuadsAreOutwardCcw() {
        for (VesselType vessel : VesselType.values()) {
            DishMesh mesh = DishVoxelMeshBuilder.buildFromVoxel(DishVoxelSpec.ofVessel(vessel, "寿司盛り合わせ"));
            if (!mesh.isEmpty()) {
                assertAllOutwardCcw(mesh, vessel.name());
            }
        }
        // Rotated box + translucent disc voxel parts on a plate.
        DishVoxelSpec withParts =
                new DishVoxelSpec(
                        VesselType.PLATE,
                        VesselType.PLATE.defaultVesselColor(),
                        VesselType.PLATE.defaultRimColor(),
                        VesselType.PLATE.defaultFillColor(),
                        List.of(
                                new VoxelPart("box", 0.1f, 0.3f, -0.05f, 0.3f, 0.12f, 0.2f, 0.2f, 37f, 0xFFD94B2B),
                                new VoxelPart("disc", -0.15f, 0.25f, 0.1f, 0.2f, 0.06f, 0.2f, 0.16f, 0f, 0x804A9E42)),
                        "盛り合わせ");
        assertAllOutwardCcw(DishVoxelMeshBuilder.buildFromVoxel(withParts), "voxel parts");

        // Extruded PNG plate (top/bottom were already CCW; the four sides must be too).
        int[] pixels = {0xFFFF0000, 0x00000000, 0x8000FF00, 0xFF0000FF};
        assertAllOutwardCcw(
                DishVoxelMeshBuilder.buildFromRgbaPixels(DishVoxelSpec.ofVessel(VesselType.PLATE, "ドット絵"), pixels, 2, 2),
                "png plate");
    }

    @Test
    void oversizedPngIsDownscaledPreservingAspectAndContent() {
        int width = 64;
        int height = 48;
        int red = 0xFFFF0000;
        int blue = 0xFF0000FF;
        int[] pixels = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                // Bottom-right corner: a top-left crop to 32x32 would lose it entirely.
                pixels[y * width + x] = (x >= 56 && y >= 40) ? blue : red;
            }
        }
        DishMesh mesh =
                DishVoxelMeshBuilder.buildFromRgbaPixels(DishVoxelSpec.ofVessel(VesselType.PLATE, "拡大ドット"), pixels, width, height);

        float topY = DishVoxelMeshBuilder.vesselTopY(VesselType.PLATE) + DishVoxelMeshBuilder.PNG_PLATE_THICKNESS;
        long plateTopFaces = mesh.allQuads().stream().filter(q -> Math.abs(q.centerY() - topY) < 1e-6f).count();
        // 64x48 downscales 2:1 to 32x24 (longest edge 32, aspect preserved), not a 32x32 crop.
        assertEquals(32L * 24L, plateTopFaces);
        assertTrue(
                mesh.allQuads().stream().anyMatch(q -> q.argb() == blue),
                "bottom-right content must survive downscaling");
        assertTrue(mesh.allQuads().stream().anyMatch(q -> q.argb() == red), "top faces keep source colours");
        // Scaled-dimension neighbour checks: exposed +X/+Z edge faces exist on the right/bottom edges.
        assertTrue(
                mesh.allQuads().stream().anyMatch(q -> Math.abs(q.nx() - 1f) < 1e-6f && q.centerX() > 0.39f),
                "right-edge side faces expected against the scaled bounds");
        assertTrue(
                mesh.allQuads().stream().anyMatch(q -> Math.abs(q.nz() - 1f) < 1e-6f && q.centerZ() > 0.29f),
                "bottom-edge side faces expected against the scaled bounds");
        assertAllOutwardCcw(mesh, "downscaled png plate");
    }

    @Test
    void buildFromVisualDataPrefersVoxelThenFallsBackToPixels() {
        CookingVisualData withVoxel =
                new CookingVisualData(
                        "ai:hash9", 1, "ai", "", "二段ちらし", "", 24, 24, "plate", "", "", "",
                        "{\"parts\":[{\"shape\":\"disc\",\"x\":0,\"y\":0.2,\"z\":0,\"r\":0.25,\"h\":0.06,\"color\":\"#FF6600\"}]}");
        DishMesh voxelMesh = DishVoxelMeshBuilder.buildFromVisualData(withVoxel, new int[] {0xFFFF0000}, 1, 1);
        assertTrue(voxelMesh.allQuads().stream().anyMatch(q -> (q.argb() & 0x00FFFFFF) == 0xFF6600));

        CookingVisualData pixelOnly =
                new CookingVisualData(
                        "u_aaaaaaaaaaaaaaaa", 1, "custom", "", "ドット", "AAAA", 2, 1, "none", "", "", "", "");
        DishMesh pixelMesh =
                DishVoxelMeshBuilder.buildFromVisualData(pixelOnly, new int[] {0xFFFF0000, 0xFF00FF00}, 2, 1);
        assertTrue(pixelMesh.quadCount() >= 4, "extruded plate quads expected even without a vessel");
        assertTrue(pixelMesh.allQuads().stream().anyMatch(q -> Math.abs(q.centerY()) < 1e-6f), "bottom faces at y=0 for none vessel");
        assertTrue(DishVoxelMeshBuilder.buildFromVisualData(null, null, 0, 0).isEmpty());
    }

    @Test
    void emptyVoxelPartsStillPlateFoodAboveEveryVessel() {
        // Classic dishes (empty voxelJson) must not preview as a bare vessel: the fallback
        // plating adds food boxes above each vessel top, all outward CCW via addBox.
        for (VesselType vessel : VesselType.values()) {
            DishVoxelSpec spec = DishVoxelSpec.parse(vessel.id(), null, null, null, "", "ふぐ刺し");
            assertTrue(spec.parts().isEmpty(), vessel + " classic spec has no voxel parts");
            DishMesh mesh = DishVoxelMeshBuilder.buildFromVoxel(spec);
            if (vessel == VesselType.NONE) {
                assertTrue(mesh.isEmpty(), "none vessel has nothing to plate on");
                continue;
            }
            float topY = DishVoxelMeshBuilder.vesselTopY(vessel);
            assertTrue(
                    mesh.allQuads().stream().anyMatch(q -> q.centerY() > topY + 0.01f),
                    vessel + " fallback plating must rise above the vessel top");
            assertTrue(allFinite(mesh), vessel + " fallback plating must be finite");
            assertAllOutwardCcw(mesh, vessel + " fallback plating");
        }

        // Board: sashimi slices sit on the board surface (top ~0.093) instead of bare wood.
        DishMesh board =
                DishVoxelMeshBuilder.buildFromVoxel(
                        DishVoxelSpec.parse("board", null, null, null, "", "ふぐ刺し"));
        assertTrue(
                board.allQuads().stream().anyMatch(q -> q.centerY() > 0.095f && q.centerY() < 0.17f),
                "sashimi slices/garnish expected above the board");
        assertAllOutwardCcw(board, "board sashimi plating");

        // A spec that does carry voxel parts must not also receive the fallback mound:
        // its single part box is the only food (6 quads) over a plate vessel.
        DishVoxelSpec withPart =
                DishVoxelSpec.parse(
                        "plate", null, null, null,
                        "{\"parts\":[{\"shape\":\"box\",\"x\":0,\"y\":0.3,\"z\":0,\"w\":0.2,\"h\":0.1,\"d\":0.2,\"color\":\"#112233\"}]}",
                        "x");
        DishMesh withPartMesh = DishVoxelMeshBuilder.buildFromVoxel(withPart);
        DishMesh emptyPlate =
                DishVoxelMeshBuilder.buildFromVoxel(DishVoxelSpec.ofVessel(VesselType.PLATE, "x"));
        assertTrue(
                emptyPlate.quadCount() > withPartMesh.quadCount(),
                "fallback plating (6 boxes) outweighs one AI part box on the same vessel");
        assertAllOutwardCcw(withPartMesh, "plate with explicit part");
    }

    @Test
    void colorHexParsingCoversAllDesignForms() {
        assertEquals(0xFF112233, DishVoxelSpec.parseColorHex("#112233", 0));
        assertEquals(0x80112233, DishVoxelSpec.parseColorHex("#11223380", 0));
        assertEquals(0xFF112233, DishVoxelSpec.parseColorHex("112233", 0));
        assertEquals(0xFF112233, DishVoxelSpec.parseColorHex("0x112233", 0));
        assertEquals(0x80112233, DishVoxelSpec.parseColorHex("0x80112233", 0));
        assertEquals(7, DishVoxelSpec.parseColorHex("not-a-color", 7));
        assertEquals(7, DishVoxelSpec.parseColorHex(null, 7));
        assertEquals(7, DishVoxelSpec.parseColorHex("", 7));
    }

    private static void assertOutwardFromCenter(DishMesh mesh, float cx, float cy, float cz, String label) {
        for (BakedQuad q : mesh.allQuads()) {
            assertFalse(q.isDegenerate(), label + ": quad must be non-degenerate: " + q);
            double dx = q.centerX() - cx;
            double dy = q.centerY() - cy;
            double dz = q.centerZ() - cz;
            double outward = dx * q.nx() + dy * q.ny() + dz * q.nz();
            assertTrue(outward > 1e-6, label + ": normal must face outward from center, dot=" + outward + " q=" + q);
        }
    }

    @Test
    void allFivePrimitivesAndThreeAxisRotationsAreOutwardCcwAndNonDegenerate() {
        record Case(String label, VoxelPart part, int expectedQuads) {}
        List<Case> cases = List.of(
                new Case("box", new VoxelPart("box", 0.05f, 0.40f, -0.04f, 0.28f, 0.14f, 0.18f, 0.1f, 0f, 25f, 40f, -15f, 0xFFD94B2B), 6),
                new Case("disc", new VoxelPart("disc", -0.08f, 0.35f, 0.06f, 0.2f, 0.10f, 0.2f, 0.18f, 0f, -18f, 55f, 22f, 0xFF4A9E42), 18),
                new Case("cone-pointed", new VoxelPart("cone", 0f, 0.42f, 0f, 0.2f, 0.22f, 0.2f, 0.16f, 0f, 15f, 30f, -20f, 0xFFE23B3B), 42),
                new Case("cone-frustum", new VoxelPart("cone", 0.1f, 0.45f, 0.05f, 0.2f, 0.18f, 0.2f, 0.20f, 0.10f, -12f, 80f, 35f, 0xFFFFAA33), 54),
                new Case("cone-reverse-taper", new VoxelPart("cone", -0.1f, 0.45f, -0.05f, 0.2f, 0.20f, 0.2f, 0.10f, 0.22f, 20f, -45f, 10f, 0xFF8855DD), 54),
                new Case("dome", new VoxelPart("dome", 0.02f, 0.38f, 0.03f, 0.2f, 0.18f, 0.2f, 0.22f, 0f, 28f, 120f, -33f, 0xFFFFF1DE), 42),
                new Case("sphere", new VoxelPart("sphere", -0.04f, 0.50f, -0.02f, 0.2f, 0.22f, 0.2f, 0.16f, 0f, -35f, 210f, 42f, 0x8055AAFF), 30));

        for (Case c : cases) {
            DishVoxelSpec spec = new DishVoxelSpec(VesselType.NONE, 0, 0, 0, List.of(c.part()), c.label());
            DishMesh mesh = DishVoxelMeshBuilder.buildFromVoxel(spec);
            assertEquals(c.expectedQuads(), mesh.quadCount(), c.label() + " quad count");
            assertTrue(allFinite(mesh), c.label() + " must be finite");
            for (BakedQuad q : mesh.allQuads()) {
                assertFalse(q.isDegenerate(), c.label() + ": quad must be non-degenerate: " + q);
            }
            assertAllOutwardCcw(mesh, c.label());
            if ("box".equals(c.label())) {
                assertOutwardFromCenter(mesh, c.part().x(), c.part().y(), c.part().z(), c.label());
            }
        }
    }

    @Test
    void shapeAliasesRotationsRTopAndLegacyJsonBackwardCompatibility() {
        assertEquals("box", DishVoxelSpec.normalizeShape("cube"));
        assertEquals("box", DishVoxelSpec.normalizeShape("RECT"));
        assertEquals("box", DishVoxelSpec.normalizeShape("slab"));
        assertEquals("box", DishVoxelSpec.normalizeShape("unknown"));
        assertEquals("box", DishVoxelSpec.normalizeShape(null));
        assertEquals("disc", DishVoxelSpec.normalizeShape("cylinder"));
        assertEquals("disc", DishVoxelSpec.normalizeShape("cyl"));
        assertEquals("disc", DishVoxelSpec.normalizeShape("disk"));
        assertEquals("disc", DishVoxelSpec.normalizeShape("ring"));
        assertEquals("cone", DishVoxelSpec.normalizeShape("taper"));
        assertEquals("cone", DishVoxelSpec.normalizeShape("frustum"));
        assertEquals("cone", DishVoxelSpec.normalizeShape("pyramid"));
        assertEquals("cone", DishVoxelSpec.normalizeShape("spike"));
        assertEquals("dome", DishVoxelSpec.normalizeShape("hemisphere"));
        assertEquals("dome", DishVoxelSpec.normalizeShape("mound"));
        assertEquals("dome", DishVoxelSpec.normalizeShape("half_sphere"));
        assertEquals("dome", DishVoxelSpec.normalizeShape("cap"));
        assertEquals("sphere", DishVoxelSpec.normalizeShape("ball"));
        assertEquals("sphere", DishVoxelSpec.normalizeShape("ellipsoid"));
        assertEquals("sphere", DishVoxelSpec.normalizeShape("orb"));
        assertEquals("sphere", DishVoxelSpec.normalizeShape("egg"));

        String json = "{\"vessel\":\"plate\",\"parts\":["
                + "{\"shape\":\"frustum\",\"x\":0,\"y\":0.3,\"z\":0,\"r\":0.22,\"r_top\":0.11,\"h\":0.15,\"rx\":-30,\"ryDeg\":390,\"rotZ\":45,\"color\":\"#CC4422\"},"
                + "{\"shape\":\"hemisphere\",\"x\":0.1,\"y\":0.35,\"z\":0,\"w\":0.30,\"d\":0.20,\"h\":0.12,\"rxDeg\":15,\"rotY\":-45,\"rz\":10,\"color\":\"#FFF0E0\"},"
                + "{\"shape\":\"egg\",\"x\":-0.1,\"y\":0.35,\"z\":0,\"r\":0.08,\"h\":0.12,\"rotX\":20,\"rzDeg\":-10,\"color\":\"#FFAA00\"},"
                + "{\"shape\":\"cone\",\"x\":0,\"y\":0.3,\"z\":0,\"r\":0.2,\"h\":0.1,\"rx\":1e999},"
                + "{\"shape\":\"cone\",\"x\":0,\"y\":0.3,\"z\":0,\"r\":0.2,\"h\":0.1,\"r_top\":1e999},"
                + "{\"shape\":\"box\",\"x\":0,\"y\":0.2,\"z\":0,\"w\":0.2,\"h\":0.1,\"d\":0.2,\"ry\":25,\"color\":\"#112233\"}"
                + "]}";
        DishVoxelSpec spec = DishVoxelSpec.parse(null, null, null, null, json, "テスト");
        assertEquals(4, spec.parts().size(), "non-finite rx and r_top elements must be skipped");

        VoxelPart cone = spec.parts().get(0);
        assertTrue(cone.isCone());
        assertEquals(0.22f, cone.r(), 1e-6f);
        assertEquals(0.11f, cone.rTop(), 1e-6f);
        assertEquals(330f, cone.rxDeg(), 1e-4f);
        assertEquals(30f, cone.ryDeg(), 1e-4f);
        assertEquals(45f, cone.rzDeg(), 1e-4f);

        VoxelPart dome = spec.parts().get(1);
        assertTrue(dome.isDome());
        assertEquals(0.15f, dome.r(), 1e-6f, "omitted r derives from max(w, d) / 2");
        assertEquals(15f, dome.rxDeg(), 1e-4f);
        assertEquals(315f, dome.ryDeg(), 1e-4f);
        assertEquals(10f, dome.rzDeg(), 1e-4f);

        VoxelPart sphere = spec.parts().get(2);
        assertTrue(sphere.isSphere());
        assertEquals(20f, sphere.rxDeg(), 1e-4f);
        assertEquals(350f, sphere.rzDeg(), 1e-4f);

        VoxelPart legacy = spec.parts().get(3);
        assertTrue(legacy.isBox());
        assertEquals(0f, legacy.rTop(), 1e-6f);
        assertEquals(0f, legacy.rxDeg(), 1e-6f);
        assertEquals(25f, legacy.ryDeg(), 1e-4f);
        assertEquals(0f, legacy.rzDeg(), 1e-6f);

        VoxelPart ctor10 = new VoxelPart("disc", 0f, 0.2f, 0f, 0.2f, 0.05f, 0.2f, 0.1f, 12f, 0xFF123456);
        assertTrue(ctor10.isDisc());
        assertEquals(0f, ctor10.rTop(), 1e-6f);
        assertEquals(0f, ctor10.rxDeg(), 1e-6f);
        assertEquals(12f, ctor10.ryDeg(), 1e-4f);
        assertEquals(0f, ctor10.rzDeg(), 1e-6f);
    }

    @Test
    void sunkenLegacyPartsAreRescuedWhileGroundedPartsStayUntouched() {
        String sunkenJson = "{\"vessel\":\"ramen\",\"parts\":["
                + "{\"shape\":\"disc\",\"x\":0,\"y\":0.12,\"z\":0,\"r\":0.28,\"h\":0.06,\"color\":\"#F2D38B\"},"
                + "{\"shape\":\"box\",\"x\":0.1,\"y\":0.18,\"z\":0,\"w\":0.14,\"h\":0.04,\"d\":0.12,\"color\":\"#C97B5E\"},"
                + "{\"shape\":\"sphere\",\"x\":-0.1,\"y\":0.23,\"z\":0,\"r\":0.06,\"h\":0.08,\"color\":\"#FFA81F\"}"
                + "]}";
        DishVoxelSpec sunken = DishVoxelSpec.parse(null, null, null, null, sunkenJson, "ラーメン");
        List<VoxelPart> rescued = DishVoxelMeshBuilder.resolveRenderParts(sunken);
        assertEquals(3, rescued.size());
        assertTrue(rescued.get(0).y() < rescued.get(1).y() && rescued.get(1).y() < rescued.get(2).y(),
                "relative vertical order must be preserved after group lift");
        for (VoxelPart p : rescued) {
            float hy = DishVoxelMeshBuilder.partHalfExtentY(p);
            assertTrue(p.y() - hy >= 0.325f - 1e-5f, "rescued part bottom must sit at or above ramen floor");
        }
        // Idempotent when run again on already-rescued parts.
        DishVoxelSpec rescuedSpec = new DishVoxelSpec(
                VesselType.RAMEN, sunken.vesselColor(), sunken.vesselRimColor(), sunken.fillColor(), rescued, "ラーメン");
        assertEquals(rescued, DishVoxelMeshBuilder.resolveRenderParts(rescuedSpec));

        // Verify pure food-part quads sit at or above ramen soup floor (0.325) and extend upward.
        DishMesh vesselOnly = DishVoxelMeshBuilder.buildFromRgbaPixels(sunken, null, 0, 0);
        DishMesh mesh = DishVoxelMeshBuilder.buildFromVoxel(sunken);
        assertAllOutwardCcw(mesh, "rescued ramen");
        List<BakedQuad> foodQuads = new java.util.ArrayList<>();
        foodQuads.addAll(mesh.opaque().subList(vesselOnly.opaque().size(), mesh.opaque().size()));
        foodQuads.addAll(mesh.translucent().subList(vesselOnly.translucent().size(), mesh.translucent().size()));
        assertFalse(foodQuads.isEmpty(), "rescued ramen must emit food quads");
        float maxFoodCenterY = Float.NEGATIVE_INFINITY;
        for (BakedQuad q : foodQuads) {
            assertTrue(q.centerY() >= 0.325f - 1e-5f,
                    "rescued food quad must sit at or above ramen soup, got y=" + q.centerY());
            maxFoodCenterY = Math.max(maxFoodCenterY, q.centerY());
        }
        assertTrue(maxFoodCenterY > 0.325f + 0.10f,
                "rescued food stack must rise above ramen soup, maxCenterY=" + maxFoodCenterY);

        // Already-grounded parts must remain untouched.
        DishVoxelSpec grounded = new DishVoxelSpec(
                VesselType.RAMEN,
                VesselType.RAMEN.defaultVesselColor(),
                VesselType.RAMEN.defaultRimColor(),
                VesselType.RAMEN.defaultFillColor(),
                List.of(
                        new VoxelPart("disc", 0f, 0.36f, 0f, 0.2f, 0.06f, 0.2f, 0.24f, 0f, 0f, 0f, 0f, 0xFFF2D38B),
                        new VoxelPart("dome", 0f, 0.44f, 0f, 0.2f, 0.10f, 0.2f, 0.15f, 0f, 0f, 0f, 0f, 0xFFC97B5E)),
                "ラーメン");
        assertEquals(grounded.parts(), DishVoxelMeshBuilder.resolveRenderParts(grounded));

        // Tall sunken stack compresses proportionally to fit below vesselMaxTopY.
        DishVoxelSpec tallSunken = new DishVoxelSpec(
                VesselType.PARFAIT,
                VesselType.PARFAIT.defaultVesselColor(),
                VesselType.PARFAIT.defaultRimColor(),
                VesselType.PARFAIT.defaultFillColor(),
                List.of(
                        new VoxelPart("disc", 0f, 0.15f, 0f, 0.2f, 0.20f, 0.2f, 0.15f, 0f, 0f, 0f, 0f, 0xFFFFC7D9),
                        new VoxelPart("cone", 0f, 0.72f, 0f, 0.2f, 0.30f, 0.2f, 0.10f, 0f, 0f, 0f, 0f, 0xFFE23B3B)),
                "パフェ");
        List<VoxelPart> compressed = DishVoxelMeshBuilder.resolveRenderParts(tallSunken);
        for (VoxelPart p : compressed) {
            float hy = DishVoxelMeshBuilder.partHalfExtentY(p);
            assertTrue(p.y() - hy >= 0.360f - 0.005f, "compressed bottom must not sink below parfait inner floor");
            assertTrue(p.y() + hy <= DishVoxelMeshBuilder.vesselMaxTopY(VesselType.PARFAIT) + 1e-4f,
                    "compressed top must fit inside vesselMaxTopY");
        }
    }

    @Test
    void vesselGeometryFloorAndMaxTopContractsMatchDesign() {
        assertEquals(0.085f, DishVoxelMeshBuilder.vesselTopY(VesselType.BOARD), 1e-6f);
        assertEquals(0.105f, DishVoxelMeshBuilder.vesselTopY(VesselType.PLATE), 1e-6f);
        assertEquals(0.325f, DishVoxelMeshBuilder.vesselTopY(VesselType.RAMEN), 1e-6f);
        assertEquals(0.135f, DishVoxelMeshBuilder.vesselTopY(VesselType.SKILLET), 1e-6f);
        assertEquals(0.275f, DishVoxelMeshBuilder.vesselTopY(VesselType.DONABE), 1e-6f);
        assertEquals(0.395f, DishVoxelMeshBuilder.vesselTopY(VesselType.CAULDRON), 1e-6f);
        assertEquals(0.425f, DishVoxelMeshBuilder.vesselTopY(VesselType.PARFAIT), 1e-6f);
        assertEquals(0.000f, DishVoxelMeshBuilder.vesselTopY(VesselType.NONE), 1e-6f);

        assertEquals(0.093f, DishVoxelMeshBuilder.foodFloorY(VesselType.BOARD), 1e-6f);
        assertEquals(0.105f, DishVoxelMeshBuilder.foodFloorY(VesselType.PLATE), 1e-6f);
        assertEquals(0.325f, DishVoxelMeshBuilder.foodFloorY(VesselType.RAMEN), 1e-6f);
        assertEquals(0.135f, DishVoxelMeshBuilder.foodFloorY(VesselType.SKILLET), 1e-6f);
        assertEquals(0.275f, DishVoxelMeshBuilder.foodFloorY(VesselType.DONABE), 1e-6f);
        assertEquals(0.395f, DishVoxelMeshBuilder.foodFloorY(VesselType.CAULDRON), 1e-6f);
        assertEquals(0.360f, DishVoxelMeshBuilder.foodFloorY(VesselType.PARFAIT), 1e-6f);
        assertEquals(0.000f, DishVoxelMeshBuilder.foodFloorY(VesselType.NONE), 1e-6f);

        assertEquals(0.85f, DishVoxelMeshBuilder.vesselMaxTopY(VesselType.BOARD), 1e-6f);
        assertEquals(0.85f, DishVoxelMeshBuilder.vesselMaxTopY(VesselType.PLATE), 1e-6f);
        assertEquals(0.85f, DishVoxelMeshBuilder.vesselMaxTopY(VesselType.SKILLET), 1e-6f);
        assertEquals(0.88f, DishVoxelMeshBuilder.vesselMaxTopY(VesselType.RAMEN), 1e-6f);
        assertEquals(0.88f, DishVoxelMeshBuilder.vesselMaxTopY(VesselType.DONABE), 1e-6f);
        assertEquals(0.88f, DishVoxelMeshBuilder.vesselMaxTopY(VesselType.CAULDRON), 1e-6f);
        assertEquals(0.88f, DishVoxelMeshBuilder.vesselMaxTopY(VesselType.NONE), 1e-6f);
        assertEquals(0.92f, DishVoxelMeshBuilder.vesselMaxTopY(VesselType.PARFAIT), 1e-6f);
    }

    @Test
    void minimumSizeZeroPointZeroZeroEightPreservedAndLowerClamped() {
        String json = "{\"vessel\":\"none\",\"parts\":["
                + "{\"shape\":\"sphere\",\"x\":0,\"y\":0.2,\"z\":0,\"w\":0.008,\"h\":0.008,\"d\":0.008,\"r\":0.008,\"color\":\"#222222\"},"
                + "{\"shape\":\"box\",\"x\":0.05,\"y\":0.2,\"z\":0,\"w\":0.001,\"h\":0.001,\"d\":0.001,\"color\":\"#EEEEEE\"}"
                + "]}";
        DishVoxelSpec spec = DishVoxelSpec.parse(null, null, null, null, json, "薬味");
        assertEquals(2, spec.parts().size());

        VoxelPart micro = spec.parts().get(0);
        assertEquals(0.008f, micro.w(), 1e-6f);
        assertEquals(0.008f, micro.h(), 1e-6f);
        assertEquals(0.008f, micro.d(), 1e-6f);
        assertEquals(0.008f, micro.r(), 1e-6f);

        VoxelPart clamped = spec.parts().get(1);
        assertEquals(0.008f, clamped.w(), 1e-6f);
        assertEquals(0.008f, clamped.h(), 1e-6f);
        assertEquals(0.008f, clamped.d(), 1e-6f);

        DishMesh mesh = DishVoxelMeshBuilder.buildFromVoxel(spec);
        assertEquals(36, mesh.quadCount());
        assertTrue(allFinite(mesh));
        assertAllOutwardCcw(mesh, "micro garnish");
    }

    @Test
    void ellipticalRadialPrimitivesRespectWidthDepthRatioAndAreOutwardCcw() {
        record EllipCase(String label, VoxelPart part) {}
        List<EllipCase> cases = List.of(
                new EllipCase("ellip-disc", new VoxelPart("disc", 0f, 0.30f, 0f, 0.40f, 0.08f, 0.20f, 0.24f, 0f, 0f, 0f, 0f, 0xFFCC6633)),
                new EllipCase("ellip-cone-frustum", new VoxelPart("cone", 0f, 0.35f, 0f, 0.40f, 0.14f, 0.20f, 0.22f, 0.12f, 0f, 0f, 0f, 0xFFFFAA33)),
                new EllipCase("ellip-cone-pointed", new VoxelPart("cone", 0f, 0.35f, 0f, 0.40f, 0.14f, 0.20f, 0.22f, 0f, 0f, 0f, 0f, 0xFFE23B3B)),
                new EllipCase("ellip-dome", new VoxelPart("dome", 0f, 0.32f, 0f, 0.40f, 0.16f, 0.20f, 0.24f, 0f, 0f, 0f, 0f, 0xFFFFF1DE)),
                new EllipCase("ellip-sphere", new VoxelPart("sphere", 0f, 0.40f, 0f, 0.40f, 0.18f, 0.20f, 0.24f, 0f, 0f, 0f, 0f, 0xFFE23B3B)));
        for (EllipCase c : cases) {
            DishVoxelSpec spec = new DishVoxelSpec(VesselType.NONE, 0, 0, 0, List.of(c.part()), c.label());
            DishMesh mesh = DishVoxelMeshBuilder.buildFromVoxel(spec);
            assertTrue(allFinite(mesh), c.label() + " must be finite");
            for (BakedQuad q : mesh.allQuads()) {
                assertFalse(q.isDegenerate(), c.label() + ": quad must be non-degenerate: " + q);
            }
            assertAllOutwardCcw(mesh, c.label());

            float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
            float minZ = Float.POSITIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
            for (BakedQuad q : mesh.allQuads()) {
                minX = Math.min(minX, Math.min(Math.min(q.x0(), q.x1()), Math.min(q.x2(), q.x3())));
                maxX = Math.max(maxX, Math.max(Math.max(q.x0(), q.x1()), Math.max(q.x2(), q.x3())));
                minZ = Math.min(minZ, Math.min(Math.min(q.z0(), q.z1()), Math.min(q.z2(), q.z3())));
                maxZ = Math.max(maxZ, Math.max(Math.max(q.z0(), q.z1()), Math.max(q.z2(), q.z3())));
            }
            float spanX = maxX - minX;
            float spanZ = maxZ - minZ;
            assertTrue(spanX > spanZ * 1.6f,
                    c.label() + ": X span must reflect 2:1 w/d ratio, spanX=" + spanX + " spanZ=" + spanZ);
        }
    }

    @Test
    void allVoxelSteppedVesselsMaintainInvariantsAndStrictCcw() {
        for (VesselType vessel : VesselType.values()) {
            if (vessel == VesselType.NONE) {
                continue;
            }
            DishVoxelSpec spec = DishVoxelSpec.ofVessel(vessel, "特製寿司");
            DishMesh mesh = DishVoxelMeshBuilder.buildFromVoxel(spec);
            assertTrue(allFinite(mesh), vessel + " must be finite");
            for (BakedQuad q : mesh.allQuads()) {
                assertFalse(q.isDegenerate(), vessel + ": quad must be non-degenerate: " + q);
            }
            assertAllOutwardCcw(mesh, vessel + " stepped voxel");
        }
        // Verify parfait highlighted rim ring (alpha=195) is present alongside translucent body.
        DishMesh parfait = DishVoxelMeshBuilder.buildFromVoxel(DishVoxelSpec.ofVessel(VesselType.PARFAIT, "パフェ"));
        assertTrue(parfait.translucent().stream().anyMatch(q -> q.alpha() == 195),
                "parfait stepped rim highlight ring expected");
        // Verify donabe stays legless and ramen/skillet retain unshaded fillColor.
        DishMesh donabe = DishVoxelMeshBuilder.buildFromVoxel(DishVoxelSpec.ofVessel(VesselType.DONABE, "鍋"));
        assertFalse(hasLegLikeQuad(donabe), "donabe must have no legs");
        DishMesh ramen = DishVoxelMeshBuilder.buildFromVoxel(DishVoxelSpec.ofVessel(VesselType.RAMEN, "ラーメン"));
        assertTrue(ramen.opaque().stream().anyMatch(q -> q.argb() == VesselType.RAMEN.defaultFillColor()),
                "ramen soup top must preserve unshaded fillColor");
        DishMesh skillet = DishVoxelMeshBuilder.buildFromVoxel(DishVoxelSpec.ofVessel(VesselType.SKILLET, "鉄板"));
        assertTrue(skillet.opaque().stream().anyMatch(q -> q.argb() == VesselType.SKILLET.defaultFillColor()),
                "skillet sauce top must preserve unshaded fillColor");
    }

    private static float[] quadBounds(BakedQuad q) {
        float minX = Math.min(Math.min(q.x0(), q.x1()), Math.min(q.x2(), q.x3()));
        float maxX = Math.max(Math.max(q.x0(), q.x1()), Math.max(q.x2(), q.x3()));
        float minY = Math.min(Math.min(q.y0(), q.y1()), Math.min(q.y2(), q.y3()));
        float maxY = Math.max(Math.max(q.y0(), q.y1()), Math.max(q.y2(), q.y3()));
        float minZ = Math.min(Math.min(q.z0(), q.z1()), Math.min(q.z2(), q.z3()));
        float maxZ = Math.max(Math.max(q.z0(), q.z1()), Math.max(q.z2(), q.z3()));
        return new float[] {minX, maxX, minY, maxY, minZ, maxZ};
    }

    private static void assertBoxesNonOverlapping(List<BakedQuad> quads, String label) {
        assertEquals(0, quads.size() % 6, label + ": expected groups of 6 box quads");
        int boxCount = quads.size() / 6;
        float[][] bounds = new float[boxCount][6];
        for (int b = 0; b < boxCount; b++) {
            float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
            float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
            float minZ = Float.POSITIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
            for (int f = 0; f < 6; f++) {
                float[] qb = quadBounds(quads.get(b * 6 + f));
                minX = Math.min(minX, qb[0]); maxX = Math.max(maxX, qb[1]);
                minY = Math.min(minY, qb[2]); maxY = Math.max(maxY, qb[3]);
                minZ = Math.min(minZ, qb[4]); maxZ = Math.max(maxZ, qb[5]);
            }
            bounds[b] = new float[] {minX, maxX, minY, maxY, minZ, maxZ};
        }
        for (int i = 0; i < boxCount; i++) {
            for (int j = i + 1; j < boxCount; j++) {
                boolean ox = bounds[i][1] > bounds[j][0] + 1e-6f && bounds[j][1] > bounds[i][0] + 1e-6f;
                boolean oy = bounds[i][3] > bounds[j][2] + 1e-6f && bounds[j][3] > bounds[i][2] + 1e-6f;
                boolean oz = bounds[i][5] > bounds[j][4] + 1e-6f && bounds[j][5] > bounds[i][4] + 1e-6f;
                assertFalse(ox && oy && oz, label + ": box " + i + " overlaps box " + j);
            }
        }
    }

    @Test
    void parfaitOpaqueDessertAndTranslucentGlassDoNotIntersect() {
        DishVoxelSpec vesselSpec = DishVoxelSpec.ofVessel(VesselType.PARFAIT, "パフェ");
        DishMesh vesselOnly = DishVoxelMeshBuilder.buildFromRgbaPixels(vesselSpec, null, 0, 0);
        assertFalse(vesselOnly.opaque().isEmpty(), "parfait opaque dessert layers expected");
        assertFalse(vesselOnly.translucent().isEmpty(), "parfait translucent glass expected");

        for (BakedQuad oq : vesselOnly.opaque()) {
            float[] ob = quadBounds(oq);
            for (BakedQuad tq : vesselOnly.translucent()) {
                float[] tb = quadBounds(tq);
                boolean yOverlap = ob[3] > tb[2] + 1e-6f && tb[3] > ob[2] + 1e-6f;
                if (yOverlap) {
                    boolean separatedX = ob[1] <= tb[0] - 0.004f || tb[1] <= ob[0] - 0.004f;
                    boolean separatedZ = ob[5] <= tb[4] - 0.004f || tb[5] <= ob[4] - 0.004f;
                    assertTrue(separatedX || separatedZ,
                            "parfait opaque dessert quad must not intersect translucent glass quad in X/Z");
                }
            }
        }
    }

    @Test
    void minimumSizeAndExtremeEllipsesRemainNonDegenerateNonOverlappingAndOutwardCcw() {
        record Case(String label, VoxelPart part, int expectedQuads, boolean checkDomeYBounds) {}
        List<Case> cases = List.of(
                new Case("min-dome", new VoxelPart("dome", 0f, 0.20f, 0f, 0.008f, 0.008f, 0.008f, 0.008f, 0f, 0f, 0f, 0f, 0xFFFFF1DE), 42, true),
                new Case("min-cone-pointed", new VoxelPart("cone", 0f, 0.20f, 0f, 0.008f, 0.008f, 0.008f, 0.008f, 0f, 0f, 0f, 0f, 0xFFE23B3B), 42, false),
                new Case("min-cone-frustum", new VoxelPart("cone", 0f, 0.20f, 0f, 0.008f, 0.008f, 0.008f, 0.008f, 0.006f, 0f, 0f, 0f, 0xFFFFAA33), 54, false),
                new Case("extreme-ellip-disc", new VoxelPart("disc", 0f, 0.20f, 0f, 0.40f, 0.008f, 0.04f, 0.08f, 0f, 0f, 0f, 0f, 0xFFCC6633), 18, false),
                new Case("extreme-ellip-disc-rz004", new VoxelPart("disc", 0f, 0.20f, 0f, 0.40f, 0.008f, 0.02f, 0.08f, 0f, 0f, 0f, 0f, 0xFFCC6633), 18, false),
                new Case("extreme-ellip-cone-frustum", new VoxelPart("cone", 0f, 0.20f, 0f, 0.40f, 0.02f, 0.04f, 0.08f, 0.04f, 0f, 0f, 0f, 0xFFFFAA33), 54, false));
        for (Case c : cases) {
            DishVoxelSpec spec = new DishVoxelSpec(VesselType.NONE, 0, 0, 0, List.of(c.part()), c.label());
            DishMesh mesh = DishVoxelMeshBuilder.buildFromVoxel(spec);
            assertEquals(c.expectedQuads(), mesh.quadCount(), c.label() + ": unexpected quad count");
            assertTrue(allFinite(mesh), c.label() + ": must be finite");
            for (BakedQuad q : mesh.allQuads()) {
                assertFalse(q.isDegenerate(), c.label() + ": quad must be non-degenerate: " + q);
                double nLen = Math.sqrt((double) q.nx() * q.nx() + (double) q.ny() * q.ny() + (double) q.nz() * q.nz());
                assertTrue(Double.isFinite(nLen) && nLen > 1e-8, c.label() + ": normal length must be > 1e-8");
            }
            assertAllOutwardCcw(mesh, c.label());
            assertBoxesNonOverlapping(mesh.opaque(), c.label());
            if (c.checkDomeYBounds()) {
                float minAllowedY = c.part().y() - c.part().h() * 0.5f - 1e-6f;
                float maxAllowedY = c.part().y() + c.part().h() * 0.5f + 1e-6f;
                for (BakedQuad q : mesh.allQuads()) {
                    float[] qb = quadBounds(q);
                    assertTrue(qb[2] >= minAllowedY && qb[3] <= maxAllowedY,
                            c.label() + ": dome vertex Y out of [" + minAllowedY + ", " + maxAllowedY + "]: [" + qb[2] + ", " + qb[3] + "]");
                }
            }
        }
    }

    @Test
    void liquidSurfaceAndVesselWallRingDoNotIntersectForAllLiquidVessels() {
        // Pure primary RGB channels remain mutually exclusive under directional shading (0.55..1.00).
        int vesselColor = 0xFFFF0000;
        int rimColor = 0xFF00FF00;
        int fillColor = 0xFF0000FF;
        for (VesselType vessel : List.of(VesselType.RAMEN, VesselType.SKILLET, VesselType.DONABE, VesselType.CAULDRON)) {
            DishVoxelSpec spec = new DishVoxelSpec(vessel, vesselColor, rimColor, fillColor, List.of(), vessel.id());
            DishMesh vesselOnly = DishVoxelMeshBuilder.buildFromRgbaPixels(spec, null, 0, 0);
            List<BakedQuad> fillQuads = new java.util.ArrayList<>();
            List<BakedQuad> rimQuads = new java.util.ArrayList<>();
            float fillMinY = Float.POSITIVE_INFINITY;
            for (BakedQuad q : vesselOnly.opaque()) {
                int r = (q.argb() >>> 16) & 0xFF;
                int g = (q.argb() >>> 8) & 0xFF;
                int b = q.argb() & 0xFF;
                if (r == 0 && g == 0 && b > 0) {
                    fillQuads.add(q);
                    fillMinY = Math.min(fillMinY, quadBounds(q)[2]);
                } else if (r == 0 && g > 0 && b == 0) {
                    rimQuads.add(q);
                }
            }
            assertEquals(30, fillQuads.size(), vessel + ": expected 5-box fill disc (30 quads)");
            assertFalse(rimQuads.isEmpty(), vessel + ": expected rimColor quads");

            for (BakedQuad fq : fillQuads) {
                float[] fb = quadBounds(fq);
                for (BakedQuad rq : rimQuads) {
                    float[] rb = quadBounds(rq);
                    boolean oy = fb[3] > rb[2] + 1e-6f && rb[3] > fb[2] + 1e-6f;
                    if (oy) {
                        boolean ox = fb[1] > rb[0] + 1e-6f && rb[1] > fb[0] + 1e-6f;
                        boolean oz = fb[5] > rb[4] + 1e-6f && rb[5] > fb[4] + 1e-6f;
                        assertFalse(ox && oz,
                                vessel + ": fillColor quad intersects rimColor quad in X/Z while overlapping Y");
                    }
                }
            }

            List<BakedQuad> wallRingQuads = new java.util.ArrayList<>();
            for (BakedQuad rq : rimQuads) {
                if (quadBounds(rq)[2] >= fillMinY - 1e-5f && Math.abs(rq.centerX()) <= 0.465f) {
                    wallRingQuads.add(rq);
                }
            }
            assertEquals(72, wallRingQuads.size(), vessel + ": expected 12-box rim wall ring (72 quads)");
            List<BakedQuad> fillAndWall = new java.util.ArrayList<>(fillQuads.size() + wallRingQuads.size());
            fillAndWall.addAll(fillQuads);
            fillAndWall.addAll(wallRingQuads);
            assertBoxesNonOverlapping(fillAndWall, vessel + " fill + 12-box wall ring");
        }
    }

    @Test
    void vesselWallRingTwelveBoxesNeverOverlap() {
        record RingCase(String label, float yBottom, float yTop, float rIn, float rOut, boolean translucent) {}
        List<RingCase> cases = List.of(
                new RingCase("plate", 0.105f, 0.122f, 0.385f, 0.460f, false),
                new RingCase("ramen", 0.320f, 0.348f, 0.380f, 0.450f, false),
                new RingCase("skillet", 0.130f, 0.155f, 0.360f, 0.425f, false),
                new RingCase("donabe", 0.270f, 0.305f, 0.370f, 0.440f, false),
                new RingCase("cauldron", 0.390f, 0.425f, 0.390f, 0.460f, false),
                new RingCase("parfait-low", 0.190f, 0.310f, 0.190f, 0.230f, true),
                new RingCase("parfait-mid", 0.310f, 0.425f, 0.250f, 0.295f, true),
                new RingCase("parfait-rim", 0.425f, 0.455f, 0.265f, 0.315f, true),
                new RingCase("tiny", 0.100f, 0.120f, 0.020f, 0.035f, false));
        for (RingCase c : cases) {
            DishMesh ring = DishVoxelMeshBuilder.buildVesselWallRingForTest(
                    c.yBottom(), c.yTop(), c.rIn(), c.rOut(), c.translucent() ? 0xA0FFFFFF : 0xFFFFFFFF, c.translucent());
            assertEquals(72, ring.quadCount(), c.label() + ": expected 12 boxes * 6 quads");
            assertTrue(allFinite(ring), c.label() + ": quads must be finite");
            for (BakedQuad q : ring.allQuads()) {
                assertFalse(q.isDegenerate(), c.label() + ": quad must be non-degenerate");
            }
            assertAllOutwardCcw(ring, c.label() + " wall ring");
            assertBoxesNonOverlapping(ring.allQuads(), c.label() + " wall ring");
        }
    }
}
