package dev.fugu.companion.fabric.client.tv;

import com.mojang.blaze3d.platform.NativeImage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One TV's live video texture (B-280): a 320x180 {@link DynamicTexture} fed
 * with RGBA frames from {@link TvMediaPlayer}. RGBA bytes are converted to
 * ARGB ints for {@link NativeImage#setPixel} (Minecraft 26.2 packing), then
 * uploaded. GL/texture operations must happen on the render thread.
 */
public final class TvVideoTexture {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    public static final int WIDTH = TvMediaPlayer.FRAME_WIDTH;
    public static final int HEIGHT = TvMediaPlayer.FRAME_HEIGHT;

    private final String tvId;
    private final Identifier identifier;
    private final DynamicTexture texture;
    private boolean registered;
    private boolean closed;
    private boolean loggedFailure;

    public TvVideoTexture(String tvId) {
        this.tvId = tvId == null || tvId.isBlank() ? "unknown" : tvId;
        this.identifier = identifierFor(this.tvId);
        NativeImage image = new NativeImage(WIDTH, HEIGHT, true);
        DynamicTexture created = null;
        try {
            created = new DynamicTexture(() -> "fugu-tv-video-" + this.tvId, image);
            image = null; // ownership transferred to the DynamicTexture
            this.texture = created;
        } catch (Throwable t) {
            if (created != null) {
                try {
                    created.close();
                } catch (Throwable ignored) {
                    // best-effort cleanup
                }
            }
            if (image != null) {
                try {
                    image.close();
                } catch (Throwable ignored) {
                    // best-effort cleanup
                }
            }
            throw t instanceof RuntimeException runtime ? runtime : new RuntimeException(t);
        }
    }

    public Identifier identifier() {
        return identifier;
    }

    public String tvId() {
        return tvId;
    }

    /** Registers this texture with the manager (idempotent). Render thread only. */
    public synchronized void register(TextureManager textureManager) {
        if (closed || registered || textureManager == null) {
            return;
        }
        try {
            textureManager.register(identifier, texture);
            registered = true;
        } catch (Throwable t) {
            if (!loggedFailure) {
                loggedFailure = true;
                LOG.warn("[fugu-tv] texture register failed tv={}: {}", tvId, t.getClass().getSimpleName());
            }
        }
    }

    /** Replaces the pixels with one RGBA frame and uploads. Render thread only. */
    public synchronized void updateRgba(byte[] rgba) {
        if (closed || rgba == null || rgba.length < WIDTH * HEIGHT * 4) {
            return;
        }
        try {
            NativeImage image = texture.getPixels();
            if (image == null) {
                return;
            }
            int index = 0;
            for (int y = 0; y < HEIGHT; y++) {
                for (int x = 0; x < WIDTH; x++) {
                    int r = rgba[index] & 0xFF;
                    int g = rgba[index + 1] & 0xFF;
                    int b = rgba[index + 2] & 0xFF;
                    int a = rgba[index + 3] & 0xFF;
                    image.setPixel(x, y, (a << 24) | (r << 16) | (g << 8) | b);
                    index += 4;
                }
            }
            texture.upload();
        } catch (Throwable t) {
            if (!loggedFailure) {
                loggedFailure = true;
                LOG.warn("[fugu-tv] texture update failed tv={}: {}", tvId, t.getClass().getSimpleName());
            }
        }
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    /** Unregisters and closes the texture (idempotent). Render thread only. */
    public synchronized void close(TextureManager textureManager) {
        if (closed) {
            return;
        }
        closed = true;
        if (textureManager != null && registered) {
            try {
                textureManager.release(identifier);
            } catch (Throwable ignored) {
                // best-effort cleanup
            }
            registered = false;
        }
        try {
            texture.close();
        } catch (Throwable ignored) {
            // best-effort cleanup
        }
    }

    static Identifier identifierFor(String tvId) {
        String raw = tvId == null || tvId.isBlank() ? "unknown" : tvId;
        StringBuilder path = new StringBuilder("tv_video_");
        String lowered = raw.toLowerCase(Locale.ROOT);
        int kept = 0;
        for (int i = 0; i < lowered.length() && kept < 24; i++) {
            char c = lowered.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
            path.append(ok ? c : '_');
            kept++;
        }
        if (kept == 0) {
            path.append("unknown");
        }
        path.append('_').append(sha256Hex8(raw));
        return Identifier.fromNamespaceAndPath("fugu-companion", path.toString());
    }

    private static String sha256Hex8(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8));
            char[] hex = "0123456789abcdef".toCharArray();
            char[] out = new char[8];
            for (int i = 0; i < 4; i++) {
                out[i * 2] = hex[(digest[i] >> 4) & 0xF];
                out[i * 2 + 1] = hex[digest[i] & 0xF];
            }
            return new String(out);
        } catch (Throwable ignored) {
            return String.format(Locale.ROOT, "%08x", raw.hashCode());
        }
    }
}
