package dev.fugu.map.gateway.proxy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;

/**
 * Fixed allowlist of Minecraft UI textures served at {@code /map/assets/ui/*}.
 * Sources are extracted from an optional local Minecraft 26.2 client JAR and
 * recomposited with the exact {@code McGuiChrome} / {@code McUiPalette} recipes;
 * any missing or corrupt entry falls back per-texture to deterministic
 * procedural pixel art (never a flat fill).
 */
public final class UiTexturePack {
    public static final Set<String> ALLOWED_NAMES = Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
            "stone-panel.png",
            "stone-tab-inactive.png",
            "stone-well.png",
            "spruce-header.png",
            "dark-oak-wall.png",
            "oak-counter.png",
            "slot.png",
            "emerald.png",
            "compass.png",
            "lantern.png")));

    /** Raw JAR entry size cap (128 KiB); oversized entries fall back per-texture. */
    static final int MAX_ENTRY_BYTES = 128 * 1024;

    private static final String STONE_PATH = "assets/minecraft/textures/block/stone.png";
    private static final String SPRUCE_PATH = "assets/minecraft/textures/block/spruce_planks.png";
    private static final String DARK_OAK_PATH = "assets/minecraft/textures/block/dark_oak_planks.png";
    private static final String OAK_PATH = "assets/minecraft/textures/block/oak_planks.png";
    private static final String SLOT_PATH = "assets/minecraft/textures/gui/sprites/container/slot.png";
    private static final String EMERALD_PATH = "assets/minecraft/textures/item/emerald.png";
    private static final String COMPASS_PATH = "assets/minecraft/textures/item/compass_16.png";
    private static final String LANTERN_PATH = "assets/minecraft/textures/item/lantern.png";

    private static final int PANEL_BASE_RGB = 0xC6C6C6;
    private static final int TAB_INACTIVE_BASE_RGB = 0xA6A6A6;
    private static final int WELL_BASE_RGB = 0x8B8B8B;
    private static final int STONE_GRAIN_ALPHA = 0x1C;
    private static final int WELL_GRAIN_ALPHA = 0x14;

    private static final int WOOD_HEADER_TINT_RGB = 0xA4968A;
    private static final int STALL_WALL_TINT_RGB = 0x8A8075;
    private static final int STALL_COUNTER_TINT_RGB = 0xC7B8A8;

    private final Map<String, byte[]> pngs;
    private final boolean extractedFromJar;

    private UiTexturePack(Map<String, byte[]> pngs, boolean extractedFromJar) {
        Map<String, byte[]> copy = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> e : pngs.entrySet()) {
            if (e.getKey() != null && e.getValue() != null) {
                copy.put(e.getKey(), e.getValue().clone());
            }
        }
        this.pngs = Collections.unmodifiableMap(copy);
        this.extractedFromJar = extractedFromJar;
    }

    public static UiTexturePack fallback() {
        return assemble(null, null, null, null, null, null, null, null, false);
    }

    public static UiTexturePack build(Path optionalMinecraftJar) {
        BufferedImage stone = null;
        BufferedImage spruce = null;
        BufferedImage darkOak = null;
        BufferedImage oak = null;
        BufferedImage slot = null;
        BufferedImage emerald = null;
        BufferedImage compass = null;
        BufferedImage lantern = null;
        boolean extracted = false;
        if (optionalMinecraftJar != null && Files.isRegularFile(optionalMinecraftJar)) {
            try (ZipFile zip = new ZipFile(optionalMinecraftJar.toFile())) {
                stone = loadNormalized(zip, STONE_PATH, 16, false);
                if (stone != null) {
                    extracted = true;
                }
                spruce = loadNormalized(zip, SPRUCE_PATH, 16, false);
                if (spruce != null) {
                    extracted = true;
                }
                darkOak = loadNormalized(zip, DARK_OAK_PATH, 16, false);
                if (darkOak != null) {
                    extracted = true;
                }
                oak = loadNormalized(zip, OAK_PATH, 16, false);
                if (oak != null) {
                    extracted = true;
                }
                slot = loadNormalized(zip, SLOT_PATH, 18, true);
                if (slot != null) {
                    extracted = true;
                }
                emerald = loadNormalized(zip, EMERALD_PATH, 16, false);
                if (emerald != null) {
                    extracted = true;
                }
                compass = loadNormalized(zip, COMPASS_PATH, 16, false);
                if (compass != null) {
                    extracted = true;
                }
                lantern = loadNormalized(zip, LANTERN_PATH, 16, false);
                if (lantern != null) {
                    extracted = true;
                }
            } catch (IOException | RuntimeException ignored) {
                // Unreadable JAR: keep whatever was loaded (usually none) and fall back per-texture.
            }
        }
        return assemble(stone, spruce, darkOak, oak, slot, emerald, compass, lantern, extracted);
    }

    public static UiTexturePack buildWithAutoDetect(Path configuredJar) {
        if (configuredJar != null) {
            return build(configuredJar);
        }
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isBlank()) {
            Path candidate = Path.of(appData, ".minecraft", "versions", "26.2", "26.2.jar");
            if (Files.isRegularFile(candidate)) {
                return build(candidate);
            }
        }
        String home = System.getProperty("user.home");
        if (home != null && !home.isBlank()) {
            Path candidate = Path.of(home, ".minecraft", "versions", "26.2", "26.2.jar");
            if (Files.isRegularFile(candidate)) {
                return build(candidate);
            }
        }
        return fallback();
    }

    public Optional<byte[]> get(String name) {
        if (name == null || name.isBlank() || !ALLOWED_NAMES.contains(name)) {
            return Optional.empty();
        }
        byte[] bytes = pngs.get(name);
        return bytes == null ? Optional.empty() : Optional.of(bytes.clone());
    }

    public boolean extractedFromJar() {
        return extractedFromJar;
    }

    public Set<String> names() {
        return ALLOWED_NAMES;
    }

    private static UiTexturePack assemble(
            BufferedImage stone,
            BufferedImage spruce,
            BufferedImage darkOak,
            BufferedImage oak,
            BufferedImage slot,
            BufferedImage emerald,
            BufferedImage compass,
            BufferedImage lantern,
            boolean extracted) {
        Map<String, byte[]> out = new LinkedHashMap<>();

        BufferedImage stoneSrc = stone != null ? stone : proceduralStoneGrain();
        BufferedImage stoneFallbackSrc = proceduralStoneGrain();
        out.put("stone-panel.png", encodeOrFallback(
                compositeStone(stoneSrc, PANEL_BASE_RGB, STONE_GRAIN_ALPHA),
                compositeStone(stoneFallbackSrc, PANEL_BASE_RGB, STONE_GRAIN_ALPHA)));
        out.put("stone-tab-inactive.png", encodeOrFallback(
                compositeStone(stoneSrc, TAB_INACTIVE_BASE_RGB, STONE_GRAIN_ALPHA),
                compositeStone(stoneFallbackSrc, TAB_INACTIVE_BASE_RGB, STONE_GRAIN_ALPHA)));
        out.put("stone-well.png", encodeOrFallback(
                compositeStone(stoneSrc, WELL_BASE_RGB, WELL_GRAIN_ALPHA),
                compositeStone(stoneFallbackSrc, WELL_BASE_RGB, WELL_GRAIN_ALPHA)));

        BufferedImage spruceSrc = spruce != null ? spruce : proceduralPlanks(0x6F, 0x54, 0x39, 0x535052);
        out.put("spruce-header.png", encodeOrFallback(
                multiplyTint(spruceSrc, WOOD_HEADER_TINT_RGB),
                multiplyTint(proceduralPlanks(0x6F, 0x54, 0x39, 0x535052), WOOD_HEADER_TINT_RGB)));

        BufferedImage darkOakSrc = darkOak != null ? darkOak : proceduralPlanks(0x4E, 0x39, 0x24, 0x444F41);
        out.put("dark-oak-wall.png", encodeOrFallback(
                multiplyTint(darkOakSrc, STALL_WALL_TINT_RGB),
                multiplyTint(proceduralPlanks(0x4E, 0x39, 0x24, 0x444F41), STALL_WALL_TINT_RGB)));

        BufferedImage oakSrc = oak != null ? oak : proceduralPlanks(0xA9, 0x8A, 0x5A, 0x4F414B);
        out.put("oak-counter.png", encodeOrFallback(
                multiplyTint(oakSrc, STALL_COUNTER_TINT_RGB),
                multiplyTint(proceduralPlanks(0xA9, 0x8A, 0x5A, 0x4F414B), STALL_COUNTER_TINT_RGB)));

        out.put("slot.png", encodeOrFallback(
                slot != null ? slot : proceduralSlot(),
                proceduralSlot()));
        out.put("emerald.png", encodeOrFallback(
                emerald != null ? emerald : proceduralEmerald(),
                proceduralEmerald()));
        out.put("compass.png", encodeOrFallback(
                compass != null ? compass : proceduralCompass(),
                proceduralCompass()));
        out.put("lantern.png", encodeOrFallback(
                lantern != null ? lantern : proceduralLantern(),
                proceduralLantern()));

        return new UiTexturePack(out, extracted);
    }

    private static BufferedImage loadNormalized(
            ZipFile zip, String entryName, int targetSize, boolean cropTopSquareIfTaller) {
        try {
            ZipEntry entry = zip.getEntry(entryName);
            if (entry == null || entry.getSize() > MAX_ENTRY_BYTES) {
                return null;
            }
            try (InputStream is = zip.getInputStream(entry)) {
                if (is == null) {
                    return null;
                }
                byte[] bytes = readBounded(is);
                if (bytes == null) {
                    return null;
                }
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
                if (img == null || !isValidSource(img)) {
                    return null;
                }
                return normalize(img, targetSize, cropTopSquareIfTaller);
            }
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    /** Reads at most {@code MAX_ENTRY_BYTES + 1} bytes; null if the entry exceeds the cap. */
    static byte[] readBounded(InputStream in) throws IOException {
        byte[] buffer = new byte[MAX_ENTRY_BYTES + 1];
        int total = 0;
        while (total < buffer.length) {
            int read = in.read(buffer, total, buffer.length - total);
            if (read < 0) {
                break;
            }
            total += read;
        }
        if (total > MAX_ENTRY_BYTES) {
            return null;
        }
        return Arrays.copyOf(buffer, total);
    }

    private static boolean isValidSource(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        return w >= 1 && w <= 64 && h >= w && h <= 1024;
    }

    private static BufferedImage normalize(BufferedImage src, int targetSize, boolean cropTopSquareIfTaller) {
        int srcW = src.getWidth();
        int srcH = src.getHeight();
        int cropH = srcH;
        if (srcH > srcW && (cropTopSquareIfTaller || srcH % srcW == 0)) {
            cropH = srcW;
        }
        BufferedImage out = new BufferedImage(targetSize, targetSize, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < targetSize; y++) {
            int sy = y * cropH / targetSize;
            for (int x = 0; x < targetSize; x++) {
                int sx = x * srcW / targetSize;
                out.setRGB(x, y, src.getRGB(sx, sy));
            }
        }
        return out;
    }

    /** Base color with stone grain alpha-composited on top at tintAlpha / 255.0. */
    private static BufferedImage compositeStone(BufferedImage stone, int baseRgb, int tintAlpha) {
        int baseR = (baseRgb >> 16) & 0xFF;
        int baseG = (baseRgb >> 8) & 0xFF;
        int baseB = baseRgb & 0xFF;
        double tintA = tintAlpha / 255.0;
        BufferedImage out = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int argb = stone.getRGB(x, y);
                int stoneA = (argb >>> 24) & 0xFF;
                double a = tintA * (stoneA / 255.0);
                int r = clamp((int) Math.round(((argb >> 16) & 0xFF) * a + baseR * (1.0 - a)));
                int g = clamp((int) Math.round(((argb >> 8) & 0xFF) * a + baseG * (1.0 - a)));
                int b = clamp((int) Math.round((argb & 0xFF) * a + baseB * (1.0 - a)));
                out.setRGB(x, y, 0xFF000000 | (r << 16) | (g << 8) | b);
            }
        }
        return out;
    }

    /** RGB multiplied by tint (channel * tint / 255), alpha forced opaque. */
    private static BufferedImage multiplyTint(BufferedImage src, int tintRgb) {
        int tintR = (tintRgb >> 16) & 0xFF;
        int tintG = (tintRgb >> 8) & 0xFF;
        int tintB = tintRgb & 0xFF;
        BufferedImage out = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int argb = src.getRGB(x, y);
                int r = (((argb >> 16) & 0xFF) * tintR) / 255;
                int g = (((argb >> 8) & 0xFF) * tintG) / 255;
                int b = ((argb & 0xFF) * tintB) / 255;
                out.setRGB(x, y, 0xFF000000 | (r << 16) | (g << 8) | b);
            }
        }
        return out;
    }

    private static BufferedImage proceduralStoneGrain() {
        BufferedImage out = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int v = 108 + Math.floorMod(deterministicHash(x, y, 0x53544F4E), 39);
                if ((y & 3) == 0) {
                    v -= 6;
                }
                if (((x >> 2) + y) % 7 == 0) {
                    v += 4;
                }
                v = clamp(v, 108, 146);
                out.setRGB(x, y, 0xFF000000 | (v << 16) | (v << 8) | v);
            }
        }
        return out;
    }

    private static BufferedImage proceduralPlanks(int baseR, int baseG, int baseB, int seed) {
        BufferedImage out = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            int row = y >> 2;
            int jointX = Math.floorMod(row * 5 + 3, 16);
            int jointX2 = Math.floorMod(jointX + 8, 16);
            for (int x = 0; x < 16; x++) {
                int h = deterministicHash(x, y, seed ^ (row * 0x27D4EB2F));
                int variation = Math.floorMod(h, 17) - 8;
                if ((x + row * 3) % 5 == 0) {
                    variation += 3;
                }
                int r = baseR + variation;
                int g = baseG + variation;
                int b = baseB + variation;
                boolean seam = (y & 3) == 0;
                boolean joint = x == jointX || x == jointX2;
                if (seam || joint) {
                    r = r * 55 / 100;
                    g = g * 55 / 100;
                    b = b * 55 / 100;
                } else if ((y & 3) == 2 && Math.floorMod(h, 7) == 0) {
                    r = r * 85 / 100;
                    g = g * 85 / 100;
                    b = b * 85 / 100;
                }
                out.setRGB(x, y, 0xFF000000 | (clamp(r) << 16) | (clamp(g) << 8) | clamp(b));
            }
        }
        return out;
    }

    private static BufferedImage proceduralSlot() {
        BufferedImage out = new BufferedImage(18, 18, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 18; y++) {
            for (int x = 0; x < 18; x++) {
                int rgb;
                if ((x == 17 && y == 0) || (x == 0 && y == 17)) {
                    rgb = 0x8B8B8B;
                } else if (y == 0 || x == 0) {
                    rgb = 0x373737;
                } else if (y == 17 || x == 17) {
                    rgb = 0xFFFFFF;
                } else {
                    rgb = 0x8B8B8B;
                }
                out.setRGB(x, y, 0xFF000000 | rgb);
            }
        }
        return out;
    }

    private static BufferedImage proceduralEmerald() {
        String[] rows = {
            "................",
            ".....DDDDDD.....",
            "....DMMMMMMD....",
            "...DMMMMMMMMD...",
            "...DMLLLLLLMD...",
            "..DMMMMMMMMMMD..",
            "..DMLLMMMMMMMD..",
            "..DMMMMMMMMMMD..",
            "...DMMMMMMMMD...",
            "...DMMMMMMMMD...",
            "....DMMMMMMD....",
            "....DMMMMMMD....",
            ".....DMMMMD.....",
            ".....DMMMMD.....",
            "......DMMD......",
            ".......DD.......",
        };
        Map<Character, Integer> palette = Map.of(
                'D', 0xFF0B4D26,
                'M', 0xFF19B85C,
                'L', 0xFF7EF0A1);
        return fromAscii(rows, palette);
    }

    private static BufferedImage proceduralLantern() {
        String[] rows = {
            "................",
            ".....BBBBBB.....",
            "....BFFFFFFB....",
            "....BYYYYYYB....",
            "...BYLLLLLLYB...",
            "...BYLYYYYLYB...",
            "...BYYYYYYYYB...",
            "...BFYYYYYYFB...",
            "...BYYYYYYYYB...",
            "...BYLYYYYLYB...",
            "...BYYYYYYYYB...",
            "....BYYYYYYB....",
            "....BFFFFFFB....",
            ".....BBBBBB.....",
            "................",
            "................",
        };
        Map<Character, Integer> palette = Map.of(
                'B', 0xFF4A2E14,
                'F', 0xFF8A5A2B,
                'Y', 0xFFFFC84D,
                'L', 0xFFFFE9A3);
        return fromAscii(rows, palette);
    }

    private static BufferedImage proceduralCompass() {
        BufferedImage out = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                double dx = x - 7.5;
                double dy = y - 7.5;
                double dist = Math.sqrt(dx * dx + dy * dy);
                if (dist > 7.5) {
                    continue;
                }
                int argb;
                if (dist > 7.0) {
                    argb = 0xFF555555;
                } else if (dist > 6.5) {
                    argb = 0xFFC6C6C6;
                } else {
                    argb = 0xFFEDEDED;
                }
                out.setRGB(x, y, argb);
            }
        }
        // Cardinal ticks on the rim.
        int tick = 0xFF373737;
        out.setRGB(7, 1, tick);
        out.setRGB(8, 1, tick);
        out.setRGB(7, 14, tick);
        out.setRGB(8, 14, tick);
        out.setRGB(1, 7, tick);
        out.setRGB(1, 8, tick);
        out.setRGB(14, 7, tick);
        out.setRGB(14, 8, tick);
        // Needle: red north-east, grey south-west (x + y == 15).
        int red = 0xFFD93829;
        int grey = 0xFF8B8B8B;
        out.setRGB(11, 4, red);
        out.setRGB(10, 5, red);
        out.setRGB(9, 6, red);
        out.setRGB(8, 7, red);
        out.setRGB(7, 8, grey);
        out.setRGB(6, 9, grey);
        out.setRGB(5, 10, grey);
        out.setRGB(4, 11, grey);
        int hub = 0xFF373737;
        out.setRGB(7, 7, hub);
        out.setRGB(8, 8, hub);
        return out;
    }

    private static BufferedImage fromAscii(String[] rows, Map<Character, Integer> palette) {
        BufferedImage out = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < Math.min(16, rows.length); y++) {
            String row = rows[y] == null ? "" : rows[y];
            for (int x = 0; x < Math.min(16, row.length()); x++) {
                Integer argb = palette.get(row.charAt(x));
                if (argb != null) {
                    out.setRGB(x, y, argb);
                }
            }
        }
        return out;
    }

    private static byte[] encodeOrFallback(BufferedImage primary, BufferedImage fallbackImage) {
        try {
            return encodePng(primary);
        } catch (RuntimeException ignored) {
            return encodePng(fallbackImage);
        }
    }

    private static byte[] encodePng(BufferedImage img) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            if (!ImageIO.write(img, "png", baos)) {
                throw new IllegalStateException("no PNG writer available");
            }
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("failed to encode PNG", ex);
        }
    }

    private static int deterministicHash(int x, int y, int seed) {
        int h = seed ^ (x * 0x9E3779B1) ^ (y * 0x85EBCA77);
        h ^= h >>> 13;
        h *= 0xC2B2AE3D;
        h ^= h >>> 16;
        return h;
    }

    private static int clamp(int v) {
        return clamp(v, 0, 255);
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
