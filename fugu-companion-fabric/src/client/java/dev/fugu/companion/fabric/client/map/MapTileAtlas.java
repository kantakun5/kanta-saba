package dev.fugu.companion.fabric.client.map;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import dev.fugu.companion.client.map.MapClientSettings;
import dev.fugu.companion.client.map.MapClientState;
import dev.fugu.companion.client.map.MapTileCache;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.map.core.protocol.MapTileCodec;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * GPU atlas for Fugu Map terrain (B-242c): one reusable {@code 128x128} {@link DynamicTexture} for
 * the minimap and one reusable full-map terrain canvas that is reallocated only when its pixel
 * size changes. Both textures are registered once with the {@code TextureManager} and closed /
 * unregistered on disconnect or world switch via {@link #release()}.
 *
 * <p>Terrain colours come from the server {@code FMT1} tile cache first (palette indices are
 * row-major {@code localZ * 16 + localX} and already hillshaded by the server builder); uncached
 * chunks fall back to the loaded local {@link ClientLevel} via
 * {@code Level#getHeight(WORLD_SURFACE, x, z)} + {@code BlockState#getMapColor(level, pos)}.
 * Redraws are dirty-key cached (state/tile revisions, quantized player position/yaw, settings), so
 * {@code upload()} does not run every frame while nothing changed.
 */
public final class MapTileAtlas {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    public static final Identifier MINIMAP_TEXTURE_ID =
            Identifier.fromNamespaceAndPath("fugu", "map/minimap");
    public static final Identifier TERRAIN_TEXTURE_ID =
            Identifier.fromNamespaceAndPath("fugu", "map/terrain");

    public static final int DEFAULT_MINIMAP_SIZE = 128;
    private static final int MIN_MINIMAP_SIZE = 32;
    private static final int MAX_MINIMAP_SIZE = 256;
    private static final int MAX_TERRAIN_DIM = 1024;
    private static final int UNKNOWN_BLOCK_ARGB = McUiPalette.SLOT_SHADOW;
    static final double AREA_AVERAGE_MIN_BPP = 2.0;
    static final int TERRAIN_GRID_STEP_PX = 32;

    static boolean useAreaAverage(double blocksPerPixel) {
        return Double.isFinite(blocksPerPixel) && blocksPerPixel >= AREA_AVERAGE_MIN_BPP;
    }

    /** Averages known cells only; unknown cells are excluded rather than mixed into the mean. */
    static int averageKnownColors4(int c0, int c1, int c2, int c3) {
        long r = 0;
        long g = 0;
        long b = 0;
        int n = 0;
        if (c0 != UNKNOWN_BLOCK_ARGB) {
            r += (c0 >>> 16) & 0xFF;
            g += (c0 >>> 8) & 0xFF;
            b += c0 & 0xFF;
            n++;
        }
        if (c1 != UNKNOWN_BLOCK_ARGB) {
            r += (c1 >>> 16) & 0xFF;
            g += (c1 >>> 8) & 0xFF;
            b += c1 & 0xFF;
            n++;
        }
        if (c2 != UNKNOWN_BLOCK_ARGB) {
            r += (c2 >>> 16) & 0xFF;
            g += (c2 >>> 8) & 0xFF;
            b += c2 & 0xFF;
            n++;
        }
        if (c3 != UNKNOWN_BLOCK_ARGB) {
            r += (c3 >>> 16) & 0xFF;
            g += (c3 >>> 8) & 0xFF;
            b += c3 & 0xFF;
            n++;
        }
        if (n == 0) {
            return UNKNOWN_BLOCK_ARGB;
        }
        int averagedR = (int) Math.round(r / (double) n);
        int averagedG = (int) Math.round(g / (double) n);
        int averagedB = (int) Math.round(b / (double) n);
        return 0xFF000000 | (averagedR << 16) | (averagedG << 8) | averagedB;
    }

    static boolean isTerrainGridPixel(int sampledArgb, int px, int py) {
        return sampledArgb == UNKNOWN_BLOCK_ARGB
                && (px % TERRAIN_GRID_STEP_PX == 0 || py % TERRAIN_GRID_STEP_PX == 0);
    }

    private static final MapTileAtlas INSTANCE = new MapTileAtlas();

    private DynamicTexture minimapTexture;
    private int minimapSize;
    private long lastMinimapDirtyKey = Long.MIN_VALUE;
    private int lastMinimapSize = -1;

    private DynamicTexture terrainTexture;
    private int terrainWidth;
    private int terrainHeight;
    private long lastTerrainDirtyKey = Long.MIN_VALUE;
    private int lastTerrainWidth = -1;
    private int lastTerrainHeight = -1;

    private MapTileAtlas() {}

    public static MapTileAtlas get() {
        return INSTANCE;
    }

    // ------------------------------------------------------------------ minimap

    /**
     * Renders (or reuses) the minimap terrain texture centred on the local player and returns its
     * {@link Identifier}, or {@code null} when no player/level/texture manager is available.
     * {@code diameterPx} selects the canvas size (clamped to {@code 32..256}, default {@code 128});
     * the texture is reallocated only when that size changes.
     */
    public synchronized Identifier renderMinimapTexture(
            Minecraft mc, MapClientSettings settings, MapClientState state, int diameterPx) {
        if (mc == null || settings == null || state == null || mc.player == null || mc.level == null) {
            return null;
        }
        if (mc.getTextureManager() == null) {
            return null;
        }
        int size =
                diameterPx > 0
                        ? Math.max(MIN_MINIMAP_SIZE, Math.min(MAX_MINIMAP_SIZE, diameterPx))
                        : DEFAULT_MINIMAP_SIZE;
        try {
            if (!ensureMinimapTexture(mc, size)) {
                return null;
            }
            boolean cave = resolveCaveMode(mc, settings);
            int playerBlockX = (int) Math.floor(mc.player.getX());
            int playerBlockY = (int) Math.floor(mc.player.getY());
            int playerBlockZ = (int) Math.floor(mc.player.getZ());
            int yawKey =
                    settings.rotation() == MapClientSettings.Rotation.PLAYER_FOLLOW
                            ? Math.round(((mc.player.getYRot() % 360.0f) + 360.0f) % 360.0f)
                            : 0;
            long dirtyKey =
                    mixDirtyKey(
                            state.revision(),
                            state.tileCache().revision(),
                            playerBlockX,
                            playerBlockY,
                            playerBlockZ,
                            yawKey,
                            size,
                            settings.shape().ordinal(),
                            settings.rotation().ordinal(),
                            settings.zoomLevel().ordinal(),
                            cave ? 1 : 0,
                            MapNetworking.dimensionId(mc).hashCode());
            if (dirtyKey == lastMinimapDirtyKey && lastMinimapSize == size) {
                return MINIMAP_TEXTURE_ID;
            }
            NativeImage image = minimapTexture.getPixels();
            if (image == null) {
                NativeImage fresh = new NativeImage(size, size, true);
                boolean transferred = false;
                try {
                    drawMinimapTerrain(fresh, mc, settings, state, size, cave);
                    minimapTexture.setPixels(fresh);
                    transferred = true;
                } finally {
                    if (!transferred && !fresh.isClosed()) {
                        fresh.close();
                    }
                }
            } else {
                drawMinimapTerrain(image, mc, settings, state, size, cave);
            }
            minimapTexture.upload();
            lastMinimapDirtyKey = dirtyKey;
            lastMinimapSize = size;
            return MINIMAP_TEXTURE_ID;
        } catch (Throwable t) {
            LOG.debug("map minimap texture render failed err={}", t.getClass().getSimpleName());
            return minimapTexture != null ? MINIMAP_TEXTURE_ID : null;
        }
    }

    private void drawMinimapTerrain(
            NativeImage image,
            Minecraft mc,
            MapClientSettings settings,
            MapClientState state,
            int size,
            boolean caveMode) {
        double playerX = mc.player.getX();
        double playerZ = mc.player.getZ();
        int playerBlockY = (int) Math.floor(mc.player.getY());
        double blocksPerPixel = settings.zoomLevel().blocksPerPixel(size);
        if (!Double.isFinite(blocksPerPixel) || blocksPerPixel <= 0.0) {
            blocksPerPixel = 1.0;
        }
        boolean circle = settings.shape() == MapClientSettings.Shape.CIRCLE;
        double center = size / 2.0;
        double radius = Math.max(0.0, size / 2.0 - 0.5);
        double radiusSq = radius * radius;
        boolean follow = settings.rotation() == MapClientSettings.Rotation.PLAYER_FOLLOW;
        double yawRad = Math.toRadians(mc.player.getYRot());
        // Facing vector in (x, z): yaw 0 = south (+z), 90 = west (-x), 180 = north (-z).
        double forwardX = -Math.sin(yawRad);
        double forwardZ = Math.cos(yawRad);
        double rightX = -forwardZ;
        double rightZ = forwardX;
        MapTileCache cache = state.tileCache();
        ClientLevel level = mc.level;
        ChunkSampleCursor cursor = new ChunkSampleCursor();
        for (int py = 0; py < size; py++) {
            for (int px = 0; px < size; px++) {
                double dx = px + 0.5 - center;
                double dy = py + 0.5 - center;
                if (circle && dx * dx + dy * dy > radiusSq) {
                    image.setPixel(px, py, 0x00000000);
                    continue;
                }
                double screenRight = dx * blocksPerPixel;
                double screenForward = -dy * blocksPerPixel;
                double worldX;
                double worldZ;
                if (follow) {
                    worldX = playerX + rightX * screenRight + forwardX * screenForward;
                    worldZ = playerZ + rightZ * screenRight + forwardZ * screenForward;
                } else {
                    worldX = playerX + screenRight;
                    worldZ = playerZ - screenForward;
                }
                int blockX = (int) Math.floor(worldX);
                int blockZ = (int) Math.floor(worldZ);
                int sampled;
                if (useAreaAverage(blocksPerPixel)) {
                    double quarter = blocksPerPixel * 0.25;
                    int c0 = sampleMinimapPoint(cursor, level, cache, screenRight - quarter, screenForward - quarter, playerX, playerZ, rightX, rightZ, forwardX, forwardZ, follow, caveMode, playerBlockY);
                    int c1 = sampleMinimapPoint(cursor, level, cache, screenRight + quarter, screenForward - quarter, playerX, playerZ, rightX, rightZ, forwardX, forwardZ, follow, caveMode, playerBlockY);
                    int c2 = sampleMinimapPoint(cursor, level, cache, screenRight - quarter, screenForward + quarter, playerX, playerZ, rightX, rightZ, forwardX, forwardZ, follow, caveMode, playerBlockY);
                    int c3 = sampleMinimapPoint(cursor, level, cache, screenRight + quarter, screenForward + quarter, playerX, playerZ, rightX, rightZ, forwardX, forwardZ, follow, caveMode, playerBlockY);
                    sampled = averageKnownColors4(c0, c1, c2, c3);
                } else {
                    sampled = cursor.sample(level, cache, blockX, blockZ, caveMode, playerBlockY);
                }
                image.setPixel(px, py, sampled);
            }
        }
    }

    private static int sampleMinimapPoint(
            ChunkSampleCursor cursor,
            ClientLevel level,
            MapTileCache cache,
            double screenRight,
            double screenForward,
            double playerX,
            double playerZ,
            double rightX,
            double rightZ,
            double forwardX,
            double forwardZ,
            boolean follow,
            boolean caveMode,
            int playerBlockY) {
        double worldX;
        double worldZ;
        if (follow) {
            worldX = playerX + rightX * screenRight + forwardX * screenForward;
            worldZ = playerZ + rightZ * screenRight + forwardZ * screenForward;
        } else {
            worldX = playerX + screenRight;
            worldZ = playerZ - screenForward;
        }
        return cursor.sample(level, cache, (int) Math.floor(worldX), (int) Math.floor(worldZ), caveMode, playerBlockY);
    }

    // ------------------------------------------------------------------ full-map terrain

    /**
     * Draws north-up terrain into the given screen rectangle using the reusable full-map
     * {@link DynamicTexture} (reallocated only when {@code width}/{@code height} change).
     * {@code centerWorldX}/{@code centerWorldZ} is the world point at the rectangle centre and
     * {@code blocksPerPixel} the zoom scale.
     */
    public synchronized void renderTerrainRegion(
            GuiGraphicsExtractor gui,
            Minecraft mc,
            MapClientState state,
            int screenX,
            int screenY,
            int width,
            int height,
            double centerWorldX,
            double centerWorldZ,
            double blocksPerPixel,
            boolean caveMode) {
        if (gui == null || mc == null || state == null || width <= 0 || height <= 0) {
            return;
        }
        if (mc.getTextureManager() == null) {
            return;
        }
        int canvasW = Math.min(MAX_TERRAIN_DIM, width);
        int canvasH = Math.min(MAX_TERRAIN_DIM, height);
        try {
            if (!ensureTerrainTexture(mc, canvasW, canvasH)) {
                return;
            }
            double bpp = Double.isFinite(blocksPerPixel) && blocksPerPixel > 0.0 ? blocksPerPixel : 1.0;
            int playerBlockY = mc.player != null ? (int) Math.floor(mc.player.getY()) : 0;
            long dirtyKey =
                    mixDirtyKey(
                            state.revision(),
                            state.tileCache().revision(),
                            (int) Math.floor(centerWorldX),
                            playerBlockY,
                            (int) Math.floor(centerWorldZ),
                            (int) Math.round(bpp * 1000.0),
                            canvasW,
                            canvasH,
                            caveMode ? 1 : 0,
                            MapNetworking.dimensionId(mc).hashCode());
            if (dirtyKey != lastTerrainDirtyKey || lastTerrainWidth != canvasW || lastTerrainHeight != canvasH) {
                NativeImage image = terrainTexture.getPixels();
                if (image == null) {
                    NativeImage fresh = new NativeImage(canvasW, canvasH, true);
                    boolean transferred = false;
                    try {
                        drawTerrainRegion(fresh, mc, state, canvasW, canvasH, centerWorldX, centerWorldZ, bpp, caveMode);
                        terrainTexture.setPixels(fresh);
                        transferred = true;
                    } finally {
                        if (!transferred && !fresh.isClosed()) {
                            fresh.close();
                        }
                    }
                } else {
                    drawTerrainRegion(image, mc, state, canvasW, canvasH, centerWorldX, centerWorldZ, bpp, caveMode);
                }
                terrainTexture.upload();
                lastTerrainDirtyKey = dirtyKey;
                lastTerrainWidth = canvasW;
                lastTerrainHeight = canvasH;
            }
            // 13-arg blit: dest size distinct from the UV source region, so a future
            // MAX_TERRAIN_DIM clip cannot stretch the canvas the way the 11-arg form would.
            gui.blit(
                    RenderPipelines.GUI_TEXTURED,
                    TERRAIN_TEXTURE_ID,
                    screenX,
                    screenY,
                    0.0f,
                    0.0f,
                    width,
                    height,
                    canvasW,
                    canvasH,
                    canvasW,
                    canvasH,
                    0xFFFFFFFF);
        } catch (Throwable t) {
            LOG.debug("map terrain region render failed err={}", t.getClass().getSimpleName());
        }
    }

    private void drawTerrainRegion(
            NativeImage image,
            Minecraft mc,
            MapClientState state,
            int width,
            int height,
            double centerWorldX,
            double centerWorldZ,
            double blocksPerPixel,
            boolean caveMode) {
        int playerBlockY = mc.player != null ? (int) Math.floor(mc.player.getY()) : 0;
        MapTileCache cache = state.tileCache();
        ClientLevel level = mc.level;
        ChunkSampleCursor cursor = new ChunkSampleCursor();
        for (int py = 0; py < height; py++) {
            double worldZ = centerWorldZ + (py + 0.5 - height / 2.0) * blocksPerPixel;
            int blockZ = (int) Math.floor(worldZ);
            for (int px = 0; px < width; px++) {
                double worldX = centerWorldX + (px + 0.5 - width / 2.0) * blocksPerPixel;
                int sampled;
                if (useAreaAverage(blocksPerPixel)) {
                    double quarter = blocksPerPixel * 0.25;
                    int c0 = cursor.sample(level, cache, (int) Math.floor(worldX - quarter), (int) Math.floor(worldZ - quarter), caveMode, playerBlockY);
                    int c1 = cursor.sample(level, cache, (int) Math.floor(worldX + quarter), (int) Math.floor(worldZ - quarter), caveMode, playerBlockY);
                    int c2 = cursor.sample(level, cache, (int) Math.floor(worldX - quarter), (int) Math.floor(worldZ + quarter), caveMode, playerBlockY);
                    int c3 = cursor.sample(level, cache, (int) Math.floor(worldX + quarter), (int) Math.floor(worldZ + quarter), caveMode, playerBlockY);
                    sampled = averageKnownColors4(c0, c1, c2, c3);
                } else {
                    sampled = cursor.sample(level, cache, (int) Math.floor(worldX), blockZ, caveMode, playerBlockY);
                }
                if (isTerrainGridPixel(sampled, px, py)) {
                    sampled = McUiPalette.MICRO_TAG_LIGHT;
                }
                image.setPixel(px, py, sampled);
            }
        }
    }

    // ------------------------------------------------------------------ colour sampling

    /**
     * Server tile colour when cached (cave palette in cave mode, surface palette otherwise);
     * local client fallback for uncached loaded chunks; neutral dark stone for unknown cells and
     * for cave air at the player's depth.
     */
    static int sampleBlockColor(
            ClientLevel level, MapTileCache cache, int blockX, int blockZ, boolean caveMode, int playerBlockY) {
        if (cache != null) {
            MapTileCodec.ChunkTile tile = cache.get(blockX >> 4, blockZ >> 4);
            if (tile != null) {
                int index = (blockZ & 15) * 16 + (blockX & 15);
                int[] cavePalette = tile.cavePaletteArgb();
                byte[] caveIndices = tile.caveIndices();
                if (caveMode
                        && cavePalette.length > 0
                        && caveIndices.length == MapTileCodec.CELLS_PER_CHUNK) {
                    int caveIndex = caveIndices[index] & 0xFF;
                    if (caveIndex < cavePalette.length) {
                        return opaque(cavePalette[caveIndex]);
                    }
                }
                int[] palette = tile.paletteArgb();
                byte[] indices = tile.surfaceIndices();
                if (palette.length > 0 && indices.length == MapTileCodec.CELLS_PER_CHUNK) {
                    int colorIndex = indices[index] & 0xFF;
                    if (colorIndex < palette.length) {
                        return opaque(palette[colorIndex]);
                    }
                }
            }
        }
        return sampleLocalBlockColor(level, blockX, blockZ, caveMode, playerBlockY);
    }

    private static int sampleLocalBlockColor(
            ClientLevel level, int blockX, int blockZ, boolean caveMode, int playerBlockY) {
        if (level == null) {
            return UNKNOWN_BLOCK_ARGB;
        }
        try {
            if (!level.hasChunk(blockX >> 4, blockZ >> 4)) {
                return UNKNOWN_BLOCK_ARGB;
            }
            int y = caveMode ? playerBlockY : level.getHeight(Heightmap.Types.WORLD_SURFACE, blockX, blockZ) - 1;
            BlockPos pos = new BlockPos(blockX, y, blockZ);
            BlockState blockState = level.getBlockState(pos);
            if (blockState == null || blockState.isAir()) {
                return UNKNOWN_BLOCK_ARGB;
            }
            MapColor mapColor = blockState.getMapColor(level, pos);
            if (mapColor == null || mapColor == MapColor.NONE) {
                return UNKNOWN_BLOCK_ARGB;
            }
            return opaque(mapColor.calculateARGBColor(MapColor.Brightness.NORMAL));
        } catch (Throwable ignored) {
            return UNKNOWN_BLOCK_ARGB;
        }
    }

    /**
     * Single-chunk sample cache for the draw loops: {@link MapTileCodec.ChunkTile} accessors return
     * defensive array copies, so consecutive pixels in the same chunk reuse the copies fetched once
     * for that chunk instead of cloning per pixel. The cache is only valid for one draw pass (the
     * tile cache revision cannot change mid-pass) and is discarded with each new cursor instance.
     */
    private static final class ChunkSampleCursor {
        private int lastChunkX;
        private int lastChunkZ;
        private MapTileCodec.ChunkTile cachedTile;
        private int[] cachedPalette = new int[0];
        private byte[] cachedIndices = new byte[0];
        private int[] cachedCavePalette = new int[0];
        private byte[] cachedCaveIndices = new byte[0];
        private boolean hasTile;
        private boolean loaded;

        int sample(
                ClientLevel level,
                MapTileCache cache,
                int blockX,
                int blockZ,
                boolean caveMode,
                int playerBlockY) {
            int chunkX = blockX >> 4;
            int chunkZ = blockZ >> 4;
            if (!loaded || chunkX != lastChunkX || chunkZ != lastChunkZ) {
                lastChunkX = chunkX;
                lastChunkZ = chunkZ;
                cachedTile = cache != null ? cache.get(chunkX, chunkZ) : null;
                hasTile = cachedTile != null;
                if (hasTile) {
                    cachedPalette = cachedTile.paletteArgb();
                    cachedIndices = cachedTile.surfaceIndices();
                    cachedCavePalette = cachedTile.cavePaletteArgb();
                    cachedCaveIndices = cachedTile.caveIndices();
                } else {
                    cachedPalette = new int[0];
                    cachedIndices = new byte[0];
                    cachedCavePalette = new int[0];
                    cachedCaveIndices = new byte[0];
                }
                loaded = true;
            }
            if (hasTile) {
                int index = (blockZ & 15) * 16 + (blockX & 15);
                if (caveMode
                        && cachedCavePalette.length > 0
                        && cachedCaveIndices.length == MapTileCodec.CELLS_PER_CHUNK) {
                    int caveIndex = cachedCaveIndices[index] & 0xFF;
                    if (caveIndex < cachedCavePalette.length) {
                        return opaque(cachedCavePalette[caveIndex]);
                    }
                }
                if (cachedPalette.length > 0
                        && cachedIndices.length == MapTileCodec.CELLS_PER_CHUNK) {
                    int colorIndex = cachedIndices[index] & 0xFF;
                    if (colorIndex < cachedPalette.length) {
                        return opaque(cachedPalette[colorIndex]);
                    }
                }
            }
            return sampleLocalBlockColor(level, blockX, blockZ, caveMode, playerBlockY);
        }
    }

    /**
     * {@code AUTO} uses the cave layer when the player is below the surface heightmap at their own
     * column (i.e. underground / under a ceiling); {@code SURFACE} always uses the surface layer.
     */
    static boolean resolveCaveMode(Minecraft mc, MapClientSettings settings) {
        if (settings == null || settings.caveMode() == MapClientSettings.CaveMode.SURFACE) {
            return false;
        }
        if (mc == null || mc.player == null || mc.level == null) {
            return false;
        }
        try {
            int blockX = (int) Math.floor(mc.player.getX());
            int blockZ = (int) Math.floor(mc.player.getZ());
            if (!mc.level.hasChunk(blockX >> 4, blockZ >> 4)) {
                return false;
            }
            int surfaceHeight = mc.level.getHeight(Heightmap.Types.WORLD_SURFACE, blockX, blockZ);
            return Math.floor(mc.player.getY()) < surfaceHeight - 1;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int opaque(int argb) {
        return argb | 0xFF000000;
    }

    private static long mixDirtyKey(long a, long b, int... rest) {
        long key = a;
        key = key * 31L + b;
        for (int value : rest) {
            key = key * 31L + value;
        }
        return key;
    }

    // ------------------------------------------------------------------ texture lifecycle

    private boolean ensureMinimapTexture(Minecraft mc, int size) {
        var textureManager = mc.getTextureManager();
        if (minimapTexture != null
                && minimapSize == size
                && textureManager.getTexture(MINIMAP_TEXTURE_ID) == minimapTexture) {
            return true;
        }
        if (minimapTexture != null) {
            closeAndUnregister(mc, MINIMAP_TEXTURE_ID, minimapTexture);
            minimapTexture = null;
            minimapSize = 0;
            lastMinimapDirtyKey = Long.MIN_VALUE;
            lastMinimapSize = -1;
        }
        NativeImage image = null;
        NearestTexture texture = null;
        try {
            image = new NativeImage(size, size, true);
            texture = new NearestTexture(image);
            image = null; // ownership transferred to the DynamicTexture
            textureManager.register(MINIMAP_TEXTURE_ID, texture);
            minimapTexture = texture;
            minimapSize = size;
            return true;
        } catch (Throwable t) {
            closeQuietly(texture);
            if (image != null && !image.isClosed()) {
                image.close();
            }
            LOG.debug("map minimap texture registration failed err={}", t.getClass().getSimpleName());
            return false;
        }
    }

    private boolean ensureTerrainTexture(Minecraft mc, int width, int height) {
        var textureManager = mc.getTextureManager();
        if (terrainTexture != null
                && terrainWidth == width
                && terrainHeight == height
                && textureManager.getTexture(TERRAIN_TEXTURE_ID) == terrainTexture) {
            return true;
        }
        if (terrainTexture != null) {
            closeAndUnregister(mc, TERRAIN_TEXTURE_ID, terrainTexture);
            terrainTexture = null;
            terrainWidth = 0;
            terrainHeight = 0;
            lastTerrainDirtyKey = Long.MIN_VALUE;
            lastTerrainWidth = -1;
            lastTerrainHeight = -1;
        }
        NativeImage image = null;
        NearestTexture texture = null;
        try {
            image = new NativeImage(width, height, true);
            texture = new NearestTexture(image);
            image = null; // ownership transferred to the DynamicTexture
            textureManager.register(TERRAIN_TEXTURE_ID, texture);
            terrainTexture = texture;
            terrainWidth = width;
            terrainHeight = height;
            return true;
        } catch (Throwable t) {
            closeQuietly(texture);
            if (image != null && !image.isClosed()) {
                image.close();
            }
            LOG.debug("map terrain texture registration failed err={}", t.getClass().getSimpleName());
            return false;
        }
    }

    /** Closes and unregisters both textures (disconnect / world switch); safe to call repeatedly. */
    public synchronized void release() {
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable ignored) {
        }
        if (minimapTexture != null) {
            closeAndUnregister(mc, MINIMAP_TEXTURE_ID, minimapTexture);
            minimapTexture = null;
            minimapSize = 0;
            lastMinimapDirtyKey = Long.MIN_VALUE;
            lastMinimapSize = -1;
        }
        if (terrainTexture != null) {
            closeAndUnregister(mc, TERRAIN_TEXTURE_ID, terrainTexture);
            terrainTexture = null;
            terrainWidth = 0;
            terrainHeight = 0;
            lastTerrainDirtyKey = Long.MIN_VALUE;
            lastTerrainWidth = -1;
            lastTerrainHeight = -1;
        }
    }

    private static void closeAndUnregister(Minecraft mc, Identifier id, DynamicTexture texture) {
        if (mc != null && mc.getTextureManager() != null) {
            try {
                mc.getTextureManager().release(id);
            } catch (Throwable ignored) {
            }
        }
        closeQuietly(texture);
    }

    private static void closeQuietly(DynamicTexture texture) {
        if (texture != null) {
            try {
                texture.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Terrain/minimap pixels stay crisp under GUI scaling (NEAREST, clamp-to-edge). */
    private static final class NearestTexture extends DynamicTexture {
        NearestTexture(NativeImage image) {
            super(() -> "fugu-map", image);
            this.sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        }
    }
}
