package dev.fugu.map.core.mesh;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 16x16x16 セクションの平坦化メッシャー入力（計 4096 セル）。
 *
 * <p>セル索引は {@code indexOf(x,y,z) = (y*16+z)*16+x}。
 * {@code neighborOpaque[6][256]} は facing id 順（NORTH,SOUTH,EAST,WEST,UP,DOWN）
 * の隣接 1 列で、各面の索引は {@code v*16+u}（面ごとの u/v は
 * {@link GreedySectionMesher} の軸定義と一致する）。
 * 境界外既定は false（透過として露出面を出す）。</p>
 */
public final class ChunkSectionInput {

    public static final int SIZE = 16;
    public static final int CELLS = SIZE * SIZE * SIZE;
    public static final int NEIGHBOR_FACES = 6;
    public static final int NEIGHBOR_CELLS = SIZE * SIZE;
    public static final int DEFAULT_BIOME_RGB = 0xFFFFFF;

    private final BlockRenderCategory[] renderCategories;
    private final PrimitiveShape[] primitiveShapes;
    private final int[] textureLayerIds;
    private final int[] biomeColorRgb;
    private final int[] skyLights;
    private final int[] blockLights;
    private final boolean[][] neighborOpaque;
    private final List<CustomBlockOverlayInput> customBlockOverlays;

    public ChunkSectionInput(
            BlockRenderCategory[] renderCategories,
            PrimitiveShape[] primitiveShapes,
            int[] textureLayerIds,
            int[] biomeColorRgb,
            int[] skyLights,
            int[] blockLights,
            boolean[][] neighborOpaque,
            List<CustomBlockOverlayInput> customBlockOverlays) {
        this.renderCategories = copyCategories(renderCategories);
        this.primitiveShapes = copyShapes(primitiveShapes);
        this.textureLayerIds = copyInts(textureLayerIds, "textureLayerIds");
        this.biomeColorRgb = copyInts(biomeColorRgb, "biomeColorRgb");
        this.skyLights = copyLights(skyLights, "skyLights");
        this.blockLights = copyLights(blockLights, "blockLights");
        for (int v : this.textureLayerIds) {
            if (v < 0) {
                throw new IllegalArgumentException("textureLayerId must be >= 0: " + v);
            }
        }
        for (int v : this.biomeColorRgb) {
            if (v < 0 || v > 0xFFFFFF) {
                throw new IllegalArgumentException("biomeColorRgb out of range 0x000000..0xFFFFFF: " + v);
            }
        }
        this.neighborOpaque = copyNeighbors(neighborOpaque);
        if (customBlockOverlays == null) {
            throw new IllegalArgumentException("customBlockOverlays must not be null");
        }
        List<CustomBlockOverlayInput> copy = new ArrayList<>(customBlockOverlays.size());
        for (CustomBlockOverlayInput overlay : customBlockOverlays) {
            if (overlay == null) {
                throw new IllegalArgumentException("customBlockOverlays must not contain null");
            }
            copy.add(overlay);
        }
        this.customBlockOverlays = List.copyOf(copy);
    }

    public static int indexOf(int x, int y, int z) {
        requireLocal(x, "x");
        requireLocal(y, "y");
        requireLocal(z, "z");
        return (y * SIZE + z) * SIZE + x;
    }

    /** 隣接面 256 セル索引。u/v は面の軸定義による接線座標（0..15）。 */
    public static int neighborIndex(MeshBlockFacing face, int u, int v) {
        if (face == null) {
            throw new IllegalArgumentException("face must not be null");
        }
        requireLocal(u, "u");
        requireLocal(v, "v");
        return v * SIZE + u;
    }

    public BlockRenderCategory categoryAt(int x, int y, int z) {
        return renderCategories[indexOf(x, y, z)];
    }

    /** {@link #categoryAt} の別名。 */
    public BlockRenderCategory renderCategoryAt(int x, int y, int z) {
        return categoryAt(x, y, z);
    }

    public PrimitiveShape shapeAt(int x, int y, int z) {
        return primitiveShapes[indexOf(x, y, z)];
    }

    /** {@link #shapeAt} の別名。 */
    public PrimitiveShape primitiveShapeAt(int x, int y, int z) {
        return shapeAt(x, y, z);
    }

    public int textureLayerIdAt(int x, int y, int z) {
        return textureLayerIds[indexOf(x, y, z)];
    }

    public int biomeColorRgbAt(int x, int y, int z) {
        return biomeColorRgb[indexOf(x, y, z)];
    }

    public int skyLightAt(int x, int y, int z) {
        return skyLights[indexOf(x, y, z)];
    }

    public int blockLightAt(int x, int y, int z) {
        return blockLights[indexOf(x, y, z)];
    }

    public boolean isNeighborOpaque(MeshBlockFacing face, int u, int v) {
        return neighborOpaque[faceId(face)][neighborIndex(face, u, v)];
    }

    public boolean isNeighborOpaque(MeshBlockFacing face, int neighborCellIndex) {
        if (face == null) {
            throw new IllegalArgumentException("face must not be null");
        }
        if (neighborCellIndex < 0 || neighborCellIndex >= NEIGHBOR_CELLS) {
            throw new IllegalArgumentException("neighborCellIndex out of range 0..255: " + neighborCellIndex);
        }
        return neighborOpaque[face.id()][neighborCellIndex];
    }

    public BlockRenderCategory[] renderCategories() {
        return renderCategories.clone();
    }

    public PrimitiveShape[] primitiveShapes() {
        return primitiveShapes.clone();
    }

    public int[] textureLayerIds() {
        return textureLayerIds.clone();
    }

    public int[] biomeColorRgb() {
        return biomeColorRgb.clone();
    }

    public int[] skyLights() {
        return skyLights.clone();
    }

    public int[] blockLights() {
        return blockLights.clone();
    }

    public boolean[][] neighborOpaque() {
        boolean[][] copy = new boolean[NEIGHBOR_FACES][];
        for (int i = 0; i < NEIGHBOR_FACES; i++) {
            copy[i] = neighborOpaque[i].clone();
        }
        return copy;
    }

    public List<CustomBlockOverlayInput> customBlockOverlays() {
        return customBlockOverlays;
    }

    public static ChunkSectionInput empty() {
        return new Builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    private static int faceId(MeshBlockFacing face) {
        if (face == null) {
            throw new IllegalArgumentException("face must not be null");
        }
        return face.id();
    }

    private static void requireLocal(int value, String name) {
        if (value < 0 || value > 15) {
            throw new IllegalArgumentException(name + " out of range 0..15: " + value);
        }
    }

    private static BlockRenderCategory[] copyCategories(BlockRenderCategory[] src) {
        if (src == null || src.length != CELLS) {
            throw new IllegalArgumentException("renderCategories length must be " + CELLS);
        }
        BlockRenderCategory[] copy = src.clone();
        for (BlockRenderCategory c : copy) {
            if (c == null) {
                throw new IllegalArgumentException("renderCategories must not contain null");
            }
        }
        return copy;
    }

    private static PrimitiveShape[] copyShapes(PrimitiveShape[] src) {
        if (src == null || src.length != CELLS) {
            throw new IllegalArgumentException("primitiveShapes length must be " + CELLS);
        }
        PrimitiveShape[] copy = src.clone();
        for (PrimitiveShape s : copy) {
            if (s == null) {
                throw new IllegalArgumentException("primitiveShapes must not contain null");
            }
        }
        return copy;
    }

    private static int[] copyInts(int[] src, String name) {
        if (src == null || src.length != CELLS) {
            throw new IllegalArgumentException(name + " length must be " + CELLS);
        }
        return src.clone();
    }

    private static int[] copyLights(int[] src, String name) {
        int[] copy = copyInts(src, name);
        for (int v : copy) {
            if (v < 0 || v > 15) {
                throw new IllegalArgumentException(name + " values must be 0..15: " + v);
            }
        }
        return copy;
    }

    private static boolean[][] copyNeighbors(boolean[][] src) {
        if (src == null || src.length != NEIGHBOR_FACES) {
            throw new IllegalArgumentException("neighborOpaque must be [6][256]");
        }
        boolean[][] copy = new boolean[NEIGHBOR_FACES][];
        for (int i = 0; i < NEIGHBOR_FACES; i++) {
            if (src[i] == null || src[i].length != NEIGHBOR_CELLS) {
                throw new IllegalArgumentException("neighborOpaque[" + i + "] length must be " + NEIGHBOR_CELLS);
            }
            copy[i] = src[i].clone();
        }
        return copy;
    }

    /** テスト・組立用ビルダー。既定は全て AIR / NONE / texture 0 / biome 0xFFFFFF / sky 15 / block 0。 */
    public static final class Builder {
        private final BlockRenderCategory[] categories = new BlockRenderCategory[CELLS];
        private final PrimitiveShape[] shapes = new PrimitiveShape[CELLS];
        private final int[] textures = new int[CELLS];
        private final int[] biomes = new int[CELLS];
        private final int[] sky = new int[CELLS];
        private final int[] block = new int[CELLS];
        private final boolean[][] neighbors = new boolean[NEIGHBOR_FACES][NEIGHBOR_CELLS];
        private final List<CustomBlockOverlayInput> overlays = new ArrayList<>();

        public Builder() {
            Arrays.fill(categories, BlockRenderCategory.AIR);
            Arrays.fill(shapes, PrimitiveShape.NONE);
            Arrays.fill(biomes, DEFAULT_BIOME_RGB);
            Arrays.fill(sky, 15);
        }

        public Builder set(int x, int y, int z, BlockRenderCategory category, PrimitiveShape shape,
                           int textureLayerId, int biomeColorRgb) {
            Objects.requireNonNull(category, "category");
            Objects.requireNonNull(shape, "shape");
            int i = indexOf(x, y, z);
            if (textureLayerId < 0) {
                throw new IllegalArgumentException("textureLayerId must be >= 0: " + textureLayerId);
            }
            if (biomeColorRgb < 0 || biomeColorRgb > 0xFFFFFF) {
                throw new IllegalArgumentException("biomeColorRgb out of range: " + biomeColorRgb);
            }
            categories[i] = category;
            shapes[i] = shape;
            textures[i] = textureLayerId;
            biomes[i] = biomeColorRgb;
            return this;
        }

        public Builder set(int x, int y, int z, BlockRenderCategory category) {
            int i = indexOf(x, y, z);
            categories[i] = Objects.requireNonNull(category, "category");
            return this;
        }

        public Builder setCategory(int x, int y, int z, BlockRenderCategory category) {
            return set(x, y, z, category);
        }

        public Builder setShape(int x, int y, int z, PrimitiveShape shape) {
            shapes[indexOf(x, y, z)] = Objects.requireNonNull(shape, "shape");
            return this;
        }

        public Builder setTextureLayerId(int x, int y, int z, int textureLayerId) {
            if (textureLayerId < 0) {
                throw new IllegalArgumentException("textureLayerId must be >= 0: " + textureLayerId);
            }
            textures[indexOf(x, y, z)] = textureLayerId;
            return this;
        }

        public Builder setBiomeColorRgb(int x, int y, int z, int biomeColorRgb) {
            if (biomeColorRgb < 0 || biomeColorRgb > 0xFFFFFF) {
                throw new IllegalArgumentException("biomeColorRgb out of range: " + biomeColorRgb);
            }
            biomes[indexOf(x, y, z)] = biomeColorRgb;
            return this;
        }

        public Builder setLights(int x, int y, int z, int skyLight, int blockLight) {
            if (skyLight < 0 || skyLight > 15 || blockLight < 0 || blockLight > 15) {
                throw new IllegalArgumentException("lights must be 0..15");
            }
            int i = indexOf(x, y, z);
            sky[i] = skyLight;
            block[i] = blockLight;
            return this;
        }

        public Builder setNeighborOpaque(MeshBlockFacing face, int u, int v, boolean value) {
            neighbors[faceId(face)][neighborIndex(face, u, v)] = value;
            return this;
        }

        public Builder setNeighborOpaque(MeshBlockFacing face, int neighborCellIndex, boolean value) {
            if (neighborCellIndex < 0 || neighborCellIndex >= NEIGHBOR_CELLS) {
                throw new IllegalArgumentException("neighborCellIndex out of range 0..255: " + neighborCellIndex);
            }
            neighbors[faceId(face)][neighborCellIndex] = value;
            return this;
        }

        public Builder addOverlay(CustomBlockOverlayInput overlay) {
            overlays.add(Objects.requireNonNull(overlay, "overlay"));
            return this;
        }

        public Builder addOverlays(List<CustomBlockOverlayInput> toAdd) {
            Objects.requireNonNull(toAdd, "toAdd");
            for (CustomBlockOverlayInput o : toAdd) {
                addOverlay(o);
            }
            return this;
        }

        public ChunkSectionInput build() {
            return new ChunkSectionInput(categories.clone(), shapes.clone(), textures.clone(),
                    biomes.clone(), sky.clone(), block.clone(),
                    copyNeighbors(neighbors), List.copyOf(overlays));
        }
    }
}
