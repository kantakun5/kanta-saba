package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.CustomModelAst;
import java.util.List;
import org.junit.jupiter.api.Test;

class ModelAstParserTest {

    /** Minimal valid 1x1 box JSON (R16, one material, one quad-less box = 6 quads). */
    private static String boxJson() {
        return """
                {"astVersion":1,"footprint":{"widthCells":1,"depthCells":1},"resolution":"R16",
                 "materials":[{"id":"mat","colorRgb":3368601,"texture":[{"kind":"FILL","colorRgb":3368601}]}],
                 "vertices":[[0,0,0],[16,0,0],[16,0,16],[0,0,16],[0,16,0],[16,16,0],[16,16,16],[0,16,16]],
                 "polygons":[
                   {"vertices":[0,1,2,3],"material":"mat"},
                   {"vertices":[4,7,6,5],"material":"mat"},
                   {"vertices":[0,4,5,1],"material":"mat"},
                   {"vertices":[3,2,6,7],"material":"mat"},
                   {"vertices":[0,3,7,4],"material":"mat"},
                   {"vertices":[1,5,6,2],"material":"mat"}]}
                """;
    }

    private static String withTexture(String textureJson) {
        return boxJson().replace(
                "\"texture\":[{\"kind\":\"FILL\",\"colorRgb\":3368601}]",
                "\"texture\":" + textureJson);
    }

    @Test
    void parsesMinimalBoxAndAppliesDefaults() {
        CustomModelAst ast = ModelAstParser.parse(boxJson());
        assertEquals(1, ast.astVersion());
        assertEquals(new CustomModelAst.Footprint(1, 1), ast.footprint());
        assertEquals(BlockResolution.R16, ast.resolution());
        assertEquals(1, ast.materials().size());
        CustomModelAst.Material m = ast.materials().get(0);
        assertEquals(0, m.metallic(), "metallic defaults to 0");
        assertEquals(128, m.roughness(), "roughness defaults to 128");
        assertEquals(1, m.textureOps().size());
        assertEquals(8, ast.vertices().size());
        assertEquals(6, ast.polygons().size());
        ast.validate();
    }

    @Test
    void missingTextureDefaultsToEmptyOps() {
        String json = boxJson().replace(
                ",\"texture\":[{\"kind\":\"FILL\",\"colorRgb\":3368601}]", "");
        CustomModelAst ast = ModelAstParser.parse(json);
        assertTrue(ast.materials().get(0).textureOps().isEmpty());
    }

    @Test
    void roundTripThroughToJsonMapPreservesAst() {
        CustomModelAst desk = AstTestFixtures.deskAst(BlockResolution.R32);
        String json = ModelAstParser.toJson(desk);
        CustomModelAst parsed = ModelAstParser.parse(json);
        assertEquals(desk, parsed);
        // Stable ordering: serializing twice yields identical text.
        assertEquals(json, ModelAstParser.toJson(parsed));
    }

    @Test
    void lineThicknessDefaultsToOne() {
        String json = withTexture(
                "[{\"kind\":\"LINE\",\"x0\":0,\"y0\":0,\"x1\":15,\"y1\":15,\"colorRgb\":255}]");
        CustomModelAst ast = ModelAstParser.parse(json);
        assertEquals(1, ast.materials().get(0).textureOps().get(0).thickness());
    }

    @Test
    void pixelCompletesX1Y1() {
        String json = withTexture(
                "[{\"kind\":\"PIXEL\",\"x0\":3,\"y0\":4,\"colorRgb\":16711680}]");
        CustomModelAst.TextureOp op = ModelAstParser.parse(json).materials().get(0).textureOps().get(0);
        assertEquals(CustomModelAst.TextureOpKind.PIXEL, op.kind());
        assertEquals(3, op.x1());
        assertEquals(4, op.y1());
    }

    @Test
    void allOpKindsParse() {
        String json = withTexture("""
                [{"kind":"FILL","colorRgb":1},
                 {"kind":"RECT","x0":0,"y0":0,"x1":4,"y1":4,"colorRgb":2},
                 {"kind":"LINE","x0":0,"y0":15,"x1":15,"y1":0,"colorRgb":3,"thickness":2},
                 {"kind":"CHECKER","x0":0,"y0":0,"x1":15,"y1":15,"cellSize":4,"colorRgb":4,"color2Rgb":5},
                 {"kind":"NOISE","x0":0,"y0":0,"x1":15,"y1":15,"seed":99,"colorRgb":6},
                 {"kind":"BORDER","x0":1,"y0":1,"x1":14,"y1":14,"thickness":1,"colorRgb":7},
                 {"kind":"GRADIENT","x0":0,"y0":0,"x1":15,"y1":15,"colorRgb":8,"color2Rgb":9},
                 {"kind":"PIXEL","x0":7,"y0":7,"colorRgb":10}]
                """);
        CustomModelAst ast = ModelAstParser.parse(json);
        assertEquals(8, ast.materials().get(0).textureOps().size());
    }

    @Test
    void trianglePolygonParses() {
        String json = boxJson().replace(
                "{\"vertices\":[0,1,2,3],\"material\":\"mat\"}",
                "{\"vertices\":[0,1,2],\"material\":\"mat\"}");
        CustomModelAst ast = ModelAstParser.parse(json);
        assertEquals(3, ast.polygons().get(0).vertices().size());
    }

    @Test
    void rejectsUnknownTopLevelKey() {
        String json = boxJson().replace("\"astVersion\":1", "\"astVersion\":1,\"bogus\":1");
        assertThrows(IllegalArgumentException.class, () -> ModelAstParser.parse(json));
    }

    @Test
    void rejectsMissingTopLevelKey() {
        String json = boxJson().replace("\"polygons\":[", "\"poly\":[");
        assertThrows(IllegalArgumentException.class, () -> ModelAstParser.parse(json));
    }

    @Test
    void rejectsDuplicateKey() {
        String json = boxJson().replace("\"astVersion\":1", "\"astVersion\":1,\"astVersion\":1");
        assertThrows(IllegalArgumentException.class, () -> ModelAstParser.parse(json));
    }

    @Test
    void rejectsUnknownMaterialKey() {
        String json = boxJson().replace("\"colorRgb\":3368601,\"texture\"", "\"colorRgb\":3368601,\"shininess\":3,\"texture\"");
        assertThrows(IllegalArgumentException.class, () -> ModelAstParser.parse(json));
    }

    @Test
    void rejectsStrayOpFieldForKind() {
        // FILL must not carry coordinates.
        String json = withTexture("[{\"kind\":\"FILL\",\"colorRgb\":1,\"x0\":0}]");
        assertThrows(IllegalArgumentException.class, () -> ModelAstParser.parse(json));
        // RECT must not carry a seed.
        String json2 = withTexture(
                "[{\"kind\":\"RECT\",\"x0\":0,\"y0\":0,\"x1\":4,\"y1\":4,\"colorRgb\":2,\"seed\":1}]");
        assertThrows(IllegalArgumentException.class, () -> ModelAstParser.parse(json2));
        // PIXEL must not carry x1 (parser completes it instead).
        String json3 = withTexture(
                "[{\"kind\":\"PIXEL\",\"x0\":1,\"y0\":1,\"x1\":2,\"y1\":1,\"colorRgb\":3}]");
        assertThrows(IllegalArgumentException.class, () -> ModelAstParser.parse(json3));
    }

    @Test
    void rejectsUnknownOpKindAndCopyFace() {
        String json = withTexture("[{\"kind\":\"COPY_FACE\",\"colorRgb\":1}]");
        assertThrows(IllegalArgumentException.class, () -> ModelAstParser.parse(json));
        String json2 = withTexture("[{\"kind\":\"SPARKLE\",\"colorRgb\":1}]");
        assertThrows(IllegalArgumentException.class, () -> ModelAstParser.parse(json2));
    }

    @Test
    void rejectsNonIntegerAndWrongTypes() {
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(boxJson().replace("\"widthCells\":1", "\"widthCells\":1.5")));
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(boxJson().replace("\"widthCells\":1", "\"widthCells\":\"1\"")));
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(boxJson().replace("\"astVersion\":1", "\"astVersion\":1.0")));
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(withTexture(
                        "[{\"kind\":\"NOISE\",\"x0\":0,\"y0\":0,\"x1\":15,\"y1\":15,\"seed\":\"99\",\"colorRgb\":6}]")));
    }

    @Test
    void rejectsOutOfRangeValuesViaValidate() {
        // Vertex x beyond widthCells*16 = 16.
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(boxJson().replace("[16,0,0]", "[17,0,0]")));
        // Footprint cell count beyond 16.
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(boxJson().replace("\"widthCells\":1", "\"widthCells\":17")));
        // Colour beyond 0xFFFFFF.
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(boxJson().replace("\"colorRgb\":3368601", "\"colorRgb\":16777216")));
        // Op coordinate beyond edge-1 = 15.
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(withTexture(
                        "[{\"kind\":\"RECT\",\"x0\":0,\"y0\":0,\"x1\":16,\"y1\":15,\"colorRgb\":1}]")));
        // Wrong astVersion.
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(boxJson().replace("\"astVersion\":1", "\"astVersion\":2")));
        // Unknown resolution.
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(boxJson().replace("\"R16\"", "\"R24\"")));
    }

    @Test
    void rejectsBadPolygonShapes() {
        // Duplicate vertex index inside a polygon.
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(boxJson().replace("[0,1,2,3]", "[0,1,2,2]")));
        // Index out of range (only 8 vertices).
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(boxJson().replace("[0,1,2,3]", "[0,1,2,8]")));
        // Pentagon (5 indices).
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(boxJson().replace("[0,1,2,3]", "[0,1,2,3,4]")));
        // Unknown material reference.
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(boxJson().replace("\"material\":\"mat\"}]}", "\"material\":\"nope\"}]}")));
    }

    @Test
    void rejectsDegeneratePolygonAndBadVertexShape() {
        // Collinear triangle -> zero Newell area (verts 0,1,2 moved onto the x axis).
        String degen = boxJson().replace(
                "\"vertices\":[[0,0,0],[16,0,0],[16,0,16],[0,0,16],[0,16,0],[16,16,0],[16,16,16],[0,16,16]]",
                "\"vertices\":[[0,0,0],[8,0,0],[16,0,0],[0,0,16],[0,16,0],[16,16,0],[16,16,16],[0,16,16]]")
                .replace("[0,1,2,3]", "[0,1,2]");
        assertThrows(IllegalArgumentException.class, () -> ModelAstParser.parse(degen));
        // Two-index polygon is also rejected.
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(boxJson().replace("[0,1,2,3]", "[0,1]")));
        // Vertex with only 2 coordinates.
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(boxJson().replace("[16,0,16]", "[16,0]")));
        // Vertex not an array.
        assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(boxJson().replace("[16,0,16]", "{\"x\":16}")));
    }

    @Test
    void rejectsOversizedInputWithoutEchoingIt() {
        String huge = "{\"astVersion\":1,\"pad\":\"" + "x".repeat(250_000) + "\"}";
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ModelAstParser.parse(huge));
        assertTrue(ex.getMessage().length() < 200, "error must not embed the huge input");
        assertThrows(IllegalArgumentException.class, () -> ModelAstParser.parse(null));
        assertThrows(IllegalArgumentException.class, () -> ModelAstParser.parse("  "));
        assertThrows(IllegalArgumentException.class, () -> ModelAstParser.parse("[1,2,3]"));
    }

    @Test
    void deskFixtureJsonRoundTripsAndValidates() {
        CustomModelAst desk = AstTestFixtures.deskAst(BlockResolution.R16);
        assertEquals(4, desk.footprint().widthCells());
        assertEquals(2, desk.footprint().depthCells());
        CustomModelAst parsed = ModelAstParser.parse(ModelAstParser.toJson(desk));
        assertEquals(desk, parsed);
        assertEquals(
                List.of("steel", "darksteel"),
                parsed.materials().stream().map(CustomModelAst.Material::id).toList());
    }
}
