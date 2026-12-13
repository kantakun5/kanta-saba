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
    void parseSkipsInvalidElementsAndCapsAt32Parts() {
        StringBuilder sb = new StringBuilder("{\"parts\":[");
        sb.append("\"junk\", 42, null,");
        sb.append("{\"shape\":\"box\",\"x\":1e999,\"y\":0.3,\"z\":0,\"w\":0.2,\"h\":0.1,\"d\":0.2},");
        for (int i = 0; i < 40; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"shape\":\"box\",\"x\":0,\"y\":0.3,\"z\":0,\"w\":0.1,\"h\":0.05,\"d\":0.1,\"color\":\"#112233\"}");
        }
        sb.append("]}");
        DishVoxelSpec spec = DishVoxelSpec.parse("plate", null, null, null, sb.toString(), "x");
        assertEquals(32, spec.parts().size(), "valid parts must be capped at the 32-part limit");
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
}
