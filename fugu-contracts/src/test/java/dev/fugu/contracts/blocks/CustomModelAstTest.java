package dev.fugu.contracts.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class CustomModelAstTest {

    // ----- fixtures -----

    private static CustomModelAst.Footprint footprint(int w, int d) {
        return new CustomModelAst.Footprint(w, d);
    }

    private static CustomModelAst.Material steel() {
        return new CustomModelAst.Material("steel", 0x222226, 200, 80,
                List.of(CustomModelAst.TextureOp.fill(0x222226)));
    }

    private static List<CustomModelAst.Vertex> triVertices() {
        return List.of(
                new CustomModelAst.Vertex(0, 0, 0),
                new CustomModelAst.Vertex(16, 0, 0),
                new CustomModelAst.Vertex(0, 0, 16));
    }

    private static CustomModelAst minimalValid() {
        return new CustomModelAst(1, footprint(1, 1), BlockResolution.R16,
                List.of(steel()), triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel")));
    }

    private static CustomModelAst model(
            CustomModelAst.Footprint fp, BlockResolution res,
            List<CustomModelAst.Material> materials,
            List<CustomModelAst.Vertex> vertices,
            List<CustomModelAst.Polygon> polygons) {
        return new CustomModelAst(1, fp, res, materials, vertices, polygons);
    }

    private static void addBox(
            List<CustomModelAst.Vertex> vertices, List<CustomModelAst.Polygon> polygons,
            int x0, int y0, int z0, int x1, int y1, int z1, String material) {
        int b = vertices.size();
        vertices.add(new CustomModelAst.Vertex(x0, y0, z0)); // 0
        vertices.add(new CustomModelAst.Vertex(x1, y0, z0)); // 1
        vertices.add(new CustomModelAst.Vertex(x1, y0, z1)); // 2
        vertices.add(new CustomModelAst.Vertex(x0, y0, z1)); // 3
        vertices.add(new CustomModelAst.Vertex(x0, y1, z0)); // 4
        vertices.add(new CustomModelAst.Vertex(x1, y1, z0)); // 5
        vertices.add(new CustomModelAst.Vertex(x1, y1, z1)); // 6
        vertices.add(new CustomModelAst.Vertex(x0, y1, z1)); // 7
        polygons.add(new CustomModelAst.Polygon(List.of(b, b + 3, b + 2, b + 1), material));
        polygons.add(new CustomModelAst.Polygon(List.of(b + 4, b + 5, b + 6, b + 7), material));
        polygons.add(new CustomModelAst.Polygon(List.of(b, b + 1, b + 5, b + 4), material));
        polygons.add(new CustomModelAst.Polygon(List.of(b + 2, b + 3, b + 7, b + 6), material));
        polygons.add(new CustomModelAst.Polygon(List.of(b, b + 4, b + 7, b + 3), material));
        polygons.add(new CustomModelAst.Polygon(List.of(b + 1, b + 2, b + 6, b + 5), material));
    }

    /** 4x2 modern black stainless desk: top slab, four legs, drawer block, triangular gusset. */
    private static CustomModelAst desk() {
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        addBox(vertices, polygons, 0, 20, 0, 64, 24, 32, "steel_black");        // top slab
        addBox(vertices, polygons, 2, 0, 2, 6, 20, 6, "steel_black");           // legs
        addBox(vertices, polygons, 58, 0, 2, 62, 20, 6, "steel_black");
        addBox(vertices, polygons, 2, 0, 26, 6, 20, 30, "steel_black");
        addBox(vertices, polygons, 58, 0, 26, 62, 20, 30, "steel_black");
        addBox(vertices, polygons, 16, 10, 18, 48, 20, 30, "dark_panel");       // drawer block
        int gusset = vertices.size();
        vertices.add(new CustomModelAst.Vertex(8, 20, 4));
        vertices.add(new CustomModelAst.Vertex(20, 20, 4));
        vertices.add(new CustomModelAst.Vertex(8, 20, 14));
        polygons.add(new CustomModelAst.Polygon(List.of(gusset, gusset + 1, gusset + 2), "steel_black"));

        var steelBlack = new CustomModelAst.Material("steel_black", 0x1A1A1E, 220, 90, List.of(
                CustomModelAst.TextureOp.fill(0x1A1A1E),
                CustomModelAst.TextureOp.rect(0, 0, 31, 7, 0x2A2A30),
                CustomModelAst.TextureOp.line(0, 31, 31, 0, 0x3A3A42),
                CustomModelAst.TextureOp.checker(0, 0, 15, 15, 4, 0x1A1A1E, 0x23232A),
                CustomModelAst.TextureOp.noise(16, 16, 31, 31, 42L, 0x55555F),
                CustomModelAst.TextureOp.border(0, 0, 31, 31, 1, 0x0D0D10),
                CustomModelAst.TextureOp.gradient(0, 0, 31, 15, 0x101014, 0x2E2E36),
                CustomModelAst.TextureOp.pixel(3, 4, 0x8A8A96)));
        var darkPanel = new CustomModelAst.Material("dark_panel", 0x111114, 0, 180,
                List.of(CustomModelAst.TextureOp.fill(0x111114)));
        return model(footprint(4, 2), BlockResolution.R32,
                List.of(steelBlack, darkPanel), vertices, polygons);
    }

    private static CustomModelAst withMaterial(CustomModelAst.Material material) {
        return model(footprint(1, 1), BlockResolution.R16, List.of(material), triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), material.id())));
    }

    private static CustomModelAst withOp(CustomModelAst.TextureOp op) {
        var material = new CustomModelAst.Material("steel", 0x222226, 0, 128, List.of(op));
        return withMaterial(material);
    }

    private static CustomModelAst withEffects(List<CustomModelAst.Effect> effects) {
        return new CustomModelAst(1, footprint(1, 1), BlockResolution.R16, List.of(steel()),
                triVertices(), List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel")), effects);
    }

    private static CustomModelAst withEffectsAndMaterials(
            List<CustomModelAst.Material> materials, List<CustomModelAst.Effect> effects) {
        return new CustomModelAst(1, footprint(1, 1), BlockResolution.R16, materials,
                triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), materials.get(0).id())), effects);
    }

    private static CustomModelAst.BlinkEffect blink() {
        return new CustomModelAst.BlinkEffect(List.of("steel"), 10, 50, 0);
    }

    private static CustomModelAst.GlowEffect glow() {
        return new CustomModelAst.GlowEffect(8, 8, 8, 0xFFCC33, 8);
    }

    private static CustomModelAst.ParticleEffect particle() {
        return new CustomModelAst.ParticleEffect(8, 8, 8, "minecraft:flame", 4, 2, 10);
    }

    // ----- normal cases -----

    @Test
    void deskFixture4x2Valid() {
        CustomModelAst desk = desk();
        desk.validate();
        assertTrue(desk.isValid());
        assertEquals(1, CustomModelAst.AST_VERSION);
        assertEquals(1, desk.astVersion());
        assertEquals(4, desk.footprint().widthCells());
        assertEquals(2, desk.footprint().depthCells());
        assertEquals(64, desk.widthUnits());
        assertEquals(32, desk.depthUnits());
        assertEquals(BlockResolution.R32, desk.resolution());
        assertEquals(2, desk.materials().size());
        assertTrue(desk.vertices().size() >= 3);
        assertTrue(desk.polygons().stream().anyMatch(p -> p.vertices().size() == 3));
        assertTrue(desk.polygons().stream().anyMatch(p -> p.vertices().size() == 4));
        // The fixture exercises every texture op kind.
        assertEquals(8, CustomModelAst.TextureOpKind.values().length);
    }

    @Test
    void minimalTriangleAndQuadValid() {
        minimalValid().validate();
        assertTrue(minimalValid().isValid());
        // Quad: a unit box in a 1x1 footprint.
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        addBox(vertices, polygons, 0, 0, 0, 16, 16, 16, "steel");
        model(footprint(1, 1), BlockResolution.R16, List.of(steel()), vertices, polygons).validate();
        // Null textureOps on a material is treated as empty (omitted pattern).
        var noOps = new CustomModelAst.Material("steel", 0x000000, 0, 128, null);
        assertTrue(noOps.textureOps().isEmpty());
        withMaterial(noOps).validate();
    }

    @Test
    void textureOpFactories() {
        assertEquals(CustomModelAst.TextureOpKind.FILL, CustomModelAst.TextureOp.fill(1).kind());
        assertEquals(1, CustomModelAst.TextureOp.line(0, 0, 1, 1, 2).thickness());
        assertEquals(3, CustomModelAst.TextureOp.line(0, 0, 1, 1, 2, 3).thickness());
        var pixel = CustomModelAst.TextureOp.pixel(3, 4, 5);
        assertEquals(3, pixel.x0()); assertEquals(3, pixel.x1());
        assertEquals(4, pixel.y0()); assertEquals(4, pixel.y1());
        assertEquals(CustomModelAst.TextureOpKind.NOISE, CustomModelAst.TextureOpKind.fromWireName("NOISE"));
        assertThrows(IllegalArgumentException.class, () -> CustomModelAst.TextureOpKind.fromWireName("EXPLODE"));
        assertThrows(IllegalArgumentException.class, () -> CustomModelAst.TextureOpKind.fromWireName(null));
    }

    // ----- boundaries -----

    @Test
    void footprintAndHeightBoundaries() {
        // 1 and 16 cells valid on both axes.
        model(footprint(16, 16), BlockResolution.R16, List.of(steel()),
                List.of(new CustomModelAst.Vertex(0, 0, 0),
                        new CustomModelAst.Vertex(256, 0, 0),
                        new CustomModelAst.Vertex(0, 0, 256)),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate();
        assertThrows(IllegalArgumentException.class, () -> model(footprint(0, 1), BlockResolution.R16,
                List.of(steel()), triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(17, 1), BlockResolution.R16,
                List.of(steel()), triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 0), BlockResolution.R16,
                List.of(steel()), triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 17), BlockResolution.R16,
                List.of(steel()), triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(null, BlockResolution.R16,
                List.of(steel()), triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());

        // Height exactly 128 units valid, 129 invalid.
        model(footprint(1, 1), BlockResolution.R16, List.of(steel()),
                List.of(new CustomModelAst.Vertex(0, 128, 0),
                        new CustomModelAst.Vertex(16, 128, 0),
                        new CustomModelAst.Vertex(0, 128, 16)),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate();
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()),
                List.of(new CustomModelAst.Vertex(0, 129, 0),
                        new CustomModelAst.Vertex(16, 128, 0),
                        new CustomModelAst.Vertex(0, 128, 16)),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
    }

    @Test
    void vertexCountAndCoordinateBoundaries() {
        // Exactly widthUnits/depthUnits is in bounds; beyond / negative is not.
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()),
                List.of(new CustomModelAst.Vertex(0, 0, 0),
                        new CustomModelAst.Vertex(17, 0, 0),
                        new CustomModelAst.Vertex(0, 0, 16)),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()),
                List.of(new CustomModelAst.Vertex(-1, 0, 0),
                        new CustomModelAst.Vertex(16, 0, 0),
                        new CustomModelAst.Vertex(0, 0, 16)),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()),
                List.of(new CustomModelAst.Vertex(0, 0, 17),
                        new CustomModelAst.Vertex(16, 0, 0),
                        new CustomModelAst.Vertex(0, 0, 16)),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()),
                List.of(new CustomModelAst.Vertex(0, -1, 0),
                        new CustomModelAst.Vertex(16, 0, 0),
                        new CustomModelAst.Vertex(0, 0, 16)),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());

        // 2 vertices invalid; 1024 valid; 1025 invalid.
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()),
                List.of(new CustomModelAst.Vertex(0, 0, 0), new CustomModelAst.Vertex(16, 0, 0)),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 0), "steel"))).validate());
        model(footprint(1, 1), BlockResolution.R16, List.of(steel()),
                generatedVertices(1024),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate();
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), generatedVertices(1025),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
    }

    private static List<CustomModelAst.Vertex> generatedVertices(int count) {
        List<CustomModelAst.Vertex> vertices = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            vertices.add(new CustomModelAst.Vertex(i % 17, i % 129, (i * 7) % 17));
        }
        // Ensure the reference triangle 0,1,2 is non-degenerate and in bounds.
        vertices.set(0, new CustomModelAst.Vertex(0, 0, 0));
        vertices.set(1, new CustomModelAst.Vertex(16, 0, 0));
        vertices.set(2, new CustomModelAst.Vertex(0, 0, 16));
        return vertices;
    }

    @Test
    void polygonCountBoundaries() {
        var one = new CustomModelAst.Polygon(List.of(0, 1, 2), "steel");
        List<CustomModelAst.Polygon> max = new ArrayList<>();
        for (int i = 0; i < 2048; i++) {
            max.add(one);
        }
        model(footprint(1, 1), BlockResolution.R16, List.of(steel()), triVertices(), max).validate();
        List<CustomModelAst.Polygon> over = new ArrayList<>(max);
        over.add(one);
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), triVertices(), over).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), triVertices(), List.of()).validate());
    }

    @Test
    void materialCountAndTextureOpCountBoundaries() {
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(), triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
        List<CustomModelAst.Material> thirtyTwo = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            thirtyTwo.add(new CustomModelAst.Material("m" + i, 0, 0, 128, List.of()));
        }
        model(footprint(1, 1), BlockResolution.R16, thirtyTwo, triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "m0"))).validate();
        List<CustomModelAst.Material> thirtyThree = new ArrayList<>(thirtyTwo);
        thirtyThree.add(new CustomModelAst.Material("m32", 0, 0, 128, List.of()));
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                thirtyThree, triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "m0"))).validate());

        List<CustomModelAst.TextureOp> ops32 = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            ops32.add(CustomModelAst.TextureOp.fill(i));
        }
        withMaterial(new CustomModelAst.Material("steel", 0, 0, 128, ops32)).validate();
        List<CustomModelAst.TextureOp> ops33 = new ArrayList<>(ops32);
        ops33.add(CustomModelAst.TextureOp.fill(0));
        assertThrows(IllegalArgumentException.class, () -> withMaterial(
                new CustomModelAst.Material("steel", 0, 0, 128, ops33)).validate());
    }

    // ----- material validation -----

    @Test
    void materialIdColourAndPbrRanges() {
        for (String bad : new String[] {null, "", "Steel", "1steel", "_steel", "steel-black",
                "steel black", "a".repeat(17), "steel!"}) {
            assertThrows(IllegalArgumentException.class, () -> withMaterial(
                    new CustomModelAst.Material(bad, 0, 0, 128, List.of())).validate(), String.valueOf(bad));
        }
        for (String good : new String[] {"a", "a_b1", "a" + "b".repeat(15), "steel_black2"}) {
            withMaterial(new CustomModelAst.Material(good, 0xFFFFFF, 255, 255, List.of())).validate();
        }
        assertThrows(IllegalArgumentException.class, () -> withMaterial(
                new CustomModelAst.Material("steel", -1, 0, 128, List.of())).validate());
        assertThrows(IllegalArgumentException.class, () -> withMaterial(
                new CustomModelAst.Material("steel", 0x1000000, 0, 128, List.of())).validate());
        assertThrows(IllegalArgumentException.class, () -> withMaterial(
                new CustomModelAst.Material("steel", 0, -1, 128, List.of())).validate());
        assertThrows(IllegalArgumentException.class, () -> withMaterial(
                new CustomModelAst.Material("steel", 0, 256, 128, List.of())).validate());
        assertThrows(IllegalArgumentException.class, () -> withMaterial(
                new CustomModelAst.Material("steel", 0, 0, -1, List.of())).validate());
        assertThrows(IllegalArgumentException.class, () -> withMaterial(
                new CustomModelAst.Material("steel", 0, 0, 256, List.of())).validate());
        // Duplicate ids.
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel(), steel()), triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
    }

    // ----- polygon validation -----

    @Test
    void polygonShapeIndexMaterialAndDegeneracy() {
        List<CustomModelAst.Vertex> verts = triVertices();
        // 2 or 5 indices.
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), verts,
                List.of(new CustomModelAst.Polygon(List.of(0, 1), "steel"))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), verts,
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2, 0, 1), "steel"))).validate());
        // Duplicate indices (triangle and quad).
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), verts,
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 1), "steel"))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), verts,
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2, 2), "steel"))).validate());
        // Out-of-range / negative / null indices.
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), verts,
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 3), "steel"))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), verts,
                List.of(new CustomModelAst.Polygon(List.of(0, 1, -1), "steel"))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), verts,
                List.of(new CustomModelAst.Polygon(Arrays.asList(0, 1, null), "steel"))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), verts,
                List.of(new CustomModelAst.Polygon(null, "steel"))).validate());
        // Unknown / null material.
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), verts,
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "missing"))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), verts,
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), null))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), verts,
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), ""))).validate());
        // Degenerate: collinear triangle and collinear quad have zero Newell area.
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()),
                List.of(new CustomModelAst.Vertex(0, 0, 0),
                        new CustomModelAst.Vertex(8, 0, 0),
                        new CustomModelAst.Vertex(16, 0, 0)),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()),
                List.of(new CustomModelAst.Vertex(0, 0, 0),
                        new CustomModelAst.Vertex(4, 0, 0),
                        new CustomModelAst.Vertex(8, 0, 0),
                        new CustomModelAst.Vertex(16, 0, 0)),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2, 3), "steel"))).validate());
    }

    // ----- null / version / resolution -----

    @Test
    void nullAndVersionAndResolutionRejectedByValidate() {
        assertThrows(IllegalArgumentException.class, () -> new CustomModelAst(99, footprint(1, 1),
                BlockResolution.R16, List.of(steel()), triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
        assertThrows(IllegalArgumentException.class, () -> new CustomModelAst(0, footprint(1, 1),
                BlockResolution.R16, List.of(steel()), triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), null,
                List.of(steel()), triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
        // Null top-level lists normalise to empty in the constructor and fail validate (not NPE).
        var nullLists = model(footprint(1, 1), BlockResolution.R16, null, null, null);
        assertTrue(nullLists.materials().isEmpty());
        assertTrue(nullLists.vertices().isEmpty());
        assertTrue(nullLists.polygons().isEmpty());
        assertThrows(IllegalArgumentException.class, nullLists::validate);
        assertFalse(nullLists.isValid());
        // Null elements are preserved for validate() to reject.
        List<CustomModelAst.Material> nullMaterial = new ArrayList<>();
        nullMaterial.add(null);
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                nullMaterial, triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
        List<CustomModelAst.Vertex> nullVertex = new ArrayList<>(triVertices());
        nullVertex.set(1, null);
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), nullVertex,
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate());
        List<CustomModelAst.Polygon> nullPolygon = new ArrayList<>();
        nullPolygon.add(null);
        assertThrows(IllegalArgumentException.class, () -> model(footprint(1, 1), BlockResolution.R16,
                List.of(steel()), triVertices(), nullPolygon).validate());
        List<CustomModelAst.TextureOp> nullOp = new ArrayList<>();
        nullOp.add(null);
        assertThrows(IllegalArgumentException.class, () -> withMaterial(
                new CustomModelAst.Material("steel", 0, 0, 128, nullOp)).validate());
        // Null texture op kind.
        assertThrows(IllegalArgumentException.class, () -> withOp(new CustomModelAst.TextureOp(
                null, null, null, null, null, 0, null, null, null, null)).validate());
        // widthUnits/depthUnits are safe on a null footprint.
        var noFootprint = new CustomModelAst(1, null, BlockResolution.R16,
                List.of(steel()), triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel")));
        assertEquals(0, noFootprint.widthUnits());
        assertEquals(0, noFootprint.depthUnits());
        assertFalse(noFootprint.isValid());
    }

    // ----- texture op validation -----

    @Test
    void textureOpsOutOfBoundsAndBadColours() {
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.rect(0, 0, 16, 0, 0)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.rect(-1, 0, 3, 3, 0)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.rect(3, 3, 1, 1, 0)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.fill(0x1000000)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.fill(-1)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.pixel(16, 0, 0)).validate());
        // A 32-wide rect is fine at R32 but not at R16.
        var wide = new CustomModelAst.Material("steel", 0, 0, 128,
                List.of(CustomModelAst.TextureOp.rect(0, 0, 31, 31, 0)));
        model(footprint(1, 1), BlockResolution.R32, List.of(wide), triVertices(),
                List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel"))).validate();
        assertThrows(IllegalArgumentException.class, () -> withMaterial(wide).validate());
    }

    @Test
    void textureOpsMissingRequiredAndMalformed() {
        // NOISE without seed.
        assertThrows(IllegalArgumentException.class, () -> withOp(new CustomModelAst.TextureOp(
                CustomModelAst.TextureOpKind.NOISE, 0, 0, 3, 3, 0, null, null, null, null)).validate());
        // CHECKER without second colour / cellSize / out-of-range cellSize.
        assertThrows(IllegalArgumentException.class, () -> withOp(new CustomModelAst.TextureOp(
                CustomModelAst.TextureOpKind.CHECKER, 0, 0, 3, 3, 0, null, null, 2, null)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(new CustomModelAst.TextureOp(
                CustomModelAst.TextureOpKind.CHECKER, 0, 0, 3, 3, 0, 1, null, null, null)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.checker(0, 0, 3, 3, 0, 0, 1)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.checker(0, 0, 3, 3, 17, 0, 1)).validate());
        // BORDER without thickness / out-of-range thickness.
        assertThrows(IllegalArgumentException.class, () -> withOp(new CustomModelAst.TextureOp(
                CustomModelAst.TextureOpKind.BORDER, 0, 0, 3, 3, 0, null, null, null, null)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.border(0, 0, 3, 3, 0, 0)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.border(0, 0, 3, 3, 17, 0)).validate());
        // GRADIENT without second colour; FILL without colour (canonical null).
        assertThrows(IllegalArgumentException.class, () -> withOp(new CustomModelAst.TextureOp(
                CustomModelAst.TextureOpKind.GRADIENT, 0, 0, 3, 3, 0, null, null, null, null)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(new CustomModelAst.TextureOp(
                CustomModelAst.TextureOpKind.FILL, null, null, null, null, null, null, null, null, null)).validate());
        // RECT without coordinates; PIXEL wider than one point.
        assertThrows(IllegalArgumentException.class, () -> withOp(new CustomModelAst.TextureOp(
                CustomModelAst.TextureOpKind.RECT, null, 0, 3, 3, 0, null, null, null, null)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(new CustomModelAst.TextureOp(
                CustomModelAst.TextureOpKind.PIXEL, 0, 0, 2, 0, 0, null, null, null, null)).validate());
        // LINE thickness bounds (null means the default 1 and is valid).
        withOp(new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.LINE,
                0, 0, 3, 3, 0, null, null, null, null)).validate();
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.line(0, 0, 3, 3, 0, 0)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.line(0, 0, 3, 3, 0, 17)).validate());
    }

    @Test
    void textureOpsStrayFieldsRejectedForEveryKind() {
        // TextureOp canonical order: kind,x0,y0,x1,y1,color,color2,seed,cellSize,thickness.
        List<CustomModelAst.TextureOp> strays = List.of(
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.FILL,
                        null, null, null, null, 0, null, 7L, null, null),
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.FILL,
                        0, null, null, null, 0, null, null, null, null),
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.RECT,
                        0, 0, 3, 3, 0, 123, null, null, null),
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.RECT,
                        0, 0, 3, 3, 0, null, null, null, 2),
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.RECT,
                        0, 0, 3, 3, 0, null, 9L, null, null),
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.LINE,
                        0, 0, 3, 3, 0, null, null, 2, 1),
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.LINE,
                        0, 0, 3, 3, 0, null, 9L, null, 1),
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.CHECKER,
                        0, 0, 3, 3, 0, 1, null, 2, 1),
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.CHECKER,
                        0, 0, 3, 3, 0, 1, 7L, 2, null),
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.NOISE,
                        0, 0, 3, 3, 0, 1, 7L, null, null),
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.NOISE,
                        0, 0, 3, 3, 0, null, 7L, 2, null),
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.BORDER,
                        0, 0, 3, 3, 0, null, 7L, null, 1),
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.GRADIENT,
                        0, 0, 3, 3, 0, 1, null, 2, null),
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.GRADIENT,
                        0, 0, 3, 3, 0, 1, null, null, 1),
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.PIXEL,
                        1, 1, 1, 1, 0, null, null, null, 1),
                new CustomModelAst.TextureOp(CustomModelAst.TextureOpKind.PIXEL,
                        1, 1, 1, 1, 0, null, 7L, null, null));
        for (CustomModelAst.TextureOp stray : strays) {
            assertThrows(IllegalArgumentException.class, () -> withOp(stray).validate(),
                    stray.kind() + " stray field must be rejected");
        }
    }

    @Test
    void textureOpLineAllowsNegativeSlopesInBounds() {
        withOp(CustomModelAst.TextureOp.line(0, 15, 15, 0, 0)).validate();
        withOp(CustomModelAst.TextureOp.line(15, 0, 0, 15, 0)).validate();
        withOp(CustomModelAst.TextureOp.line(15, 15, 0, 0, 0)).validate();
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.line(0, 0, 16, 0, 0)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.line(-1, 0, 5, 5, 0)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.line(0, 16, 0, 0, 0)).validate());
        assertThrows(IllegalArgumentException.class, () -> withOp(
                CustomModelAst.TextureOp.line(0, 0, 0, -1, 0)).validate());
    }

    @Test
    void errorMessagesDoNotEchoGiantInput() {
        String giant = "a" + "b".repeat(10_000);
        IllegalArgumentException idError = assertThrows(IllegalArgumentException.class, () -> withMaterial(
                new CustomModelAst.Material(giant, 0, 0, 128, List.of())).validate());
        assertTrue(idError.getMessage().length() < 200, idError.getMessage());
        assertFalse(idError.getMessage().contains(giant));

        IllegalArgumentException matError = assertThrows(IllegalArgumentException.class, () ->
                model(footprint(1, 1), BlockResolution.R16, List.of(steel()), triVertices(),
                        List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), giant))).validate());
        assertTrue(matError.getMessage().length() < 200, matError.getMessage());
        assertFalse(matError.getMessage().contains(giant));

        IllegalArgumentException kindError = assertThrows(IllegalArgumentException.class,
                () -> CustomModelAst.TextureOpKind.fromWireName(giant));
        assertTrue(kindError.getMessage().length() < 200, kindError.getMessage());
        assertFalse(kindError.getMessage().contains(giant));
    }

    // ----- B-268 material emissive / itemId -----

    @Test
    void materialEmissiveAndItemIdValidated() {
        // Legacy 5-arg Material defaults emissive=0 / itemId=null.
        var legacy = new CustomModelAst.Material("steel", 0x222226, 10, 20, List.of());
        assertEquals(0, legacy.emissive());
        assertNull(legacy.itemId());
        withMaterial(legacy).validate();

        for (int emissive : new int[] {0, 1, 255}) {
            withMaterial(new CustomModelAst.Material("steel", 0, 0, 128, List.of(), emissive, null)).validate();
        }
        for (int emissive : new int[] {-1, 256}) {
            assertThrows(IllegalArgumentException.class, () -> withMaterial(
                    new CustomModelAst.Material("steel", 0, 0, 128, List.of(), emissive, null)).validate());
        }
        // itemId is nullable; a valid namespaced id is accepted.
        withMaterial(new CustomModelAst.Material("steel", 0, 0, 128, List.of(), 200,
                "fugu_raid:t5_abyssal_lens")).validate();
        for (String bad : new String[] {"", "nocolon", "UPPER:case", "a:b:c", "a:b c", ":path", "ns:",
                "a:" + "b".repeat(95)}) {
            assertThrows(IllegalArgumentException.class, () -> withMaterial(
                    new CustomModelAst.Material("steel", 0, 0, 128, List.of(), 0, bad)).validate(),
                    String.valueOf(bad));
        }
    }

    // ----- B-268 effects -----

    @Test
    void effectsAllKindsValidAndKindAccessors() {
        assertEquals(CustomModelAst.EffectKind.BLINK, blink().kind());
        assertEquals(CustomModelAst.EffectKind.GLOW, glow().kind());
        assertEquals(CustomModelAst.EffectKind.PARTICLE, particle().kind());
        withEffects(List.of(blink(), glow(), particle())).validate();
        // No effects at all (legacy shape) stays valid.
        withEffects(List.of()).validate();
        withEffects(null).validate();
        assertTrue(minimalValid().effects().isEmpty());
    }

    @Test
    void blinkMultipleMaterialsAndCountBoundaries() {
        var led = new CustomModelAst.Material("led", 0xFF0000, 0, 128, List.of(), 255, null);
        var multi = new CustomModelAst.BlinkEffect(List.of("steel", "led"), 20, 25, 5);
        withEffectsAndMaterials(List.of(steel(), led), List.of(multi)).validate();

        // 32 blink materials (all model materials) valid; 33 entries rejected.
        List<CustomModelAst.Material> mats32 = new ArrayList<>();
        List<String> ids32 = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            mats32.add(new CustomModelAst.Material("m" + i, 0, 0, 128, List.of()));
            ids32.add("m" + i);
        }
        withEffectsAndMaterials(mats32,
                List.of(new CustomModelAst.BlinkEffect(ids32, 10, 50, 0))).validate();
        List<String> ids33 = new ArrayList<>(ids32);
        ids33.add("m32");
        assertThrows(IllegalArgumentException.class, () -> withEffectsAndMaterials(mats32,
                List.of(new CustomModelAst.BlinkEffect(ids33, 10, 50, 0))).validate());
    }

    @Test
    void blinkPeriodDutyPhaseBoundaries() {
        for (int period : new int[] {2, 200}) {
            withEffects(List.of(new CustomModelAst.BlinkEffect(
                    List.of("steel"), period, 50, 0))).validate();
            withEffects(List.of(new CustomModelAst.BlinkEffect(
                    List.of("steel"), period, 50, period - 1))).validate();
        }
        for (int period : new int[] {0, 1, 201, -5}) {
            assertThrows(IllegalArgumentException.class, () -> withEffects(List.of(
                    new CustomModelAst.BlinkEffect(List.of("steel"), period, 50, 0))).validate());
        }
        for (int duty : new int[] {1, 99}) {
            withEffects(List.of(new CustomModelAst.BlinkEffect(
                    List.of("steel"), 10, duty, 0))).validate();
        }
        for (int duty : new int[] {0, 100, -1}) {
            assertThrows(IllegalArgumentException.class, () -> withEffects(List.of(
                    new CustomModelAst.BlinkEffect(List.of("steel"), 10, duty, 0))).validate());
        }
        withEffects(List.of(new CustomModelAst.BlinkEffect(List.of("steel"), 10, 50, 9))).validate();
        for (int phase : new int[] {-1, 10, 11}) {
            assertThrows(IllegalArgumentException.class, () -> withEffects(List.of(
                    new CustomModelAst.BlinkEffect(List.of("steel"), 10, 50, phase))).validate());
        }
    }

    @Test
    void blinkMaterialReferenceFailuresAndNonEcho() {
        // Empty / null-normalised materials are rejected by validate() (not the constructor).
        var empty = new CustomModelAst.BlinkEffect(List.of(), 10, 50, 0);
        assertTrue(empty.materials().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> withEffects(List.of(empty)).validate());
        var nullList = new CustomModelAst.BlinkEffect(null, 10, 50, 0);
        assertTrue(nullList.materials().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> withEffects(List.of(nullList)).validate());
        // Duplicate and unknown references.
        assertThrows(IllegalArgumentException.class, () -> withEffects(List.of(
                new CustomModelAst.BlinkEffect(List.of("steel", "steel"), 10, 50, 0))).validate());
        assertThrows(IllegalArgumentException.class, () -> withEffects(List.of(
                new CustomModelAst.BlinkEffect(List.of("missing"), 10, 50, 0))).validate());
        List<String> nullElement = new ArrayList<>();
        nullElement.add(null);
        assertThrows(IllegalArgumentException.class, () -> withEffects(List.of(
                new CustomModelAst.BlinkEffect(nullElement, 10, 50, 0))).validate());
        // Unknown-material errors must not echo the supplied id.
        String giant = "z".repeat(10_000);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> withEffects(List.of(
                new CustomModelAst.BlinkEffect(List.of(giant), 10, 50, 0))).validate());
        assertTrue(error.getMessage().length() < 200, error.getMessage());
        assertFalse(error.getMessage().contains(giant));
    }

    @Test
    void glowBoundariesCoordAndRadiusAndColour() {
        // 1x1 footprint: x/z max 16, y max 128.
        withEffects(List.of(new CustomModelAst.GlowEffect(0, 0, 0, 0, 1))).validate();
        withEffects(List.of(new CustomModelAst.GlowEffect(16, 128, 16, 0xFFFFFF, 64))).validate();
        for (int radius : new int[] {0, 65, -1}) {
            assertThrows(IllegalArgumentException.class, () -> withEffects(List.of(
                    new CustomModelAst.GlowEffect(0, 0, 0, 0, radius))).validate());
        }
        for (CustomModelAst.GlowEffect bad : List.of(
                new CustomModelAst.GlowEffect(-1, 0, 0, 0, 1),
                new CustomModelAst.GlowEffect(17, 0, 0, 0, 1),
                new CustomModelAst.GlowEffect(0, -1, 0, 0, 1),
                new CustomModelAst.GlowEffect(0, 129, 0, 0, 1),
                new CustomModelAst.GlowEffect(0, 0, -1, 0, 1),
                new CustomModelAst.GlowEffect(0, 0, 17, 0, 1),
                new CustomModelAst.GlowEffect(0, 0, 0, -1, 1),
                new CustomModelAst.GlowEffect(0, 0, 0, 0x1000000, 1))) {
            assertThrows(IllegalArgumentException.class, () -> withEffects(List.of(bad)).validate());
        }
    }

    @Test
    void particleAllowListAndBoundaries() {
        // Every allow-listed particle (9 kinds) is accepted.
        assertEquals(9, BlockScriptAst.ALLOWED_PARTICLES.size());
        for (String particleId : BlockScriptAst.ALLOWED_PARTICLES) {
            withEffects(List.of(new CustomModelAst.ParticleEffect(
                    16, 128, 16, particleId, 1, 0, 2))).validate();
        }
        withEffects(List.of(new CustomModelAst.ParticleEffect(
                0, 0, 0, "minecraft:flame", 32, 32, 200))).validate();
        for (CustomModelAst.ParticleEffect bad : List.of(
                new CustomModelAst.ParticleEffect(0, 0, 0, "minecraft:unknown", 1, 0, 10),
                new CustomModelAst.ParticleEffect(0, 0, 0, "flame", 1, 0, 10),
                new CustomModelAst.ParticleEffect(0, 0, 0, null, 1, 0, 10),
                new CustomModelAst.ParticleEffect(0, 0, 0, "MINECRAFT:FLAME", 1, 0, 10),
                new CustomModelAst.ParticleEffect(0, 0, 0, "minecraft:flame", 0, 0, 10),
                new CustomModelAst.ParticleEffect(0, 0, 0, "minecraft:flame", 33, 0, 10),
                new CustomModelAst.ParticleEffect(0, 0, 0, "minecraft:flame", 1, -1, 10),
                new CustomModelAst.ParticleEffect(0, 0, 0, "minecraft:flame", 1, 33, 10),
                new CustomModelAst.ParticleEffect(0, 0, 0, "minecraft:flame", 1, 0, 1),
                new CustomModelAst.ParticleEffect(0, 0, 0, "minecraft:flame", 1, 0, 201),
                new CustomModelAst.ParticleEffect(-1, 0, 0, "minecraft:flame", 1, 0, 10),
                new CustomModelAst.ParticleEffect(17, 0, 0, "minecraft:flame", 1, 0, 10),
                new CustomModelAst.ParticleEffect(0, 129, 0, "minecraft:flame", 1, 0, 10),
                new CustomModelAst.ParticleEffect(0, 0, 17, "minecraft:flame", 1, 0, 10))) {
            assertThrows(IllegalArgumentException.class, () -> withEffects(List.of(bad)).validate());
        }
        // Unknown particle errors must not echo the supplied id.
        String giant = "p".repeat(10_000);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> withEffects(List.of(
                new CustomModelAst.ParticleEffect(0, 0, 0, giant, 1, 0, 10))).validate());
        assertTrue(error.getMessage().length() < 200, error.getMessage());
        assertFalse(error.getMessage().contains(giant));
    }

    @Test
    void effectCountBoundariesAndNullElement() {
        List<CustomModelAst.Effect> max = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            max.add(glow());
        }
        withEffects(max).validate();
        List<CustomModelAst.Effect> over = new ArrayList<>(max);
        over.add(glow());
        assertThrows(IllegalArgumentException.class, () -> withEffects(over).validate());
        List<CustomModelAst.Effect> nullElement = new ArrayList<>();
        nullElement.add(null);
        assertThrows(IllegalArgumentException.class, () -> withEffects(nullElement).validate());
        List<CustomModelAst.Effect> nullMixed = new ArrayList<>(List.of(blink()));
        nullMixed.add(null);
        assertThrows(IllegalArgumentException.class, () -> withEffects(nullMixed).validate());
    }

    @Test
    void legacyConstructorsAndOfCompatibility() {
        // Old 6-arg constructor: effects empty, equal to the 7-arg form with an empty list.
        var legacy = new CustomModelAst(1, footprint(1, 1), BlockResolution.R16, List.of(steel()),
                triVertices(), List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel")));
        var canonicalEmpty = withEffects(List.of());
        assertEquals(canonicalEmpty, legacy);
        assertTrue(legacy.effects().isEmpty());
        legacy.validate();
        // of(...) without effects stays empty; of(..., effects) preserves them.
        assertTrue(CustomModelAst.of(footprint(1, 1), BlockResolution.R16, List.of(steel()),
                triVertices(), List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel")))
                .effects().isEmpty());
        var withFx = CustomModelAst.of(footprint(1, 1), BlockResolution.R16, List.of(steel()),
                triVertices(), List.of(new CustomModelAst.Polygon(List.of(0, 1, 2), "steel")),
                List.of(blink(), glow(), particle()));
        assertEquals(3, withFx.effects().size());
        withFx.validate();
        // Null effects list normalises to empty.
        assertTrue(withEffects(null).effects().isEmpty());
    }

    @Test
    void itemCatalogValidationAndLegacyConstructors() {
        BlockPhysicsSpec physics = new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, 0, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
        String playerKey = "slot-player-001";
        long deadline = 1_700_000_000_000L;
        String sha = "a".repeat(64);

        List<ModelItemHint> catalog32 = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            catalog32.add(new ModelItemHint("test:item" + i, "Item " + i, i));
        }
        List<ModelItemHint> catalog33 = new ArrayList<>(catalog32);
        catalog33.add(new ModelItemHint("test:item32", "Item 32", 32));

        // GenerateRequest: canonical 10-arg, null catalog -> empty, 32 entries accepted.
        var genNull = new BlockGenDtos.GenerateRequest("req-1", "draft-1", playerKey, 0L, "prompt",
                BlockResolution.R16, physics, deadline, null, null);
        assertTrue(genNull.itemCatalog().isEmpty());
        var genMax = new BlockGenDtos.GenerateRequest("req-1", "draft-1", playerKey, 0L, "prompt",
                BlockResolution.R16, physics, deadline, BlockGenEffort.MEDIUM, catalog32);
        assertEquals(catalog32, genMax.itemCatalog());
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", playerKey, 0L, "prompt", BlockResolution.R16, physics, deadline,
                null, catalog33));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", playerKey, 0L, "prompt", BlockResolution.R16, physics, deadline,
                null, List.of(catalog32.get(0), catalog32.get(0))));
        List<ModelItemHint> nullElement = new ArrayList<>();
        nullElement.add(null);
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", playerKey, 0L, "prompt", BlockResolution.R16, physics, deadline,
                null, nullElement));
        // Legacy overloads equal the canonical form with an empty catalog.
        assertEquals(genNull, new BlockGenDtos.GenerateRequest("req-1", "draft-1", playerKey, 0L,
                "prompt", BlockResolution.R16, physics, deadline, null));
        assertEquals(genNull, new BlockGenDtos.GenerateRequest("req-1", "draft-1", playerKey, 0L,
                "prompt", BlockResolution.R16, physics, deadline));

        // EditRequest: canonical 11-arg, same catalog rules.
        var editNull = new BlockGenDtos.EditRequest("req-1", "draft-1", playerKey, 0L, sha, "{}",
                "prompt", BlockResolution.R16, deadline, null, null);
        assertTrue(editNull.itemCatalog().isEmpty());
        var editMax = new BlockGenDtos.EditRequest("req-1", "draft-1", playerKey, 0L, sha, "{}",
                "prompt", BlockResolution.R16, deadline, BlockGenEffort.HIGH, catalog32);
        assertEquals(catalog32, editMax.itemCatalog());
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRequest(
                "req-1", "draft-1", playerKey, 0L, sha, "{}", "prompt", BlockResolution.R16, deadline,
                null, catalog33));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRequest(
                "req-1", "draft-1", playerKey, 0L, sha, "{}", "prompt", BlockResolution.R16, deadline,
                null, List.of(catalog32.get(0), catalog32.get(0))));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRequest(
                "req-1", "draft-1", playerKey, 0L, sha, "{}", "prompt", BlockResolution.R16, deadline,
                null, nullElement));
        assertEquals(editNull, new BlockGenDtos.EditRequest("req-1", "draft-1", playerKey, 0L, sha,
                "{}", "prompt", BlockResolution.R16, deadline, null));
        assertEquals(editNull, new BlockGenDtos.EditRequest("req-1", "draft-1", playerKey, 0L, sha,
                "{}", "prompt", BlockResolution.R16, deadline));
    }

    // ----- BlockGenDtos (EditRequest / BlockGenResult / GenerateRequest) -----

    @Test
    void editRequestValidated() {
        String playerKey = "slot-player-001";
        String sha = "a".repeat(64);
        var edit = new BlockGenDtos.EditRequest(
                "req-1", "draft-1", playerKey, 0L, sha, "{\"astVersion\":1}", "make it darker",
                BlockResolution.R32, 1_700_000_000_000L);
        assertEquals("req-1", edit.requestId());
        assertEquals("draft-1", edit.draftId());
        assertEquals(playerKey, edit.playerKey());
        assertEquals(sha, edit.baseModelSha256());
        assertEquals(BlockResolution.R32, edit.resolution());

        // Exactly at the JSON cap is valid; one over is not.
        new BlockGenDtos.EditRequest("req-1", "draft-1", playerKey, 0L, sha,
                "x".repeat(CustomBlockContract.MAX_MODEL_JSON_CHARS), "prompt",
                BlockResolution.R16, 1L);
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRequest(
                "req-1", "draft-1", playerKey, 0L, sha,
                "x".repeat(CustomBlockContract.MAX_MODEL_JSON_CHARS + 1), "prompt",
                BlockResolution.R16, 1L));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRequest(
                "req-1", "draft-1", playerKey, 0L, sha, "  ", "prompt", BlockResolution.R16, 1L));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRequest(
                "req-1", "draft-1", playerKey, 0L, sha, null, "prompt", BlockResolution.R16, 1L));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRequest(
                "req-1", "draft-1", playerKey, 0L, "not-a-sha", "{}", "prompt", BlockResolution.R16, 1L));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRequest(
                "req-1", "draft-1", playerKey, -1L, sha, "{}", "prompt", BlockResolution.R16, 1L));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRequest(
                "req-1", "draft-1", playerKey, 0L, sha, "{}", " ", BlockResolution.R16, 1L));
        assertThrows(NullPointerException.class, () -> new BlockGenDtos.EditRequest(
                "req-1", "draft-1", playerKey, 0L, sha, "{}", "prompt", null, 1L));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRequest(
                "req-1", "draft-1", playerKey, 0L, sha, "{}", "prompt", BlockResolution.R16, 0L));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRequest(
                "", "draft-1", playerKey, 0L, sha, "{}", "prompt", BlockResolution.R16, 1L));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRequest(
                "req-1", null, playerKey, 0L, sha, "{}", "prompt", BlockResolution.R16, 1L));
        for (String badKey : new String[] {"short7", "PlayerKey1", "player.key", "", "a".repeat(65), null}) {
            assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.EditRequest(
                    "req-1", "draft-1", badKey, 0L, sha, "{}", "prompt", BlockResolution.R16, 1L), badKey);
        }
    }

    @Test
    void blockGenResultValidated() {
        CustomModelAst desk = desk();
        String sha = "a".repeat(64);
        var ok = BlockGenDtos.BlockGenResult.succeeded("req-3", sha, BlockResolution.R32, desk, "AAAA");
        assertTrue(ok.isSuccess());
        assertEquals(sha, ok.previewSha256());
        assertEquals(desk, ok.modelAst());
        assertEquals(BlockResolution.R32, ok.resolution());

        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.BlockGenResult(
                "req-3", BlockGenDtos.BlockGenStatus.SUCCEEDED, "bad", BlockResolution.R16,
                desk, null, null, null));
        // SUCCEEDED also requires a resolution and a modelAst.
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.BlockGenResult(
                "req-3", BlockGenDtos.BlockGenStatus.SUCCEEDED, sha, null, desk, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.BlockGenResult(
                "req-3", BlockGenDtos.BlockGenStatus.SUCCEEDED, sha, BlockResolution.R16,
                null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> BlockGenDtos.BlockGenResult.succeeded(
                "req-3", sha, BlockResolution.R16, null, "AAAA"));
        assertThrows(IllegalArgumentException.class, () -> BlockGenDtos.BlockGenResult.succeeded(
                "req-3", sha, null, desk, "AAAA"));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.BlockGenResult(
                "req-3", BlockGenDtos.BlockGenStatus.SUCCEEDED, sha, BlockResolution.R16, desk,
                null, CustomBlockErrorCode.MODEL_AST_INVALID, null));
        // A malformed previewSha256 is rejected even on non-success results.
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.BlockGenResult(
                "req-3", BlockGenDtos.BlockGenStatus.FAILED, "bad", null, null, null,
                CustomBlockErrorCode.MODEL_AST_INVALID, "invalid"));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.BlockGenResult(
                "req-3", BlockGenDtos.BlockGenStatus.FAILED, null, null, null,
                "A".repeat(BlockGenDtos.MAX_BASE_PNG_BASE64_CHARS + 1),
                CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED, "too large"));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.BlockGenResult(
                "req-3", BlockGenDtos.BlockGenStatus.FAILED, null, null, null, null,
                CustomBlockErrorCode.MODEL_HASH_MISMATCH, "x".repeat(241)));

        var failed = BlockGenDtos.BlockGenResult.failed(
                "req-4", CustomBlockErrorCode.MODEL_AST_INVALID, "invalid model");
        assertEquals(CustomBlockErrorCode.MODEL_AST_INVALID, failed.errorCode());
        assertFalse(failed.isSuccess());
    }

    @Test
    void generateAndCancelRequestsUnchanged() {
        BlockPhysicsSpec physics = new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, 0, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
        String playerKey = "slot-player-001";
        var gen = new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", playerKey, 0L, "a stone brick", BlockResolution.R16, physics, 1_700_000_000_000L);
        assertEquals("req-1", gen.requestId());
        assertEquals(playerKey, gen.playerKey());
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.GenerateRequest(
                "req-1", null, playerKey, 0L, " ", BlockResolution.R16, physics, 1L));
        assertTrue(BlockGenDtos.isValidPlayerKey("abcdefgh"));
        assertTrue(BlockGenDtos.isValidPlayerKey("a".repeat(64)));
        assertFalse(BlockGenDtos.isValidPlayerKey("short7"));
        assertFalse(BlockGenDtos.isValidPlayerKey("a".repeat(65)));
        assertFalse(BlockGenDtos.isValidPlayerKey("PlayerKey1"));
        assertFalse(BlockGenDtos.isValidPlayerKey(null));
        assertEquals(null, new BlockGenDtos.GenerateRequest(
                "req-1", null, playerKey, 0L, "prompt", BlockResolution.R16, physics, 1L).draftId());
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.GenerateRequest(
                "req-1", "bad draft id", playerKey, 0L, "prompt", BlockResolution.R16, physics, 1L));
        assertThrows(IllegalArgumentException.class, () -> new BlockGenDtos.CancelRequest("", null));
        assertEquals("req-1", new BlockGenDtos.CancelRequest("req-1", "user").requestId());
    }

    @Test
    void generateRequestEffortOptionalAndLegacyConstructorEquivalent() {
        BlockPhysicsSpec physics = new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, 0, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
        String playerKey = "slot-player-001";
        long deadline = 1_700_000_000_000L;

        // Legacy 8-arg constructor delegates to effort=null and equals the 9-arg null form.
        var legacy = new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", playerKey, 0L, "a stone brick",
                BlockResolution.R16, physics, deadline);
        var explicitNull = new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", playerKey, 0L, "a stone brick",
                BlockResolution.R16, physics, deadline, null);
        assertNull(legacy.effort());
        assertNull(explicitNull.effort());
        assertEquals(explicitNull, legacy);

        for (BlockGenEffort effort : BlockGenEffort.values()) {
            var gen = new BlockGenDtos.GenerateRequest(
                    "req-1", "draft-1", playerKey, 0L, "a stone brick",
                    BlockResolution.R16, physics, deadline, effort);
            assertEquals(effort, gen.effort());
            assertEquals("req-1", gen.requestId());
            assertEquals(deadline, gen.deadlineEpochMs());
        }
    }

    @Test
    void editRequestEffortOptionalAndLegacyConstructorEquivalent() {
        String playerKey = "slot-player-001";
        String sha = "a".repeat(64);
        long deadline = 1_700_000_000_000L;

        // Legacy 9-arg constructor delegates to effort=null and equals the 10-arg null form.
        var legacy = new BlockGenDtos.EditRequest(
                "req-1", "draft-1", playerKey, 0L, sha, "{\"astVersion\":1}", "make it darker",
                BlockResolution.R32, deadline);
        var explicitNull = new BlockGenDtos.EditRequest(
                "req-1", "draft-1", playerKey, 0L, sha, "{\"astVersion\":1}", "make it darker",
                BlockResolution.R32, deadline, null);
        assertNull(legacy.effort());
        assertNull(explicitNull.effort());
        assertEquals(explicitNull, legacy);

        for (BlockGenEffort effort : BlockGenEffort.values()) {
            var edit = new BlockGenDtos.EditRequest(
                    "req-1", "draft-1", playerKey, 0L, sha, "{\"astVersion\":1}", "make it darker",
                    BlockResolution.R32, deadline, effort);
            assertEquals(effort, edit.effort());
            assertEquals(sha, edit.baseModelSha256());
            assertEquals(deadline, edit.deadlineEpochMs());
        }
    }
}
