package dev.fugu.map.core.mesh;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ChunkSectionInputTest {

    private static final String SHA = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Test
    void emptyDefaultsToAir() {
        ChunkSectionInput in = ChunkSectionInput.empty();
        assertEquals(4096, in.renderCategories().length);
        assertEquals(BlockRenderCategory.AIR, in.categoryAt(15, 15, 15));
        assertEquals(PrimitiveShape.NONE, in.shapeAt(0, 0, 0));
        assertEquals(0xFFFFFF, in.biomeColorRgbAt(3, 4, 5));
        assertFalse(in.isNeighborOpaque(MeshBlockFacing.UP, 0, 0));
        assertTrue(in.customBlockOverlays().isEmpty());
    }

    @Test
    void indexLayoutIsYZX() {
        assertEquals(0, ChunkSectionInput.indexOf(0, 0, 0));
        assertEquals(1, ChunkSectionInput.indexOf(1, 0, 0));
        assertEquals(16, ChunkSectionInput.indexOf(0, 0, 1));
        assertEquals(256, ChunkSectionInput.indexOf(0, 1, 0));
        assertEquals(4095, ChunkSectionInput.indexOf(15, 15, 15));
        assertThrows(IllegalArgumentException.class, () -> ChunkSectionInput.indexOf(16, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> ChunkSectionInput.indexOf(0, -1, 0));
    }

    @Test
    void builderSetsCellAndNeighborAndOverlay() {
        CustomBlockOverlayInput overlay = new CustomBlockOverlayInput(
                1, 2, 3, MeshBlockFacing.EAST, (byte) 5, SHA, 32,
                CustomBlockRenderLayer.CUTOUT, 9);
        ChunkSectionInput in = ChunkSectionInput.builder()
                .set(1, 2, 3, BlockRenderCategory.PRIMITIVE_SHAPE, PrimitiveShape.SLAB_BOTTOM, 7, 0x12AB34)
                .setLights(1, 2, 3, 10, 4)
                .setNeighborOpaque(MeshBlockFacing.EAST, 3, 2, true)
                .addOverlay(overlay)
                .build();
        assertEquals(BlockRenderCategory.PRIMITIVE_SHAPE, in.categoryAt(1, 2, 3));
        assertEquals(PrimitiveShape.SLAB_BOTTOM, in.shapeAt(1, 2, 3));
        assertEquals(7, in.textureLayerIdAt(1, 2, 3));
        assertEquals(0x12AB34, in.biomeColorRgbAt(1, 2, 3));
        assertEquals(10, in.skyLightAt(1, 2, 3));
        assertEquals(4, in.blockLightAt(1, 2, 3));
        assertTrue(in.isNeighborOpaque(MeshBlockFacing.EAST, 3, 2));
        assertEquals(List.of(overlay), in.customBlockOverlays());
        assertEquals(2, overlay.facingId());
    }

    @Test
    void constructorDefensivelyCopiesArrays() {
        BlockRenderCategory[] cats = new BlockRenderCategory[4096];
        java.util.Arrays.fill(cats, BlockRenderCategory.AIR);
        cats[0] = BlockRenderCategory.FULL_OPAQUE;
        PrimitiveShape[] shapes = new PrimitiveShape[4096];
        java.util.Arrays.fill(shapes, PrimitiveShape.NONE);
        int[] tex = new int[4096];
        int[] biome = new int[4096];
        java.util.Arrays.fill(biome, 0xFFFFFF);
        int[] sky = new int[4096];
        int[] block = new int[4096];
        boolean[][] neighbors = new boolean[6][256];
        ChunkSectionInput in = new ChunkSectionInput(cats, shapes, tex, biome, sky, block, neighbors, List.of());
        cats[0] = BlockRenderCategory.AIR;
        neighbors[0][0] = true;
        biome[0] = 0;
        assertEquals(BlockRenderCategory.FULL_OPAQUE, in.categoryAt(0, 0, 0));
        assertFalse(in.isNeighborOpaque(MeshBlockFacing.NORTH, 0, 0));
        assertEquals(0xFFFFFF, in.biomeColorRgbAt(0, 0, 0));
        int[] leaked = in.biomeColorRgb();
        leaked[0] = 0;
        assertEquals(0xFFFFFF, in.biomeColorRgbAt(0, 0, 0));
    }

    @Test
    void constructorRejectsBadLengthsAndValues() {
        BlockRenderCategory[] cats = new BlockRenderCategory[4096];
        java.util.Arrays.fill(cats, BlockRenderCategory.AIR);
        PrimitiveShape[] shapes = new PrimitiveShape[4096];
        java.util.Arrays.fill(shapes, PrimitiveShape.NONE);
        int[] ok = new int[4096];
        java.util.Arrays.fill(ok, 0xFFFFFF);
        int[] zeros = new int[4096];
        boolean[][] neighbors = new boolean[6][256];

        assertThrows(IllegalArgumentException.class, () -> new ChunkSectionInput(
                new BlockRenderCategory[8], shapes, zeros, ok, zeros, zeros, neighbors, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ChunkSectionInput(
                cats, shapes, zeros, ok, zeros, zeros, new boolean[6][255], List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ChunkSectionInput(
                cats, shapes, zeros, ok, zeros, zeros, new boolean[5][256], List.of()));
        int[] badLight = new int[4096];
        badLight[0] = 16;
        assertThrows(IllegalArgumentException.class, () -> new ChunkSectionInput(
                cats, shapes, zeros, ok, badLight, zeros, neighbors, List.of()));
        int[] badBiome = ok.clone();
        badBiome[0] = 0x1000000;
        assertThrows(IllegalArgumentException.class, () -> new ChunkSectionInput(
                cats, shapes, zeros, badBiome, zeros, zeros, neighbors, List.of()));
        assertArrayEquals(new int[4096], zeros);
    }

    @Test
    void overlayValidation() {
        assertThrows(IllegalArgumentException.class, () -> new CustomBlockOverlayInput(
                16, 0, 0, MeshBlockFacing.UP, (byte) 0, SHA, 16, CustomBlockRenderLayer.SOLID, 0));
        assertThrows(IllegalArgumentException.class, () -> new CustomBlockOverlayInput(
                0, 0, 0, MeshBlockFacing.UP, (byte) 8, SHA, 16, CustomBlockRenderLayer.SOLID, 0));
        assertThrows(IllegalArgumentException.class, () -> new CustomBlockOverlayInput(
                0, 0, 0, MeshBlockFacing.UP, (byte) 0, SHA.toUpperCase(), 16,
                CustomBlockRenderLayer.SOLID, 0));
        assertThrows(IllegalArgumentException.class, () -> new CustomBlockOverlayInput(
                0, 0, 0, MeshBlockFacing.UP, (byte) 0, "abcd", 16, CustomBlockRenderLayer.SOLID, 0));
        assertThrows(IllegalArgumentException.class, () -> new CustomBlockOverlayInput(
                0, 0, 0, MeshBlockFacing.UP, (byte) 0, SHA, 24, CustomBlockRenderLayer.SOLID, 0));
        assertThrows(IllegalArgumentException.class, () -> new CustomBlockOverlayInput(
                0, 0, 0, MeshBlockFacing.UP, (byte) 0, SHA, 16, CustomBlockRenderLayer.SOLID, 16));
        assertThrows(IllegalArgumentException.class, () -> new CustomBlockOverlayInput(
                0, 0, 0, 6, (byte) 0, SHA, 64, 0, 0));
        CustomBlockOverlayInput ok = new CustomBlockOverlayInput(
                0, 15, 0, 4, (byte) 7, SHA, 64, 2, 15);
        assertEquals(MeshBlockFacing.UP, ok.facing());
        assertEquals(CustomBlockRenderLayer.TRANSLUCENT, ok.renderLayer());
        assertEquals(32, ok.textureSha256Bytes().length);
        assertEquals(SHA, CustomBlockOverlayInput.toSha256Hex(ok.textureSha256Bytes()));
    }

    @Test
    void facingIdsAndDirections() {
        assertEquals(0, MeshBlockFacing.NORTH.id());
        assertEquals(1, MeshBlockFacing.SOUTH.id());
        assertEquals(2, MeshBlockFacing.EAST.id());
        assertEquals(3, MeshBlockFacing.WEST.id());
        assertEquals(4, MeshBlockFacing.UP.id());
        assertEquals(5, MeshBlockFacing.DOWN.id());
        assertEquals(MeshBlockFacing.SOUTH, MeshBlockFacing.NORTH.opposite());
        assertEquals(-1, MeshBlockFacing.NORTH.dz());
        assertThrows(IllegalArgumentException.class, () -> MeshBlockFacing.fromId(6));
        assertThrows(IllegalArgumentException.class, () -> MeshBlockFacing.fromId(-1));
    }
}
