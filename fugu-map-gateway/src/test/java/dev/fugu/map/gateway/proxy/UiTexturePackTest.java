package dev.fugu.map.gateway.proxy;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UiTexturePackTest {
    private static final byte[] PNG_MAGIC = {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    @TempDir
    Path tempDir;

    @Test
    void fallbackBuildsAllTenValidDeterministicPngs() throws Exception {
        UiTexturePack pack = UiTexturePack.fallback();
        assertFalse(pack.extractedFromJar());
        assertEquals(10, UiTexturePack.ALLOWED_NAMES.size());
        assertEquals(UiTexturePack.ALLOWED_NAMES, pack.names());

        UiTexturePack again = UiTexturePack.fallback();
        UiTexturePack fromNullJar = UiTexturePack.build(null);
        assertFalse(fromNullJar.extractedFromJar());

        for (String name : UiTexturePack.ALLOWED_NAMES) {
            byte[] bytes = pack.get(name).orElseThrow(() -> new AssertionError("missing " + name));
            assertPngMagic(bytes);
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
            assertNotNull(img, name);
            int expected = "slot.png".equals(name) ? 18 : 16;
            assertEquals(expected, img.getWidth(), name);
            assertEquals(expected, img.getHeight(), name);
            assertTrue(distinctColors(img).size() > 1, "flat fill for " + name);
            // Deterministic across instances, including the null-JAR build.
            assertArrayEquals(bytes, again.get(name).orElseThrow());
            assertArrayEquals(bytes, fromNullJar.get(name).orElseThrow());
        }

        // Defensive clone: mutating a returned array must not corrupt the pack.
        byte[] mutated = pack.get("emerald.png").orElseThrow();
        mutated[0] = 0;
        assertEquals((byte) 0x89, pack.get("emerald.png").orElseThrow()[0]);
    }

    @Test
    void buildFromMockJarAppliesExactRecipesAndFallsBackPerEntry() throws Exception {
        // Stone source pixel (100,150,200), opaque.
        BufferedImage stone = solidImage(16, 16, argb(255, 100, 150, 200));
        // Spruce source pixel (200,160,120), opaque.
        BufferedImage spruce = solidImage(16, 16, argb(255, 200, 160, 120));
        // Slot animated strip: 18x36, top frame (10,20,30,a=180), bottom frame different.
        BufferedImage slot = new BufferedImage(18, 36, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 36; y++) {
            int c = y < 18 ? argb(180, 10, 20, 30) : argb(180, 200, 210, 220);
            for (int x = 0; x < 18; x++) {
                slot.setRGB(x, y, c);
            }
        }

        Path jar = tempDir.resolve("mock-26.2.jar");
        try (OutputStream fos = Files.newOutputStream(jar);
                ZipOutputStream zip = new ZipOutputStream(fos)) {
            putPng(zip, "assets/minecraft/textures/block/stone.png", pngBytes(stone));
            putPng(zip, "assets/minecraft/textures/block/spruce_planks.png", pngBytes(spruce));
            putPng(zip, "assets/minecraft/textures/gui/sprites/container/slot.png", pngBytes(slot));
            // Corrupt entry: must fall back per-texture, not fail the whole pack.
            putPng(zip, "assets/minecraft/textures/block/dark_oak_planks.png",
                    "not-a-png".getBytes(StandardCharsets.UTF_8));
            // oak / emerald / compass / lantern omitted: partial JAR.
        }

        UiTexturePack pack = UiTexturePack.build(jar);
        assertTrue(pack.extractedFromJar());
        assertEquals(UiTexturePack.ALLOWED_NAMES, pack.names());

        // Exact stone-panel composite: base #C6C6C6, stone alpha-composited at 0x1C / 255.0.
        BufferedImage panel = decode(pack.get("stone-panel.png").orElseThrow());
        double a = 0x1C / 255.0;
        int expectedR = (int) Math.round(100 * a + 0xC6 * (1.0 - a));
        int expectedG = (int) Math.round(150 * a + 0xC6 * (1.0 - a));
        int expectedB = (int) Math.round(200 * a + 0xC6 * (1.0 - a));
        assertEquals(argb(255, expectedR, expectedG, expectedB), panel.getRGB(0, 0));
        assertEquals(argb(255, expectedR, expectedG, expectedB), panel.getRGB(15, 15));

        // Exact stone-tab-inactive composite: base #A6A6A6, stone grain at 0x1C / 255.0.
        BufferedImage tabInactive = decode(pack.get("stone-tab-inactive.png").orElseThrow());
        int tabR = (int) Math.round(100 * a + 0xA6 * (1.0 - a));
        int tabG = (int) Math.round(150 * a + 0xA6 * (1.0 - a));
        int tabB = (int) Math.round(200 * a + 0xA6 * (1.0 - a));
        assertEquals(argb(255, tabR, tabG, tabB), tabInactive.getRGB(0, 0));
        assertEquals(argb(255, tabR, tabG, tabB), tabInactive.getRGB(15, 15));

        // Exact stone-well composite: base #8B8B8B at 0x14 / 255.0.
        BufferedImage well = decode(pack.get("stone-well.png").orElseThrow());
        double aw = 0x14 / 255.0;
        int wellR = (int) Math.round(100 * aw + 0x8B * (1.0 - aw));
        int wellG = (int) Math.round(150 * aw + 0x8B * (1.0 - aw));
        int wellB = (int) Math.round(200 * aw + 0x8B * (1.0 - aw));
        assertEquals(argb(255, wellR, wellG, wellB), well.getRGB(3, 9));

        // Exact spruce-header tint multiply: #A4968A -> R*164/255, G*150/255, B*138/255, alpha=255.
        BufferedImage header = decode(pack.get("spruce-header.png").orElseThrow());
        int tintR = (200 * 164) / 255;
        int tintG = (160 * 150) / 255;
        int tintB = (120 * 138) / 255;
        assertEquals(argb(255, tintR, tintG, tintB), header.getRGB(0, 0));
        assertEquals(argb(255, tintR, tintG, tintB), header.getRGB(15, 15));

        // Slot: top square frame of the taller strip, RGBA preserved.
        BufferedImage slotImg = decode(pack.get("slot.png").orElseThrow());
        assertEquals(18, slotImg.getWidth());
        assertEquals(18, slotImg.getHeight());
        assertEquals(argb(180, 10, 20, 30), slotImg.getRGB(0, 0));
        assertEquals(argb(180, 10, 20, 30), slotImg.getRGB(17, 17));

        // Missing entries and the corrupt dark-oak entry fall back to valid,
        // non-flat procedural PNGs at the right dimensions.
        for (String name : new String[] {"dark-oak-wall.png", "oak-counter.png", "emerald.png",
                "compass.png", "lantern.png"}) {
            byte[] bytes = pack.get(name).orElseThrow(() -> new AssertionError("missing " + name));
            assertPngMagic(bytes);
            BufferedImage img = decode(bytes);
            assertEquals(16, img.getWidth(), name);
            assertEquals(16, img.getHeight(), name);
            assertTrue(distinctColors(img).size() > 1, "flat fallback for " + name);
        }
    }

    @Test
    void buildFromMockJarAppliesExactWallAndCounterTintRecipes() throws Exception {
        // Dark-oak source pixel (180,150,110), oak source pixel (220,190,140), opaque.
        BufferedImage darkOak = solidImage(16, 16, argb(255, 180, 150, 110));
        BufferedImage oak = solidImage(16, 16, argb(255, 220, 190, 140));

        Path jar = tempDir.resolve("mock-wall-counter.jar");
        try (OutputStream fos = Files.newOutputStream(jar);
                ZipOutputStream zip = new ZipOutputStream(fos)) {
            putPng(zip, "assets/minecraft/textures/block/dark_oak_planks.png", pngBytes(darkOak));
            putPng(zip, "assets/minecraft/textures/block/oak_planks.png", pngBytes(oak));
        }

        UiTexturePack pack = UiTexturePack.build(jar);
        assertTrue(pack.extractedFromJar());

        // Exact dark-oak-wall tint multiply: STALL_WALL_TINT #8A8075
        // -> R*0x8A/255, G*0x80/255, B*0x75/255, alpha=255.
        BufferedImage wall = decode(pack.get("dark-oak-wall.png").orElseThrow());
        int wallR = (180 * 0x8A) / 255;
        int wallG = (150 * 0x80) / 255;
        int wallB = (110 * 0x75) / 255;
        assertEquals(argb(255, wallR, wallG, wallB), wall.getRGB(0, 0));
        assertEquals(argb(255, wallR, wallG, wallB), wall.getRGB(15, 15));

        // Exact oak-counter tint multiply: STALL_COUNTER_TINT #C7B8A8
        // -> R*0xC7/255, G*0xB8/255, B*0xA8/255, alpha=255.
        BufferedImage counter = decode(pack.get("oak-counter.png").orElseThrow());
        int counterR = (220 * 0xC7) / 255;
        int counterG = (190 * 0xB8) / 255;
        int counterB = (140 * 0xA8) / 255;
        assertEquals(argb(255, counterR, counterG, counterB), counter.getRGB(0, 0));
        assertEquals(argb(255, counterR, counterG, counterB), counter.getRGB(15, 15));
    }

    @Test
    void buildWithNonExistentAndCorruptJarReturnsFallback() throws Exception {
        Path nonExistentPath = tempDir.resolve("does-not-exist.jar");
        Path corruptNonZipFile = tempDir.resolve("corrupt-non-zip.jar");
        Files.writeString(corruptNonZipFile, "this is not a zip archive");

        UiTexturePack fallback = UiTexturePack.fallback();
        for (Path jarPath : new Path[] {nonExistentPath, corruptNonZipFile}) {
            UiTexturePack pack = UiTexturePack.build(jarPath);
            assertFalse(pack.extractedFromJar(), jarPath.toString());
            assertEquals(UiTexturePack.ALLOWED_NAMES, pack.names());
            for (String name : UiTexturePack.ALLOWED_NAMES) {
                byte[] bytes = pack.get(name).orElseThrow(() -> new AssertionError("missing " + name));
                assertPngMagic(bytes);
                assertArrayEquals(fallback.get(name).orElseThrow(), bytes, name);
            }
        }
    }

    @Test
    void buildWithOversizedEntryFallsBackSafelyPerTexture() throws Exception {
        assertEquals(128 * 1024, UiTexturePack.MAX_ENTRY_BYTES);
        // Valid stone PNG padded past the 128 KiB raw-entry cap.
        BufferedImage stone = solidImage(16, 16, argb(255, 100, 150, 200));
        BufferedImage spruce = solidImage(16, 16, argb(255, 200, 160, 120));
        byte[] oversizedStonePng = Arrays.copyOf(pngBytes(stone), 128 * 1024 + 1);
        assertTrue(oversizedStonePng.length > 128 * 1024);

        Path jar = tempDir.resolve("mock-oversized.jar");
        try (OutputStream fos = Files.newOutputStream(jar);
                ZipOutputStream zip = new ZipOutputStream(fos)) {
            putPng(zip, "assets/minecraft/textures/block/stone.png", oversizedStonePng);
            putPng(zip, "assets/minecraft/textures/block/spruce_planks.png", pngBytes(spruce));
        }

        UiTexturePack pack = UiTexturePack.build(jar);
        UiTexturePack fallback = UiTexturePack.fallback();
        // The small spruce entry still extracts; rejection is per-texture, not a whole-pack failure.
        assertTrue(pack.extractedFromJar());

        // Oversized stone entry is rejected: stone-derived textures use the procedural fallback.
        for (String name : new String[] {"stone-panel.png", "stone-tab-inactive.png", "stone-well.png"}) {
            byte[] bytes = pack.get(name).orElseThrow(() -> new AssertionError("missing " + name));
            assertPngMagic(bytes);
            assertArrayEquals(fallback.get(name).orElseThrow(), bytes, name);
            BufferedImage img = decode(bytes);
            assertEquals(16, img.getWidth(), name);
            assertEquals(16, img.getHeight(), name);
            assertTrue(distinctColors(img).size() > 1, "flat fallback for " + name);
        }

        // The small spruce entry is still applied with its exact #A4968A tint multiply.
        BufferedImage header = decode(pack.get("spruce-header.png").orElseThrow());
        int tintR = (200 * 164) / 255;
        int tintG = (160 * 150) / 255;
        int tintB = (120 * 138) / 255;
        assertEquals(argb(255, tintR, tintG, tintB), header.getRGB(0, 0));

        for (String name : UiTexturePack.ALLOWED_NAMES) {
            assertPngMagic(pack.get(name).orElseThrow(() -> new AssertionError("missing " + name)));
        }
    }

    @Test
    void unknownAndTraversalKeysReturnEmpty() {
        UiTexturePack pack = UiTexturePack.fallback();
        assertTrue(pack.get(null).isEmpty());
        assertTrue(pack.get("").isEmpty());
        assertTrue(pack.get("  ").isEmpty());
        assertTrue(pack.get("nope.png").isEmpty());
        assertTrue(pack.get("stone-panel").isEmpty());
        assertTrue(pack.get("STONE-PANEL.PNG").isEmpty());
        assertTrue(pack.get("../stone-panel.png").isEmpty());
        assertTrue(pack.get("..\\stone-panel.png").isEmpty());
        assertTrue(pack.get("ui/stone-panel.png").isEmpty());
        assertTrue(pack.get("%2e%2e/stone-panel.png").isEmpty());
        assertTrue(pack.get("stone-panel.png\0").isEmpty());
    }

    @Test
    void readBoundedEnforcesExactCapWithoutConsumingUnboundedStream() throws Exception {
        byte[] exactBytes = new byte[UiTexturePack.MAX_ENTRY_BYTES];
        for (int i = 0; i < exactBytes.length; i++) {
            exactBytes[i] = (byte) (i * 31 + 7);
        }
        byte[] exactResult = UiTexturePack.readBounded(new ByteArrayInputStream(exactBytes));
        assertArrayEquals(exactBytes, exactResult);

        CountingInputStream unbounded = new CountingInputStream(10 * 1024 * 1024);
        byte[] oversizedResult = UiTexturePack.readBounded(unbounded);
        assertNull(oversizedResult);
        assertTrue(unbounded.totalRead() <= UiTexturePack.MAX_ENTRY_BYTES + 1,
                "readBounded consumed " + unbounded.totalRead() + " bytes, cap="
                        + (UiTexturePack.MAX_ENTRY_BYTES + 1));
    }

    private static void putPng(ZipOutputStream zip, String entryName, byte[] bytes) throws Exception {
        zip.putNextEntry(new ZipEntry(entryName));
        zip.write(bytes);
        zip.closeEntry();
    }

    private static byte[] pngBytes(BufferedImage img) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(img, "png", baos));
        return baos.toByteArray();
    }

    private static BufferedImage decode(byte[] bytes) throws Exception {
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
        assertNotNull(img);
        return img;
    }

    private static BufferedImage solidImage(int w, int h, int argb) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                img.setRGB(x, y, argb);
            }
        }
        return img;
    }

    private static Set<Integer> distinctColors(BufferedImage img) {
        Set<Integer> colors = new HashSet<>();
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                colors.add(img.getRGB(x, y));
            }
        }
        return colors;
    }

    private static void assertPngMagic(byte[] bytes) {
        assertTrue(bytes.length > 8, "png too short: " + bytes.length);
        assertArrayEquals(PNG_MAGIC, Arrays.copyOf(bytes, 8));
    }

    private static int argb(int a, int r, int g, int b) {
        return ((a & 0xFF) << 24) | ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }

    /** InputStream that emits a fixed number of bytes and counts how many were actually read. */
    private static final class CountingInputStream extends InputStream {
        private final long capacity;
        private long totalRead;

        CountingInputStream(long capacity) {
            this.capacity = capacity;
        }

        long totalRead() {
            return totalRead;
        }

        @Override
        public int read() {
            if (totalRead >= capacity) {
                return -1;
            }
            totalRead++;
            return 0x41;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (off < 0 || len < 0 || len > b.length - off) {
                throw new IndexOutOfBoundsException();
            }
            if (len == 0) {
                return 0;
            }
            if (totalRead >= capacity) {
                return -1;
            }
            int n = (int) Math.min(len, capacity - totalRead);
            Arrays.fill(b, off, off + n, (byte) 0x41);
            totalRead += n;
            return n;
        }
    }
}
