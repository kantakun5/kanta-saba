package dev.fugu.map.gateway.proxy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;

/**
 * Builds a WebGL2 {@code DataArrayTexture} pack (16x16 RGBA layers + manifest JSON)
 * from an optional Minecraft 26.2 client JAR, with deterministic {@code MapColor}
 * solid-tile fallback when the JAR is absent or unreadable.
 */
public final class VanillaTextureArrayPacker {
    public static final int TILE_SIZE = 16;
    public static final int BYTES_PER_LAYER = TILE_SIZE * TILE_SIZE * 4;
    public static final int STONE_FALLBACK_RGB = 0x7D7D7D;

    private static final String BLOCK_TEX_PREFIX = "assets/minecraft/textures/block/";
    private static final String PNG_SUFFIX = ".png";

    private static final Map<String, String> PRIMARY_ALIASES = buildPrimaryAliases();
    private static final Map<String, String> PLURAL_PRIMITIVE_PARENTS = buildPluralPrimitiveParents();
    private static final List<String> WOOD_FAMILIES = List.of(
            "oak", "spruce", "birch", "jungle", "acacia", "dark_oak",
            "mangrove", "cherry", "bamboo", "crimson", "warped", "pale_oak");
    private static final Map<String, Integer> FALLBACK_MAP_COLORS = buildFallbackMapColors();

    public record PackedTextureArray(
            int tileSize,
            int layerCount,
            byte[] rgbaBytes,
            Map<Integer, Integer> textureLayerIdToIndex,
            String manifestJson,
            boolean extractedFromJar) {

        public PackedTextureArray {
            if (tileSize <= 0) {
                throw new IllegalArgumentException("tileSize must be > 0: " + tileSize);
            }
            if (layerCount <= 0) {
                throw new IllegalArgumentException("layerCount must be > 0: " + layerCount);
            }
            Objects.requireNonNull(rgbaBytes, "rgbaBytes");
            rgbaBytes = rgbaBytes.clone();
            textureLayerIdToIndex = Collections.unmodifiableMap(
                    new LinkedHashMap<>(Objects.requireNonNull(textureLayerIdToIndex, "textureLayerIdToIndex")));
            Objects.requireNonNull(manifestJson, "manifestJson");
        }

        @Override
        public byte[] rgbaBytes() {
            return rgbaBytes.clone();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof PackedTextureArray other)) {
                return false;
            }
            return tileSize == other.tileSize
                    && layerCount == other.layerCount
                    && extractedFromJar == other.extractedFromJar
                    && Arrays.equals(rgbaBytes, other.rgbaBytes)
                    && textureLayerIdToIndex.equals(other.textureLayerIdToIndex)
                    && manifestJson.equals(other.manifestJson);
        }

        @Override
        public int hashCode() {
            int h = Objects.hash(tileSize, layerCount, textureLayerIdToIndex, manifestJson, extractedFromJar);
            return 31 * h + Arrays.hashCode(rgbaBytes);
        }
    }

    public VanillaTextureArrayPacker() {
    }

    public static int textureLayerIdForBlock(String blockName) {
        Objects.requireNonNull(blockName, "blockName");
        String key = blockName.indexOf(':') >= 0 ? blockName : "minecraft:" + blockName;
        return key.hashCode() & 0x7FFFFFFF;
    }

    public PackedTextureArray build(Path optionalMinecraftJar) {
        if (optionalMinecraftJar != null && Files.isRegularFile(optionalMinecraftJar)) {
            PackedTextureArray fromJar = tryBuildFromJar(optionalMinecraftJar);
            if (fromJar != null) {
                return fromJar;
            }
        }
        return buildFallbackArray();
    }

    private static PackedTextureArray tryBuildFromJar(Path jarPath) {
        TreeMap<String, byte[]> extracted = new TreeMap<>();
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if (!name.startsWith(BLOCK_TEX_PREFIX) || !name.endsWith(PNG_SUFFIX)) {
                    continue;
                }
                String rel = name.substring(BLOCK_TEX_PREFIX.length(), name.length() - PNG_SUFFIX.length());
                if (rel.isEmpty() || rel.indexOf('/') >= 0) {
                    continue;
                }
                try (InputStream is = zip.getInputStream(entry)) {
                    BufferedImage img = ImageIO.read(is);
                    if (img == null || img.getWidth() != TILE_SIZE || img.getHeight() < TILE_SIZE
                            || img.getHeight() % TILE_SIZE != 0) {
                        continue;
                    }
                    extracted.put(rel, extractTopFrameRgba(img));
                } catch (IOException | RuntimeException ignored) {
                    // Skip unreadable PNG entry.
                }
            }
        } catch (IOException | RuntimeException ex) {
            return null;
        }
        if (extracted.isEmpty()) {
            return null;
        }

        Map<String, Integer> texNameToIndex = new LinkedHashMap<>();
        ByteArrayOutputStream rgbaOut = new ByteArrayOutputStream((extracted.size() + 1) * BYTES_PER_LAYER);

        // Layer 0 is always neutral stone.
        byte[] stonePixels = extracted.remove("stone");
        if (stonePixels == null) {
            stonePixels = solidTileRgba(STONE_FALLBACK_RGB, 255);
        }
        rgbaOut.writeBytes(stonePixels);
        texNameToIndex.put("stone", 0);

        int nextIndex = 1;
        for (Map.Entry<String, byte[]> entry : extracted.entrySet()) {
            rgbaOut.writeBytes(entry.getValue());
            texNameToIndex.put(entry.getKey(), nextIndex++);
        }

        Map<Integer, Integer> idToIndex = new LinkedHashMap<>();
        idToIndex.put(0, 0);
        // 1. Exact block texture names.
        for (Map.Entry<String, Integer> e : texNameToIndex.entrySet()) {
            idToIndex.put(textureLayerIdForBlock(e.getKey()), e.getValue());
        }
        // 2. Explicit primary aliases (e.g. grass_block_top -> minecraft:grass_block).
        for (Map.Entry<String, String> alias : PRIMARY_ALIASES.entrySet()) {
            Integer idx = texNameToIndex.get(alias.getKey());
            if (idx != null) {
                idToIndex.putIfAbsent(textureLayerIdForBlock(alias.getValue()), idx);
            }
        }
        // 3. Common face-suffix fallbacks.
        for (Map.Entry<String, Integer> e : texNameToIndex.entrySet()) {
            String tex = e.getKey();
            for (String suffix : new String[] {"_top", "_side", "_still", "_front", "_0"}) {
                if (tex.endsWith(suffix) && tex.length() > suffix.length()) {
                    String base = tex.substring(0, tex.length() - suffix.length());
                    idToIndex.putIfAbsent(textureLayerIdForBlock(base), e.getValue());
                }
            }
        }
        // 4. Non-cube primitive aliases (stairs, slabs, fences, walls, panes, buttons, plates).
        addPrimitiveBlockAliases(texNameToIndex, idToIndex);

        byte[] rgbaBytes = rgbaOut.toByteArray();
        int layerCount = nextIndex;
        String manifestJson = buildManifestJson(TILE_SIZE, layerCount, true, idToIndex);
        return new PackedTextureArray(TILE_SIZE, layerCount, rgbaBytes, idToIndex, manifestJson, true);
    }

    private static PackedTextureArray buildFallbackArray() {
        ByteArrayOutputStream rgbaOut = new ByteArrayOutputStream(FALLBACK_MAP_COLORS.size() * BYTES_PER_LAYER);
        Map<String, Integer> blockNameToIndex = new LinkedHashMap<>();
        Map<Integer, Integer> idToIndex = new LinkedHashMap<>();
        idToIndex.put(0, 0);
        int index = 0;
        for (Map.Entry<String, Integer> entry : FALLBACK_MAP_COLORS.entrySet()) {
            int rgb = entry.getValue();
            int alpha = "water".equals(entry.getKey()) || "ice".equals(entry.getKey())
                    || "glass".equals(entry.getKey()) ? 192 : 255;
            rgbaOut.writeBytes(solidTileRgba(rgb, alpha));
            blockNameToIndex.put(entry.getKey(), index);
            idToIndex.put(textureLayerIdForBlock(entry.getKey()), index);
            index++;
        }
        addPrimitiveBlockAliases(blockNameToIndex, idToIndex);
        byte[] rgbaBytes = rgbaOut.toByteArray();
        String manifestJson = buildManifestJson(TILE_SIZE, index, false, idToIndex);
        return new PackedTextureArray(TILE_SIZE, index, rgbaBytes, idToIndex, manifestJson, false);
    }

    private static void addPrimitiveBlockAliases(
            Map<String, Integer> texNameToIndex, Map<Integer, Integer> idToIndex) {
        for (String wood : WOOD_FAMILIES) {
            Integer planksIdx = texNameToIndex.get(wood + "_planks");
            if (planksIdx != null) {
                for (String suffix : new String[] {
                        "_stairs", "_slab", "_fence", "_fence_gate", "_button",
                        "_pressure_plate", "_sign", "_wall_sign", "_hanging_sign", "_wall_hanging_sign"}) {
                    idToIndex.putIfAbsent(textureLayerIdForBlock(wood + suffix), planksIdx);
                }
            }
        }
        Integer bambooMosaicIdx = texNameToIndex.get("bamboo_mosaic");
        if (bambooMosaicIdx != null) {
            idToIndex.putIfAbsent(textureLayerIdForBlock("bamboo_mosaic_stairs"), bambooMosaicIdx);
            idToIndex.putIfAbsent(textureLayerIdForBlock("bamboo_mosaic_slab"), bambooMosaicIdx);
        }
        for (Map.Entry<String, String> plural : PLURAL_PRIMITIVE_PARENTS.entrySet()) {
            Integer parentIdx = texNameToIndex.get(plural.getValue());
            if (parentIdx != null) {
                String stem = plural.getKey();
                idToIndex.putIfAbsent(textureLayerIdForBlock(stem + "_stairs"), parentIdx);
                idToIndex.putIfAbsent(textureLayerIdForBlock(stem + "_slab"), parentIdx);
                idToIndex.putIfAbsent(textureLayerIdForBlock(stem + "_wall"), parentIdx);
                if ("nether_brick".equals(stem)) {
                    idToIndex.putIfAbsent(textureLayerIdForBlock("nether_brick_fence"), parentIdx);
                }
            }
        }
        for (Map.Entry<String, Integer> e : texNameToIndex.entrySet()) {
            String tex = e.getKey();
            Integer idx = e.getValue();
            idToIndex.putIfAbsent(textureLayerIdForBlock(tex + "_stairs"), idx);
            idToIndex.putIfAbsent(textureLayerIdForBlock(tex + "_slab"), idx);
            idToIndex.putIfAbsent(textureLayerIdForBlock(tex + "_wall"), idx);
            if ("glass".equals(tex) || tex.endsWith("_stained_glass")) {
                idToIndex.putIfAbsent(textureLayerIdForBlock(tex + "_pane"), idx);
            }
        }
        Integer quartzIdx = firstPresent(texNameToIndex, "quartz_block", "quartz_block_side", "quartz_block_top");
        if (quartzIdx != null) {
            idToIndex.putIfAbsent(textureLayerIdForBlock("quartz_stairs"), quartzIdx);
            idToIndex.putIfAbsent(textureLayerIdForBlock("quartz_slab"), quartzIdx);
            idToIndex.putIfAbsent(textureLayerIdForBlock("smooth_quartz_stairs"), quartzIdx);
            idToIndex.putIfAbsent(textureLayerIdForBlock("smooth_quartz_slab"), quartzIdx);
        }
        Integer sandstoneIdx = firstPresent(texNameToIndex, "sandstone", "sandstone_top");
        if (sandstoneIdx != null) {
            idToIndex.putIfAbsent(textureLayerIdForBlock("sandstone_stairs"), sandstoneIdx);
            idToIndex.putIfAbsent(textureLayerIdForBlock("sandstone_slab"), sandstoneIdx);
            idToIndex.putIfAbsent(textureLayerIdForBlock("sandstone_wall"), sandstoneIdx);
            idToIndex.putIfAbsent(textureLayerIdForBlock("smooth_sandstone_stairs"), sandstoneIdx);
            idToIndex.putIfAbsent(textureLayerIdForBlock("smooth_sandstone_slab"), sandstoneIdx);
        }
        Integer redSandstoneIdx = firstPresent(texNameToIndex, "red_sandstone", "red_sandstone_top");
        if (redSandstoneIdx != null) {
            idToIndex.putIfAbsent(textureLayerIdForBlock("red_sandstone_stairs"), redSandstoneIdx);
            idToIndex.putIfAbsent(textureLayerIdForBlock("red_sandstone_slab"), redSandstoneIdx);
            idToIndex.putIfAbsent(textureLayerIdForBlock("red_sandstone_wall"), redSandstoneIdx);
            idToIndex.putIfAbsent(textureLayerIdForBlock("smooth_red_sandstone_stairs"), redSandstoneIdx);
            idToIndex.putIfAbsent(textureLayerIdForBlock("smooth_red_sandstone_slab"), redSandstoneIdx);
        }
        Integer stoneIdx = texNameToIndex.get("stone");
        if (stoneIdx != null) {
            idToIndex.putIfAbsent(textureLayerIdForBlock("stone_button"), stoneIdx);
            idToIndex.putIfAbsent(textureLayerIdForBlock("stone_pressure_plate"), stoneIdx);
            idToIndex.putIfAbsent(textureLayerIdForBlock("smooth_stone_slab"), stoneIdx);
        }
        Integer ironIdx = texNameToIndex.get("iron_block");
        if (ironIdx != null) {
            idToIndex.putIfAbsent(textureLayerIdForBlock("iron_bars"), ironIdx);
        }
    }

    private static Integer firstPresent(Map<String, Integer> map, String... keys) {
        for (String key : keys) {
            Integer idx = map.get(key);
            if (idx != null) {
                return idx;
            }
        }
        return null;
    }

    private static byte[] extractTopFrameRgba(BufferedImage img) {
        byte[] out = new byte[BYTES_PER_LAYER];
        int p = 0;
        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int argb = img.getRGB(x, y);
                out[p++] = (byte) ((argb >> 16) & 0xFF);
                out[p++] = (byte) ((argb >> 8) & 0xFF);
                out[p++] = (byte) (argb & 0xFF);
                out[p++] = (byte) ((argb >> 24) & 0xFF);
            }
        }
        return out;
    }

    private static byte[] solidTileRgba(int rgb, int alpha) {
        byte r = (byte) ((rgb >> 16) & 0xFF);
        byte g = (byte) ((rgb >> 8) & 0xFF);
        byte b = (byte) (rgb & 0xFF);
        byte a = (byte) (alpha & 0xFF);
        byte[] out = new byte[BYTES_PER_LAYER];
        for (int i = 0; i < BYTES_PER_LAYER; i += 4) {
            out[i] = r;
            out[i + 1] = g;
            out[i + 2] = b;
            out[i + 3] = a;
        }
        return out;
    }

    private static String buildManifestJson(
            int tileSize, int layerCount, boolean extractedFromJar, Map<Integer, Integer> idToIndex) {
        StringBuilder sb = new StringBuilder(256 + idToIndex.size() * 18);
        sb.append("{\"tileSize\":").append(tileSize)
                .append(",\"layerCount\":").append(layerCount)
                .append(",\"extractedFromJar\":").append(extractedFromJar)
                .append(",\"defaultLayer\":0")
                .append(",\"layers\":{");
        boolean first = true;
        for (Map.Entry<Integer, Integer> e : idToIndex.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(e.getKey()).append("\":").append(e.getValue());
        }
        sb.append("}}");
        return sb.toString();
    }

    private static Map<String, String> buildPrimaryAliases() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("grass_block_top", "grass_block");
        m.put("grass_block_side", "grass_block");
        m.put("water_still", "water");
        m.put("lava_still", "lava");
        m.put("snow", "snow_block");
        m.put("sandstone_top", "sandstone");
        m.put("red_sandstone_top", "red_sandstone");
        m.put("podzol_top", "podzol");
        m.put("mycelium_top", "mycelium");
        m.put("crafting_table_top", "crafting_table");
        m.put("furnace_front", "furnace");
        m.put("blast_furnace_front", "blast_furnace");
        m.put("smoker_front", "smoker");
        m.put("tnt_side", "tnt");
        m.put("quartz_block_side", "quartz_block");
        m.put("hay_block_side", "hay_block");
        m.put("dried_kelp_top", "dried_kelp_block");
        m.put("melon_side", "melon");
        m.put("pumpkin_side", "pumpkin");
        m.put("cactus_side", "cactus");
        m.put("ancient_debris_side", "ancient_debris");
        m.put("basalt_side", "basalt");
        m.put("polished_basalt_side", "polished_basalt");
        m.put("bone_block_side", "bone_block");
        m.put("jukebox_top", "jukebox");
        m.put("respawn_anchor_top", "respawn_anchor");
        m.put("sculk_catalyst_top", "sculk_catalyst");
        m.put("observer_front", "observer");
        m.put("piston_top", "piston");
        m.put("sticky_piston_top", "sticky_piston");
        m.put("dispenser_front", "dispenser");
        m.put("dropper_front", "dropper");
        m.put("magma", "magma_block");
        m.put("fire_0", "fire");
        m.put("soul_fire_0", "soul_fire");
        m.put("azalea_top", "azalea");
        m.put("flowering_azalea_top", "flowering_azalea");
        m.put("deepslate_top", "deepslate");
        m.put("crimson_nylium_top", "crimson_nylium");
        m.put("warped_nylium_top", "warped_nylium");
        m.put("farmland_moist", "farmland");
        m.put("dirt_path_top", "dirt_path");
        return Collections.unmodifiableMap(m);
    }

    private static Map<String, String> buildPluralPrimitiveParents() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("stone_brick", "stone_bricks");
        m.put("mossy_stone_brick", "mossy_stone_bricks");
        m.put("brick", "bricks");
        m.put("nether_brick", "nether_bricks");
        m.put("red_nether_brick", "red_nether_bricks");
        m.put("deepslate_brick", "deepslate_bricks");
        m.put("deepslate_tile", "deepslate_tiles");
        m.put("polished_blackstone_brick", "polished_blackstone_bricks");
        m.put("end_stone_brick", "end_stone_bricks");
        m.put("prismarine_brick", "prismarine_bricks");
        m.put("mud_brick", "mud_bricks");
        m.put("tuff_brick", "tuff_bricks");
        m.put("resin_brick", "resin_bricks");
        return Collections.unmodifiableMap(m);
    }

    private static Map<String, Integer> buildFallbackMapColors() {
        Map<String, Integer> m = new LinkedHashMap<>();
        // Layer 0: neutral stone.
        m.put("stone", STONE_FALLBACK_RGB);
        m.put("grass_block", 0xFFFFFF);
        m.put("dirt", 0x8A5F3C);
        m.put("coarse_dirt", 0x7B5434);
        m.put("cobblestone", 0x6F6F6F);
        m.put("stone_bricks", 0x7A7A7A);
        m.put("bricks", 0x9B5A49);
        m.put("oak_planks", 0x8F7748);
        m.put("spruce_planks", 0x6C4E31);
        m.put("birch_planks", 0xC4B480);
        m.put("jungle_planks", 0x9E714F);
        m.put("acacia_planks", 0xA85A32);
        m.put("dark_oak_planks", 0x482F1B);
        m.put("cherry_planks", 0xDEB4B0);
        m.put("oak_log", 0x6D5434);
        m.put("spruce_log", 0x4A3520);
        m.put("birch_log", 0xD8D4C9);
        m.put("oak_leaves", 0xFFFFFF);
        m.put("spruce_leaves", 0xFFFFFF);
        m.put("birch_leaves", 0xFFFFFF);
        m.put("sand", 0xDBCDB2);
        m.put("red_sand", 0xBE6A3A);
        m.put("sandstone", 0xD8CA9E);
        m.put("gravel", 0x7A7777);
        m.put("water", 0xFFFFFF);
        m.put("lava", 0xE25822);
        m.put("bedrock", 0x333333);
        m.put("deepslate", 0x4A4A52);
        m.put("cobbled_deepslate", 0x4D4D54);
        m.put("andesite", 0x828282);
        m.put("diorite", 0xBFBFBF);
        m.put("granite", 0x996E5B);
        m.put("tuff", 0x6B6D67);
        m.put("netherrack", 0x6E2727);
        m.put("soul_sand", 0x54504A);
        m.put("soul_soil", 0x4C3D34);
        m.put("basalt", 0x4D4D52);
        m.put("blackstone", 0x2C282D);
        m.put("nether_bricks", 0x3A1E24);
        m.put("glowstone", 0xD6B463);
        m.put("magma_block", 0xA33D1E);
        m.put("end_stone", 0xDDE8A8);
        m.put("snow_block", 0xF2FBFB);
        m.put("ice", 0xA8C8E8);
        m.put("packed_ice", 0x8DAFD9);
        m.put("blue_ice", 0x74A7EE);
        m.put("obsidian", 0x1A1030);
        m.put("glass", 0xDDEEFF);
        m.put("short_grass", 0xFFFFFF);
        m.put("tall_grass", 0xFFFFFF);
        m.put("fern", 0xFFFFFF);
        m.put("dandelion", 0xF7E340);
        m.put("poppy", 0xD93829);
        m.put("torch", 0xF5D042);
        m.put("clay", 0x9EA4B0);
        m.put("terracotta", 0x985D43);
        m.put("gold_block", 0xF5D342);
        m.put("iron_block", 0xD8D8D8);
        m.put("diamond_block", 0x5CDFD4);
        m.put("emerald_block", 0x3FD66E);
        m.put("copper_block", 0xC06B4D);
        m.put("coal_ore", 0x636363);
        m.put("iron_ore", 0x8A7E75);
        m.put("gold_ore", 0x9A8C64);
        m.put("diamond_ore", 0x6F8F92);
        m.put("amethyst_block", 0x8661BA);
        m.put("sculk", 0x11252C);
        m.put("moss_block", 0x5B732B);
        m.put("white_wool", 0xECECEC);
        m.put("prismarine", 0x609892);
        m.put("mud", 0x3C383C);
        return Collections.unmodifiableMap(m);
    }
}
