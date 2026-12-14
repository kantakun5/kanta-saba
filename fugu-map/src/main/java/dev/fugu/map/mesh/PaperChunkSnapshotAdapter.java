package dev.fugu.map.mesh;

import dev.fugu.api.blocks.CustomBlockMapQuerySpi;
import dev.fugu.map.core.mesh.BlockRenderCategory;
import dev.fugu.map.core.mesh.ChunkSectionInput;
import dev.fugu.map.core.mesh.CustomBlockOverlayInput;
import dev.fugu.map.core.mesh.CustomBlockRenderLayer;
import dev.fugu.map.core.mesh.MeshBlockFacing;
import dev.fugu.map.core.mesh.PrimitiveShape;
import dev.fugu.map.core.mesh.Tile2DBuilder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.block.Biome;

/**
 * Paper {@link ChunkSnapshot} から純 Java メッシャー入力（{@link ChunkSectionInput} /
 * {@link Tile2DBuilder.BlockProbe}）への変換アダプタ。
 *
 * <p>メインスレッドで取得した不変スナップショットのみを読み、ブロック種別から
 * 描画区分・プリミティブ形状・テクスチャ層ID・バイオーム色を決定論的に写像する。
 * 隣接 1 列（東西南北）は隣接チャンクのスナップショットから、上下は同一スナップショットの
 * 境界セルから取得する。</p>
 */
public final class PaperChunkSnapshotAdapter {

    /** 隣接チャンクスナップショット（null 可 = 境界外は透過として扱う）。 */
    public record NeighborSnapshots(ChunkSnapshot west, ChunkSnapshot east,
            ChunkSnapshot north, ChunkSnapshot south) {
        public static NeighborSnapshots none() {
            return new NeighborSnapshots(null, null, null, null);
        }
    }

    private static final Set<String> CROSS_QUAD_NAMES = Set.of(
            "SHORT_GRASS", "TALL_GRASS", "FERN", "LARGE_FERN", "DEAD_BUSH",
            "DANDELION", "POPPY", "BLUE_ORCHID", "ALLIUM", "AZURE_BLUET",
            "RED_TULIP", "ORANGE_TULIP", "WHITE_TULIP", "PINK_TULIP", "OXEYE_DAISY",
            "CORNFLOWER", "LILY_OF_THE_VALLEY", "SUNFLOWER", "LILAC", "ROSE_BUSH",
            "PEONY", "TORCH", "WALL_TORCH", "REDSTONE_TORCH", "SOUL_TORCH",
            "SWEET_BERRY_BUSH", "NETHER_SPROUTS", "CRIMSON_ROOTS", "WARPED_ROOTS",
            "SPORE_BLOSSOM", "SEA_PICKLE");

    public PaperChunkSnapshotAdapter() {
    }

    // ------------------------------------------------------------ section input

    public ChunkSectionInput sectionInput(ChunkSnapshot center, NeighborSnapshots neighbors,
            int minY, int maxY, int sectionY, List<CustomBlockOverlayInput> overlays) {
        Objects.requireNonNull(center, "center");
        NeighborSnapshots nb = neighbors == null ? NeighborSnapshots.none() : neighbors;
        int cells = ChunkSectionInput.CELLS;
        BlockRenderCategory[] categories = new BlockRenderCategory[cells];
        PrimitiveShape[] shapes = new PrimitiveShape[cells];
        int[] textures = new int[cells];
        int[] biomes = new int[cells];
        int[] skyLights = new int[cells];
        int[] blockLights = new int[cells];
        Arrays.fill(categories, BlockRenderCategory.AIR);
        Arrays.fill(shapes, PrimitiveShape.NONE);
        Arrays.fill(biomes, ChunkSectionInput.DEFAULT_BIOME_RGB);
        Arrays.fill(skyLights, 15);
        int sectionBaseY = sectionY << 4;
        for (int ly = 0; ly < 16; ly++) {
            int worldY = sectionBaseY + ly;
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    int idx = ChunkSectionInput.indexOf(lx, ly, lz);
                    Material material = safeBlockType(center, lx, worldY, lz);
                    if (material == null || material.isAir()) {
                        continue;
                    }
                    categories[idx] = categoryFor(material);
                    shapes[idx] = shapeFor(material);
                    textures[idx] = textureLayerIdFor(material);
                    biomes[idx] = biomeRgbFor(material, safeBiome(center, lx, lz));
                    skyLights[idx] = clampLight(safeSkyLight(center, lx, worldY, lz), 15);
                    blockLights[idx] = clampLight(safeBlockLight(center, lx, worldY, lz), 0);
                }
            }
        }
        boolean[][] neighborOpaque = neighborColumns(center, nb, minY, maxY, sectionBaseY);
        List<CustomBlockOverlayInput> safeOverlays = overlays == null ? List.of() : List.copyOf(overlays);
        return new ChunkSectionInput(categories, shapes, textures, biomes, skyLights, blockLights,
                neighborOpaque, safeOverlays);
    }

    private boolean[][] neighborColumns(ChunkSnapshot center, NeighborSnapshots nb,
            int minY, int maxY, int sectionBaseY) {
        boolean[][] out = new boolean[ChunkSectionInput.NEIGHBOR_FACES][ChunkSectionInput.NEIGHBOR_CELLS];
        // WEST(id3): u=z, v=y / EAST(id2): u=z, v=y / NORTH(id0): u=x, v=y / SOUTH(id1): u=x, v=y
        if (nb.west() != null) {
            for (int v = 0; v < 16; v++) {
                for (int u = 0; u < 16; u++) {
                    out[MeshBlockFacing.WEST.id()][ChunkSectionInput.neighborIndex(MeshBlockFacing.WEST, u, v)] =
                            isOpaqueMaterial(safeBlockType(nb.west(), 15, sectionBaseY + v, u));
                }
            }
        }
        if (nb.east() != null) {
            for (int v = 0; v < 16; v++) {
                for (int u = 0; u < 16; u++) {
                    out[MeshBlockFacing.EAST.id()][ChunkSectionInput.neighborIndex(MeshBlockFacing.EAST, u, v)] =
                            isOpaqueMaterial(safeBlockType(nb.east(), 0, sectionBaseY + v, u));
                }
            }
        }
        if (nb.north() != null) {
            for (int v = 0; v < 16; v++) {
                for (int u = 0; u < 16; u++) {
                    out[MeshBlockFacing.NORTH.id()][ChunkSectionInput.neighborIndex(MeshBlockFacing.NORTH, u, v)] =
                            isOpaqueMaterial(safeBlockType(nb.north(), u, sectionBaseY + v, 15));
                }
            }
        }
        if (nb.south() != null) {
            for (int v = 0; v < 16; v++) {
                for (int u = 0; u < 16; u++) {
                    out[MeshBlockFacing.SOUTH.id()][ChunkSectionInput.neighborIndex(MeshBlockFacing.SOUTH, u, v)] =
                            isOpaqueMaterial(safeBlockType(nb.south(), u, sectionBaseY + v, 0));
                }
            }
        }
        // UP(id4): u=x, v=z（同一スナップショットの上境界セル） / DOWN(id5): u=x, v=z
        int topY = sectionBaseY + 15;
        if (topY < maxY) {
            for (int v = 0; v < 16; v++) {
                for (int u = 0; u < 16; u++) {
                    out[MeshBlockFacing.UP.id()][ChunkSectionInput.neighborIndex(MeshBlockFacing.UP, u, v)] =
                            isOpaqueMaterial(safeBlockType(center, u, topY + 1, v));
                }
            }
        }
        if (sectionBaseY > minY) {
            for (int v = 0; v < 16; v++) {
                for (int u = 0; u < 16; u++) {
                    out[MeshBlockFacing.DOWN.id()][ChunkSectionInput.neighborIndex(MeshBlockFacing.DOWN, u, v)] =
                            isOpaqueMaterial(safeBlockType(center, u, sectionBaseY - 1, v));
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------ tile probe

    /** 2D タイル用プローブ（x/z はチャンク内 0..15、y はワールド Y）。 */
    public Tile2DBuilder.BlockProbe probe(ChunkSnapshot center, int minY, int maxY) {
        Objects.requireNonNull(center, "center");
        return (x, y, z) -> {
            if (y < minY || y > maxY || x < 0 || x > 15 || z < 0 || z > 15) {
                return Tile2DBuilder.ProbeCell.AIR;
            }
            Material material = safeBlockType(center, x, y, z);
            if (material == null || material.isAir()) {
                return Tile2DBuilder.ProbeCell.AIR;
            }
            int base = baseRgbFor(material);
            Biome biome = safeBiome(center, x, z);
            int biomeRgb = biomeRgbForMaterial(material, biome);
            boolean tinted = isBiomeTinted(material);
            return new Tile2DBuilder.ProbeCell(false, material.isOccluding(), base, biomeRgb, tinted);
        };
    }

    // ------------------------------------------------------------ custom overlays

    /** SPI 配置ビジュアルを 1 セクション分のオーバーレイへ変換する（範囲外・不正値は空）。 */
    public static Optional<CustomBlockOverlayInput> overlayForSection(
            CustomBlockMapQuerySpi.PlacedCustomBlockVisual visual, int chunkX, int chunkZ, int sectionY) {
        Objects.requireNonNull(visual, "visual");
        int localX = visual.x() - (chunkX << 4);
        int localZ = visual.z() - (chunkZ << 4);
        int localY = visual.y() - (sectionY << 4);
        if (localX < 0 || localX > 15 || localY < 0 || localY > 15 || localZ < 0 || localZ > 15) {
            return Optional.empty();
        }
        try {
            MeshBlockFacing facing = MeshBlockFacing.valueOf(visual.facing().name());
            CustomBlockRenderLayer layer = CustomBlockRenderLayer.valueOf(visual.renderLayer().name());
            return Optional.of(new CustomBlockOverlayInput(localX, localY, localZ, facing,
                    visual.stateByte(), visual.stateTextureSha256(), visual.resolution(), layer,
                    visual.lightLevel()));
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    /** チャンク内配置一覧から指定セクション分だけを抽出する。 */
    public static List<CustomBlockOverlayInput> overlaysForSection(
            List<CustomBlockMapQuerySpi.PlacedCustomBlockVisual> visuals,
            int chunkX, int chunkZ, int sectionY) {
        if (visuals == null || visuals.isEmpty()) {
            return List.of();
        }
        List<CustomBlockOverlayInput> out = new ArrayList<>();
        for (CustomBlockMapQuerySpi.PlacedCustomBlockVisual v : visuals) {
            overlayForSection(v, chunkX, chunkZ, sectionY).ifPresent(out::add);
        }
        return List.copyOf(out);
    }

    // ------------------------------------------------------------ material mapping

    public static BlockRenderCategory categoryFor(Material material) {
        if (material == null || material.isAir()) {
            return BlockRenderCategory.AIR;
        }
        String name = material.name();
        if (CROSS_QUAD_NAMES.contains(name) || name.endsWith("_FLOWER")) {
            return BlockRenderCategory.CROSS_QUAD;
        }
        if (isTranslucentName(name)) {
            return BlockRenderCategory.TRANSLUCENT;
        }
        if (material.isOccluding()) {
            return BlockRenderCategory.FULL_OPAQUE;
        }
        if (name.endsWith("_SLAB") || name.endsWith("_STAIRS") || name.endsWith("_FENCE")
                || name.endsWith("_WALL") || name.endsWith("_CARPET") || name.endsWith("GLASS_PANE")) {
            return BlockRenderCategory.PRIMITIVE_SHAPE;
        }
        if (material.isBlock()) {
            return BlockRenderCategory.PRIMITIVE_SHAPE;
        }
        return BlockRenderCategory.AIR;
    }

    public static PrimitiveShape shapeFor(Material material) {
        if (material == null) {
            return PrimitiveShape.NONE;
        }
        String name = material.name();
        if (name.endsWith("_SLAB") || name.endsWith("_CARPET")) {
            return PrimitiveShape.SLAB_BOTTOM;
        }
        if (name.endsWith("_STAIRS")) {
            return PrimitiveShape.STAIR;
        }
        if (name.endsWith("_FENCE") || name.endsWith("_WALL")) {
            return PrimitiveShape.FENCE;
        }
        if (name.endsWith("GLASS_PANE")) {
            return PrimitiveShape.GLASS_PANE;
        }
        return PrimitiveShape.NONE;
    }

    public static boolean isTranslucentName(String materialName) {
        if (materialName == null) {
            return false;
        }
        if (materialName.endsWith("GLASS_PANE")) {
            return false;
        }
        return materialName.equals("WATER") || materialName.equals("ICE")
                || materialName.equals("GLASS") || materialName.endsWith("_GLASS")
                || materialName.contains("STAINED_GLASS");
    }

    public static boolean isOpaqueMaterial(Material material) {
        return material != null && !material.isAir() && material.isOccluding()
                && categoryFor(material) == BlockRenderCategory.FULL_OPAQUE;
    }

    public static int textureLayerIdFor(Material material) {
        if (material == null) {
            return 0;
        }
        return material.getKey().toString().hashCode() & 0x7FFFFFFF;
    }

    public static boolean isBiomeTinted(Material material) {
        if (material == null) {
            return false;
        }
        String name = material.name();
        return name.equals("GRASS_BLOCK") || name.equals("WATER") || name.endsWith("_LEAVES")
                || CROSS_QUAD_NAMES.contains(name);
    }

    public static int biomeRgbFor(Material material, Biome biome) {
        if (!isBiomeTinted(material)) {
            return ChunkSectionInput.DEFAULT_BIOME_RGB;
        }
        return biomeRgbForMaterial(material, biome);
    }

    public static int biomeRgbForMaterial(Material material, Biome biome) {
        String key = biomeKey(biome);
        if (material != null && material.name().equals("WATER")) {
            return 0x3F76E4;
        }
        return tintForKey(key);
    }

    private static String biomeKey(Biome biome) {
        if (biome == null) {
            return "";
        }
        try {
            return biome.getKey().toString().toLowerCase(Locale.ROOT);
        } catch (RuntimeException | LinkageError ignored) {
            return "";
        }
    }

    public static int tintForKey(String biomeKey) {
        if (biomeKey == null || biomeKey.isEmpty()) {
            return 0xFFFFFF;
        }
        String k = biomeKey.toLowerCase(Locale.ROOT);
        if (k.contains("desert") || k.contains("badlands")) {
            return 0xC2B280;
        }
        if (k.contains("snow") || k.contains("frozen")) {
            return 0xF2F7F7;
        }
        if (k.contains("taiga")) {
            return 0x40531A;
        }
        if (k.contains("jungle")) {
            return 0x59C93C;
        }
        if (k.contains("swamp")) {
            return 0x6A7C3F;
        }
        if (k.contains("savanna")) {
            return 0xBFB43E;
        }
        if (k.contains("ocean") || k.contains("river") || k.contains("beach")) {
            return 0x3F76E4;
        }
        if (k.contains("nether") || k.contains("end")) {
            return 0xFFFFFF;
        }
        if (k.contains("forest") || k.contains("birch")) {
            return 0x5FA845;
        }
        return 0x91BD59;
    }

    /** 基本色（バイオーム乗算前）。草・葉は白色基調にしてティントで緑化する。 */
    public static int baseRgbFor(Material material) {
        if (material == null) {
            return 0x000000;
        }
        String name = material.name();
        return switch (name) {
            case "GRASS_BLOCK", "SHORT_GRASS", "TALL_GRASS", "FERN", "LARGE_FERN" -> 0xFFFFFF;
            case "WATER" -> 0xFFFFFF;
            case "LAVA" -> 0xE25822;
            case "STONE", "ANDESITE", "DIORITE", "GRANITE" -> 0x7D7D7D;
            case "DEEPSLATE" -> 0x4A4A52;
            case "DIRT", "COARSE_DIRT", "ROOTED_DIRT" -> 0x8A5F3C;
            case "SAND", "RED_SAND" -> name.equals("RED_SAND") ? 0xBE6A3A : 0xDBCDB2;
            case "BEDROCK" -> 0x333333;
            case "NETHERRACK" -> 0x6E2727;
            case "SOUL_SAND", "SOUL_SOIL" -> 0x54504A;
            case "END_STONE" -> 0xDDE8A8;
            case "SNOW_BLOCK" -> 0xF2FBFB;
            case "ICE" -> 0xA8C8E8;
            case "OBSIDIAN" -> 0x1A1030;
            default -> {
                if (name.endsWith("_LEAVES") || name.endsWith("_LOG") || name.endsWith("_PLANKS")
                        || name.endsWith("_WOOD")) {
                    yield name.endsWith("_LEAVES") ? 0xFFFFFF : 0x8A6B45;
                }
                int h = name.hashCode();
                int r = 48 + Math.abs(h) % 160;
                int g = 48 + Math.abs(h >> 8) % 160;
                int b = 48 + Math.abs(h >> 16) % 160;
                yield (r << 16) | (g << 8) | b;
            }
        };
    }

    // ------------------------------------------------------------ safe snapshot reads

    static Material safeBlockType(ChunkSnapshot snapshot, int x, int y, int z) {
        if (snapshot == null) {
            return null;
        }
        try {
            return snapshot.getBlockType(x, y, z);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    static Biome safeBiome(ChunkSnapshot snapshot, int x, int z) {
        if (snapshot == null) {
            return null;
        }
        try {
            return snapshot.getBiome(x, z);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    static int safeSkyLight(ChunkSnapshot snapshot, int x, int y, int z) {
        if (snapshot == null) {
            return 15;
        }
        try {
            return snapshot.getBlockSkyLight(x, y, z);
        } catch (RuntimeException | LinkageError ignored) {
            return 15;
        }
    }

    static int safeBlockLight(ChunkSnapshot snapshot, int x, int y, int z) {
        if (snapshot == null) {
            return 0;
        }
        try {
            return snapshot.getBlockEmittedLight(x, y, z);
        } catch (RuntimeException | LinkageError ignored) {
            return 0;
        }
    }

    private static int clampLight(int value, int fallback) {
        return value < 0 || value > 15 ? fallback : value;
    }
}
