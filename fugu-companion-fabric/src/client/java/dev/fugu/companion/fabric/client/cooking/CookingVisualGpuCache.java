package dev.fugu.companion.fabric.client.cooking;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import dev.fugu.companion.client.cooking.CookingClientState;
import dev.fugu.companion.client.cooking.CookingVisualData;
import dev.fugu.companion.client.cooking.CookingVisualDelete;
import dev.fugu.companion.client.cooking.DishPreviewRasterizer;
import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder;
import dev.fugu.companion.client.cooking.DishVoxelSpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * GPU-side cache for dish visuals (B-240 Wave 2A): lazily-built NEAREST 2D icon {@link
 * DynamicTexture}s and baked {@link DishVoxelMeshBuilder.DishMesh} 3D meshes keyed by revision,
 * plus a single reusable 128x128 preview-stage texture and a shared 1x1 white pixel texture.
 * LRU-capped at 256 entries; every texture is released via {@code TextureManager.release} on
 * replacement, eviction, moderation deletion, resource reload and {@link #clear(Minecraft)} so
 * no GPU texture ever leaks.
 *
 * <p>Source data always comes from {@link CookingClientState} (the wire-level cache); this class
 * only owns the GPU/CPU-baked representations derived from it.
 *
 * <p>Pixel packing (MC 26.2): {@code NativeImage#getPixel}/{@code setPixel} are ARGB.
 */
public final class CookingVisualGpuCache {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    public static final int MAX_ENTRIES = 256;
    public static final int PREVIEW_SIZE = 128;

    public static final Identifier WHITE_TEXTURE_ID =
            Identifier.fromNamespaceAndPath("fugu", "cooking/white_pixel");
    public static final Identifier PREVIEW_TEXTURE_ID =
            Identifier.fromNamespaceAndPath("fugu", "cooking/preview_stage");

    private static final CookingVisualGpuCache INSTANCE = new CookingVisualGpuCache();

    private final LinkedHashMap<String, Entry> entries =
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(
                        Map.Entry<String, CookingVisualGpuCache.Entry> eldest) {
                    return false; // eviction is explicit (dispose needs the client)
                }
            };

    private DynamicTexture whiteTexture;
    private DynamicTexture previewTexture;
    private String previewCacheTag = "";
    private DishVoxelMeshBuilder.DishMesh previewMesh;
    private float previewYaw = Float.NaN;
    private float previewPitch = Float.NaN;

    public CookingVisualGpuCache() {}

    public static CookingVisualGpuCache get() {
        return INSTANCE;
    }

    private static final class Entry {
        final String key;
        final int revision;
        Identifier textureId;
        DynamicTexture texture;
        int width;
        int height;
        DishVoxelMeshBuilder.DishMesh mesh;
        boolean textureFailed;
        boolean meshFailed;

        Entry(String key, int revision) {
            this.key = key;
            this.revision = revision;
        }

        /** A failed entry (texture and/or mesh build failed) holds neither texture nor mesh. */
        boolean failed() {
            return textureId == null && mesh == null;
        }
    }

    /** DynamicTexture whose sampler is NEAREST + clamp-to-edge so pixel art never smears. */
    private static final class NearestTexture extends DynamicTexture {
        NearestTexture(NativeImage image) {
            super(() -> "fugu-cooking", image);
            this.sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        }
    }

    // ------------------------------------------------------------------ reload

    public void registerReloadListener() {
        ResourceLoader.get(PackType.CLIENT_RESOURCES)
                .registerReloadListener(
                        Identifier.fromNamespaceAndPath("fugu", "cooking_visuals"),
                        (ResourceManagerReloadListener)
                                m -> releaseGpuOnly(Minecraft.getInstance()));
    }

    /** Releases every GPU texture after an F3+T reload; baked meshes (pure Java) are kept. */
    private synchronized void releaseGpuOnly(Minecraft client) {
        if (client == null) {
            return;
        }
        for (Entry entry : entries.values()) {
            disposeTexture(client, entry.textureId, entry.texture);
            entry.textureId = null;
            entry.texture = null;
            entry.textureFailed = false;
        }
        disposeTexture(client, PREVIEW_TEXTURE_ID, previewTexture);
        previewTexture = null;
        previewCacheTag = "";
        previewMesh = null;
        previewYaw = Float.NaN;
        previewPitch = Float.NaN;
        disposeTexture(client, WHITE_TEXTURE_ID, whiteTexture);
        whiteTexture = null;
    }

    // ------------------------------------------------------------------ key resolution

    /**
     * Extracts the dish visual key from {@code PublicBukkitValues} PDC, mirroring {@code
     * EnchantTooltipHandler}: {@code fugu_cooking:visual_id} wins; otherwise {@code
     * fugu_cooking:ai_combo_hash} is returned as {@code "ai:<hash>"} (unchanged when it already
     * carries the prefix).
     *
     * @return the visual key, or {@code null} for non-dish items (hot-path fast exit)
     */
    public static String resolveVisualKey(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        try {
            CustomData customData = stack.get(DataComponents.CUSTOM_DATA);
            if (customData == null || customData.isEmpty()) {
                return null;
            }
            CompoundTag pbv = customData.copyTag().getCompoundOrEmpty("PublicBukkitValues");
            if (pbv.isEmpty()) {
                return null;
            }
            String visualId = pbv.getString("fugu_cooking:visual_id").orElse("").trim();
            if (!visualId.isEmpty()) {
                return visualId;
            }
            String comboHash = pbv.getString("fugu_cooking:ai_combo_hash").orElse("").trim();
            if (comboHash.isEmpty()) {
                return null;
            }
            return comboHash.startsWith("ai:") ? comboHash : "ai:" + comboHash;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 2D / 3D resolution

    /**
     * 2D icon texture for {@code visualKey}, built (Base64 PNG -> {@link NativeImage} -> NEAREST
     * {@link DynamicTexture}) on first use at the current revision. When the wire data has not
     * arrived yet (or the key was tombstoned) a debounced {@code REQUEST_VISUAL} is fired via
     * {@link CookingNetworking#requestVisualIfMissing(String)} and {@code null} is returned so
     * callers fall back to vanilla rendering.
     */
    public synchronized Identifier resolve2dTexture(String visualKey) {
        String key = normalizeKey(visualKey);
        if (key == null) {
            return null;
        }
        CookingVisualData data = CookingClientState.get().visual(key);
        if (data == null) {
            CookingNetworking.requestVisualIfMissing(key);
            return null;
        }
        Entry entry = entries.get(key);
        if (entry != null && entry.revision == data.revision()) {
            if (entry.textureId != null) {
                return entry.textureId;
            }
            if (entry.textureFailed || !data.hasPng()) {
                return null;
            }
        }
        if (!data.hasPng()) {
            return null;
        }
        Minecraft client = Minecraft.getInstance();
        if (client == null) {
            return null;
        }
        DynamicTexture texture = null;
        NativeImage image = null;
        boolean registered = false;
        try {
            byte[] pngBytes = Base64.getDecoder().decode(data.pngBase64().trim());
            image = NativeImage.read(pngBytes);
            int w = Math.max(1, image.getWidth());
            int h = Math.max(1, image.getHeight());
            try {
                texture = new NearestTexture(image);
            } catch (Throwable t) {
                closeImageQuietly(image);
                image = null;
                throw t;
            }
            image = null; // ownership transferred to the DynamicTexture
            Identifier texId = iconIdFor(key);
            // Dispose the stale-revision entry BEFORE registering the new texture under the
            // same Identifier; releasing after register would destroy the just-registered
            // texture (self-release bug).
            if (entry != null && entry.revision != data.revision()) {
                disposeTexture(client, entry.textureId, entry.texture);
                entry.textureId = null;
                entry.texture = null;
            }
            try {
                client.getTextureManager().register(texId, texture);
                registered = true;
            } catch (Throwable t) {
                closeQuietly(texture);
                texture = null;
                markTextureFailed(key, data.revision());
                return null;
            }
            if (entry == null || entry.revision != data.revision()) {
                entry = new Entry(key, data.revision());
                entries.put(key, entry);
            }
            entry.textureId = texId;
            entry.texture = texture;
            texture = null; // ownership transferred to the entry
            entry.width = w;
            entry.height = h;
            entry.textureFailed = false;
            evictExcessLocked(client);
            return texId;
        } catch (Throwable t) {
            LOG.debug(
                    "cooking 2d texture build failed key={} err={}",
                    key,
                    t.getClass().getSimpleName());
            if (!registered) {
                closeQuietly(texture);
            }
            closeImageQuietly(image);
            markTextureFailed(key, data.revision());
            return null;
        }
    }

    /**
     * Baked 3D mesh for {@code visualKey}, built on first use at the current revision: voxel
     * JSON ({@link DishVoxelSpec#parse} + {@link DishVoxelMeshBuilder#buildFromVoxel}) when
     * present, otherwise an extruded plate from the PNG pixels ({@code getPixel} ARGB via
     * try-with-resources). Missing data fires a debounced {@code REQUEST_VISUAL} and returns
     * {@code null}.
     */
    public synchronized DishVoxelMeshBuilder.DishMesh resolve3dMesh(String visualKey) {
        String key = normalizeKey(visualKey);
        if (key == null) {
            return null;
        }
        CookingVisualData data = CookingClientState.get().visual(key);
        if (data == null) {
            CookingNetworking.requestVisualIfMissing(key);
            return null;
        }
        Entry entry = entries.get(key);
        if (entry != null && entry.revision == data.revision()) {
            if (entry.mesh != null) {
                return entry.mesh;
            }
            if (entry.meshFailed) {
                return null;
            }
        }
        try {
            DishVoxelMeshBuilder.DishMesh mesh = buildMesh(data);
            if (entry == null || entry.revision != data.revision()) {
                // revision changed: the old 2D texture belongs to the stale revision, dispose it
                if (entry != null) {
                    disposeTexture(
                            Minecraft.getInstance(), entry.textureId, entry.texture);
                }
                entry = new Entry(key, data.revision());
                entries.put(key, entry);
            }
            entry.mesh = mesh;
            entry.meshFailed = false;
            evictExcessLocked(Minecraft.getInstance());
            return mesh;
        } catch (Throwable t) {
            LOG.debug(
                    "cooking 3d mesh build failed key={} err={}",
                    key,
                    t.getClass().getSimpleName());
            if (entry == null || entry.revision != data.revision()) {
                // Dispose the stale entry's GPU texture before overwriting it (leak guard).
                if (entry != null) {
                    disposeTexture(Minecraft.getInstance(), entry.textureId, entry.texture);
                }
                entry = new Entry(key, data.revision());
                entries.put(key, entry);
            }
            entry.meshFailed = true;
            entry.mesh = null;
            evictExcessLocked(Minecraft.getInstance());
            return null;
        }
    }

    private static DishVoxelMeshBuilder.DishMesh buildMesh(CookingVisualData data) throws Exception {
        DishVoxelSpec spec =
                DishVoxelSpec.parse(
                        data.vessel(),
                        data.vesselColor(),
                        data.vesselRimColor(),
                        data.fillColor(),
                        data.voxelJson(),
                        data.dishName());
        if (data.hasVoxel()) {
            return DishVoxelMeshBuilder.buildFromVoxel(spec);
        }
        if (data.hasPng()) {
            byte[] pngBytes = Base64.getDecoder().decode(data.pngBase64().trim());
            try (NativeImage image = NativeImage.read(pngBytes)) {
                int w = Math.max(1, image.getWidth());
                int h = Math.max(1, image.getHeight());
                int[] pixels = new int[w * h];
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        pixels[y * w + x] = image.getPixel(x, y);
                    }
                }
                return DishVoxelMeshBuilder.buildFromRgbaPixels(spec, pixels, w, h);
            }
        }
        return DishVoxelMeshBuilder.buildFromVoxel(spec);
    }

    // ------------------------------------------------------------------ preview stage

    /**
     * Renders {@code mesh} into the single reusable 128x128 preview-stage texture. Recomputation
     * is skipped when {@code cacheTag}, {@code yawDeg}/{@code pitchDeg} and the mesh instance are
     * unchanged since the last render, so the studio stage costs one {@code blit} while static.
     */
    public synchronized Identifier renderPreviewTexture(
            String cacheTag,
            DishVoxelMeshBuilder.DishMesh mesh,
            float yawDeg,
            float pitchDeg) {
        if (mesh == null || mesh.isEmpty()) {
            return null;
        }
        String tag = cacheTag == null ? "" : cacheTag;
        if (previewTexture != null
                && tag.equals(previewCacheTag)
                && mesh == previewMesh
                && previewYaw == yawDeg
                && previewPitch == pitchDeg) {
            return PREVIEW_TEXTURE_ID;
        }
        Minecraft client = Minecraft.getInstance();
        if (client == null) {
            return null;
        }
        try {
            int[] argb = DishPreviewRasterizer.render(mesh, PREVIEW_SIZE, PREVIEW_SIZE, yawDeg, pitchDeg);
            if (previewTexture == null) {
                NativeImage image = new NativeImage(PREVIEW_SIZE, PREVIEW_SIZE, false);
                DynamicTexture texture = null;
                try {
                    writeArgb(image, argb, PREVIEW_SIZE, PREVIEW_SIZE);
                    texture = new NearestTexture(image);
                    image = null; // ownership transferred to the DynamicTexture
                } catch (Throwable t) {
                    closeQuietly(texture);
                    closeImageQuietly(image);
                    throw t;
                }
                try {
                    client.getTextureManager().register(PREVIEW_TEXTURE_ID, texture);
                } catch (Throwable t) {
                    closeQuietly(texture);
                    return null;
                }
                previewTexture = texture;
            } else {
                NativeImage image = previewTexture.getPixels();
                if (image == null) {
                    NativeImage fresh = new NativeImage(PREVIEW_SIZE, PREVIEW_SIZE, false);
                    boolean transferred = false;
                    try {
                        writeArgb(fresh, argb, PREVIEW_SIZE, PREVIEW_SIZE);
                        previewTexture.setPixels(fresh);
                        transferred = true;
                    } finally {
                        if (!transferred) {
                            closeImageQuietly(fresh);
                        }
                    }
                } else {
                    writeArgb(image, argb, PREVIEW_SIZE, PREVIEW_SIZE);
                }
                previewTexture.upload();
            }
            previewCacheTag = tag;
            previewMesh = mesh;
            previewYaw = yawDeg;
            previewPitch = pitchDeg;
            return PREVIEW_TEXTURE_ID;
        } catch (Throwable t) {
            LOG.debug("cooking preview render failed err={}", t.getClass().getSimpleName());
            return previewTexture != null ? PREVIEW_TEXTURE_ID : null;
        }
    }

    /** Shared 1x1 opaque-white texture id for vertex-colored 3D submission (lazy). */
    public synchronized Identifier whitePixelTexture() {
        if (whiteTexture != null) {
            return WHITE_TEXTURE_ID;
        }
        Minecraft client = Minecraft.getInstance();
        if (client == null) {
            return null;
        }
        NativeImage image = null;
        DynamicTexture texture = null;
        try {
            image = new NativeImage(1, 1, false);
            image.setPixel(0, 0, 0xFFFFFFFF);
            texture = new NearestTexture(image);
            image = null; // ownership transferred to the DynamicTexture
            try {
                client.getTextureManager().register(WHITE_TEXTURE_ID, texture);
            } catch (Throwable t) {
                closeQuietly(texture);
                return null;
            }
            whiteTexture = texture;
            return WHITE_TEXTURE_ID;
        } catch (Throwable t) {
            closeQuietly(texture);
            closeImageQuietly(image);
            LOG.debug("cooking white texture failed err={}", t.getClass().getSimpleName());
            return null;
        }
    }

    // ------------------------------------------------------------------ invalidation

    /** Drops the cached GPU/baked representation of {@code data}'s key (rebuilt lazily). */
    public synchronized void onVisualUpdated(CookingVisualData data) {
        if (data == null) {
            return;
        }
        String key = normalizeKey(data.visualKey());
        if (key == null) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        Entry removed = entries.remove(key);
        if (removed != null) {
            disposeTexture(client, removed.textureId, removed.texture);
        }
        invalidatePreviewIfMatches(key);
    }

    private void invalidatePreviewIfMatches(String key) {
        if (key != null && key.equals(previewCacheTag)) {
            previewCacheTag = "";
            previewMesh = null;
            previewYaw = Float.NaN;
            previewPitch = Float.NaN;
        }
    }

    /** Immediately destroys the 2D GPU texture and 3D mesh cache for a moderated deletion. */
    public synchronized void onVisualDeleted(CookingVisualDelete deletion) {
        if (deletion == null) {
            return;
        }
        onVisualDeleted(deletion.visualKey(), deletion.revision());
    }

    /** Legacy-shaped overload (transitional screen compatibility). */
    public synchronized void onVisualDeleted(String visualKey, int revision) {
        String key = normalizeKey(visualKey);
        if (key == null) {
            return;
        }
        Entry existing = entries.get(key);
        // Only dispose when the cached entry is not newer than the deletion revision
        // (entry.revision <= del.revision()); a newer re-generated visual must survive.
        if (existing != null && existing.revision > revision) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        Entry removed = entries.remove(key);
        if (removed != null) {
            disposeTexture(client, removed.textureId, removed.texture);
        }
        invalidatePreviewIfMatches(key);
    }

    /** Releases every GPU texture (preview stage, white pixel, all 2D icons) and all entries. */
    public synchronized void clear(Minecraft client) {
        if (client != null) {
            for (Entry entry : entries.values()) {
                disposeTexture(client, entry.textureId, entry.texture);
            }
        } else {
            // No TextureManager available: still close every cached texture directly.
            for (Entry entry : entries.values()) {
                closeQuietly(entry.texture);
            }
        }
        entries.clear();
        disposeTexture(client, PREVIEW_TEXTURE_ID, previewTexture);
        previewTexture = null;
        previewCacheTag = "";
        previewMesh = null;
        previewYaw = Float.NaN;
        previewPitch = Float.NaN;
        disposeTexture(client, WHITE_TEXTURE_ID, whiteTexture);
        whiteTexture = null;
    }

    // ------------------------------------------------------------------ legacy-compatible aliases
    // Transitional helpers for the Wave 2B screen build that still speaks the older cache
    // vocabulary; the canonical names are resolve2dTexture / resolve3dMesh / renderPreviewTexture.

    /** Alias for {@link #resolve2dTexture(String)}. */
    public synchronized Identifier getOrRequestIcon(String visualKey) {
        return resolve2dTexture(visualKey);
    }

    /** Alias for {@link #resolve3dMesh(String)}. */
    public synchronized DishVoxelMeshBuilder.DishMesh getOrRequestMesh(String visualKey) {
        return resolve3dMesh(visualKey);
    }

    /** Icon pixel size {@code [w, h]} or {@code null} when the key is unknown. */
    public synchronized int[] iconSize(String visualKey) {
        String key = normalizeKey(visualKey);
        if (key == null) {
            return null;
        }
        Entry entry = entries.get(key);
        if (entry != null && entry.width > 0 && entry.height > 0) {
            return new int[] {entry.width, entry.height};
        }
        CookingVisualData data = CookingClientState.get().visual(key);
        if (data != null && data.pngWidth() > 0 && data.pngHeight() > 0) {
            return new int[] {data.pngWidth(), data.pngHeight()};
        }
        return null;
    }

    /** Legacy preview lookup by visual key (delegates to {@link #renderPreviewTexture}). */
    public synchronized Identifier getPreviewTexture(String visualKey, float yaw, float pitch) {
        String key = normalizeKey(visualKey);
        if (key == null) {
            return null;
        }
        DishVoxelMeshBuilder.DishMesh mesh = resolve3dMesh(key);
        if (mesh == null) {
            return null;
        }
        return renderPreviewTexture(key, mesh, yaw, pitch);
    }

    /** Alias for {@link #whitePixelTexture()}. */
    public synchronized Identifier whiteTextureId() {
        return whitePixelTexture();
    }

    public synchronized boolean hasVisual(String visualKey) {
        String key = normalizeKey(visualKey);
        Entry entry = key == null ? null : entries.get(key);
        // Failed entries (textureFailed/meshFailed with no texture and no mesh built) must
        // not count as present, otherwise callers wait forever for a visual that never came.
        return entry != null && !entry.failed();
    }

    public synchronized int size() {
        return entries.size();
    }

    /** No-op tick kept for call-site compatibility (flush lives in CookingNetworking.tick). */
    public void tick(Minecraft client) {
        // requestVisualIfMissing only queues keys; CookingNetworking.tick flushes them batched.
    }

    // ------------------------------------------------------------------ internals

    private void markTextureFailed(String key, int revision) {
        Entry entry = entries.get(key);
        if (entry == null || entry.revision != revision) {
            // Dispose the stale entry's GPU texture before overwriting it (leak guard).
            if (entry != null) {
                disposeTexture(Minecraft.getInstance(), entry.textureId, entry.texture);
            }
            entry = new Entry(key, revision);
            entries.put(key, entry);
        }
        entry.textureFailed = true;
        evictExcessLocked(Minecraft.getInstance());
    }

    private void evictExcessLocked(Minecraft client) {
        Iterator<Map.Entry<String, Entry>> it = entries.entrySet().iterator();
        while (entries.size() > MAX_ENTRIES && it.hasNext()) {
            Map.Entry<String, Entry> eldest = it.next();
            it.remove();
            disposeTexture(client, eldest.getValue().textureId, eldest.getValue().texture);
        }
    }

    private static void disposeTexture(Minecraft client, Identifier id, DynamicTexture texture) {
        if (id != null && client != null) {
            try {
                client.getTextureManager().release(id);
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

    private static void closeImageQuietly(NativeImage image) {
        if (image != null) {
            try {
                image.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String normalizeKey(String visualKey) {
        if (visualKey == null) {
            return null;
        }
        String key = visualKey.trim();
        return key.isEmpty() ? null : key;
    }

    private static void writeArgb(NativeImage image, int[] argb, int width, int height) {
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                image.setPixel(x, y, argb[row + x]);
            }
        }
    }

    public static Identifier iconIdFor(String visualKey) {
        String original = visualKey == null ? "" : visualKey;
        // Always suffix the first 16 hex chars of the SHA-256 of the ORIGINAL key, so keys
        // that sanitize identically (ai:foo vs ai_foo, case differences) can never collide.
        return Identifier.fromNamespaceAndPath(
                "fugu", "cooking/icon/" + sanitizePrefix(original) + "_" + sha256Hex16(original));
    }

    private static String sanitizePrefix(String visualKey) {
        String key = visualKey.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(key.length());
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            boolean ok =
                    (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '/' || c == '-';
            sb.append(ok ? c : '_');
        }
        String cleaned = sb.toString();
        if (cleaned.length() > 32) {
            cleaned = cleaned.substring(0, 32);
        }
        return cleaned.isEmpty() ? "unknown" : cleaned;
    }

    private static String sha256Hex16(String original) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(original.getBytes(StandardCharsets.UTF_8));
            char[] hexDigits = "0123456789abcdef".toCharArray();
            char[] out = new char[16];
            for (int i = 0; i < 8; i++) {
                int b = digest[i] & 0xFF;
                out[i * 2] = hexDigits[b >>> 4];
                out[i * 2 + 1] = hexDigits[b & 0x0F];
            }
            return new String(out);
        } catch (Throwable t) {
            // SHA-256 is guaranteed by the JCA spec; fall back to a deterministic mix.
            return String.format(Locale.ROOT, "%016x", (long) original.hashCode() & 0xFFFFFFFFL);
        }
    }
}
