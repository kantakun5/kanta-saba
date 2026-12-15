package dev.fugu.companion.fabric.client.gltf;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.gltf.GltfModelData;
import dev.fugu.companion.client.gltf.GltfModelData.MaterialData;
import dev.fugu.companion.client.gltf.GltfModelData.TextureImage;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * GPU {@link DynamicTexture} bank for embedded PNG/JPEG images in a {@link GltfModelData}.
 *
 * <p>Registers each image at {@code fugu:gltf/<modelKey>_<imgIdx>}, provides a 1x1 white dummy
 * texture for untextured materials, detects {@code F3+T} resource reloads automatically, and
 * converts opaque RGB emissive maps (standard Blender glTF exports) into alpha-keyed glow textures
 * so MC 26.2 {@code RenderTypes.eyes} ({@code BlendFunction.TRANSLUCENT}) never paints opaque black
 * patches over armor.
 */
public final class GltfTextureBank implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final int EMISSIVE_DARK_CUTOFF = 10;

    private final String modelKey;
    private final GltfModelData model;
    private final Identifier whiteId;

    private final Map<Integer, Identifier> baseTextureIds = new HashMap<>();
    private final Map<Integer, Identifier> emissiveTextureIds = new HashMap<>();
    private final Map<Identifier, DynamicTexture> liveTextures = new HashMap<>();

    private DynamicTexture whiteTexture;
    private volatile boolean registered;

    public GltfTextureBank(String modelKey, GltfModelData model) {
        if (model == null) {
            throw new IllegalArgumentException("model must not be null");
        }
        this.modelKey = sanitizeKey(modelKey);
        this.model = model;
        this.whiteId = Identifier.fromNamespaceAndPath("fugu", "gltf/" + this.modelKey + "_white");
    }

    public Identifier whiteTextureId() {
        return whiteId;
    }

    public boolean isRegistered() {
        return registered;
    }

    /** Returns the registered base-color texture ID for {@code imageIndex}, or the 1x1 white fallback. */
    public Identifier baseTextureId(int imageIndex) {
        if (imageIndex < 0) {
            return whiteId;
        }
        Identifier id = baseTextureIds.get(imageIndex);
        return id != null ? id : whiteId;
    }

    /**
     * Returns the registered alpha-safe emissive texture ID for {@code imageIndex}, or the 1x1 white
     * fallback when no emissive texture is bound.
     */
    public Identifier emissiveTextureId(int imageIndex) {
        if (imageIndex < 0) {
            return whiteId;
        }
        Identifier id = emissiveTextureIds.get(imageIndex);
        return id != null ? id : whiteId;
    }

    /**
     * Ensures all material-referenced textures and the 1x1 white dummy texture are uploaded to MC's
     * {@link net.minecraft.client.renderer.texture.TextureManager}. Transparently recovers after
     * {@code F3+T} resource reloads.
     */
    public boolean ensureRegistered(Minecraft client) {
        if (client == null || client.getTextureManager() == null) {
            return false;
        }
        if (registered && isCurrentlyBound(client)) {
            return true;
        }
        synchronized (this) {
            if (registered && isCurrentlyBound(client)) {
                return true;
            }
            closeInternal(null); // stale GPU entries after reload; TextureManager already replaced or cleared them
            try {
                registerWhite(client);
                registerMaterialImages(client);
                registered = true;
                LOG.info(
                        "Registered GltfTextureBank '{}' ({} textures)",
                        modelKey,
                        liveTextures.size());
                return true;
            } catch (Throwable t) {
                LOG.warn("Failed to register GltfTextureBank '{}'", modelKey, t);
                closeInternal(client);
                return false;
            }
        }
    }

    private void registerWhite(Minecraft client) {
        NativeImage img = new NativeImage(1, 1, false);
        DynamicTexture tex = null;
        try {
            img.setPixel(0, 0, 0xFFFFFFFF);
            tex = new DynamicTexture(() -> "fugu-gltf-" + modelKey + "-white", img);
            img = null; // owned by DynamicTexture
            client.getTextureManager().register(whiteId, tex);
            whiteTexture = tex;
            liveTextures.put(whiteId, tex);
        } catch (Throwable t) {
            if (tex != null) {
                closeQuietly(tex);
            }
            if (img != null && !img.isClosed()) {
                img.close();
            }
            throw t;
        }
    }

    private void registerMaterialImages(Minecraft client) {
        List<TextureImage> images = model.images();
        if (images.isEmpty()) {
            return;
        }
        Set<Integer> baseIndices = new HashSet<>();
        Set<Integer> emissiveIndices = new HashSet<>();
        for (MaterialData mat : model.materials()) {
            if (mat.baseColorTexIndex() >= 0 && mat.baseColorTexIndex() < images.size()) {
                baseIndices.add(mat.baseColorTexIndex());
            }
            if (mat.emissiveTexIndex() >= 0 && mat.emissiveTexIndex() < images.size()) {
                emissiveIndices.add(mat.emissiveTexIndex());
            }
        }

        for (int idx : baseIndices) {
            Identifier id = imageIdentifier(idx, false);
            if (uploadImage(client, idx, id, false)) {
                baseTextureIds.put(idx, id);
            }
        }
        for (int idx : emissiveIndices) {
            // If this image is also used as a baseColor texture, keep the alpha-keyed emissive copy
            // under a dedicated suffix; otherwise register directly at gltf/<modelKey>_<idx>.
            boolean sharedWithBase = baseIndices.contains(idx);
            Identifier id = imageIdentifier(idx, sharedWithBase);
            if (uploadImage(client, idx, id, true)) {
                emissiveTextureIds.put(idx, id);
            }
        }
    }

    private Identifier imageIdentifier(int imgIdx, boolean emissiveSuffix) {
        String path = "gltf/" + modelKey + "_" + imgIdx + (emissiveSuffix ? "_emissive" : "");
        return Identifier.fromNamespaceAndPath("fugu", path);
    }

    private boolean uploadImage(Minecraft client, int imgIdx, Identifier id, boolean alphaKeyEmissive) {
        TextureImage src = model.images().get(imgIdx);
        byte[] bytes = src.bytes();
        if (bytes == null || bytes.length == 0) {
            return false;
        }
        NativeImage nativeImg = null;
        DynamicTexture dynTex = null;
        try {
            nativeImg = decodeImage(bytes, src.mimeType());
            if (nativeImg == null) {
                LOG.warn("GltfTextureBank '{}': unable to decode image {} ({})", modelKey, imgIdx, src.name());
                return false;
            }
            if (alphaKeyEmissive) {
                convertOpaqueEmissiveImage(nativeImg);
            }
            String debugLabel = "fugu-gltf-" + modelKey + "-" + imgIdx + (alphaKeyEmissive ? "-emi" : "");
            dynTex = new DynamicTexture(() -> debugLabel, nativeImg);
            nativeImg = null; // owned by DynamicTexture
            client.getTextureManager().register(id, dynTex);
            liveTextures.put(id, dynTex);
            return true;
        } catch (Throwable t) {
            if (dynTex != null) {
                closeQuietly(dynTex);
            }
            if (nativeImg != null && !nativeImg.isClosed()) {
                nativeImg.close();
            }
            LOG.warn("GltfTextureBank '{}': failed uploading image {} ({})", modelKey, imgIdx, src.name(), t);
            return false;
        }
    }

    private static NativeImage decodeImage(byte[] bytes, String mimeType) throws IOException {
        boolean likelyJpeg =
                (mimeType != null && mimeType.toLowerCase(Locale.ROOT).contains("jpeg"))
                        || (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8);
        if (!likelyJpeg) {
            try {
                return NativeImage.read(new ByteArrayInputStream(bytes));
            } catch (IOException ignored) {
                // Fall back to ImageIO for non-PNG payloads or unusual PNG chunks.
            }
        }
        BufferedImage buffered = ImageIO.read(new ByteArrayInputStream(bytes));
        if (buffered == null || buffered.getWidth() <= 0 || buffered.getHeight() <= 0) {
            return null;
        }
        int w = buffered.getWidth();
        int h = buffered.getHeight();
        NativeImage out = new NativeImage(w, h, false);
        try {
            int[] row = new int[w];
            for (int y = 0; y < h; y++) {
                buffered.getRGB(0, y, w, 1, row, 0, w);
                for (int x = 0; x < w; x++) {
                    out.setPixel(x, y, row[x]);
                }
            }
            return out;
        } catch (Throwable t) {
            if (!out.isClosed()) {
                out.close();
            }
            throw t;
        }
    }

    /**
     * Converts an opaque RGB/RGBA emissive {@link NativeImage} in place so black pixels become
     * alpha=0 and lit glow pixels carry luminance-derived alpha with un-premultiplied bright RGB.
     * Images that already contain transparent pixels are left untouched.
     */
    private static void convertOpaqueEmissiveImage(NativeImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        int[] pixels = new int[w * h];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                pixels[row + x] = image.getPixel(x, y);
            }
        }
        if (!convertOpaqueEmissiveToAlpha(pixels)) {
            return;
        }
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                image.setPixel(x, y, pixels[row + x]);
            }
        }
    }

    /**
     * Pure-Java emissive alpha-keying transform (unit-testable without OpenGL).
     *
     * <p>MC 26.2 {@code RenderTypes.eyes} uses {@code BlendFunction.TRANSLUCENT} (standard alpha
     * blend), whereas glTF 2.0 emissive textures are RGB-only (alpha=255 everywhere, RGB=0 where
     * unlit). If every pixel is opaque ({@code alpha >= 245}), dark texels ({@code maxRGB <= 10})
     * become fully transparent {@code 0x00000000} and lit texels receive smooth luminance alpha
     * with un-premultiplied incandescent RGB so there is zero black halo over the base mesh.
     *
     * @return {@code true} if the buffer was opaque and converted in place; {@code false} if it
     *     already contained transparency and was left unchanged.
     */
    public static boolean convertOpaqueEmissiveToAlpha(int[] argbPixels) {
        if (argbPixels == null || argbPixels.length == 0) {
            return false;
        }
        for (int p : argbPixels) {
            if (((p >>> 24) & 0xFF) < 245) {
                return false;
            }
        }
        for (int i = 0; i < argbPixels.length; i++) {
            int p = argbPixels[i];
            int r = (p >>> 16) & 0xFF;
            int g = (p >>> 8) & 0xFF;
            int b = p & 0xFF;
            int maxC = Math.max(r, Math.max(g, b));
            if (maxC <= EMISSIVE_DARK_CUTOFF) {
                argbPixels[i] = 0x00000000;
                continue;
            }
            float norm = (maxC - EMISSIVE_DARK_CUTOFF) / (float) (255 - EMISSIVE_DARK_CUTOFF);
            float alphaF = (float) Math.pow(Math.clamp(norm, 0.0f, 1.0f), 0.85);
            int a = Math.clamp(Math.round(alphaF * 255.0f), 1, 255);
            // Un-premultiply RGB so thin molten veins keep vivid incandescent orange-gold color.
            float inv = 255.0f / (float) maxC;
            int nr = Math.clamp(Math.round(r * inv), 0, 255);
            int ng = Math.clamp(Math.round(g * inv), 0, 255);
            int nb = Math.clamp(Math.round(b * inv), 0, 255);
            argbPixels[i] = (a << 24) | (nr << 16) | (ng << 8) | nb;
        }
        return true;
    }

    private boolean isCurrentlyBound(Minecraft client) {
        DynamicTexture white = whiteTexture;
        if (white == null) {
            return false;
        }
        try {
            var tm = client.getTextureManager();
            if (tm.getTexture(whiteId) != white) {
                return false;
            }
            for (Map.Entry<Identifier, DynamicTexture> entry : liveTextures.entrySet()) {
                if (tm.getTexture(entry.getKey()) != entry.getValue()) {
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public void close(Minecraft client) {
        synchronized (this) {
            closeInternal(client);
        }
    }

    @Override
    public void close() {
        Minecraft client = null;
        try {
            client = Minecraft.getInstance();
        } catch (Throwable ignored) {
        }
        close(client);
    }

    private void closeInternal(Minecraft client) {
        for (Map.Entry<Identifier, DynamicTexture> entry : liveTextures.entrySet()) {
            if (client != null && client.getTextureManager() != null) {
                try {
                    client.getTextureManager().release(entry.getKey());
                } catch (Throwable ignored) {
                }
            }
            closeQuietly(entry.getValue());
        }
        liveTextures.clear();
        baseTextureIds.clear();
        emissiveTextureIds.clear();
        whiteTexture = null;
        registered = false;
    }

    private static void closeQuietly(DynamicTexture tex) {
        if (tex == null) {
            return;
        }
        try {
            tex.close();
        } catch (Throwable ignored) {
        }
    }

    private static String sanitizeKey(String raw) {
        if (raw == null || raw.isBlank()) {
            return "model";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.isEmpty() ? "model" : sb.toString();
    }
}
