package dev.fugu.cooking.visual;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.cooking.companion.MiniJson;
import dev.fugu.cooking.core.CookingConfig;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CookingVisualAiClientTest {

    @Test
    void loopbackUrlAcceptsIpv6BracketsAnd127Slash8Only() {
        assertTrue(CookingVisualAiClient.isLoopbackUrl("http://[::1]:28895/v1"));
        assertTrue(CookingVisualAiClient.isLoopbackUrl("http://[0:0:0:0:0:0:0:1]:28895/v1"));
        assertTrue(CookingVisualAiClient.isLoopbackUrl("http://127.0.0.1:28895/v1"));
        assertTrue(CookingVisualAiClient.isLoopbackUrl("http://127.5.0.9:28895/v1"));
        assertTrue(CookingVisualAiClient.isLoopbackUrl("https://localhost:28895/v1"));
        assertTrue(CookingVisualAiClient.isLoopbackUrl("http://LOCALHOST:28895/v1"));

        assertFalse(CookingVisualAiClient.isLoopbackUrl("http://foo.localhost:28895/v1"));
        assertFalse(CookingVisualAiClient.isLoopbackUrl("http://sub.localhost:28895/v1"));
        assertFalse(CookingVisualAiClient.isLoopbackUrl("file://localhost/tmp/x"));
        assertFalse(CookingVisualAiClient.isLoopbackUrl("ftp://127.0.0.1/x"));
        assertFalse(CookingVisualAiClient.isLoopbackUrl("http://example.com/v1"));
        assertFalse(CookingVisualAiClient.isLoopbackUrl("http://128.0.0.1/v1"));
        assertFalse(CookingVisualAiClient.isLoopbackUrl("http://[::2]/v1"));
        assertFalse(CookingVisualAiClient.isLoopbackUrl(null));
        assertFalse(CookingVisualAiClient.isLoopbackUrl(""));
        assertFalse(CookingVisualAiClient.isLoopbackUrl("not a url"));
    }

    private static String visualJson(String palette1) {
        List<Object> rows = new ArrayList<>();
        rows.add("111111111111111111111111");
        rows.add("111111111111111111111111");
        for (int i = 2; i < 24; i++) {
            rows.add(".".repeat(24));
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("vessel", "plate");
        root.put("palette", Map.of("1", palette1));
        root.put("icon_24", rows);
        Map<String, Object> part = new LinkedHashMap<>();
        part.put("shape", "box");
        part.put("color", "#FF0000");
        root.put("parts", List.of(part));
        return MiniJson.stringify(root);
    }

    @Test
    void parseVisualJsonIgnoresFullyTransparentPaletteColors() {
        // 48 non-'.' cells, but the only palette color is #RRGGBBAA with alpha 00.
        assertTrue(CookingVisualAiClient.parseVisualJson(visualJson("#FF000000"), true).isEmpty());
        assertTrue(CookingVisualAiClient.parseVisualJson(visualJson("#FF00001F"), true).isEmpty());
        // Opaque form counts, and alpha exactly 32 counts as visible.
        assertTrue(CookingVisualAiClient.parseVisualJson(visualJson("#FF0000"), true).isPresent());
        assertTrue(CookingVisualAiClient.parseVisualJson(visualJson("#FF000020"), true).isPresent());
    }

    private static Map<String, Object> partMap(
            String shape, double x, double y, double z, double w, double h, double d, double r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("shape", shape);
        m.put("x", x);
        m.put("y", y);
        m.put("z", z);
        m.put("w", w);
        m.put("h", h);
        m.put("d", d);
        m.put("r", r);
        m.put("color", "#E8C589");
        m.put("alpha", 255);
        return m;
    }

    private static String voxelPayload(String vessel, List<Map<String, Object>> parts) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("vessel", vessel);
        root.put("parts", parts);
        return MiniJson.stringify(root);
    }

    @Test
    void parseVisualJsonAllowsUpTo96PartsAndTruncates110To96() {
        List<Map<String, Object>> input = new ArrayList<>();
        for (int i = 0; i < 110; i++) {
            input.add(partMap("box", (i % 10 - 5) * 0.06, 0.16, (i / 10 - 5) * 0.05, 0.04, 0.04, 0.04, 0.02));
        }
        var parsed = CookingVisualAiClient.parseVisualJson(voxelPayload("plate", input), false).orElseThrow();
        assertEquals(96, CookingVisualAiClient.MAX_PARTS);
        assertEquals(96, parsed.parts().size());
        assertTrue(parsed.voxelJson().length() < 20_000, "compact JSON len=" + parsed.voxelJson().length());
    }

    @Test
    void parses5PrimitivesAliasesRotationsRTopClampingAndCompactJsonRoundTrip() {
        assertEquals("box", CookingVisualAiClient.normalizeShape("cube"));
        assertEquals("disc", CookingVisualAiClient.normalizeShape("cylinder"));
        assertEquals("dome", CookingVisualAiClient.normalizeShape("hemisphere"));
        assertEquals("cone", CookingVisualAiClient.normalizeShape("taper"));
        assertEquals("sphere", CookingVisualAiClient.normalizeShape("ball"));
        assertEquals("box", CookingVisualAiClient.normalizeShape("unknown_shape"));

        Map<String, Object> pBox = partMap("box", 0.0, 0.20, 0.0, 0.30, 0.08, 0.20, 0.15);
        Map<String, Object> pDisc = new LinkedHashMap<>();
        pDisc.put("shape", "cylinder");
        pDisc.put("y", 0.20);
        pDisc.put("w", 0.40);
        pDisc.put("d", 0.24);
        pDisc.put("h", 0.06);
        pDisc.put("color", "#D99044");
        // r omitted -> max(w, d)/2 = 0.20
        Map<String, Object> pCone = partMap("taper", 0.1, 0.30, 0.0, 0.2, 0.18, 0.2, 0.14);
        pCone.put("r_top", 0.045);
        pCone.put("rTop", 0.99); // r_top must win over rTop
        pCone.put("rx", 25.0);
        pCone.put("ry", -45.0);
        pCone.put("rz", 500.0); // clamped to 360.0

        Map<String, Object> pDome = partMap("hemisphere", -0.1, 0.25, 0.1, 0.2, 0.12, 0.2, 0.11);
        pDome.put("rTop", 0.08);
        pDome.put("rxDeg", -500.0); // clamped to -360.0
        pDome.put("ryDeg", 90.0);
        pDome.put("rzDeg", 15.0);

        Map<String, Object> pSphere = partMap("ball", 0.0, 0.35, -0.1, 0.16, 0.14, 0.16, 0.08);
        pSphere.put("rotX", 10.0);
        pSphere.put("rotY", 20.0);
        pSphere.put("rotZ", -10.0);

        var parsed = CookingVisualAiClient.parseVisualJson(
                voxelPayload("plate", List.of(pBox, pDisc, pCone, pDome, pSphere)), false).orElseThrow();
        assertEquals(5, parsed.parts().size());
        assertEquals("box", parsed.parts().get(0).shape());
        assertEquals("disc", parsed.parts().get(1).shape());
        assertEquals(0.20, parsed.parts().get(1).r(), 1e-6);
        assertEquals("cone", parsed.parts().get(2).shape());
        assertEquals(0.045, parsed.parts().get(2).rTop(), 1e-6);
        assertEquals(25.0, parsed.parts().get(2).rx(), 1e-6);
        assertEquals(-45.0, parsed.parts().get(2).ry(), 1e-6);
        assertEquals(360.0, parsed.parts().get(2).rz(), 1e-6);
        assertEquals("dome", parsed.parts().get(3).shape());
        assertEquals(-360.0, parsed.parts().get(3).rx(), 1e-6);
        assertEquals(90.0, parsed.parts().get(3).ry(), 1e-6);
        assertEquals(15.0, parsed.parts().get(3).rz(), 1e-6);
        assertEquals("sphere", parsed.parts().get(4).shape());

        // Compact JSON omits rx/rz when 0 and r_top for non-cone, and round-trips via regroundVoxelJson.
        String json = parsed.voxelJson();
        assertTrue(json.contains("\"r_top\":0.045"), json);
        Optional<String> roundTripped = CookingVisualAiClient.regroundVoxelJson(VesselPreset.PLATE, json);
        assertTrue(roundTripped.isPresent());
        @SuppressWarnings("unchecked")
        List<Object> arr = (List<Object>) MiniJson.parse(roundTripped.get());
        assertEquals(5, arr.size());
        @SuppressWarnings("unchecked")
        Map<String, Object> firstMap = (Map<String, Object>) arr.get(0);
        assertFalse(firstMap.containsKey("rx"));
        assertFalse(firstMap.containsKey("rz"));
        assertFalse(firstMap.containsKey("r_top"));

        // Legacy 11-arg VoxelPart constructor remains compatible.
        var legacy = new CookingVisualAiClient.VoxelPart(
                "box", 0.0, 0.2, 0.0, 0.2, 0.1, 0.2, 0.1, 45.0, "#FFFFFF", 255);
        assertEquals(0.0, legacy.rTop());
        assertEquals(0.0, legacy.rx());
        assertEquals(45.0, legacy.ry());
        assertEquals(0.0, legacy.rz());
    }

    @Test
    void groundsBuriedRamenPartsPreservingRelativeOffsets() {
        List<Map<String, Object>> parts = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            // Deliberately buried below ramen foodFloorY (0.325) with staggered heights.
            double y = 0.08 + i * 0.015;
            parts.add(partMap(i % 2 == 0 ? "box" : "dome", 0.0, y, 0.0, 0.2, 0.06, 0.2, 0.1));
        }
        var parsed = CookingVisualAiClient.parseVisualJson(voxelPayload("ramen", parts), false).orElseThrow();
        assertEquals(15, parsed.parts().size());
        double floor = VesselPreset.RAMEN.foodFloorY();
        for (int i = 0; i < parsed.parts().size(); i++) {
            var p = parsed.parts().get(i);
            double bottom = p.y() - CookingVisualAiClient.partHalfExtentY(p);
            assertTrue(bottom >= floor - 0.005, "part " + i + " bottom=" + bottom);
            if (i > 0) {
                double delta = parsed.parts().get(i).y() - parsed.parts().get(i - 1).y();
                assertEquals(0.015, delta, 1e-4);
            }
        }
    }

    @Test
    void landsFloatingPartsPreservesParfaitInnerLayerCompressesCeilingAndProtectsTiltedParts() {
        // 1. Floating parts on PLATE (foodFloorY = 0.105) land cleanly on the plate.
        var floating = List.of(
                partMap("disc", 0.0, 0.45, 0.0, 0.4, 0.06, 0.4, 0.20),
                partMap("dome", 0.0, 0.52, 0.0, 0.2, 0.08, 0.2, 0.10));
        var landed = CookingVisualAiClient.parseVisualJson(voxelPayload("plate", floating), false).orElseThrow();
        double plateBottom = landed.parts().get(0).y() - CookingVisualAiClient.partHalfExtentY(landed.parts().get(0));
        assertEquals(VesselPreset.PLATE.foodFloorY(), plateBottom, 1e-4);
        assertEquals(0.07, landed.parts().get(1).y() - landed.parts().get(0).y(), 1e-4);

        // 2. Parfait inner layer (0.360..0.425) is not crushed or unnecessarily shifted.
        var parfait = List.of(
                partMap("disc", 0.0, 0.390, 0.0, 0.3, 0.05, 0.3, 0.16), // bottom=0.365 in [0.360, 0.440]
                partMap("dome", 0.0, 0.490, 0.0, 0.3, 0.12, 0.3, 0.15));
        var parfaitParsed = CookingVisualAiClient.parseVisualJson(voxelPayload("parfait", parfait), false).orElseThrow();
        assertEquals(0.390, parfaitParsed.parts().get(0).y(), 1e-4);
        assertEquals(0.05, parfaitParsed.parts().get(0).h(), 1e-4);

        // 3. Ceiling overflow compresses proportionally around foodFloorY.
        var tall = List.of(
                partMap("disc", 0.0, 0.365, 0.0, 0.4, 0.08, 0.4, 0.20),
                partMap("cone", 0.0, 0.850, 0.0, 0.2, 0.30, 0.2, 0.10)); // top = 1.00 > 0.88
        var compressed = CookingVisualAiClient.parseVisualJson(voxelPayload("ramen", tall), false).orElseThrow();
        double maxTop = 0.0;
        for (var p : compressed.parts()) {
            maxTop = Math.max(maxTop, p.y() + CookingVisualAiClient.partHalfExtentY(p));
            assertTrue(p.y() - CookingVisualAiClient.partHalfExtentY(p) >= VesselPreset.RAMEN.foodFloorY() - 0.005);
        }
        assertTrue(maxTop <= VesselPreset.RAMEN.maxTopY() + 1e-4, "maxTop=" + maxTop);

        // 4. Tilted part (rx=45) accounts for rotated vertical extent so bottom does not sink below floor.
        Map<String, Object> tilted = partMap("box", 0.0, 0.35, 0.0, 0.24, 0.04, 0.30, 0.15);
        tilted.put("rx", 45.0);
        var tiltedParsed = CookingVisualAiClient.parseVisualJson(voxelPayload("ramen", List.of(tilted)), false).orElseThrow();
        var tp = tiltedParsed.parts().get(0);
        double tiltedBottom = tp.y() - CookingVisualAiClient.partHalfExtentY(tp);
        assertTrue(tiltedBottom >= VesselPreset.RAMEN.foodFloorY() - 0.005, "tiltedBottom=" + tiltedBottom);
    }

    @Test
    void promptsContainAll8VesselFloors5ShapesAndDegreeRule() {
        String pairPrompt = CookingVisualAiClient.buildPairSystemPrompt();
        String voxelPrompt = CookingVisualAiClient.buildVoxelSystemPrompt();
        for (String prompt : List.of(pairPrompt, voxelPrompt)) {
            for (VesselPreset v : VesselPreset.values()) {
                assertTrue(prompt.contains(v.id()), "missing vessel " + v.id());
                assertTrue(prompt.contains(String.format(java.util.Locale.ROOT, "%.3f", v.foodFloorY())),
                        "missing floorY for " + v.id());
            }
            for (String shape : List.of("box", "disc", "cone", "dome", "sphere")) {
                assertTrue(prompt.contains(shape), "missing shape " + shape);
            }
            assertTrue(prompt.contains("度数法"), "missing degrees instruction");
            assertTrue(prompt.contains("±22.5"), "missing Blockbench grid angle guidance");
            assertTrue(prompt.contains("±45"), "missing 45-degree accent angle guidance");
            assertTrue(prompt.contains("96"), "missing 96 part cap");
            assertTrue(prompt.contains("楕円"), "missing ellipse guidance");
            assertTrue(prompt.contains("0.018〜0.032"), "missing Minecraft dot garnish size guidance");
            assertTrue(prompt.contains("親具材の表面に接する"), "missing surface contact rule for seeds/garnish");
            assertTrue(prompt.contains("75〜92%"), "missing vessel fill balance guidance");
            assertTrue(prompt.contains("湯気・煙の球"), "missing anti-steam-sphere rule");
            assertTrue(prompt.contains("数珠状に並べず"), "missing continuous silhouette rule");
            assertTrue(prompt.contains("斜め box を環状に"), "missing anti-angled-box-ring pizza crust rule");
            assertTrue(prompt.contains("0.86"), "missing top margin guide");
            assertTrue(prompt.contains("比率ではない"), "missing cone absolute r_top rule");
            assertTrue(prompt.contains("段積み"), "missing stepped voxel stacking guidance");
            assertTrue(prompt.contains("ドット円"), "missing pixel dot-circle disc guidance");
            assertTrue(prompt.contains("ボクセル"), "missing voxel guidance");
            assertTrue(prompt.contains("約半分以上"), "missing box ratio guidance");
            assertTrue(prompt.contains("ブロック感"), "missing blocky aesthetic guidance");
            assertTrue(prompt.contains("fill_color に任せ"), "missing fill_color flat soup guidance");
            assertFalse(prompt.contains("8角"), "legacy 8-sided wording must be removed");
            assertFalse(prompt.contains("8 角"), "legacy 8-sided spaced wording must be removed");
            assertFalse(prompt.contains("16角"), "legacy 16-sided wording must be removed");
            assertFalse(prompt.contains("16 角"), "legacy 16-sided spaced wording must be removed");
            assertFalse(prompt.contains("艶・湯気"), "legacy steam hint must be removed");
        }
        assertTrue(pairPrompt.contains("24〜42パーツ"), "missing golden balance pair part count");
        assertTrue(voxelPrompt.contains("20〜36パーツ"), "missing golden balance voxel part count");
        // Verify user prompt includes vessel geometry spec for hint.
        List<String> capturedBodies = new ArrayList<>();
        CookingVisualAiClient.Transport capture = (url, bearer, body, timeout) -> {
            capturedBodies.add(body);
            return new CookingVisualAiClient.Result(500, "stop");
        };
        try (CookingVisualAiClient client = new CookingVisualAiClient(
                CookingConfig.defaults(), null, null, capture, null)) {
            client.generateAiVisualSync("特製ラーメン", "ai:1", "ramen");
        }
        assertFalse(capturedBodies.isEmpty());
        assertTrue(capturedBodies.get(0).contains("0.325"), capturedBodies.get(0));
    }

    private static String iconVisualWithRows(List<String> rows, Map<String, String> palette) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("vessel", "plate");
        root.put("palette", palette);
        root.put("icon_24", rows);
        root.put("parts", List.of(partMap("box", 0.0, 0.16, 0.0, 0.3, 0.08, 0.3, 0.15)));
        return MiniJson.stringify(root);
    }

    @Test
    void parseVisualJsonRescuesMinorIcon24RowLengthDriftAndRejectsInvalid() {
        Map<String, String> palette = Map.of("1", "#FF0000", "2", "#00FF00");
        List<String> rescuedRows = new ArrayList<>();
        rescuedRows.add("." + "1".repeat(24));                // 25 chars with leading '.' -> trim '.'
        rescuedRows.add("2" + "1".repeat(24) + "2");          // 26 chars without '.' -> center 24
        rescuedRows.add("1".repeat(23));                      // 23 chars -> 1 right '.' pad
        rescuedRows.add("1".repeat(22));                      // 22 chars -> 1 left + 1 right '.' pad
        for (int i = 4; i < 24; i++) {
            rescuedRows.add(".".repeat(24));
        }
        var rescued = CookingVisualAiClient.parseVisualJson(iconVisualWithRows(rescuedRows, palette), true).orElseThrow();
        assertEquals(24, rescued.icon24().size());
        assertEquals("1".repeat(24), rescued.icon24().get(0));
        assertEquals("1".repeat(24), rescued.icon24().get(1));
        assertEquals("1".repeat(23) + ".", rescued.icon24().get(2));
        assertEquals("." + "1".repeat(22) + ".", rescued.icon24().get(3));

        // 21 chars -> rejected
        List<String> tooShort = new ArrayList<>(rescuedRows);
        tooShort.set(0, "1".repeat(21));
        assertTrue(CookingVisualAiClient.parseVisualJson(iconVisualWithRows(tooShort, palette), true).isEmpty());

        // 27 chars -> rejected
        List<String> tooLong = new ArrayList<>(rescuedRows);
        tooLong.set(0, ".".repeat(3) + "1".repeat(24));
        assertTrue(CookingVisualAiClient.parseVisualJson(iconVisualWithRows(tooLong, palette), true).isEmpty());

        // Unknown palette char -> rejected
        List<String> unknownChar = new ArrayList<>(rescuedRows);
        unknownChar.set(0, "?" + "1".repeat(23));
        assertTrue(CookingVisualAiClient.parseVisualJson(iconVisualWithRows(unknownChar, palette), true).isEmpty());

        // 23 rows -> rejected
        List<String> only23Rows = rescuedRows.subList(0, 23);
        assertTrue(CookingVisualAiClient.parseVisualJson(iconVisualWithRows(only23Rows, palette), true).isEmpty());
    }

    @Test
    void parseVisualJsonRescuesConeRatioRTopAndPreservesValidTapers() {
        Map<String, Object> ratio1 = partMap("cone", 0.0, 0.25, 0.0, 0.176, 0.12, 0.176, 0.088);
        ratio1.put("r_top", 0.36);
        Map<String, Object> ratio2 = partMap("cone", 0.1, 0.25, 0.0, 0.040, 0.10, 0.040, 0.020);
        ratio2.put("r_top", 0.55);
        Map<String, Object> normalTaper = partMap("cone", -0.1, 0.25, 0.0, 0.20, 0.12, 0.20, 0.10);
        normalTaper.put("r_top", 0.04);
        Map<String, Object> gentleReverse = partMap("cone", 0.0, 0.25, 0.1, 0.24, 0.12, 0.24, 0.12);
        gentleReverse.put("r_top", 0.16);

        var parsed = CookingVisualAiClient.parseVisualJson(
                voxelPayload("plate", List.of(ratio1, ratio2, normalTaper, gentleReverse)), false).orElseThrow();
        assertEquals(4, parsed.parts().size());
        assertEquals(0.088 * 0.36, parsed.parts().get(0).rTop(), 1e-6);
        assertEquals(0.020 * 0.55, parsed.parts().get(1).rTop(), 1e-6);
        assertEquals(0.04, parsed.parts().get(2).rTop(), 1e-6);
        assertEquals(0.16, parsed.parts().get(3).rTop(), 1e-6);

        // Idempotent through regroundVoxelJson.
        String regrounded = CookingVisualAiClient.regroundVoxelJson(VesselPreset.RAMEN, parsed.voxelJson()).orElseThrow();
        var reparsed = CookingVisualAiClient.parseVisualJson(
                "{\"vessel\":\"ramen\",\"parts\":" + regrounded + "}", false).orElseThrow();
        assertEquals(parsed.parts().get(0).rTop(), reparsed.parts().get(0).rTop(), 1e-4);
        assertEquals(parsed.parts().get(1).rTop(), reparsed.parts().get(1).rTop(), 1e-4);
        assertEquals(0.04, reparsed.parts().get(2).rTop(), 1e-4);
        assertEquals(0.16, reparsed.parts().get(3).rTop(), 1e-4);
    }

    @Test
    void parsesMicroSizes0008Clamps0001AndPreservesEllipticalWD() {
        Map<String, Object> microPepper = partMap("sphere", 0.02, 0.16, 0.01, 0.008, 0.008, 0.008, 0.008);
        Map<String, Object> subMinSesame = partMap("box", -0.02, 0.16, -0.01, 0.001, 0.001, 0.001, 0.001);
        Map<String, Object> ellipseShari = partMap("dome", 0.0, 0.15, 0.0, 0.16, 0.07, 0.08, 0.08);
        Map<String, Object> ellipseEgg = partMap("sphere", 0.08, 0.22, 0.04, 0.14, 0.09, 0.09, 0.07);

        var parsed = CookingVisualAiClient.parseVisualJson(
                voxelPayload("plate", List.of(microPepper, subMinSesame, ellipseShari, ellipseEgg)), false).orElseThrow();
        assertEquals(4, parsed.parts().size());

        var p0 = parsed.parts().get(0);
        assertEquals(0.008, p0.w(), 1e-6);
        assertEquals(0.008, p0.h(), 1e-6);
        assertEquals(0.008, p0.d(), 1e-6);
        assertEquals(0.008, p0.r(), 1e-6);

        var p1 = parsed.parts().get(1);
        assertEquals(0.008, p1.w(), 1e-6);
        assertEquals(0.008, p1.h(), 1e-6);
        assertEquals(0.008, p1.d(), 1e-6);
        assertEquals(0.008, p1.r(), 1e-6);

        var p2 = parsed.parts().get(2);
        assertEquals("dome", p2.shape());
        assertEquals(0.16, p2.w(), 1e-6);
        assertEquals(0.08, p2.d(), 1e-6);
        assertEquals(0.08, p2.r(), 1e-6);

        var p3 = parsed.parts().get(3);
        assertEquals("sphere", p3.shape());
        assertEquals(0.14, p3.w(), 1e-6);
        assertEquals(0.09, p3.d(), 1e-6);
        assertEquals(0.07, p3.r(), 1e-6);

        // Round-trip via regroundVoxelJson keeps micro 0.008 and elliptical w != d intact.
        String regrounded = CookingVisualAiClient.regroundVoxelJson(VesselPreset.BOARD, parsed.voxelJson()).orElseThrow();
        var reparsed = CookingVisualAiClient.parseVisualJson(
                "{\"vessel\":\"board\",\"parts\":" + regrounded + "}", false).orElseThrow();
        assertEquals(0.008, reparsed.parts().get(0).r(), 1e-4);
        assertEquals(0.16, reparsed.parts().get(2).w(), 1e-4);
        assertEquals(0.08, reparsed.parts().get(2).d(), 1e-4);
        assertEquals(0.08, reparsed.parts().get(2).r(), 1e-4);
        assertEquals(0.14, reparsed.parts().get(3).w(), 1e-4);
        assertEquals(0.09, reparsed.parts().get(3).d(), 1e-4);
    }
}
