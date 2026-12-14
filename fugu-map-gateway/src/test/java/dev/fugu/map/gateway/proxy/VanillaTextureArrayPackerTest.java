package dev.fugu.map.gateway.proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VanillaTextureArrayPackerTest {
    @TempDir
    Path tempDir;

    @Test
    void extracts16x16AndTopFrameOfAnimatedStripFromJarWithAliases() throws Exception {
        Path mockJar = tempDir.resolve("mc-26.2-client.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(mockJar))) {
            writePngEntry(zos, "assets/minecraft/textures/block/stone.png", solidImage(16, 16, 0xFF808080));
            writePngEntry(zos, "assets/minecraft/textures/block/grass_block_top.png", solidImage(16, 16, 0xFF55AA33));
            writePngEntry(zos, "assets/minecraft/textures/block/oak_planks.png", solidImage(16, 16, 0xFF8F7748));
            writePngEntry(zos, "assets/minecraft/textures/block/stone_bricks.png", solidImage(16, 16, 0xFF7A7A7A));
            writePngEntry(zos, "assets/minecraft/textures/block/glass.png", solidImage(16, 16, 0xCCDDEEFF));
            writePngEntry(zos, "assets/minecraft/textures/block/crimson_nylium_top.png", solidImage(16, 16, 0xFF882222));
            // 16x32 vertical animation strip: top frame is blue, bottom frame is red.
            BufferedImage anim = new BufferedImage(16, 32, BufferedImage.TYPE_INT_ARGB);
            fill(anim, 0, 0, 16, 16, 0xCC1144EE);
            fill(anim, 0, 16, 16, 16, 0xCCEE1111);
            writePngEntry(zos, "assets/minecraft/textures/block/water_still.png", anim);
            // Invalid size entry (8x8) must be skipped.
            writePngEntry(zos, "assets/minecraft/textures/block/broken.png", solidImage(8, 8, 0xFFFF00FF));
        }

        VanillaTextureArrayPacker packer = new VanillaTextureArrayPacker();
        VanillaTextureArrayPacker.PackedTextureArray packed = packer.build(mockJar);
        assertTrue(packed.extractedFromJar());
        assertEquals(16, packed.tileSize());
        assertEquals(7, packed.layerCount());
        assertEquals(7 * 16 * 16 * 4, packed.rgbaBytes().length);

        int stoneIdx = packed.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("stone"));
        int grassIdx = packed.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("grass_block"));
        int waterIdx = packed.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("water"));
        int oakIdx = packed.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("oak_planks"));
        int stoneBrickIdx = packed.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("stone_bricks"));
        int glassIdx = packed.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("glass"));
        int nyliumIdx = packed.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("crimson_nylium"));
        assertEquals(0, stoneIdx);
        assertTrue(grassIdx > 0);
        assertTrue(waterIdx > 0);
        assertEquals(oakIdx, packed.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("oak_stairs")));
        assertEquals(oakIdx, packed.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("oak_slab")));
        assertEquals(oakIdx, packed.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("oak_fence")));
        assertEquals(stoneBrickIdx, packed.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("stone_brick_stairs")));
        assertEquals(stoneBrickIdx, packed.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("stone_brick_wall")));
        assertEquals(glassIdx, packed.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("glass_pane")));
        assertTrue(nyliumIdx > 0);

        // Verify top frame (blue: R=0x11, G=0x44, B=0xEE, A=0xCC) was extracted for water_still.
        int waterOffset = waterIdx * 16 * 16 * 4;
        byte[] rgba = packed.rgbaBytes();
        assertEquals((byte) 0x11, rgba[waterOffset]);
        assertEquals((byte) 0x44, rgba[waterOffset + 1]);
        assertEquals((byte) 0xEE, rgba[waterOffset + 2]);
        assertEquals((byte) 0xCC, rgba[waterOffset + 3]);

        assertNotNull(packed.manifestJson());
        assertTrue(packed.manifestJson().contains("\"extractedFromJar\":true"));
        assertTrue(packed.manifestJson().contains("\"layerCount\":7"));
    }

    @Test
    void fallsBackToMapColorTilesWhenJarAbsentOrEmpty() throws Exception {
        VanillaTextureArrayPacker packer = new VanillaTextureArrayPacker();
        VanillaTextureArrayPacker.PackedTextureArray missing = packer.build(tempDir.resolve("missing.jar"));
        assertFalse(missing.extractedFromJar());
        assertEquals(16, missing.tileSize());
        assertTrue(missing.layerCount() >= 20);
        assertEquals(missing.layerCount() * 16 * 16 * 4, missing.rgbaBytes().length);

        // Layer 0 is neutral stone (#7D7D7D).
        assertEquals(0, missing.textureLayerIdToIndex().get(0));
        assertEquals(0, missing.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("stone")));
        byte[] rgba = missing.rgbaBytes();
        assertEquals((byte) 0x7D, rgba[0]);
        assertEquals((byte) 0x7D, rgba[1]);
        assertEquals((byte) 0x7D, rgba[2]);
        assertEquals((byte) 0xFF, rgba[3]);
        assertEquals(
                missing.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("oak_planks")),
                missing.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("oak_stairs")));
        assertEquals(
                missing.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("cobblestone")),
                missing.textureLayerIdToIndex().get(VanillaTextureArrayPacker.textureLayerIdForBlock("cobblestone_wall")));

        // Empty ZIP also falls back cleanly.
        Path emptyJar = tempDir.resolve("empty.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(emptyJar))) {
            zos.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zos.write("Manifest-Version: 1.0\n".getBytes());
            zos.closeEntry();
        }
        VanillaTextureArrayPacker.PackedTextureArray empty = packer.build(emptyJar);
        assertFalse(empty.extractedFromJar());
        assertEquals(missing.layerCount(), empty.layerCount());
    }

    private static void writePngEntry(ZipOutputStream zos, String path, BufferedImage img) throws IOException {
        zos.putNextEntry(new ZipEntry(path));
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        zos.write(baos.toByteArray());
        zos.closeEntry();
    }

    private static BufferedImage solidImage(int w, int h, int argb) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        fill(img, 0, 0, w, h, argb);
        return img;
    }

    private static void fill(BufferedImage img, int x0, int y0, int w, int h, int argb) {
        for (int y = y0; y < y0 + h; y++) {
            for (int x = x0; x < x0 + w; x++) {
                img.setRGB(x, y, argb);
            }
        }
    }
}
