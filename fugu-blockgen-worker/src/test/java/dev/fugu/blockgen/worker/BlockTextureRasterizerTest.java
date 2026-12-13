package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.BlockFace6;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockTextureAst;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.blocks.FaceRect;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

class BlockTextureRasterizerTest {

    private static BlockTextureAst goldenAst() {
        List<BlockTextureAst.FaceOps> faces = new ArrayList<>();
        for (BlockFace6 face : BlockFace6.stripOrder()) {
            List<BlockTextureAst.TextureOp> ops = new ArrayList<>();
            if (face == BlockFace6.UP) {
                ops.add(BlockTextureAst.TextureOp.noise(0, 0, 15, 15, 42L, 0x808080));
                ops.add(BlockTextureAst.TextureOp.pixel(0, 0, 0xFF0000));
            } else {
                ops.add(BlockTextureAst.TextureOp.fill(0x112233 + face.index()));
            }
            faces.add(new BlockTextureAst.FaceOps(face, ops));
        }
        return BlockTextureAst.of(BlockResolution.R16, faces);
    }

    @Test
    void codecPreservesTransparentRgbBitsExactlyForAllResolutions() {
        for (BlockResolution res : BlockResolution.values()) {
            int[] px = AstTestFixtures.patternedStrip(res);
            byte[] png = DeterministicPngCodec.encode(px, res.stripWidth(), res.stripHeight());
            var decoded = DeterministicPngCodec.decode(png);
            assertEquals(res.stripWidth(), decoded.width());
            assertEquals(res.stripHeight(), decoded.height());
            assertArrayEquals(px, decoded.argb(), "0-bit ARGB mismatch for " + res);
            assertEquals(0x00123456, decoded.argb()[0]);
        }
    }

    @Test
    void decodeRejectsTrailingGarbageAfterIend() {
        int[] px = AstTestFixtures.patternedStrip(BlockResolution.R16);
        byte[] png = DeterministicPngCodec.encode(px, 96, 16);
        byte[] withGarbage = java.util.Arrays.copyOf(png, png.length + 1);
        withGarbage[png.length] = 0x00;
        WorkerException ex = assertThrows(WorkerException.class,
                () -> DeterministicPngCodec.decode(withGarbage));
        assertEquals(CustomBlockErrorCode.PNG_CORRUPT, ex.code());
    }

    @Test
    void rasterizesAllSixFacesAtAllResolutions() {
        for (BlockResolution res : BlockResolution.values()) {
            BlockTextureAst ast = AstTestFixtures.simpleAst(res, 0x203040);
            int[] strip = BlockTextureRasterizer.rasterize(ast);
            assertEquals(res.stripWidth() * res.stripHeight(), strip.length);
            int edge = res.edge();
            for (BlockFace6 face : BlockFace6.stripOrder()) {
                int expected = 0xFF000000 | (0x203040 + face.index() * 0x010101);
                int midX = face.index() * edge + edge / 2;
                assertEquals(expected, strip[(edge / 2) * res.stripWidth() + midX], face.name());
            }
            byte[] png1 = BlockTextureRasterizer.rasterizeToPng(ast);
            byte[] png2 = BlockTextureRasterizer.rasterizeToPng(ast);
            assertArrayEquals(png1, png2, "rasterizer must be deterministic");
        }
    }

    @Test
    void editRegionIsZeroBitOutsideMaskAcrossFacesResolutionsAndRects() throws Exception {
        for (BlockResolution res : BlockResolution.values()) {
            int edge = res.edge();
            int[] basePixels = AstTestFixtures.patternedStrip(res);
            byte[] basePng = DeterministicPngCodec.encode(basePixels, res.stripWidth(), res.stripHeight());
            String sha = hex(basePng);
            List<FaceRect> rects = List.of(
                    new FaceRect(BlockFace6.UP, 0, 0, 0, 0),
                    new FaceRect(BlockFace6.DOWN, 1, 1, Math.min(2, edge - 1), Math.min(3, edge - 1)),
                    new FaceRect(BlockFace6.NORTH, edge - 1, edge - 1, edge - 1, edge - 1),
                    new FaceRect(BlockFace6.SOUTH, 0, 0, edge - 1, edge - 1),
                    new FaceRect(BlockFace6.EAST, 1, 2, Math.min(3, edge - 1), Math.min(4, edge - 1)),
                    new FaceRect(BlockFace6.WEST, 0, edge - 1, 0, edge - 1));
            for (FaceRect rect : rects) {
                int[] replacement = AstTestFixtures.patternedFace(edge, 99L + rect.face().index());
                byte[] edited = BlockTextureRasterizer.editRegion(basePng, sha, res, rect, replacement);
                int[] out = DeterministicPngCodec.decode(edited).argb();
                int w = res.stripWidth();
                for (int y = 0; y < edge; y++) {
                    for (int x = 0; x < w; x++) {
                        int localX = x - rect.face().index() * edge;
                        boolean inside = localX >= rect.x0() && localX <= rect.x1()
                                && y >= rect.y0() && y <= rect.y1()
                                && x >= rect.face().index() * edge && x < (rect.face().index() + 1) * edge;
                        int expected = inside ? replacement[y * edge + localX] : basePixels[y * w + x];
                        assertEquals(expected, out[y * w + x],
                                res + " " + rect + " at " + x + "," + y);
                    }
                }
            }
        }
    }

    @Test
    void editRegionRejectsShaMismatchAndDimensionMismatch() throws Exception {
        BlockResolution res = BlockResolution.R16;
        byte[] base = DeterministicPngCodec.encode(
                AstTestFixtures.patternedStrip(res), res.stripWidth(), res.stripHeight());
        FaceRect rect = new FaceRect(BlockFace6.UP, 0, 0, 1, 1);
        int[] repl = AstTestFixtures.patternedFace(16, 7L);
        WorkerException shaEx = assertThrows(WorkerException.class,
                () -> BlockTextureRasterizer.editRegion(base, "0".repeat(64), res, rect, repl));
        assertEquals(CustomBlockErrorCode.PNG_HASH_MISMATCH, shaEx.code());

        String ownSha = hex(base);
        WorkerException dimEx = assertThrows(WorkerException.class,
                () -> BlockTextureRasterizer.editRegion(base, ownSha, BlockResolution.R32, rect,
                        AstTestFixtures.patternedFace(32, 7L)));
        assertEquals(CustomBlockErrorCode.PNG_DIMENSION_INVALID, dimEx.code());
    }

    @Test
    void copyFaceCycleAndSelfReferenceRejected() {
        List<BlockTextureAst.FaceOps> cycle = new ArrayList<>();
        for (BlockFace6 face : BlockFace6.stripOrder()) {
            List<BlockTextureAst.TextureOp> ops = new ArrayList<>();
            if (face == BlockFace6.UP) ops.add(BlockTextureAst.TextureOp.copyFace(BlockFace6.DOWN, false, false, false));
            else if (face == BlockFace6.DOWN) ops.add(BlockTextureAst.TextureOp.copyFace(BlockFace6.UP, false, false, false));
            else ops.add(BlockTextureAst.TextureOp.fill(0x101010));
            cycle.add(new BlockTextureAst.FaceOps(face, ops));
        }
        BlockTextureAst cyclic = BlockTextureAst.of(BlockResolution.R16, cycle);
        assertThrows(IllegalArgumentException.class, () -> BlockTextureRasterizer.rasterize(cyclic));

        List<BlockTextureAst.FaceOps> self = new ArrayList<>();
        for (BlockFace6 face : BlockFace6.stripOrder()) {
            List<BlockTextureAst.TextureOp> ops = new ArrayList<>();
            if (face == BlockFace6.UP) ops.add(BlockTextureAst.TextureOp.copyFace(BlockFace6.UP, false, false, false));
            else ops.add(BlockTextureAst.TextureOp.fill(0x101010));
            self.add(new BlockTextureAst.FaceOps(face, ops));
        }
        assertThrows(IllegalArgumentException.class,
                () -> BlockTextureRasterizer.rasterize(BlockTextureAst.of(BlockResolution.R16, self)));
    }

    @Test
    void lineWithNegativeSlopeDrawsCorrectly() {
        int edge = 16;
        List<BlockTextureAst.FaceOps> faces = new ArrayList<>();
        for (BlockFace6 face : BlockFace6.stripOrder()) {
            List<BlockTextureAst.TextureOp> ops = new ArrayList<>();
            ops.add(BlockTextureAst.TextureOp.fill(0x000000));
            if (face == BlockFace6.UP) {
                // Anti-diagonal: x0 > x1 and y0 < y1.
                ops.add(BlockTextureAst.TextureOp.line(15, 0, 0, 15, 0x00FF00));
            } else if (face == BlockFace6.DOWN) {
                // Shallow negative slope: x0 > x1, y0 < y1.
                ops.add(BlockTextureAst.TextureOp.line(15, 3, 0, 5, 0x0000FF));
            } else if (face == BlockFace6.NORTH) {
                // Steep negative slope: y0 > y1.
                ops.add(BlockTextureAst.TextureOp.line(3, 15, 5, 0, 0xFFFF00));
            }
            faces.add(new BlockTextureAst.FaceOps(face, ops));
        }
        int[] strip = BlockTextureRasterizer.rasterize(BlockTextureAst.of(BlockResolution.R16, faces));
        int w = 6 * edge;
        // UP anti-diagonal: endpoints and exact diagonal pixels.
        for (int i = 0; i < edge; i++) {
            assertEquals(0xFF00FF00, strip[i * w + (edge - 1 - i)], "UP diagonal i=" + i);
        }
        assertEquals(0xFF000000, strip[0 * w + 0], "UP top-left stays background");
        // DOWN shallow negative slope: endpoints reached, one pixel per x (16 px).
        int downOff = BlockFace6.DOWN.index() * edge;
        assertEquals(0xFF0000FF, strip[3 * w + downOff + 15]);
        assertEquals(0xFF0000FF, strip[5 * w + downOff + 0]);
        int blueCount = 0;
        for (int y = 0; y < edge; y++) {
            for (int x = 0; x < edge; x++) {
                if (strip[y * w + downOff + x] == 0xFF0000FF) blueCount++;
            }
        }
        assertEquals(16, blueCount);
        // NORTH steep negative slope: endpoints reached.
        int northOff = BlockFace6.NORTH.index() * edge;
        assertEquals(0xFFFFFF00, strip[15 * w + northOff + 3]);
        assertEquals(0xFFFFFF00, strip[0 * w + northOff + 5]);
    }

    @Test
    void copyFaceFlipAndRotateSemantics() {
        int edge = 16;
        List<BlockTextureAst.FaceOps> faces = new ArrayList<>();
        for (BlockFace6 face : BlockFace6.stripOrder()) {
            List<BlockTextureAst.TextureOp> ops = new ArrayList<>();
            if (face == BlockFace6.DOWN) {
                ops.add(BlockTextureAst.TextureOp.fill(0x000000));
                ops.add(BlockTextureAst.TextureOp.pixel(2, 0, 0x00FF00));
                ops.add(BlockTextureAst.TextureOp.pixel(0, 3, 0x0000FF));
            } else if (face == BlockFace6.NORTH) {
                ops.add(BlockTextureAst.TextureOp.copyFace(BlockFace6.DOWN, true, false, false));
            } else if (face == BlockFace6.EAST) {
                ops.add(BlockTextureAst.TextureOp.copyFace(BlockFace6.DOWN, false, false, true));
            } else {
                ops.add(BlockTextureAst.TextureOp.fill(0x111111));
            }
            faces.add(new BlockTextureAst.FaceOps(face, ops));
        }
        int[] strip = BlockTextureRasterizer.rasterize(BlockTextureAst.of(BlockResolution.R16, faces));
        int w = 6 * edge;
        // flipX: green (2,0)->(13,0), blue (0,3)->(15,3) on NORTH
        assertEquals(0xFF00FF00, strip[0 * w + BlockFace6.NORTH.index() * edge + 13]);
        assertEquals(0xFF0000FF, strip[3 * w + BlockFace6.NORTH.index() * edge + 15]);
        // rotate90 clockwise: green (2,0)->(15,2), blue (0,3)->(12,0) on EAST
        assertEquals(0xFF00FF00, strip[2 * w + BlockFace6.EAST.index() * edge + 15]);
        assertEquals(0xFF0000FF, strip[0 * w + BlockFace6.EAST.index() * edge + 12]);
    }

    @Test
    void fixedSeedGoldenSha256() throws Exception {
        byte[] png = BlockTextureRasterizer.rasterizeToPng(goldenAst());
        assertEquals(GOLDEN_SHA256, hex(png));
        // byte-for-byte reproducibility
        assertArrayEquals(png, BlockTextureRasterizer.rasterizeToPng(goldenAst()));
    }

    // Filled from the first verified run; see test output if this ever drifts.
    private static final String GOLDEN_SHA256 = "3c0cfb764a8ccd43215b54a167d69b1add3ea96fa44969c2e89313d4b6c855ea";

    @Test
    void pngOverLimitFailsExplicitlyWithoutShrinking() {
        int w = BlockResolution.R64.stripWidth();
        int h = BlockResolution.R64.stripHeight();
        int[] noisy = new int[w * h];
        for (int i = 0; i < noisy.length; i++) {
            long v = BlockTextureRasterizer.splitMix64(12345L ^ i);
            noisy[i] = 0xFF000000 | (int) (v & 0xFFFFFF);
        }
        byte[] wouldBe = DeterministicPngCodec.encode(noisy, w, h);
        assertTrue(wouldBe.length > dev.fugu.contracts.blocks.CustomBlockContract.MAX_PNG_BYTES,
                "fixture must actually exceed 64 KiB: " + wouldBe.length);
        WorkerException ex = assertThrows(WorkerException.class,
                () -> BlockTextureRasterizer.encodeChecked(noisy, w, h));
        assertEquals(CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED, ex.code());
    }

    @Test
    void allOpsSmokeAndResizeNearest() {
        List<BlockTextureAst.FaceOps> faces = new ArrayList<>();
        for (BlockFace6 face : BlockFace6.stripOrder()) {
            List<BlockTextureAst.TextureOp> ops = List.of(
                    BlockTextureAst.TextureOp.fill(0x202020),
                    BlockTextureAst.TextureOp.rect(1, 1, 6, 6, 0xFF0000),
                    BlockTextureAst.TextureOp.line(0, 15, 15, 15, 0x00FF00, 1),
                    BlockTextureAst.TextureOp.checker(8, 1, 15, 8, 2, 0xFFFFFF, 0x000000),
                    BlockTextureAst.TextureOp.noise(1, 9, 6, 14, 99L, 0x808080),
                    BlockTextureAst.TextureOp.border(9, 9, 14, 14, 1, 0xFFFF00),
                    BlockTextureAst.TextureOp.gradient(0, 8, 15, 8, 0x000000, 0xFFFFFF),
                    BlockTextureAst.TextureOp.pixel(0, 0, 0x123456));
            faces.add(new BlockTextureAst.FaceOps(face, ops));
        }
        int[] strip = BlockTextureRasterizer.rasterize(BlockTextureAst.of(BlockResolution.R16, faces));
        assertEquals(96 * 16, strip.length);
        int w = 96;
        assertEquals(0xFF123456, strip[0]);
        assertEquals(0xFFFF0000, strip[1 * w + 1]);

        int[] src = {0xFF000001, 0xFF000002, 0xFF000003, 0xFF000004};
        int[] up = BlockTextureRasterizer.resizeNearest(src, 2, 2, 4, 4);
        assertArrayEquals(new int[] {
            src[0], src[0], src[1], src[1],
            src[0], src[0], src[1], src[1],
            src[2], src[2], src[3], src[3],
            src[2], src[2], src[3], src[3]}, up);
    }

    static String hex(byte[] bytes) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(bytes);
        return HexFormat.of().formatHex(d);
    }

    static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }
}
