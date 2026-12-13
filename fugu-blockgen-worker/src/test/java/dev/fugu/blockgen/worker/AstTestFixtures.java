package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.BlockBlastTier;
import dev.fugu.contracts.blocks.BlockFace6;
import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockHardnessTier;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockPistonPolicy;
import dev.fugu.contracts.blocks.BlockRenderLayer;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockTextureAst;
import dev.fugu.contracts.blocks.BlockToolKind;
import java.util.ArrayList;
import java.util.List;

/** Shared deterministic fixtures for worker tests. */
final class AstTestFixtures {
    private AstTestFixtures() {}

    static BlockPhysicsSpec physics() {
        return new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, 0, false, BlockToolKind.PICKAXE,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
    }

    static BlockTextureAst simpleAst(BlockResolution resolution, int firstFaceColor) {
        List<BlockTextureAst.FaceOps> faces = new ArrayList<>();
        for (BlockFace6 face : BlockFace6.stripOrder()) {
            int c = firstFaceColor + face.index() * 0x010101;
            faces.add(new BlockTextureAst.FaceOps(face, List.of(BlockTextureAst.TextureOp.fill(c))));
        }
        return BlockTextureAst.of(resolution, faces);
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

    /** Deterministic ARGB pattern including transparent pixels with non-zero RGB bits. */
    static int[] patternedStrip(BlockResolution resolution) {
        int w = resolution.stripWidth();
        int h = resolution.stripHeight();
        int[] px = new int[w * h];
        // Structured (compressible) pattern: a 64x64-face random strip would exceed the
        // 64 KiB PNG budget on its own. Sparse transparent pixels below still exercise
        // alpha==0 RGB preservation.
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int cx = x / 8, cy = y / 8;
                int r = (cx * 37 + cy * 91) & 0xFF;
                int g = (cx * 57 + cy * 17) & 0xFF;
                int b = (cx * 11 + cy * 131) & 0xFF;
                px[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        px[0] = 0x00123456;
        if (px.length > 7) px[7] = 0x00ABCDEF;
        if (px.length > 13) px[13] = 0x7F112233;
        if (px.length > 20) px[20] = 0x00000000;
        return px;
    }

    static int[] patternedFace(int edge, long seed) {
        int[] px = new int[edge * edge];
        for (int i = 0; i < px.length; i++) {
            long v = BlockTextureRasterizer.splitMix64(seed ^ i);
            px[i] = 0xFF000000 | (int) (v & 0xFFFFFF);
        }
        if (px.length > 3) px[3] = 0x00FEDCBA;
        return px;
    }
}
