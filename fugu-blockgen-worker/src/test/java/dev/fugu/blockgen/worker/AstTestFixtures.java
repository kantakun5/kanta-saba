package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.BlockBlastTier;
import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockGenEffort;
import dev.fugu.contracts.blocks.BlockHardnessTier;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockPistonPolicy;
import dev.fugu.contracts.blocks.BlockRenderLayer;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockToolKind;
import dev.fugu.contracts.blocks.CustomModelAst;
import java.util.ArrayList;
import java.util.List;

/** Shared deterministic fixtures for worker tests (CustomModelAst v1). */
final class AstTestFixtures {
    private AstTestFixtures() {}

    static BlockPhysicsSpec physics() {
        return new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, 0, false, BlockToolKind.PICKAXE,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
    }

    /** Simple 1x1 footprint box (16 units tall) with one flat-coloured material. */
    static CustomModelAst simpleAst(BlockResolution resolution, int colorRgb) {
        List<CustomModelAst.Material> materials = List.of(new CustomModelAst.Material(
                "mat", colorRgb, 0, 128,
                List.of(CustomModelAst.TextureOp.fill(colorRgb))));
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        addBox(vertices, polygons, 0, 0, 0, 16, 16, 16, "mat");
        return CustomModelAst.of(new CustomModelAst.Footprint(1, 1), resolution, materials, vertices, polygons);
    }

    /** 4x2 modern black stainless desk: top slab, four legs, drawer unit. */
    static CustomModelAst deskAst(BlockResolution resolution) {
        int edge = resolution.edge();
        CustomModelAst.Material steel = new CustomModelAst.Material(
                "steel", 0x2B2F33, 220, 70,
                List.of(
                        CustomModelAst.TextureOp.fill(0x2B2F33),
                        CustomModelAst.TextureOp.noise(0, 0, edge - 1, edge - 1, 42L, 0x343A40),
                        CustomModelAst.TextureOp.border(0, 0, edge - 1, edge - 1, 1, 0x454C52)));
        CustomModelAst.Material darkSteel = new CustomModelAst.Material(
                "darksteel", 0x1C1F22, 180, 110,
                List.of(CustomModelAst.TextureOp.fill(0x1C1F22)));
        List<CustomModelAst.Vertex> vertices = new ArrayList<>();
        List<CustomModelAst.Polygon> polygons = new ArrayList<>();
        // Top slab: full 4x2 footprint (64 x 32), y 44..48.
        addBox(vertices, polygons, 0, 44, 0, 64, 48, 32, "steel");
        // Four legs inset by 2 units, y 0..44.
        addBox(vertices, polygons, 2, 0, 2, 6, 44, 6, "steel");
        addBox(vertices, polygons, 58, 0, 2, 62, 44, 6, "steel");
        addBox(vertices, polygons, 2, 0, 26, 6, 44, 30, "steel");
        addBox(vertices, polygons, 58, 0, 26, 62, 44, 30, "steel");
        // Drawer unit under the right side, y 28..44.
        addBox(vertices, polygons, 44, 28, 3, 60, 44, 29, "darksteel");
        return CustomModelAst.of(
                new CustomModelAst.Footprint(4, 2), resolution,
                List.of(steel, darkSteel), vertices, polygons);
    }

    /** Appends an axis-aligned box (8 vertices, 6 quad polygons) to the mesh lists. */
    static void addBox(List<CustomModelAst.Vertex> vertices, List<CustomModelAst.Polygon> polygons,
                       int x0, int y0, int z0, int x1, int y1, int z1, String material) {
        int base = vertices.size();
        vertices.add(new CustomModelAst.Vertex(x0, y0, z0)); // 0 bottom min corner
        vertices.add(new CustomModelAst.Vertex(x1, y0, z0)); // 1
        vertices.add(new CustomModelAst.Vertex(x1, y0, z1)); // 2
        vertices.add(new CustomModelAst.Vertex(x0, y0, z1)); // 3
        vertices.add(new CustomModelAst.Vertex(x0, y1, z0)); // 4 top
        vertices.add(new CustomModelAst.Vertex(x1, y1, z0)); // 5
        vertices.add(new CustomModelAst.Vertex(x1, y1, z1)); // 6
        vertices.add(new CustomModelAst.Vertex(x0, y1, z1)); // 7
        polygons.add(new CustomModelAst.Polygon(List.of(base + 0, base + 1, base + 2, base + 3), material)); // bottom
        polygons.add(new CustomModelAst.Polygon(List.of(base + 4, base + 7, base + 6, base + 5), material)); // top
        polygons.add(new CustomModelAst.Polygon(List.of(base + 0, base + 4, base + 5, base + 1), material)); // z min
        polygons.add(new CustomModelAst.Polygon(List.of(base + 3, base + 2, base + 6, base + 7), material)); // z max
        polygons.add(new CustomModelAst.Polygon(List.of(base + 0, base + 3, base + 7, base + 4), material)); // x min
        polygons.add(new CustomModelAst.Polygon(List.of(base + 1, base + 5, base + 6, base + 2), material)); // x max
    }

    static BlockGenDtos.GenerateRequest generateRequest(String id, String playerKey, BlockResolution res) {
        return new BlockGenDtos.GenerateRequest(
                id, "draft-1", playerKey, 0, "make a stone block", res, physics(),
                System.currentTimeMillis() + 60_000);
    }

    static BlockGenDtos.GenerateRequest generateRequestAt(
            String id, String playerKey, BlockResolution res, long deadlineEpochMs) {
        return new BlockGenDtos.GenerateRequest(
                id, "draft-1", playerKey, 0, "make a stone block", res, physics(), deadlineEpochMs);
    }

    static BlockGenDtos.GenerateRequest generateRequestWithEffort(
            String id, String playerKey, BlockResolution res, BlockGenEffort effort, long deadlineEpochMs) {
        return new BlockGenDtos.GenerateRequest(
                id, "draft-1", playerKey, 0, "make a stone block", res, physics(), deadlineEpochMs, effort);
    }

    /** Builds a valid EditRequest whose base JSON + SHA match {@code baseAst}. */
    static BlockGenDtos.EditRequest editRequest(
            String id, String playerKey, BlockResolution res, CustomModelAst baseAst,
            String prompt, long deadlineEpochMs) {
        String baseModelJson = ModelAstParser.toJson(baseAst);
        return new BlockGenDtos.EditRequest(
                id, "draft-1", playerKey, 0, Sha256.hex(baseModelJson), baseModelJson,
                prompt, res, deadlineEpochMs);
    }

    static BlockGenDtos.EditRequest editRequestWithEffort(
            String id, String playerKey, BlockResolution res, CustomModelAst baseAst,
            String prompt, long deadlineEpochMs, BlockGenEffort effort) {
        String baseModelJson = ModelAstParser.toJson(baseAst);
        return new BlockGenDtos.EditRequest(
                id, "draft-1", playerKey, 0, Sha256.hex(baseModelJson), baseModelJson,
                prompt, res, deadlineEpochMs, effort);
    }

    /** Deterministic ARGB pattern (compressible) for codec tests. */
    static int[] patternedPixels(int width, int height) {
        int[] px = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int cx = x / 8, cy = y / 8;
                int r = (cx * 37 + cy * 91) & 0xFF;
                int g = (cx * 57 + cy * 17) & 0xFF;
                int b = (cx * 11 + cy * 131) & 0xFF;
                px[y * width + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        if (px.length > 0) px[0] = 0x00123456;
        if (px.length > 7) px[7] = 0x00ABCDEF;
        if (px.length > 13) px[13] = 0x7F112233;
        if (px.length > 20) px[20] = 0x00000000;
        return px;
    }

    static int[] patternedTile(int edge, long seed) {
        int[] px = new int[edge * edge];
        for (int i = 0; i < px.length; i++) {
            long v = ModelMaterialRasterizer.splitMix64(seed ^ i);
            px[i] = 0xFF000000 | (int) (v & 0xFFFFFF);
        }
        if (px.length > 3) px[3] = 0x00FEDCBA;
        return px;
    }
}
